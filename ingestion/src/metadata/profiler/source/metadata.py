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
OpenMetadata source for the profiler
"""

from collections.abc import Callable, Iterable
from typing import ClassVar

from metadata.generated.schema.entity.data.table import Table
from metadata.generated.schema.metadataIngestion.databaseServiceAutoClassificationPipeline import (
    DatabaseServiceAutoClassificationPipeline,  # noqa: TC001
)
from metadata.generated.schema.metadataIngestion.databaseServiceProfilerPipeline import (
    DatabaseServiceProfilerPipeline,  # noqa: TC001
)
from metadata.generated.schema.metadataIngestion.storageServiceAutoClassificationPipeline import (
    StorageServiceAutoClassificationPipeline,  # noqa: TC001
)
from metadata.generated.schema.metadataIngestion.workflow import (
    OpenMetadataWorkflowConfig,
)
from metadata.ingestion.api.models import Either
from metadata.ingestion.api.parser import parse_workflow_config_gracefully
from metadata.ingestion.api.step import Step  # noqa: TC001
from metadata.ingestion.api.steps import Source
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.progress.modes import ProgressMode
from metadata.ingestion.progress.tracking import (
    ProgressTracking,
    attach_progress_tracking,
)
from metadata.profiler.source.fetcher.entity_fetcher import EntityFetcher
from metadata.profiler.source.model import ProfilerSourceAndEntity
from metadata.utils.class_helper import (
    get_service_class_from_service_type,
    get_service_type_from_source_type,
)
from metadata.utils.logger import profiler_logger

logger = profiler_logger()


class OpenMetadataSource(Source):
    """
    This source lists and filters the entities that need
    to be processed by the profiler workflow.

    Note that in order to manage the following steps we need
    to test the connection against the Database Service Source.
    We do this here as well.
    """

    table_batch_filter: Callable[[list[Table]], list[Table]] | None = None
    track_progress_on_yield: bool = True

    progress_mode: ClassVar[ProgressMode] = ProgressMode.MANUAL

    @property
    def progress_tracking(self) -> ProgressTracking:
        """Composed per-source progress state. The profiler source is MANUAL:
        the topology runner does not count it, so it drives
        ``progress_tracking.manual`` from the fetcher."""
        return attach_progress_tracking(self)

    @property
    def name(self) -> str:
        return "OpenMetadata Service"

    def __init__(
        self,
        config: OpenMetadataWorkflowConfig,
        metadata: OpenMetadata,
    ):
        super().__init__()

        self.config = config
        self.metadata = metadata
        self.test_connection()

        # Init and type the source config - supports both Database and Storage service pipelines
        self.source_config: (
            DatabaseServiceProfilerPipeline
            | DatabaseServiceAutoClassificationPipeline
            | StorageServiceAutoClassificationPipeline
        ) = self.config.source.sourceConfig.config

        if not self._validate_service_name():
            raise ValueError(
                f"Service name `{self.config.source.serviceName}` does not exist. "
                "Make sure you have run the ingestion for the service specified in the profiler workflow. "
                "If so, make sure the profiler service name matches the service name specified during ingestion "
                "and that your ingestion token (settings > bots) is still valid."
            )

        logger.info(f"Starting profiler for service {self.config.source.serviceName}:{self.config.source.type.lower()}")

    def _validate_service_name(self):
        """Validate service name exists in OpenMetadata"""
        service_type = get_service_type_from_source_type(self.config.source.type)
        service_class = get_service_class_from_service_type(service_type)
        return self.metadata.get_by_name(
            entity=service_class,
            fqn=self.config.source.serviceName,  # type: ignore
        )

    def prepare(self):
        """Nothing to prepare"""

    def test_connection(self) -> None:
        """
        Our source is the ometa client. Validate the
        health check before moving forward
        """
        self.metadata.health_check()

    def _iter(self, *_: object, **__: object) -> Iterable[Either[ProfilerSourceAndEntity]]:
        global_profiler_config = self.metadata.get_profiler_config_settings()
        entity_fetcher = EntityFetcher(
            self.config,
            self.metadata,
            global_profiler_config,
            self.status,
            self.progress_tracking.manual,
            table_batch_filter=self.table_batch_filter,
            track_progress_on_yield=self.track_progress_on_yield,
        )
        try:
            yield from entity_fetcher.fetch()
        except Exception:
            if not self.track_progress_on_yield:
                self.progress_tracking.manual.mark_inventory_incomplete(Table.__name__)
            raise

    @classmethod
    def create(
        cls,
        config_dict: dict,
        metadata: OpenMetadata,
        pipeline_name: str | None = None,
    ) -> "Step":
        config = parse_workflow_config_gracefully(config_dict)
        return cls(config=config, metadata=metadata)

    def close(self) -> None:
        """Nothing to close"""
