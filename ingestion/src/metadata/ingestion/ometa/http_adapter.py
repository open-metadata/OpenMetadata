#  Copyright 2025 Collate
#  Licensed under the Collate Community License, Version 1.0 (the "License");
#  you may not use this file except in compliance with the License.
#  You may obtain a copy of the License at
#  https://github.com/open-metadata/OpenMetadata/blob/main/ingestion/LICENSE
#  Unless required by applicable law or agreed to in writing, software
#  distributed under the License is distributed on an "AS IS" BASIS,
#  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
#  See the License for the specific language governing permissions and
#  limitations under the License.
"""
Resilient HTTP transport for the OpenMetadata REST client: TCP keepalive plus
one urllib3 Retry for transient transport failures.
"""

import socket
from collections.abc import Iterator
from contextlib import contextmanager
from contextvars import ContextVar
from types import TracebackType
from typing import Any

import requests
from requests.adapters import DEFAULT_POOLBLOCK, HTTPAdapter
from typing_extensions import Self
from urllib3.connection import HTTPConnection
from urllib3.connectionpool import ConnectionPool
from urllib3.exceptions import ReadTimeoutError
from urllib3.poolmanager import PoolManager
from urllib3.response import BaseHTTPResponse
from urllib3.util.retry import Retry

_KEEPALIVE_IDLE_SECONDS = 60
_KEEPALIVE_INTERVAL_SECONDS = 30
_KEEPALIVE_PROBE_COUNT = 5
_METHODS_RESENT_AFTER_A_READ_TIMEOUT = frozenset({"GET", "HEAD", "OPTIONS", "TRACE"})
_SENDING_ONCE: ContextVar[bool] = ContextVar("sending_once", default=False)


def _socket_optname(name: str) -> int:
    """Resolve a platform-conditional socket constant (caller guards presence)."""
    return getattr(socket, name, -1)


def build_keepalive_socket_options() -> list[tuple[int, int, int | bytes]]:
    """TCP keepalive socket options, guarded for platform differences."""
    # urllib3 2.8.0 types `default_socket_options` as `ClassVar[Final[...]]`, which PEP 591
    # forbids, so checkers see a non-iterable bare `Final`. At runtime it is a plain list.
    options: list[tuple[int, int, int | bytes]] = list(
        HTTPConnection.default_socket_options  # pyright: ignore[reportArgumentType]
    ) + [(socket.SOL_SOCKET, socket.SO_KEEPALIVE, 1)]

    if hasattr(socket, "TCP_KEEPIDLE"):
        options.append((socket.IPPROTO_TCP, _socket_optname("TCP_KEEPIDLE"), _KEEPALIVE_IDLE_SECONDS))
    elif hasattr(socket, "TCP_KEEPALIVE"):
        options.append((socket.IPPROTO_TCP, _socket_optname("TCP_KEEPALIVE"), _KEEPALIVE_IDLE_SECONDS))

    if hasattr(socket, "TCP_KEEPINTVL"):
        options.append((socket.IPPROTO_TCP, _socket_optname("TCP_KEEPINTVL"), _KEEPALIVE_INTERVAL_SECONDS))

    if hasattr(socket, "TCP_KEEPCNT"):
        options.append((socket.IPPROTO_TCP, _socket_optname("TCP_KEEPCNT"), _KEEPALIVE_PROBE_COUNT))

    return options


@contextmanager
def sent_once() -> Iterator[None]:
    """
    Within this block the transport resends nothing the server may have received, whatever the
    method: not after a read timeout, a dropped connection or any other failure once the request
    went out. A connection that never opened, or a TLS handshake that timed out, is still retried.
    """
    token = _SENDING_ONCE.set(True)
    try:
        yield
    finally:
        _SENDING_ONCE.reset(token)


def _timed_out_in_tls_handshake(error: Exception) -> bool:
    """urllib3 raises a TLS handshake timeout as a read timeout from `_validate_conn`, before sending anything."""
    cause = error.__cause__ if isinstance(error, ReadTimeoutError) else None
    trace = cause.__traceback__ if cause is not None else None
    while trace is not None:
        if trace.tb_frame.f_code.co_name == "_validate_conn":
            return True
        trace = trace.tb_next
    return False


class TransportRetry(Retry):
    """
    urllib3 Retry that never resends a write whose response timed out: the server may still be
    running it, so a resent PUT or DELETE would run alongside the first. Reads are resent, and a
    dropped connection or a timed-out TLS handshake is retried for every method urllib3 allows.
    Inside `sent_once()`, nothing the server may have received is resent.
    ADR:2026-11-30-a-write-whose-response-timed-out-is-not-resent
    """

    def increment(
        self,
        method: str | None = None,
        url: str | None = None,
        response: BaseHTTPResponse | None = None,
        error: Exception | None = None,
        _pool: ConnectionPool | None = None,
        _stacktrace: TracebackType | None = None,
    ) -> Self:
        """Raise instead of resending a request the server may already be running."""
        if error is not None and self._must_not_resend(method, error):
            raise error.with_traceback(_stacktrace)
        return super().increment(method, url, response, error, _pool, _stacktrace)

    def _must_not_resend(self, method: str | None, error: Exception) -> bool:
        """Never for a request that did not go out; for one that did, inside `sent_once()` or if a write timed out."""
        never_sent = self._is_connection_error(error) or _timed_out_in_tls_handshake(error)
        timed_out_write = (
            isinstance(error, ReadTimeoutError) and (method or "").upper() not in _METHODS_RESENT_AFTER_A_READ_TIMEOUT
        )
        return not never_sent and (_SENDING_ONCE.get() or timed_out_write)


def build_transport_retry() -> Retry:
    """urllib3 Retry for transient transport failures, idempotent methods only."""
    return TransportRetry(
        total=3,
        connect=2,
        read=1,
        status=0,
        backoff_factor=1,
        allowed_methods=Retry.DEFAULT_ALLOWED_METHODS,
        raise_on_status=False,
    )


_KEEPALIVE_SOCKET_OPTIONS: list[tuple[int, int, int | bytes]] = build_keepalive_socket_options()


class KeepAliveRetryAdapter(HTTPAdapter):
    """HTTPAdapter that enables TCP keepalive on every pooled connection."""

    def init_poolmanager(
        self, connections: int, maxsize: int, block: bool = DEFAULT_POOLBLOCK, **pool_kwargs: Any
    ) -> None:
        """Build the pool manager with keepalive socket options applied."""
        pool_kwargs["socket_options"] = _KEEPALIVE_SOCKET_OPTIONS
        self.poolmanager = PoolManager(num_pools=connections, maxsize=maxsize, block=block, **pool_kwargs)

    def proxy_manager_for(self, proxy: str, **proxy_kwargs: object) -> PoolManager:
        """Apply keepalive socket options to proxied connections too."""
        proxy_kwargs["socket_options"] = _KEEPALIVE_SOCKET_OPTIONS
        return super().proxy_manager_for(proxy, **proxy_kwargs)


def mount_resilient_adapter(session: requests.Session) -> None:
    """Mount the keepalive + transport-retry adapter for http and https."""
    adapter = KeepAliveRetryAdapter(max_retries=build_transport_retry())
    session.mount("https://", adapter)
    # Private deployments may intentionally expose HTTP; mounting an adapter does not select the protocol.
    session.mount("http://", adapter)  # NOSONAR(S5332)
