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
from datetime import datetime, timezone
from json import loads
from threading import Event, current_thread
from types import SimpleNamespace
from unittest.mock import Mock
from uuid import uuid4

import pytest

from metadata.generated.schema.entity.services.connections.database.sqliteConnection import SQLiteConnection
from metadata.ingestion.ometa.mixins.table_mixin import OMetaTableMixin
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.sink.metadata_rest import MetadataRestSink
from metadata.profiler.interface.sqlalchemy.exasol.profiler_interface import ExasolProfilerInterface
from metadata.profiler.metrics.static.row_count import RowCount
from metadata.profiler.metrics.system.exasol.system import get_metric_result
from metadata.profiler.metrics.system.system import System
from metadata.profiler.processor.core import Profiler
from metadata.profiler.processor.processor import ProfilerProcessor
from metadata.workflow.profiler import ProfilerWorkflow


class ProfileClient(OMetaTableMixin):
    get_suffix = staticmethod(OpenMetadata.get_suffix)

    def __init__(self, table):
        self.client = self
        self.table = table
        self.batches = []
        self.table_writes = []
        self.completed = []

    def put(self, path, data=None, json=None):
        if path.endswith("/tableProfile"):
            self.table_writes.append(loads(data))
            return self.table.model_dump()
        if "/complete?" in path:
            count = int(path.split("=")[-1])
            self.completed.append(count)
            return count
        index = int(path.split("/")[-1])
        assert index == len(self.batches)
        self.batches.append(json)
        return index


class Dataset:
    __tablename__ = "foo"
    __table__ = SimpleNamespace(name="foo")


def make_record(client, events, *, thread_count=1, timeout_seconds=43200, metrics=(System, RowCount), collector=None):
    class SourceInterface(ExasolProfilerInterface):
        def get_columns(self):
            return []

        def _compute_table_metrics(self, *args, **kwargs):
            return {"rowCount": 1}

    class CursorCollector:
        def __init__(self, session, runner, window):
            self.session = session

        def get_system_metrics(self):
            if isinstance(events, list):
                return events
            connection = self.session.connection()

            def read_cursor():
                for event in events:
                    assert not connection.closed
                    yield event

            return read_cursor()

    sampler = SimpleNamespace(
        raw_dataset=Dataset,
        get_dataset=lambda **_: Dataset,
        partition_details=None,
        sample_query=None,
        _sample_config=None,
    )

    def get_profiler_runner(entity, _config):
        interface = SourceInterface(
            SQLiteConnection(databaseMode=":memory:?check_same_thread=False"),
            client,
            entity,
            None,
            sampler,
            thread_count=thread_count,
            timeout_seconds=timeout_seconds,
        )
        interface.system_metrics_class = collector or CursorCollector
        source.interface = interface
        return Profiler(*metrics, profiler_interface=interface)

    source = SimpleNamespace(get_profiler_runner=get_profiler_runner)
    return SimpleNamespace(entity=client.table, profiler_source=source)


def profile(client, events, sink_type="metadata-rest", **kwargs):
    processor = create_processor(client, sink_type)
    response = processor.run(make_record(client, events, **kwargs))
    if response is None:
        return processor.status.failures
    sink = MetadataRestSink.create({}, client)
    sink.run(response)
    return processor.status.failures + sink.status.failures


def create_processor(client, sink_type="metadata-rest"):
    return ProfilerProcessor.create(
        {
            "source": {"type": "sqlite", "serviceName": "test", "sourceConfig": {"config": {"type": "Profiler"}}},
            "processor": {"type": "orm-profiler", "config": {}},
            "sink": {"type": sink_type, "config": {}},
            "workflowConfig": {"openMetadataServerConfig": {"hostPort": "http://localhost:8585/api"}},
        },
        client,
    )


def events(count):
    for index in range(count):
        yield {"timestamp": 1700000000000 + index, "operation": "INSERT", "rowsAffected": index}


@pytest.mark.parametrize("sink_type", ["metadata-rest", "metadata_rest"])
def test_lazy_scan_waits_for_each_batch_before_reading_more(base_table, sink_type):
    client = ProfileClient(base_table)

    def lazy():
        for index, event in enumerate(events(1003)):
            if index % 500 == 0:
                assert len(client.batches) == index // 500
            yield event

    assert not profile(client, lazy(), sink_type)
    assert [len(batch) for batch in client.batches] == [500, 500, 3]
    assert [row for batch in client.batches for row in batch] == list(events(1003))
    assert client.completed == [3]
    assert len(client.table_writes) == 1
    assert not client.table_writes[0].get("systemProfile")


def test_system_only_publishes_without_empty_table_write(base_table):
    client = ProfileClient(base_table)
    assert not profile(client, events(1), metrics=(System,))
    assert client.batches == [list(events(1))]
    assert client.completed == [1]
    assert not client.table_writes


def test_timed_out_collector_keeps_worker_connection_until_exit(base_table):
    client = ProfileClient(base_table)
    release = Event()
    workers = []
    connections = []
    results = []

    class BlockingCollector:
        def __init__(self, session, runner, window):
            self.connection = session.connection()

        def get_system_metrics(self):
            workers.append(current_thread())
            connections.append(self.connection)
            assert release.wait(timeout=15)
            results.append(self.connection.exec_driver_sql("SELECT 1").scalar())
            return events(1)

    try:
        failures = profile(client, None, collector=BlockingCollector, timeout_seconds=1)
        assert "timed out" in failures[0].error
        assert len(client.table_writes) == 1
        assert not connections[0].closed
    finally:
        release.set()
        for worker in workers:
            worker.join(timeout=15)

    assert results == [1]
    assert connections[0].closed
    assert not client.batches
    assert not client.completed


def test_blocked_upload_defers_later_scans_without_repeating_table_writes(base_table):
    client = ProfileClient(base_table)
    processor = create_processor(client)
    sink = MetadataRestSink.create({}, client)
    release = Event()
    uploads = []
    expected_ids = []
    put = client.put

    def blocked_put(path, **kwargs):
        if path.endswith("/0"):
            uploads.append(path.split("/systemProfile/")[0].split("/")[-1])
            assert release.wait(timeout=15)
            return 0
        return put(path, **kwargs)

    def records():
        try:
            for index in range(4):
                client.table = base_table.model_copy(update={"id": type(base_table.id)(root=uuid4())})
                expected_ids.append(str(client.table.id.root))
                yield make_record(client, events(1), timeout_seconds=1)
                assert len(client.table_writes) == index + 1
                assert len(uploads) == 1
        finally:
            release.set()

    client.put = blocked_put
    workflow = ProfilerWorkflow.__new__(ProfilerWorkflow)
    workflow.source = SimpleNamespace(run=records)
    workflow.steps = (processor, sink)
    workflow.execute_internal()

    assert uploads == expected_ids
    assert client.completed == [1, 1, 1]
    assert len(client.table_writes) == 4
    assert len(processor.status.failures) == 1
    assert "timed out" in processor.status.failures[0].error


def test_empty_scan_writes_only_table_profile(base_table):
    client = ProfileClient(base_table)
    assert not profile(client, iter(()))
    assert not client.batches
    assert not client.completed
    assert len(client.table_writes) == 1


def test_exasol_list_collector(base_table):
    client = ProfileClient(base_table)
    rows = [Mock(table_name="foo", start_time=datetime(2024, 1, 1, tzinfo=timezone.utc), query_type="INSERT", rows=7)]
    assert not profile(client, get_metric_result(rows, "foo"))
    assert client.batches == [[{"operation": "INSERT", "timestamp": 1704067200000, "rowsAffected": 7}]]
    assert client.completed == [1]


@pytest.mark.parametrize("response_lost", [False, True])
def test_failed_batch_stops_scan_and_replay_starts_at_zero(base_table, response_lost):
    client = ProfileClient(base_table)
    put = client.put

    def fail_second(path, **kwargs):
        if path.endswith("/1"):
            if response_lost:
                put(path, **kwargs)
            raise TimeoutError("batch failed")
        return put(path, **kwargs)

    client.put = fail_second
    failures = profile(client, events(1003))
    assert "batch failed" in failures[0].error
    assert len(client.batches) == (2 if response_lost else 1)
    assert not client.completed
    assert len(client.table_writes) == 1
    replay = ProfileClient(base_table)
    assert not profile(replay, events(1003))
    assert [row for batch in replay.batches for row in batch] == list(events(1003))
    assert replay.completed == [3]


def test_late_batch_is_not_published_and_preserves_ordinary_profile(base_table):
    client = ProfileClient(base_table)
    put = client.put
    release = Event()
    worker = None

    def slow_batch(path, **kwargs):
        nonlocal worker
        if path.endswith("/0"):
            worker = current_thread()
            assert release.wait(timeout=15)
        return put(path, **kwargs)

    client.put = slow_batch
    source = events(1003)
    try:
        failures = profile(client, source, thread_count=1, timeout_seconds=1)
    finally:
        release.set()
        if worker is not None:
            worker.join(timeout=15)

    assert worker is not None and not worker.is_alive()
    assert "system" in failures[0].error.lower()
    assert "timed out" in failures[0].error
    assert client.batches == [list(events(500))]
    assert next(source)["rowsAffected"] == 500
    assert not client.completed
    assert len(client.table_writes) == 1
    assert client.table_writes[0]["tableProfile"]["rowCount"] == 1
    assert not client.table_writes[0].get("systemProfile")


@pytest.mark.parametrize("collected", [0, 501])
def test_interrupted_collector_preserves_ordinary_profile(base_table, collected):
    client = ProfileClient(base_table)

    def interrupted():
        yield from events(collected)
        raise RuntimeError("scan interrupted")

    failures = profile(client, interrupted())
    assert "scan interrupted" in failures[0].error
    assert len(client.batches) == collected // 500
    assert not client.completed
    assert len(client.table_writes) == 1
    assert client.table_writes[0]["tableProfile"]["rowCount"] == 1
    assert not client.table_writes[0].get("systemProfile")


def test_lost_publication_acknowledgement_is_reported_by_sink(base_table):
    client = ProfileClient(base_table)
    put = client.put

    def lose_response(path, **kwargs):
        result = put(path, **kwargs)
        return None if "/complete?" in path else result

    client.put = lose_response
    failures = profile(client, events(1))
    assert "Missing acknowledgement" in failures[0].error
    assert client.completed == [1]
    assert len(client.table_writes) == 1
    assert client.table_writes[0]["tableProfile"]["rowCount"] == 1
    assert not client.table_writes[0].get("systemProfile")


def test_publication_and_ordinary_write_failures_are_both_reported(base_table):
    client = ProfileClient(base_table)
    put = client.put

    def fail_writes(path, **kwargs):
        if path.endswith("/tableProfile"):
            raise TimeoutError("ordinary write failed")
        if "/complete?" in path:
            raise TimeoutError("publication failed")
        return put(path, **kwargs)

    client.put = fail_writes
    failures = profile(client, events(1))
    assert any("publication failed" in failure.error for failure in failures)
    assert any("ordinary write failed" in failure.error for failure in failures)
