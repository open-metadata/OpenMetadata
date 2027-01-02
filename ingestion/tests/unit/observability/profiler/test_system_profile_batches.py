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
from concurrent.futures import CancelledError, Future
from datetime import datetime, timezone
from io import BytesIO
from json import loads
from threading import Event, Thread, current_thread
from types import SimpleNamespace
from unittest.mock import Mock
from uuid import uuid4

import pytest
from sqlalchemy import Column, Integer

from metadata.generated.schema.entity.services.connections.database.sqliteConnection import SQLiteConnection
from metadata.ingestion.ometa.mixins.table_mixin import OMetaTableMixin
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.sink.metadata_rest import MetadataRestSink
from metadata.profiler.interface.sqlalchemy.exasol.profiler_interface import ExasolProfilerInterface
from metadata.profiler.metrics.static.count import Count
from metadata.profiler.metrics.static.row_count import RowCount
from metadata.profiler.metrics.system.exasol.system import get_metric_result
from metadata.profiler.metrics.system.system import System
from metadata.profiler.processor.core import Profiler
from metadata.profiler.processor.processor import ProfilerProcessor
from metadata.profiler.source.model import ProfilerSourceAndEntity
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


def make_record(
    client,
    events,
    *,
    thread_count=1,
    timeout_seconds=43200,
    metrics=(System, RowCount),
    collector=None,
    table_gate=None,
    columns=(),
    fail_catalog_at=None,
):
    class SourceInterface(ExasolProfilerInterface):
        catalog_calls = 0

        def set_catalog(self, session):
            self.catalog_calls += 1
            if self.catalog_calls == fail_catalog_at:
                raise RuntimeError("catalog unavailable")

        def get_columns(self):
            return columns

        def _compute_table_metrics(self, *args, **kwargs):
            if table_gate is not None:
                assert table_gate.wait(timeout=15)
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
    return ProfilerSourceAndEntity.model_construct(entity=client.table, profiler_source=source)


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


@pytest.mark.parametrize("metrics", [(System,), (System, System)])
def test_system_only_publishes_without_empty_table_write(base_table, metrics):
    client = ProfileClient(base_table)
    assert not profile(client, events(1), metrics=metrics)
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

    processor.source_config.timeoutSeconds = 1
    record = make_record(client, list(events(1)), timeout_seconds=1)

    def records():
        try:
            for index in range(55):
                client.table = base_table.model_copy(update={"id": type(base_table.id)(root=uuid4())})
                expected_ids.append(str(client.table.id.root))
                yield record.model_copy(update={"entity": client.table})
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
    assert client.completed == [1] * 54
    assert len(client.table_writes) == 55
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


def test_empty_system_only_is_a_successful_no_op(base_table):
    client = ProfileClient(base_table)
    assert not profile(client, iter(()), metrics=(System,), columns=[Column("id", Integer)])
    assert not client.batches
    assert not client.completed
    assert not client.table_writes


def test_failed_system_only_publication_is_not_counted_as_success(base_table):
    client = ProfileClient(base_table)
    response = create_processor(client).run(make_record(client, events(1), metrics=(System,)))
    sink = MetadataRestSink.create({}, client)

    def unavailable(*args, **kwargs):
        raise TimeoutError("publication failed")

    client.put = unavailable
    assert sink.run(response) is None
    assert len(sink.status.failures) == 1
    assert "publication failed" in sink.status.failures[0].error
    assert not sink.status.records


def test_cancellation_stops_before_next_cursor_read(base_table):
    client = ProfileClient(base_table)
    stop = Event()

    def cursor():
        stop.set()
        yield from events(1)
        pytest.fail("cursor advanced after cancellation")

    with pytest.raises(CancelledError):
        client.stage_system_profiles(base_table, cursor(), stop=stop)
    assert not client.batches


def test_ordinary_timeout_abandons_concurrent_upload(base_table):
    client = ProfileClient(base_table)
    processor = create_processor(client)
    release = Event()
    started = Event()
    workers = []
    put = client.put

    def blocked_put(path, **kwargs):
        if path.endswith("/0"):
            workers.append(current_thread())
            started.set()
            assert release.wait(timeout=15)
        return put(path, **kwargs)

    client.put = blocked_put
    record = make_record(client, events(1001), thread_count=2, timeout_seconds=1, table_gate=release)
    caller = Thread(target=processor.run, args=(record,))
    caller.start()
    try:
        assert started.wait(timeout=5)
        caller.join(timeout=4)
        assert not caller.is_alive()
        assert processor.status.failures
    finally:
        release.set()
        caller.join(timeout=5)
        for worker in workers:
            worker.join(timeout=5)

    assert client.batches == [list(events(500))]
    assert not client.completed


def test_unavailable_temporary_storage_waits_and_runs_scan_inline(base_table, monkeypatch):
    client = ProfileClient(base_table)
    processor = create_processor(client)
    sink = MetadataRestSink.create({}, client)
    release = Event()
    put = client.put
    uploads = []

    def blocked_put(path, **kwargs):
        if path.endswith("/0"):
            uploads.append(path)
            assert release.wait(timeout=15)
            return 0
        return put(path, **kwargs)

    def unavailable():
        release.set()
        raise OSError("no space left on device")

    client.put = blocked_put
    monkeypatch.setattr("metadata.profiler.processor.processor.TemporaryFile", unavailable)
    try:
        for _ in range(2):
            sink.run(processor.run(make_record(client, events(1), timeout_seconds=1)))
        assert release.is_set()
    finally:
        release.set()
        processor.close()

    assert len(uploads) == 2
    assert len(client.table_writes) == 2
    assert client.completed == [1]
    assert len(processor.status.failures) == 1
    assert "timed out" in processor.status.failures[0].error


def test_system_setup_failure_preserves_ordinary_metrics(base_table):
    client = ProfileClient(base_table)
    failures = profile(client, events(1), fail_catalog_at=2)
    assert "catalog unavailable" in failures[0].error
    assert [write["tableProfile"]["rowCount"] for write in client.table_writes] == [1]
    assert not client.batches
    assert not client.completed


@pytest.mark.parametrize("unreadable", [True, False])
def test_damaged_snapshot_does_not_block_other_scans(base_table, monkeypatch, unreadable):
    class DamagedFile(BytesIO):
        def readline(self):
            if unreadable:
                raise OSError("read failed")
            if self.tell() == 0:
                super().readline()
                return b"broken snapshot"
            return super().readline()

        def close(self):
            super().close()
            raise OSError("close failed")

    files = [DamagedFile(), BytesIO()]
    monkeypatch.setattr("metadata.profiler.processor.processor.TemporaryFile", iter(files).__next__)
    client = ProfileClient(base_table)
    processor = create_processor(client)
    blocked = Future()
    processor._pending.add(blocked)
    first = make_record(client, list(events(1)))
    fqn_type = type(base_table.fullyQualifiedName)
    first_b_table = base_table.model_copy(update={"fullyQualifiedName": fqn_type(root="service.db.schema.table_b")})
    first_b = first.model_copy(update={"entity": first_b_table})
    second = make_record(client, list(events(1)))
    for record in (first, first_b, second):
        assert processor.run(record).profile.tableProfile.rowCount == 1
    blocked.set_result(None)
    responses = []
    for response in processor.drain_system_profiles(wait=True):
        responses.append(response)
        client.batches.clear()
    assert len(responses) == (1 if unreadable else 2)
    assert all(response.system_profile_scan.batch_count == 1 for response in responses)
    assert all(file.closed for file in files)
    if unreadable:
        assert [failure.name for failure in processor.status.failures] == [
            base_table.fullyQualifiedName.root,
            first_b_table.fullyQualifiedName.root,
        ]
    else:
        assert len(processor.status.failures) == 1
        assert processor.status.failures[0].name == base_table.fullyQualifiedName.root


def test_unreadable_spool_reports_untracked_count_past_fqn_cap(base_table, monkeypatch):
    class UnreadableFile(BytesIO):
        def readline(self):
            raise OSError("read failed")

    monkeypatch.setattr("metadata.profiler.processor.processor.MAX_TRACKED_DEFERRED_FQNS", 1)
    monkeypatch.setattr("metadata.profiler.processor.processor.TemporaryFile", UnreadableFile)
    client = ProfileClient(base_table)
    processor = create_processor(client)
    blocked = Future()
    processor._pending.add(blocked)
    source_record = make_record(client, list(events(1)))
    fqn_type = type(base_table.fullyQualifiedName)
    tables = [
        base_table.model_copy(update={"fullyQualifiedName": fqn_type(root=f"service.db.schema.t{i}")}) for i in range(3)
    ]
    for table in tables:
        assert processor.run(source_record.model_copy(update={"entity": table})).profile.tableProfile.rowCount == 1
    blocked.set_result(None)
    assert not list(processor.drain_system_profiles(wait=True))
    assert len(processor.status.failures) == 2
    assert processor.status.failures[0].name == "service.db.schema.t0"
    assert processor.status.failures[1].name == "System profile"
    assert "2 additional pending scans" in processor.status.failures[1].error


def test_close_waits_for_futures_added_after_close_starts(base_table):
    client = ProfileClient(base_table)
    record = make_record(client, list(events(1)))
    runner = record.profiler_source.get_profiler_runner(base_table, None)
    interface = runner.profiler_interface
    disposals = []
    original_dispose = interface.connection.pool.dispose
    interface.connection.pool.dispose = lambda: (disposals.append(True), original_dispose())

    first = Future()
    second = Future()
    interface.pending_staging.append(first)
    interface.close()
    assert not disposals

    interface.pending_staging.append(second)
    first.set_result(None)
    assert not disposals

    second.set_result(None)
    assert disposals == [True]


def test_process_deferred_system_raises_when_no_system_metrics(base_table):
    client = ProfileClient(base_table)
    record = make_record(client, list(events(1)), metrics=(RowCount,))
    runner = record.profiler_source.get_profiler_runner(base_table, None)
    try:
        with pytest.raises(RuntimeError, match="No system metric available for deferred scan"):
            runner.process_deferred_system()
    finally:
        runner.close()


def test_unrelated_failures_do_not_mask_incomplete_deferred_scan(base_table):
    client = ProfileClient(base_table)
    record = make_record(client, list(events(1)), metrics=(System,))
    runner = record.profiler_source.get_profiler_runner(base_table, None)
    try:
        runner.profiler_interface.status.failed_profiler("ordinary column metric failed")

        def incomplete_with_late_worker_failure(_metrics):
            runner.profiler_interface.status.failed_profiler("late failure from earlier worker")
            return {}

        runner.profiler_interface.get_all_metrics = incomplete_with_late_worker_failure
        with pytest.raises(RuntimeError, match="Deferred system scan did not complete"):
            runner.process_deferred_system()
    finally:
        runner.close()


def test_inline_deferred_fallback_exception_preserves_ordinary_profile(base_table, monkeypatch):
    blocked = Future()

    def unavailable():
        blocked.set_result(None)
        raise OSError("no space left on device")

    monkeypatch.setattr("metadata.profiler.processor.processor.TemporaryFile", unavailable)
    client = ProfileClient(base_table)
    processor = create_processor(client)
    processor._pending.add(blocked)
    record = make_record(client, list(events(1)))
    original_get_runner = record.profiler_source.get_profiler_runner

    def get_runner_with_failing_deferred(entity, config):
        runner = original_get_runner(entity, config)
        runner.process_deferred_system = Mock(side_effect=RuntimeError("inline deferred scan boom"))
        return runner

    record.profiler_source.get_profiler_runner = get_runner_with_failing_deferred
    response = processor.run(record)
    assert response is not None
    assert response.profile is not None
    assert response.profile.tableProfile.rowCount == 1
    assert response.system_profile_scan is None
    assert len(processor.status.failures) == 1
    assert processor.status.failures[0].name == base_table.fullyQualifiedName.root
    assert "inline deferred scan boom" in processor.status.failures[0].error


def test_failed_ordinary_processing_does_not_queue_a_scan(base_table):
    client = ProfileClient(base_table)
    processor = create_processor(client)
    blocked = Future()
    processor._pending.add(blocked)
    assert processor.run(make_record(client, events(1), fail_catalog_at=1)) is None
    blocked.set_result(None)
    assert not list(processor.drain_system_profiles(wait=True))
    assert not client.batches
    assert len(processor.status.failures) == 1
    assert "catalog unavailable" in processor.status.failures[0].error


def test_partial_ordinary_profile_still_queues_a_scan(base_table):
    client = ProfileClient(base_table)
    processor = create_processor(client)
    blocked = Future()
    processor._pending.add(blocked)
    record = make_record(
        client, events(1), metrics=(System, RowCount, Count), columns=[Column("foo", Integer)], fail_catalog_at=2
    )

    assert processor.run(record).profile.tableProfile.rowCount == 1
    assert not client.batches
    blocked.set_result(None)
    (response,) = processor.drain_system_profiles(wait=True)
    assert response.system_profile_scan.batch_count == 1
    assert client.batches == [list(events(1))]
    assert len(processor.status.failures) == 1
    assert "catalog unavailable" in processor.status.failures[0].error


@pytest.mark.parametrize("fail_setup", [False, True])
def test_deferred_system_only_distinguishes_empty_from_failed(base_table, fail_setup):
    client = ProfileClient(base_table)
    processor = create_processor(client)
    blocked = Future()
    processor._pending.add(blocked)
    record = make_record(client, [], metrics=(System,), fail_catalog_at=1 if fail_setup else None)
    assert processor.run(record) is None
    blocked.set_result(None)
    assert not list(processor.drain_system_profiles(wait=True))
    if fail_setup:
        assert "catalog unavailable" in processor.status.failures[0].error
    else:
        assert not processor.status.failures
    assert not client.batches
    assert not client.completed
