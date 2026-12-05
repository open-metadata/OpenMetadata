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
Base class for ingesting messaging services
"""

from abc import ABC, abstractmethod
from collections.abc import Iterable
from typing import Annotated, Any, cast

from pydantic import BaseModel, Field

from metadata.generated.schema.api.data.createTopic import CreateTopicRequest
from metadata.generated.schema.api.lineage.addLineage import AddLineageRequest
from metadata.generated.schema.configuration.profilerConfiguration import (
    ProfilerConfiguration,
    SampleDataIngestionConfig,
)
from metadata.generated.schema.entity.data.topic import Topic, TopicSampleData
from metadata.generated.schema.entity.services.messagingService import (
    MessagingConnection,
    MessagingService,
)
from metadata.generated.schema.metadataIngestion.messagingServiceMetadataPipeline import (
    MessagingServiceMetadataPipeline,
)
from metadata.generated.schema.metadataIngestion.workflow import (
    Source as WorkflowSource,
)
from metadata.ingestion.api.delete import delete_entity_from_source
from metadata.ingestion.api.models import Either
from metadata.ingestion.api.steps import Source
from metadata.ingestion.api.topology_runner import PerSourceState, TopologyRunnerMixin
from metadata.ingestion.models.delete_entity import DeleteEntity
from metadata.ingestion.models.topology import (
    NodeStage,
    ServiceTopology,
    TopologyNode,
)
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.source.connections import (
    close_on_failure,
    create_connection,
    get_connection,
    run_test_connection,
    test_connection_common,
)
from metadata.utils import fqn
from metadata.utils.filters import filter_by_topic
from metadata.utils.helpers import retry_with_docker_host
from metadata.utils.logger import ingestion_logger

logger = ingestion_logger()

# The fixed sample every messaging source took before the count was configurable.
DEFAULT_SAMPLE_DATA_COUNT = 10


class BrokerTopicDetails(BaseModel):
    """
    Wrapper Class to combine the topic_name with topic_metadata
    """

    topic_name: str
    topic_metadata: Any


class MessagingServiceTopology(ServiceTopology):
    """
    Defines the hierarchy in Messaging Services.
    service -> messaging -> topics.

    We could have a topology validator. We can only consume
    data that has been produced by any parent node.
    """

    root: Annotated[TopologyNode, Field(description="Root node for the topology")] = TopologyNode(
        producer="get_services",
        stages=[
            NodeStage(
                type_=MessagingService,
                context="messaging_service",
                processor="yield_create_request_messaging_service",
                overwrite=False,
                must_return=True,
            )
        ],
        children=["topic"],
        post_process=["mark_topics_as_deleted"],
    )
    topic: Annotated[TopologyNode, Field(description="Topic Processing Node")] = TopologyNode(
        producer="get_topic",
        stages=[
            NodeStage(
                type_=Topic,
                context="topic",
                processor="yield_topic",
                consumer=["messaging_service"],
            ),
            NodeStage(
                type_=TopicSampleData,
                processor="yield_topic_sample_data",
                consumer=["messaging_service"],
                nullable=True,
            ),
            NodeStage(
                type_=AddLineageRequest,
                processor="yield_topic_lineage",
                consumer=["messaging_service"],
                nullable=True,
            ),
        ],
    )


class MessagingServiceSource(TopologyRunnerMixin, Source, ABC):
    """
    Base class for Messaging Services.
    It implements the topology and context.
    """

    source_config: MessagingServiceMetadataPipeline
    config: WorkflowSource
    # Big union of types we want to fetch dynamically
    service_connection: MessagingConnection.model_fields["config"].annotation  # noqa: F821

    topology = MessagingServiceTopology()
    topic_source_state = PerSourceState(set)

    @retry_with_docker_host()
    def __init__(
        self,
        config: WorkflowSource,
        metadata: OpenMetadata,
    ):
        super().__init__()
        self.config = config
        self.metadata = metadata
        self.source_config: MessagingServiceMetadataPipeline = self.config.sourceConfig.config
        self.service_connection = self.config.serviceConnection.root.config
        self._connection = create_connection(self.service_connection)
        if self._connection is None:
            self.connection_obj = get_connection(self.service_connection)
        with close_on_failure(self._connection):
            self.test_connection()
            self.connection = self._connection.client if self._connection else self.connection_obj
        self.connection_obj = self.connection

    @property
    def name(self) -> str:
        return self.service_connection.type.name

    @property
    def sample_data_count(self) -> int:
        """Messages to sample from each topic; configurations written before the setting keep 10."""
        return getattr(self.source_config, "sampleDataCount", None) or DEFAULT_SAMPLE_DATA_COUNT

    def _is_sample_data_storing_globally_disabled(self) -> bool:
        """Check if storing sample data is globally disabled via profiler configuration.

        Returns True if storing of sample data is disabled in the global
        profiler config, meaning sample data should not be fetched for
        messaging sources.
        """
        try:
            settings = self.metadata.get_profiler_config_settings()
            if not settings or not settings.config_value:
                return False
            profiler_config = cast(ProfilerConfiguration, settings.config_value)  # noqa: TC006
            sample_data_config = profiler_config.sampleDataConfig
            if sample_data_config is None:
                return False
            sample_data_config = cast(SampleDataIngestionConfig, sample_data_config)  # noqa: TC006
            if not sample_data_config.storeSampleData:
                logger.info(
                    "Global profiler configuration disables storing of sample data. Overriding source configuration."
                )
                return True
        except Exception as exc:
            logger.debug(f"Could not fetch global profiler config: {exc}")
        return False

    @abstractmethod
    def yield_topic(self, topic_details: Any) -> Iterable[Either[CreateTopicRequest]]:
        """
        Method to Get Messaging Entity
        """

    def yield_topic_sample_data(self, topic_details: Any) -> Iterable[Either[TopicSampleData]]:
        """
        Method to Get Sample Data of Messaging Entity
        """

    def yield_topic_lineage(self, topic_details: Any) -> Iterable[Either[AddLineageRequest]]:
        """
        Method to Get Lineage for Messaging Entity.
        Override this method in subclasses to provide lineage information.
        """

    @abstractmethod
    def get_topic_list(self) -> list[Any] | None:
        """
        Get List of all topics
        """

    @abstractmethod
    def get_topic_name(self, topic_details: Any) -> str:
        """
        Get Topic Name
        """

    def get_topic(self) -> Any:
        for topic_details in self.get_topic_list():
            topic_name = self.get_topic_name(topic_details)
            if filter_by_topic(
                self.source_config.topicFilterPattern,
                topic_name,
            ):
                self.status.filter(
                    topic_name,
                    "Topic Filtered Out",
                )
                continue
            yield topic_details

    def yield_create_request_messaging_service(self, config: WorkflowSource):
        yield Either(right=self.metadata.get_create_service_from_source(entity=MessagingService, config=config))

    def get_services(self) -> Iterable[WorkflowSource]:
        yield self.config

    def prepare(self):
        """By default, nothing to prepare"""

    def test_connection(self) -> None:
        if self._connection is not None:
            run_test_connection(self.metadata, self._connection)
        else:
            test_connection_common(self.metadata, self.connection_obj, self.service_connection)

    def mark_topics_as_deleted(self) -> Iterable[Either[DeleteEntity]]:
        """Method to mark the topics as deleted"""
        if self.source_config.markDeletedTopics:
            yield from delete_entity_from_source(
                metadata=self.metadata,
                entity_type=Topic,
                entity_source_state=self.topic_source_state,
                recursive=self.source_config.markDeletedTopics,
                params={"service": self.context.get().messaging_service},
            )

    def register_record(self, topic_request: CreateTopicRequest) -> None:
        """
        Mark the topic record as scanned and update the topic_source_state
        """
        topic_fqn = fqn.build(
            self.metadata,
            entity_type=Topic,
            service_name=topic_request.service.root,
            topic_name=topic_request.name.root,
        )

        self.topic_source_state.add(topic_fqn)

    def close(self):
        if self._connection is not None:
            self._connection.close()
