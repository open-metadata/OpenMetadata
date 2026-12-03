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
OpenLineage source to extract metadata from Kafka or Kinesis events
"""

import json
import re
import threading
import time
import traceback
from collections import defaultdict
from collections.abc import Callable, Iterable, Iterator
from contextlib import contextmanager
from itertools import product
from typing import Any
from urllib.parse import quote, urlparse

from cachetools import LRUCache, TTLCache

from metadata.domain.table_reference import TableReference
from metadata.entity_resolution.table_binding import TableLookup
from metadata.entity_resolution.table_search import get_table_binding_resolution
from metadata.generated.schema.api.data.createPipeline import CreatePipelineRequest
from metadata.generated.schema.api.lineage.addLineage import AddLineageRequest
from metadata.generated.schema.entity.data.pipeline import Pipeline
from metadata.generated.schema.entity.data.table import Table, TableType
from metadata.generated.schema.entity.data.topic import Topic
from metadata.generated.schema.entity.services.connections.pipeline.openlineage.kafkaBrokerConfig import (
    Kafka as KafkaBrokerConfig,
)
from metadata.generated.schema.entity.services.connections.pipeline.openlineage.kinesisBrokerConfig import (
    Kinesis as KinesisBrokerConfig,
)
from metadata.generated.schema.entity.services.connections.pipeline.openlineage.natsBrokerConfig import (
    Nats as NatsBrokerConfig,
)
from metadata.generated.schema.entity.services.connections.pipeline.openLineageConnection import (
    OpenLineageConnection,
)
from metadata.generated.schema.entity.services.databaseService import (
    DatabaseServiceType,
)
from metadata.generated.schema.entity.services.ingestionPipelines.status import (
    StackTraceError,
)
from metadata.generated.schema.entity.services.messagingService import MessagingService
from metadata.generated.schema.metadataIngestion.workflow import (
    Source as WorkflowSource,
)
from metadata.generated.schema.type.basic import FullyQualifiedEntityName, SqlFunction
from metadata.generated.schema.type.entityLineage import (
    ColumnLineage,
    DependencyType,
    EntitiesEdge,
    IndirectColumn,
    LineageDetails,
    Source,
)
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.ingestion.api.models import Either
from metadata.ingestion.api.steps import InvalidSourceException
from metadata.ingestion.models.pipeline_status import OMetaPipelineStatus
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.ometa.utils import model_str
from metadata.ingestion.source.pipeline.openlineage.models import (
    EntityDetails,
    EventType,
    KnownPipeline,
    LineageEdge,
    LineageNode,
    OpenLineageEvent,
    PipelineFQN,
    ResolvedTable,
    SymlinkType,
    TableDetails,
    TableFQN,
    TopicDetails,
    TopicFQN,
)
from metadata.ingestion.source.pipeline.openlineage.ownership_resolver import (
    OpenLineageOwnerResolver,
)
from metadata.ingestion.source.pipeline.openlineage.run_status import (
    RUN_KEY_WINDOW_MS,
    build_run_update,
    launched_by,
    merge_run_status,
    pipeline_job,
    pipeline_start_date,
    pipeline_tasks,
    place_run,
)
from metadata.ingestion.source.pipeline.openlineage.service_resolver import (
    build_service_name,
    extract_integration_type,
    find_pipeline_by_namespace,
    get_or_create_pipeline_service,
    resolve_pipeline_service_type,
)
from metadata.ingestion.source.pipeline.openlineage.table_resolver import (
    extract_db_scheme_from_namespace,
    find_service_by_namespace_mapping,
    find_services_by_scheme,
)
from metadata.ingestion.source.pipeline.openlineage.utils import (
    AmbiguousServiceException,
    FQNNotFoundException,
    message_to_open_lineage_event,
)
from metadata.ingestion.source.pipeline.pipeline_service import PipelineServiceSource
from metadata.utils import fqn
from metadata.utils.logger import ingestion_logger

logger = ingestion_logger()

# Maximum number of entries in the per-event table resolution cache.
# A dataset is resolved several times while a single event is processed, so
# the result is memoized to avoid repeated work and duplicate warning logs.
# The cache is reset for every event and capped at this size, so it can never
# grow without bound or exhaust memory.
RESOLUTION_CACHE_MAXSIZE = 1000

# Every event re-resolves its datasets against each candidate service, so a
# table missing from one of them would cost a request per event. Misses are
# remembered only briefly, so a table ingested during a long run still becomes
# visible.
MISSING_ENTITY_CACHE_MAXSIZE = 1000
MISSING_ENTITY_CACHE_TTL_SECONDS = 300

PROCESSED_EVENT_TYPES = [EventType.START, EventType.RUNNING, EventType.COMPLETE, EventType.FAIL, EventType.ABORT]
FAILED_EVENT_TYPES = [EventType.FAIL, EventType.ABORT]

# Every pipeline write replaces its task list and start date, while each event names one
# job and only some carry Airflow's dates, so what a pipeline holds is read once and kept.
# The cache is capped by task count, 1 to 2 KB a task: one pipeline can hold any number of
# tasks. A pipeline dropped from it is read again from the server, which holds every task.
# ADR:2026-11-18-openlineage-runs-are-their-own-pipelines-and-steps-join-their-parent
KNOWN_TASKS_CACHE_MAXSIZE = 50_000


def known_pipeline_weight(known: KnownPipeline) -> int:
    """A pipeline's size in the known pipelines cache: its tasks, and one for the pipeline itself."""
    return len(known.tasks) + 1


# Pipeline links already written by this ingestion: the pipeline of a run started from another
# system, and the task that started it. Every event of the run would otherwise search again.
LAUNCH_LINKS_CACHE_MAXSIZE = 1000

# Kinesis Producer Library (KPL) aggregated-record framing.
# When the OpenLineage Kinesis transport runs with AggregationEnabled, KPL packs
# multiple user records into one Kinesis record framed as:
#   <4-byte magic> + <protobuf AggregatedRecord> + <16-byte md5 checksum>
# Such records are not JSON and must be de-aggregated before parsing (issue #28814).
KPL_AGGREGATED_MAGIC = b"\xf3\x89\x9a\xc2"
KPL_MD5_DIGEST_SIZE = 16
PROTOBUF_RECORDS_FIELD = 3  # AggregatedRecord.records
PROTOBUF_RECORD_DATA_FIELD = 3  # Record.data


def _read_varint(buffer: bytes, position: int) -> tuple[int, int]:
    result = 0
    shift = 0
    while True:
        byte = buffer[position]
        position += 1
        result |= (byte & 0x7F) << shift
        if not byte & 0x80:
            break
        shift += 7
    return result, position


def _iter_protobuf_fields(buffer: bytes) -> Iterable[tuple[int, bytes | None]]:
    """Yield (field_number, payload) for each field; payload is set only for length-delimited fields."""
    position = 0
    length = len(buffer)
    while position < length:
        tag, position = _read_varint(buffer, position)
        field_number = tag >> 3
        wire_type = tag & 0x7
        payload = None
        if wire_type == 0:  # varint
            _, position = _read_varint(buffer, position)
        elif wire_type == 2:  # length-delimited
            size, position = _read_varint(buffer, position)
            payload = buffer[position : position + size]
            position += size
        elif wire_type == 1:  # 64-bit
            position += 8
        elif wire_type == 5:  # 32-bit
            position += 4
        else:
            raise ValueError(f"Unsupported protobuf wire type {wire_type}")
        yield field_number, payload


def _extract_record_data(record: bytes) -> bytes | None:
    """Return the `data` field of a single KPL AggregatedRecord.Record."""
    data = None
    for field_number, payload in _iter_protobuf_fields(record):
        if field_number == PROTOBUF_RECORD_DATA_FIELD and payload is not None:
            data = payload
    return data


def deaggregate_kinesis_record(data: bytes) -> list[bytes]:
    """Return the user payload(s) of a Kinesis record, de-aggregating KPL records when present."""
    if not data.startswith(KPL_AGGREGATED_MAGIC):
        return [data]
    if len(data) < len(KPL_AGGREGATED_MAGIC) + KPL_MD5_DIGEST_SIZE:
        raise ValueError("Truncated KPL-aggregated Kinesis record: missing protobuf body or checksum")
    protobuf = data[len(KPL_AGGREGATED_MAGIC) : -KPL_MD5_DIGEST_SIZE]
    payloads = []
    for field_number, record in _iter_protobuf_fields(protobuf):
        if field_number == PROTOBUF_RECORDS_FIELD and record is not None:
            record_data = _extract_record_data(record)
            if record_data is not None:
                payloads.append(record_data)
    return payloads


DEFAULT_NATS_POOL_TIMEOUT = 1.0
DEFAULT_NATS_SESSION_TIMEOUT = 30
DEFAULT_NATS_BATCH_SIZE = 100
DEFAULT_NATS_ACK_WAIT = 60
# Floor for the keep-alive heartbeat, so a short ackWait cannot turn the refresh into a
# tight loop of control messages against the server
MIN_NATS_KEEPALIVE_INTERVAL = 1.0


def _nats_setting(configured: Any, default: Any) -> Any:
    """The configured value, or the default when a code-built config left it unset."""
    return default if configured is None else configured


class OpenlineageSource(PipelineServiceSource):
    """
    Implements the necessary methods of PipelineServiceSource to facilitate registering OpenLineage pipelines with
    metadata into Open Metadata.

    Works under the assumption that OpenLineage integrations produce events to Kafka topic or Kinesis stream,
    which is a source of events for this connector.

    START, RUNNING and COMPLETE events produce lineage. FAIL and ABORT events only update the pipeline's run status.

    Configuring OpenLineage integrations: https://openlineage.io/docs/integrations/about
    """

    _db_service_names_warned: bool = False
    _service_cache: dict[str, str]
    _current_pipeline_service: str | None = None

    @classmethod
    def create(cls, config_dict, metadata: OpenMetadata, pipeline_name: str | None = None):
        """Create class instance"""
        config: WorkflowSource = WorkflowSource.model_validate(config_dict)
        connection: OpenLineageConnection = config.serviceConnection.root.config
        if not isinstance(connection, OpenLineageConnection):
            raise InvalidSourceException(f"Expected OpenLineageConnection, but got {connection}")
        return cls(config, metadata)

    def prepare(self):
        self._service_cache = {}
        self._current_pipeline_service = None
        self._owner_resolver = OpenLineageOwnerResolver(
            self.metadata,
            include_owners=self.source_config.includeOwners,
            ownership_update_mode=self.source_config.ownershipUpdateMode,
        )
        self._entity_cache: LRUCache = LRUCache(maxsize=10000)
        self._missing_entity_cache: TTLCache = TTLCache(
            maxsize=MISSING_ENTITY_CACHE_MAXSIZE, ttl=MISSING_ENTITY_CACHE_TTL_SECONDS
        )
        self._namespace_to_service_cache: LRUCache = LRUCache(maxsize=10000)
        self._resolution_cache: LRUCache = LRUCache(maxsize=RESOLUTION_CACHE_MAXSIZE)
        self._known_pipelines: LRUCache = LRUCache(maxsize=KNOWN_TASKS_CACHE_MAXSIZE, getsizeof=known_pipeline_weight)
        self._launch_links: LRUCache = LRUCache(maxsize=LAUNCH_LINKS_CACHE_MAXSIZE)
        self._db_service_type_map: dict[str, str] = self._build_db_service_type_map()

    def close(self) -> None:
        super().close()
        self.metadata.close()

    @staticmethod
    def _get_entity_details(data: dict) -> EntityDetails:
        """
        Determine whether an OpenLineage dataset is a topic or a table.

        Topics are detected by the ``kafka://`` namespace. Table identity is
        not resolved here - it is candidate-based (top-level plus symlinks)
        and handled by :meth:`_resolve_table`.

        :param data: single input/output entry from an OpenLineage event
        :return: EntityDetails carrying the entity type (and topic details)
        """
        if (data.get("namespace") or "").startswith("kafka://"):
            return EntityDetails(
                entity_type="topic",
                topic_details=OpenlineageSource._get_topic_details(data),
            )
        return EntityDetails(entity_type="table")

    @staticmethod
    def _parse_dotted_table_name(name: str) -> TableDetails | None:
        """
        Parse a dot-separated name used by SQL engines.

        Two-part names (``schema.table``) come from sources that lack a
        native database layer above the schema (MySQL, Hive, Teradata,
        Cassandra, Synapse). Three-part names (``db.schema.table``) come
        from sources with a database layer (Snowflake, BigQuery, Postgres,
        Redshift, Trino, Athena, Oracle); when present, the database
        segment is captured so OpenMetadata can disambiguate the same
        schema.table across multiple databases within the same service.

        Names are lowercased for case-insensitive FQN matching.

        Source: https://openlineage.io/docs/spec/naming/
        """
        parts = name.split(".")
        if len(parts) < 2:
            return None
        database = parts[-3].lower() if len(parts) >= 3 else None
        return TableDetails(
            name=parts[-1].lower(),
            schema=parts[-2].lower(),
            database=database,
        )

    @staticmethod
    def _parse_table_identity(namespace: str, name: str) -> TableDetails | None:
        """
        Parse a single OpenLineage ``(namespace, name)`` identity to a table.

        Returns ``None`` for identities this connector cannot resolve to a
        table (object-store paths, malformed names) so callers can try the
        next candidate instead of aborting the whole event.

        Source: https://openlineage.io/docs/spec/naming/
        """
        if not name:
            return None
        parsed = None
        if namespace.startswith("arn:aws:glue:"):
            parsed = OpenlineageSource._parse_glue_table_name(name)
        elif namespace.startswith("azurekusto://"):
            parsed = OpenlineageSource._parse_slash_table_name(name)
        elif namespace.startswith("azurecosmos://"):
            parsed = OpenlineageSource._parse_cosmos_table_name(namespace, name)
        # Fall back to dotted parsing when the namespace-specific parser does
        # not match, so a non-conformant name on a known namespace (for
        # example a dotted schema.table emitted under a Glue namespace) is
        # still resolved instead of being dropped.
        return parsed or OpenlineageSource._parse_dotted_table_name(name)

    @staticmethod
    def _symlink_identifiers(data: dict) -> list[dict]:
        """
        Safely extract the symlink identifier dictionaries from a dataset.

        Malformed events are tolerated by returning an empty list instead of
        raising. A missing, null, or wrongly typed facets, symlinks, or
        identifiers field, and non-dictionary identifier entries, are all
        skipped, so a single bad event never aborts processing.

        Source: https://openlineage.io/spec/facets/1-0-1/SymlinksDatasetFacet.json
        """
        facets = data.get("facets")
        symlinks = facets.get("symlinks") if isinstance(facets, dict) else None
        identifiers = symlinks.get("identifiers") if isinstance(symlinks, dict) else None
        if not isinstance(identifiers, list):
            return []
        return [identifier for identifier in identifiers if isinstance(identifier, dict)]

    @staticmethod
    def _raw_table_identities(data: dict) -> list[tuple[str, str]]:
        """
        Ordered raw ``(namespace, name)`` identity candidates for a dataset.

        Symlink identifiers (logical/catalog identity, which OpenMetadata
        database services hold) come first, then the top-level identity.
        Only identifiers explicitly typed ``LOCATION`` (physical paths) are
        excluded, as this connector resolves tables and topics, never
        containers. Identifiers with a missing or non-``LOCATION`` type are
        still tried, and non-table candidates simply fail to parse so that
        the next candidate is used.

        Source: https://openlineage.io/spec/facets/1-0-1/SymlinksDatasetFacet.json
        """
        # ``or ""`` instead of a dict default so an explicit ``null`` value
        # (versus a missing key) is also normalized to an empty string. Without
        # this, a malformed symlink with ``"namespace": null`` would propagate
        # ``None`` into ``_parse_table_identity`` and crash on ``startswith``.
        identities: list[tuple[str, str]] = [
            (identifier.get("namespace") or "", identifier.get("name") or "")
            for identifier in OpenlineageSource._symlink_identifiers(data)
            if identifier.get("type") != SymlinkType.LOCATION.value
        ]
        identities.append((data.get("namespace") or "", data.get("name") or ""))
        return identities

    @classmethod
    def _iter_table_candidates(cls, data: dict) -> list[tuple[TableDetails, str]]:
        """
        Parsed, de-duplicated table candidates in resolution priority order.

        Each entry is ``(table_details, namespace)`` where namespace is the
        identity's own namespace (used for namespace-aware service lookup).
        """
        candidates: list[tuple[TableDetails, str]] = []
        seen: set = set()
        for namespace, name in cls._raw_table_identities(data):
            details = cls._parse_table_identity(namespace, name)
            if not details:
                continue
            # namespace is part of the key: it drives namespace-aware
            # service resolution, so same schema.table under different
            # namespaces are distinct resolution paths, not duplicates.
            # database is part of the key so two three-part identities under
            # the same namespace with different db/catalog values stay as
            # separate candidates and both are tried in order.
            key = (namespace, details.database, details.schema, details.name)
            if key not in seen:
                seen.add(key)
                candidates.append((details, namespace))
        return candidates

    def _resolve_table(self, data: dict) -> ResolvedTable | None:
        """
        Resolve an OpenLineage dataset to an existing OpenMetadata table.

        The same dataset is resolved multiple times while a single event is
        processed. The result is memoized in a per-event cache so that the
        resolution work, and its warning log, run only once per dataset. The
        cache is reset at the start of every event, which ensures that a
        table registered by an earlier event is never served a stale result.

        The cache key is the full tuple of raw identities (top-level plus
        symlink), not just the top-level name, so symlink-only datasets do
        not collide on an empty or near-empty top-level identity.
        """
        ol_name = self._get_ol_table_name(data)
        cache_key = tuple(self._raw_table_identities(data))
        if cache_key in self._resolution_cache:
            return self._resolution_cache[cache_key]

        resolved = self._resolve_table_uncached(data, ol_name)
        self._resolution_cache[cache_key] = resolved
        return resolved

    def _resolve_table_uncached(self, data: dict, ol_name: str) -> ResolvedTable | None:
        """
        Run candidate-based resolution for :meth:`_resolve_table`.

        Each identity candidate is tried in priority order, starting with the
        symlink identifiers and falling back to the top-level identity. The
        first candidate that resolves to a table in a configured service is
        returned. When no candidate resolves, a single detailed warning is
        logged so that the event can be diagnosed from the logs, and the
        method returns None without aborting the rest of the event.
        """
        candidates = self._iter_table_candidates(data)
        if not candidates:
            self._log_unresolvable_dataset(data, ol_name)
            return None

        attempts: list[str] = []
        for details, namespace in candidates:
            table_fqn = self._get_table_fqn(details, namespace=namespace)
            if table_fqn:
                return ResolvedTable(fqn=table_fqn, details=details)
            attempts.append(
                f"[namespace='{namespace}' database='{details.database or ''}' "
                f"schema='{details.schema}' table='{details.name}']"
            )

        self._log_unmatched_dataset(ol_name, attempts)
        return None

    @staticmethod
    def _log_unresolvable_dataset(data: dict, ol_name: str) -> None:
        symlinks = OpenlineageSource._symlink_identifiers(data)
        logger.warning(
            f"OpenLineage dataset '{ol_name}' has no resolvable table identity "
            f"(namespace='{data.get('namespace', '')}', name='{data.get('name', '')}', "
            f"symlinks={symlinks}). Object-store/LOCATION-only datasets are not "
            "supported for table lineage by the OpenLineage connector."
        )

    @staticmethod
    def _log_unmatched_dataset(ol_name: str, attempts: list[str]) -> None:
        logger.warning(
            f"OpenLineage dataset '{ol_name}' matched no table in configured services. "
            f"Tried {len(attempts)} candidate(s): {'; '.join(attempts)}. Ensure the "
            "source is ingested and 'dbServiceNames'/'namespaceToServiceMapping' are "
            "configured so the table can be located."
        )

    @staticmethod
    def _get_topic_details(data: dict) -> TopicDetails:
        """
        Extract topic name and broker hostname from an OpenLineage event.

        :param data: single input/output entry from an OpenLineage event
        :return: TopicDetails with topic name and broker hostname
        :raises ValueError: if namespace or name is missing from the data
        """
        try:
            namespace = data["namespace"]
        except KeyError:
            raise ValueError("Topic namespace is not present")  # noqa: B904

        try:
            name = data["name"]
        except KeyError:
            raise ValueError("Topic name is not present")  # noqa: B904

        parsed = urlparse(namespace)
        broker_hostname = parsed.hostname
        if not broker_hostname:
            raise ValueError(f"Could not extract broker hostname from namespace: {namespace}")

        if parsed.port:
            broker_hostname = f"{broker_hostname}:{parsed.port}"

        return TopicDetails(name=name, broker_hostname=broker_hostname)

    @staticmethod
    def _parse_glue_table_name(name: str) -> TableDetails | None:
        """
        Parse AWS Glue OL dataset name: ``table/{database}/{table}``.

        Glue EMR jobs emit a slash-separated name with a ``table/`` prefix instead
        of the dot-separated ``schema.table`` convention used by SQL engines.

        Source: https://github.com/OpenLineage/OpenLineage/blob/main/client/java/
                src/main/java/io/openlineage/client/dataset/Naming.java (GlueNaming)
        """
        if not name.startswith("table/"):
            return None
        parts = name[len("table/") :].split("/")
        if len(parts) < 2:
            return None
        return TableDetails(name=parts[-1].strip("`").lower(), schema=parts[-2].strip("`").lower())

    @staticmethod
    def _parse_slash_table_name(name: str) -> TableDetails | None:
        """
        Parse slash-separated ``{database}/{table}`` OL dataset names.

        Used by Azure Data Explorer (Kusto):
          namespace ``azurekusto://{host}`` / name ``{database}/{table}``

        Source: https://github.com/OpenLineage/OpenLineage/blob/main/client/java/
                src/main/java/io/openlineage/client/dataset/Naming.java (KustoNaming)
        """
        parts = name.split("/")
        if len(parts) < 2:
            return None
        return TableDetails(name=parts[-1].strip("`").lower(), schema=parts[-2].strip("`").lower())

    @staticmethod
    def _parse_cosmos_table_name(namespace: str, name: str) -> TableDetails | None:
        """
        Parse Azure Cosmos DB OL dataset names.

        The database lives in the namespace path (``azurecosmos://{host}/dbs/{db}``)
        while the name field is ``colls/{collection}``.

        Source: https://github.com/OpenLineage/OpenLineage/blob/main/client/java/
                src/main/java/io/openlineage/client/dataset/Naming.java (CosmosNaming)
        """
        db_match = re.search(r"/dbs/([^/]+)", namespace)
        coll_match = re.fullmatch(r"colls/([^/]+)", name)
        if not db_match or not coll_match:
            return None
        return TableDetails(name=coll_match.group(1).lower(), schema=db_match.group(1).lower())

    def _get_by_name_cached(self, entity_class, fqn_str: str, **kwargs):
        """Wrapper around metadata.get_by_name with in-memory caching.

        The cache key includes the requested ``fields`` so a call asking for
        e.g. ``fields=["columns"]`` never gets served a stale response cached
        by an earlier, differently-fielded call for the same entity.

        An entity that does not exist is remembered for a short time,
        regardless of the requested fields.
        """
        if not hasattr(self, "_entity_cache"):
            return self.metadata.get_by_name(entity_class, fqn_str, **kwargs)
        fields_key = ",".join(sorted(kwargs.get("fields") or []))
        key = f"{entity_class.__name__}:{fqn_str}:{fields_key}"
        if key in self._entity_cache:
            return self._entity_cache[key]
        missing_key = f"{entity_class.__name__}:{fqn_str}"
        if missing_key in self._missing_entity_cache:
            return None
        result = self.metadata.get_by_name(entity_class, fqn_str, **kwargs)
        if result is None:
            self._missing_entity_cache[missing_key] = True
        else:
            self._entity_cache[key] = result
        return result

    @staticmethod
    def _match_column_fqn(table, table_fqn: str, field_name: str) -> str | None:
        """
        Resolve an OpenLineage field name to the FQN of the real stored column, case-insensitively.

        The stored FQN cannot be rebuilt from the column name: a fetched name has its reserved
        characters decoded (`a>b` is stored as `a__reserved__arrow__b`), and a dot in it is quoted
        in the FQN (`"c.d"`). The server silently drops an entry that matches no real column.
        A sharded table has no column to fall back to, so an unmatched field resolves to None.
        """
        lower = field_name.lower()
        for column in getattr(table, "columns", None) or []:
            if column.name.root.lower() == lower:
                return model_str(column.fullyQualifiedName)
        return None if table and table.tableType == TableType.Sharded else f"{table_fqn}.{lower}"

    def _build_db_service_type_map(self):
        """Build a map of {service_name: DatabaseServiceType} filtered to configured dbServiceNames."""
        type_map = {}
        for service_name in self.get_db_service_names():
            try:
                resp = self.metadata.client.get(f"/services/databaseServices/name/{quote(service_name, safe='')}")
                svc_type_str = resp.get("serviceType")
                if svc_type_str:
                    type_map[service_name] = DatabaseServiceType(svc_type_str)
            except Exception:
                logger.debug(f"Could not fetch DB service: {service_name}")
        return type_map

    def _resolve_db_services_for_namespace(self, namespace: str) -> list[str] | None:
        """
        Resolve which DB services to search for a given OL dataset namespace.

        Resolution order:
        1. Check namespaceToServiceMapping config (exact then prefix match).
        2. Extract scheme from namespace, filter services by matching DB type.
           If exactly one match -> use it. If multiple -> log warning and return all.
        3. Return None -> caller falls back to all dbServiceNames.
        """
        if not hasattr(self, "_namespace_to_service_cache"):
            return None

        if namespace in self._namespace_to_service_cache:
            return self._namespace_to_service_cache[namespace]

        result = None
        configured = set(self.get_db_service_names() or [])

        mapping = self.service_connection.namespaceToServiceMapping or {}
        mapped_service = find_service_by_namespace_mapping(namespace, mapping)
        if mapped_service and mapped_service in configured:
            result = [mapped_service]
        elif mapped_service:
            logger.warning(
                f"Namespace mapping resolved '{namespace}' to service "
                f"'{mapped_service}', but it is not in the configured "
                f"dbServiceNames. Falling back to scheme-based resolution."
            )
        if not result:
            # Auto-discover by extracting the DB scheme from the namespace URL
            db_scheme = extract_db_scheme_from_namespace(namespace)
            if db_scheme:
                matched = find_services_by_scheme(db_scheme, self._db_service_type_map)
                if matched:
                    result = matched

        if result is not None:
            self._namespace_to_service_cache[namespace] = result
        return result

    def _get_table_fqn(self, table_details: TableDetails, namespace: str | None = None) -> str | None:
        if not self.get_db_service_names():
            if not self._db_service_names_warned:
                logger.warning(
                    "No Database Service Names configured in Lineage Information. "
                    "Skipping table/schema FQN resolution. Configure 'Database Service "
                    "Names' in the pipeline metadata ingestion to enable lineage."
                )
                self._db_service_names_warned = True
            return None

        try:
            resolved_services = self._resolve_db_services_for_namespace(namespace)
            try:
                return self._get_table_fqn_from_om(table_details, services=resolved_services)
            except FQNNotFoundException:
                logger.debug(
                    f"Table '{table_details.name}' in schema '{table_details.schema}' "
                    f"not found in services {resolved_services or self.get_db_service_names()}. "
                    "Skipping lineage edge."
                )
                return None
            except AmbiguousServiceException as exc:
                # User-configuration issue, not a code failure. Log a single
                # actionable line without a traceback so the warnings status
                # stays useful.
                logger.warning(str(exc))
                return None
        except Exception:
            logger.warning(f"Failed to get FQN for table {table_details.name}: {traceback.format_exc()}")
            return None

    def _get_table_fqn_from_om(self, table_details: TableDetails, services: list[str] | None = None) -> str:
        """
        Looks for matching Table entity in OM across all configured DB services.
        Raises AmbiguousServiceException if the table exists in multiple services
        of the same scheme-resolved type.
        """
        resolved = services is not None
        found = []
        for db_service in services or self.get_db_service_names():
            key = ("TableReference", db_service, table_details.database, table_details.schema, table_details.name)
            if hasattr(self, "_missing_entity_cache") and key in self._missing_entity_cache:
                continue
            if hasattr(self, "_entity_cache") and key in self._entity_cache:
                matches = (self._entity_cache[key],)
            else:
                matches = get_table_binding_resolution(self.metadata, db_service).resolve(
                    TableReference(table_details.database, table_details.schema, table_details.name),
                    service_name=db_service,
                    lookup=TableLookup.FQN,
                )
                if not matches and hasattr(self, "_missing_entity_cache"):
                    self._missing_entity_cache[key] = True
            if len(matches) > 1:
                raise AmbiguousServiceException("Dataset reference resolves to multiple tables")
            result = model_str(matches[0].fullyQualifiedName) if matches else None
            if result and matches:
                if hasattr(self, "_entity_cache"):
                    self._entity_cache[f"Table:{result}:"] = matches[0]
                    self._entity_cache[key] = matches[0]
                if not resolved:
                    return result
                found.append(result)
                if len(found) > 1:
                    raise AmbiguousServiceException(
                        f"Table '{table_details.name}' found in multiple services: "
                        f"{found}. Configure 'namespaceToServiceMapping' to disambiguate."
                    )
        if found:
            return found[0]
        raise FQNNotFoundException(f"Table FQN not found for {table_details}")

    def _build_broker_to_service_map(self) -> dict[str, str]:
        """
        Build a cache mapping broker hostnames to messaging service FQNs.
        Reads each messaging service's connection config to extract bootstrapServers.

        :return: dictionary with key=broker_hostname and value=service FQN
        """
        if not hasattr(self, "_broker_to_service"):
            self._broker_to_service = {}
            try:
                services = self.metadata.list_all_entities(
                    entity=MessagingService,
                    fields=["connection"],
                )

                for svc in services:
                    try:
                        bootstrap_servers = svc.connection.config.bootstrapServers or ""
                        svc_fqn = svc.fullyQualifiedName.root
                        for broker in bootstrap_servers.split(","):
                            broker = broker.strip()  # noqa: PLW2901
                            if broker:
                                self._broker_to_service[broker] = svc_fqn
                    except Exception:
                        logger.debug(f"Could not extract bootstrapServers from service {svc.name}")

            except Exception as exc:
                logger.debug(traceback.format_exc())
                logger.warning(f"Error building broker-to-service map: {exc}")

        return self._broker_to_service

    def _find_service_fqn_by_broker(self, broker_hostname: str) -> str | None:
        """
        Find the messaging service FQN whose bootstrapServers contains the given broker hostname.

        :param broker_hostname: hostname extracted from OpenLineage kafka:// namespace
        :return: fully qualified name of the matching MessagingService, or None
        """
        broker_map = self._build_broker_to_service_map()
        return broker_map.get(broker_hostname)

    def _get_topic_entity(self, topic_details: TopicDetails) -> Topic | None:
        """
        Look up a Topic entity by finding the messaging service from the broker hostname,
        then constructing the topic FQN as {service_fqn}.{topic_name}.

        :param topic_details: TopicDetails with name and broker_hostname
        :return: Topic entity from OpenMetadata, or None
        """
        try:
            service_fqn = self._find_service_fqn_by_broker(topic_details.broker_hostname)
            if not service_fqn:
                logger.warning(f"No messaging service found for broker: {topic_details.broker_hostname}")
                return None

            topic_fqn = f"{service_fqn}.{fqn.quote_name(topic_details.name)}"
            topic = self.metadata.get_by_name(Topic, topic_fqn)

            if not topic:
                logger.warning(f"Topic not found in OpenMetadata: {topic_fqn}")

            return topic  # noqa: TRY300

        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.warning(f"Error finding topic for {topic_details.name}: {exc}")
            return None

    @classmethod
    def _render_pipeline_name(cls, pipeline_details: OpenLineageEvent) -> str:
        """
        Construct a pipeline name from an OpenLineage event: the parent job's namespace
        and name when the event is a step of the parent's run, otherwise the event's own
        job namespace and name (see run_status.pipeline_job).

        :param run_facet: Open Lineage run facet
        :return: pipeline name (not fully qualified name)
        """
        job = pipeline_job(pipeline_details)
        return f"{job['namespace']}-{job['name']}"

    @classmethod
    def _filter_event_by_types(
        cls,
        event: OpenLineageEvent,
        event_types: list[EventType],
    ) -> OpenLineageEvent | None:
        """
        returns event if it's of one of the particular event_types.
        for example - for lineage events we will be only looking for EventType.COMPLETE event type.

        :param event: Open Lineage raw event.
        :param event_types: list of event types we are looking for.
        :return: Open Lineage event if matches one of the event_types, otherwise None
        """
        return event if event.event_type in event_types else None

    @classmethod
    def _get_ol_table_name(cls, table: dict) -> str:
        """
        Build a stable per-dataset key from the namespace and name.

        At most one slash is removed at the namespace and name boundary, so
        a name with or without a leading slash maps to the same key. URI
        schemes such as ``s3://`` are left intact, so distinct datasets do
        not collide when this value is used as a resolution-cache key.
        """
        namespace = table.get("namespace") or ""
        name = table.get("name") or ""
        if namespace.endswith("/"):
            namespace = namespace[:-1]
        if name.startswith("/"):
            name = name[1:]
        return f"{namespace}/{name}"

    def _build_ol_name_to_fqn_map(self, tables: list):
        # Register every raw identity (top-level plus each non-LOCATION symlink)
        # under the same resolved FQN. Different OL emitters reference the
        # same dataset in columnLineage.inputFields by either the top-level
        # identity or the symlink identity; without aliasing both, a symlink-
        # keyed inputFields row would silently miss the lookup and drop the
        # column edge.
        result = {}

        for table in tables:
            if self._get_entity_details(table).entity_type != "table":
                continue
            resolved = self._resolve_table(table)
            if not resolved:
                continue
            for namespace, name in self._raw_table_identities(table):
                if not name:
                    continue
                ol_name = self._get_ol_table_name({"namespace": namespace, "name": name})
                result[ol_name] = resolved.fqn

        return result

    @staticmethod
    def _clean_text(value: object) -> str:
        return value.strip() if isinstance(value, str) else ""

    @classmethod
    def _column_transformation(cls, input_field: dict, field_spec: dict) -> tuple[str | None, str | None, str | None]:
        # The lineage UI parses this format back (columnTransformation.utils.ts); keep them in step.
        transformations = input_field.get("transformations")
        usable: list[dict] = []
        functions: list[str] = []
        if isinstance(transformations, list):
            for transformation in transformations:
                if not isinstance(transformation, dict):
                    continue
                label = cls._clean_text(transformation.get("type"))
                if not label:
                    continue
                usable.append(transformation)
                if subtype := cls._clean_text(transformation.get("subtype")):
                    label += f"/{subtype}"
                if description := cls._clean_text(transformation.get("description")):
                    label += f" ({description})"
                if transformation.get("masking") is True:
                    label += " [masked]"
                functions.append(label)

        function: str | None = None
        if functions:
            function = ", ".join(functions)
        else:
            for field in ("transformationDescription", "transformationType"):
                value = field_spec.get(field)
                if isinstance(value, str) and value.strip():
                    function = value
                    break

        transformation_type: str | None = None
        transformation_subtype: str | None = None
        if usable:
            primary = next(
                (t for t in usable if cls._clean_text(t.get("type")).upper() == DependencyType.DIRECT.value),
                usable[0],
            )
            transformation_type = cls._clean_text(primary.get("type")) or None
            transformation_subtype = cls._clean_text(primary.get("subtype")) or None
        else:
            legacy_type = cls._clean_text(field_spec.get("transformationType")).upper()
            if legacy_type in {DependencyType.DIRECT.value, DependencyType.INDIRECT.value}:
                transformation_type = legacy_type

        return function, transformation_type, transformation_subtype

    @classmethod
    def _column_function(cls, input_field: dict, field_spec: dict) -> str | None:
        function, _, _ = cls._column_transformation(input_field, field_spec)
        return function

    @staticmethod
    def _get_column_lineage_facet(table: dict) -> dict | None:
        output_facets = table.get("outputFacets") if isinstance(table.get("outputFacets"), dict) else None
        column_lineage_facet = output_facets.get("columnLineage") if isinstance(output_facets, dict) else None
        if not isinstance(column_lineage_facet, dict):
            facets = table.get("facets") if isinstance(table.get("facets"), dict) else None
            column_lineage_facet = facets.get("columnLineage") if isinstance(facets, dict) else None
        return column_lineage_facet if isinstance(column_lineage_facet, dict) else None

    @staticmethod
    def _create_output_lineage_dict(
        columns_by_function: dict[tuple[Any, ...], list[str]],
    ) -> dict[str, dict[str, list[ColumnLineage]]]:
        result = defaultdict(lambda: defaultdict(list))
        for key, input_columns in columns_by_function.items():
            output_table, input_table, output_column, function, *rest = key
            transformation_type = rest[0] if len(rest) > 0 else None
            transformation_subtype = rest[1] if len(rest) > 1 else None
            result[output_table][input_table].append(
                ColumnLineage(
                    toColumn=FullyQualifiedEntityName(output_column),
                    fromColumns=[FullyQualifiedEntityName(column) for column in input_columns],
                    function=SqlFunction(function) if function else None,
                    transformationType=transformation_type,
                    transformationSubtype=transformation_subtype,
                )
            )
        return result

    def _get_column_lineage(self, inputs: list, outputs: list) -> dict[str, dict[str, list[ColumnLineage]]]:
        columns_by_function: dict[tuple[str, str, str, str | None, str | None, str | None], list[str]] = defaultdict(
            list
        )

        ol_name_to_fqn_map = self._build_ol_name_to_fqn_map(inputs + outputs)

        for table in outputs:
            # Column-level lineage is only supported for tables for now.
            if self._get_entity_details(table).entity_type != "table":
                continue

            resolved = self._resolve_table(table)
            if not resolved:
                continue
            output_table_fqn = resolved.fqn
            output_table_entity = self._get_by_name_cached(Table, output_table_fqn, fields=["columns"])
            # Tolerate a missing, null, or wrongly typed facets/columnLineage/
            # fields field at any level, mirroring the symlinks-facet
            # defensiveness so a single malformed event never aborts the run.
            column_lineage_facet = self._get_column_lineage_facet(table)
            fields = column_lineage_facet.get("fields") if isinstance(column_lineage_facet, dict) else None
            if not isinstance(fields, dict):
                fields = {}
            for field_name, field_spec in fields.items():
                if not isinstance(field_spec, dict):
                    continue
                for input_field in field_spec.get("inputFields", []) or []:
                    if not isinstance(input_field, dict):
                        continue
                    input_table_ol_name = OpenlineageSource._get_ol_table_name(input_field)
                    input_table_fqn = ol_name_to_fqn_map.get(input_table_ol_name)
                    # Skip when the input table did not resolve; otherwise the
                    # row would carry None as the input FQN and produce a
                    # bogus 'None.column' identifier downstream.
                    if not input_table_fqn:
                        continue
                    input_table_entity = self._get_by_name_cached(Table, input_table_fqn, fields=["columns"])
                    output_column = self._match_column_fqn(output_table_entity, output_table_fqn, field_name)
                    input_column = self._match_column_fqn(
                        input_table_entity, input_table_fqn, input_field.get("field", "")
                    )
                    if not output_column or not input_column:
                        continue
                    function, transformation_type, transformation_subtype = self._column_transformation(
                        input_field, field_spec
                    )
                    columns_by_function[
                        (
                            output_table_fqn,
                            input_table_fqn,
                            output_column,
                            function,
                            transformation_type,
                            transformation_subtype,
                        )
                    ].append(input_column)

        return self._create_output_lineage_dict(columns_by_function)

    def _get_indirect_columns(self, inputs: list, outputs: list) -> dict[str, dict[str, list[IndirectColumn]]]:
        result: dict[str, dict[str, list[IndirectColumn]]] = defaultdict(lambda: defaultdict(list))
        seen: dict[tuple[str, str], set[tuple[str, str | None, str | None, str | None]]] = defaultdict(set)
        ol_name_to_fqn_map = self._build_ol_name_to_fqn_map(inputs + outputs)

        for table in outputs:
            if self._get_entity_details(table).entity_type != "table":
                continue
            resolved = self._resolve_table(table)
            if not resolved:
                continue
            output_table_fqn = resolved.fqn
            column_lineage_facet = self._get_column_lineage_facet(table)
            dataset_fields = column_lineage_facet.get("dataset") if isinstance(column_lineage_facet, dict) else None
            if not isinstance(dataset_fields, list):
                continue
            for input_field in dataset_fields:
                if not isinstance(input_field, dict):
                    continue
                input_table_ol_name = OpenlineageSource._get_ol_table_name(input_field)
                input_table_fqn = ol_name_to_fqn_map.get(input_table_ol_name)
                if not input_table_fqn:
                    continue
                input_table_entity = self._get_by_name_cached(Table, input_table_fqn, fields=["columns"])
                input_column = self._match_column_fqn(input_table_entity, input_table_fqn, input_field.get("field", ""))
                if not input_column:
                    continue
                for indirect_col in self._extract_dataset_indirect_entries(input_column, input_field):
                    dedup_key = (
                        model_str(indirect_col.fromColumn),
                        indirect_col.transformationType,
                        indirect_col.transformationSubtype,
                        indirect_col.description,
                    )
                    edge_key = (output_table_fqn, input_table_fqn)
                    if dedup_key not in seen[edge_key]:
                        seen[edge_key].add(dedup_key)
                        result[output_table_fqn][input_table_fqn].append(indirect_col)

        return result

    @classmethod
    def _extract_dataset_indirect_entries(cls, input_column: str, input_field: dict) -> list[IndirectColumn]:
        transformations = input_field.get("transformations")
        entries: list[IndirectColumn] = []
        if isinstance(transformations, list):
            for transformation in transformations:
                if not isinstance(transformation, dict):
                    continue
                t_type = cls._clean_text(transformation.get("type"))
                t_subtype = cls._clean_text(transformation.get("subtype")) or None
                t_desc = cls._clean_text(transformation.get("description")) or None
                if not (t_type or t_subtype or t_desc):
                    continue
                entries.append(
                    IndirectColumn(
                        fromColumn=FullyQualifiedEntityName(input_column),
                        transformationType=t_type or DependencyType.INDIRECT.value,
                        transformationSubtype=t_subtype,
                        description=t_desc,
                    )
                )
        if not entries:
            entries.append(
                IndirectColumn(
                    fromColumn=FullyQualifiedEntityName(input_column),
                    transformationType=DependencyType.INDIRECT.value,
                )
            )
        return entries

    @staticmethod
    def _compute_dependency_type(
        columns_lineage: list[ColumnLineage],
        indirect_columns: list[IndirectColumn],
    ) -> DependencyType | None:
        if not columns_lineage and not indirect_columns:
            return None
        has_direct_column = any(
            not column.transformationType or column.transformationType.upper() != DependencyType.INDIRECT.value
            for column in columns_lineage
        )
        has_direct_dataset = any(
            bool(indirect.transformationType) and indirect.transformationType.upper() != DependencyType.INDIRECT.value
            for indirect in indirect_columns
        )
        return DependencyType.DIRECT if (has_direct_column or has_direct_dataset) else DependencyType.INDIRECT

    def _resolve_pipeline_service(self, pipeline_details: OpenLineageEvent) -> str:
        """
        Resolve the pipeline service for the current event.

        Resolution order:
        1. **Namespace fallback** — try ``namespace.jobName`` as a pipeline
           FQN.  If a pipeline already exists (e.g. ingested by a native
           Airflow connector), reuse its service.
        2. **Integration type** — extract from
           ``job.facets.jobType.integration`` and create a typed service
           (e.g. ``spark_openlineage``).
        3. **Default** — fall back to the configured OpenLineage service.
        """
        fallback = self.context.get().pipeline_service

        ns_result = find_pipeline_by_namespace(self.metadata, pipeline_details)
        if ns_result:
            service_name, _ = ns_result
            return service_name

        integration = extract_integration_type(pipeline_details)
        service_name = build_service_name(integration, fallback)

        if service_name != fallback:
            service_type = resolve_pipeline_service_type(integration)
            get_or_create_pipeline_service(self.metadata, service_name, service_type, self._service_cache)

        return service_name

    def yield_pipeline(self, pipeline_details: OpenLineageEvent) -> Iterable[Either[CreatePipelineRequest]]:
        pipeline_name = self.get_pipeline_name(pipeline_details)
        self._current_pipeline_service = self._resolve_pipeline_service(pipeline_details)
        try:
            pipeline_fqn = fqn.build(
                metadata=self.metadata,
                entity_type=Pipeline,
                service_name=self._current_pipeline_service,
                pipeline_name=pipeline_name,
            )
            owners = self._owner_resolver.get_pipeline_job_owners(
                pipeline_details.job,
                pipeline_fqn=pipeline_fqn,
            )
            description = f"""```json
            {json.dumps(pipeline_details.run_facet, indent=4).strip()}```"""
            known = self._known_pipeline(pipeline_fqn, pipeline_details) if pipeline_fqn else None
            request = CreatePipelineRequest(  # pyright: ignore[reportCallIssue]
                name=pipeline_name,
                service=self._current_pipeline_service,
                description=description,
                tasks=list(known.tasks.values()) if known else None,
                startDate=known.start_date if known else None,
                owners=owners,
            )

            yield Either(right=request)
            self.register_record(pipeline_request=request)
        except Exception as exc:
            yield Either(
                left=StackTraceError(
                    name=pipeline_name,
                    error=f"Failed to collect metadata required for pipeline creation: {exc}",
                    stackTrace=traceback.format_exc(),
                ),
                right=None,
            )

    def _known_pipeline(self, pipeline_fqn: str, pipeline_details: OpenLineageEvent) -> KnownPipeline:
        """The pipeline's tasks and start date with this event applied. Tasks are never dropped:
        a job missing from one run may still run in the next."""
        known = self._known_pipelines.get(pipeline_fqn)
        if known is None:
            pipeline = self.metadata.get_by_name(entity=Pipeline, fqn=pipeline_fqn, fields=["tasks"])
            known = KnownPipeline(
                tasks={task.name: task for task in (pipeline.tasks if pipeline else None) or []},
                start_date=pipeline.startDate if pipeline else None,
            )
        known.start_date = pipeline_start_date(pipeline_details) or known.start_date
        for task in pipeline_tasks(pipeline_details):
            stored = known.tasks.get(task.name)
            if stored is None:
                known.tasks[task.name] = task
            elif task.startDate or task.endDate:
                # Only Airflow's full task facet carries dates; other events keep the stored ones.
                known.tasks[task.name] = stored.model_copy(
                    update={"startDate": task.startDate, "endDate": task.endDate}
                )
        if known_pipeline_weight(known) <= KNOWN_TASKS_CACHE_MAXSIZE:
            # Stored after every event, so the cache weighs the tasks it added.
            self._known_pipelines[pipeline_fqn] = known
        else:
            # A pipeline bigger than the whole cache is read from the server on every event.
            self._known_pipelines.pop(pipeline_fqn, None)
        return known

    def _has_annotated_pipeline_edge(
        self,
        dataset_node: LineageNode,
        pipeline_entity: Pipeline,
        direction: str,
    ) -> bool:
        """
        Check if a dataset already has a proper both-sided lineage edge where the
        given pipeline is an annotation (in lineageDetails.pipeline), not a direct
        endpoint. This prevents creating redundant pipeline-as-node edges when a
        both-sided event was already processed.

        :param dataset_node: the dataset (table/topic) to check
        :param pipeline_entity: the pipeline to look for as an annotation
        :param direction: "upstream" or "downstream" — which edges of the dataset to check
        :return: True if an annotated edge already exists
        """
        entity_class = Table if dataset_node.node_type == "table" else Topic
        dataset_id = str(dataset_node.uuid)
        pipeline_id = str(pipeline_entity.id.root)
        try:
            lineage_data = self.metadata.get_lineage_by_id(
                entity=entity_class,
                entity_id=dataset_id,
                up_depth=1 if direction == "upstream" else 0,
                down_depth=1 if direction == "downstream" else 0,
            )
            if not lineage_data:
                return False

            edges_key = "upstreamEdges" if direction == "upstream" else "downstreamEdges"
            for edge_entry in lineage_data.get(edges_key, []):
                details = edge_entry.get("lineageDetails", {}) or {}
                pipeline_ref = details.get("pipeline")
                if pipeline_ref and str(pipeline_ref.get("id")) == pipeline_id:
                    return True
        except Exception:
            logger.debug(traceback.format_exc())
        return False

    def _cleanup_pipeline_as_node_edges(
        self,
        pipeline_entity: Pipeline,
        event_entity_map: dict[str, str],
    ) -> None:
        """
        When a pipeline transitions from single-sided (pipeline-as-node) to both-sided
        lineage, remove stale edges where the pipeline is a direct from/to endpoint
        paired with a topic or table. Only targets OpenLineage-sourced edges whose
        other endpoint matches one of the datasets in the current event.

        :param pipeline_entity: the pipeline entity
        :param event_entity_map: mapping of entity ID -> entity type for datasets
            resolved from the current event's inputs and outputs
        """
        pipeline_id = str(pipeline_entity.id.root)
        try:
            lineage_data = self.metadata.get_lineage_by_id(
                entity=Pipeline,
                entity_id=pipeline_id,
                up_depth=1,
                down_depth=1,
            )
            if not lineage_data:
                return

            for direction, pipeline_field, dataset_field in [
                ("upstreamEdges", "toEntity", "fromEntity"),
                ("downstreamEdges", "fromEntity", "toEntity"),
            ]:
                for edge_entry in lineage_data.get(direction, []):
                    if str(edge_entry[pipeline_field]) != pipeline_id:
                        continue
                    details = edge_entry.get("lineageDetails", {}) or {}
                    if details.get("source") != Source.OpenLineage.value or details.get("pipeline"):
                        continue
                    dataset_id = str(edge_entry[dataset_field])
                    if dataset_id not in event_entity_map:
                        continue
                    from_ref, to_ref = (
                        (
                            EntityReference(id=dataset_id, type=event_entity_map[dataset_id]),
                            EntityReference(id=pipeline_id, type="pipeline"),
                        )
                        if direction == "upstreamEdges"
                        else (
                            EntityReference(id=pipeline_id, type="pipeline"),
                            EntityReference(id=dataset_id, type=event_entity_map[dataset_id]),
                        )
                    )
                    self.metadata.delete_lineage_edge(EntitiesEdge(fromEntity=from_ref, toEntity=to_ref))
        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.warning(
                f"Failed to cleanup pipeline-as-node edges for {pipeline_entity.fullyQualifiedName.root}: {exc}"
            )

    def _launching_pipeline(self, parent: dict, root: dict) -> Pipeline | None:
        """
        The one pipeline holding the task that started a run: the root job's pipeline, written by
        this connector (``<namespace>-<name>`` in any service) or by a native connector (the
        service named after the namespace), when it has that task. Both name the task after the
        part of the job name that follows the root's name (run_status.step_name); a task named
        after the whole job matches too. None when no pipeline, or more than one, has the task.

        Pipelines this ingestion wrote are read by FQN: the search index may not hold them yet,
        and an empty search result stays cached in ``_search_es_entity``.
        """
        root_name = root["name"]
        own_name = f"{root['namespace']}-{root_name}"
        try:
            # A pipeline FQN is "<service>.<name>" with the name quoted when it holds a dot, so a
            # suffix check finds the pipeline in any service without parsing every cached FQN.
            own_fqn_suffix = f".{fqn.quote_name(own_name)}"
            candidates = [
                self._get_by_name_cached(
                    Pipeline, f"{root['namespace']}.{fqn.quote_name(root_name)}", fields=["tasks"]
                ),
                *(
                    self.metadata.get_by_name(entity=Pipeline, fqn=pipeline_fqn, fields=["tasks"])
                    for pipeline_fqn in list(self._known_pipelines)
                    if pipeline_fqn.endswith(own_fqn_suffix)
                ),
                *(
                    self.metadata.es_search_from_fqn(
                        entity_type=Pipeline,
                        fqn_search_string=fqn.prefix_entity_for_wildcard_search(Pipeline, fqn.quote_name(own_name)),
                        fields="tasks",
                    )
                    or []
                ),
            ]
        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.warning("Could not look up the pipeline of %s that started a run: %s", root_name, exc)
            return None
        task_names = {parent["name"], parent["name"].removeprefix(f"{root_name}.")}
        matches = {
            pipeline.id.root: pipeline
            for pipeline in candidates
            if pipeline and any(task.name in task_names for task in pipeline.tasks or [])
        }
        if len(matches) > 1:
            logger.debug(
                "Several pipelines have the task %s that started a run: %s",
                parent["name"],
                sorted(model_str(pipeline.fullyQualifiedName) for pipeline in matches.values()),
            )
        return next(iter(matches.values())) if len(matches) == 1 else None

    def _yield_launch_link(
        self, pipeline_details: OpenLineageEvent, pipeline_entity: Pipeline
    ) -> Iterable[Either[AddLineageRequest]]:
        """A lineage edge from the pipeline whose task started this run to this run's pipeline
        (ADR:2026-11-18-openlineage-runs-are-their-own-pipelines-and-steps-join-their-parent)."""
        launch = launched_by(pipeline_details)
        if launch is None:
            return
        parent, root = launch
        key = (str(pipeline_entity.id.root), parent["namespace"], parent["name"])
        if key in self._launch_links:
            return
        launching = self._launching_pipeline(parent, root)
        if launching is None:
            # The launching pipeline may not be ingested yet; a later event of this run tries again.
            logger.debug("No pipeline has the task %s that started %s", parent["name"], pipeline_details.job["name"])
            return
        self._launch_links[key] = True
        yield Either(
            left=None,
            right=AddLineageRequest(
                edge=EntitiesEdge(
                    fromEntity=EntityReference(id=launching.id, type="pipeline"),
                    toEntity=EntityReference(id=pipeline_entity.id, type="pipeline"),
                    lineageDetails=LineageDetails(
                        description=f"Run started by OpenLineage job: {parent['name']}",
                        source=Source.OpenLineage,
                    ),
                )
            ),
        )

    def yield_pipeline_lineage_details(self, pipeline_details: OpenLineageEvent) -> Iterable[Either[AddLineageRequest]]:  # noqa: C901
        # A failed or aborted job reports the datasets it meant to read and write, not what it wrote.
        if pipeline_details.event_type in FAILED_EVENT_TYPES:
            return

        # Start every event with a fresh resolution cache so results never
        # leak across events and the cache cannot grow without bound.
        self._resolution_cache = LRUCache(maxsize=RESOLUTION_CACHE_MAXSIZE)

        inputs, outputs = pipeline_details.inputs, pipeline_details.outputs

        input_edges: list[LineageNode] = []
        output_edges: list[LineageNode] = []

        for spec in [(inputs, input_edges), (outputs, output_edges)]:
            entities, entity_list = spec
            for entity_data in entities:
                entity_details = self._get_entity_details(entity_data)
                if entity_details.entity_type == "table":
                    resolved = self._resolve_table(entity_data)

                    if resolved:
                        table_entity = self._get_by_name_cached(Table, resolved.fqn)
                        if table_entity:
                            entity_list.append(
                                LineageNode(
                                    fqn=TableFQN(value=resolved.fqn),
                                    uuid=table_entity.id.root,
                                    node_type="table",
                                )
                            )
                        else:
                            logger.warning(f"Table entity not found for: {resolved.fqn}")

                elif entity_details.entity_type == "topic":
                    topic_entity = self._get_topic_entity(entity_details.topic_details)

                    if topic_entity:
                        entity_list.append(
                            LineageNode(
                                fqn=TopicFQN(value=topic_entity.fullyQualifiedName.root),
                                uuid=topic_entity.id.root,
                                node_type="topic",
                            )
                        )
                    else:
                        logger.warning(
                            f"Topic entity not found for topic: {entity_details.topic_details.name} "
                            f"with broker: {entity_details.topic_details.broker_hostname}. "
                            f"Ensure the topic exists in OpenMetadata and the messaging service "
                            f"has matching bootstrapServers."
                        )

        column_lineage = self._get_column_lineage(inputs, outputs)
        indirect_columns = self._get_indirect_columns(inputs, outputs)

        edges = [LineageEdge(from_node=n[0], to_node=n[1]) for n in product(input_edges, output_edges)]

        service_name = self._current_pipeline_service or self.context.get().pipeline_service
        pipeline_name = getattr(self.context.get(), "pipeline", None)
        pipeline_fqn = fqn.build(
            metadata=self.metadata,
            entity_type=Pipeline,
            service_name=service_name,
            pipeline_name=pipeline_name,
        )

        if not pipeline_fqn:
            logger.warning(
                f"Could not build pipeline FQN for service '{service_name}' and "
                f"pipeline '{pipeline_name}', skipping lineage."
            )
            return

        pipeline_entity = self.metadata.get_by_name(entity=Pipeline, fqn=pipeline_fqn)

        if not pipeline_entity:
            logger.warning(f"Pipeline entity not found for {pipeline_fqn}, skipping lineage")
            return

        yield from self._yield_launch_link(pipeline_details, pipeline_entity)

        event_has_no_outputs = not output_edges
        event_has_no_inputs = not input_edges

        single_sided = None
        if event_has_no_outputs and input_edges:
            single_sided = (input_edges, "downstream", True)
        elif event_has_no_inputs and output_edges:
            single_sided = (output_edges, "upstream", False)

        if single_sided:
            dataset_nodes, direction, dataset_is_source = single_sided
            pipeline_node = LineageNode(
                fqn=PipelineFQN(value=pipeline_fqn),
                uuid=pipeline_entity.id.root,
                node_type="pipeline",
            )
            for dataset_node in dataset_nodes:
                if self._has_annotated_pipeline_edge(dataset_node, pipeline_entity, direction=direction):
                    from_fqn, to_fqn = (
                        (dataset_node.fqn.value, pipeline_fqn)
                        if dataset_is_source
                        else (pipeline_fqn, dataset_node.fqn.value)
                    )
                    logger.info(
                        f"Skipping pipeline-as-node edge {from_fqn} -> {to_fqn}: "
                        f"annotated edge already exists with this pipeline on {dataset_node.fqn.value}"
                    )
                    self.status.filter(
                        dataset_node.fqn.value,
                        f"Pipeline-as-node edge skipped: annotated edge with {pipeline_fqn} already exists",
                    )
                else:
                    edge = (
                        LineageEdge(from_node=dataset_node, to_node=pipeline_node)
                        if dataset_is_source
                        else LineageEdge(from_node=pipeline_node, to_node=dataset_node)
                    )
                    edges.append(edge)

        if inputs and outputs and input_edges and output_edges:
            event_entity_map = {str(node.uuid): node.node_type for node in input_edges + output_edges}
            self._cleanup_pipeline_as_node_edges(pipeline_entity, event_entity_map)

        for edge in edges:
            is_pipeline_endpoint = edge.from_node.node_type == "pipeline" or edge.to_node.node_type == "pipeline"
            edge_columns = column_lineage.get(edge.to_node.fqn.value, {}).get(edge.from_node.fqn.value, [])
            edge_indirect = indirect_columns.get(edge.to_node.fqn.value, {}).get(edge.from_node.fqn.value, [])
            dependency_type = self._compute_dependency_type(edge_columns, edge_indirect)
            yield Either(
                right=AddLineageRequest(
                    edge=EntitiesEdge(
                        fromEntity=EntityReference(id=edge.from_node.uuid, type=edge.from_node.node_type),
                        toEntity=EntityReference(id=edge.to_node.uuid, type=edge.to_node.node_type),
                        lineageDetails=LineageDetails(
                            pipeline=(
                                None
                                if is_pipeline_endpoint
                                else EntityReference(
                                    id=pipeline_entity.id.root,
                                    type="pipeline",
                                )
                            ),
                            description=f"Lineage extracted from OpenLineage job: {pipeline_details.job['name']}",
                            source=Source.OpenLineage,
                            columnsLineage=edge_columns,
                            indirectColumns=edge_indirect or None,
                            dependencyType=dependency_type,
                        ),
                    ),
                )
            )

    def get_pipelines_list(self) -> list[Any] | None:
        """Get List of all pipelines"""
        broker = self.service_connection.brokerConfig

        if isinstance(broker, KafkaBrokerConfig):
            yield from self._poll_kafka(broker)
        elif isinstance(broker, KinesisBrokerConfig):
            yield from self._poll_kinesis(broker)
        elif isinstance(broker, NatsBrokerConfig):
            # the base class annotates this producer as a list; the Kafka and Kinesis
            # branches above carry the same suppression through the pyright baseline
            yield from self._poll_nats(broker)  # pyright: ignore[reportReturnType]
        else:
            raise InvalidSourceException(f"Unsupported broker config type: {type(broker)}")

    def _poll_kafka(self, broker: KafkaBrokerConfig) -> Iterable[OpenLineageEvent]:
        """Poll events from Kafka topic.

        A message's offset is stored only when the topology resumes this generator,
        that is once the event it carries has been processed. The consumer commits
        stored offsets in the background and on close, so a run that stops mid-event
        reads that event again next time instead of losing it.
        """
        try:
            consumer = self.client
            session_active = True
            empty_msg_cnt = 0
            pool_timeout = broker.poolTimeout
            # Next unprocessed offset per partition. Nothing polls while the topology
            # processes an event, so a long one outlasts max.poll.interval.ms and the
            # consumer is evicted from its group. It drops the offset stored meanwhile
            # and, once rejoined, hands back events this run already processed.
            next_offsets: dict[int, int] = {}
            while session_active:
                message = consumer.poll(timeout=pool_timeout)
                if message is None or message.error():
                    if message is None:
                        logger.debug("no new messages")
                    else:
                        logger.warning(f"Kafka consumer error: {message.error()}")
                    empty_msg_cnt += 1
                    if empty_msg_cnt * pool_timeout > broker.sessionTimeout:
                        session_active = False
                else:
                    logger.debug(f"new message {message.value()}")
                    empty_msg_cnt = 0
                    partition, offset = message.partition(), message.offset()
                    if offset < next_offsets.get(partition, 0):
                        logger.debug("Skipping offset %s of partition %s, already processed", offset, partition)
                    else:
                        try:
                            _result = message_to_open_lineage_event(json.loads(message.value()))
                            result = self._filter_event_by_types(_result, PROCESSED_EVENT_TYPES)
                            if result:
                                yield result
                        except Exception as e:
                            logger.warning(f"Failed to parse OpenLineage event from Kafka message: {e}")
                            logger.debug(traceback.format_exc())
                        next_offsets[partition] = offset + 1
                    consumer.store_offsets(message=message)

        except Exception as e:
            logger.debug(traceback.format_exc())
            raise InvalidSourceException(f"Failed to read from Kafka: {str(e)}")  # noqa: B904, RUF010

        finally:
            # Commits the offsets stored for processed events and leaves the group.
            consumer.close()

    def _poll_kinesis(self, broker: KinesisBrokerConfig) -> Iterable[OpenLineageEvent]:
        """Poll events from Kinesis Data Stream."""
        try:
            kinesis_client = self.client
            shards = []
            paginator = kinesis_client.get_paginator("list_shards")
            for page in paginator.paginate(StreamName=broker.streamName):
                shards.extend(page.get("Shards", []))

            iterator_type = broker.consumerOffsets.value
            pool_timeout = broker.poolTimeout
            session_timeout = broker.sessionTimeout

            for shard in shards:
                shard_id = shard["ShardId"]
                iterator_resp = kinesis_client.get_shard_iterator(
                    StreamName=broker.streamName,
                    ShardId=shard_id,
                    ShardIteratorType=iterator_type,
                )
                shard_iterator = iterator_resp["ShardIterator"]
                # Reset the inactivity timer for each shard; otherwise the timeout
                # accrued draining the first shard leaves every later shard skipped.
                empty_response_time = 0.0

                while shard_iterator and empty_response_time <= session_timeout:
                    response = kinesis_client.get_records(
                        ShardIterator=shard_iterator,
                        Limit=100,
                    )
                    records = response.get("Records", [])
                    shard_iterator = response.get("NextShardIterator")

                    if not records:
                        empty_response_time += pool_timeout
                        time.sleep(pool_timeout)
                        continue

                    empty_response_time = 0.0
                    for record in records:
                        try:
                            payloads = deaggregate_kinesis_record(record["Data"])
                        except Exception as e:
                            logger.warning(f"Failed to de-aggregate Kinesis record: {e}")
                            logger.debug(traceback.format_exc())
                            continue
                        for payload in payloads:
                            try:
                                data = json.loads(payload)
                                _result = message_to_open_lineage_event(data)
                                result = self._filter_event_by_types(_result, PROCESSED_EVENT_TYPES)
                                if result:
                                    yield result
                            except Exception as e:
                                logger.warning(f"Failed to parse OpenLineage event from Kinesis record: {e}")
                                logger.debug(traceback.format_exc())

                    time.sleep(pool_timeout)

        except Exception as e:
            logger.debug(traceback.format_exc())
            raise InvalidSourceException(f"Failed to read from Kinesis: {str(e)}")  # noqa: B904, RUF010

    def _poll_nats(self, broker: NatsBrokerConfig) -> Iterable[OpenLineageEvent]:
        """Poll events from a NATS JetStream stream until the stream goes quiet."""
        try:
            client = self.client
            # the schema defaults these, but a config built in code can leave them unset;
            # `or` would also swallow a deliberate sessionTimeout of 0, which means "one
            # empty fetch ends the run". poolTimeout and batchSize cannot be 0: the schema
            # rejects them, because a zero wait never advances idle_time
            pool_timeout = _nats_setting(broker.poolTimeout, DEFAULT_NATS_POOL_TIMEOUT)
            session_timeout = _nats_setting(broker.sessionTimeout, DEFAULT_NATS_SESSION_TIMEOUT)
            batch_size = _nats_setting(broker.batchSize, DEFAULT_NATS_BATCH_SIZE)
            # A reused durable keeps its own ackWait and the configured one is only
            # warned about, so pacing the keep-alive off the config would leave the
            # heartbeat slower than the deadline the server is actually applying
            ack_wait = getattr(client, "effective_ack_wait", None)
            if ack_wait is None:
                ack_wait = _nats_setting(broker.ackWait, DEFAULT_NATS_ACK_WAIT)

            idle_time = 0.0
            while idle_time <= session_timeout:
                messages = client.fetch(batch_size, timeout=pool_timeout)
                if not messages:
                    logger.debug("no new messages")
                    idle_time += pool_timeout
                    continue

                idle_time = 0.0
                yield from self._consume_nats_batch(client, messages, ack_wait)

        except Exception as e:
            logger.debug(traceback.format_exc())
            raise InvalidSourceException(f"Failed to read from NATS: {str(e)}")  # noqa: B904, RUF010

    def _consume_nats_batch(self, client: Any, messages: list[Any], ack_wait: float) -> Iterator[OpenLineageEvent]:
        """Yield the ingestible events of one fetched batch, acknowledging each as it goes."""
        # One heartbeat for the whole batch, not one per message: the timers all
        # start together at the fetch, so refreshing the remainder on every
        # message meant N(N-1)/2 blocking round trips -- about 4,950 for the
        # default batch of 100 -- paid even when the pipeline kept up
        with self._batch_keepalive(client, messages, ack_wait) as leaving_batch:
            for message in messages:
                parsed = self._parse_nats_event(message)
                if parsed:
                    yield parsed

                # Dropped from the heartbeat first, so a refresh is never sent for
                # a message that has already been acknowledged
                leaving_batch(message)

                # Acknowledged once the connector has handed the event on. The
                # ingestion pipeline reports its own failures in the run status and
                # does not report them back here, so redelivery covers a run that
                # died mid-batch, not an event the pipeline rejected.
                try:
                    client.ack(message)
                except Exception as e:
                    # The event stays unacknowledged and comes back next run; that
                    # is better than losing the rest of this batch
                    logger.warning("Failed to acknowledge a NATS message: %s", e)
                    logger.debug(traceback.format_exc())

    def _parse_nats_event(self, message: Any) -> OpenLineageEvent | None:
        """The event a NATS message carries, or None when it is unparseable or filtered out."""
        try:
            event = message_to_open_lineage_event(json.loads(message.data))
            return self._filter_event_by_types(
                event,
                [EventType.COMPLETE, EventType.RUNNING, EventType.START],
            )
        except Exception as e:
            logger.warning("Failed to parse OpenLineage event from NATS message: %s", e)
            logger.debug(traceback.format_exc())
            return None

    @contextmanager
    def _batch_keepalive(self, client: Any, messages: list[Any], ack_wait: float) -> Iterator[Callable[[Any], None]]:
        """Refresh the batch's acknowledgement timers while it is being processed.

        The timers all start together at the fetch, and this generator is suspended at its
        `yield` for as long as the pipeline works on an event, so nothing of ours runs in
        that window. Without a refresh, a pipeline slower than `ackWait` has its events
        redelivered while they are still being processed -- duplicating the lineage write
        and spending `maxDeliver` attempts on a run that never failed.

        Nothing is sent until the batch has been held for half of `ackWait`, so a batch
        that keeps up costs no control traffic at all.

        The yielded callable drops a message from the heartbeat. Callers use it before
        acknowledging, which is what keeps a refresh from racing the acknowledgement of
        the same message.
        """
        pending: dict[int, Any] = {id(message): message for message in messages}
        lock = threading.Lock()
        stop = threading.Event()
        # Below the deadline as well as above the floor: the schema allows an ackWait of
        # 1, where the floor alone would schedule the first refresh at the very moment
        # the server gives up on the message
        interval = min(max(ack_wait / 2.0, MIN_NATS_KEEPALIVE_INTERVAL), ack_wait * 0.8)

        def _leaving_batch(message: Any) -> None:
            with lock:
                pending.pop(id(message), None)

        def _heartbeat() -> None:
            while not stop.wait(interval):
                with lock:
                    still_waiting = list(pending.values())
                if still_waiting:
                    self._keep_batch_alive(client, still_waiting)

        thread = threading.Thread(target=_heartbeat, name="openmetadata-nats-keepalive", daemon=True)
        thread.start()
        try:
            yield _leaving_batch
        finally:
            stop.set()
            thread.join(timeout=interval)

    @staticmethod
    def _keep_batch_alive(client: Any, pending: list[Any]) -> None:
        """Reset the acknowledgement timer of the events still waiting in the batch."""
        for message in pending:
            try:
                client.in_progress(message)
            except Exception as e:
                logger.debug("Could not extend the NATS acknowledgement timer: %s", e)

    def get_pipeline_name(self, pipeline_details: OpenLineageEvent) -> str:
        return OpenlineageSource._render_pipeline_name(pipeline_details)

    def yield_pipeline_status(self, pipeline_details: OpenLineageEvent) -> Iterable[Either[OMetaPipelineStatus]]:
        pipeline_name = self.get_pipeline_name(pipeline_details)
        try:
            update = build_run_update(pipeline_details)
            if update is None:
                return
            pipeline_fqn = fqn.build(
                metadata=self.metadata,
                entity_type=Pipeline,
                service_name=self._current_pipeline_service,
                pipeline_name=pipeline_name,
            )
            if not pipeline_fqn:
                logger.warning("Could not build the FQN of pipeline '%s', skipping its run status.", pipeline_name)
                return
            rows = self.metadata.list_pipeline_statuses(
                pipeline_fqn, update.run_key, update.run_key + RUN_KEY_WINDOW_MS - 1
            )
            placed = place_run(rows, update)
            if placed is None:
                logger.warning(
                    "Every status key of pipeline %s within %d ms of run %s is taken, skipping its run status.",
                    pipeline_fqn,
                    RUN_KEY_WINDOW_MS,
                    update.run_id,
                )
                return
            status = merge_run_status(*placed)
            if status:
                yield Either(left=None, right=OMetaPipelineStatus(pipeline_fqn=pipeline_fqn, pipeline_status=status))
        except Exception as exc:
            yield Either(
                left=StackTraceError(
                    name=pipeline_name,
                    error=f"Failed to record the run status of pipeline {pipeline_name}: {exc}",
                    stackTrace=traceback.format_exc(),
                ),
                right=None,
            )

    def mark_pipelines_as_deleted(self):
        """
        OpenLineage pipelines are coming from streaming data and hence subsequent executions of ingestion processes
        can cause deletion of a pipeline. Because of this we turn off pipeline deletion by overwriting this method
        and leaving it blank. Setting 'Mark Deleted Pipelines' in ingestion process will have no effect!
        """
