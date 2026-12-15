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
"""Run the table pipeline with real steps and controlled source/catalog boundaries."""

from contextlib import ExitStack
from threading import Barrier, Event, Thread, get_ident
from types import SimpleNamespace
from unittest.mock import MagicMock
from uuid import UUID

import pytest

from _openmetadata_testutils.factories.metadata.generated.schema.entity.classification.classification import (
    ClassificationFactory,
)
from _openmetadata_testutils.factories.metadata.generated.schema.entity.classification.tag import TagFactory
from metadata.generated.schema.entity.data.table import Column, Table, TableData
from metadata.ingestion.api.parser import parse_workflow_config_gracefully
from metadata.ingestion.api.step import WorkflowFatalError
from metadata.ingestion.sink.metadata_rest import MetadataRestSink
from metadata.pii.algorithms.presidio_utils import SharedClassificationModels
from metadata.pii.classification_manager import ClassificationManager
from metadata.pii.model_loading import ClassificationModelLoadError
from metadata.pii.models import ScoredTag
from metadata.pii.tag_processor import TagProcessor
from metadata.profiler.api.models import ProfilerProcessorConfig
from metadata.profiler.source.model import ProfilerSourceAndEntity
from metadata.profiler.source.profiler_source_interface import ProfilerSourceInterface
from metadata.sampler.processor import SamplerProcessor
from metadata.utils.logger import ingestion_logger
from metadata.workflow.classification import AutoClassificationWorkflow
from metadata.workflow.classification_jobs import (
    TableClassificationWorker,
    run_table_classification,
)


def _workflow(config):
    workflow = AutoClassificationWorkflow.__new__(AutoClassificationWorkflow)
    workflow.config = config
    return workflow


def _record(number):
    return ProfilerSourceAndEntity(
        profiler_source=MagicMock(spec=ProfilerSourceInterface),
        entity=Table(
            id=UUID(int=number),
            name=f"table_{number}",
            fullyQualifiedName=f"svc.db.schema.table_{number}",
            columns=[
                Column(name="email", dataType="VARCHAR", fullyQualifiedName=f"svc.db.schema.table_{number}.email")
            ],
        ),
    )


class FixtureCatalog:
    def __init__(self, samples, tags):
        self.owner_thread = get_ident()
        self.samples = samples
        self.tags = tags
        self.closed = False

    def get_profiler_config_settings(self):
        return None

    def ingest_table_sample_data(self, table, sample_data):
        assert get_ident() == self.owner_thread
        self.samples.append((table.id.root, sample_data.rows))
        return sample_data

    def patch_column_tags(self, entity, column_tags):
        assert get_ident() == self.owner_thread
        self.tags.append((entity.id.root, [item.tag_label.tagFQN.root for item in column_tags]))
        return entity

    def close(self):
        self.closed = True


@pytest.fixture
def pipeline(monkeypatch):
    config = parse_workflow_config_gracefully(
        {
            "source": {
                "type": "sqlite",
                "serviceName": "svc",
                "sourceConfig": {
                    "config": {
                        "type": "AutoClassification",
                        "enableAutoClassification": True,
                        "storeSampleData": True,
                    }
                },
            },
            "sink": {"type": "metadata-rest", "config": {}},
            "workflowConfig": {"openMetadataServerConfig": {"hostPort": "http://localhost:8585/api"}},
        }
    )
    classification = ClassificationFactory(
        id=UUID(int=100),
        fqn="PII",
        description="fixture",
        mutuallyExclusive=False,
        autoClassificationConfig__enabled=True,
        autoClassificationConfig__minimumConfidence=0.6,
    )
    tag = TagFactory(
        id=UUID(int=101),
        tag_name="Email",
        tag_classification=classification,
        description="fixture",
        autoClassificationEnabled=False,
    )
    samples = []
    tags = []
    clients = []
    samplers = []
    sample_gate = None
    failed_ids = set()
    emit_warnings = set()

    class Sampler:
        closed = False

        def __init__(self, entity):
            self.entity = entity
            samplers.append(self)

        @classmethod
        def create(cls, **kwargs):
            return cls(kwargs["entity"])

        @classmethod
        def is_skippable_sampling_error(cls, exc):
            return False

        def generate_sample_data(self, settings):
            if sample_gate:
                sample_gate.wait(timeout=3)
            if self.entity.id.root in emit_warnings:
                ingestion_logger().warning("sample warning for %s", self.entity.id.root.int)
            if self.entity.id.root in failed_ids:
                raise ValueError("sample failed")
            return TableData(columns=["email"], rows=[[f"person{self.entity.id.root.int}@example.org"]])

        def close(self):
            self.closed = True

    class Adapter:
        def get_columns(self, entity):
            return entity.columns

        def build_sampler_kwargs(self, config, metadata, entity, *_):
            return {"entity": entity}

    monkeypatch.setattr("metadata.sampler.processor.adapter_for", lambda entity: Adapter())
    monkeypatch.setattr("metadata.sampler.processor.import_sampler_class", lambda *args, **kwargs: Sampler)
    manager = SimpleNamespace(
        get_enabled_classifications=lambda **kwargs: [classification],
        get_enabled_tags=lambda **kwargs: [tag],
    )

    def score(column, data, candidate_tags):
        return [ScoredTag(tag=tag, score=1, reason="fixture email")]

    def worker():
        metadata = FixtureCatalog(samples, tags)
        clients.append(metadata)
        sampler = SamplerProcessor(config=config, metadata=metadata, profiler_config_class=ProfilerProcessorConfig)
        classifier = TagProcessor(
            config=config, metadata=metadata, classification_manager=manager, score_tags_for_column=score
        )
        sink = MetadataRestSink.create({}, metadata)
        cleanup = ExitStack()
        for resource in (metadata, sampler, classifier, sink):
            cleanup.callback(resource.close)
        steps = (
            (sampler, classifier, sink)
            if config.source.sourceConfig.config.enableAutoClassification
            else (sampler, sink)
        )
        return TableClassificationWorker(steps, cleanup)

    def overlap():
        nonlocal sample_gate
        sample_gate = Barrier(2)

    return SimpleNamespace(
        config=config,
        worker=worker,
        samples=samples,
        tags=tags,
        clients=clients,
        samplers=samplers,
        failed_ids=failed_ids,
        emit_warnings=emit_warnings,
        overlap=overlap,
        new_client=lambda: FixtureCatalog(samples, tags),
        classification=classification,
        tag=tag,
    )


def test_complete_jobs_overlap_and_reuse_worker_resources(pipeline):
    pipeline.overlap()
    results = []
    run_table_classification(
        [_record(number) for number in range(1, 5)],
        pipeline.worker,
        results.append,
        max_workers=2,
    )
    assert len(pipeline.samples) == len(pipeline.tags) == len(results) == 4
    assert len(pipeline.clients) == 2
    assert all(client.closed for client in pipeline.clients)
    assert all(len(status.records) == 1 for result in results for status in result.statuses)
    assert len({id(result.statuses[0]) for result in results}) == 4


def test_failure_is_isolated_and_status_resets(pipeline):
    pipeline.failed_ids.add(UUID(int=1))
    results = []
    run_table_classification(
        [_record(1), _record(2)],
        pipeline.worker,
        results.append,
        max_workers=1,
    )
    assert len(results[0].statuses[0].failures) == 1
    assert not results[1].statuses[0].failures
    assert [table for table, _ in pipeline.tags] == [UUID(int=2)]
    assert all(client.closed for client in pipeline.clients)


def test_model_failure_returns_diagnostic_before_writes(pipeline):
    worker = pipeline.worker()

    def fail(*args):
        raise ClassificationModelLoadError("es_core_news_md", "any", "es", "local_load")

    worker.steps[1].score_tags_for_column = fail
    try:
        result = worker.process(_record(1), Event())
    finally:
        worker.close()
    assert result.model_load_failure is not None
    assert result.model_load_failure.__traceback__ is None
    assert not pipeline.samples and not pipeline.tags


def test_cancellation_keeps_completed_stage_status_and_skips_sink(pipeline):
    cancel_event = Event()
    worker = pipeline.worker()
    original = worker.steps[0].run

    def sample(record):
        result = original(record)
        cancel_event.set()
        return result

    worker.steps[0].run = sample
    try:
        result = worker.process(_record(1), cancel_event)
    finally:
        worker.close()
    assert len(result.statuses[0].records) == 1
    assert not result.statuses[1].records
    assert not pipeline.samples and not pipeline.tags


def test_duplicate_tables_wait_and_discovery_is_bounded(pipeline):
    entered = Event()
    release = Event()
    dispatched = []
    results = []
    original = pipeline.worker

    def factory():
        worker = original()
        process = worker.process

        def gated(record, cancel_event):
            dispatched.append(record.entity.id.root.int)
            if record.entity.id.root.int == 1 and len(dispatched) == 1:
                entered.set()
                assert release.wait(3)
            return process(record, cancel_event)

        worker.process = gated
        return worker

    def records():
        yield _record(1)
        yield _record(1)
        assert len(dispatched) >= 1
        yield _record(2)

    thread = Thread(
        target=lambda: run_table_classification(
            records(),
            factory,
            results.append,
            max_workers=2,
        )
    )
    thread.start()
    assert entered.wait(3)
    assert dispatched == [1]
    release.set()
    thread.join(3)
    assert not thread.is_alive()
    assert len(results) == 3


def _live_workflow(pipeline, monkeypatch, records):
    from metadata.ingestion.api.models import Either
    from metadata.ingestion.api.steps import Source

    class TableSource(Source):
        def _iter(self):
            yield Either(left=None, right=None)
            for record in records:
                ingestion_logger().warning("discovery warning")
                yield Either(right=record)

        def prepare(self):
            pass

        def test_connection(self):
            pass

        def close(self):
            pass

        @classmethod
        def create(cls, config_dict, metadata):
            return cls()

    workflow = _workflow(pipeline.config)
    workflow.metadata = MagicMock()
    workflow.workflow_config = pipeline.config.workflowConfig
    workflow.test_connection = lambda: None
    workflow._get_source_class = lambda: TableSource
    pipeline.config.source.sourceConfig.config.maxParallelTables = 2
    monkeypatch.setattr(SharedClassificationModels, "load", lambda self, language: object())
    monkeypatch.setattr(
        ClassificationManager, "get_enabled_classifications", lambda *args, **kwargs: [pipeline.classification]
    )
    monkeypatch.setattr(ClassificationManager, "get_enabled_tags", lambda *args, **kwargs: [pipeline.tag])
    workflow.set_steps()
    workflow._create_table_worker = lambda scorer, policy: pipeline.worker()
    return workflow


def test_workflow_aggregates_status_and_scopes_worker_logs(pipeline, monkeypatch, caplog):
    import logging

    pipeline.overlap()
    pipeline.emit_warnings.update({UUID(int=1), UUID(int=2)})
    workflow = _live_workflow(pipeline, monkeypatch, [_record(1), _record(2)])
    with caplog.at_level(logging.DEBUG, logger="metadata"):
        workflow.execute_internal()
    assert len(pipeline.tags) == 2
    assert [len(step.status.records) for step in workflow.steps] == [2, 2, 2]
    assert len(workflow.source.status.warnings) == 2
    assert len(workflow.steps[0].status.warnings) == 2
    messages = [record for record in caplog.records if hasattr(record, "classification_worker")]
    assert {record.classification_worker for record in messages} == {1, 2}
    for number in (1, 2):
        worker_messages = [record.getMessage() for record in messages if record.classification_worker == number]
        assert all(message.startswith(f"worker={number} ") for message in worker_messages)
        starts = [
            message.split("operation_id=")[1].split()[0] for message in worker_messages if "stage start" in message
        ]
        ends = [message.split("operation_id=")[1].split()[0] for message in worker_messages if "stage end" in message]
        assert starts and set(starts) == set(ends)
    assert not workflow.get_failures()
    assert all(client.closed for client in pipeline.clients)


def test_parallel_setup_reads_policy_once_and_shares_scorer(pipeline, monkeypatch):
    workflow = _live_workflow(pipeline, monkeypatch, [_record(1), _record(2)])
    seen = []

    def factory(scorer, policy):
        seen.append((scorer, policy))
        return pipeline.worker()

    workflow._create_table_worker = factory
    workflow.execute_internal()
    assert seen
    assert all(scorer is seen[0][0] and policy is seen[0][1] for scorer, policy in seen)
    assert seen[0][1].tags == [pipeline.tag]


def test_parallel_empty_source_still_reports_model_failure(pipeline, monkeypatch):
    workflow = _live_workflow(pipeline, monkeypatch, [])

    def unavailable(*args):
        raise ClassificationModelLoadError("en_core_web_md", "en", "en", "local_load")

    monkeypatch.setattr(SharedClassificationModels, "load", unavailable)
    with pytest.raises(ClassificationModelLoadError):
        workflow.execute_internal()
    assert workflow.get_failures()
    assert not pipeline.clients


def test_sample_only_does_not_load_models(pipeline, monkeypatch):
    pipeline.config.source.sourceConfig.config.enableAutoClassification = False
    workflow = _live_workflow(pipeline, monkeypatch, [_record(1)])
    monkeypatch.setattr(SharedClassificationModels, "load", lambda *args: pytest.fail("model load"))
    workflow.execute_internal()
    assert [step.name for step in workflow.steps] == ["Sampler", "OpenMetadata"]


def test_explicit_worker_cap_and_default(pipeline):
    workflow = _workflow(pipeline.config)
    assert workflow._table_worker_count() == 1
    pipeline.config.source.sourceConfig.config.maxParallelTables = 5
    assert workflow._table_worker_count() == 5
    pipeline.config.sink.type = "custom-sink"
    assert workflow._table_worker_count() == 1


@pytest.mark.parametrize("value", [0, 6])
def test_table_cap_rejects_out_of_range(value):
    from pydantic import ValidationError

    from metadata.generated.schema.metadataIngestion.databaseServiceAutoClassificationPipeline import (
        DatabaseServiceAutoClassificationPipeline,
    )

    with pytest.raises(ValidationError):
        DatabaseServiceAutoClassificationPipeline(maxParallelTables=value)


def test_workflow_factory_uses_snapshot_and_private_clients(pipeline, monkeypatch):
    from metadata.workflow.classification import _ClassificationPolicy

    workflow = _workflow(pipeline.config)
    workflow._max_workers = 5
    metadata = pipeline.new_client()
    monkeypatch.setattr("metadata.workflow.classification.create_ometa_client", lambda config: metadata)
    policy = _ClassificationPolicy([pipeline.classification], [pipeline.tag])

    def scorer(column, data, tags):
        return [ScoredTag(tag=pipeline.tag, score=1, reason="fixture email")]

    worker = workflow._create_table_worker(scorer, policy)
    try:
        assert worker.steps[0]._max_shared_connections == 6
        assert worker.steps[1].run_manager is policy
        assert worker.steps[1].score_tags_for_column is scorer
        worker.process(_record(1), Event())
    finally:
        worker.close()
    assert metadata.closed
    assert len(pipeline.samples) == len(pipeline.tags) == 1


def test_fatal_discovery_cancels_and_joins_workers(pipeline):
    worker_events = []
    entered = Event()
    original_factory = pipeline.worker

    def factory():
        worker = original_factory()
        original_process = worker.process

        def process(record, event):
            worker_events.append(event)
            entered.set()
            assert event.wait(3)
            return original_process(record, event)

        worker.process = process
        return worker

    def records():
        yield _record(1)
        assert entered.wait(3)
        raise WorkflowFatalError("discovery failed")

    with pytest.raises(WorkflowFatalError, match="discovery failed"):
        run_table_classification(records(), factory, lambda result: None, max_workers=2)
    assert len(worker_events) == 1
    assert worker_events[0].is_set()
    assert all(client.closed for client in pipeline.clients)
    assert not pipeline.samples and not pipeline.tags


@pytest.mark.parametrize("callback_fails", [False, True])
def test_failed_discovery_preserves_completed_write_status(pipeline, callback_fails):
    written = Event()
    results = []
    original_factory = pipeline.worker

    def factory():
        worker = original_factory()
        original_process = worker.process

        def process(record, event):
            result = original_process(record, event)
            written.set()
            return result

        worker.process = process
        return worker

    def records():
        yield _record(1)
        assert written.wait(3)
        raise RuntimeError("discovery failed")

    def complete(result):
        results.append(result)
        if callback_fails:
            raise ValueError("callback failed")

    with pytest.raises(RuntimeError, match="discovery failed"):
        run_table_classification(records(), factory, complete, max_workers=2)
    assert len(pipeline.tags) == len(results) == 1
    assert len(results[0].statuses[-1].records) == 1
    assert all(client.closed for client in pipeline.clients)
