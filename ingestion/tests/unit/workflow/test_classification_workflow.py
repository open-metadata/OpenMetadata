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
"""Classification availability must fail the workflow after sampling drains."""

import json
import logging
from collections.abc import Callable, Iterator
from copy import deepcopy
from types import SimpleNamespace
from unittest.mock import Mock, patch
from uuid import uuid4

import pytest

from metadata.cli.common import execute_workflow
from metadata.config.common import WorkflowExecutionError
from metadata.generated.schema.entity.data.database import Database
from metadata.generated.schema.entity.data.table import Column, DataType, Table
from metadata.generated.schema.entity.services.connections.metadata.openMetadataConnection import OpenMetadataConnection
from metadata.generated.schema.entity.services.ingestionPipelines.ingestionPipeline import PipelineState, PipelineStatus
from metadata.generated.schema.entity.services.ingestionPipelines.status import Progress
from metadata.generated.schema.metadataIngestion.databaseServiceAutoClassificationPipeline import (
    DatabaseServiceAutoClassificationPipeline,
)
from metadata.generated.schema.metadataIngestion.workflow import (
    LogLevels,
    OpenMetadataWorkflowConfig,
    SourceConfig,
    WorkflowConfig,
)
from metadata.generated.schema.metadataIngestion.workflow import (
    Sink as SinkConfig,
)
from metadata.generated.schema.metadataIngestion.workflow import Source as SourceConfigModel
from metadata.generated.schema.type.classificationLanguages import (
    ClassificationLanguage,
)
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.ingestion.api.models import Either
from metadata.ingestion.api.parser import InvalidWorkflowException, ParsingConfigurationError
from metadata.ingestion.api.steps import Sink, Source
from metadata.ingestion.progress.modes import ProgressMode
from metadata.ingestion.progress.tracking import ProgressTracking
from metadata.pii.base_processor import AutoClassificationProcessor, UnavailableClassificationProcessor
from metadata.pii.model_loading import ClassificationModelLoadError
from metadata.profiler.source.fetcher.fetcher_strategy import DatabaseFetcherStrategy
from metadata.profiler.source.model import ProfilerSourceAndEntity
from metadata.profiler.source.profiler_source_interface import ProfilerSourceInterface
from metadata.sampler.models import SamplerResponse
from metadata.utils.progress_tracker import ProgressTrackerState
from metadata.workflow.classification import AutoClassificationWorkflow
from metadata.workflow.profiler import ProfilerWorkflow
from metadata.workflow.workflow_status_mixin import WorkflowResultStatus

config = OpenMetadataWorkflowConfig(
    source=SourceConfigModel(
        type="postgres",
        serviceName="test",
        sourceConfig=SourceConfig(config=DatabaseServiceAutoClassificationPipeline()),
    ),
    workflowConfig=WorkflowConfig(
        openMetadataServerConfig=OpenMetadataConnection(
            hostPort="http://localhost:8585/api", authProvider="openmetadata", securityConfig={"jwtToken": "test-token"}
        )
    ),
)


def sample_record():
    return SamplerResponse(
        entity=Table(
            id=uuid4(),
            name="table",
            fullyQualifiedName="svc.db.schema.table",
            columns=[Column(name="email", dataType=DataType.STRING, fullyQualifiedName="svc.db.schema.table.email")],
        )
    )


class SampleSource(Source):
    count = 5

    def _iter(self):
        for _ in range(self.count):
            yield Either(right=sample_record())

    def prepare(self):
        pass

    def test_connection(self):
        pass

    def close(self):
        pass

    @classmethod
    def create(cls, config_dict, metadata):
        return cls()


class RecordingSink(Sink):
    def __init__(self):
        super().__init__()
        self.received = []

    def _run(self, record):
        self.received.append(record)
        return Either(right=record)

    def close(self):
        pass

    @classmethod
    def create(cls, config_dict, metadata):
        return cls()


class UnavailableWorkflow(AutoClassificationWorkflow):
    def set_steps(self):
        self.source = SampleSource()
        processor = UnavailableClassificationProcessor(
            self.config,
            self.metadata,
            ClassificationModelLoadError("en_core_web_md", "en", "en", "local_load"),
        )
        self.steps = (processor, RecordingSink())


@pytest.mark.parametrize("level", [LogLevels.DEBUG, LogLevels.INFO])
def test_workflow_stage_logging_follows_actual_debug_config_and_scope(caplog, level):
    workflow_config = deepcopy(config)
    workflow_config.workflowConfig.loggerLevel = level
    with caplog.at_level(logging.DEBUG, logger="metadata"):
        workflow = WiredWorkflow(config=workflow_config)
        try:
            workflow.source.count = 2
            workflow.execute_internal()
            assert len(workflow.steps[-1].received) == 2
            emitted = [r.getMessage() for r in caplog.records if r.getMessage().startswith("auto_classification.stage")]
            stages = [message.split()[3].removeprefix("stage=") for message in emitted]
            expected = ["source_connection", "source_connection", "classifier_setup", "classifier_setup"] + [
                "asset_classification"
            ] * 4
            assert stages == (expected if level is LogLevels.DEBUG else [])
            caplog.clear()
            # The ordinary profiler's inherited executor uses the same steps without opting in.
            ProfilerWorkflow.execute_internal(workflow)
            assert len(workflow.steps[-1].received) == 4
            assert not any(r.getMessage().startswith("auto_classification.stage") for r in caplog.records)
        finally:
            workflow.stop()


@pytest.mark.parametrize("threshold", [0, 80, 100])
@pytest.mark.parametrize("count", [0, 5, 150])
@pytest.mark.parametrize("raise_on_error", [True, False])
def test_unavailable_model_drains_then_fails_status_and_cli(tmp_path, threshold, count, raise_on_error):
    workflow_config = deepcopy(config)
    workflow_config.source.sourceConfig.config = DatabaseServiceAutoClassificationPipeline()
    workflow = UnavailableWorkflow(config=workflow_config)
    workflow.workflow_config.successThreshold = threshold
    assert workflow.workflow_config.successThreshold == threshold
    workflow.source.count = count
    status_file = tmp_path / "status.json"
    with patch.object(workflow, "set_ingestion_pipeline_status") as persist:
        if raise_on_error:
            with pytest.raises(WorkflowExecutionError):
                execute_workflow(workflow, {}, status_file)
        else:
            execute_workflow(workflow, {"workflowConfig": {"raiseOnError": False}}, status_file)

    assert len(workflow.steps[-1].received) == count
    assert all(record.column_tags == [] for record in workflow.steps[-1].received)
    assert persist.call_args.args[0] is PipelineState.failed
    assert json.loads(status_file.read_text())["success"] is False
    assert len(workflow.get_failures()) == 1
    assert workflow.result_status() is WorkflowResultStatus.FAILURE


@pytest.mark.parametrize("legacy", [True, False])
def test_factory_only_recovers_typed_model_errors(legacy):
    from metadata.pii import processor_factory

    workflow_config = deepcopy(config)
    workflow_config.source.sourceConfig.config = DatabaseServiceAutoClassificationPipeline()
    if legacy:
        from metadata.generated.schema.metadataIngestion.workflow import Processor

        workflow_config.processor = Processor(type="pii-processor", config={})
    owner, name = (processor_factory.PIIProcessor, "create") if legacy else (processor_factory, "TagProcessor")
    for error in [
        ClassificationModelLoadError("en_core_web_md", "en", "en", "local_load"),
        ValueError("bad config"),
        MemoryError(),
    ]:
        with patch.object(owner, name, side_effect=error):
            if isinstance(error, ClassificationModelLoadError):
                processor = processor_factory.create_pii_processor(Mock(), workflow_config)
                assert processor.model_load_failure is error
                assert len(processor.status.failures) == 1
            else:
                error_type = type(error)
                metadata = Mock()
                with pytest.raises(error_type):
                    processor_factory.create_pii_processor(metadata, workflow_config)


class HealthyClassificationProcessor(AutoClassificationProcessor):
    def create_column_tag_labels(self, column, sample_data):
        return []


class WiredWorkflow(AutoClassificationWorkflow):
    def test_connection(self):
        pass

    def _get_source_class(self):
        return SampleSource

    def _get_sink(self):
        return RecordingSink()

    def _get_sampler_processor(self):
        return RecordingSink()

    def _get_pii_processor(self):
        assert self.config.source.sourceConfig.config.enableAutoClassification
        return HealthyClassificationProcessor(self.config, self.metadata)


@pytest.mark.parametrize("enabled", [True, False])
@pytest.mark.parametrize("service", ["database", "storage", "messaging"])
def test_healthy_and_disabled_classification_preserve_service_workflow_wiring(tmp_path, enabled, service):
    from metadata.generated.schema.metadataIngestion.messagingServiceAutoClassificationPipeline import (
        MessagingServiceAutoClassificationPipeline,
    )
    from metadata.generated.schema.metadataIngestion.storageServiceAutoClassificationPipeline import (
        StorageServiceAutoClassificationPipeline,
    )

    source_configs = {
        "database": DatabaseServiceAutoClassificationPipeline,
        "storage": StorageServiceAutoClassificationPipeline,
        "messaging": MessagingServiceAutoClassificationPipeline,
    }
    workflow_config = deepcopy(config)
    workflow_config.source.sourceConfig.config = source_configs[service](enableAutoClassification=enabled)
    workflow = WiredWorkflow(config=workflow_config)
    status_file = tmp_path / "status.json"
    execute_workflow(workflow, {}, status_file)
    assert len(workflow.steps) == (3 if enabled else 2)
    assert len(workflow.steps[-1].received) == 5
    assert not workflow.get_failures()
    assert workflow.result_status() is WorkflowResultStatus.SUCCESS
    assert json.loads(status_file.read_text())["success"] is True


class CheckpointSource(SampleSource):
    table_batch_filter: Callable[[list[Table]], tuple[list[Table], int]]

    def __init__(self, tables: list[Table]) -> None:
        super().__init__()
        self.tables = tables
        self._progress_tracking = ProgressTracking(ProgressMode.MANUAL, "checkpoint fixture")
        self.progress_tracking = self._progress_tracking

    def _iter(self) -> Iterator[Either[ProfilerSourceAndEntity]]:
        progress = self.progress_tracking.manual
        progress.seed_scope_total("Table", "svc.db", len(self.tables))
        tables, recovered = self.table_batch_filter(self.tables)
        for table in tables:
            progress.track_asset("Table")
            yield Either(right=ProfilerSourceAndEntity.model_construct(entity=table))
        progress.reconcile_scope_total("Table", "svc.db", len(tables) + recovered)


class CheckpointSampler(RecordingSink):
    failed = frozenset()

    def _run(self, record):
        self.received.append(record.entity.id.root)
        if record.entity.id.root in self.failed:
            from metadata.generated.schema.entity.services.ingestionPipelines.status import StackTraceError

            return Either(left=StackTraceError(name=record.entity.name.root, error="sample failed"))
        return Either(right=SamplerResponse(entity=record.entity))


class CheckpointSink(RecordingSink):
    failed = frozenset()
    warned = frozenset()
    skipped = frozenset()

    def _run(self, record):
        from metadata.generated.schema.entity.services.ingestionPipelines.status import StackTraceError

        if record.entity.id.root in self.failed:
            self.status.failed(StackTraceError(name=record.entity.name.root, error="sample write failed"))
        if record.entity.id.root in self.warned:
            self.status.warning(record.entity.name.root, "Error patching tags for entity")
        if record.entity.id.root in self.skipped:
            return Either(right=None)
        return Either(right=record.entity)


class CheckpointCatalog:
    def __init__(self):
        self.rows = {}

    def lookup_checkpoints(self, fqn, run_id, entity_ids):
        from uuid import UUID

        return {
            UUID(key): self.rows[UUID(key)]
            for key in entity_ids
            if UUID(key) in self.rows and str(self.rows[UUID(key)].runId.root) == run_id
        }

    def put_checkpoint(self, fqn, run_id, entity_id, checkpoint):
        from uuid import UUID

        self.rows[UUID(entity_id)] = checkpoint
        return checkpoint


def checkpoint_workflow(catalog, tables, run_id, classification=False):
    from metadata.workflow.classification import ClassificationRecovery

    workflow = object.__new__(AutoClassificationWorkflow)
    workflow.config = deepcopy(config)
    workflow.config.ingestionPipelineFQN = "test.classify"
    workflow.config.pipelineRunId = run_id
    workflow.workflow_config = workflow.config.workflowConfig
    workflow.workflow_config.successThreshold = 80
    workflow._run_id = str(run_id)
    workflow.metadata = catalog
    workflow.source = CheckpointSource(tables)
    steps = {"sampler": CheckpointSampler()}
    if classification:
        steps["classifier"] = RecordingSink()
    steps["sink"] = CheckpointSink()
    workflow.steps = tuple(steps.values())
    workflow._recovery = ClassificationRecovery(workflow, {"source": workflow.source, **steps})
    workflow.source.table_batch_filter = workflow._recovery.batch
    return workflow


def test_restart_retries_returned_sink_failure_and_restores_completed_outcomes():
    tables = [sample_record().entity for _ in range(3)]
    catalog = CheckpointCatalog()
    run_id = uuid4()
    first = checkpoint_workflow(catalog, tables, run_id)
    first.steps[-1].warned = {tables[0].id.root, tables[1].id.root}
    first.steps[-1].failed = {tables[1].id.root}
    first.execute_internal()
    assert set(catalog.rows) == {tables[0].id.root, tables[2].id.root}
    replacement = checkpoint_workflow(catalog, list(reversed(tables)), run_id)
    assert replacement.source.status.total_records == 0
    assert replacement.source.progress_tracking.registry.assets_ingested() == 0
    replacement.execute_internal()
    assert replacement.steps[0].received == [tables[1].id.root]
    assert len(catalog.rows) == 3
    assert replacement.source.status.total_records == 3
    assert replacement.steps[-1].status.total_warnings == 1
    assert not replacement.steps[-1].status.failures
    assert replacement.source.progress_tracking.registry.global_counters() == [("Table", 3, 3)]
    repeated = checkpoint_workflow(catalog, tables, run_id)
    repeated.execute_internal()
    assert repeated.steps[0].received == []
    fresh = checkpoint_workflow(catalog, tables, uuid4())
    fresh.execute_internal()
    assert len(fresh.steps[0].received) == 3


def test_missing_result_without_errors_is_retried():
    tables = [sample_record().entity]
    catalog = CheckpointCatalog()
    run_id = uuid4()
    first = checkpoint_workflow(catalog, tables, run_id)
    first.steps[-1].skipped = {tables[0].id.root}
    first.execute_internal()
    assert not first.steps[-1].status.failures
    assert tables[0].id.root not in catalog.rows
    retry = checkpoint_workflow(catalog, tables, run_id)
    retry.execute_internal()
    assert retry.steps[0].received == [tables[0].id.root]


def test_batch_lookup_restores_warnings_and_counts_once():
    tables = [sample_record().entity for _ in range(2)]
    catalog = CheckpointCatalog()
    run_id = uuid4()
    first = checkpoint_workflow(catalog, tables, run_id)
    first.steps[-1].warned = {tables[0].id.root}
    first.execute_internal()
    retry = checkpoint_workflow(catalog, tables, run_id)
    retry.execute_internal()
    assert retry.steps[0].received == []
    assert retry.source.status.total_records == 2
    assert retry.steps[-1].status.total_warnings == 1
    assert retry.source.progress_tracking.registry.assets_ingested() == 2


def test_failed_lookup_counts_and_saves_replayed_tables_once():
    tables = [sample_record().entity for _ in range(2)]
    catalog = CheckpointCatalog()
    run_id = uuid4()
    first = checkpoint_workflow(catalog, tables[:1], run_id)
    first.steps[-1].warned = {tables[0].id.root}
    first.execute_internal()
    with patch.object(catalog, "lookup_checkpoints", side_effect=TimeoutError):
        retry = checkpoint_workflow(catalog, tables, run_id)
        retry.execute_internal()
    assert retry.steps[0].received == [table.id.root for table in tables]
    assert retry.source.progress_tracking.registry.assets_ingested() == 2
    assert retry.source.progress_tracking.registry.global_counters() == [("Table", 2, 2)]
    assert set(catalog.rows) == {table.id.root for table in tables}
    assert all(row.warnings.model_dump() == {} for row in catalog.rows.values())


@pytest.mark.parametrize("errors", [2, 25, 30])
def test_recovered_sampler_errors_do_not_affect_final_threshold(errors):
    tables = [sample_record().entity for _ in range(100)]
    catalog = CheckpointCatalog()
    run_id = uuid4()
    first = checkpoint_workflow(catalog, tables, run_id, classification=True)
    first.steps[0].failed = {table.id.root for table in tables[:errors]}
    first.execute_internal()
    assert len(catalog.rows) == 100 - errors
    replacement = checkpoint_workflow(catalog, tables, run_id, classification=True)
    replacement.execute_internal()
    assert len(replacement.steps[0].received) == errors
    assert replacement.source.status.total_records == 100
    for step in replacement.steps:
        assert step.status.total_records == 100
        assert not step.status.failures
        assert replacement._step_meets_success_threshold(step)
    assert replacement.calculate_success() == 100
    assert replacement.source.progress_tracking.registry.assets_ingested() == 100


@pytest.mark.parametrize("errors,score,passes", [(2, 98.0, True), (20, 80.0, True), (21, 79.0, False)])
def test_unresolved_sampler_errors_keep_existing_threshold(errors, score, passes):
    tables = [sample_record().entity for _ in range(100)]
    catalog = CheckpointCatalog()
    run_id = uuid4()
    first = checkpoint_workflow(catalog, tables, run_id, classification=True)
    failures = {table.id.root for table in tables[:errors]}
    first.steps[0].failed = failures
    first.execute_internal()
    replacement = checkpoint_workflow(catalog, tables, run_id, classification=True)
    replacement.steps[0].failed = failures
    replacement.execute_internal()
    assert replacement.steps[0].status.total_records == 100 - errors
    assert len(replacement.steps[0].status.failures) == errors
    assert replacement.steps[0].status.calculate_success() == score
    assert replacement._step_meets_success_threshold(replacement.steps[0]) is passes
    assert len(catalog.rows) == 100 - errors


def test_checkpoint_outage_does_not_hide_locally_completed_assets():
    tables = [sample_record().entity for _ in range(3)]
    catalog = CheckpointCatalog()
    with (
        patch.object(
            catalog,
            "lookup_checkpoints",
            side_effect=TimeoutError,
        ),
    ):
        workflow = checkpoint_workflow(catalog, tables, uuid4())
        workflow.execute_internal()
    assert workflow.source.progress_tracking.registry.assets_ingested() == 3
    assert len(workflow.steps[0].received) == 3
    assert set(catalog.rows) == {table.id.root for table in tables}


@pytest.mark.parametrize("has_existing_progress", [False, True])
def test_restored_status_snapshot_separates_distinct_assets_from_emissions(
    monkeypatch: pytest.MonkeyPatch, has_existing_progress: bool
) -> None:
    tables = [sample_record().entity for _ in range(2)]
    catalog = CheckpointCatalog()
    run_id = uuid4()
    first = checkpoint_workflow(catalog, tables, run_id)
    first.steps[0].failed = {tables[0].id.root}
    first.execute_internal()
    replacement = checkpoint_workflow(catalog, tables, run_id)
    replacement.source.progress_tracking.manual.seed_scope_total("Table", "svc.db", 2)
    replacement.source.table_batch_filter(tables)
    tracker = ProgressTrackerState()
    monkeypatch.setattr(tracker, "_progress", {})
    if has_existing_progress:
        tracker.set_total("Database", 2)
        tracker.set_total("Table", 5)
    snapshot = replacement.build_ingestion_status().root
    assert snapshot[0].records == 1
    assert snapshot[0].progress["Table"].processed == 1
    assert snapshot[0].progress["Table"].total == 2
    assert snapshot[0].progress.get("Database") == (Progress(total=2) if has_existing_progress else None)
    assert snapshot[1].errors == 0


@pytest.mark.parametrize(
    "failed_attempts,saved_indices", [({1, 3}, [1, 3, 4]), ({1, 2}, [2, 3, 4]), ({1, 2, 3, 4, 5}, [])]
)
def test_checkpoint_writes_continue_after_failures(failed_attempts, saved_indices):
    tables = [sample_record().entity for _ in range(5)]
    catalog = CheckpointCatalog()
    attempts = []
    save = catalog.put_checkpoint

    def intermittent_write(fqn, run_id, entity_id, checkpoint):
        attempts.append(entity_id)
        if len(attempts) in failed_attempts:
            raise TimeoutError("checkpoint write timed out")
        return save(fqn, run_id, entity_id, checkpoint)

    with patch.object(catalog, "put_checkpoint", side_effect=intermittent_write):
        workflow = checkpoint_workflow(catalog, tables, uuid4())
        workflow.execute_internal()

    assert set(catalog.rows) == {tables[index].id.root for index in saved_indices}
    assert len(attempts) == 5
    assert workflow.source.progress_tracking.registry.assets_ingested() == 5


@pytest.mark.parametrize("status", [400, 401, 403, 404, 405])
def test_permanent_checkpoint_error_preserves_future_write_attempts_and_processing(status):
    from requests import HTTPError, Response

    from metadata.ingestion.ometa.client import APIError

    tables = [sample_record().entity for _ in range(3)]
    catalog = CheckpointCatalog()
    response = Response()
    response.status_code = status
    error = APIError({"message": "checkpoint unavailable"}, HTTPError(response=response))
    with patch.object(catalog, "put_checkpoint", side_effect=error) as save:
        workflow = checkpoint_workflow(catalog, tables, uuid4())
        workflow.execute_internal()

    assert catalog.rows == {}
    assert save.call_count == 3
    assert len(workflow.steps[0].received) == 3
    assert workflow.source.progress_tracking.registry.assets_ingested() == 3


def test_checkpoint_lookup_chunks_large_discovery_batch():
    tables = [sample_record().entity for _ in range(205)]
    catalog = CheckpointCatalog()
    run_id = uuid4()
    checkpoint_workflow(catalog, tables, run_id).execute_internal()
    lookup = catalog.lookup_checkpoints
    batch_sizes = []

    def bounded_lookup(fqn, run_id, entity_ids):
        if len(entity_ids) > 100:
            raise ValueError("lookup exceeds API limit")
        batch_sizes.append(len(entity_ids))
        return lookup(fqn, run_id, entity_ids)

    with patch.object(catalog, "lookup_checkpoints", side_effect=bounded_lookup):
        replacement = checkpoint_workflow(catalog, tables, run_id)
        replacement.execute_internal()

    assert batch_sizes == [100, 100, 5]
    assert replacement.steps[0].received == []
    assert replacement.source.status.total_records == 205
    assert replacement.source.progress_tracking.registry.assets_ingested() == 205


def test_checkpoint_lookups_continue_after_consecutive_failures():
    tables = [sample_record().entity for _ in range(205)]
    catalog = CheckpointCatalog()
    run_id = uuid4()
    checkpoint_workflow(catalog, tables, run_id).execute_internal()
    lookup = catalog.lookup_checkpoints
    attempts = 0

    def intermittent_lookup(*args):
        nonlocal attempts
        attempts += 1
        if attempts <= 2:
            raise TimeoutError("checkpoint lookup timed out")
        return lookup(*args)

    with patch.object(catalog, "lookup_checkpoints", side_effect=intermittent_lookup):
        replacement = checkpoint_workflow(catalog, tables, run_id)
        replacement.execute_internal()

    assert attempts == 3
    assert replacement.steps[0].received == [table.id.root for table in tables[:200]]


def test_failed_lookup_does_not_inflate_success_from_previous_markers():
    tables = [sample_record().entity for _ in range(100)]
    catalog = CheckpointCatalog()
    run_id = uuid4()
    failures = {table.id.root for table in tables[:25]}
    first = checkpoint_workflow(catalog, tables, run_id)
    first.steps[0].failed = failures
    first.execute_internal()
    assert len(catalog.rows) == 75
    with patch.object(catalog, "lookup_checkpoints", side_effect=TimeoutError):
        replacement = checkpoint_workflow(catalog, tables, run_id)
        replacement.steps[0].failed = failures
        replacement.execute_internal()
    assert replacement.steps[0].status.total_records == 75
    assert replacement.steps[0].status.calculate_success() == 75
    assert not replacement._step_meets_success_threshold(replacement.steps[0])
    assert replacement.source.progress_tracking.registry.global_counters() == [("Table", 100, 100)]
    assert set(catalog.rows) == {table.id.root for table in tables[25:]}


@pytest.mark.parametrize("workflow_class", [AutoClassificationWorkflow, ProfilerWorkflow])
@pytest.mark.parametrize("state", [PipelineState.running, PipelineState.success, PipelineState.failed])
def test_pipeline_status_end_date_follows_running_or_terminal_state(workflow_class, state):
    run_id = uuid4()
    workflow = object.__new__(workflow_class)
    workflow.config = deepcopy(config)
    workflow.config.ingestionPipelineFQN = "test.classify"
    workflow.config.pipelineRunId = run_id
    workflow.config.sink = SinkConfig(type="metadata-rest", config={})
    workflow._run_id = str(run_id)
    workflow._ingestion_pipeline = SimpleNamespace(fullyQualifiedName=SimpleNamespace(root="test.classify"))
    workflow.metadata = Mock()
    workflow.metadata.get_pipeline_status.return_value = PipelineStatus(
        runId=workflow._run_id, pipelineState=PipelineState.failed, startDate=100, timestamp=200, endDate=1000
    )

    workflow.set_ingestion_pipeline_status(state)

    sent = workflow.metadata.create_or_update_pipeline_status.call_args.args[1]
    assert sent.pipelineState is state
    if state is PipelineState.running:
        assert sent.endDate is None
    else:
        assert sent.endDate is not None and sent.endDate.root > 1000
    assert sent.startDate.root == 100
    assert sent.timestamp.root == 200


def test_fetcher_counts_recovered_and_fresh_tables_once_even_when_processing_fails() -> None:
    tables = [sample_record().entity for _ in range(80)]
    catalog = CheckpointCatalog()
    run_id = uuid4()
    checkpoint_workflow(catalog, tables[:60], run_id).execute_internal()

    listed = [tables[0], *tables, tables[-1]]
    replacement = checkpoint_workflow(catalog, listed, run_id)
    source = replacement.source
    metadata = Mock()
    metadata.list_entities.return_value = SimpleNamespace(total=len(listed))
    database = Database(
        id=uuid4(), name="db", fullyQualifiedName="svc.db", service=EntityReference(id=uuid4(), type="databaseService")
    )
    metadata.list_all_entities.side_effect = [iter([database]), iter(listed)]
    strategy = DatabaseFetcherStrategy(
        replacement.config, metadata, None, source.status, source.progress_tracking.manual
    )
    strategy.table_batch_filter = source.table_batch_filter

    registry = source.progress_tracking.registry
    sampler = replacement.steps[0]
    sampler.failed = {tables[60].id.root}
    sample = sampler._run
    progress_at_sampling = []

    def observe_sampling(record: ProfilerSourceAndEntity) -> Either[SamplerResponse]:
        progress_at_sampling.append((registry.global_counters(), registry.eta_seconds()))
        return sample(record)

    with (
        patch.object(source, "_iter", strategy.fetch),
        patch.object(sampler, "_run", side_effect=observe_sampling),
        patch.object(registry, "elapsed_seconds", return_value=2),
        patch(
            "metadata.profiler.source.fetcher.fetcher_strategy.profiler_source_factory.create",
            return_value=Mock(spec=ProfilerSourceInterface),
        ),
    ):
        replacement.execute_internal()

    assert progress_at_sampling[0] == ([("Table", 61, 82)], 42)
    assert sampler.received == [table.id.root for table in tables[60:]]
    assert source.status.total_records == 80
    assert registry.global_counters() == [("Table", 80, 80)]
    assert registry.assets_ingested() == 80
    assert registry.restored_counts() == {"Table": 60}
    assert len(catalog.rows) == 79
    assert tables[60].id.root not in catalog.rows
    assert sampler.status.calculate_success() == 98.75
    assert replacement._step_meets_success_threshold(sampler)


@pytest.mark.parametrize("failure_at", [0, 2])
def test_model_load_failure_leaves_unclassified_tables_for_same_run_retry(failure_at):
    tables = [sample_record().entity for _ in range(3)]
    catalog = CheckpointCatalog()
    run_id = uuid4()
    first = checkpoint_workflow(catalog, tables, run_id, classification=True)
    failure = ClassificationModelLoadError("en_core_web_md", "en", "en", "local_load")

    class FailingClassificationProcessor(HealthyClassificationProcessor):
        calls = 0

        def create_column_tag_labels(self, column, sample_data):
            self.calls += 1
            if self.calls == failure_at:
                raise failure
            return []

    processor = (
        UnavailableClassificationProcessor(first.config, first.metadata, failure)
        if failure_at == 0
        else FailingClassificationProcessor(first.config, first.metadata)
    )
    first.steps = (first.steps[0], processor, first.steps[-1])
    first._recovery.steps["classifier"] = processor
    first.execute_internal()

    completed = max(failure_at - 1, 0)
    assert set(catalog.rows) == {table.id.root for table in tables[:completed]}
    assert first.source.progress_tracking.registry.global_counters() == [("Table", len(tables), len(tables))]
    assert first.steps[-1].status.total_records == len(tables)
    assert len(processor.status.failures) == 1
    assert not first._step_meets_success_threshold(processor)

    replacement = checkpoint_workflow(catalog, tables, run_id, classification=True)
    healthy = HealthyClassificationProcessor(replacement.config, replacement.metadata)
    replacement.steps = (replacement.steps[0], healthy, replacement.steps[-1])
    replacement._recovery.steps["classifier"] = healthy
    replacement.execute_internal()

    assert set(catalog.rows) == {table.id.root for table in tables}
    assert len(replacement.steps[0].received) == len(tables) - completed
    assert replacement.source.progress_tracking.registry.global_counters() == [("Table", len(tables), len(tables))]
    assert healthy.status.total_records == len(tables)
    assert not healthy.status.failures
    assert replacement._step_meets_success_threshold(healthy)


@pytest.mark.parametrize(
    ("service", "source_type"),
    [("database", "postgres"), ("storage", "S3"), ("messaging", "Kafka")],
)
def test_auto_classification_workflow_rejects_any_language_with_spacy_model_before_init(service, source_type):
    from metadata.generated.schema.metadataIngestion.messagingServiceAutoClassificationPipeline import (
        MessagingServiceAutoClassificationPipeline,
    )
    from metadata.generated.schema.metadataIngestion.storageServiceAutoClassificationPipeline import (
        StorageServiceAutoClassificationPipeline,
    )

    source_configs = {
        "database": DatabaseServiceAutoClassificationPipeline,
        "storage": StorageServiceAutoClassificationPipeline,
        "messaging": MessagingServiceAutoClassificationPipeline,
    }
    workflow_config = deepcopy(config)
    workflow_config.source.type = source_type
    workflow_config.source.sourceConfig.config = source_configs[service](
        classificationLanguage=ClassificationLanguage.any,
        spacyModel="en_core_web_trf",
    )

    with patch("metadata.workflow.base.create_ometa_client") as create_client:
        with pytest.raises(InvalidWorkflowException, match=r"spacyModel.*any"):
            AutoClassificationWorkflow(workflow_config)

        with pytest.raises(ParsingConfigurationError, match=r"spacyModel.*any"):
            AutoClassificationWorkflow.create(workflow_config.model_dump())

        create_client.assert_not_called()
