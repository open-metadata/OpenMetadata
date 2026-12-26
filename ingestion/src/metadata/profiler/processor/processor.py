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
Profiler Processor Step
"""

import traceback
from typing import cast

from metadata.generated.schema.entity.services.ingestionPipelines.status import (
    StackTraceError,
)
from metadata.generated.schema.metadataIngestion.databaseServiceProfilerPipeline import (
    DatabaseServiceProfilerPipeline,  # noqa: TC001
)
from metadata.generated.schema.metadataIngestion.workflow import (
    OpenMetadataWorkflowConfig,
)
from metadata.ingestion.api.models import Either
from metadata.ingestion.api.parser import parse_workflow_config_gracefully
from metadata.ingestion.api.step import Step  # noqa: TC001
from metadata.ingestion.api.steps import Processor
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.profiler.api.models import ProfilerProcessorConfig, ProfilerResponse
from metadata.profiler.processor.core import Profiler  # noqa: TC001
from metadata.profiler.source.model import ProfilerSourceAndEntity
from metadata.utils.dependency_injector.dependency_injector import (
    DependencyNotFoundError,
    Inject,
    inject,
)
from metadata.utils.logger import profiler_logger

logger = profiler_logger()


class ProfilerProcessor(Processor):
    """
    This processor is in charge of getting the profiler source and entity coming from
    the OpenMetadataSource and compute the metrics.
    """

    @inject
    def __init__(
        self,
        config: OpenMetadataWorkflowConfig,
        profiler_config_class: Inject[type[ProfilerProcessorConfig]] = None,
    ):
        if profiler_config_class is None:
            raise DependencyNotFoundError(
                "ProfilerProcessorConfig class not found. Please ensure the ProfilerProcessorConfig is properly registered."
            )

        super().__init__()

        self.config = config
        self.profiler_config = profiler_config_class.model_validate(self.config.processor.model_dump().get("config"))
        self.source_config: DatabaseServiceProfilerPipeline = cast(
            "DatabaseServiceProfilerPipeline",
            self.config.source.sourceConfig.config,
        )  # Used to satisfy type checked

    @property
    def name(self) -> str:
        return "Profiler"

    def _run(self, record: ProfilerSourceAndEntity) -> Either[ProfilerResponse]:
        if not record.entity.columns:
            logger.warning(
                "Table '%s' has no columns — continuing to run profiler for table-level metrics",
                record.entity.fullyQualifiedName.root,
            )

        try:
            profiler_runner: Profiler = record.profiler_source.get_profiler_runner(record.entity, self.profiler_config)
        except Exception as exc:
            # A table the sampler skips on purpose (a warning of its own) is not a failure, as in the sample-data step.
            if record.profiler_source.is_skippable_sampling_error(exc):
                fqn = record.entity.fullyQualifiedName
                name = fqn.root if fqn else record.entity.name.root
                self.status.warning(name, f"Skipping profiler for [{name}]: {exc}")
                return Either(left=None, right=None)
            raise

        try:
            profile: ProfilerResponse = profiler_runner.process()
        except Exception as exc:
            self.status.failed(
                StackTraceError(
                    name=record.entity.fullyQualifiedName.root,
                    error=f"Unexpected exception processing entity {record.entity.fullyQualifiedName.root}: {exc}",
                    stackTrace=traceback.format_exc(),
                )
            )
            self.status.failures.extend(record.profiler_source.interface.status.failures)
        else:
            # at this point we know we have an interface variable since we the `try` block above didn't raise
            self.status.records.extend(record.profiler_source.interface.status.records)
            self.status.failures.extend(record.profiler_source.interface.status.failures)  # type: ignore
            return Either(right=profile)
        finally:
            profiler_runner.close()

        return Either()

    @classmethod
    def create(cls, config_dict: dict, _: OpenMetadata, pipeline_name: str | None = None) -> "Step":
        config = parse_workflow_config_gracefully(config_dict)
        return cls(config=config)

    def close(self) -> None:
        """We are already closing the connections after each execution"""
