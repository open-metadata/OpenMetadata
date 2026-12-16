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

from collections.abc import Callable
from typing import TYPE_CHECKING, Any, TypeVar, cast
from uuid import UUID

from metadata.generated.schema.entity.data.table import Table
from metadata.generated.schema.entity.services.ingestionPipelines.ingestionPipeline import PipelineState
from metadata.generated.schema.entity.services.ingestionPipelines.ingestionPipelineCheckpoint import (
    IngestionPipelineCheckpoint,
)
from metadata.generated.schema.entity.services.ingestionPipelines.status import (
    IngestionStatus,
    Progress,
    StackTraceError,
)
from metadata.generated.schema.metadataIngestion.databaseServiceAutoClassificationPipeline import (
    DatabaseServiceAutoClassificationPipeline,
)
from metadata.generated.schema.metadataIngestion.messagingServiceAutoClassificationPipeline import (
    MessagingServiceAutoClassificationPipeline,
)
from metadata.generated.schema.metadataIngestion.storageServiceAutoClassificationPipeline import (
    StorageServiceAutoClassificationPipeline,
)
from metadata.ingestion.api.models import Entity
from metadata.ingestion.api.step import Step
from metadata.ingestion.api.steps import Processor
from metadata.ingestion.ometa.utils import model_str
from metadata.ingestion.sink.metadata_rest import MetadataRestSink
from metadata.pii.base_processor import AutoClassificationProcessor
from metadata.pii.constants import PII
from metadata.pii.processor_factory import create_pii_processor
from metadata.sampler.processor import SamplerProcessor
from metadata.utils.auto_classification_logging import AutoClassificationStage, auto_classification_logging, stage
from metadata.utils.logger import profiler_logger
from metadata.workflow.profiler import ProfilerWorkflow

if TYPE_CHECKING:
    from metadata.profiler.source.metadata import OpenMetadataSource
    from metadata.profiler.source.model import ProfilerSourceAndEntity

logger = profiler_logger()
_Response = TypeVar("_Response")


class AutoClassificationWorkflow(ProfilerWorkflow):
    """Auto Classification workflow implementation. Based on the Profiler logic with different steps"""

    @property
    def _checkpoint_configured(self) -> bool:
        return bool(
            isinstance(self.config.source.sourceConfig.config, DatabaseServiceAutoClassificationPipeline)
            and self.config.pipelineRunId
            and self.config.ingestionPipelineFQN
        )

    @property
    def preserve_running_status(self) -> bool:
        # Checkpoint restoration republishes running status, which would otherwise set an end date.
        # Remove this opt-in once WorkflowStatusMixin clears endDate on all running updates.
        return bool(self._checkpoint_configured and self.config.sink and self.config.sink.type == "metadata-rest")

    @auto_classification_logging()
    def set_steps(self) -> None:
        # NOTE: Call test_connection to update host value before creating the source class
        with stage(AutoClassificationStage.SOURCE_CONNECTION):
            self.test_connection()

        source_class = self._get_source_class()
        self.source = source_class.create(self.config.model_dump(), self.metadata)

        sink = self._get_sink()
        sampler_processor = self._get_sampler_processor()

        source_config = self.config.source.sourceConfig.config
        steps: dict[str, Step] = {"sampler": sampler_processor}
        if isinstance(
            source_config,
            (
                DatabaseServiceAutoClassificationPipeline,
                StorageServiceAutoClassificationPipeline,
                MessagingServiceAutoClassificationPipeline,
            ),
        ):
            if source_config.enableAutoClassification:
                with stage(AutoClassificationStage.CLASSIFIER_SETUP):
                    steps["classifier"] = self._get_pii_processor()
        else:
            logger.warning(
                f"Unsupported source config type {type(source_config).__name__}. "
                "Auto-classification workflow requires DatabaseServiceAutoClassificationPipeline, "
                "StorageServiceAutoClassificationPipeline, or MessagingServiceAutoClassificationPipeline"
            )
        steps["sink"] = sink
        self.steps = tuple(steps.values())

        self._recovery = None
        if self._checkpoint_configured and isinstance(sink, MetadataRestSink):
            self._recovery = ClassificationRecovery(self, {"source": self.source, **steps})
            cast("OpenMetadataSource", self.source).checkpoint_batch = self._recovery.batch
            self._recovery.restore()

    def _process_record(self, record: Entity | None) -> Entity | None:
        recovery = getattr(self, "_recovery", None)
        if recovery is None:
            return super()._process_record(record)
        if record is None:
            return None
        entity_id = cast("ProfilerSourceAndEntity", record).entity.id.root
        before = {name: step.status.counts() for name, step in recovery.steps.items() if name != "source"}
        result = super()._process_record(record)
        deltas = {"source": {"records": 1}}
        for name, counts in before.items():
            after = recovery.steps[name].status.counts()
            deltas[name] = {key: after[key] - value for key, value in counts.items()}
        completed = result is not None and not any(counts.get("errors", 0) for counts in deltas.values())
        recovery.finish(entity_id, deltas, completed)
        return result

    def build_ingestion_status(self) -> IngestionStatus:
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
        return super().execute_internal()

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

    def __init__(self, workflow: AutoClassificationWorkflow, steps: dict[str, Step]) -> None:
        self.workflow = workflow
        self.steps = steps
        self.prior: dict[UUID, IngestionPipelineCheckpoint] = {}
        self.summary_loaded = False
        self.restored_completed = 0
        self.failures: dict[str, int] = {}
        self.progress = cast("OpenMetadataSource", workflow.source).progress_tracking.manual
        self.progress.set_total("Table", None)

    def call(self, operation: str, request: Callable[..., _Response], *args: Any) -> _Response | None:
        if self.failures.get(operation, 0) >= 2:
            return None
        try:
            response = request(self.workflow.config.ingestionPipelineFQN, self.workflow.run_id, *args)
        except Exception as exc:
            failures = self.failures.get(operation, 0) + 1
            self.failures[operation] = 2 if getattr(exc, "status_code", None) in (400, 401, 403, 404, 405) else failures
            if failures == 1:
                logger.info("Checkpoint %s unavailable; recovery coverage is reduced: %s", operation, exc)
            if self.failures[operation] >= 2:
                logger.info("Checkpoint %s disabled for the rest of this attempt", operation)
            return None
        else:
            self.failures[operation] = 0
            return response

    def add_counts(self, steps: dict[str, dict[str, int]]) -> None:
        for name, counts in steps.items():
            if name in self.steps:
                self.steps[name].status.add_prior_counts(counts)

    def restore(self) -> None:
        summary = self.call("summary", self.workflow.metadata.get_checkpoint_summary)
        if summary is not None:
            self.summary_loaded = True
            self.restored_completed = summary.completedCount
            self.add_counts(summary.steps.model_dump())
            self.progress.track_asset("Table", summary.completedCount, restored=True)
            self.workflow.set_ingestion_pipeline_status(PipelineState.running, self.workflow.build_ingestion_status())

    def batch(self, tables: list[Table]) -> list[Table]:
        self.prior = {}
        self.lookup_available = True
        for offset in range(0, len(tables), 100):
            rows = self.call(
                "lookup",
                self.workflow.metadata.lookup_checkpoints,
                "table",
                [model_str(table.id) for table in tables[offset : offset + 100]],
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
        pending = []
        for table in tables:
            previous = self.prior.get(table.id.root)
            if previous is None or not previous.completed:
                pending.append(table)
        return pending

    def finish(
        self,
        entity_id: UUID,
        deltas: dict[str, dict[str, int]],
        completed: bool,
    ) -> None:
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
            self.call("save", self.workflow.metadata.put_checkpoint, "table", str(entity_id), checkpoint)
        except (ValueError, TypeError) as exc:
            logger.info("Checkpoint serialization failed; recovery coverage is reduced: %s", exc)
