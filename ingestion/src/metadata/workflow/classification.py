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
from metadata.generated.schema.entity.services.ingestionPipelines.ingestionPipeline import PipelineStatus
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
from metadata.generated.schema.metadataIngestion.workflow import OpenMetadataWorkflowConfig
from metadata.generated.schema.type.classificationLanguages import (
    ClassificationLanguage,
)
from metadata.ingestion.api.models import Entity
from metadata.ingestion.api.parser import (
    SPACY_MODEL_ANY_LANGUAGE_ERROR,
    InvalidWorkflowException,
)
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

    _recovery: "ClassificationRecovery | None" = None

    @property
    def _checkpoint_configured(self) -> bool:
        return bool(
            isinstance(self.config.source.sourceConfig.config, DatabaseServiceAutoClassificationPipeline)
            and self.config.pipelineRunId
            and self.config.ingestionPipelineFQN
        )

    def _write_pipeline_status(self, fqn: str, status: PipelineStatus, terminal: bool) -> None:
        # The initial running update on a replacement runner would otherwise set an end date.
        # Remove this override once WorkflowStatusMixin clears endDate on all running updates.
        if (
            not terminal
            and self._checkpoint_configured
            and self.config.sink
            and self.config.sink.type == "metadata-rest"
        ):
            status.endDate = None
        super()._write_pipeline_status(fqn, status, terminal)

    def __init__(self, config: OpenMetadataWorkflowConfig):
        source_config = config.source.sourceConfig.config if config.source and config.source.sourceConfig else None
        if (
            isinstance(
                source_config,
                (
                    DatabaseServiceAutoClassificationPipeline,
                    StorageServiceAutoClassificationPipeline,
                    MessagingServiceAutoClassificationPipeline,
                ),
            )
            and source_config.classificationLanguage is ClassificationLanguage.any
            and source_config.spacyModel is not None
        ):
            raise InvalidWorkflowException(SPACY_MODEL_ANY_LANGUAGE_ERROR)
        super().__init__(config)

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
            source = cast("OpenMetadataSource", self.source)
            source.table_batch_filter = self._recovery.batch
            source.track_progress_on_yield = False

    def _process_record(self, record: Entity | None) -> Entity | None:
        recovery = self._recovery
        if recovery is None:
            return super()._process_record(record)
        if record is None:
            return None
        entity_id = cast("ProfilerSourceAndEntity", record).entity.id.root
        before = {name: (len(step.status.failures), len(step.status.warnings)) for name, step in recovery.steps.items()}
        result = super()._process_record(record)
        classifier = recovery.steps.get("classifier")
        if (
            result is not None
            and all(len(recovery.steps[name].status.failures) == errors for name, (errors, _) in before.items())
            and (not isinstance(classifier, AutoClassificationProcessor) or classifier.model_load_failure is None)
        ):
            warnings = {
                name: len(recovery.steps[name].status.warnings) - count
                for name, (_, count) in before.items()
                if len(recovery.steps[name].status.warnings) > count
            }
            recovery.finish(entity_id, warnings)
        return result

    def build_ingestion_status(self) -> IngestionStatus:
        status = super().build_ingestion_status()
        if self._recovery is not None and status.root:
            for name, done, total in cast(
                "OpenMetadataSource", self.source
            ).progress_tracking.registry.global_counters():
                if name == "Table":
                    first_step = status.root[0]
                    first_step.progress = {
                        **(first_step.progress or {}),
                        "Table": Progress(processed=done, total=total),
                    }
        return status

    @auto_classification_logging()
    def execute_internal(self) -> None:
        super().execute_internal()
        if self._recovery is not None:
            self._recovery.progress.set_total("Table", self._recovery.inventory)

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
    """Restore completed tables and their warnings for one active writer."""

    def __init__(self, workflow: AutoClassificationWorkflow, steps: dict[str, Step]) -> None:
        self.workflow = workflow
        self.steps = steps
        self.inventory = 0
        self.progress = cast("OpenMetadataSource", workflow.source).progress_tracking.manual
        self.progress.set_total("Table", None)

    def call(self, operation: str, request: Callable[..., _Response], *args: Any) -> _Response | None:
        try:
            return request(self.workflow.config.ingestionPipelineFQN, self.workflow.run_id, *args)
        except Exception as exc:
            logger.info("Checkpoint %s unavailable; recovery coverage is reduced: %s", operation, exc)
            return None

    def batch(self, tables: list[Table]) -> list[Table]:
        tables = list({table.id.root: table for table in tables}.values())
        self.inventory += len(tables)
        completed: set[UUID] = set()
        for offset in range(0, len(tables), 100):
            rows = self.call(
                "lookup",
                self.workflow.metadata.lookup_checkpoints,
                "table",
                [model_str(table.id) for table in tables[offset : offset + 100]],
            )
            if rows is not None:
                for entity_id, previous in rows.items():
                    completed.add(entity_id)
                    warnings = previous.warnings.model_dump()
                    for name, step in self.steps.items():
                        step.status.add_prior_counts(1, warnings.get(name, 0))
                    self.progress.track_asset("Table", restored=True)
        return [table for table in tables if table.id.root not in completed]

    def finish(self, entity_id: UUID, warnings: dict[str, int]) -> None:
        self.progress.track_asset("Table")
        try:
            checkpoint = IngestionPipelineCheckpoint.model_validate(
                {
                    "runId": self.workflow.run_id,
                    "warnings": warnings,
                }
            )
            self.call("save", self.workflow.metadata.put_checkpoint, "table", str(entity_id), checkpoint)
        except (ValueError, TypeError) as exc:
            logger.info("Checkpoint serialization failed; recovery coverage is reduced: %s", exc)
