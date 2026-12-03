#  Copyright 2026 Collate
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
Mask registered secret values in every log record of the process.

`custom_pydantic` registers each secret value a model holds or resolves. The first registration
installs a log record factory, so every record created afterwards, by any logger and whichever
handlers are attached to it now or later, carries masked text in its message, its traceback and
its stack. Imports only the standard library: `custom_pydantic` sits below the generated models.
ADR:2026-12-02-ingestion-logs-mask-every-registered-secret-value
"""

import json
import logging
import os
import re
import threading
from collections import OrderedDict
from urllib.parse import quote, quote_plus

SECRET_MASK = "**********"
MIN_MASKED_LENGTH = 5
MAX_REGISTERED_SECRETS = 1000


def _spellings(value: str) -> set[str]:
    """The ways a value is written into logs: as is, URL-encoded inside a connection URL, and
    escaped inside a JSON document or a Python repr (a private key's newlines become `\\n`)."""
    return {
        value,
        quote(value),
        quote(value, safe=""),
        quote_plus(value),
        json.dumps(value)[1:-1],
        repr(value)[1:-1],
    }


class _Registry:
    """The values to mask, and the pattern that finds them.

    Compiling is linear in the number of values, so it waits for the next record: parsing a config
    or an API response registers values in bursts, and a burst then compiles once.
    """

    def __init__(self) -> None:
        self.lock = threading.Lock()
        self.values: OrderedDict[str, None] = OrderedDict()
        self.pattern: re.Pattern | None = None
        self.stale = False
        self.factory_installed = False

    def add(self, value: str) -> None:
        """Register a value, or mark a registered one as the most recently used, so the cap drops
        the value registered or read longest ago and never one the process keeps reading."""
        with self.lock:
            if value in self.values:
                self.values.move_to_end(value)
            else:
                self.values[value] = None
                if len(self.values) > MAX_REGISTERED_SECRETS:
                    self.values.popitem(last=False)
                self.stale = True

    def clear(self) -> None:
        with self.lock:
            self.values.clear()
            self.pattern = None
            self.stale = False

    def current_pattern(self) -> re.Pattern | None:
        if self.stale:
            with self.lock:
                if self.stale:
                    spellings = {spelling for value in self.values for spelling in _spellings(value)}
                    # Longest first, so a value never leaves the tail of a longer one it is a prefix of.
                    alternatives = sorted(spellings, key=len, reverse=True)
                    self.pattern = re.compile("|".join(map(re.escape, alternatives))) if alternatives else None
                    self.stale = False
        return self.pattern

    def install_record_factory(self) -> None:
        """A record factory instead of a filter on each handler: Airflow, the CLI and the container
        entrypoints add and replace handlers after startup, and a logger with `propagate=False`
        never reaches the root handlers, but every record of the process is created by the factory."""
        with self.lock:
            if not self.factory_installed:
                previous = logging.getLogRecordFactory()

                def masking_record_factory(*args, **kwargs) -> logging.LogRecord:
                    record = previous(*args, **kwargs)
                    try:
                        mask_record(record)
                    except Exception:  # pylint: disable=broad-except
                        _withhold(record)
                    return record

                logging.setLogRecordFactory(masking_record_factory)
                self.factory_installed = True

    def reset_lock_after_fork(self) -> None:
        """A fork taken while another thread held the lock would leave the child unable to register."""
        self.lock = threading.Lock()


_REGISTRY = _Registry()

if hasattr(os, "register_at_fork"):
    os.register_at_fork(after_in_child=_REGISTRY.reset_lock_after_fork)


def register_secret(value: object) -> None:
    """Mask `value` in every log record created from now on in this process.

    Values shorter than MIN_MASKED_LENGTH are ignored: masking every `abc` or `1234` in the logs
    would hide far more than the secret. Past MAX_REGISTERED_SECRETS the value least recently
    registered or read again is dropped.
    """
    if isinstance(value, str) and len(value) >= MIN_MASKED_LENGTH:
        _REGISTRY.add(value)
        if not _REGISTRY.factory_installed:
            _REGISTRY.install_record_factory()


def clear_registered_secrets() -> None:
    """Forget every registered value. For tests, which share one process across many configs."""
    _REGISTRY.clear()


def mask_secrets(text: str) -> str:
    pattern = _REGISTRY.current_pattern()
    return text if pattern is None else pattern.sub(SECRET_MASK, text)


def _masked_or_none(pattern: re.Pattern, text: str) -> str | None:
    masked, count = pattern.subn(SECRET_MASK, text)
    return masked if count else None


def mask_record(record: logging.LogRecord) -> None:
    """Mask a record in place. A record with no registered value in it is left untouched, so its
    `msg`, `args` and `exc_info` keep their usual shape for every handler."""
    pattern = _REGISTRY.current_pattern()
    if pattern is None:
        return
    _mask_message(pattern, record)
    if record.exc_info and record.exc_info[0] is not None:
        masked = _masked_or_none(pattern, record.exc_text or logging.Formatter().formatException(record.exc_info))
        if masked is not None:
            # The formatter prints exc_text as is. Dropping exc_info keeps a handler that formats
            # the exception object itself from printing the value again.
            record.exc_text = masked
            record.exc_info = None
    if record.stack_info:
        record.stack_info = pattern.sub(SECRET_MASK, record.stack_info)


def _mask_message(pattern: re.Pattern, record: logging.LogRecord) -> None:
    try:
        message = record.getMessage()
    except Exception:  # pylint: disable=broad-except
        # The handler reports a bad format string with the raw msg and args, so mask those.
        record.msg = pattern.sub(SECRET_MASK, _printable(record.msg))
        record.args = tuple(pattern.sub(SECRET_MASK, _printable(arg)) for arg in _args_tuple(record.args))
        return
    masked = _masked_or_none(pattern, message)
    if masked is not None:
        record.msg = masked
        record.args = None


def _args_tuple(args) -> tuple:
    if args is None:
        return ()
    return args if isinstance(args, tuple) else (args,)


def _printable(value: object) -> str:
    try:
        return str(value)
    except Exception:  # pylint: disable=broad-except
        return f"<unprintable {type(value).__name__}>"


def _withhold(record: logging.LogRecord) -> None:
    """Masking must never make a log call raise, nor let an unchecked record through."""
    record.msg = "A log record was withheld: it could not be checked for secret values"
    record.args = None
    record.exc_info = None
    record.exc_text = None
    record.stack_info = None
