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
"""Paired DEBUG timing markers scoped to auto-classification execution.

These records are a short-term measure for auto-classification. The intent is to
replace them with structured stage logging shared across ingestion workflows.
See ADR:2026-12-03-auto-classification-stage-markers for the payload and timing contract.
"""

import logging
from collections.abc import Iterator
from contextlib import contextmanager, suppress
from contextvars import ContextVar
from datetime import datetime, timezone
from enum import Enum
from time import monotonic_ns
from uuid import uuid4

from metadata.utils.logger import Loggers, diag_logger

logger = diag_logger()
_worker: ContextVar[int | None] = ContextVar("auto_classification_worker", default=None)
_enabled: ContextVar[bool] = ContextVar("auto_classification_stage_logging", default=False)


class AutoClassificationStage(str, Enum):
    SOURCE_CONNECTION = "source_connection"
    CLASSIFIER_SETUP = "classifier_setup"
    CATALOG_LIST = "catalog_list"
    SAMPLE_FETCH = "sample_fetch"
    SAMPLE_QUERY_AND_FETCH = "sample_query_and_fetch"
    SAMPLE_QUERY_EXECUTE = "sample_query_execute"
    SAMPLE_QUERY_FETCH = "sample_query_fetch"
    SAMPLE_PREPARE = "sample_prepare"
    ASSET_CLASSIFICATION = "asset_classification"
    CATALOG_SAMPLE_WRITE = "catalog_sample_write"
    CATALOG_TAG_WRITE = "catalog_tag_write"


@contextmanager
def auto_classification_logging() -> Iterator[None]:
    token = _enabled.set(True)
    try:
        yield
    finally:
        _enabled.reset(token)


@contextmanager
def stage(name: AutoClassificationStage) -> Iterator[None]:
    """Time a fixed stage while preserving workflow and logger failure behavior."""
    if not _enabled.get() or not logger.isEnabledFor(logging.DEBUG):
        yield
        return
    try:
        operation_id = uuid4().hex
        logger.debug(
            "auto_classification.stage start timestamp=%s stage=%s operation_id=%s",
            datetime.now(timezone.utc).isoformat(timespec="milliseconds"),
            name.value,
            operation_id,
        )
        started = monotonic_ns()
    except Exception:
        pass
    else:
        try:
            yield
        finally:
            with suppress(Exception):
                elapsed_ms = (monotonic_ns() - started) // 1_000_000
                logger.debug(
                    "auto_classification.stage end timestamp=%s stage=%s operation_id=%s elapsed_ms=%d",
                    datetime.now(timezone.utc).isoformat(timespec="milliseconds"),
                    name.value,
                    operation_id,
                    elapsed_ms,
                )
        return
    yield


class _WorkerLogFilter(logging.Filter):
    def filter(self, record: logging.LogRecord) -> bool:
        worker = _worker.get()
        if worker is not None and not hasattr(record, "classification_worker"):
            record.classification_worker = worker
            record.msg = f"worker={worker} {record.msg}"
        return True


@contextmanager
def classification_worker_logs() -> Iterator[None]:
    """Label records before the existing console and stream handlers format them."""
    worker_filter = _WorkerLogFilter()
    loggers = [logging.getLogger(name.value) for name in Loggers]
    for target in loggers:
        target.addFilter(worker_filter)
    try:
        yield
    finally:
        for target in loggers:
            target.removeFilter(worker_filter)


@contextmanager
def classification_worker(worker_id: int) -> Iterator[None]:
    token = _worker.set(worker_id)
    try:
        with auto_classification_logging():
            yield
    finally:
        _worker.reset(token)
