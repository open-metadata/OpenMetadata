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
from copy import deepcopy
from threading import Barrier, Event
from unittest.mock import Mock, patch
from uuid import uuid4

import pytest

from metadata.cli.common import execute_workflow
from metadata.config.common import WorkflowExecutionError
from metadata.generated.schema.entity.data.table import Column, DataType, Table
from metadata.generated.schema.entity.services.connections.metadata.openMetadataConnection import OpenMetadataConnection
from metadata.generated.schema.entity.services.ingestionPipelines.ingestionPipeline import PipelineState
from metadata.generated.schema.metadataIngestion.databaseServiceAutoClassificationPipeline import (
    DatabaseServiceAutoClassificationPipeline,
)
from metadata.generated.schema.metadataIngestion.workflow import (
    LogLevels,
    OpenMetadataWorkflowConfig,
    SourceConfig,
    WorkflowConfig,
)
from metadata.generated.schema.metadataIngestion.workflow import Source as SourceConfigModel
from metadata.generated.schema.type.classificationLanguages import (
    ClassificationLanguage,
)
from metadata.ingestion.api.models import Either
from metadata.ingestion.api.parser import InvalidWorkflowException, ParsingConfigurationError
from metadata.ingestion.api.step import WorkflowFatalError
from metadata.ingestion.api.steps import Processor, Sink, Source
from metadata.pii.base_processor import AutoClassificationProcessor, UnavailableClassificationProcessor
from metadata.pii.model_loading import ClassificationModelLoadError
from metadata.sampler.models import SamplerResponse
from metadata.sampler.processor import SamplerProcessor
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
            hostPort="http://localhost:8585/api",
            authProvider="openmetadata",
            securityConfig={"jwtToken": "test-token"},
            forceEntityOverwriting=True,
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
        self.steps = (PrefetchSampler(), processor, RecordingSink())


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
        return PrefetchSampler()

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
    sampled_at_write = []

    class ObservingSink(RecordingSink):
        def _run(self, record):
            sampled_at_write.append(len(workflow.steps[0].sampled))
            return super()._run(record)

    workflow.steps = (*workflow.steps[:-1], ObservingSink())
    status_file = tmp_path / "status.json"
    execute_workflow(workflow, {}, status_file)
    if service != "database" or not enabled:
        assert sampled_at_write == [1, 2, 3, 4, 5]
    assert len(workflow.steps) == (3 if enabled else 2)
    assert len(workflow.steps[-1].received) == 5
    assert not workflow.get_failures()
    assert workflow.result_status() is WorkflowResultStatus.SUCCESS
    assert json.loads(status_file.read_text())["success"] is True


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


class PrefetchSampler(SamplerProcessor):
    def __init__(self, fail_on=None):
        Processor.__init__(self)
        self.metadata = object()
        self.sampled = []
        self.clients = []
        self.fail_on = fail_on
        self.second_sampled = Event()

    def _run(self, record):
        self.sampled.append(record.entity.name.root)
        self.clients.append(self.metadata)
        if len(self.sampled) == 2:
            self.second_sampled.set()
        if record.entity.name.root == self.fail_on:
            raise WorkflowFatalError("sampling failed")
        if record.entity.name.root == "skip":
            return Either(right=None)
        return Either(right=record)

    def close(self):
        pass


class OrderedSource(SampleSource):
    def __init__(self, names):
        super().__init__()
        self.names = names
        self.yielded = []

    def _iter(self):
        for name in self.names:
            self.yielded.append(name)
            record = sample_record()
            record.entity.name = type(record.entity.name)(name)
            yield Either(right=record)


@pytest.fixture
def prefetch_workflow():
    workflow = WiredWorkflow(config=deepcopy(config))
    workflow.source = OrderedSource(["one", "two", "three"])
    workflow.steps = (PrefetchSampler(), RecordingSink())
    try:
        yield workflow
    finally:
        workflow.stop()


def test_sampling_preserves_order_skips_and_bounded_overlap(prefetch_workflow):
    workflow = prefetch_workflow
    sampler = workflow.steps[0]
    original_client = sampler.metadata
    observed = []
    workflow.source = OrderedSource(["one", "skip", "three", "four"])

    class ObservingSink(RecordingSink):
        def _run(self, record):
            if record.entity.name.root == "one":
                overlapping = sampler.second_sampled.wait(2)
                observed.append((overlapping, sampler.sampled.copy(), workflow.source.yielded.copy()))
            return super()._run(record)

    workflow.steps = (sampler, ObservingSink())
    workflow.execute_internal()
    assert observed == [(True, ["one", "skip"], ["one", "skip"])]
    assert sampler.sampled == ["one", "skip", "three", "four"]
    assert [record.entity.name.root for record in workflow.steps[-1].received] == ["one", "three", "four"]
    assert sampler.clients[0] is not original_client
    assert all(client is sampler.clients[0] for client in sampler.clients)
    assert sampler.metadata is original_client


def test_single_table_reaches_the_sink(prefetch_workflow):
    workflow = prefetch_workflow
    workflow.source = OrderedSource(["one"])
    workflow.execute_internal()
    assert workflow.steps[0].sampled == ["one"]
    assert [record.entity.name.root for record in workflow.steps[-1].received] == ["one"]


def test_fatal_sampling_failure_preserves_prior_result(prefetch_workflow):
    workflow = prefetch_workflow
    workflow.steps[0].fail_on = "two"
    with patch("metadata.workflow.classification.create_ometa_client") as create_client:
        with pytest.raises(WorkflowFatalError, match="sampling failed"):
            workflow.execute_internal()
        create_client.return_value.close.assert_called_once()
    assert [record.entity.name.root for record in workflow.steps[-1].received] == ["one"]
    assert workflow.steps[0].sampled == ["one", "two"]


def test_fatal_write_waits_for_sampling_before_client_cleanup(prefetch_workflow):
    workflow = prefetch_workflow
    client = Mock()
    sampling = Barrier(2, timeout=2)
    completed = Event()
    closed_after_completion = []

    class BlockingSampler(PrefetchSampler):
        def run(self, record):
            if record.entity.name.root == "two":
                sampling.wait()
            try:
                return super().run(record)
            finally:
                if record.entity.name.root == "two":
                    completed.set()

    class FailingSink(RecordingSink):
        def _run(self, record):
            sampling.wait()
            raise WorkflowFatalError("writing failed")

    workflow.steps = (BlockingSampler(), FailingSink())
    client.close.side_effect = lambda: closed_after_completion.append(completed.is_set())
    with (
        patch("metadata.workflow.classification.create_ometa_client", return_value=client),
        pytest.raises(WorkflowFatalError, match="writing failed"),
    ):
        workflow.execute_internal()
    client.close.assert_called_once()
    assert closed_after_completion == [True]
    assert workflow.steps[0].sampled == ["one", "two"]


def test_overlapping_warnings_stay_with_their_own_step(prefetch_workflow):
    from metadata.utils.logger import ingestion_logger

    workflow = prefetch_workflow
    overlap = Barrier(2, timeout=2)

    class WarningSampler(PrefetchSampler):
        def _run(self, record):
            if record.entity.name.root == "two":
                overlap.wait()
                ingestion_logger().warning("sampling warning")
                overlap.wait()
            return super()._run(record)

    class WarningSink(RecordingSink):
        def _run(self, record):
            if record.entity.name.root == "one":
                overlap.wait()
                ingestion_logger().warning("writing warning")
                overlap.wait()
            return super()._run(record)

    sampler, sink = WarningSampler(), WarningSink()
    workflow.steps = (sampler, sink)
    workflow.execute_internal()
    assert not sampler.status.failures and not sink.status.failures
    assert len(sampler.status.warnings) == len(sink.status.warnings) == 1
    assert "sampling warning" in str(sampler.status.warnings)
    assert "writing warning" in str(sink.status.warnings)


def test_fatal_discovery_error_propagates_before_writing_the_current_sample(prefetch_workflow):
    workflow = prefetch_workflow

    class FailingSource(OrderedSource):
        def _iter(self):
            yield from super()._iter()
            raise WorkflowFatalError("discovery failed")

    workflow.source = FailingSource(["one"])
    with pytest.raises(WorkflowFatalError, match="discovery failed"):
        workflow.execute_internal()
    assert workflow.steps[0].sampled == ["one"]
    assert workflow.steps[-1].received == []
