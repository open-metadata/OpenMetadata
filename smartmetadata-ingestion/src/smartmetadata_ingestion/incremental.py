# Copyright 2026 SmartMetadata authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0

"""Incremental metadata extraction: engine scope and run-window resolution.

Behavior spec, clean-room from official (pin a3012259ca)
``ingestion/src/metadata/ingestion/source/database/
incremental_metadata_extraction.py``:

- Incremental extraction exists only on BigQuery, Redshift, Snowflake
  and UnityCatalog. Every other engine ignores
  ``incremental.enabled=true`` and runs a full extraction. BigQuery is
  out of scope here: the product has no BigQuery source at all, so the
  engine gate below lists only the three engines the product can run.
- The run window is derived from the pipeline's own run history: the
  last successful run inside ``lookbackDays``, minus
  ``safetyMarginDays``. No usable history — or any failure while
  resolving it — means a full extraction, never a failed run.
"""

from __future__ import annotations

import logging
import traceback
from collections.abc import Callable
from dataclasses import dataclass
from datetime import datetime, timezone
from typing import Any

from smartmetadata_ingestion.config import IncrementalConfig
from smartmetadata_ingestion.pipeline_status import now_ms

logger = logging.getLogger(__name__)

MILLISECONDS_IN_ONE_DAY = 24 * 60 * 60 * 1000

# Official incremental engines the product can run. BigQuery is
# official too, but the product has no BigQuery source: its
# incremental path lands with the BigQuery source, never alone.
INCREMENTAL_ENGINES: frozenset[str] = frozenset(
    {"snowflake", "redshift", "unitycatalog"}
)


@dataclass(frozen=True, slots=True)
class ResolvedIncremental:
    """The resolved incremental state for one metadata run.

    ``enabled`` is False for a full extraction (flag off, unsupported
    engine, no usable run history, or any resolution failure).
    ``start_timestamp_ms`` is the watermark: only changes at or after
    it are ingested.
    """

    enabled: bool = False
    start_timestamp_ms: int | None = None

    @property
    def start_datetime_utc(self) -> datetime | None:
        if self.start_timestamp_ms:
            return datetime.fromtimestamp(
                self.start_timestamp_ms / 1000, timezone.utc
            )
        return None


def resolve_incremental(
    schema: IncrementalConfig | None,
    *,
    pipeline_fqn: str | None,
    status_reader: Callable[[str, int, int], list[dict[str, Any]] | None],
) -> ResolvedIncremental:
    """Resolve the incremental window from the pipeline's run history.

    Mirrors official ``IncrementalConfigCreator.create``: without a
    configured, enabled flag and a pipeline name there is no window to
    resolve; without a successful run inside ``lookbackDays`` there is
    nothing to increment from; any failure resolves to a full
    extraction. ``status_reader`` is
    ``(pipeline_fqn, start_ms, end_ms) -> statuses | None``.
    """
    try:
        if not schema or not schema.enabled or not pipeline_fqn:
            return ResolvedIncremental(enabled=False)

        end_ms = now_ms()
        start_ms = end_ms - schema.lookback_days * MILLISECONDS_IN_ONE_DAY
        statuses = status_reader(pipeline_fqn, start_ms, end_ms)
        if not statuses:
            return ResolvedIncremental(enabled=False)

        last_success_ms = _last_success_timestamp(statuses)
        if not last_success_ms:
            return ResolvedIncremental(enabled=False)

        return ResolvedIncremental(
            enabled=True,
            start_timestamp_ms=last_success_ms
            - schema.safety_margin_days * MILLISECONDS_IN_ONE_DAY,
        )
    except Exception as exc:
        logger.debug(traceback.format_exc())
        logger.info(
            "Couldn't resolve the incremental window due to %s. "
            "Proceeding with full extraction.",
            exc,
        )
        return ResolvedIncremental(enabled=False)


def _last_success_timestamp(statuses: list[dict[str, Any]]) -> int | None:
    """The latest ``startDate`` among successful runs, or None."""
    successes = [
        int(status["startDate"])
        for status in statuses
        if status.get("pipelineState") == "success"
        and status.get("startDate") is not None
    ]
    return max(successes) if successes else None
