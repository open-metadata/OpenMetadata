# Copyright 2026 SmartMetadata authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0

from __future__ import annotations

import logging

import pytest

from smartmetadata_ingestion.connectors.constraints import DeferredTableConstraints
from smartmetadata_ingestion.errors import (
    RestError,
    WorkflowExecutionError,
    WorkflowInitializationError,
    WorkflowTeardownError,
)
from smartmetadata_ingestion.progress import CollectingHook
from smartmetadata_ingestion.records import (
    ColumnRecord,
    DatabaseRecord,
    DatabaseServiceRecord,
    SchemaRecord,
    TableConstraintRecord,
    TableRecord,
)
from smartmetadata_ingestion.runner import run_workflow
from smartmetadata_ingestion.workflow import MetadataWorkflow


class RaisingHook:
    def on_record(self, record, status: str) -> None:
        raise RuntimeError(f"hook failed for {status}")

    def on_complete(self, report) -> None:
        raise RuntimeError("completion hook failed")


class RecordingClient:
    def __init__(self, events: list[str]) -> None:
        self.events = events

    def close(self) -> None:
        self.events.append("client.close")


class FailingCloseClient(RecordingClient):
    def close(self) -> None:
        self.events.append("client.close")
        raise RuntimeError("client close failed")


class RecordingSource:
    def __init__(self, events: list[str], *, failure: Exception | None = None) -> None:
        self.events = events
        self.failure = failure

    def prepare(self) -> None:
        self.events.append("source.prepare")

    def produce(self):
        self.events.append("source.produce")
        yield DatabaseServiceRecord(name="warehouse", service_type="Postgres")
        if self.failure:
            raise self.failure

    def close(self) -> None:
        self.events.append("source.close")


class RecordingSink:
    def __init__(self, events: list[str], *, flush_failure: Exception | None = None) -> None:
        self.events = events
        self.flush_failure = flush_failure

    def write(self, record) -> None:
        self.events.append(f"sink.write:{record.kind}")

    def flush(self) -> None:
        self.events.append("sink.flush")
        if self.flush_failure:
            raise self.flush_failure


class FailingPrepareSource(RecordingSource):
    def prepare(self) -> None:
        self.events.append("source.prepare")
        raise RuntimeError("prepare failed")


class FailingSink(RecordingSink):
    def write(self, record) -> None:
        raise RuntimeError("write failed")


class ClosingGeneratorSource(RecordingSource):
    def produce(self):
        self.events.append("source.produce")
        try:
            yield DatabaseServiceRecord(name="warehouse", service_type="Postgres")
            yield DatabaseServiceRecord(name="second", service_type="Postgres")
        finally:
            self.events.append("source.iterator.close")


def test_workflow_runs_prepare_execute_flush_and_complete_in_order(workflow_config) -> None:
    events: list[str] = []
    hook = CollectingHook()
    workflow = MetadataWorkflow(
        workflow_config,
        client=RecordingClient(events),
        source=RecordingSource(events),
        sink=RecordingSink(events),
        hook=hook,
    )

    report = workflow.execute()
    workflow.stop()
    workflow.stop()

    assert report.succeeded == 2  # source service plus configured lineage
    assert events == [
        "source.prepare",
        "source.produce",
        "sink.write:databaseService",
        "sink.write:lineage",
        "source.close",
        "sink.flush",
    ]
    assert hook.report is report


def test_workflow_owns_and_closes_its_client_once(workflow_config, monkeypatch) -> None:
    events: list[str] = []
    client = RecordingClient(events)
    monkeypatch.setattr(
        "smartmetadata_ingestion.workflow.RestClient",
        lambda _server: client,
    )
    workflow = MetadataWorkflow(
        workflow_config,
        source=RecordingSource(events),
        sink=RecordingSink(events),
    )

    workflow.execute()
    workflow.stop()
    workflow.stop()

    assert events.count("client.close") == 1


def test_progress_hook_failure_does_not_change_ingestion_result(workflow_config) -> None:
    events: list[str] = []
    workflow_config.lineage = []
    workflow = MetadataWorkflow(
        workflow_config,
        client=RecordingClient(events),
        source=RecordingSource(events),
        sink=RecordingSink(events),
        hook=RaisingHook(),
    )

    report = workflow.execute()

    assert report.ok()
    assert report.succeeded == 1


def test_workflow_cannot_execute_twice(workflow_config) -> None:
    events: list[str] = []
    workflow_config.lineage = []
    workflow = MetadataWorkflow(
        workflow_config,
        client=RecordingClient(events),
        source=RecordingSource(events),
        sink=RecordingSink(events),
    )
    workflow.execute()

    with pytest.raises(WorkflowExecutionError, match="already executed"):
        workflow.execute()

    assert events.count("sink.write:databaseService") == 1


def test_initialization_failure_closes_built_steps_and_owned_client(
    workflow_config, monkeypatch
) -> None:
    events: list[str] = []
    client = RecordingClient(events)
    monkeypatch.setattr(
        "smartmetadata_ingestion.workflow.RestClient",
        lambda _server: client,
    )

    with pytest.raises(WorkflowInitializationError, match="prepare failed"):
        MetadataWorkflow(
            workflow_config,
            source=FailingPrepareSource(events),
            sink=RecordingSink(events),
        )

    assert events == ["source.prepare", "source.close", "sink.flush", "client.close"]


def test_execution_failure_remains_primary_when_client_close_fails(
    workflow_config, monkeypatch
) -> None:
    events: list[str] = []
    workflow_config.lineage = []
    monkeypatch.setattr(
        "smartmetadata_ingestion.workflow.RestClient",
        lambda _server: FailingCloseClient(events),
    )

    with pytest.raises(WorkflowExecutionError, match="source failed"):
        run_workflow(
            workflow_config,
            source=RecordingSource(events, failure=RuntimeError("source failed")),
            sink=RecordingSink(events),
        )

    assert events[-1] == "client.close"


def test_source_failure_is_fatal_but_cleanup_and_completion_still_run(workflow_config) -> None:
    events: list[str] = []
    hook = CollectingHook()
    workflow_config.lineage = []
    workflow = MetadataWorkflow(
        workflow_config,
        client=RecordingClient(events),
        source=RecordingSource(events, failure=RuntimeError("source failed")),
        sink=RecordingSink(events),
        hook=hook,
    )

    with pytest.raises(WorkflowExecutionError, match="source failed"):
        workflow.execute()

    assert events[-2:] == ["source.close", "sink.flush"]
    assert hook.report is not None
    assert hook.report.failed == 1
    assert workflow.source_status.errors == 1


def test_fail_fast_ignored_sink_failures_continue_then_threshold_raises(
    workflow_config,
) -> None:
    # D-S1: fail_fast=True no longer aborts the run — both records are
    # attempted and both failures recorded. The run then fails only
    # through the end-of-run threshold determination (sink step 1/3,
    # mean 77.8% < 90), raised after the steps close. The source
    # iterator still closes before the steps do.
    events: list[str] = []
    workflow_config.lineage = []
    workflow_config.workflow.fail_fast = True
    workflow = MetadataWorkflow(
        workflow_config,
        client=RecordingClient(events),
        source=ClosingGeneratorSource(events),
        sink=FailingSink(events),
    )

    with pytest.raises(WorkflowExecutionError, match="success threshold"):
        workflow.execute()

    assert len(workflow.report.failures) == 2
    assert workflow.sink_status.errors == 2
    assert events[-3:] == ["source.iterator.close", "source.close", "sink.flush"]


def test_flush_failure_is_fatal_and_recorded(workflow_config) -> None:
    events: list[str] = []
    workflow_config.lineage = []
    workflow = MetadataWorkflow(
        workflow_config,
        client=RecordingClient(events),
        source=RecordingSource(events),
        sink=RecordingSink(events, flush_failure=RuntimeError("flush failed")),
    )

    with pytest.raises(WorkflowTeardownError, match="flush failed"):
        workflow.execute()

    assert workflow.sink_status.errors == 1

class FailingProcessor:
    def process(self, record):
        raise RuntimeError("processor failed")

    def close(self) -> None:
        return None


def test_processor_failure_is_attributed_to_processor_status(workflow_config) -> None:
    events: list[str] = []
    workflow_config.lineage = []
    workflow = MetadataWorkflow(
        workflow_config,
        client=RecordingClient(events),
        source=RecordingSource(events),
        sink=RecordingSink(events),
        processors=[FailingProcessor()],
    )

    # One record, processor step 1/2, mean 83.3%: below the threshold,
    # so execute() raises after the writeback — but the failure stays
    # attributed to the processor step, never the sink step, and a
    # failed chain counts no processed records.
    with pytest.raises(WorkflowExecutionError, match="success threshold"):
        workflow.execute()

    report = workflow.report
    assert report.failed == 1
    assert workflow.processor_status.errors == 1
    assert workflow.processor_status.records == 0
    assert workflow.sink_status.errors == 0
    assert "processor failed" in report.failures[0].message
    assert report.failures[0].stack_trace



class StatusClient(RecordingClient):
    def __init__(self, events: list[str], statuses: list[dict] | None = None) -> None:
        super().__init__(events)
        self.statuses = statuses if statuses is not None else []
        self.fail_write = False

    def add_pipeline_status(self, fqn: str, status: dict) -> dict:
        if self.fail_write:
            raise RuntimeError(f"writeback failed for {fqn}")
        self.events.append(f"status:{status['pipelineState']}")
        self.statuses.append({"fqn": fqn, **status})
        return {"ok": True}


def test_pipeline_status_writeback_running_then_success(workflow_config) -> None:
    events: list[str] = []
    statuses: list[dict] = []
    workflow_config.lineage = []
    workflow_config.workflow.ingestion_pipeline_fqn = "svc.meta"
    client = StatusClient(events, statuses)
    workflow = MetadataWorkflow(
        workflow_config,
        client=client,
        source=RecordingSource(events),
        sink=RecordingSink(events),
    )

    report = workflow.execute()

    assert report.ok()
    assert [item["pipelineState"] for item in statuses] == ["running", "success"]
    assert statuses[0]["fqn"] == "svc.meta"
    assert statuses[0]["runId"] == statuses[1]["runId"]
    # C-11: steps ride along while running (zero counts: nothing has been
    # collected yet), so live cards can attach before the run finishes.
    assert [step["name"] for step in statuses[0]["status"]] == [
        "Source",
        "Processor",
        "Sink",
    ]
    assert statuses[0]["status"][0]["records"] == 0
    assert statuses[1]["status"][0]["name"] == "Source"
    assert "triggeredBy" not in statuses[1]
    # The finished source step carries real per-kind progress: one
    # discovered service record, processed.
    source_progress = statuses[1]["status"][0]["progress"]["databaseService"]
    assert source_progress == {"total": 1, "processed": 1}
    sink_progress = statuses[1]["status"][2]["progress"]["databaseService"]
    assert sink_progress == {"total": 1, "processed": 1}


class ListingSource(RecordingSource):
    """A source that enumerates a database, schema, and table."""

    def produce(self):
        self.events.append("source.produce")
        yield DatabaseServiceRecord(name="warehouse", service_type="Postgres")
        yield DatabaseRecord(name="analytics", service="warehouse")
        yield SchemaRecord(name="public", database="warehouse.analytics")
        yield TableRecord(
            name="orders",
            database_schema="warehouse.analytics.public",
        )


def test_reconcile_failures_fail_the_run(workflow_config) -> None:
    # D-C7: a reconcile whose deleteStale calls fail fails the run —
    # execute() raises, and the failure is a sink-step failure in the
    # run history. The final state is partialSuccess (the records
    # landed; only the reconcile failed), the same shape as any other
    # post-record failure — never success-with-warnings.
    events: list[str] = []
    statuses: list[dict] = []
    workflow_config.lineage = []
    # A complete listing: the fixture's includeSchemas pattern would
    # narrow the run and the reconcile gate would (correctly) skip it.
    # This test exercises reconcile failure mechanics, not the gate.
    workflow_config.source.include_schemas = []
    workflow_config.workflow.ingestion_pipeline_fqn = "svc.meta"
    workflow_config.workflow.reconcile_stale = True
    client = StatusClient(events, statuses)
    workflow = MetadataWorkflow(
        workflow_config,
        client=client,
        source=ListingSource(events),
        sink=RecordingSink(events),
    )

    with pytest.raises(WorkflowExecutionError, match="stale reconcile failed"):
        workflow.execute()

    assert statuses[-1]["pipelineState"] == "partialSuccess"
    assert workflow.sink_status.failures


def test_reconcile_skipped_when_run_failed(workflow_config) -> None:
    # A failed run's seen set is partial: reconciling against it would
    # delete live entities the run never reached.
    events: list[str] = []
    workflow_config.lineage = []
    workflow_config.workflow.reconcile_stale = True
    client = ReconcileClient(events)
    workflow = MetadataWorkflow(
        workflow_config,
        client=client,
        source=RecordingSource(events, failure=RuntimeError("source blew up")),
        sink=RecordingSink(events),
    )

    with pytest.raises(WorkflowExecutionError, match="source execution failed"):
        workflow.execute()

    assert client.delete_calls == []


@pytest.mark.parametrize("workflow_type", ["usage", "lineage", "profiler"])
def test_reconcile_never_runs_for_non_metadata_workflows(
    workflow_config, workflow_type: str, caplog: pytest.LogCaptureFixture
) -> None:
    # Defense in depth (M-F8): a YAML config pairing reconcileStale
    # with a usage/lineage/profiler type must not delete. The listing
    # is complete, so only the workflow-type check can be what skips
    # reconcile here — the gate itself would allow it.
    events: list[str] = []
    workflow_config.lineage = []
    workflow_config.source.include_schemas = []
    workflow_config.workflow.type = workflow_type
    workflow_config.workflow.reconcile_stale = True
    client = ReconcileClient(events)
    workflow = MetadataWorkflow(
        workflow_config,
        client=client,
        source=ListingSource(events),
        sink=RecordingSink(events),
    )
    with caplog.at_level(logging.WARNING, logger="smartmetadata_ingestion.workflow"):
        workflow.execute()
    assert client.delete_calls == []
    assert any(
        "never reconciles" in record.message for record in caplog.records
    )
    # The skipped reconcile counts one sink-step warning (B-4 item 2).
    assert workflow.sink_status.warnings == 1


def test_reconcile_runs_after_non_exception_partial_failure(workflow_config) -> None:
    # Implemented behavior (M-F6): per-record failures recorded in the
    # report with fail_fast=False do NOT skip reconcile. Records join
    # the seen set before sink writes, so the seen set is the complete
    # produced listing — including the record whose write failed — and
    # reconciling against it is safe-direction. Only an escaping
    # exception (a listing cut short) skips reconcile. No
    # failures-empty gate: none is warranted on the evidence.
    class _TableFailingSink(RecordingSink):
        def write(self, record) -> None:
            if record.kind == "table":
                raise RuntimeError("table write failed")
            super().write(record)

    events: list[str] = []
    workflow_config.lineage = []
    # A complete listing, as in the other reconcile tests: the
    # fixture's includeSchemas pattern would gate reconcile off.
    workflow_config.source.include_schemas = []
    workflow_config.workflow.reconcile_stale = True
    client = ReconcileClient(events)
    workflow = MetadataWorkflow(
        workflow_config,
        client=client,
        source=ListingSource(events),
        sink=_TableFailingSink(events),
    )
    workflow.execute()
    assert len(workflow.report.failures) == 1
    assert [call["path"] for call in client.delete_calls] == ["/v1/tables"]
    assert client.delete_calls[0]["seen_fqns"] == ["warehouse.analytics.public.orders"]


def test_pipeline_status_skipped_without_fqn(workflow_config) -> None:
    events: list[str] = []
    statuses: list[dict] = []
    workflow_config.lineage = []
    assert workflow_config.workflow.ingestion_pipeline_fqn is None
    workflow = MetadataWorkflow(
        workflow_config,
        client=StatusClient(events, statuses),
        source=RecordingSource(events),
        sink=RecordingSink(events),
    )

    workflow.execute()

    assert statuses == []
    assert not any(item.startswith("status:") for item in events)


def test_pipeline_status_writeback_failure_is_soft(workflow_config) -> None:
    events: list[str] = []
    workflow_config.lineage = []
    workflow_config.workflow.ingestion_pipeline_fqn = "svc.meta"
    client = StatusClient(events)
    client.fail_write = True
    workflow = MetadataWorkflow(
        workflow_config,
        client=client,
        source=RecordingSource(events),
        sink=RecordingSink(events),
    )

    report = workflow.execute()

    assert report.ok()
    assert report.succeeded == 1


def test_pipeline_status_failed_when_all_records_fail(workflow_config) -> None:
    events: list[str] = []
    statuses: list[dict] = []
    workflow_config.lineage = []
    workflow_config.workflow.ingestion_pipeline_fqn = "svc.meta"
    workflow = MetadataWorkflow(
        workflow_config,
        client=StatusClient(events, statuses),
        source=RecordingSource(events),
        sink=FailingSink(events),
    )

    # Below the threshold, execute() raises — but only after the
    # failed status was written back, so the run history shows the
    # failure instead of the run vanishing into an exception.
    with pytest.raises(WorkflowExecutionError, match="success threshold"):
        workflow.execute()

    report = workflow.report
    assert report.failed == 1
    assert report.succeeded == 0
    assert [item["pipelineState"] for item in statuses] == ["running", "failed"]


class MixedSink(RecordingSink):
    def __init__(self, events: list[str]) -> None:
        super().__init__(events)
        self._writes = 0

    def write(self, record) -> None:
        self._writes += 1
        if self._writes == 1:
            raise RuntimeError("first write failed")
        super().write(record)


class ManyServicesSource(RecordingSource):
    """A source that enumerates ten services: enough records that one
    failed write still lands in the partialSuccess band."""

    def produce(self):
        self.events.append("source.produce")
        for index in range(10):
            yield DatabaseServiceRecord(name=f"warehouse-{index}", service_type="Postgres")


def test_pipeline_status_partial_success_when_some_records_succeed(workflow_config) -> None:
    events: list[str] = []
    statuses: list[dict] = []
    # Keep configured lineage: 11 records, the first write fails, the
    # other 10 land — sink step 10/11, mean 97.0%, partialSuccess with
    # no raise, and the failure recorded.
    workflow_config.workflow.ingestion_pipeline_fqn = "svc.meta"
    workflow = MetadataWorkflow(
        workflow_config,
        client=StatusClient(events, statuses),
        source=ManyServicesSource(events),
        sink=MixedSink(events),
    )

    report = workflow.execute()

    assert report.failed == 1
    assert report.succeeded == 10
    assert workflow.processor_status.records == 11
    assert workflow.sink_status.records == 10
    assert statuses[-1]["pipelineState"] == "partialSuccess"



class ReconcileClient(StatusClient):
    def __init__(self, events: list[str], statuses: list[dict] | None = None) -> None:
        super().__init__(events, statuses)
        self.delete_calls: list[dict] = []

    def delete_stale(self, entity_path, **kwargs):
        self.delete_calls.append({"path": entity_path, **kwargs})
        self.events.append(f"deleteStale:{entity_path}")
        return {"ok": True}


def test_reconcile_stale_is_invoked_when_configured(workflow_config) -> None:
    events: list[str] = []
    workflow_config.lineage = []
    # A complete listing, as in test_reconcile_failures_fail_the_run:
    # the fixture's includeSchemas pattern would gate reconcile off.
    workflow_config.source.include_schemas = []
    workflow_config.workflow.reconcile_stale = True
    workflow_config.workflow.reconcile_dry_run = True
    client = ReconcileClient(events)
    workflow = MetadataWorkflow(
        workflow_config,
        client=client,
        source=ListingSource(events),
        sink=RecordingSink(events),
    )
    workflow.execute()
    # Only the table kind reconciles: schemas/databases default off,
    # and stored procedures have an empty listing (guarded).
    assert [call["path"] for call in client.delete_calls] == ["/v1/tables"]
    assert client.delete_calls[0]["dry_run"] is True
    assert client.delete_calls[0]["seen_fqns"] == ["warehouse.analytics.public.orders"]
    assert client.delete_calls[0]["scope_entity_type"] == "databaseSchema"
    assert client.delete_calls[0]["scope_fqn"] == "warehouse.analytics.public"


def test_topology_orders_out_of_order_static_records(workflow_config) -> None:
    events: list[str] = []
    workflow_config.lineage = []
    workflow_config.source.type = "static"
    workflow_config.source.records = [
        {
            "kind": "table",
            "name": "orders",
            "databaseSchema": "warehouse.analytics.public",
            "columns": [{"name": "id", "dataType": "INT"}],
        },
        {"kind": "schema", "name": "public", "database": "warehouse.analytics"},
        {"kind": "database", "name": "analytics", "service": "warehouse"},
    ]

    class CapturingSink(RecordingSink):
        def __init__(self) -> None:
            super().__init__(events)
            self.kinds: list[str] = []

        def write(self, record) -> None:
            self.kinds.append(record.kind)
            super().write(record)

    sink = CapturingSink()
    from smartmetadata_ingestion.connectors.base import StaticSource

    workflow = MetadataWorkflow(
        workflow_config,
        client=RecordingClient(events),
        source=StaticSource(workflow_config.source),
        sink=sink,
    )
    workflow.execute()
    # StaticSource yields service first, then configured records reordered
    assert sink.kinds == ["databaseService", "database", "schema", "table"]


# -- P-01: only truly-flushed records count as succeeded --------------------
# The workflow drains the bulk sink's flush result after the run: a bulk
# 400 means succeeded == 0 and every buffered payload is one failure.


class BulkWorkflowClient:
    """RestClient stand-in answering bulk calls with BulkOperationResult."""

    def __init__(self, *, fail_kinds: frozenset[str] = frozenset()) -> None:
        self.fail_kinds = fail_kinds
        self.calls: list[str] = []

    def close(self) -> None:
        return None

    def _bulk(self, kind: str, payloads: list[dict]) -> dict:
        self.calls.append(kind)
        if kind in self.fail_kinds:
            raise RestError(
                f"PUT /v1/{kind}s/bulk failed with HTTP 400: Invalid request format",
                status_code=400,
            )
        return {
            "status": "success",
            "successRequest": [
                {"request": p, "status": 200, "message": "ok"} for p in payloads
            ],
            "failedRequest": [],
        }

    def bulk_upsert_databases(self, payloads, *, override_metadata: bool = False) -> dict:
        return self._bulk("database", payloads)

    def bulk_upsert_schemas(self, payloads, *, override_metadata: bool = False) -> dict:
        return self._bulk("schema", payloads)

    def bulk_upsert_tables(self, payloads, *, override_metadata: bool = False) -> dict:
        return self._bulk("table", payloads)

    def bulk_upsert_topics(self, payloads, *, override_metadata: bool = False) -> dict:
        return self._bulk("topic", payloads)

    def bulk_upsert_dashboards(self, payloads, *, override_metadata: bool = False) -> dict:
        return self._bulk("dashboard", payloads)

    def bulk_upsert_charts(self, payloads, *, override_metadata: bool = False) -> dict:
        return self._bulk("chart", payloads)

    def bulk_upsert_containers(self, payloads, *, override_metadata: bool = False) -> dict:
        return self._bulk("container", payloads)

    def bulk_upsert_pipelines(self, payloads, *, override_metadata: bool = False) -> dict:
        return self._bulk("pipeline", payloads)


class BulkRecordsSource:
    def __init__(self, records: list) -> None:
        self._records = records

    def prepare(self) -> None:
        return None

    def produce(self):
        yield from self._records

    def close(self) -> None:
        return None


def test_bulk_flush_400_counts_nothing_as_succeeded(workflow_config) -> None:
    from smartmetadata_ingestion.pipeline_status import final_pipeline_state
    from smartmetadata_ingestion.records import TableRecord
    from smartmetadata_ingestion.sinks.metadata_rest import BulkMetadataRestSink

    workflow_config.lineage = []
    client = BulkWorkflowClient(fail_kinds=frozenset({"table"}))
    sink = BulkMetadataRestSink(client, batch_size=50)
    source = BulkRecordsSource(
        [
            TableRecord(name="t1", database_schema="svc.db.public", columns=[]),
            TableRecord(name="t2", database_schema="svc.db.public", columns=[]),
        ]
    )
    workflow = MetadataWorkflow(workflow_config, client=client, source=source, sink=sink)
    # Nothing landed (sink step 1/3, mean 77.8%): the threshold raise
    # fires after the close flush recorded the failures.
    with pytest.raises(WorkflowExecutionError, match="success threshold"):
        workflow.execute()
    report = workflow.report
    assert report.succeeded == 0
    assert report.failed == 2
    assert [f.label for f in report.failures] == [
        "table:svc.db.public.t1",
        "table:svc.db.public.t2",
    ]
    assert workflow.sink_status.records == 0
    assert final_pipeline_state(report) == "failed"


def test_bulk_partial_flush_counts_only_landed_records(workflow_config) -> None:
    from smartmetadata_ingestion.pipeline_status import final_pipeline_state
    from smartmetadata_ingestion.records import DatabaseRecord, SchemaRecord, TableRecord
    from smartmetadata_ingestion.sinks.metadata_rest import BulkMetadataRestSink

    workflow_config.lineage = []
    client = BulkWorkflowClient(fail_kinds=frozenset({"table"}))
    sink = BulkMetadataRestSink(client, batch_size=50)
    source = BulkRecordsSource(
        [
            DatabaseRecord(name="db", service="svc"),
            SchemaRecord(name="public", database="svc.db"),
            SchemaRecord(name="staging", database="svc.db"),
            TableRecord(name="orders", database_schema="svc.db.public", columns=[]),
            TableRecord(name="items", database_schema="svc.db.public", columns=[]),
        ]
    )
    workflow = MetadataWorkflow(workflow_config, client=client, source=source, sink=sink)
    # 1 database + 2 schemas landed; the two tables 400'd. The sink
    # step rates 3/5, the mean 86.7%: below the threshold, so the run
    # fails after the close flush — only truly-flushed records count.
    with pytest.raises(WorkflowExecutionError, match="success threshold"):
        workflow.execute()
    report = workflow.report
    assert report.succeeded == 3
    assert report.failed == 2
    assert workflow.sink_status.records == 3
    assert final_pipeline_state(report) == "failed"


def test_bulk_partial_flush_in_partial_band_reports_partial_success(
    workflow_config,
) -> None:
    from smartmetadata_ingestion.pipeline_status import final_pipeline_state
    from smartmetadata_ingestion.records import DatabaseRecord, SchemaRecord, TableRecord
    from smartmetadata_ingestion.sinks.metadata_rest import BulkMetadataRestSink

    workflow_config.lineage = []
    client = BulkWorkflowClient(fail_kinds=frozenset({"table"}))
    sink = BulkMetadataRestSink(client, batch_size=50)
    source = BulkRecordsSource(
        [
            DatabaseRecord(name="db", service="svc"),
            *[
                SchemaRecord(name=f"s{index}", database="svc.db")
                for index in range(8)
            ],
            TableRecord(name="orders", database_schema="svc.db.s0", columns=[]),
        ]
    )
    workflow = MetadataWorkflow(workflow_config, client=client, source=source, sink=sink)
    report = workflow.execute()
    # 1 database + 8 schemas landed; the one table 400'd at the close
    # flush. Sink step 9/10, mean 96.7%: partialSuccess, no raise.
    assert report.succeeded == 9
    assert report.failed == 1
    assert workflow.sink_status.records == 9
    assert (
        final_pipeline_state(
            report,
            steps=[
                workflow.source_status,
                workflow.processor_status,
                workflow.sink_status,
            ],
        )
        == "partialSuccess"
    )


class DrainingStubSink:
    """A sink that buffers every record and reports flush outcomes on
    demand: ``mid_stream`` is drained while records are still being
    handled, ``at_close`` is returned by flush()."""

    def __init__(
        self,
        *,
        mid_stream=None,
        at_close=None,
    ) -> None:
        self._mid_stream = mid_stream
        self._at_close = at_close
        self.writes = 0

    def buffers(self, record) -> bool:
        return True

    def take_flush_result(self):
        result, self._mid_stream = self._mid_stream, None
        return result

    def write(self, record) -> None:
        self.writes += 1

    def flush(self):
        return self._at_close


def test_drain_flush_result_never_raises_and_run_continues(workflow_config) -> None:
    # D-S1: a mid-stream flush failure is a value, never a raise — even
    # with the deprecated fail_fast flag set. All ten records are
    # attempted; nine count as landed, one as failed, and the run
    # reports partialSuccess (sink step 9/10, mean 96.7%).
    from smartmetadata_ingestion.sinks.metadata_rest import FlushFailure, FlushResult

    events: list[str] = []
    workflow_config.lineage = []
    workflow_config.workflow.fail_fast = True
    sink = DrainingStubSink(
        mid_stream=FlushResult(
            succeeded={"databaseService": 9},
            failed=[
                FlushFailure(
                    kind="databaseService",
                    payload={"name": "warehouse-9"},
                    error="bulk 400",
                )
            ],
        )
    )
    workflow = MetadataWorkflow(
        workflow_config,
        client=RecordingClient(events),
        source=ManyServicesSource(events),
        sink=sink,
    )

    report = workflow.execute()

    assert sink.writes == 10
    assert report.succeeded == 9
    assert report.failed == 1
    assert report.failures[0].message == "bulk 400"
    assert workflow.sink_status.records == 9


def test_close_flush_failure_feeds_threshold_determination(workflow_config) -> None:
    # D-S6: the close flush happens before the determination, so a
    # failure that surfaces only at close still counts: nine landed,
    # one failed at close, partialSuccess — not a clean success.
    from smartmetadata_ingestion.sinks.metadata_rest import FlushFailure, FlushResult

    events: list[str] = []
    statuses: list[dict] = []
    workflow_config.lineage = []
    workflow_config.workflow.ingestion_pipeline_fqn = "svc.meta"
    sink = DrainingStubSink(
        at_close=FlushResult(
            succeeded={"databaseService": 9},
            failed=[
                FlushFailure(
                    kind="databaseService",
                    payload={"name": "warehouse-9"},
                    error="bulk 400 at close",
                )
            ],
        )
    )
    workflow = MetadataWorkflow(
        workflow_config,
        client=StatusClient(events, statuses),
        source=ManyServicesSource(events),
        sink=sink,
    )

    report = workflow.execute()

    assert sink.writes == 10
    assert report.succeeded == 9
    assert report.failed == 1
    assert statuses[-1]["pipelineState"] == "partialSuccess"


def test_close_flush_failure_below_threshold_raises_after_writeback(
    workflow_config,
) -> None:
    # The same close-flush shape at a failing rate: nothing landed at
    # close, the threshold raise fires, and the failed status was
    # already written back.
    from smartmetadata_ingestion.sinks.metadata_rest import FlushFailure, FlushResult

    events: list[str] = []
    statuses: list[dict] = []
    workflow_config.lineage = []
    workflow_config.workflow.ingestion_pipeline_fqn = "svc.meta"
    sink = DrainingStubSink(
        at_close=FlushResult(
            failed=[
                FlushFailure(
                    kind="databaseService",
                    payload={"name": f"warehouse-{index}"},
                    error="bulk 400 at close",
                )
                for index in range(10)
            ]
        )
    )
    workflow = MetadataWorkflow(
        workflow_config,
        client=StatusClient(events, statuses),
        source=ManyServicesSource(events),
        sink=sink,
    )

    with pytest.raises(WorkflowExecutionError, match="success threshold"):
        workflow.execute()

    assert workflow.report.succeeded == 0
    assert workflow.report.failed == 10
    assert statuses[-1]["pipelineState"] == "failed"


@pytest.mark.parametrize(
    ("threshold", "outcome"),
    [(50, "partialSuccess"), (100, "failed")],
)
def test_configured_success_threshold_drives_determination(
    workflow_config, threshold: int, outcome: str
) -> None:
    # The configured successThreshold reaches the determination: a
    # two-record run with one failed write (mean 83.3%) is
    # partialSuccess under a 50 threshold and failed under 100.
    events: list[str] = []
    statuses: list[dict] = []
    workflow_config.workflow.ingestion_pipeline_fqn = "svc.meta"
    workflow_config.workflow.success_threshold = threshold
    workflow = MetadataWorkflow(
        workflow_config,
        client=StatusClient(events, statuses),
        source=RecordingSource(events),
        sink=MixedSink(events),
    )

    if outcome == "failed":
        with pytest.raises(WorkflowExecutionError, match="success threshold"):
            workflow.execute()
    else:
        workflow.execute()

    assert statuses[-1]["pipelineState"] == outcome


def test_reconcile_skips_count_as_sink_warnings_in_writeback(workflow_config) -> None:
    # C-11/B-4: the workflow itself increments warnings — gate-skipped
    # kinds land on the sink step, and the serialized writeback
    # carries the count. The empty-listing fold is covered by the
    # companion test below.
    events: list[str] = []
    statuses: list[dict] = []
    workflow_config.lineage = []
    workflow_config.workflow.ingestion_pipeline_fqn = "svc.meta"
    workflow_config.workflow.reconcile_stale = True
    # The fixture narrows schemas (includeSchemas=["public"]), which
    # no longer disables schema reconcile: official mark_schemas_as_deleted
    # still runs, per listed database. The listed table is reconciled
    # per-schema. storedProcedure has an empty listing (+1 empty skip).
    workflow_config.source.mark_deleted_schemas = True
    client = ReconcileClient(events, statuses)
    workflow = MetadataWorkflow(
        workflow_config,
        client=client,
        source=ListingSource(events),
        sink=RecordingSink(events),
    )
    workflow.execute()
    assert workflow.sink_status.warnings == 1
    assert workflow.source_status.warnings == 0
    assert workflow.processor_status.warnings == 0
    sink_step = statuses[-1]["status"][2]
    assert sink_step["name"] == "Sink"
    assert sink_step["warnings"] == 1
    assert [call["path"] for call in client.delete_calls] == [
        "/v1/tables",
        "/v1/databaseSchemas",
    ]
    assert client.delete_calls[0]["scope_entity_type"] == "databaseSchema"
    assert client.delete_calls[0]["scope_fqn"] == "warehouse.analytics.public"
    assert client.delete_calls[1]["scope_entity_type"] == "database"
    assert client.delete_calls[1]["scope_fqn"] == "warehouse.analytics"
    assert client.delete_calls[1]["seen_fqns"] == ["warehouse.analytics.public"]
    assert "allowEmptySeenFqns" not in client.delete_calls[1]


def test_reconcile_empty_listing_counts_as_sink_warning_in_writeback(
    workflow_config,
) -> None:
    # C-11/B-4 companion: with a complete listing the gate reports
    # nothing, but an enabled kind with no seen FQNs is skipped inside
    # reconcile_stale, and that skip folds into the sink step's
    # warnings through the finally in _reconcile_if_configured.
    events: list[str] = []
    statuses: list[dict] = []
    workflow_config.lineage = []
    workflow_config.workflow.ingestion_pipeline_fqn = "svc.meta"
    workflow_config.workflow.reconcile_stale = True
    workflow_config.source.include_schemas = []
    workflow_config.source.mark_deleted_schemas = True
    client = ReconcileClient(events, statuses)
    workflow = MetadataWorkflow(
        workflow_config,
        client=client,
        source=ListingSource(events),
        sink=RecordingSink(events),
    )
    workflow.execute()
    assert workflow.sink_status.warnings == 1
    assert workflow.source_status.warnings == 0
    assert workflow.processor_status.warnings == 0
    sink_step = statuses[-1]["status"][2]
    assert sink_step["name"] == "Sink"
    assert sink_step["warnings"] == 1
    assert [call["path"] for call in client.delete_calls] == [
        "/v1/tables",
        "/v1/databaseSchemas",
    ]


class _DeferredFkSource(RecordingSource):
    """A database source whose child table's foreign key waits for the patch."""

    def __init__(self, events: list[str], *, deferred, table_count: int = 2) -> None:
        super().__init__(events)
        self._deferred = deferred
        self._table_count = table_count

    def produce(self):
        self.events.append("source.produce")
        yield DatabaseServiceRecord(name="svc", service_type="Mysql")
        yield DatabaseRecord(name="default", service="svc")
        yield SchemaRecord(name="public", database="svc.default")
        yield TableRecord(
            name="a_orders",
            database_schema="svc.default.public",
            columns=[ColumnRecord(name="customer_id", data_type="INT")],
        )
        for index in range(1, self._table_count):
            yield TableRecord(
                name=f"t{index:02d}",
                database_schema="svc.default.public",
                columns=[ColumnRecord(name="id", data_type="INT")],
            )
        yield TableRecord(
            name="z_customers",
            database_schema="svc.default.public",
            columns=[ColumnRecord(name="id", data_type="INT")],
        )

    def deferred_table_constraints(self):
        return self._deferred


class _PatchCatalogClient(StatusClient):
    def __init__(self, events: list[str], statuses: list, tables: dict) -> None:
        super().__init__(events, statuses)
        self.tables = tables
        self.patches: list[tuple[str, object]] = []
        self.fail_patch = False

    def get_table_by_name(self, fqn: str, *, fields: str | None = None):
        table = self.tables.get(fqn)
        if table is None:
            raise RestError(f"table not found: {fqn}", status_code=404)
        return dict(table)

    def patch(self, path: str, *, json=None, headers=None):
        self.events.append(f"patch:{path}")
        self.patches.append((path, json))
        if self.fail_patch:
            raise RestError("patch failed", status_code=500)
        return {"ok": True}


def _orders_fk() -> DeferredTableConstraints:
    return DeferredTableConstraints(
        table_fqn="svc.default.public.a_orders",
        constraints=(
            TableConstraintRecord(
                constraint_type="FOREIGN_KEY",
                columns=["customer_id"],
                referred_columns=["svc.default.public.z_customers.id"],
            ),
        ),
    )


def test_workflow_patches_deferred_foreign_keys_after_scan(workflow_config) -> None:
    # ADR:2026-11-25-fk-deferral: the child lands without its key, the
    # parent lands later in the same run, and the patch adds the key
    # after the close flush — the run ends success, not partialSuccess.
    events: list[str] = []
    statuses: list[dict] = []
    workflow_config.lineage = []
    workflow_config.workflow.ingestion_pipeline_fqn = "svc.meta"
    client = _PatchCatalogClient(
        events,
        statuses,
        {
            "svc.default.public.a_orders": {"id": "t-a", "tableConstraints": []},
            "svc.default.public.z_customers": {"id": "t-z", "tableConstraints": []},
        },
    )
    workflow = MetadataWorkflow(
        workflow_config,
        client=client,
        source=_DeferredFkSource(events, deferred=[_orders_fk()]),
        sink=RecordingSink(events),
    )

    report = workflow.execute()

    assert report.ok()
    assert [item["pipelineState"] for item in statuses] == ["running", "success"]
    assert len(client.patches) == 1
    path, ops = client.patches[0]
    assert path == "/v1/tables/t-a"
    assert ops == [
        {
            "op": "add",
            "path": "/tableConstraints",
            "value": [
                {
                    "constraintType": "FOREIGN_KEY",
                    "columns": ["customer_id"],
                    "referredColumns": ["svc.default.public.z_customers.id"],
                }
            ],
        }
    ]
    # The patch runs after the close flush, never mid-stream.
    assert events.index("sink.flush") < events.index("patch:/v1/tables/t-a")


def test_workflow_patch_skips_missing_parent_with_warning(workflow_config) -> None:
    # The parent was filtered out of the run: the key is skipped with
    # one sink-step warning and the run still ends success.
    events: list[str] = []
    statuses: list[dict] = []
    workflow_config.lineage = []
    workflow_config.workflow.ingestion_pipeline_fqn = "svc.meta"
    client = _PatchCatalogClient(
        events,
        statuses,
        {"svc.default.public.a_orders": {"id": "t-a", "tableConstraints": []}},
    )
    workflow = MetadataWorkflow(
        workflow_config,
        client=client,
        source=_DeferredFkSource(events, deferred=[_orders_fk()]),
        sink=RecordingSink(events),
    )

    report = workflow.execute()

    assert report.ok()
    assert [item["pipelineState"] for item in statuses] == ["running", "success"]
    assert client.patches == []
    assert workflow.sink_status.warnings == 1


def test_workflow_patch_phase_skipped_for_non_metadata_workflows(
    workflow_config,
) -> None:
    # A profiler run enumerates the same database source but writes no
    # tables: the patch must never run there.
    events: list[str] = []
    statuses: list[dict] = []
    workflow_config.lineage = []
    workflow_config.workflow.type = "profiler"
    workflow_config.workflow.ingestion_pipeline_fqn = "svc.meta"
    client = _PatchCatalogClient(
        events,
        statuses,
        {
            "svc.default.public.a_orders": {"id": "t-a", "tableConstraints": []},
            "svc.default.public.z_customers": {"id": "t-z", "tableConstraints": []},
        },
    )
    workflow = MetadataWorkflow(
        workflow_config,
        client=client,
        source=_DeferredFkSource(events, deferred=[_orders_fk()]),
        sink=RecordingSink(events),
    )

    workflow.execute()

    assert client.patches == []
    assert [item["pipelineState"] for item in statuses] == ["running", "success"]


def test_workflow_patch_failure_feeds_threshold_as_partial_success(
    workflow_config,
) -> None:
    # Twenty tables land and one table's patch fails: the failure is a
    # recorded sink-step failure and the threshold verdict is
    # partialSuccess — the run returns its report, it does not raise.
    events: list[str] = []
    statuses: list[dict] = []
    workflow_config.lineage = []
    workflow_config.workflow.ingestion_pipeline_fqn = "svc.meta"
    tables = {
        f"svc.default.public.t{index:02d}": {
            "id": f"t-{index:02d}",
            "tableConstraints": [],
        }
        for index in range(1, 20)
    }
    tables["svc.default.public.a_orders"] = {"id": "t-a", "tableConstraints": []}
    tables["svc.default.public.z_customers"] = {"id": "t-z", "tableConstraints": []}
    client = _PatchCatalogClient(events, statuses, tables)
    client.fail_patch = True
    workflow = MetadataWorkflow(
        workflow_config,
        client=client,
        source=_DeferredFkSource(events, deferred=[_orders_fk()], table_count=20),
        sink=RecordingSink(events),
    )

    report = workflow.execute()

    assert [item["pipelineState"] for item in statuses] == [
        "running",
        "partialSuccess",
    ]
    assert len(report.failures) == 1
    assert report.failures[0].label == "table:svc.default.public.a_orders"
