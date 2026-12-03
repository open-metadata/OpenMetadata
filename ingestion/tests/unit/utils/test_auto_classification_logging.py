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
"""DEBUG classification stage pairing, gating and observer safety."""

import logging
import re
from concurrent.futures import ThreadPoolExecutor
from contextlib import nullcontext
from datetime import datetime
from unittest.mock import Mock
from uuid import uuid4

import pytest

from metadata.generated.schema.entity.data.table import Table
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.utils import auto_classification_logging as timing
from metadata.utils.auto_classification_logging import AutoClassificationStage, auto_classification_logging, stage


def stage_records(caplog):
    return [
        record.getMessage() for record in caplog.records if record.getMessage().startswith("auto_classification.stage")
    ]


def test_stage_reports_start_before_work_and_monotonic_elapsed(caplog, monkeypatch):
    timestamps = iter([1_000_000_000, 1_001_234_000])
    monkeypatch.setattr(timing, "monotonic_ns", lambda: next(timestamps))
    with (
        caplog.at_level(logging.DEBUG, logger="metadata.Diagnostics"),
        auto_classification_logging(),
        stage(AutoClassificationStage.SAMPLE_FETCH),
    ):
        assert len(stage_records(caplog)) == 1
    start, end = stage_records(caplog)
    operation_id = re.search(r"operation_id=([a-f0-9]{32})", start).group(1)
    timestamp = r"timestamp=\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{3}\+00:00"
    assert re.fullmatch(
        rf"auto_classification.stage start {timestamp} stage=sample_fetch operation_id={operation_id}", start
    )
    assert re.fullmatch(
        rf"auto_classification.stage end {timestamp} stage=sample_fetch operation_id={operation_id} elapsed_ms=1", end
    )


def test_stage_duration_excludes_synchronous_log_and_timestamp_costs(caplog, monkeypatch):
    clock_ns = 0

    class SlowStartHandler(logging.Handler):
        def emit(self, record):
            nonlocal clock_ns
            if record.getMessage().startswith("auto_classification.stage start"):
                clock_ns += 250_000_000

    class SlowWallClock:
        @staticmethod
        def now(tz):
            nonlocal clock_ns
            clock_ns += 100_000_000
            return datetime(2026, 12, 3, tzinfo=tz)

    monkeypatch.setattr(timing, "monotonic_ns", lambda: clock_ns)
    monkeypatch.setattr(timing, "datetime", SlowWallClock)
    handler = SlowStartHandler()
    timing.logger.addHandler(handler)
    try:
        with (
            caplog.at_level(logging.DEBUG, logger="metadata.Diagnostics"),
            auto_classification_logging(),
            stage(AutoClassificationStage.SAMPLE_FETCH),
        ):
            clock_ns += 7_000_000
    finally:
        timing.logger.removeHandler(handler)
    assert stage_records(caplog)[-1].endswith(" elapsed_ms=7")


@pytest.mark.parametrize("enabled,level", [(False, logging.DEBUG), (True, logging.INFO)])
def test_inactive_stages_do_not_log_or_read_the_clock(caplog, monkeypatch, enabled, level):
    def forbidden():
        pytest.fail("Inactive stage touched its timing machinery")

    monkeypatch.setattr(timing, "monotonic_ns", forbidden)
    with caplog.at_level(level, logger="metadata.Diagnostics"):
        if enabled:
            with auto_classification_logging(), stage(AutoClassificationStage.SAMPLE_FETCH):
                pass
        else:
            with stage(AutoClassificationStage.SAMPLE_FETCH):
                pass
    assert stage_records(caplog) == []


def test_nested_stage_pairs_are_distinct_and_exceptions_propagate(caplog):
    error = ValueError("private query value or credential")
    with caplog.at_level(logging.DEBUG, logger="metadata.Diagnostics"):
        with (
            pytest.raises(ValueError) as raised,
            auto_classification_logging(),
            stage(AutoClassificationStage.SAMPLE_FETCH),
            stage(AutoClassificationStage.SAMPLE_QUERY_EXECUTE),
        ):
            raise error
        with stage(AutoClassificationStage.SAMPLE_FETCH):
            pass
    assert raised.value is error
    records = stage_records(caplog)
    assert len(records) == 4
    ids = [re.search(r"operation_id=([a-f0-9]{32})", record).group(1) for record in records]
    assert ids[0] == ids[3]
    assert ids[1] == ids[2]
    assert ids[0] != ids[1]
    assert all(str(error) not in record for record in records)


def test_opt_in_does_not_leak_into_another_thread(caplog):
    def unrelated_work():
        with stage(AutoClassificationStage.CATALOG_LIST):
            pass

    with caplog.at_level(logging.DEBUG, logger="metadata.Diagnostics"), auto_classification_logging():
        with ThreadPoolExecutor(max_workers=1) as executor:
            executor.submit(unrelated_work).result()
        with stage(AutoClassificationStage.SAMPLE_FETCH):
            pass
    assert len(stage_records(caplog)) == 2
    assert all("catalog_list" not in record for record in stage_records(caplog))


@pytest.mark.parametrize("error_type", [ValueError, KeyboardInterrupt])
def test_logging_failure_preserves_work_and_original_exception(monkeypatch, caplog, error_type):
    def fail(*args, **kwargs):
        raise RuntimeError("observer failure")

    with caplog.at_level(logging.DEBUG, logger="metadata.Diagnostics"), auto_classification_logging():
        monkeypatch.setattr(timing.logger, "debug", fail)
        with stage(AutoClassificationStage.SAMPLE_FETCH):
            result = 42
        assert result == 42
        error = error_type("original failure")
        with pytest.raises(error_type) as raised, stage(AutoClassificationStage.SAMPLE_FETCH):
            raise error
        assert raised.value is error
        assert raised.value.__context__ is None
        assert raised.value.__cause__ is None


@pytest.mark.parametrize("enabled", [False, True])
def test_catalog_list_marker_ends_before_discovery_yields(caplog, enabled):
    metadata = object.__new__(OpenMetadata)
    metadata.client = Mock()
    metadata._use_raw_data = False
    metadata.client.get.return_value = {
        "data": [{"id": str(uuid4()), "name": "private_table", "columns": []}],
        "paging": {"total": 1},
    }
    context = auto_classification_logging() if enabled else nullcontext()
    with caplog.at_level(logging.DEBUG, logger="metadata.Diagnostics"), context:
        records = metadata.list_all_entities(Table)
        assert next(records).name.root == "private_table"
        emitted = stage_records(caplog)
        assert len(emitted) == (2 if enabled else 0)
        if enabled:
            assert " end " in emitted[-1]
        assert all("private_table" not in record for record in emitted)
        records.close()
