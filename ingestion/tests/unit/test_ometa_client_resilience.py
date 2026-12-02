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
Transport-resilience behavior of the OMeta REST client, exercised against a
real localhost socket that fails-then-succeeds. Failure is injected at the
network boundary (not by mocking the session) so the genuine urllib3 Retry
path through KeepAliveRetryAdapter is what's under test.
"""

import contextlib
import json
import socket
import threading
import time

import pytest
from urllib3.connection import HTTPConnection
from urllib3.exceptions import NewConnectionError
from urllib3.util.retry import Retry

from metadata.ingestion.connections.source_api_client import TrackedREST
from metadata.ingestion.ometa.client import REST, ClientConfig, RestTransportError
from metadata.ingestion.ometa.http_adapter import KeepAliveRetryAdapter, build_transport_retry, sent_once

_HANG_SECONDS = 3  # well past the client's 1 s timeouts below, so the client always gives up first
_CLIENT_TIMEOUT = (2, 1)  # (connect, read) — read=1s keeps the hang test fast


class FlakyServer:
    """Localhost server applying a per-connection behavior: close | hang | ok."""

    def __init__(self, behaviors: list[str], tail: str = "ok") -> None:
        self._behaviors = list(behaviors)
        self._tail = tail
        self._lock = threading.Lock()
        self.attempts = 0
        self._stop = False
        self._sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        self._sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        self._sock.bind(("127.0.0.1", 0))
        self._sock.listen(16)
        self.port = self._sock.getsockname()[1]
        self._thread = threading.Thread(target=self._accept_loop, daemon=True)

    def __enter__(self) -> "FlakyServer":
        self._thread.start()
        return self

    def __exit__(self, *_exc: object) -> None:
        self._stop = True
        with contextlib.suppress(OSError):
            self._sock.close()

    def _next_behavior(self) -> str:
        with self._lock:
            self.attempts += 1
            return self._behaviors.pop(0) if self._behaviors else self._tail

    def _accept_loop(self) -> None:
        while not self._stop:
            try:
                conn, _ = self._sock.accept()
            except OSError:
                return
            threading.Thread(target=self._handle, args=(conn, self._next_behavior()), daemon=True).start()

    def _handle(self, conn: socket.socket, behavior: str) -> None:
        with conn:
            if behavior == "close":
                return
            conn.settimeout(2)
            with contextlib.suppress(OSError):
                conn.recv(65535)
            if behavior == "hang":
                time.sleep(_HANG_SECONDS)
                return
            if behavior.isdigit():
                # dbt-shaped error: "code" nested under "status", which the client
                # cannot classify, so get() drops it to None.
                self._send(conn, int(behavior), {"status": {"code": int(behavior)}})
                return
            self._send(conn, 200, {"ok": True})

    @staticmethod
    def _send(conn: socket.socket, status: int, payload: dict) -> None:
        reason = {
            200: "OK",
            401: "Unauthorized",
            503: "Service Unavailable",
            504: "Gateway Timeout",
        }.get(status, "Status")
        body = json.dumps(payload).encode()
        conn.sendall(
            f"HTTP/1.1 {status} {reason}\r\n".encode()
            + b"Content-Type: application/json\r\n"
            + b"Content-Length: "
            + str(len(body)).encode()
            + b"\r\n"
            + b"Connection: close\r\n\r\n"
            + body
        )


def _rest(port: int) -> REST:
    return REST(ClientConfig(base_url=f"http://127.0.0.1:{port}", timeout=_CLIENT_TIMEOUT))


def test_rest_and_tracked_rest_carry_keepalive_retry_adapter():
    rest = REST(ClientConfig(base_url="http://localhost:8585"))
    tracked = TrackedREST(ClientConfig(base_url="http://localhost:8585"))
    for client in (rest, tracked):
        adapter = client._session.get_adapter("https://localhost:8585")
        assert isinstance(adapter, KeepAliveRetryAdapter)
        assert isinstance(adapter.max_retries, Retry)


def test_read_timeout_is_retried_and_recovers():
    with FlakyServer(["hang", "ok"]) as srv:
        out = _rest(srv.port).get("/anything")
    assert out == {"ok": True}
    assert srv.attempts >= 2


def test_connection_abort_is_retried_and_recovers():
    with FlakyServer(["close", "ok"]) as srv:
        out = _rest(srv.port).get("/anything")
    assert out == {"ok": True}
    assert srv.attempts >= 2


@pytest.mark.parametrize("method", ["put", "delete"])
def test_write_is_not_resent_after_its_read_timed_out(method):
    with FlakyServer(["hang", "ok"]) as srv, pytest.raises(RestTransportError):
        getattr(_rest(srv.port), method)("/anything", data="{}")
    assert srv.attempts == 1


@pytest.mark.parametrize("method", ["put", "delete"])
def test_write_on_a_dropped_connection_is_resent(method):
    with FlakyServer(["close", "ok"]) as srv:
        out = getattr(_rest(srv.port), method)("/anything", data="{}")
    assert out == {"ok": True}
    assert srv.attempts >= 2


@pytest.mark.parametrize("method", ["put", "delete"])
def test_write_whose_tls_handshake_timed_out_is_resent(method):
    # urllib3 reports a TLS handshake timeout as a read timeout, though no request was sent.
    with FlakyServer([], tail="hang") as srv, pytest.raises(RestTransportError):
        client = REST(ClientConfig(base_url=f"https://127.0.0.1:{srv.port}", timeout=(1, 1)))
        getattr(client, method)("/anything", data="{}")
    assert srv.attempts == 2


@pytest.mark.parametrize("behavior", ["close", "hang"])
def test_request_sent_once_is_not_resent_after_it_went_out(behavior):
    # A GET is resent after either failure; inside sent_once() no method is.
    with FlakyServer([behavior, "ok"]) as srv, sent_once(), pytest.raises(RestTransportError):
        _rest(srv.port).get("/anything")
    assert srv.attempts == 1


def test_request_sent_once_whose_tls_handshake_timed_out_is_resent():
    with FlakyServer([], tail="hang") as srv, sent_once(), pytest.raises(RestTransportError):
        REST(ClientConfig(base_url=f"https://127.0.0.1:{srv.port}", timeout=(1, 1))).delete("/anything", data="{}")
    assert srv.attempts == 2


def test_request_sent_once_whose_connection_never_opened_is_retried():
    refused = NewConnectionError(HTTPConnection("127.0.0.1", 9), "Connection refused")
    with sent_once():
        retry = build_transport_retry().increment(method="DELETE", url="/anything", error=refused)
    assert retry.connect == 1


def test_tracked_rest_delete_honors_a_per_call_retry_budget():
    with FlakyServer(["504", "ok"]) as srv:
        client = TrackedREST(
            ClientConfig(base_url=f"http://127.0.0.1:{srv.port}", timeout=_CLIENT_TIMEOUT, retry_wait=0)
        )
        client.delete("/anything", retries=0)
    assert srv.attempts == 1


def test_connection_failure_exhausts_to_transport_error():
    with FlakyServer([], tail="close") as srv, pytest.raises(RestTransportError):
        _rest(srv.port).get("/anything")
    assert srv.attempts >= 2


def test_get_raw_surfaces_a_status_get_swallows():
    with FlakyServer(["401"]) as srv:
        assert _rest(srv.port).get("/x") is None
    with FlakyServer(["401"]) as srv:
        assert _rest(srv.port).get_raw("/x").status_code == 401


def test_get_raw_still_retries_gateway_5xx():
    with FlakyServer(["504", "ok"]) as srv:
        resp = _rest(srv.port).get_raw("/x", retry_wait=0)
    assert resp.status_code == 200
    assert srv.attempts >= 2


def test_get_retries_service_unavailable_503():
    # 503 Service Unavailable is a transient error (Kubernetes pod transitions,
    # rolling deploys) that should be retried, not treated as a hard failure.
    with FlakyServer(["503", "ok"]) as srv:
        client = REST(
            ClientConfig(
                base_url=f"http://127.0.0.1:{srv.port}",
                timeout=_CLIENT_TIMEOUT,
                retry_wait=0,
            )
        )
        out = client.get("/x")
    assert out == {"ok": True}
    assert srv.attempts >= 2


def test_get_raw_retries_service_unavailable_503():
    with FlakyServer(["503", "ok"]) as srv:
        resp = _rest(srv.port).get_raw("/x", retry_wait=0)
    assert resp.status_code == 200
    assert srv.attempts >= 2


def test_put_retries_service_unavailable_503():
    # The reported failure was a write (bulk table PUT / dataModel PATCH), not a
    # read. Every verb funnels through _request, so a write hits the same
    # retry_codes branch and must recover from a transient 503 too.
    with FlakyServer(["503", "ok"]) as srv:
        client = REST(
            ClientConfig(
                base_url=f"http://127.0.0.1:{srv.port}",
                timeout=_CLIENT_TIMEOUT,
                retry_wait=0,
            )
        )
        out = client.put("/x", data="{}")
    assert out == {"ok": True}
    assert srv.attempts >= 2


@pytest.fixture
def response_boundary():
    """Synthetic HTTP responses keep response-budget tests independent of sockets."""
    from unittest.mock import patch

    import requests

    trace = []
    replies = []

    def send(method, url, **opts):
        trace.append((method, str(url), opts))
        status, body = replies.pop(0)
        response = requests.Response()
        response.url = str(url)
        response.status_code = status
        response._content = body.encode() if isinstance(body, str) else json.dumps(body).encode()
        return response

    with (
        patch("requests.Session.request", side_effect=send),
        patch("metadata.ingestion.ometa.client.time.sleep") as sleep,
    ):
        yield replies, trace, sleep


def _metadata_client(**overrides):
    from metadata.generated.schema.entity.services.connections.metadata.openMetadataConnection import (
        OpenMetadataConnection,
    )
    from metadata.ingestion.ometa.ometa_api import OpenMetadata

    return OpenMetadata(
        OpenMetadataConnection(
            hostPort="http://localhost:8585/api",
            enableVersionValidation=False,
            securityConfig={"jwtToken": "fake.jwt.token"},
        ),
        additional_client_config_arguments=overrides,
    ).client


@pytest.mark.parametrize("raw", [False, True])
def test_metadata_get_retries_502_with_one_budget_for_mixed_statuses(response_boundary, raw):
    replies, trace, sleep = response_boundary
    replies.extend([(status, {"status": {"code": status}}) for status in [502, 503, 504]])
    replies.append((200, {"ok": True}))
    client = _metadata_client()
    result = (
        client.get_raw("/tables?after=cursor", data={"database": "svc.db"})
        if raw
        else client.get("/tables?after=cursor", data={"database": "svc.db"})
    )
    assert (result.json() if raw else result) == {"ok": True}
    assert len(trace) == 4
    assert all(request == trace[0] for request in trace)
    assert [call.args[0] for call in sleep.call_args_list] == [30, 60, 90]


@pytest.mark.parametrize(
    "body",
    [
        "<html><body>Bad Gateway: error code 502</body></html>",
        {"code": 502, "message": "Bad Gateway"},
        {"status": {"code": 502}},
        {"message": "Bad Gateway"},
        ["code"],
        "",
    ],
)
@pytest.mark.parametrize("raw", [False, True])
def test_metadata_502_exhaustion_preserves_http_status(response_boundary, body, raw):
    import requests

    from metadata.ingestion.ometa.client import APIError

    replies, trace, sleep = response_boundary
    replies.extend([(502, body)] * 4)
    client = _metadata_client()
    if raw:
        assert client.get_raw("/tables").status_code == 502
    else:
        error_type = APIError if isinstance(body, dict) and "code" in body else requests.HTTPError
        with pytest.raises(error_type) as caught:
            client.get("/tables")
        assert caught.value.response.status_code == 502
    assert len(trace) == 4
    assert [call.args[0] for call in sleep.call_args_list] == [30, 60, 90]


@pytest.mark.parametrize("per_call", [False, True])
@pytest.mark.parametrize("raw", [False, True])
def test_metadata_502_zero_budget_sends_once(response_boundary, per_call, raw):
    import requests

    replies, trace, sleep = response_boundary
    replies.append((502, {"status": {"code": 502}}))
    client = _metadata_client(**({} if per_call else {"retry": 0}))
    kwargs = {"retries": 0} if per_call else {}
    if raw:
        assert client.get_raw("/tables", **kwargs).status_code == 502
    else:
        with pytest.raises(requests.HTTPError):
            client.get("/tables", **kwargs)
    assert len(trace) == 1
    sleep.assert_not_called()


@pytest.mark.parametrize("method", ["post", "put", "patch", "delete"])
def test_metadata_writes_gain_no_502_retry(response_boundary, method):
    from metadata.ingestion.ometa.client import APIError

    replies, trace, sleep = response_boundary
    replies.append((502, {"code": 502, "message": "Bad Gateway"}))
    with pytest.raises(APIError):
        getattr(_metadata_client(), method)("/tables", data="{}")
    assert len(trace) == 1
    sleep.assert_not_called()


@pytest.mark.parametrize("method", ["post", "put", "patch", "delete"])
@pytest.mark.parametrize("status", [503, 504])
def test_metadata_writes_keep_existing_response_retries(response_boundary, method, status):
    replies, trace, sleep = response_boundary
    replies.extend([(status, {"code": status}), (200, {"ok": True})])
    assert getattr(_metadata_client(), method)("/tables", data="{}") == {"ok": True}
    assert len(trace) == 2
    sleep.assert_called_once_with(30)


def test_metadata_get_policy_can_be_overridden(response_boundary):
    from metadata.ingestion.ometa.client import APIError

    replies, trace, sleep = response_boundary
    replies.append((502, {"code": 502}))
    with pytest.raises(APIError):
        _metadata_client(get_retry_codes=[]).get("/tables")
    assert len(trace) == 1
    sleep.assert_not_called()


@pytest.mark.parametrize("retry_codes,attempts", [([503, 504], 1), ([502], 2)])
def test_generic_clients_keep_their_explicit_retry_policy(response_boundary, retry_codes, attempts):
    from metadata.ingestion.ometa.client import APIError

    replies, trace, _ = response_boundary
    replies.extend([(502, {"code": 502}), (200, {"ok": True})])
    client = REST(ClientConfig(base_url="http://localhost:8585", retry_codes=retry_codes))
    if attempts == 1:
        with pytest.raises(APIError):
            client.get("/tables")
    else:
        assert client.get("/tables") == {"ok": True}
    assert len(trace) == attempts


def test_metadata_get_limits_remain_cached(response_boundary):
    from metadata.ingestion.ometa.client import LimitsException

    replies, trace, sleep = response_boundary
    replies.append((429, {"code": 429}))
    client = _metadata_client()
    for _ in range(2):
        with pytest.raises(LimitsException):
            client.get("/tables")
    assert len(trace) == 1
    sleep.assert_not_called()


@pytest.mark.parametrize("config_budget,call_budget,attempts", [(1, None, 2), (1, 2, 3)])
def test_metadata_get_respects_explicit_retry_budgets(response_boundary, config_budget, call_budget, attempts):
    from metadata.ingestion.ometa.client import APIError

    replies, trace, sleep = response_boundary
    replies.extend([(502, {"code": 502})] * attempts)
    with pytest.raises(APIError):
        _metadata_client(retry=config_budget).get("/tables", retries=call_budget)
    assert len(trace) == attempts
    assert [call.args[0] for call in sleep.call_args_list] == [30 * i for i in range(1, attempts)]
