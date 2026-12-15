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
"""
Workflow definition for the profiler
"""

from typing import TYPE_CHECKING, cast
from uuid import UUID

from metadata.generated.schema.entity.services.ingestionPipelines.ingestionPipeline import PipelineState
from metadata.generated.schema.entity.services.ingestionPipelines.ingestionPipelineCheckpoint import (
    IngestionPipelineCheckpoint,
)
from metadata.generated.schema.entity.services.ingestionPipelines.status import Progress, StackTraceError
from metadata.generated.schema.metadataIngestion.databaseServiceAutoClassificationPipeline import (
    DatabaseServiceAutoClassificationPipeline,
)
from metadata.generated.schema.metadataIngestion.messagingServiceAutoClassificationPipeline import (
    MessagingServiceAutoClassificationPipeline,
)
from metadata.generated.schema.metadataIngestion.storageServiceAutoClassificationPipeline import (
    StorageServiceAutoClassificationPipeline,
)
from metadata.ingestion.api.step import Step
from metadata.ingestion.api.steps import Processor
from metadata.ingestion.ometa.utils import model_str
from metadata.ingestion.sink.metadata_rest import MetadataRestSink
from metadata.pii.base_processor import AutoClassificationProcessor
from metadata.pii.constants import PII
from metadata.pii.processor_factory import create_pii_processor
from metadata.sampler.models import CompletionEvidence, SamplerResponse
from metadata.sampler.processor import SamplerProcessor
from metadata.utils.auto_classification_logging import AutoClassificationStage, auto_classification_logging, stage
from metadata.utils.logger import profiler_logger
from metadata.workflow.profiler import ProfilerWorkflow

if TYPE_CHECKING:
    from metadata.profiler.source.metadata import OpenMetadataSource

logger = profiler_logger()


class AutoClassificationWorkflow(ProfilerWorkflow):
    """Auto Classification workflow implementation. Based on the Profiler logic with different steps"""

    @property
    def preserve_running_status(self) -> bool:
        return bool(
            isinstance(self.config.source.sourceConfig.config, DatabaseServiceAutoClassificationPipeline)
            and self.config.pipelineRunId
            and self.config.ingestionPipelineFQN
            and self.config.sink
            and self.config.sink.type == "metadata-rest"
        )

    @auto_classification_logging()
    def set_steps(self):
        # NOTE: Call test_connection to update host value before creating the source class
        with stage(AutoClassificationStage.SOURCE_CONNECTION):
            self.test_connection()

        source_class = self._get_source_class()
        self.source = source_class.create(self.config.model_dump(), self.metadata)

        sink = self._get_sink()
        sampler_processor = self._get_sampler_processor()

        # Only instantiate the PII Processor on demand
        source_config = self.config.source.sourceConfig.config

        # Support both Database and Storage service auto-classification pipelines
        if isinstance(
            source_config,
            (
                DatabaseServiceAutoClassificationPipeline,
                StorageServiceAutoClassificationPipeline,
            ),
        ):
            if source_config.enableAutoClassification:
                with stage(AutoClassificationStage.CLASSIFIER_SETUP):
                    pii_processor = self._get_pii_processor()
                self.steps = (sampler_processor, pii_processor, sink)
            else:
                self.steps = (sampler_processor, sink)
        elif isinstance(source_config, MessagingServiceAutoClassificationPipeline):
            if source_config.enableAutoClassification:
                with stage(AutoClassificationStage.CLASSIFIER_SETUP):
                    pii_processor = self._get_pii_processor()
                self.steps = (sampler_processor, pii_processor, sink)
            else:
                self.steps = (sampler_processor, sink)
        else:
            logger.warning(
                f"Unsupported source config type {type(source_config).__name__}. "
                "Auto-classification workflow requires DatabaseServiceAutoClassificationPipeline, "
                "StorageServiceAutoClassificationPipeline, or MessagingServiceAutoClassificationPipeline"
            )
            self.steps = (sampler_processor, sink)

        self._recovery = None
        if (
            isinstance(source_config, DatabaseServiceAutoClassificationPipeline)
            and isinstance(sink, MetadataRestSink)
            and self.config.pipelineRunId
            and self.config.ingestionPipelineFQN
        ):
            self._recovery = ClassificationRecovery(self)
            cast("OpenMetadataSource", self.source).checkpoint_batch = self._recovery.batch
            self._recovery.restore()

    def _process_record(self, record, steps):
        recovery = getattr(self, "_recovery", None)
        if recovery is None:
            return super()._process_record(record, steps)
        if record is None:
            return None
        entity_id = UUID(model_str(record.entity.id))
        before = {name: step.status.counts() for name, step in recovery.steps.items() if name != "source"}
        sampled = super()._process_record(record, steps[:1])
        result = sampled
        if isinstance(sampled, SamplerResponse):
            sampled.completion = CompletionEvidence(classified=len(steps) == 2)
            result = super()._process_record(sampled, steps[1:])
        deltas = {"source": {"records": 1}}
        for name, counts in before.items():
            after = recovery.steps[name].status.counts()
            deltas[name] = {key: after[key] - value for key, value in counts.items()}
        completed = bool(
            isinstance(sampled, SamplerResponse)
            and result is not None
            and sampled.completion is not None
            and sampled.completion.classified
            and sampled.completion.sample_written
            and sampled.completion.tags_written
        )
        recovery.finish(entity_id, deltas, completed)
        return result

    def build_ingestion_status(self):
        status = super().build_ingestion_status()
        if getattr(self, "_recovery", None) is not None and status.root:
            for name, done, total in cast(
                "OpenMetadataSource", self.source
            ).progress_tracking.registry.global_counters():
                if name == "Table":
                    status.root[0].progress = {"Table": Progress(processed=done, total=total)}
        return status

    @auto_classification_logging()
    def execute_internal(self) -> None:
        try:
            return super().execute_internal()
        finally:
            recovery = getattr(self, "_recovery", None)
            if recovery is not None and recovery.failures:
                logger.info("Checkpoint recovery failures by operation: %s", recovery.failures)

    def _get_pii_processor(self) -> Processor:
        return create_pii_processor(self.metadata, self.config, classification_filter=[PII])

    def _get_sampler_processor(self) -> Processor:
        return SamplerProcessor.create(self.config.model_dump(), self.metadata)

    def _step_meets_success_threshold(self, step: Step) -> bool:
        if isinstance(step, AutoClassificationProcessor) and step.model_load_failure is not None:
            return False
        return super()._step_meets_success_threshold(step)

    def get_failures(self) -> list[StackTraceError]:
        failures = list(super().get_failures())
        for step in self.steps:
            if isinstance(step, AutoClassificationProcessor) and step.model_load_failure is not None:
                failures.extend(step.get_status().failures)
        return failures


class ClassificationRecovery:
    """One active writer restores run counters and retains only the current batch."""

    def __init__(self, workflow):
        self.workflow = workflow
        self.steps = dict(
            zip(
                ["source", "sampler", *(["classifier"] if len(workflow.steps) == 3 else []), "sink"],
                workflow.workflow_steps(),
                strict=True,
            )
        )
        self.prior = {}
        self.summary_loaded = False
        self.restored_completed = 0
        self.failures = {}
        self.offsets = {name: {} for name in self.steps}
        self.progress = cast("OpenMetadataSource", workflow.source).progress_tracking.manual
        self.progress.set_total("Table", None)

    def call(self, operation, *args):
        if self.failures.get(operation, 0) >= 2:
            return None
        try:
            return getattr(self.workflow.metadata, operation)(
                self.workflow.config.ingestionPipelineFQN, self.workflow.run_id, *args
            )
        except Exception as exc:
            failures = self.failures.get(operation, 0) + 1
            self.failures[operation] = 2 if getattr(exc, "status_code", None) in (400, 401, 403, 404, 405) else failures
            if failures == 1:
                logger.info("Checkpoint %s unavailable; recovery coverage is reduced: %s", operation, exc)
            return None

    def add_counts(self, steps):
        for name, counts in steps.items():
            if name in self.steps:
                target = self.offsets[name]
                for key, value in counts.items():
                    target[key] = target.get(key, 0) + (value or 0)
                self.steps[name].status.set_prior_counts(target)

    def restore(self):
        summary = self.call("get_checkpoint_summary")
        if summary is not None:
            self.summary_loaded = True
            self.restored_completed = summary.completedCount
            self.add_counts(summary.steps.model_dump())
            self.progress.track_asset("Table", summary.completedCount, restored=True)
            self.workflow.set_ingestion_pipeline_status(PipelineState.running, self.workflow.build_ingestion_status())

    def batch(self, tables):
        self.prior = {}
        self.lookup_available = True
        for offset in range(0, len(tables), 100):
            rows = self.call(
                "lookup_checkpoints", "table", [model_str(table.id) for table in tables[offset : offset + 100]]
            )
            if rows is None:
                self.lookup_available = False
            else:
                self.prior.update(rows)
        if not self.summary_loaded:
            for previous in self.prior.values():
                self.add_counts(previous.steps.model_dump())
                if previous.completed:
                    self.progress.track_asset("Table", restored=True)
        return [
            table
            for table in tables
            if not (UUID(model_str(table.id)) in self.prior and self.prior[UUID(model_str(table.id))].completed)
        ]

    def finish(self, entity_id, deltas, completed):
        previous = self.prior.get(entity_id)
        if completed and (self.lookup_available or self.restored_completed == 0):
            self.progress.track_asset("Table")
        elif not self.lookup_available:
            self.progress.mark_inventory_incomplete("Table")
        if not self.lookup_available:
            return
        counts = previous.steps.model_dump() if previous else {}
        for name, delta in deltas.items():
            target = counts.setdefault(name, {})
            for key, value in delta.items():
                target[key] = (target.get(key) or 0) + value
        try:
            checkpoint = IngestionPipelineCheckpoint.model_validate(
                {
                    "runId": self.workflow.run_id,
                    "completed": completed,
                    "steps": counts,
                }
            )
            self.call("put_checkpoint", "table", str(entity_id), checkpoint)
        except (ValueError, TypeError) as exc:
            logger.info("Checkpoint serialization failed; recovery coverage is reduced: %s", exc)
