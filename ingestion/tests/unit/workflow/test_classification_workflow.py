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
from threading import Event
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
        self.fail_on = fail_on
        self.second_sampled = Event()

    def _run(self, record):
        self.sampled.append(record.entity.name.root)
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


@pytest.mark.parametrize("names", [[], ["one"], ["one", "skip", "three", "four"]])
def test_database_sampling_prefetch_is_bounded_and_ordered(names):
    workflow = WiredWorkflow(config=deepcopy(config))
    sampler = PrefetchSampler()
    workflow.source = OrderedSource(names)
    workflow.steps = (sampler, RecordingSink())
    original_client = sampler.metadata
    try:
        workflow.execute_internal()
        assert sampler.sampled == names
        assert [record.entity.name.root for record in workflow.steps[-1].received] == [n for n in names if n != "skip"]
        assert sampler.metadata is original_client
    finally:
        workflow.stop()


def test_database_sampling_overlaps_only_the_next_table():
    workflow = WiredWorkflow(config=deepcopy(config))
    sampler = PrefetchSampler()
    workflow.source = OrderedSource(["one", "two", "three"])

    class BlockingSink(RecordingSink):
        def _run(self, record):
            if record.entity.name.root == "one":
                assert sampler.second_sampled.wait(2), "the next table did not sample during writing"
                assert sampler.sampled == ["one", "two"]
                assert workflow.source.yielded == ["one", "two"]
            return super()._run(record)

    workflow.steps = (sampler, BlockingSink())
    try:
        workflow.execute_internal()
        assert [record.entity.name.root for record in workflow.steps[-1].received] == ["one", "two", "three"]
    finally:
        workflow.stop()


def test_fatal_prefetch_failure_propagates_after_prior_result():
    workflow = WiredWorkflow(config=deepcopy(config))
    sampler = PrefetchSampler(fail_on="two")
    workflow.source = OrderedSource(["one", "two", "three"])
    workflow.steps = (sampler, RecordingSink())
    with patch("metadata.workflow.classification.create_ometa_client") as create_client:
        try:
            with pytest.raises(WorkflowFatalError, match="sampling failed"):
                workflow.execute_internal()
            assert [record.entity.name.root for record in workflow.steps[-1].received] == ["one"]
            assert sampler.sampled == ["one", "two"]
            create_client.return_value.close.assert_called_once()
        finally:
            workflow.stop()


def test_downstream_failure_waits_for_sampling_before_client_cleanup():
    workflow = WiredWorkflow(config=deepcopy(config))
    sampling = Event()
    release = Event()
    completed = Event()

    class BlockingSampler(PrefetchSampler):
        def _run(self, record):
            if record.entity.name.root == "two":
                sampling.set()
                assert release.wait(2)
                completed.set()
            return super()._run(record)

    class FailingSink(RecordingSink):
        def _run(self, record):
            assert sampling.wait(2)
            release.set()
            raise WorkflowFatalError("writing failed")

    sampler = BlockingSampler()
    workflow.source = OrderedSource(["one", "two", "three"])
    workflow.steps = (sampler, FailingSink())
    with patch("metadata.workflow.classification.create_ometa_client") as create_client:
        create_client.return_value.close.side_effect = lambda: (
            completed.is_set() or pytest.fail("closed while sampling")
        )
        try:
            with pytest.raises(WorkflowFatalError, match="writing failed"):
                workflow.execute_internal()
            assert completed.is_set()
            assert sampler.sampled == ["one", "two"]
            create_client.return_value.close.assert_called_once()
        finally:
            release.set()
            workflow.stop()


def test_overlapping_warnings_stay_with_their_own_step():
    from metadata.utils.logger import ingestion_logger

    workflow = WiredWorkflow(config=deepcopy(config))
    writing = Event()
    warned = Event()

    class WarningSampler(PrefetchSampler):
        def _run(self, record):
            if record.entity.name.root == "two":
                assert writing.wait(2)
                ingestion_logger().warning("sampling warning")
                warned.set()
            return super()._run(record)

    class WarningSink(RecordingSink):
        def _run(self, record):
            if record.entity.name.root == "one":
                writing.set()
                assert warned.wait(2)
                ingestion_logger().warning("writing warning")
            return super()._run(record)

    sampler = WarningSampler()
    sink = WarningSink()
    workflow.source = OrderedSource(["one", "two"])
    workflow.steps = (sampler, sink)
    try:
        workflow.execute_internal()
        assert len(sampler.status.warnings) == 1
        assert len(sink.status.warnings) == 1
        assert "sampling warning" in str(sampler.status.warnings)
        assert "writing warning" in str(sink.status.warnings)
    finally:
        workflow.stop()


def test_fatal_discovery_error_does_not_drop_the_sampled_table():
    workflow = WiredWorkflow(config=deepcopy(config))

    class FailingSource(OrderedSource):
        def _iter(self):
            yield from super()._iter()
            raise WorkflowFatalError("discovery failed")

    workflow.source = FailingSource(["one"])
    sampler = PrefetchSampler()
    workflow.steps = (sampler, RecordingSink())
    try:
        with pytest.raises(WorkflowFatalError, match="discovery failed"):
            workflow.execute_internal()
        assert [record.entity.name.root for record in workflow.steps[-1].received] == ["one"]
    finally:
        workflow.stop()


@pytest.mark.parametrize("service", ["disabled_database", "storage", "messaging"])
def test_other_classification_paths_keep_sampling_serial(service):
    from metadata.generated.schema.metadataIngestion.messagingServiceAutoClassificationPipeline import (
        MessagingServiceAutoClassificationPipeline,
    )
    from metadata.generated.schema.metadataIngestion.storageServiceAutoClassificationPipeline import (
        StorageServiceAutoClassificationPipeline,
    )

    source_configs = {
        "disabled_database": DatabaseServiceAutoClassificationPipeline(enableAutoClassification=False),
        "storage": StorageServiceAutoClassificationPipeline(),
        "messaging": MessagingServiceAutoClassificationPipeline(),
    }
    workflow_config = deepcopy(config)
    workflow_config.source.sourceConfig.config = source_configs[service]
    workflow = WiredWorkflow(config=workflow_config)
    sampler = PrefetchSampler()
    workflow.source = OrderedSource(["one", "two"])

    class SerialSink(RecordingSink):
        def _run(self, record):
            assert len(sampler.sampled) == len(self.received) + 1
            return super()._run(record)

    workflow.steps = (sampler, SerialSink())
    with patch("metadata.workflow.classification.create_ometa_client") as create_client:
        try:
            workflow.execute_internal()
            assert len(workflow.steps[-1].received) == 2
            create_client.assert_not_called()
        finally:
            workflow.stop()


@pytest.mark.parametrize("close_raises", [False, True])
def test_source_iterator_cleanup_always_restores_and_closes_sampling_client(close_raises):
    workflow = WiredWorkflow(config=deepcopy(config))
    sampler = PrefetchSampler()
    workflow.steps = (sampler, RecordingSink())
    original_client = sampler.metadata
    records = iter([sample_record()])

    class RaisingCloseIterator:
        def __iter__(self):
            return self

        def __next__(self):
            return next(records)

        def close(self):
            raise ValueError("iterator close failed")

    source_records = RaisingCloseIterator() if close_raises else records
    with (
        patch.object(workflow.source, "run", return_value=source_records),
        patch("metadata.workflow.classification.create_ometa_client") as create_client,
    ):
        try:
            if close_raises:
                with pytest.raises(ValueError, match="iterator close failed"):
                    workflow.execute_internal()
            else:
                workflow.execute_internal()
            assert len(workflow.steps[-1].received) == 1
            assert sampler.metadata is original_client
            assert not sampler._warning_handler.filters
            assert not workflow.source._warning_handler.filters
            create_client.return_value.close.assert_called_once()
        finally:
            workflow.stop()
