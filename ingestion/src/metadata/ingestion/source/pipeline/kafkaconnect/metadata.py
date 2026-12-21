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
KafkaConnect source to extract metadata from OM UI
"""

import re
import traceback
from collections.abc import Iterable
from datetime import datetime

from metadata.generated.schema.api.data.createPipeline import CreatePipelineRequest
from metadata.generated.schema.api.lineage.addLineage import AddLineageRequest
from metadata.generated.schema.entity.data.container import Container
from metadata.generated.schema.entity.data.pipeline import (
    Pipeline,
    PipelineStatus,
    StatusType,
    Task,
    TaskStatus,
)
from metadata.generated.schema.entity.data.table import Table
from metadata.generated.schema.entity.data.topic import Topic
from metadata.generated.schema.entity.services.connections.pipeline.kafkaConnectConnection import (
    KafkaConnectConnection,
)
from metadata.generated.schema.entity.services.databaseService import DatabaseService
from metadata.generated.schema.entity.services.ingestionPipelines.status import (
    StackTraceError,
)
from metadata.generated.schema.entity.services.messagingService import MessagingService
from metadata.generated.schema.metadataIngestion.workflow import (
    Source as WorkflowSource,
)
from metadata.generated.schema.type.basic import (
    EntityName,
    Markdown,
    SourceUrl,
    Timestamp,
)
from metadata.generated.schema.type.entityLineage import (
    ColumnLineage,
    EntitiesEdge,
    LineageDetails,
)
from metadata.generated.schema.type.entityLineage import Source as LineageSource
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.generated.schema.type.schema import FieldModel
from metadata.ingestion.api.models import Either
from metadata.ingestion.api.steps import InvalidSourceException
from metadata.ingestion.lineage.sql_lineage import get_column_fqn
from metadata.ingestion.lineage.topic_lineage import get_topic_field_fqn
from metadata.ingestion.models.pipeline_status import OMetaPipelineStatus
from metadata.ingestion.ometa.ometa_api import OpenMetadata, T
from metadata.ingestion.ometa.utils import model_str
from metadata.ingestion.source.pipeline.kafkaconnect.client import (
    apply_topic_routing_transforms,
    parse_cdc_topic_name,
)
from metadata.ingestion.source.pipeline.kafkaconnect.constants import (
    CDC_ENVELOPE_FIELDS,
    CONNECTOR_CLASS_TO_SERVICE_TYPE,
    MESSAGING_ENDPOINT_KEYS,
    SERVICE_TYPE_HOSTNAME_KEYS,
    STORAGE_SINK_CONNECTOR_CLASSES,
)
from metadata.ingestion.source.pipeline.kafkaconnect.models import (
    ConnectorType,
    KafkaConnectDatasetDetails,
    KafkaConnectPipelineDetails,
    KafkaConnectTopics,
    ServiceResolutionResult,
    TopicResolutionResult,
)
from metadata.ingestion.source.pipeline.kafkaconnect.sinks import (
    SinkDatasetResolver,
    get_resolver,
)
from metadata.ingestion.source.pipeline.pipeline_service import PipelineServiceSource
from metadata.utils import fqn
from metadata.utils.constants import ENTITY_REFERENCE_TYPE_MAP
from metadata.utils.helpers import clean_uri, datetime_to_ts
from metadata.utils.logger import ingestion_logger

logger = ingestion_logger()

STATUS_MAP = {
    "RUNNING": StatusType.Successful.value,
    "FAILED": StatusType.Failed.value,
    "PAUSED": StatusType.Pending.value,
    "UNASSIGNED": StatusType.Pending.value,
}


class KafkaconnectSource(PipelineServiceSource):
    """
    Implements the necessary methods to extract
    Pipeline metadata from Kafka Connect
    """

    def __init__(self, config: WorkflowSource, metadata: OpenMetadata):
        super().__init__(config, metadata)
        # Track lineage results for summary reporting
        self.lineage_results = []
        # Cache services for hostname matching (lazy loaded)
        self._database_services_cache = None
        self._messaging_services_cache = None
        # Cache topics by messaging service name to avoid repeated API calls
        self._topics_cache = {}

    @classmethod
    def create(cls, config_dict, metadata: OpenMetadata, pipeline_name: str | None = None):
        config: WorkflowSource = WorkflowSource.model_validate(config_dict)
        connection: KafkaConnectConnection = config.serviceConnection.root.config
        if not isinstance(connection, KafkaConnectConnection):
            raise InvalidSourceException(f"Expected KafkaConnectConnection, but got {connection}")
        return cls(config, metadata)

    @property
    def database_services(self) -> list[DatabaseService]:
        """Lazily load and cache database services for hostname matching"""
        if self._database_services_cache is None:
            self._database_services_cache = list(self.metadata.list_all_entities(entity=DatabaseService, limit=100))
            logger.debug(f"Cached {len(self._database_services_cache)} database services for hostname matching")
        return self._database_services_cache

    @property
    def messaging_services(self) -> list[MessagingService]:
        """Lazily load and cache messaging services for broker matching"""
        if self._messaging_services_cache is None:
            self._messaging_services_cache = list(self.metadata.list_all_entities(entity=MessagingService, limit=100))
            logger.debug(f"Cached {len(self._messaging_services_cache)} messaging services for broker matching")
        return self._messaging_services_cache

    def _extract_hostname(self, host_string: str) -> str:
        """
        Extract just the hostname from a connection string by removing protocol and port.

        Args:
            host_string: Connection string (e.g., "SASL_SSL://host:9092", "host:3306", "host")

        Returns:
            Just the hostname part (e.g., "host")
        """
        if not host_string:
            return ""

        # Remove protocol prefix (e.g., "SASL_SSL://", "http://", "jdbc:mysql://")
        if "://" in host_string:
            host_string = host_string.split("://", 1)[1]

        # Remove port suffix (e.g., ":9092", ":3306")
        if ":" in host_string:
            host_string = host_string.split(":")[0]

        return host_string.strip()

    def find_database_service_by_hostname(self, service_type: str, hostname: str) -> str | None:
        """
        Find database service by matching serviceType and hostname.

        Args:
            service_type: OpenMetadata service type (e.g., "Mysql", "Postgres")
            hostname: Hostname from Kafka Connect config (e.g., "localhost:3306", "db.example.com")

        Returns:
            Service name if found, None otherwise
        """
        try:
            # Use cached database services
            all_services = self.database_services

            # Filter by serviceType first to reduce the search space
            filtered_services = [
                svc for svc in all_services if svc.serviceType and svc.serviceType.value == service_type
            ]

            logger.debug(
                f"Found {len(filtered_services)} services with serviceType={service_type} "
                f"out of {len(all_services)} total database services"
            )

            # Extract just the hostname (no protocol, no port)
            connector_host = self._extract_hostname(hostname).lower()

            # Match by hostname in service connection config
            for service in filtered_services:
                if not service.connection or not service.connection.config:
                    continue

                service_config = service.connection.config

                # Extract hostPort from service config
                # Different services use different field names
                host_port = None
                if hasattr(service_config, "hostPort") and service_config.hostPort:  # pyright: ignore[reportAttributeAccessIssue]
                    host_port = service_config.hostPort  # pyright: ignore[reportAttributeAccessIssue]
                elif hasattr(service_config, "host") and service_config.host:  # pyright: ignore[reportAttributeAccessIssue]
                    host_port = service_config.host  # pyright: ignore[reportAttributeAccessIssue]

                if host_port:
                    # Extract just the hostname (no protocol, no port)
                    service_host = self._extract_hostname(host_port).lower()

                    # Match hostname (case-insensitive)
                    if service_host == connector_host:
                        logger.info(
                            f"Matched database service: {service.name} (type={service_type}, hostname={connector_host})"
                        )
                        return model_str(service.name)

            logger.debug(f"No database service found matching serviceType={service_type}, hostname={connector_host}")
            return None  # noqa: TRY300

        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.error(f"Unable to find database service by hostname: {exc}")
            return None

    def find_messaging_service_by_brokers(self, brokers: str) -> str | None:
        """
        Find messaging service by matching broker endpoints.

        Args:
            brokers: Comma-separated broker list from Kafka Connect config
                    (e.g., "SASL_SSL://broker1:9092,broker2:9092")

        Returns:
            Service name if found, None otherwise
        """
        try:
            # Use cached messaging services
            all_services = self.messaging_services

            logger.debug(f"Searching for messaging service matching brokers: {brokers}")

            # Parse connector brokers into a set of hostnames (no protocol, no port)
            connector_brokers = set(self._extract_hostname(broker.strip()).lower() for broker in brokers.split(","))  # noqa: C401

            # Match by brokers in service connection config
            for service in all_services:
                if not service.connection or not service.connection.config:
                    continue

                service_config = service.connection.config
                bootstrap_servers = getattr(service_config, "bootstrapServers", None)

                # Extract bootstrapServers from Kafka connection
                if bootstrap_servers:
                    # Parse service brokers into hostnames (no protocol, no port)
                    service_brokers = set(  # noqa: C401
                        self._extract_hostname(broker.strip()).lower() for broker in bootstrap_servers.split(",")
                    )

                    # Check if any broker hostname matches
                    matched_brokers = connector_brokers & service_brokers  # Set intersection
                    if matched_brokers:
                        logger.info(
                            f"Matched messaging service: {service.name} (matched broker hostnames: {matched_brokers})"
                        )
                        return model_str(service.name)

            logger.debug(f"No messaging service found matching broker hostnames: {connector_brokers}")
            return None  # noqa: TRY300

        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.error(f"Unable to find messaging service by brokers: {exc}")
            return None

    def get_service_from_connector_config(
        self, pipeline_details: KafkaConnectPipelineDetails
    ) -> ServiceResolutionResult:
        """
        Extract and match database and messaging service names from connector configuration.

        Args:
            pipeline_details: Kafka Connect pipeline details with config

        Returns:
            ServiceResolutionResult with database_service_name and messaging_service_name
            Either or both can be None if not found
        """
        db_service_name = None
        messaging_service_name = None

        if not pipeline_details.config:
            return ServiceResolutionResult(
                database_service_name=db_service_name,
                messaging_service_name=messaging_service_name,
            )

        try:
            # Extract connector class to determine service type
            connector_class = pipeline_details.config.get("connector.class", "")

            # Get the class name without package (e.g., "MySqlCdcSource" from "io.debezium.connector.mysql.MySqlCdcSource")
            if connector_class:
                class_name = connector_class.split(".")[-1]
                service_type = CONNECTOR_CLASS_TO_SERVICE_TYPE.get(class_name)

                if service_type:
                    # Extract hostname from connector config
                    hostname_keys = SERVICE_TYPE_HOSTNAME_KEYS.get(service_type, [])
                    for key in hostname_keys:
                        hostname = pipeline_details.config.get(key)
                        if hostname:
                            logger.debug(
                                f"Found hostname '{hostname}' for service type '{service_type}' from config key '{key}'"
                            )
                            # Match database service
                            db_service_name = self.find_database_service_by_hostname(
                                service_type=service_type, hostname=hostname
                            )
                            if db_service_name:
                                break

            # Extract broker endpoints for messaging service
            for key in MESSAGING_ENDPOINT_KEYS:
                brokers = pipeline_details.config.get(key)
                if brokers:
                    logger.debug(f"Found brokers '{brokers}' from config key '{key}'")
                    messaging_service_name = self.find_messaging_service_by_brokers(brokers=brokers)
                    if messaging_service_name:
                        break

            return ServiceResolutionResult(
                database_service_name=db_service_name,
                messaging_service_name=messaging_service_name,
            )

        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.warning(f"Unable to extract service names from connector config: {exc}")
            return ServiceResolutionResult(database_service_name=None, messaging_service_name=None)

    def _resolve_messaging_service(self, pipeline_details: KafkaConnectPipelineDetails) -> str | None:
        """
        Resolve messaging service name from connector config or service connection.
        """
        result = self.get_service_from_connector_config(pipeline_details)

        effective_messaging_service = result.messaging_service_name or (
            self.service_connection.messagingServiceName
            if hasattr(self.service_connection, "messagingServiceName")
            else None
        )

        if effective_messaging_service:
            logger.info(
                f"Using messaging service '{effective_messaging_service}' "
                f"({'matched from config' if result.messaging_service_name else 'from configuration'})"
            )
        else:
            logger.info("No messaging service specified - will search all messaging services for topics")

        return effective_messaging_service

    def _parse_and_resolve_topics(
        self,
        pipeline_details: KafkaConnectPipelineDetails,
        database_server_name: str | None,
        effective_messaging_service: str | None,
        is_storage_sink: bool,
        sink_resolver: SinkDatasetResolver | None = None,
    ) -> TopicResolutionResult:
        """
        Parse topics from connector config and resolve to Topic entities.
        """
        config = pipeline_details.config or {}
        topics_to_process = list(pipeline_details.topics or [])
        if not topics_to_process:
            raw = config.get("topics", "")
            if raw:
                topics_to_process = [KafkaConnectTopics(name=t.strip()) for t in raw.split(",") if t.strip()]
        if not topics_to_process and database_server_name and pipeline_details.conn_type == ConnectorType.SOURCE.value:
            topics_to_process = self._resolve_source_topics(
                pipeline_details=pipeline_details,
                database_server_name=database_server_name,
                effective_messaging_service=effective_messaging_service,
            )

        pipeline_conn_type = getattr(pipeline_details, "conn_type", None)
        if pipeline_conn_type == ConnectorType.SINK.value or is_storage_sink or sink_resolver:
            discovered_topics = self._discover_sink_topics(
                config=config,
                messaging_service_name=effective_messaging_service,
                is_storage_sink=is_storage_sink,
                sink_resolver=sink_resolver,
            )
            known_names = {str(topic.name) for topic in topics_to_process}
            topics_to_process.extend(topic for topic in discovered_topics if str(topic.name) not in known_names)

        topic_entities_map = {}
        for topic in topics_to_process:
            topic_entity = None

            logger.info(f"Processing topic: {topic.name}")

            if topic.fqn:
                logger.debug(f"Searching for topic using pre-built FQN: {topic.fqn}")
                topic_entity = self.metadata.get_by_name(entity=Topic, fqn=topic.fqn)
                if topic_entity:
                    logger.debug(f"✓ Found topic using stored FQN: {topic.fqn}")
                else:
                    logger.debug(f"✗ Topic NOT found using FQN: {topic.fqn}")
            elif effective_messaging_service:
                topic_fqn = fqn.build(
                    metadata=self.metadata,
                    entity_type=Topic,
                    service_name=effective_messaging_service,
                    topic_name=str(topic.name),
                )
                logger.debug(
                    f"Built topic FQN: {topic_fqn} (service={effective_messaging_service}, topic_name={topic.name})"
                )
                topic_entity = self.metadata.get_by_name(entity=Topic, fqn=topic_fqn)
                if topic_entity:
                    logger.debug(f"✓ Found topic using built FQN: {topic_fqn}")
                else:
                    logger.debug(
                        f"✗ Topic NOT found using FQN: {topic_fqn} "
                        f"(service={effective_messaging_service}, topic_name={topic.name})"
                    )
            else:
                search_string = f"*.{fqn.quote_name(str(topic.name))}"
                logger.debug(f"Searching for topic across all services using pattern: {search_string}")
                topic_entity = self.metadata.search_in_any_service(
                    entity_type=Topic,
                    fqn_search_string=search_string,
                )
                if topic_entity:
                    logger.debug(
                        f"✓ Found topic via search: {topic.name} in service "
                        f"{topic_entity.service.name if topic_entity.service else 'unknown'}"
                    )
                else:
                    logger.debug(f"✗ Topic NOT found via search: {search_string}")

            topic_entities_map[topic.name] = topic_entity

            if topic_entity is None:
                logger.warning(f"Topic {topic.name} not found in OpenMetadata")
            else:
                logger.info(f"✓ Successfully found topic entity: {topic.name}")

        return TopicResolutionResult(topics=topics_to_process, topic_entity_map=topic_entities_map)

    def _discover_sink_topics(
        self,
        config: dict,
        messaging_service_name: str | None,
        is_storage_sink: bool,
        sink_resolver: SinkDatasetResolver | None,
    ) -> list[KafkaConnectTopics]:
        """Expand sink subscription config into concrete topic names."""
        discovered_topics = []
        topic_patterns = []
        topics_regex = config.get("topics.regex")
        if topics_regex:
            if is_storage_sink and sink_resolver is None:
                discovered_topics.extend(
                    self._search_topics_by_regex(
                        topics_regex=topics_regex,
                        messaging_service_name=messaging_service_name,
                    )
                )
            else:
                topic_patterns.append(topics_regex)
        if sink_resolver:
            topic_patterns.extend(sink_resolver.topic_patterns(config))
        if topic_patterns:
            connector_kind = "storage sink" if is_storage_sink else "sink"
            logger.info("Discovering concrete topics for %s selectors: %s", connector_kind, topic_patterns)
            discovered_topics.extend(
                self._search_topics_by_patterns(
                    topic_patterns=topic_patterns,
                    messaging_service_name=messaging_service_name,
                )
            )
        return discovered_topics

    def yield_pipeline(self, pipeline_details: KafkaConnectPipelineDetails) -> Iterable[Either[CreatePipelineRequest]]:
        """
        Method to Get Pipeline Entity
        """
        try:
            connection_url = SourceUrl(f"{clean_uri(self.service_connection.hostPort)}")

            pipeline_request = CreatePipelineRequest(
                name=EntityName(pipeline_details.name),
                sourceUrl=connection_url,
                tasks=[
                    Task(
                        name=str(task.id),
                    )
                    for task in pipeline_details.tasks or []
                ],
                service=self.context.get().pipeline_service,
                description=(Markdown(pipeline_details.description) if pipeline_details.description else None),
            )
            yield Either(right=pipeline_request)
            self.register_record(pipeline_request=pipeline_request)
        except Exception as exc:
            yield Either(
                left=StackTraceError(
                    name=pipeline_details.name,
                    error=f"Wild error ingesting pipeline {pipeline_details} - {exc}",
                    stackTrace=traceback.format_exc(),
                )
            )

    def _service_supports_database(self, service_name: str) -> bool | None:
        """
        Return whether the service models a real database level in its table FQN:
        True for multi-database, False for single-database, None when the service is
        not resolvable (e.g. a wildcard) and the caller should try both shapes.

        Multi-database services (Postgres, Redshift, Snowflake, ...) declare
        ``supportsDatabase``/``database`` in their connection JSON Schema and ingest as
        ``service.database.schema.table``. Single-database services (MySQL, ClickHouse,
        MariaDB, ...) declare neither and ingest under a synthetic ``default`` database
        (see ``common_db_source.get_database_names``), so a Debezium "database" value is
        really the schema.

        The check is on field *presence*, not value: codegen drops the JSON Schema's
        ``default: true``, so ``supportsDatabase`` is None on any service that never set
        it explicitly, and testing truthiness would classify Postgres as single-database.
        """
        supports = None
        for service in self.database_services:
            if model_str(service.name) == service_name:
                config = service.connection.config if service.connection else None
                model_fields = getattr(type(config), "model_fields", None)
                # An unreadable connection (masked, or absent from the response) says
                # nothing about the service's class, so it stays undecided rather than
                # defaulting to single-database and dropping the database qualifier.
                if model_fields:
                    supports = "supportsDatabase" in model_fields or "database" in model_fields
                break
        return supports

    def _table_fqn_candidates(
        self,
        dataset_details: KafkaConnectDatasetDetails,
        supports_database: bool | None,
    ) -> list[tuple]:
        """
        Build the ``(database_name, schema_name)`` pairs to try when resolving a table,
        most specific first.

        Debezium's ``table.include.list`` always yields the schema level, but its
        "database" is only a real database name on a multi-database source; otherwise it
        falls back to ``topic.prefix``, a logical server name that is not a database at
        all. Constraining by database is therefore skipped only when the target is known
        to be single-database — where the value is guaranteed to be a topic.prefix. For a
        multi-database or unidentified service the constraint is tried first, since a
        schema name like ``public`` can repeat across databases in one service.

        Passing ``database_name=None`` makes ``fqn.build`` resolve the level via search
        rather than by literal construction, which is what lets a MySQL table be found
        under ``default`` without hardcoding that name here.

        ``fully_qualified`` short-circuits all of that: a sink resolver sets it only when
        the connector config names a real database (``snowflake.database.name``), so the
        database slot is trustworthy even with no schema alongside it. Falling through to
        the shared rule there would slide that database into the schema slot and build an
        FQN that names a database as a schema, which matches nothing.
        """
        candidates = []
        if dataset_details.fully_qualified:
            candidates.append((dataset_details.database, dataset_details.schema))
            if dataset_details.schema:
                candidates.append((None, dataset_details.schema))
            return candidates
        if supports_database is not False and dataset_details.database and dataset_details.schema:
            candidates.append((dataset_details.database, dataset_details.schema))
        candidates.append((None, dataset_details.schema or dataset_details.database))
        return candidates

    def _lookup_table_in_service(
        self,
        dataset_details: KafkaConnectDatasetDetails,
        service_name: str,
        supports_database: bool | None,
    ) -> Table | None:
        """Resolve a table in one service, trying each FQN shape the service class allows."""
        for database_name, schema_name in self._table_fqn_candidates(dataset_details, supports_database):
            table_fqn = fqn.build(
                metadata=self.metadata,
                entity_type=Table,
                table_name=dataset_details.table,
                database_name=database_name,
                schema_name=schema_name,
                service_name=service_name,
            )
            if not table_fqn:
                continue
            dataset_entity = self.metadata.get_by_name(entity=Table, fqn=table_fqn)
            if dataset_entity:
                return dataset_entity
        return None

    def _get_table_by_exact_name(
        self,
        dataset_details: KafkaConnectDatasetDetails,
        service_names: list[str],
    ) -> Table | None:
        """
        Resolve a table the connector config names exactly, in the services bound to the connector.

        A search answers with its first hit, which is a same-named table in whichever service
        was indexed first, and nothing downstream can tell it from the right one. A table found
        by exact name in exactly one bound service is attributable. Found in none or in several,
        it is not, so it gets no edge and the reason is logged.
        """
        matches = []
        for service_name in service_names:
            table_fqn = fqn.build(
                metadata=self.metadata,
                entity_type=Table,
                service_name=service_name,
                database_name=dataset_details.database,
                schema_name=dataset_details.schema,
                table_name=dataset_details.table,
                skip_es_search=True,
            )
            table = self.metadata.get_by_name(entity=Table, fqn=table_fqn) if table_fqn else None
            if table:
                matches.append(table)
        if len(matches) == 1:
            return matches[0]

        name = ".".join(
            part for part in (dataset_details.database, dataset_details.schema, dataset_details.table) if part
        )
        if matches:
            logger.warning(
                "Table '%s' exists in more than one service bound to this connector (%s), so no lineage "
                "is written for it. Set lineageInformation.dbServiceNames on this pipeline service to "
                "the service the connector writes to.",
                name,
                ", ".join(model_str(table.fullyQualifiedName) for table in matches),
            )
        elif service_names:
            logger.warning(
                "Table '%s' was not found in the services bound to this connector (%s), so no lineage "
                "is written for it until it is ingested there.",
                name,
                ", ".join(service_names),
            )
        else:
            logger.warning(
                "Table '%s' has no service bound to this connector to be looked up in, so no lineage "
                "is written for it. Set lineageInformation.dbServiceNames on this pipeline service to "
                "the service holding it.",
                name,
            )
        return None

    def _get_table_entity(
        self,
        pipeline_details: KafkaConnectPipelineDetails,
        dataset_details: KafkaConnectDatasetDetails,
    ) -> Table | None:
        """
        Resolve the table a connector reads from or writes to.

        A connector whose resolver binds its tables to a service type is looked up by exact name
        in the services it binds, and nowhere else. Every other connector goes, in order of
        confidence, through the service matched from the connector config, then any configured
        dbServiceNames, then a cross-service search.
        """
        resolver = self._resolver_for(pipeline_details)
        if resolver.target_service_type:
            services = [
                service for service in self.database_services if service.serviceType == resolver.target_service_type
            ]
            bound = resolver.target_service_names(pipeline_details.config or {}, services, self.get_db_service_names())
            return self._get_table_by_exact_name(dataset_details, bound)

        # Priority 1: Use matched service from connector config
        result = self.get_service_from_connector_config(pipeline_details)
        if result.database_service_name:
            supports_database = self._service_supports_database(result.database_service_name)
            service_class = (
                "unidentified"
                if supports_database is None
                else ("multi-database" if supports_database else "single-database")
            )
            logger.info(
                f"Using matched database service '{result.database_service_name}' from connector config "
                f"({service_class} service)"
            )
            dataset_entity = self._lookup_table_in_service(
                dataset_details, result.database_service_name, supports_database
            )
            if dataset_entity:
                return dataset_entity

        # Priority 2: Use configured dbServiceNames
        for dbservicename in self.get_db_service_names() or ["*"]:
            dataset_entity = self._lookup_table_in_service(
                dataset_details, dbservicename, self._service_supports_database(dbservicename)
            )
            if dataset_entity:
                return dataset_entity

        # Priority 3: Fallback to search across all database services.
        # Schema first: it is the level Debezium reliably reports, whereas "database"
        # may be a topic.prefix that matches no FQN at all.
        if dataset_details.table:
            logger.info(f"No service match found - searching all database services for table {dataset_details.table}")
            quoted_table = fqn.quote_name(dataset_details.table)
            qualifiers = list(dict.fromkeys(q for q in (dataset_details.schema, dataset_details.database) if q))
            search_strings = [f"{fqn.quote_name(q)}.{quoted_table}" for q in qualifiers] or [quoted_table]
            for search_string in search_strings:
                found = self.metadata.search_in_any_service(
                    entity_type=Table,
                    fqn_search_string=search_string,
                )
                # Only returns a list when fetch_multiple_entities is set, which it is not here
                if isinstance(found, list):
                    found = found[0] if found else None
                dataset_entity = found
                if dataset_entity:
                    logger.debug(
                        f"Found table {dataset_details.table} via search in service "
                        f"{dataset_entity.service.name if dataset_entity.service else 'unknown'}"
                    )
                    return dataset_entity

        logger.warning(
            "Table '%s' not found in OpenMetadata (database=%s, schema=%s). "
            "Tried services: %s. "
            "If the table exists, set lineageInformation.dbServiceNames on this "
            "pipeline service to the database service holding it.",
            dataset_details.table,
            dataset_details.database,
            dataset_details.schema,
            self.get_db_service_names() or "none configured",
        )
        return None

    def get_dataset_entity(
        self,
        pipeline_details: KafkaConnectPipelineDetails,
        dataset_details: KafkaConnectDatasetDetails,
    ) -> Table | Container | None:
        """
        Get lineage dataset entity for a specific dataset configuration.
        """
        try:
            if dataset_details:
                if dataset_details.dataset_type == Table:
                    dataset_entity = self._get_table_entity(pipeline_details, dataset_details)
                    if dataset_entity:
                        return dataset_entity

                if dataset_details.dataset_type == Container:
                    storage_entity = self._get_container_by_name(
                        dataset_details.container_name, dataset_details.parent_container
                    )
                    if storage_entity:
                        return storage_entity

                    # A container derived from one topic is that topic's own path: a prefix search
                    # would land on a sibling topic sharing the prefix (orders -> orders_eu).
                    if dataset_details.source_topic:
                        return self._get_nearest_parent_container(dataset_details)

                    # Fallback: Try wildcard search for containers with topic name suffixes
                    # This handles cases where containers are ingested with topic names appended
                    # Example: StorageServiceName.BucketName.Directory/TopicName.extension
                    if storage_entity is None and dataset_details.container_name:
                        logger.debug(
                            f"Exact container match failed, trying prefix search for "
                            f"container '{dataset_details.container_name}*' "
                            f"under parent '{dataset_details.parent_container}'"
                        )

                        for storageservicename in self.get_storage_service_names() or [None]:
                            storage_entity = fqn.search_container_from_es(
                                metadata=self.metadata,
                                container_name=dataset_details.container_name + "*",
                                service_name=storageservicename,
                                parent_container=dataset_details.parent_container,
                            )

                            if storage_entity:
                                container_fqn = model_str(storage_entity.fullyQualifiedName)
                                logger.info(f"Found container via wildcard search: {container_fqn}")
                                return storage_entity

        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.error(f"Unable to get dataset entity {exc}")

        return None

    def _get_container_by_name(self, container_name: str | None, parent_container: str | None) -> Container | None:
        """
        Exact container lookup in each configured storage service, or in any when none is configured.

        The server quotes a bucket or path holding a dot (a dotted bucket, a dotted topic's path),
        and the Container FQN builder joins its parts unquoted, so both are quoted here.
        """
        for storageservicename in self.get_storage_service_names() or ["*"]:
            container_fqn = fqn.build(
                metadata=self.metadata,
                entity_type=Container,
                container_name=fqn.quote_name(container_name) if container_name else container_name,
                service_name=storageservicename,
                parent_container=fqn.quote_name(parent_container) if parent_container else None,
            )
            storage_entity = self.metadata.get_by_name(entity=Container, fqn=container_fqn) if container_fqn else None
            if storage_entity:
                return storage_entity
        return None

    def _get_nearest_parent_container(self, dataset_details: KafkaConnectDatasetDetails) -> Container | None:
        """
        A sink writes below its path, so a catalog that models only a directory above it still
        holds the data. Parents are matched by exact name, deepest first: a wildcard on a parent
        would also match the containers of sibling paths. See
        ADR:2026-12-09-kafkaconnect-topic-containers-resolve-by-exact-name.
        """
        parts = [part for part in (dataset_details.container_name or "").split("/") if part]
        for depth in range(len(parts) - 1, 0, -1):
            parent_path = "/".join(parts[:depth])
            storage_entity = self._get_container_by_name(parent_path, dataset_details.parent_container)
            if storage_entity:
                logger.info(
                    "Container '%s' not found, using its parent directory '%s': %s",
                    dataset_details.container_name,
                    parent_path,
                    model_str(storage_entity.fullyQualifiedName),
                )
                return storage_entity
        return None

    def _get_entity_column_fqn(self, entity: T, column_name: str) -> str | None:
        """
        Get column FQN for any supported entity type.
        Dispatch based on entity type.

        Args:
            entity: Table or Topic entity
            column_name: Column/field name

        Returns:
            Fully qualified column name or None
        """
        if isinstance(entity, Topic):
            return self._get_topic_field_fqn(entity, column_name)
        elif isinstance(entity, Table):  # noqa: RET505
            return get_column_fqn(table_entity=entity, column=column_name)
        else:
            logger.warning(f"Unsupported entity type for column FQN: {type(entity).__name__}")
            return None

    def _parse_cdc_schema_columns(self, schema_text: str) -> list[str]:
        """
        Parse Debezium CDC schema JSON to extract table column names.

        Looks for columns in 'after' or 'before' fields within the schema,
        handling nullable oneOf structures.

        Args:
            schema_text: Raw JSON schema string from topic

        Returns:
            List of column names, or empty list if parsing fails
        """
        try:
            import json

            schema_dict = json.loads(schema_text)

            # Look for 'after' or 'before' field in the schema
            for field_name in ["after", "before"]:
                if field_name not in schema_dict.get("properties", {}):
                    continue

                field_def = schema_dict["properties"][field_name]

                # Handle oneOf (nullable types)
                if "oneOf" not in field_def:
                    continue

                for option in field_def["oneOf"]:
                    if isinstance(option, dict) and option.get("type") == "object":
                        columns = list(option.get("properties", {}).keys())
                        logger.debug(f"Parsed {len(columns)} columns from CDC '{field_name}' field")
                        return columns

        except Exception as exc:
            logger.debug(f"Unable to parse CDC schema text: {exc}")

        return []

    def _extract_columns_from_entity(self, entity: T) -> list[str]:  # noqa: C901
        """
        Extract column/field names from Table or Topic entity.

        For Debezium CDC topics, extracts columns from the 'after' or 'before' field
        which contains the actual table structure, not the CDC envelope fields.

        Args:
            entity: Table or Topic entity

        Returns:
            List of column/field names
        """
        if isinstance(entity, Table):
            return [col.name.root for col in entity.columns or []]

        if hasattr(entity, "messageSchema") and entity.messageSchema:
            schema_fields = entity.messageSchema.schemaFields or []

            # Check if this is a Debezium CDC envelope structure
            # Can be either flat (top-level: op, before, after) or nested (Envelope -> op, before, after)
            field_names = {model_str(f.name) for f in schema_fields}
            is_debezium_cdc = CDC_ENVELOPE_FIELDS.issubset(field_names)

            # Fallback: Check schemaText for CDC structure if schemaFields doesn't indicate CDC
            if not is_debezium_cdc and entity.messageSchema.schemaText:
                try:
                    import json

                    schema_dict = json.loads(entity.messageSchema.schemaText)
                    schema_props = schema_dict.get("properties", {})
                    # Check if schemaText has CDC envelope fields
                    is_debezium_cdc = CDC_ENVELOPE_FIELDS.issubset(set(schema_props.keys()))
                except Exception:
                    pass

            logger.debug(
                f"Topic {model_str(entity.name) if hasattr(entity, 'name') else 'unknown'}: field_names={field_names}, is_debezium_cdc={is_debezium_cdc}"
            )

            # Check for nested Debezium CDC structure (single Envelope field with CDC children)
            if not is_debezium_cdc and len(schema_fields) == 1:
                envelope_field = schema_fields[0]
                if envelope_field.children:
                    envelope_child_names = {model_str(c.name) for c in envelope_field.children}
                    is_debezium_cdc = CDC_ENVELOPE_FIELDS.issubset(envelope_child_names)
                    if is_debezium_cdc:
                        logger.debug(f"Nested Debezium CDC envelope detected: {model_str(envelope_field.name)}")
                        schema_fields = envelope_field.children  # Use envelope children as schema fields

            if is_debezium_cdc:
                # For Debezium CDC, extract columns from the 'after' field (or 'before' as fallback)
                # The 'after' field contains the complete record structure after the change
                for field in schema_fields:
                    field_name_str = model_str(field.name)
                    # Prefer 'after' for source connectors (contains new/updated record state)
                    if field_name_str == "after" and field.children:
                        columns = [model_str(child.name) for child in field.children]
                        logger.debug(f"Debezium CDC: extracted {len(columns)} columns from 'after' field")
                        return columns

                # Fallback to 'before' if 'after' has no children
                for field in schema_fields:
                    field_name_str = model_str(field.name)
                    if field_name_str == "before" and field.children:
                        columns = [model_str(child.name) for child in field.children]
                        logger.debug(f"Debezium CDC: extracted {len(columns)} columns from 'before' field")
                        return columns

                # Final fallback: Parse schemaText if after/before don't have children
                if entity.messageSchema.schemaText:
                    columns = self._parse_cdc_schema_columns(entity.messageSchema.schemaText)
                    if columns:
                        logger.debug(f"Debezium CDC: extracted {len(columns)} columns from schemaText")
                        return columns

                logger.debug("Debezium CDC detected but unable to extract columns from after/before fields")
                return []

            # Non-CDC topic: extract all fields
            columns = []
            for field in schema_fields:
                if field.children:
                    columns.extend([model_str(child.name) for child in field.children])
                else:
                    columns.append(model_str(field.name))
            return columns

        return []

    def _get_topic_field_fqn(self, topic_entity: Topic, field_name: str) -> str | None:
        """
        Resolve a topic schema field, accepting either a bare field name or a dotted path.

        Avro and JSON-schema field names cannot contain dots, so a dotted name is a path to
        a nested field, not a field literally called "address.street". Resolving the whole
        path is the only way to keep same-named leaves in sibling records apart. Falling
        through to the shared by-name resolver on a miss costs nothing: it needs an exact
        full-string match, which a path cannot produce.
        """
        if "." in field_name and topic_entity.messageSchema:
            nested_field = self._resolve_schema_field_by_path(
                topic_entity.messageSchema.schemaFields, field_name.split(".")
            )
            if nested_field is not None and nested_field.fullyQualifiedName:
                return model_str(nested_field.fullyQualifiedName)

        return get_topic_field_fqn(topic_entity, field_name)

    @staticmethod
    def _resolve_schema_field_by_path(
        fields: list[FieldModel] | None,
        field_path: list[str],
    ) -> FieldModel | None:
        """
        Walk a field-name path through a topic schema and return the field it names.

        A path is required rather than a name because names are not unique: sibling records
        reuse leaf names freely (shipping.city and billing.city), and a nested leaf can share
        a name with a top-level field. Any by-name search over such a schema has to pick one
        and would silently hand it to every column that shares the name -- a wrong upstream
        edge, which is worse than no edge.

        Each segment is looked for among the current level's fields first and, failing that,
        among their children, because the Avro parser inserts a level named after the record
        *type* under every record-typed field (address -> Address -> street). Trying the
        direct level first keeps this correct for parsers that do not add that level.
        """
        current = list(fields or [])
        resolved = None

        for segment in field_path:
            resolved = next((field for field in current if model_str(field.name) == segment), None)
            if resolved is None:
                type_level_fields = [child for field in current for child in (field.children or [])]
                resolved = next((field for field in type_level_fields if model_str(field.name) == segment), None)
            if resolved is None:
                return None
            current = resolved.children or []

        return resolved

    def build_column_lineage(
        self,
        from_entity: T,
        to_entity: T,
        topic_entity: Topic,
        pipeline_details: KafkaConnectPipelineDetails,
        dataset_details: KafkaConnectDatasetDetails,
    ) -> list[ColumnLineage] | None:
        """
        Build column-level lineage between source table, topic, and target table.
        For source connectors: Table columns -> Topic schema fields
        For sink connectors: Topic schema fields -> Table columns
        """
        try:
            column_lineages = []

            # Get column mappings from connector config if available
            if dataset_details and dataset_details.column_mappings:
                # Use explicit column mappings from connector config
                for mapping in dataset_details.column_mappings:
                    if pipeline_details.conn_type == ConnectorType.SINK.value:
                        from_col = self._get_entity_column_fqn(topic_entity, mapping.source_column)
                        to_col = self._get_entity_column_fqn(to_entity, mapping.target_column)
                    else:
                        from_col = self._get_entity_column_fqn(from_entity, mapping.source_column)
                        to_col = self._get_entity_column_fqn(topic_entity, mapping.target_column)

                    if from_col and to_col:
                        column_lineages.append(
                            ColumnLineage(
                                fromColumns=[from_col],
                                toColumn=to_col,
                                function=None,
                            )
                        )
            else:
                # Infer 1:1 column mappings based on matching column names
                if pipeline_details.conn_type == ConnectorType.SINK.value:
                    source_entity = topic_entity
                    target_entity = to_entity
                else:
                    source_entity = from_entity
                    target_entity = topic_entity

                # Extract columns from both entities
                source_columns = self._extract_columns_from_entity(source_entity)
                target_columns = self._extract_columns_from_entity(target_entity)

                logger.debug(
                    f"Column matching for {pipeline_details.name}: "
                    f"source={len(source_columns)} cols from {source_entity.__class__.__name__}, "
                    f"target={len(target_columns)} cols from {target_entity.__class__.__name__}"
                )
                logger.debug(f"Source columns: {source_columns[:5]}")  # First 5
                logger.debug(f"Target columns: {target_columns}")

                # Create lookup dictionary for O(n) performance instead of O(n²)
                target_cols_map = {str(col).lower(): col for col in target_columns}

                # Match columns by name (case-insensitive)
                for source_col_name in source_columns:
                    source_key = str(source_col_name).lower()
                    if source_key in target_cols_map:
                        target_col_name = target_cols_map[source_key]
                        logger.debug(f"Matched column: {source_col_name} -> {target_col_name}")
                        try:
                            # Get fully qualified names for source and target columns
                            from_col = self._get_entity_column_fqn(source_entity, source_col_name)
                            to_col = self._get_entity_column_fqn(target_entity, target_col_name)

                            logger.debug(f"FQNs: from_col={from_col}, to_col={to_col}")

                            if from_col and to_col:
                                column_lineages.append(
                                    ColumnLineage(
                                        fromColumns=[from_col],
                                        toColumn=to_col,
                                        function=None,
                                    )
                                )
                                logger.debug(f"Added column lineage: {from_col} -> {to_col}")
                        except (KeyError, AttributeError) as exc:
                            logger.debug(
                                f"Error creating column lineage for {source_col_name} -> {target_col_name}: {exc}"
                            )

            if column_lineages:
                logger.debug(f"Created {len(column_lineages)} column lineages for {pipeline_details.name}")
            return column_lineages if column_lineages else None  # noqa: TRY300

        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.error(f"Unable to build column lineage: {exc}")

        return None

    def _search_topics_by_prefix(
        self,
        database_server_name: str,
        messaging_service_name: str | None = None,
    ) -> list[KafkaConnectTopics]:
        """
        Search for topics in the messaging service that match the database.server.name prefix.

        This is a fallback when table.include.list is not configured in the connector.
        It relies on topics being already ingested in the messaging service.

        Args:
            database_server_name: The database.server.name prefix to search for
            messaging_service_name: Optional messaging service name to narrow search

        Returns:
            List of KafkaConnectTopics that match the prefix
        """
        topics_found = []

        try:
            if not database_server_name:
                return topics_found

            logger.info(f"Searching messaging service for topics with prefix: {database_server_name}")

            # Search for topics matching the prefix
            # Use wildcard pattern: <service>."<prefix>.*"
            search_pattern = f"{database_server_name}.*"

            if messaging_service_name:
                # Search in specific messaging service
                search_fqn = f"{fqn.quote_name(messaging_service_name)}.{fqn.quote_name(search_pattern)}"
                logger.debug(f"Searching for topics with FQN pattern: {search_fqn}")

                # Get all topics from the messaging service (with caching)

                if messaging_service_name not in self._topics_cache:
                    topics = list(
                        self.metadata.list_all_entities(
                            entity=Topic,
                            params={"service": messaging_service_name},
                        )
                    )
                    self._topics_cache[messaging_service_name] = topics
                    logger.debug(f"Cached {len(topics)} topics for messaging service: {messaging_service_name}")
                else:
                    topics = self._topics_cache[messaging_service_name]
                    logger.debug(f"Using cached topics for messaging service: {messaging_service_name}")

                # Filter topics that start with the database_server_name prefix
                for topic in topics:
                    topic_name = model_str(topic.name)
                    if topic_name.startswith(database_server_name + "."):
                        # Build full FQN for this topic
                        topic_fqn = model_str(topic.fullyQualifiedName)
                        topics_found.append(KafkaConnectTopics(name=topic_name, fqn=topic_fqn))
                        logger.debug(f"Found matching topic: {topic_name} (FQN: {topic_fqn})")

            if topics_found:
                logger.info(
                    f"Found {len(topics_found)} topics matching prefix '{database_server_name}' in messaging service"
                )
            else:
                logger.warning(
                    f"No topics found matching prefix '{database_server_name}'. "
                    f"Ensure the messaging service has ingested topics before running Kafka Connect ingestion."
                )

        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.error(f"Unable to search topics by prefix: {exc}")

        return topics_found

    def _search_topics_by_regex(
        self,
        topics_regex: str,
        messaging_service_name: str | None = None,
    ) -> list[KafkaConnectTopics]:
        """
        Search for topics matching a regex pattern.
        Used for S3 sink connectors with topics.regex config.
        """
        return self._search_topics_by_patterns([topics_regex], messaging_service_name)

    def _search_topics_by_patterns(
        self,
        topic_patterns: list[str],
        messaging_service_name: str | None = None,
    ) -> list[KafkaConnectTopics]:
        """Expand connector topic selectors to concrete OpenMetadata topics."""
        if not messaging_service_name:
            logger.warning("Cannot search topics by pattern without messaging service name")
            return []

        patterns = []
        for topic_pattern in topic_patterns:
            try:
                patterns.append((topic_pattern, re.compile(topic_pattern)))
            except re.error as exc:
                logger.warning("Invalid topic pattern '%s': %s", topic_pattern, exc)
        if not patterns:
            return []

        try:
            topics_found = []
            found_names = set()
            for topic in self._get_service_topics(messaging_service_name):
                topic_name = model_str(topic.name)
                if topic_name in found_names or not any(pattern.fullmatch(topic_name) for _, pattern in patterns):
                    continue
                found_names.add(topic_name)
                topics_found.append(
                    KafkaConnectTopics(
                        name=topic_name,
                        fqn=model_str(topic.fullyQualifiedName),
                    )
                )
                logger.debug("Topic selector matched topic: %s", topic_name)
        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.error("Unable to search topics by pattern: %s", exc)
            return []
        else:
            if topics_found:
                logger.info("Found %s topics matching configured topic selectors", len(topics_found))
            else:
                logger.warning("No topics found matching configured topic selectors: %s", topic_patterns)
            return topics_found

    def _resolver_for(self, pipeline_details: KafkaConnectPipelineDetails) -> SinkDatasetResolver:
        """Pick the dataset resolver matching this connector's class."""
        config = pipeline_details.config or {}
        return get_resolver(config.get("connector.class", ""))

    def _match_topic_to_dataset(
        self,
        dataset_details: KafkaConnectDatasetDetails,
        topic_entities_map: dict,
        pipeline_details: KafkaConnectPipelineDetails,
        database_server_name: str | None = None,
        sink_resolver: SinkDatasetResolver | None = None,
    ) -> Topic | None:
        """
        Match a dataset to its corresponding topic entity.

        For CDC sources: Match by parsing topic names (format: {server}.{schema}.{table})
        For sinks: Match via the connector's registered dataset resolver
        """
        matched_topic = None

        if pipeline_details.conn_type == ConnectorType.SINK.value:
            resolver = sink_resolver or self._resolver_for(pipeline_details)
            return resolver.match_topic(dataset_details, topic_entities_map, pipeline_details.config or {})

        # For CDC Source connectors: match by parsing topic names
        if pipeline_details.conn_type == ConnectorType.SOURCE.value and database_server_name:
            expected_topic = self._expected_source_topic_name(dataset_details, database_server_name, pipeline_details)
            for topic_name, topic_entity in topic_entities_map.items():
                if self._source_topic_matches(str(topic_name), expected_topic, dataset_details, database_server_name):
                    logger.info(f"Matched CDC dataset table '{dataset_details.table}' to topic '{topic_name}'")
                    matched_topic = topic_entity
                    break
            else:
                logger.warning(f"No matching CDC topic found for dataset table '{dataset_details.table}'")

        return matched_topic

    def _expected_source_topic_name(
        self,
        dataset_details: KafkaConnectDatasetDetails,
        database_server_name: str,
        pipeline_details: KafkaConnectPipelineDetails,
    ) -> str | None:
        """
        Build the post-transform topic name a CDC source table is expected to
        produce, so a RegexRouter-renamed topic can be matched by going forward
        (table -> topic) instead of reverse-parsing the topic name.
        """
        expected = None
        if dataset_details.table:
            table_part = dataset_details.table
            if dataset_details.schema:
                table_part = f"{dataset_details.schema}.{dataset_details.table}"
            constructed = f"{database_server_name}.{table_part}"
            expected = apply_topic_routing_transforms(constructed, getattr(pipeline_details, "config", None) or {})
        return expected

    def _source_topic_matches(
        self,
        topic_name: str,
        expected_topic: str | None,
        dataset_details: KafkaConnectDatasetDetails,
        database_server_name: str,
    ) -> bool:
        """Match a CDC topic to a dataset by forward transform, falling back to reverse name parsing."""
        matches = expected_topic is not None and topic_name == expected_topic
        if not matches:
            topic_info = parse_cdc_topic_name(topic_name, database_server_name)
            table_matches = topic_info.get("table") == dataset_details.table
            schema_matches = not dataset_details.schema or topic_info.get("database") == dataset_details.schema
            matches = table_matches and schema_matches
        return matches

    def _parse_cdc_topics_from_config(
        self, pipeline_details: KafkaConnectPipelineDetails, database_server_name: str
    ) -> list[KafkaConnectTopics]:
        """
        Parse CDC topic names from connector config using table.include.list.

        For CDC connectors, topics follow pattern: {database.server.name}.{schema}.{table}
        Extracts table list from config and constructs expected topic names.

        Args:
            pipeline_details: Kafka Connect pipeline details with config
            database_server_name: The database.server.name from connector config

        Returns:
            List of KafkaConnectTopics with topic names
        """
        topics_found = []

        try:
            if not pipeline_details.config:
                return topics_found

            # Get table include list from connector config
            table_include_list = None
            for key in ["table.include.list", "table.whitelist"]:
                if pipeline_details.config.get(key):
                    table_include_list = pipeline_details.config.get(key)
                    logger.debug(f"Found table list from config key '{key}': {table_include_list}")
                    break

            if not table_include_list:
                logger.warning(
                    f"⚠️  CDC connector '{pipeline_details.name}' is missing table.include.list or table.whitelist.\n"
                    f"   Without this configuration, lineage cannot be created automatically.\n"
                    f'   Add to connector config: "table.include.list": "schema1.table1,schema2.table2"\n'
                )
                return topics_found

            # Parse table list (format: "schema1.table1,schema2.table2")
            for table_entry in table_include_list.split(","):
                table_entry = table_entry.strip()  # noqa: PLW2901
                if not table_entry:
                    continue

                # Construct CDC topic name: {database.server.name}.{schema}.{table}
                # table_entry is already "schema.table" format
                topic_name = f"{database_server_name}.{table_entry}"

                # Apply topic-routing SMTs (e.g. RegexRouter) so the name matches
                # the real post-transform topic in OpenMetadata.
                topic_name = apply_topic_routing_transforms(topic_name, pipeline_details.config)

                topics_found.append(KafkaConnectTopics(name=topic_name))
                logger.debug(f"Parsed CDC topic from config: {topic_name}")

            logger.info(f"Parsed {len(topics_found)} CDC topics from table.include.list")

        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.warning(f"Unable to parse CDC topics from connector config: {exc}")

        return topics_found

    def _resolve_source_topics(
        self,
        pipeline_details: KafkaConnectPipelineDetails,
        database_server_name: str,
        effective_messaging_service: str | None,
    ) -> list[KafkaConnectTopics]:
        """
        Resolve topics for a source connector from configuration alone.

        Only names that configuration determines are produced here. An outbox EventRouter
        whose ``route.topic.replacement`` still carries a ``${...}`` token picks its
        destination from a row value, so no name is derivable and the connector resolves
        nothing rather than guessing.

        Two guesses were removed because neither can attribute a topic to a table:

        - A wildcard built from ``route.topic.replacement`` describes a superset. Two
          connectors routing into one namespace reduce to the same pattern while owning
          disjoint topics, so generating from it gave each of them the other's edges.
        - The ``topic.prefix`` namespace scan assumes a topic name still encodes its
          source table, which holds only while no router rewrites it. Reached by an
          EventRouter connector it linked the outbox table to whichever internal topics
          shared the prefix.

        The runtime's own active-topic list (KIP-558) is the only source that knows a
        row-derived routed name, and it is consulted before this method is ever called.
        """
        if self._has_outbox_event_router(pipeline_details.config):
            static_topic = self._static_outbox_topic(pipeline_details.config or {})
            if static_topic:
                logger.info("Outbox EventRouter routes every event to '%s'", static_topic)
                return [KafkaConnectTopics(name=static_topic)]

            logger.warning(
                "Outbox EventRouter topics could not be resolved for '%s'. "
                "Its route.topic.replacement resolves per row, so the destination is not derivable "
                "from the connector config and no lineage is emitted. Enable topic.tracking.enable "
                "on the Connect workers so the runtime can report the connector's real topics. "
                "Confluent Cloud does not expose that endpoint for managed connectors.",
                pipeline_details.name,
            )
            return []

        topics_to_process = self._parse_cdc_topics_from_config(
            pipeline_details=pipeline_details,
            database_server_name=database_server_name,
        )

        if not topics_to_process and effective_messaging_service:
            logger.info(
                f"Falling back to searching topics by prefix in messaging service '{effective_messaging_service}'"
            )
            topics_to_process = self._search_topics_by_prefix(
                database_server_name=database_server_name,
                messaging_service_name=effective_messaging_service,
            )

        return topics_to_process

    def _static_outbox_topic(self, connector_config: dict) -> str | None:
        """
        The destination of an outbox EventRouter whose ``route.topic.replacement`` holds
        no ``${...}`` token.

        Such a replacement names one fixed topic for every routed event, which makes it
        as deterministic as any other config-declared name. Only a replacement that still
        interpolates a row value is unresolvable. Any RegexRouter later in the chain is
        applied so the name matches the topic that is actually published.

        Returns None when the key is absent: an absent replacement means the routed name
        is unknown, and synthesising Debezium's default would invent a claim.
        """
        transform = self._event_router_transform(connector_config)
        replacement = connector_config.get(f"transforms.{transform}.route.topic.replacement") if transform else None
        if not replacement or "${" in replacement:
            return None
        return apply_topic_routing_transforms(replacement, connector_config)

    def _has_outbox_event_router(self, connector_config: dict | None) -> bool:
        """Return True if the connector uses a Debezium outbox EventRouter SMT."""
        has_event_router = False
        if connector_config:
            transforms = connector_config.get("transforms", "")
            for transform in [name.strip() for name in transforms.split(",") if name.strip()]:
                transform_type = connector_config.get(f"transforms.{transform}.type", "")
                if "EventRouter" in transform_type:
                    has_event_router = True
                    break
        return has_event_router

    def _event_router_transform(self, connector_config: dict) -> str | None:
        """Return the name of the connector's Debezium outbox EventRouter transform, if any."""
        transform_name = None
        transforms = [name.strip() for name in connector_config.get("transforms", "").split(",") if name.strip()]
        for transform in transforms:
            if "EventRouter" in connector_config.get(f"transforms.{transform}.type", ""):
                transform_name = transform
                break
        return transform_name

    def _get_service_topics(self, messaging_service_name: str) -> list[Topic]:
        """Return all topics for a messaging service, caching per service name."""
        if messaging_service_name not in self._topics_cache:
            self._topics_cache[messaging_service_name] = list(
                self.metadata.list_all_entities(
                    entity=Topic,
                    params={"service": messaging_service_name},
                )
            )
            logger.debug(
                f"Cached {len(self._topics_cache[messaging_service_name])} topics "
                f"for messaging service: {messaging_service_name}"
            )
        return self._topics_cache[messaging_service_name]

    def _is_outbox_fanout(self, pipeline_details, dataset_entity, topic_entities_map, single_dataset: bool) -> bool:
        """
        Return True when an outbox EventRouter connector should fan the source
        table out to every resolved topic.

        Routed topics carry no table attribution. A single-table connector is
        unambiguously the outbox; with several captured tables we only fan out the
        one identifiable as the outbox table by its EventRouter columns, so
        unrelated tables don't get speculative lineage.

        The map holds ``{name: None}`` for a topic that could not be resolved in
        OpenMetadata, so it must be tested for resolved *values*: a dict of all-None
        is still truthy, and treating it as a fan-out silently swallowed the connector
        instead of reporting it as a failure.
        """
        return (
            self._has_outbox_event_router(pipeline_details.config)
            and dataset_entity is not None
            and any(topic_entities_map.values())
            and (single_dataset or self._dataset_is_outbox_table(dataset_entity, pipeline_details.config))
        )

    def _outbox_event_columns(self, connector_config: dict, transform: str) -> set:
        """Return the source columns the EventRouter reads: routing field, id, key and payload."""
        prefix = f"transforms.{transform}"
        return {
            connector_config.get(f"{prefix}.route.by.field", "aggregatetype"),
            connector_config.get(f"{prefix}.table.field.event.id", "id"),
            connector_config.get(f"{prefix}.table.field.event.key", "aggregateid"),
            connector_config.get(f"{prefix}.table.field.event.payload", "payload"),
        }

    def _dataset_is_outbox_table(self, dataset_entity, connector_config: dict) -> bool:
        """
        Return True if the dataset is the outbox table.

        Identified by carrying the full set of columns the EventRouter reads
        (routing field, id, key, payload). A normal captured table would not have
        aggregatetype, aggregateid and payload together, so this avoids fanning a
        non-outbox table out to the routed topics on a single column-name match.
        """
        transform = self._event_router_transform(connector_config)
        is_outbox = False
        if transform:
            required = {name.lower() for name in self._outbox_event_columns(connector_config, transform)}
            columns = {model_str(column.name).lower() for column in (getattr(dataset_entity, "columns", None) or [])}
            is_outbox = required.issubset(columns)
        return is_outbox

    def _iter_outbox_lineage(
        self,
        dataset_entity,
        topic_entities_map: dict,
        pipeline_entity,
        pipeline_details: KafkaConnectPipelineDetails,
        dataset_details: KafkaConnectDatasetDetails,
    ) -> Iterable[Either[AddLineageRequest]]:
        """Yield table -> topic lineage for every topic an outbox connector routes to."""
        for topic_name, topic_entity in topic_entities_map.items():
            if topic_entity is not None:
                column_lineage = self._safe_build_column_lineage(
                    dataset_entity, topic_entity, pipeline_details, dataset_details
                )
                self.lineage_results.append(
                    {
                        "connector": pipeline_details.name,
                        "table_fqn": model_str(dataset_entity.fullyQualifiedName),
                        "topic_fqn": model_str(topic_entity.fullyQualifiedName),
                        "status": "SUCCESS",
                        "reason": "Table → Topic (outbox EventRouter)",
                    }
                )
                logger.info(f"Created outbox lineage: {model_str(dataset_entity.fullyQualifiedName)} → {topic_name}")
                yield Either(  # pyright: ignore[reportCallIssue]
                    right=self._build_lineage_request(dataset_entity, topic_entity, pipeline_entity, column_lineage)
                )

    def _safe_build_column_lineage(self, from_entity, topic_entity, pipeline_details, dataset_details):
        """Build column-level lineage without failing entity-level lineage."""
        column_lineage = None
        try:
            column_lineage = self.build_column_lineage(
                from_entity=from_entity,
                to_entity=topic_entity,
                topic_entity=topic_entity,
                pipeline_details=pipeline_details,
                dataset_details=dataset_details,
            )
        except Exception as exc:
            logger.warning(f"Failed to build column-level lineage for {pipeline_details.name}: {exc}")
            logger.debug(traceback.format_exc())
        return column_lineage

    def _build_lineage_request(self, from_entity, to_entity, pipeline_entity, column_lineage) -> AddLineageRequest:
        """Construct an AddLineageRequest edge between two data assets."""
        lineage_details = LineageDetails(  # pyright: ignore[reportCallIssue]
            pipeline=EntityReference(id=pipeline_entity.id.root, type="pipeline"),  # pyright: ignore[reportCallIssue]
            source=LineageSource.PipelineLineage,
            columnsLineage=column_lineage,
        )
        return AddLineageRequest(
            edge=EntitiesEdge(
                fromEntity=EntityReference(  # pyright: ignore[reportCallIssue]
                    id=from_entity.id,
                    type=ENTITY_REFERENCE_TYPE_MAP[type(from_entity).__name__],
                ),
                toEntity=EntityReference(  # pyright: ignore[reportCallIssue]
                    id=to_entity.id,
                    type=ENTITY_REFERENCE_TYPE_MAP[type(to_entity).__name__],
                ),
                lineageDetails=lineage_details,
            )
        )

    def yield_pipeline_lineage_details(  # noqa: C901
        self, pipeline_details: KafkaConnectPipelineDetails
    ) -> Iterable[Either[AddLineageRequest]]:
        """
        Get lineage between pipeline and data sources
        """
        try:
            # Resolve messaging service
            effective_messaging_service = self._resolve_messaging_service(pipeline_details)

            pipeline_fqn = fqn.build(
                metadata=self.metadata,
                entity_type=Pipeline,
                service_name=self.context.get().pipeline_service,
                pipeline_name=self.context.get().pipeline,
            )

            pipeline_entity = self.metadata.get_by_name(entity=Pipeline, fqn=pipeline_fqn)

            # Get database.server.name or topic.prefix for CDC topic parsing
            # These are ONLY set by Debezium CDC connectors
            database_server_name = None
            if pipeline_details.config:
                database_server_name = pipeline_details.config.get(
                    "database.server.name"
                ) or pipeline_details.config.get("topic.prefix")

            # Detect if this is a storage sink connector
            is_storage_sink = False
            if pipeline_details.config:
                connector_class = pipeline_details.config.get("connector.class", "")
                class_name = connector_class.split(".")[-1]

                is_storage_sink = class_name in STORAGE_SINK_CONNECTOR_CLASSES or any(
                    pattern in class_name for pattern in ["S3Sink", "GcsSink", "AzureBlobSink"]
                )
                if is_storage_sink:
                    logger.info(f"Detected storage sink connector: {class_name}")

            sink_resolver = None
            if pipeline_details.conn_type == ConnectorType.SINK.value:
                sink_resolver = self._resolver_for(pipeline_details)

            # Parse and resolve topics
            topic_result = self._parse_and_resolve_topics(
                pipeline_details=pipeline_details,
                database_server_name=database_server_name,
                effective_messaging_service=effective_messaging_service,
                is_storage_sink=is_storage_sink,
                sink_resolver=sink_resolver,
            )
            topic_entities_map = topic_result.topic_entity_map

            datasets_to_process = []
            if pipeline_details.config:
                resolver = sink_resolver or self._resolver_for(pipeline_details)
                datasets_to_process = resolver.resolve_datasets(pipeline_details.config, topic_result.topics)
                if datasets_to_process:
                    logger.info("Resolved %s dataset(s) from connector config", len(datasets_to_process))

            # Fallback to datasets field if available (for backward compatibility)
            if not datasets_to_process and pipeline_details.datasets:
                datasets_to_process = pipeline_details.datasets
                logger.debug("Using datasets from pipeline_details.datasets field")

            # Now process each dataset and create lineage with matching topics
            for dataset_details in datasets_to_process:
                logger.info(
                    f"Processing dataset: table={dataset_details.table}, "
                    f"database={dataset_details.database}, schema={dataset_details.schema}, "
                    f"container={dataset_details.container_name}, parent_container={dataset_details.parent_container}"
                )

                # Find the dataset entity in OpenMetadata
                current_dataset_entity = self.get_dataset_entity(
                    pipeline_details=pipeline_details, dataset_details=dataset_details
                )

                if current_dataset_entity:
                    logger.info(
                        f"Found dataset entity from config: {model_str(current_dataset_entity.fullyQualifiedName)}"
                    )

                # Check if this is a container dataset (storage sink)
                is_container_dataset = (
                    dataset_details.container_name is not None or dataset_details.parent_container is not None
                )

                if is_container_dataset:
                    # Storage sink: a dataset resolved from one topic (source_topic) takes that
                    # topic alone; any other container takes every topic of the connector.
                    logger.info(
                        f"Detected storage sink container dataset: container={dataset_details.container_name}, "
                        f"parent={dataset_details.parent_container}"
                    )

                    if current_dataset_entity is None:
                        logger.warning(
                            f"Container entity not found for dataset: {dataset_details.container_name or dataset_details.parent_container}"
                        )
                        self.lineage_results.append(
                            {
                                "connector": pipeline_details.name,
                                "table_fqn": f"NOT FOUND (container: {dataset_details.container_name or dataset_details.parent_container})",
                                "topic_fqn": f"{len(topic_entities_map)} topics available",
                                "status": "FAILED",
                                "reason": "Missing container",
                            }
                        )
                        continue

                    # Check if we have any topics to process
                    if not topic_entities_map:
                        logger.warning(f"No topics found for storage sink connector: {pipeline_details.name}")
                        self.lineage_results.append(
                            {
                                "connector": pipeline_details.name,
                                "table_fqn": model_str(current_dataset_entity.fullyQualifiedName),
                                "topic_fqn": "NO TOPICS FOUND",
                                "status": "FAILED",
                                "reason": "No topics configured or discovered",
                            }
                        )
                        continue

                    topics_processed = 0
                    for topic_name, topic_entity in topic_entities_map.items():
                        if dataset_details.source_topic and topic_name != dataset_details.source_topic:
                            continue
                        if topic_entity is None:
                            logger.debug(f"Skipping topic {topic_name} - entity not found in OpenMetadata")
                            continue

                        # Create lineage: topic → container
                        logger.info(
                            f"Creating storage sink lineage: {model_str(topic_entity.fullyQualifiedName)} "
                            f"→ {model_str(current_dataset_entity.fullyQualifiedName)}"
                        )

                        # Build column-level lineage (best effort - don't fail entity-level lineage)
                        column_lineage = None
                        try:
                            column_lineage = self.build_column_lineage(
                                from_entity=topic_entity,
                                to_entity=current_dataset_entity,
                                topic_entity=topic_entity,
                                pipeline_details=pipeline_details,
                                dataset_details=dataset_details,
                            )
                        except Exception as exc:
                            logger.warning(
                                f"Failed to build column-level lineage for {pipeline_details.name} "
                                f"(topic: {topic_name}): {exc}. Entity-level lineage will still be created."
                            )
                            logger.debug(traceback.format_exc())

                        lineage_details = LineageDetails(
                            pipeline=EntityReference(id=pipeline_entity.id.root, type="pipeline"),
                            source=LineageSource.PipelineLineage,
                            columnsLineage=column_lineage,
                        )

                        lineage_request = AddLineageRequest(
                            edge=EntitiesEdge(
                                fromEntity=EntityReference(
                                    id=topic_entity.id,
                                    type=ENTITY_REFERENCE_TYPE_MAP[type(topic_entity).__name__],
                                ),
                                toEntity=EntityReference(
                                    id=current_dataset_entity.id,
                                    type=ENTITY_REFERENCE_TYPE_MAP[type(current_dataset_entity).__name__],
                                ),
                                lineageDetails=lineage_details,
                            )
                        )

                        self.lineage_results.append(
                            {
                                "connector": pipeline_details.name,
                                "table_fqn": model_str(current_dataset_entity.fullyQualifiedName),
                                "topic_fqn": model_str(topic_entity.fullyQualifiedName),
                                "status": "SUCCESS",
                                "reason": "Topic → Container (storage sink)",
                            }
                        )

                        topics_processed += 1
                        yield Either(right=lineage_request)

                    logger.info(
                        f"✓ Created {topics_processed} lineage edges for storage sink: "
                        f"{topics_processed} topics → 1 container"
                    )
                    continue

                # Outbox EventRouter: one source table fans out to many routed
                # topics, so link the table to every pattern-resolved topic.
                if self._is_outbox_fanout(
                    pipeline_details, current_dataset_entity, topic_entities_map, len(datasets_to_process) == 1
                ):
                    yield from self._iter_outbox_lineage(
                        dataset_entity=current_dataset_entity,
                        topic_entities_map=topic_entities_map,
                        pipeline_entity=pipeline_entity,
                        pipeline_details=pipeline_details,
                        dataset_details=dataset_details,
                    )
                    continue

                # Table dataset: Match topic 1:1
                matched_topic_entity = self._match_topic_to_dataset(
                    dataset_details=dataset_details,
                    topic_entities_map=topic_entities_map,
                    pipeline_details=pipeline_details,
                    database_server_name=database_server_name,
                    sink_resolver=sink_resolver,
                )

                # Only the resolver knows whether the connector renames fields on the way in
                # (a Flatten SMT, for one), and it needs the matched topic's schema to say so.
                # Skipping a missing topic is housekeeping, not crash avoidance -- the resolver
                # tolerates None and answers []; there is just nothing to describe, and the
                # edge is about to be skipped anyway. The column_mappings half does carry
                # weight: without it the resolver would overwrite mappings that arrived with
                # the dataset from the connector config.
                if matched_topic_entity is not None and not dataset_details.column_mappings:
                    resolver = sink_resolver or self._resolver_for(pipeline_details)
                    dataset_details.column_mappings = resolver.column_mappings(
                        pipeline_details.config or {}, matched_topic_entity
                    )

                # Lineage must always be between data assets (Table/Container ↔ Topic)
                if current_dataset_entity is None or matched_topic_entity is None:
                    # Get table FQN for tracking
                    if current_dataset_entity:
                        table_fqn_str = model_str(current_dataset_entity.fullyQualifiedName)
                    else:
                        # Table not found - construct debug message with search details
                        table_fqn_str = "NOT FOUND"

                        # Get matched database service name and hostname
                        result = self.get_service_from_connector_config(pipeline_details)

                        # Extract hostname from connector config
                        db_hostname_for_debug = "NOT SET"
                        if pipeline_details.config:
                            db_hostname_for_debug = (
                                pipeline_details.config.get("database.hostname")
                                or pipeline_details.config.get("database.server")
                                or pipeline_details.config.get("connection.host")
                                or "NOT SET"
                            )

                        # Build debug message with what we searched for
                        if dataset_details.table:
                            if result.database_service_name:
                                table_fqn_str = f"NOT FOUND (service: {result.database_service_name}, searched for table: {dataset_details.table})"
                            else:
                                table_fqn_str = f"NOT FOUND (searched for table: {dataset_details.table}, hostname: {db_hostname_for_debug}, no service matched)"
                        else:
                            table_fqn_str = f"NOT FOUND (hostname: {db_hostname_for_debug}, no table configured)"

                    # Get topic FQN for tracking (show expected FQN even if not found)
                    if matched_topic_entity:
                        # Topic exists - use actual FQN
                        topic_fqn_str = model_str(matched_topic_entity.fullyQualifiedName)
                    else:  # noqa: PLR5501
                        # Topic not found - show which table we were trying to match
                        if dataset_details.table:
                            topic_fqn_str = f"NOT FOUND (looking for topic matching table: {dataset_details.table})"
                        else:
                            topic_fqn_str = "NOT FOUND"

                    # Track failure reason
                    if current_dataset_entity is None and matched_topic_entity is None:
                        failure_reason = "Missing both table and topic"
                    elif current_dataset_entity is None:
                        failure_reason = "Missing table"
                    else:
                        failure_reason = "Missing topic"

                    self.lineage_results.append(
                        {
                            "connector": pipeline_details.name,
                            "table_fqn": table_fqn_str,
                            "topic_fqn": topic_fqn_str,
                            "status": "FAILED",
                            "reason": failure_reason,
                        }
                    )
                    logger.warning("=" * 80)
                    logger.warning(f"⚠️  SKIPPING LINEAGE for connector: {pipeline_details.name}")
                    logger.warning("=" * 80)

                    # Log details about what was missing
                    logger.warning(
                        f"   • Connector: {pipeline_details.name}\n"
                        f"   • Connector type: {pipeline_details.conn_type}\n"
                        f"   • Dataset: table={dataset_details.table}, schema={dataset_details.schema}, database={dataset_details.database}\n"
                        f"   • Reason: {failure_reason}\n"
                        f"   • Messaging service: {effective_messaging_service or 'NOT CONFIGURED'}"
                    )
                    logger.warning("=" * 80)
                    continue

                # We have both dataset and topic - create lineage between them
                dataset_type_name = type(current_dataset_entity).__name__
                logger.info(f"✓ Found both {dataset_type_name} and topic entities for lineage")

                # Determine lineage direction based on connector type
                if pipeline_details.conn_type == ConnectorType.SINK.value:
                    # SINK: topic → table/container
                    from_entity, to_entity = (
                        matched_topic_entity,
                        current_dataset_entity,
                    )
                    lineage_type = "STORAGE SINK" if is_storage_sink else "SINK"
                    logger.info(
                        "Creating %s lineage: %s → %s",
                        lineage_type,
                        model_str(matched_topic_entity.fullyQualifiedName),
                        model_str(current_dataset_entity.fullyQualifiedName),
                    )
                else:
                    # SOURCE: table → topic
                    from_entity, to_entity = (
                        current_dataset_entity,
                        matched_topic_entity,
                    )
                    logger.info(
                        "Creating SOURCE lineage: %s → %s",
                        model_str(current_dataset_entity.fullyQualifiedName),
                        model_str(matched_topic_entity.fullyQualifiedName),
                    )

                # Build column-level lineage (best effort - don't fail entity-level lineage)
                column_lineage = None
                try:
                    column_lineage = self.build_column_lineage(
                        from_entity=from_entity,
                        to_entity=to_entity,
                        topic_entity=matched_topic_entity,
                        pipeline_details=pipeline_details,
                        dataset_details=dataset_details,
                    )
                except Exception as exc:
                    logger.warning(
                        f"Failed to build column-level lineage for {pipeline_details.name}: {exc}. "
                        "Entity-level lineage will still be created."
                    )
                    logger.debug(traceback.format_exc())

                # Log entity details before creating lineage request
                from_entity_type = type(from_entity).__name__
                to_entity_type = type(to_entity).__name__
                from_entity_id = model_str(from_entity.id)
                to_entity_id = model_str(to_entity.id)
                from_entity_fqn = model_str(from_entity.fullyQualifiedName)
                to_entity_fqn = model_str(to_entity.fullyQualifiedName)

                logger.info(
                    f"Creating lineage edge:\n"
                    f"  FROM: {from_entity_type} | ID={from_entity_id} | FQN={from_entity_fqn}\n"
                    f"  TO:   {to_entity_type} | ID={to_entity_id} | FQN={to_entity_fqn}"
                )

                lineage_details = LineageDetails(
                    pipeline=EntityReference(id=pipeline_entity.id.root, type="pipeline"),
                    source=LineageSource.PipelineLineage,
                    columnsLineage=column_lineage,
                )

                lineage_request = AddLineageRequest(
                    edge=EntitiesEdge(
                        fromEntity=EntityReference(
                            id=from_entity.id,
                            type=ENTITY_REFERENCE_TYPE_MAP[type(from_entity).__name__],
                        ),
                        toEntity=EntityReference(
                            id=to_entity.id,
                            type=ENTITY_REFERENCE_TYPE_MAP[type(to_entity).__name__],
                        ),
                        lineageDetails=lineage_details,
                    )
                )

                # Track successful lineage creation
                table_fqn_str = model_str(current_dataset_entity.fullyQualifiedName)
                topic_fqn_str = model_str(matched_topic_entity.fullyQualifiedName)
                self.lineage_results.append(
                    {
                        "connector": pipeline_details.name,
                        "table_fqn": table_fqn_str,
                        "topic_fqn": topic_fqn_str,
                        "status": "SUCCESS",
                        "reason": f"{from_entity_type} → {to_entity_type}",
                    }
                )

                # Log successful lineage creation (debug level - details in summary table)
                logger.debug("=" * 80)
                logger.debug(f"✅ LINEAGE CREATED SUCCESSFULLY for connector: {pipeline_details.name}")
                logger.debug("=" * 80)

                # Extract service names for logging
                from_service = "UNKNOWN"
                to_service = "UNKNOWN"
                if hasattr(from_entity, "service") and from_entity.service:
                    from_service = model_str(from_entity.service.name)
                if hasattr(to_entity, "service") and to_entity.service:
                    to_service = model_str(to_entity.service.name)

                logger.debug(
                    f"📊 LINEAGE DETAILS:\n"
                    f"   • FROM: {from_entity_type}\n"
                    f"      - FQN: {from_entity_fqn}\n"
                    f"      - Service: {from_service}\n"
                    f"   • TO: {to_entity_type}\n"
                    f"      - FQN: {to_entity_fqn}\n"
                    f"      - Service: {to_service}\n"
                    f"   • PIPELINE: {pipeline_details.name}\n"
                    f"      - Type: {pipeline_details.conn_type}\n"
                    f"      - Pipeline FQN: {pipeline_fqn}\n"
                    f"   • COLUMN LINEAGE: {len(column_lineage) if column_lineage else 0} column mappings\n"
                )
                logger.debug("=" * 80)

                yield Either(right=lineage_request)
        except Exception as exc:
            yield Either(
                left=StackTraceError(
                    name=pipeline_details.name,
                    error=f"Wild error ingesting pipeline lineage {pipeline_details} - {exc}",
                    stackTrace=traceback.format_exc(),
                )
            )

    def get_pipelines_list(self) -> Iterable[KafkaConnectPipelineDetails]:
        """
        Get List of all pipelines
        """
        try:
            yield from self.client.get_connector_list()
        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.error(f"Failed to get pipeline list due to : {exc}")

    def get_pipeline_name(self, pipeline_details: KafkaConnectPipelineDetails) -> str:
        """
        Get Pipeline Name
        """
        try:
            return pipeline_details.name
        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.error(f"Failed to get pipeline name to : {exc}")

        return None

    def yield_pipeline_status(
        self, pipeline_details: KafkaConnectPipelineDetails
    ) -> Iterable[Either[OMetaPipelineStatus]]:
        """
        Get Pipeline Status
        """
        try:
            task_status = [
                TaskStatus(
                    name=str(task.id),
                    executionStatus=STATUS_MAP.get(task.state, StatusType.Pending),
                )
                for task in pipeline_details.tasks or []
            ]

            pipeline_status = PipelineStatus(
                executionStatus=STATUS_MAP.get(pipeline_details.status, StatusType.Pending),
                taskStatus=task_status,
                timestamp=Timestamp(datetime_to_ts(datetime.now())),
                # Kafka connect doesn't provide any details with exec time
            )

            pipeline_fqn = fqn.build(
                metadata=self.metadata,
                entity_type=Pipeline,
                service_name=self.context.get().pipeline_service,
                pipeline_name=self.context.get().pipeline,
            )

            yield Either(
                right=OMetaPipelineStatus(
                    pipeline_fqn=pipeline_fqn,
                    pipeline_status=pipeline_status,
                )
            )

        except Exception as exc:
            yield Either(
                left=StackTraceError(
                    name=pipeline_details.name,
                    error=f"Wild error ingesting pipeline status {pipeline_details} - {exc}",
                    stackTrace=traceback.format_exc(),
                )
            )

    def print_lineage_summary(self):
        """
        Print a summary table of lineage creation results
        """
        if not self.lineage_results:
            return

        logger.info("\n" + "=" * 180)
        logger.info("LINEAGE CREATION SUMMARY")
        logger.info("=" * 180)

        # Count successes and failures
        successes = [r for r in self.lineage_results if r["status"] == "SUCCESS"]
        failures = [r for r in self.lineage_results if r["status"] == "FAILED"]

        # Print header
        logger.info(f"{'Connector':<35} | {'Table FQN':<50} | {'Topic FQN':<50} | {'Status':<10} | {'Details':<20}")
        logger.info("-" * 180)

        # Print all results
        for result in self.lineage_results:
            status_icon = "✅" if result["status"] == "SUCCESS" else "❌"
            logger.info(
                f"{result['connector']:<35} | "
                f"{result['table_fqn']:<50} | "
                f"{result['topic_fqn']:<50} | "
                f"{status_icon} {result['status']:<8} | "
                f"{result['reason']:<20}"
            )

        # Print summary stats
        logger.info("=" * 180)
        total = len(self.lineage_results)
        success_count = len(successes)
        failure_count = len(failures)
        success_pct = (success_count / total * 100) if total > 0 else 0

        logger.info(f"Total: {total} | Success: {success_count} ({success_pct:.1f}%) | Failed: {failure_count}")
        logger.info("=" * 180 + "\n")

    def close(self):
        """
        Called at the end of the ingestion workflow to cleanup and print summary
        """
        self.print_lineage_summary()
        super().close()
