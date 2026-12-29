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
Base class for ingesting database services
"""

import traceback
from abc import ABC, abstractmethod
from collections.abc import Iterable
from contextlib import closing
from datetime import datetime
from typing import Annotated, Any, cast

from cachetools import LRUCache
from pydantic import BaseModel, Field

from metadata.domain.tags import TagDefinition, TagRegistry
from metadata.generated.schema.api.data.createPipeline import CreatePipelineRequest
from metadata.generated.schema.api.lineage.addLineage import AddLineageRequest
from metadata.generated.schema.entity.data.pipeline import Pipeline, PipelineState
from metadata.generated.schema.entity.data.table import Table
from metadata.generated.schema.entity.services.ingestionPipelines.status import (
    StackTraceError,
)
from metadata.generated.schema.entity.services.pipelineService import (
    PipelineConnection,
    PipelineService,
)
from metadata.generated.schema.metadataIngestion.pipelineServiceMetadataPipeline import (
    PipelineServiceMetadataPipeline,
)
from metadata.generated.schema.metadataIngestion.workflow import (
    Source as WorkflowSource,
)
from metadata.generated.schema.type.pipelineObservability import PipelineObservability
from metadata.generated.schema.type.tagLabel import TagLabel
from metadata.generated.schema.type.usageRequest import UsageRequest
from metadata.ingestion.api.delete import delete_entity_from_source
from metadata.ingestion.api.models import Either
from metadata.ingestion.api.steps import Source
from metadata.ingestion.api.topology_runner import PerSourceState, TopologyRunnerMixin
from metadata.ingestion.models.delete_entity import DeleteEntity
from metadata.ingestion.models.ometa_classification import OMetaTagAndClassification
from metadata.ingestion.models.ometa_lineage import OMetaLineageRequest
from metadata.ingestion.models.patch_request import PatchRequest
from metadata.ingestion.models.pipeline_status import OMetaPipelineStatus
from metadata.ingestion.models.topology import (
    NodeStage,
    ServiceTopology,
    TopologyNode,
)
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.ometa.utils import model_str
from metadata.ingestion.source.connections import (
    close_on_failure,
    create_connection,
    get_connection,
    run_test_connection,
    test_connection_common,
)
from metadata.ingestion.source.pipeline.openlineage.models import TableDetails
from metadata.ingestion.source.pipeline.openlineage.utils import FQNNotFoundException
from metadata.utils import fqn
from metadata.utils.filters import filter_by_pipeline
from metadata.utils.helpers import retry_with_docker_host
from metadata.utils.logger import ingestion_logger

logger = ingestion_logger()

# Table entities resolved while building lineage are reused by the observability
# stage that runs right after, so the cache only needs to span a single pipeline's
# tables. Anything beyond that is a cross-pipeline bonus hit.
TABLE_ENTITY_CACHE_SIZE = 1024


class PipelineUsage(BaseModel):
    """
    Wrapper to handle type at the sink
    """

    pipeline: Pipeline
    usage: UsageRequest


class TablePipelineObservability(BaseModel):
    """
    Model to represent table with its pipeline observability data
    """

    table: Table
    observability_data: list[PipelineObservability]


class PipelineServiceTopology(ServiceTopology):
    """
    Defines the hierarchy in Pipeline Services.

    We could have a topology validator. We can only consume
    data that has been produced by any parent node.
    """

    root: Annotated[TopologyNode, Field(description="Root node for the topology")] = TopologyNode(
        producer="get_services",
        stages=[
            NodeStage(
                type_=PipelineService,
                context="pipeline_service",
                processor="yield_create_request_pipeline_service",
                overwrite=False,
                must_return=True,
            ),
        ],
        children=["pipeline"],
        post_process=["mark_pipelines_as_deleted"],
    )
    pipeline: Annotated[TopologyNode, Field(description="Processing Pipelines Node")] = TopologyNode(
        producer="get_pipeline",
        stages=[
            NodeStage(  # pyright: ignore[reportCallIssue]
                type_=OMetaTagAndClassification,
                processor="yield_tag_details",
                nullable=True,
            ),
            NodeStage(
                type_=Pipeline,
                context="pipeline",
                processor="yield_pipeline_details",
                consumer=["pipeline_service"],
            ),
            NodeStage(
                type_=PatchRequest,
                processor="yield_pipeline_tier",
                consumer=["pipeline_service"],
                nullable=True,
            ),
            NodeStage(
                type_=OMetaPipelineStatus,
                processor="yield_pipeline_status",
                consumer=["pipeline_service"],
                nullable=True,
            ),
            NodeStage(
                type_=AddLineageRequest,
                processor="yield_pipeline_lineage",
                consumer=["pipeline_service"],
                nullable=True,
            ),
            NodeStage(
                type_=UsageRequest,
                processor="yield_pipeline_usage",
                consumer=["pipeline_service"],
                nullable=True,
            ),
            NodeStage(
                type_=TablePipelineObservability,
                processor="yield_pipeline_observability",
                consumer=["pipeline_service"],
                nullable=True,
            ),
        ],
        post_process=["process_pipeline_bulk_lineage"],
    )


class PipelineServiceSource(TopologyRunnerMixin, Source, ABC):
    """
    Base class for Pipeline Services.
    It implements the topology and context.
    """

    source_config: PipelineServiceMetadataPipeline
    config: WorkflowSource
    # Big union of types we want to fetch dynamically
    service_connection: PipelineConnection.model_fields["config"].annotation  # noqa: F821

    topology = PipelineServiceTopology()
    pipeline_source_state = PerSourceState(set)

    @property
    def tags_registry(self) -> TagRegistry:
        """Per-source registry for tag definitions and pipeline/task labels."""
        instance_dict = vars(self)
        cached = instance_dict.get("tags_registry")
        if cached is not None:
            return cached
        return instance_dict.setdefault("tags_registry", TagRegistry(metadata=self.metadata))

    @retry_with_docker_host()
    def __init__(
        self,
        config: WorkflowSource,
        metadata: OpenMetadata,
    ):
        super().__init__()
        self.config = config
        self.metadata = metadata
        self.today = datetime.now().strftime("%Y-%m-%d")
        self.service_connection = self.config.serviceConnection.root.config
        self.source_config: PipelineServiceMetadataPipeline = self.config.sourceConfig.config

        self._table_entity_cache: LRUCache = LRUCache(maxsize=TABLE_ENTITY_CACHE_SIZE)

        self._connection = create_connection(self.service_connection)
        self.connection = self._connection.client if self._connection else get_connection(self.service_connection)
        # Flag the connection for the test connection
        self.connection_obj = self.connection
        self.client = self.connection
        with close_on_failure(self._connection):
            self.test_connection()

    @property
    def name(self) -> str:
        return self.service_connection.type.name

    @abstractmethod
    def yield_pipeline(self, pipeline_details: Any) -> Iterable[Either[CreatePipelineRequest]]:
        """Method to Get Pipeline Entity"""

    @abstractmethod
    def yield_pipeline_lineage_details(self, pipeline_details: Any) -> Iterable[Either[AddLineageRequest]]:
        """Get lineage between pipeline and data sources"""

    @abstractmethod
    def get_pipelines_list(self) -> list[Any] | None:
        """Get List of all pipelines"""

    @abstractmethod
    def get_pipeline_name(self, pipeline_details: Any) -> str:
        """Get Pipeline Name"""

    @abstractmethod
    def yield_pipeline_status(self, pipeline_details: Any) -> Iterable[Either[OMetaPipelineStatus]]:
        """Get Pipeline Status"""

    def get_pipeline_state(self, pipeline_details: Any) -> PipelineState | None:
        """Get Pipeline State"""

    def yield_pipeline_usage(self, pipeline_details: Any) -> Iterable[Either[PipelineUsage]]:
        """
        Yield the usage of the pipeline
        we will check the usage of the pipeline
        by checking the tasks that have run today or are running today or ends today
        we get the count of these tasks and compare it with the usageSummary
        if the usageSummary is not present or the date is not today
        we yield the fresh usage
        """
        try:
            pipeline_fqn = fqn.build(
                metadata=self.metadata,
                entity_type=Pipeline,
                service_name=self.context.get().pipeline_service,
                pipeline_name=self.context.get().pipeline,
            )

            pipeline: Pipeline = self.metadata.get_by_name(
                entity=Pipeline,
                fqn=pipeline_fqn,
                fields=["tasks", "usageSummary"],
            )

            if pipeline and pipeline.tasks:
                current_task_usage = sum(
                    1
                    for task in pipeline.tasks
                    if task.startDate  # noqa: RUF021
                    and task.startDate.startswith(self.today)
                    or task.endDate  # noqa: RUF021
                    and task.endDate.startswith(self.today)
                )
                if not current_task_usage:
                    logger.debug(f"No usage to report for {pipeline.fullyQualifiedName.root}")

                if not pipeline.usageSummary:
                    logger.info(f"Yielding fresh usage for {pipeline.fullyQualifiedName.root}")
                    yield Either(
                        right=PipelineUsage(
                            pipeline=pipeline,
                            usage=UsageRequest(date=self.today, count=current_task_usage),
                        )
                    )

                elif str(pipeline.usageSummary.date.root) != self.today or not pipeline.usageSummary.dailyStats.count:
                    latest_usage = pipeline.usageSummary.dailyStats.count

                    new_usage = current_task_usage - latest_usage
                    if new_usage < 0:
                        logger.warning(
                            f"Wrong computation of usage difference for {pipeline.fullyQualifiedName.root}."
                            f" Got new_usage={new_usage}."
                        )
                        return

                    logger.info(f"Yielding new usage for {pipeline.fullyQualifiedName.root}")
                    yield Either(
                        right=PipelineUsage(
                            pipeline=pipeline,
                            usage=UsageRequest(date=self.today, count=new_usage),
                        )
                    )

                else:
                    logger.debug(f"Latest usage {pipeline.usageSummary} vs. today {self.today}. Nothing to compute.")
                    logger.info(f"Usage already informed for {pipeline.fullyQualifiedName.root}")

        except Exception as exc:
            yield Either(
                left=StackTraceError(
                    name="Pipeline Usage",
                    error=f"Exception computing pipeline usage for {pipeline_details}: {exc}",
                    stackTrace=traceback.format_exc(),
                )
            )

    def yield_pipeline_lineage(self, pipeline_details: Any) -> Iterable[Either[OMetaLineageRequest]]:
        """Yields lineage if config is enabled"""
        if self.source_config.includeLineage:
            for lineage in self.yield_pipeline_lineage_details(pipeline_details) or []:
                if lineage.right is not None:
                    yield Either(
                        right=OMetaLineageRequest(
                            lineage_request=lineage.right,
                            override_lineage=self.source_config.overrideLineage,
                        )
                    )
                else:
                    yield lineage

    def yield_pipeline_bulk_lineage_details(self) -> Iterable[AddLineageRequest]:
        """Method to yield the bulk pipeline lineage details"""

    def process_pipeline_bulk_lineage(self) -> Iterable[AddLineageRequest]:
        """Method to process the bulk pipeline lineage"""
        if self.source_config.includeLineage:
            for lineage in self.yield_pipeline_bulk_lineage_details() or []:
                if lineage.right is not None:
                    yield Either(
                        right=OMetaLineageRequest(
                            lineage_request=lineage.right,
                            override_lineage=self.source_config.overrideLineage,
                        )
                    )
                else:
                    yield lineage

    def _get_table_fqn_from_om(self, table_details: TableDetails) -> str | None:
        """
        Based on partial schema and table names look for matching table object in open metadata.
        :param table_details: TableDetails object containing table name, schema, database information
        :return: fully qualified name of a Table in Open Metadata
        """
        result = None
        services = self.get_db_service_names()
        for db_service in services:
            result = fqn.build(
                metadata=self.metadata,
                entity_type=Table,
                service_name=db_service,
                database_name=table_details.database,
                schema_name=table_details.schema,
                table_name=table_details.name,
            )
            if result:
                return result
        raise FQNNotFoundException(f"Table FQN not found for table: {table_details} within services: {services}")

    def yield_tag(self, pipeline_details: Any) -> Iterable[Either[OMetaTagAndClassification]]:
        """Method to fetch pipeline tags"""

    def yield_pipeline_tier(self, pipeline_details: Any) -> Iterable[Either[PatchRequest]]:
        """
        The Tier the source declares for the pipeline, patched in once the pipeline exists. A PUT
        merges its tags into the stored ones, and Tier is mutually exclusive, so a Tier sent with
        the pipeline would reject the whole request as soon as it differed from the stored one.
        """
        yield from ()

    def get_pipeline_fqn(self, pipeline_details: Any) -> str:
        """Return the FQN of the pipeline represented by the source item."""
        return cast(
            "str",
            fqn.build(
                self.metadata,
                entity_type=Pipeline,
                service_name=self.context.get().pipeline_service,  # pyright: ignore[reportAttributeAccessIssue]
                pipeline_name=self.get_pipeline_name(pipeline_details),
            ),
        )

    def register_tag(
        self, *, entity_fqn: str, definition: TagDefinition
    ) -> Iterable[Either[OMetaTagAndClassification]]:
        """Register an attachment, yielding individual registration failures."""
        if not self.source_config.includeTags or not definition.tag_name or not definition.tag_name.strip():
            return
        if not (
            fqn.is_valid_entity_name(definition.classification_name) and fqn.is_valid_entity_name(definition.tag_name)
        ):
            logger.warning(
                "%s: Skipped invalid tag %r in classification %r",
                entity_fqn,
                definition.tag_name,
                definition.classification_name,
            )
            return
        try:
            self.tags_registry.define(definition)
            self.tags_registry.attach(entity_fqn=entity_fqn, tag=definition)
        except Exception as exc:
            yield Either(
                right=None,
                left=StackTraceError(
                    name="Tags and Classifications",
                    error=f"Failed to register tag [{definition.tag_name}] due to [{exc}]",
                    stackTrace=traceback.format_exc(),
                ),
            )

    def get_tag_by_fqn(self, entity_fqn: str) -> list[TagLabel] | None:
        """Return the existing labels attached to an entity."""
        if not self.source_config.includeTags:
            return None
        return self.tags_registry.labels_for(entity_fqn) or None

    def yield_tag_details(self, pipeline_details: Any) -> Iterable[Either[OMetaTagAndClassification]]:
        """Publish definitions before creating the pipeline."""
        if not self.source_config.includeTags:
            return
        completed = False
        try:
            yield from self.yield_tag(pipeline_details) or []
            if registry := vars(self).get("tags_registry"):
                with closing(registry.drain()) as definitions:
                    for record in definitions:
                        yield Either(right=record, left=None)
            completed = True
        finally:
            if not completed and (registry := vars(self).get("tags_registry")):
                registry.clear_scope(self.get_pipeline_fqn(pipeline_details))

    def yield_pipeline_details(self, pipeline_details: Any) -> Iterable[Either[CreatePipelineRequest]]:
        """Create the pipeline and release its tag attachments when consumed."""
        try:
            yield from self.yield_pipeline(pipeline_details)
        finally:
            if registry := vars(self).get("tags_registry"):
                registry.clear_scope(self.get_pipeline_fqn(pipeline_details))

    def close(self):
        """Method to implement any required logic after the ingestion process is completed"""
        if self._connection is not None:
            self._connection.close()
        self.metadata.compute_percentile(Pipeline, self.today)

    def get_services(self) -> Iterable[WorkflowSource]:
        yield self.config

    def yield_create_request_pipeline_service(self, config: WorkflowSource):
        yield Either(right=self.metadata.get_create_service_from_source(entity=PipelineService, config=config))

    def has_pipeline_filter(self) -> bool:
        """Whether a ``pipelineFilterPattern`` that actually drops pipelines is
        configured. An empty pattern object filters nothing, so a progress
        pre-count stays accurate only while this is ``False``."""
        pattern = self.source_config.pipelineFilterPattern
        return bool(pattern and (pattern.includes or pattern.excludes))

    def get_pipeline(self) -> Any:
        for pipeline_detail in self.get_pipelines_list():
            pipeline_name = self.get_pipeline_name(pipeline_detail)
            if filter_by_pipeline(
                self.source_config.pipelineFilterPattern,
                pipeline_name,
            ):
                self.status.filter(
                    pipeline_name,
                    "Pipeline Filtered Out",
                )
                continue
            yield pipeline_detail

    def get_table_pipeline_observability(
        self, pipeline_details: Any
    ) -> Iterable[dict[str, list[PipelineObservability]]]:
        """
        Method to extract pipeline observability data grouped by table FQN.
        This method should be implemented by each pipeline service.
        """

    def cache_table_entity(self, table: Table) -> None:
        """
        Register a Table already resolved by the lineage stage so the observability
        stage that follows can reuse it. Without this the same entity is re-fetched
        once per table, per pipeline.
        """
        if table is not None and table.fullyQualifiedName is not None:
            self._table_entity_cache[model_str(table.fullyQualifiedName)] = table

    def _get_observability_table(self, table_fqn: str) -> Table | None:
        """Resolve a Table for the observability stage, preferring the lineage cache."""
        table = self._table_entity_cache.get(table_fqn)
        if table is None:
            table = self.metadata.get_by_name(entity=Table, fqn=table_fqn)
            if table is not None:
                self.cache_table_entity(table)
        return table

    def yield_pipeline_observability(self, pipeline_details: Any) -> Iterable[Either[TablePipelineObservability]]:
        """Method to fetch pipeline observability data"""
        try:
            for table_observability_map in self.get_table_pipeline_observability(pipeline_details) or []:
                for table_fqn, observability_list in table_observability_map.items():
                    table = self._get_observability_table(table_fqn)
                    if table:
                        yield Either(
                            right=TablePipelineObservability(table=table, observability_data=observability_list)
                        )
                    else:
                        logger.warning(f"Table not found: {table_fqn}")
        except Exception as exc:
            logger.error(f"Failed to extract pipeline observability data: {exc}")
            logger.debug(traceback.format_exc())
            yield Either(
                left=StackTraceError(
                    name="Pipeline Profiler Source",
                    error=f"Failed to extract pipeline observability data: {exc}",
                    stackTrace=traceback.format_exc(),
                )
            )

    def test_connection(self) -> None:
        if self._connection is not None:
            run_test_connection(self.metadata, self._connection)
        else:
            test_connection_common(self.metadata, self.connection_obj, self.service_connection)

    def register_record(self, pipeline_request: CreatePipelineRequest) -> None:
        """Mark the pipeline record as scanned and update the pipeline_source_state"""
        pipeline_fqn = fqn.build(
            self.metadata,
            entity_type=Pipeline,
            service_name=pipeline_request.service.root,
            pipeline_name=pipeline_request.name.root,
        )

        self.pipeline_source_state.add(pipeline_fqn)

    def mark_pipelines_as_deleted(self) -> Iterable[Either[DeleteEntity]]:
        """Method to mark the pipelines as deleted"""
        if self.source_config.markDeletedPipelines:
            yield from delete_entity_from_source(
                metadata=self.metadata,
                entity_type=Pipeline,
                entity_source_state=self.pipeline_source_state,
                recursive=self.source_config.markDeletedPipelines,
                params={"service": self.context.get().pipeline_service},
            )

    def get_db_service_names(self) -> list[str]:
        """
        Get the list of db service names
        """
        return (
            (self.source_config.lineageInformation.dbServiceNames or [])
            if self.source_config.lineageInformation
            else []
        )

    def get_storage_service_names(self) -> list[str]:
        """
        Get the list of storage service names
        """
        return (
            (self.source_config.lineageInformation.storageServiceNames or [])
            if self.source_config.lineageInformation
            else []
        )

    def get_messaging_service_names(self) -> list[str]:
        """
        Get the list of messaging service names
        """
        return (
            (self.source_config.lineageInformation.messagingServiceNames or [])
            if self.source_config.lineageInformation
            else []
        )

    def get_api_service_names(self) -> list[str]:
        """
        Get the list of api service names
        """
        return (
            (self.source_config.lineageInformation.apiServiceNames or [])
            if self.source_config.lineageInformation
            else []
        )

    def get_search_service_names(self) -> list[str]:
        """
        Get the list of search service names
        """
        return (
            (self.source_config.lineageInformation.searchServiceNames or [])
            if self.source_config.lineageInformation
            else []
        )

    def prepare(self):
        """
        Method to implement any required logic before starting the ingestion process
        """
