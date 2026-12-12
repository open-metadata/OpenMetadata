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

from typing import cast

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
from metadata.ingestion.api.step import Step
from metadata.ingestion.api.steps import Processor, Source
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

    @auto_classification_logging()
    def set_steps(self):
        # NOTE: Call test_connection to update host value before creating the source class
        with stage(AutoClassificationStage.SOURCE_CONNECTION):
            working_config = self.test_connection()

        source_class = self._get_source_class()
        self.source = cast("Source", source_class.create(working_config.model_dump(), self.metadata))

        sink = self._get_sink()
        sampler_processor = self._get_sampler_processor(config=working_config)

        # Only instantiate the PII Processor on demand
        source_config = working_config.source.sourceConfig.config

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
                    pii_processor = self._get_pii_processor(config=working_config)
                self.steps = (sampler_processor, pii_processor, sink)
            else:
                self.steps = (sampler_processor, sink)
        elif isinstance(source_config, MessagingServiceAutoClassificationPipeline):
            if source_config.enableAutoClassification:
                with stage(AutoClassificationStage.CLASSIFIER_SETUP):
                    pii_processor = self._get_pii_processor(config=working_config)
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
        return super().execute_internal()

    def _get_pii_processor(self, config: OpenMetadataWorkflowConfig | None = None) -> Processor:
        config = config or self.config
        return create_pii_processor(self.metadata, config, classification_filter=[PII])

    def _get_sampler_processor(self, config: OpenMetadataWorkflowConfig | None = None) -> Processor:
        config = config or self.config
        return cast("Processor", SamplerProcessor.create(config.model_dump(), self.metadata))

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
