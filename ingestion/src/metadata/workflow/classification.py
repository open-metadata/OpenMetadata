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

from concurrent.futures import Future, ThreadPoolExecutor
from contextlib import ExitStack
from contextvars import copy_context
from logging import LogRecord
from threading import get_ident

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
from metadata.ingestion.api.steps import Processor, Sink
from metadata.ingestion.ometa.client_utils import create_ometa_client
from metadata.pii.base_processor import AutoClassificationProcessor
from metadata.pii.constants import PII
from metadata.pii.processor_factory import create_pii_processor
from metadata.sampler.processor import SamplerProcessor
from metadata.utils.auto_classification_logging import AutoClassificationStage, auto_classification_logging, stage
from metadata.utils.logger import profiler_logger
from metadata.workflow.profiler import ProfilerWorkflow

logger = profiler_logger()


class AutoClassificationWorkflow(ProfilerWorkflow):
    """Auto Classification workflow implementation. Based on the Profiler logic with different steps"""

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

    @auto_classification_logging()
    def execute_internal(self) -> None:
        source_config = self.config.source.sourceConfig.config
        if (
            isinstance(source_config, DatabaseServiceAutoClassificationPipeline)
            and source_config.enableAutoClassification
            and self.steps
            and isinstance(self.steps[0], SamplerProcessor)
            and all(isinstance(step, (Processor, Sink)) for step in self.steps[1:])
        ):
            self._execute_with_sampling_prefetch(self.steps[0])
        else:
            super().execute_internal()

    def _execute_with_sampling_prefetch(self, sampler: SamplerProcessor) -> None:
        original_metadata = sampler.metadata
        with ExitStack() as cleanup:
            sampling_metadata = create_ometa_client(
                self.workflow_config.openMetadataServerConfig, user_agent=self._build_user_agent()
            )
            cleanup.callback(sampling_metadata.close)
            sampler.metadata = sampling_metadata
            cleanup.callback(setattr, sampler, "metadata", original_metadata)
            main_thread = get_ident()

            def main_thread_only(record: LogRecord) -> bool:
                return record.thread == main_thread

            for step in [self.source, *self.steps[1:]]:
                step._warning_handler.addFilter(main_thread_only)
                cleanup.callback(step._warning_handler.removeFilter, main_thread_only)
            records = iter(self.source.run())
            if close := getattr(records, "close", None):
                cleanup.callback(close)
            pending = None
            with ThreadPoolExecutor(max_workers=1, thread_name_prefix="classification-sampler") as executor:

                def submit_next() -> Future[Entity | None] | None:
                    try:
                        record = next(records)
                    except StopIteration:
                        return None
                    return executor.submit(copy_context().run, self._sample_record, sampler, record)

                try:
                    pending = submit_next()
                    while pending is not None:
                        processed_record = pending.result()
                        discovery_error = None
                        try:
                            pending = submit_next()
                        except Exception as exc:
                            pending = None
                            discovery_error = exc
                        for step in self.steps[1:]:
                            if processed_record is not None and isinstance(step, (Processor, Sink)):
                                processed_record = step.run(processed_record)
                        if discovery_error is not None:
                            raise discovery_error
                finally:
                    if pending is not None:
                        pending.cancel()

    @staticmethod
    def _sample_record(sampler: SamplerProcessor, record: Entity | None) -> Entity | None:
        worker_thread = get_ident()

        def worker_thread_only(log_record: LogRecord) -> bool:
            return log_record.thread == worker_thread

        sampler._warning_handler.addFilter(worker_thread_only)
        try:
            return sampler.run(record) if record is not None else None
        finally:
            sampler._warning_handler.removeFilter(worker_thread_only)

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
