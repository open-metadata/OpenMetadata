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

import logging
from collections.abc import Callable, Iterable, Iterator
from contextlib import ExitStack
from dataclasses import dataclass
from threading import get_ident
from typing import TYPE_CHECKING, cast

from metadata.generated.schema.entity.classification.classification import Classification
from metadata.generated.schema.entity.classification.tag import Tag
from metadata.generated.schema.entity.services.ingestionPipelines.status import StackTraceError
from metadata.generated.schema.metadataIngestion.databaseServiceAutoClassificationPipeline import (
    DatabaseServiceAutoClassificationPipeline,
)
from metadata.generated.schema.metadataIngestion.messagingServiceAutoClassificationPipeline import (
    MessagingServiceAutoClassificationPipeline,
)
from metadata.generated.schema.metadataIngestion.storageServiceAutoClassificationPipeline import (
    StorageServiceAutoClassificationPipeline,
)
from metadata.generated.schema.type.classificationLanguages import ClassificationLanguage
from metadata.ingestion.api.models import Entity
from metadata.ingestion.api.step import ReturnStep, Step
from metadata.ingestion.api.steps import Processor
from metadata.ingestion.ometa.client_utils import create_ometa_client
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.pii.algorithms.presidio_utils import SharedClassificationModels
from metadata.pii.algorithms.tag_scoring import ScoreTagsForColumnService
from metadata.pii.base_processor import AutoClassificationProcessor
from metadata.pii.classification_manager import ClassificationManager
from metadata.pii.constants import PII
from metadata.pii.model_loading import ClassificationModelLoadError
from metadata.pii.processor_factory import create_pii_processor
from metadata.pii.tag_processor import TagProcessor
from metadata.profiler.source.model import ProfilerSourceAndEntity
from metadata.sampler.processor import MAX_SHARED_CONNECTIONS, SamplerProcessor
from metadata.utils.auto_classification_logging import (
    AutoClassificationStage,
    auto_classification_logging,
    stage,
)
from metadata.utils.logger import profiler_logger
from metadata.workflow.classification_jobs import (
    TableClassificationResult,
    TableClassificationWorker,
    _close_resource,
    run_table_classification,
)
from metadata.workflow.profiler import ProfilerWorkflow

if TYPE_CHECKING:
    from metadata.generated.schema.metadataIngestion.workflow import Sink as SinkConfig

logger = profiler_logger()
CLASSIFIER_STEP_NAME = str(TagProcessor.name)


@dataclass(frozen=True)
class _ClassificationPolicy:
    classifications: list[Classification]
    tags: list[Tag]

    def get_enabled_classifications(self, filter_names: list[str] | None = None) -> list[Classification]:
        return self.classifications

    def get_enabled_tags(self, classifications: list[Classification]) -> list[Tag]:
        return self.tags


class _ClassificationStatus(Step):
    """Expose coordinator-owned aggregates to the existing workflow reporting."""

    def __init__(self, name: str):
        super().__init__()
        self._name = name

    @property
    def name(self) -> str:
        return self._name

    @classmethod
    def create(
        cls, config_dict: dict, metadata: OpenMetadata, pipeline_name: str | None = None
    ) -> "_ClassificationStatus":
        raise NotImplementedError("Classification status views are constructed by the workflow")

    def close(self) -> None:
        pass


class AutoClassificationWorkflow(ProfilerWorkflow):
    """Auto Classification workflow implementation. Based on the Profiler logic with different steps"""

    _max_workers = 1
    _parallel_execution_failed = False

    @auto_classification_logging()
    def set_steps(self):
        # NOTE: Call test_connection to update host value before creating the source class
        with stage(AutoClassificationStage.SOURCE_CONNECTION):
            self.test_connection()

        source_class = self._get_source_class()
        self.source = source_class.create(self.config.model_dump(), self.metadata)

        self._parallel_execution_failed = False
        self._max_workers = self._table_worker_count()
        logger.info(
            "Auto-classification effective table workers=%d configured=%d",
            self._max_workers,
            getattr(self.config.source.sourceConfig.config, "maxParallelTables", 1) or 1,
        )
        if self._max_workers > 1:
            source_config = self.config.source.sourceConfig.config
            assert isinstance(source_config, DatabaseServiceAutoClassificationPipeline)
            names = ["Sampler", CLASSIFIER_STEP_NAME, "OpenMetadata"]
            if not source_config.enableAutoClassification:
                names.remove(CLASSIFIER_STEP_NAME)
            self.steps = tuple(_ClassificationStatus(name) for name in names)
        else:
            sink = self._get_sink()
            sampler_processor = self._get_sampler_processor()
            self.steps = self._classification_steps(sampler_processor, sink, self._get_pii_processor)

    def _table_worker_count(self) -> int:
        source_config = self.config.source.sourceConfig.config
        if (
            not isinstance(source_config, DatabaseServiceAutoClassificationPipeline)
            or self.config.sink is None
            or self.config.sink.type != "metadata-rest"
            or (self.config.processor is not None and self.config.processor.type not in {"tag-pii-processor", None})
        ):
            return 1
        return source_config.maxParallelTables or 1

    def _classification_steps(
        self, sampler: ReturnStep, sink: ReturnStep, classifier_factory: Callable[[], Processor]
    ) -> tuple[ReturnStep, ...]:
        source_config = self.config.source.sourceConfig.config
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
                    classifier = classifier_factory()
                steps = (sampler, classifier, sink)
            else:
                steps = (sampler, sink)
        else:
            logger.warning(
                f"Unsupported source config type {type(source_config).__name__}. "
                "Auto-classification workflow requires DatabaseServiceAutoClassificationPipeline, "
                "StorageServiceAutoClassificationPipeline, or MessagingServiceAutoClassificationPipeline"
            )
            steps = (sampler, sink)
        return steps

    def _create_table_worker(
        self, scorer: ScoreTagsForColumnService | None, policy: _ClassificationPolicy | None
    ) -> TableClassificationWorker:
        from metadata.ingestion.sink.metadata_rest import MetadataRestSink

        with ExitStack() as cleanup:
            metadata = create_ometa_client(self.config.workflowConfig.openMetadataServerConfig)
            cleanup.callback(_close_resource, metadata.close)
            sampler = SamplerProcessor(
                config=self.config,
                metadata=metadata,
                max_shared_connections=max(1, MAX_SHARED_CONNECTIONS // self._max_workers),
            )
            cleanup.callback(_close_resource, sampler.close)
            sink = MetadataRestSink.create(
                cast("SinkConfig", self.config.sink).model_dump(exclude_unset=True).get("config", {}),
                metadata,
            )
            cleanup.callback(_close_resource, sink.close)

            def classifier_factory() -> Processor:
                classifier = TagProcessor(
                    config=self.config,
                    metadata=metadata,
                    classification_filter=[PII],
                    classification_manager=policy,
                    score_tags_for_column=scorer,
                )
                cleanup.callback(_close_resource, classifier.close)
                return classifier

            steps = self._classification_steps(sampler, sink, classifier_factory)
            return TableClassificationWorker(steps, cleanup.pop_all())

    @auto_classification_logging()
    def execute_internal(self) -> None:
        if self._max_workers == 1:
            return super().execute_internal()
        try:
            self._execute_parallel()
        except Exception as error:
            self._parallel_execution_failed = True
            if not isinstance(error, ClassificationModelLoadError) or not self.get_failures():
                self.source.status.failed(StackTraceError(name="Parallel classification", error=str(error)))
            raise

    def _execute_parallel(self) -> None:
        source_config = self.config.source.sourceConfig.config
        assert isinstance(source_config, DatabaseServiceAutoClassificationPipeline)
        scorer = None
        policy = None
        if source_config.enableAutoClassification:
            with stage(AutoClassificationStage.CLASSIFIER_SETUP):
                manager = ClassificationManager(self.metadata)
                classifications = manager.get_enabled_classifications(filter_names=[PII])
                policy = _ClassificationPolicy(classifications, manager.get_enabled_tags(classifications))
                scorer = ScoreTagsForColumnService(
                    language=source_config.classificationLanguage or ClassificationLanguage.en,
                    load_language_engine=SharedClassificationModels().load,
                )
        thread_id = get_ident()

        def source_filter(record: logging.LogRecord) -> bool:
            return record.thread == thread_id

        self.source._warning_handler.addFilter(source_filter)
        records = self.source.run()
        try:
            run_table_classification(
                self._table_records(records),
                lambda: self._create_table_worker(scorer, policy),
                self._table_completed,
                max_workers=self._max_workers,
            )
        finally:
            try:
                close = getattr(records, "close", None)
                if close is not None:
                    close()
            finally:
                self.source._warning_handler.removeFilter(source_filter)

    @staticmethod
    def _table_records(records: Iterable[Entity | None]) -> Iterator[ProfilerSourceAndEntity]:
        for record in records:
            if record is not None:
                if not isinstance(record, ProfilerSourceAndEntity):
                    raise TypeError("Parallel classification requires profiler table records")
                yield record

    def _table_completed(self, result: TableClassificationResult) -> None:
        for step, status in zip(self.steps, result.statuses, strict=True):
            aggregate = step.status
            aggregate.record_count += status.record_count
            for field in ("records", "updated_records", "warnings", "filtered", "failures"):
                getattr(aggregate, field).extend(getattr(status, field))
        if result.model_load_failure is not None:
            raise result.model_load_failure

    def _get_pii_processor(self) -> Processor:
        return create_pii_processor(self.metadata, self.config, classification_filter=[PII])

    def _get_sampler_processor(self) -> Processor:
        return SamplerProcessor.create(self.config.model_dump(), self.metadata)

    def _step_meets_success_threshold(self, step: Step) -> bool:
        if self._parallel_execution_failed:
            return False
        if isinstance(step, AutoClassificationProcessor) and step.model_load_failure is not None:
            return False
        return super()._step_meets_success_threshold(step)

    def get_failures(self) -> list[StackTraceError]:
        failures = list(super().get_failures())
        if self._max_workers > 1:
            for step in self.steps:
                failures.extend(step.get_status().failures)
            return failures
        for step in self.steps:
            if isinstance(step, AutoClassificationProcessor) and step.model_load_failure is not None:
                failures.extend(step.get_status().failures)
        return failures
