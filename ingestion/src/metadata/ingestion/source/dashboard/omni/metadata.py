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
"""Omni source module -- ingests models/topics as data models, documents as
dashboards with charts, and builds lineage from warehouse tables through
topics to dashboards."""

import re
import traceback
from collections import defaultdict
from collections.abc import Iterable
from typing import Any, cast

from cachetools import LRUCache
from pydantic import BaseModel

from metadata.generated.schema.api.data.createChart import CreateChartRequest
from metadata.generated.schema.api.data.createDashboard import CreateDashboardRequest
from metadata.generated.schema.api.data.createDashboardDataModel import (
    CreateDashboardDataModelRequest,
)
from metadata.generated.schema.api.lineage.addLineage import AddLineageRequest
from metadata.generated.schema.entity.data.chart import Chart
from metadata.generated.schema.entity.data.dashboard import Dashboard
from metadata.generated.schema.entity.data.dashboardDataModel import (
    DashboardDataModel,
    DataModelType,
)
from metadata.generated.schema.entity.data.table import Column, DataType, Table
from metadata.generated.schema.entity.services.connections.dashboard.omniConnection import (
    OmniConnection,
)
from metadata.generated.schema.entity.services.databaseService import DatabaseService
from metadata.generated.schema.entity.services.ingestionPipelines.status import (
    StackTraceError,
)
from metadata.generated.schema.metadataIngestion.workflow import (
    Source as WorkflowSource,
)
from metadata.generated.schema.type.basic import (
    EntityName,
    FullyQualifiedEntityName,
    Markdown,
    SourceUrl,
)
from metadata.generated.schema.type.entityReferenceList import EntityReferenceList
from metadata.ingestion.api.models import Either
from metadata.ingestion.api.steps import InvalidSourceException
from metadata.ingestion.lineage.models import ConnectionTypeDialectMapper, Dialect
from metadata.ingestion.lineage.parser import LineageParser
from metadata.ingestion.models.barrier import Barrier
from metadata.ingestion.models.ometa_classification import OMetaTagAndClassification
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.ometa.utils import model_str
from metadata.ingestion.source.dashboard.dashboard_service import DashboardServiceSource
from metadata.ingestion.source.dashboard.omni.client import canonical_ref
from metadata.ingestion.source.dashboard.omni.models import (
    OmniDashboardDocument,
    OmniDocument,
    OmniField,
    OmniTopic,
    QueryPresentation,
)
from metadata.ingestion.source.database.column_helpers import truncate_column_name
from metadata.utils import fqn
from metadata.utils.filters import (
    filter_by_chart,
    filter_by_dashboard,
    filter_by_datamodel,
)
from metadata.utils.fqn import build_es_fqn_search_string
from metadata.utils.helpers import get_standard_chart_type
from metadata.utils.logger import ingestion_logger

logger = ingestion_logger()

# Project name for documents that don't live in a folder. Must be non-null so the
# base class does not filter folderless dashboards out via projectFilterPattern.
DEFAULT_PROJECT = "default"

# Classification holding the labels Omni documents carry.
OMNI_TAG_CATEGORY = "OmniLabels"

# Bound the data model entity cache so it cannot grow unbounded on large catalogs.
DATAMODEL_CACHE_SIZE = 1000

# Marker the bulk data-model producer appends after all topics so the processor
# can emit data-model -> table lineage once every data model has been written,
# independent of whether the instance has any dashboards.
_DATAMODEL_LINEAGE_SENTINEL = object()

OMNI_SQL_VIEW_REF = re.compile(r"\$\{([^}]+)\}")
OMNI_SQL_VIEW_PLACEHOLDER = "omni_view_ref"
OMNI_SQL_TABLE_CANDIDATES = 10
OMNI_SQL_DIALECT_CACHE_SIZE = 100
OMNI_SQL_SEARCH_SPECIALS = ("\\", "*", "?")
OMNI_SQL_DOLLAR_QUOTE = re.compile(r"\$(?:[A-Za-z_][A-Za-z0-9_]*)?\$")
OMNI_SQL_SEARCH_WILDCARDS = frozenset("*?")
OMNI_SQL_WORD_CHARS = frozenset("ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_$")
OMNI_SQL_BACKSLASH_ESCAPE_DIALECTS = frozenset(
    {
        Dialect.BIGQUERY,
        Dialect.CLICKHOUSE,
        Dialect.DATABRICKS,
        Dialect.HIVE,
        Dialect.MARIADB,
        Dialect.MYSQL,
        Dialect.SNOWFLAKE,
        Dialect.SPARKSQL,
        Dialect.STARROCKS,
    }
)
OMNI_SQL_BACKTICK_DIALECTS = frozenset(
    {
        Dialect.BIGQUERY,
        Dialect.CLICKHOUSE,
        Dialect.DATABRICKS,
        Dialect.HIVE,
        Dialect.MARIADB,
        Dialect.MYSQL,
        Dialect.SPARKSQL,
        Dialect.STARROCKS,
    }
)
OMNI_SQL_DOUBLE_QUOTE_STRING_DIALECTS = OMNI_SQL_BACKTICK_DIALECTS - {Dialect.CLICKHOUSE}
OMNI_SQL_DOLLAR_QUOTE_DIALECTS = frozenset({Dialect.POSTGRES, Dialect.REDSHIFT, Dialect.SNOWFLAKE})
OMNI_SQL_HASH_COMMENT_DIALECTS = frozenset({Dialect.BIGQUERY, Dialect.MARIADB, Dialect.MYSQL, Dialect.STARROCKS})
OMNI_SQL_SLASH_COMMENT_DIALECTS = frozenset({Dialect.SNOWFLAKE})
OMNI_SQL_ESCAPE_STRING_DIALECTS = frozenset({Dialect.POSTGRES})
OMNI_SQL_TRIPLE_QUOTE_DIALECTS = frozenset({Dialect.BIGQUERY})
OMNI_SQL_NESTED_COMMENT_DIALECTS = frozenset({Dialect.POSTGRES})

# Map Omni field data types to OpenMetadata column types.
OMNI_DATATYPE_MAP = {
    "string": DataType.STRING,
    "number": DataType.DOUBLE,
    "integer": DataType.INT,
    "int": DataType.INT,
    "float": DataType.FLOAT,
    "double": DataType.DOUBLE,
    "boolean": DataType.BOOLEAN,
    "date": DataType.DATE,
    "datetime": DataType.DATETIME,
    "timestamp": DataType.TIMESTAMP,
}


def _quoted_end(sql: str, start: int, backslash_escapes: bool) -> int:
    """Index just past the quoted string or identifier that opens at ``start``."""
    quote, index = sql[start], start + 1
    while index < len(sql):
        if backslash_escapes and sql[index] == "\\":
            index += 2
        elif sql[index] != quote:
            index += 1
        elif sql.startswith(quote, index + 1):
            index += 2
        else:
            return index + 1
    return len(sql)


def _block_comment_end(sql: str, start: int, nested: bool) -> int:
    """Index just past the block comment that opens at ``start``."""
    depth, index = 1, start + 2
    while index < len(sql):
        if sql.startswith("*/", index):
            depth -= 1
            index += 2
            if depth == 0:
                return index
        elif nested and sql.startswith("/*", index):
            depth += 1
            index += 2
        else:
            index += 1
    return len(sql)


def _is_escape_string(sql: str, start: int, dialect: Dialect | None) -> bool:
    """Whether the quote at ``start`` opens a PostgreSQL ``E'...'`` string."""
    return (
        dialect in OMNI_SQL_ESCAPE_STRING_DIALECTS
        and sql[start] == "'"
        and start > 0
        and sql[start - 1] in "eE"
        and (start == 1 or sql[start - 2] not in OMNI_SQL_WORD_CHARS)
    )


def scan_omni_sql(sql: str, dialect: Dialect | None) -> str:
    """Blank out comments, leaving strings, identifiers and ``${}`` refs intact; a None dialect is unknown."""
    quotes = "'\"" + ("`" if dialect is None or dialect in OMNI_SQL_BACKTICK_DIALECTS else "")
    slash_comments = dialect is None or dialect in OMNI_SQL_SLASH_COMMENT_DIALECTS
    out: list[str] = []
    index = 0
    while index < len(sql):
        char = sql[index]
        dollar = OMNI_SQL_DOLLAR_QUOTE.match(sql, index) if dialect in OMNI_SQL_DOLLAR_QUOTE_DIALECTS else None
        triple = sql[index : index + 3] if dialect in OMNI_SQL_TRIPLE_QUOTE_DIALECTS else ""
        if triple in ("'''", '"""'):
            end = _triple_quoted_end(sql, index)
            out.append(sql[index:end])
        elif char in quotes:
            is_string = char == "'" or (char == '"' and dialect in OMNI_SQL_DOUBLE_QUOTE_STRING_DIALECTS)
            backslash_escapes = is_string and (
                dialect in OMNI_SQL_BACKSLASH_ESCAPE_DIALECTS or _is_escape_string(sql, index, dialect)
            )
            end = _quoted_end(sql, index, backslash_escapes)
            out.append(sql[index:end])
        elif dollar:
            close = sql.find(dollar.group(), dollar.end())
            end = len(sql) if close < 0 else close + len(dollar.group())
            out.append(sql[index:end])
        elif sql.startswith("/*", index):
            end = _block_comment_end(sql, index, dialect in OMNI_SQL_NESTED_COMMENT_DIALECTS)
            out.append(" ")
        elif (
            sql.startswith("--", index)
            or (slash_comments and sql.startswith("//", index))
            or (dialect in OMNI_SQL_HASH_COMMENT_DIALECTS and char == "#")
        ):
            close = sql.find("\n", index)
            end = len(sql) if close < 0 else close
            out.append(" ")
        else:
            end = index + 1
            out.append(char)
        index = end
    return "".join(out)


def _triple_quoted_end(sql: str, start: int) -> int:
    """Index just past the BigQuery triple-quoted string that opens at ``start``."""
    delimiter, index = sql[start : start + 3], start + 3
    while index < len(sql):
        if sql[index] == "\\":
            index += 2
        elif sql.startswith(delimiter, index):
            return index + 3
        else:
            index += 1
    return len(sql)


def _search_literal(name: str | None) -> str | None:
    """A name with the search syntax characters escaped, so it matches only itself."""
    if name is None:
        return None
    for special in OMNI_SQL_SEARCH_SPECIALS:
        name = name.replace(special, "\\" + special)
    return name


def _is_literal_name(name: str) -> bool:
    """Whether a name is non-blank and carries no search wildcard."""
    return bool(name.strip()) and not OMNI_SQL_SEARCH_WILDCARDS & set(name)


def _fold_display_name(name: str | None) -> str:
    """Fold a user display name for matching between the two Omni directories."""
    return (name or "").strip().casefold()


class OmniDashboardDetails(BaseModel):
    """Wrapper pairing a document with its expanded dashboard payload."""

    document: OmniDocument
    dashboard: OmniDashboardDocument


class OmniSource(DashboardServiceSource):
    """Omni Source Class."""

    @classmethod
    def create(
        cls,
        config_dict: dict,
        metadata: OpenMetadata,
        pipeline_name: str | None = None,
    ):
        config: WorkflowSource = WorkflowSource.model_validate(config_dict)
        connection: OmniConnection = config.serviceConnection.root.config  # pyright: ignore[reportAssignmentType,reportOptionalMemberAccess]
        if not isinstance(connection, OmniConnection):
            raise InvalidSourceException(f"Expected OmniConnection, but got {connection}")
        return cls(config, metadata)

    def __init__(self, config: WorkflowSource, metadata: OpenMetadata):
        super().__init__(config, metadata)
        self.topics: list[OmniTopic] = []
        # Maps a tile reference -> list of matching topics. A list, not a single
        # value, so we can detect cross-model name collisions and avoid silently
        # misrouting lineage to the wrong model's data model. The two indexes are
        # kept apart so a reference that names a data model outright wins over one
        # that only matches another data model's base view.
        self._topic_name_index: dict = defaultdict(list)
        self._topic_alias_index: dict = defaultdict(list)
        # Owner email by folded display name, and the resolved owner references.
        self._owner_email_by_name: dict = {}
        self._owner_ref_cache: dict = {}
        # Track which db-service prefixes have had table lineage emitted, so each
        # configured dbServicePrefix is attempted exactly once.
        self._datamodel_table_lineage_prefixes: set = set()
        # Bounded cache of resolved data model entities (negative caching included).
        self._datamodel_cache: LRUCache = LRUCache(maxsize=DATAMODEL_CACHE_SIZE)
        self._sql_dialects: LRUCache = LRUCache(maxsize=OMNI_SQL_DIALECT_CACHE_SIZE)
        self._logged_unscoped_sql_tiles = False
        self._usable_db_service_prefixes: list[str] | None = None

    def prepare(self):
        """Fetch models and resolve their topics once, up front.

        The data-model filter pattern is applied here, once, so a filtered-out
        topic is absent everywhere downstream (bulk data models, the lineage
        index and lineage emission) rather than being filtered inconsistently.
        """
        for model in self.client.get_models() or []:
            for topic in self.client.get_model_topics(model) or []:
                datamodel_name = self._datamodel_name(topic)
                if filter_by_datamodel(self.source_config.dataModelFilterPattern, datamodel_name):
                    self.status.filter(datamodel_name, "Data model (Topic) filtered out.")
                    continue
                self.topics.append(topic)
                for key in self._topic_name_keys(topic):
                    self._topic_name_index[key].append(topic)
                for key in self._topic_alias_keys(topic):
                    self._topic_alias_index[key].append(topic)
        logger.info("Fetched %d Omni topics across models", len(self.topics))
        if self.source_config.includeOwners:
            self._load_owner_emails()

    @classmethod
    def _topic_name_keys(cls, topic: OmniTopic) -> set[str]:
        """Reference keys that name this topic/view itself.

        Includes the bare name and, when the base schema is known, the
        schema-qualified form (``schema.name``). Indexing the qualified form lets a
        qualified reference resolve to the correct schema's topic instead of being
        stripped to a bare leaf that could match an unrelated model/schema.
        """
        keys = {canonical_ref(topic.name)}
        if topic.base_schema:
            keys.add(canonical_ref(f"{topic.base_schema}.{topic.name}"))
        keys.update(canonical_ref(alias) for alias in topic.aliases)
        return keys

    @classmethod
    def _topic_alias_keys(cls, topic: OmniTopic) -> set[str]:
        """Reference keys that point at this topic's base view rather than itself.

        A curated topic and the physical view it sits on are both ingested as data
        models, so a reference naming that view must not be treated as ambiguous
        between the two -- it belongs to the view.
        """
        if not topic.base_view:
            return set()
        keys = {canonical_ref(topic.base_view)}
        if topic.base_schema:
            keys.add(canonical_ref(f"{topic.base_schema}.{topic.base_view}"))
        return keys - cls._topic_name_keys(topic)

    # -- data models (topics) ----------------------------------------------

    def list_datamodels(self) -> Iterable:
        """Producer for the bulk data model topology node."""
        if not self.source_config.includeDataModels:
            return
        # Topics are already filtered in prepare(); emit them all, then a sentinel
        # so the processor can draw table lineage once they are persisted (even when
        # the instance has no dashboards).
        yield from self.topics
        yield _DATAMODEL_LINEAGE_SENTINEL

    @staticmethod
    def _datamodel_name(topic: OmniTopic) -> str:
        # Qualify by model so identically-named views/topics in different models do
        # not collide on the same data model FQN (and so lineage cannot misroute).
        return f"{topic.model_name or topic.model_id}.{topic.name}"

    def _resolve_topic(self, table_ref: str | None) -> OmniTopic | None:
        """Resolve a tile's table/view reference to a single topic.

        Returns None when the reference is unknown or several data models share it
        (the same name in two models, or two topics of one model sitting on a base
        view that has no data model of its own), so we never attach lineage to the
        wrong data model.
        """
        if not table_ref:
            return None
        # Both bare and schema-qualified forms are indexed in prepare(), so a
        # qualified reference matches the correct schema's topic. We deliberately do
        # NOT strip a qualifier down to its bare leaf: that could match an unrelated
        # topic and misroute lineage, so an unmatched qualified reference is left
        # unresolved instead.
        key = canonical_ref(table_ref)
        for index in (self._topic_name_index, self._topic_alias_index):
            matches: list[OmniTopic] = index.get(key) or []
            if len(matches) == 1:
                return matches[0]
            if len(matches) > 1:
                # Only a name-index hit names a topic; an alias hit names a shared
                # base view, so a topic spelled like its leaf must not win the tie.
                exact = self._exact_name_match(table_ref, matches) if index is self._topic_name_index else None
                if exact:
                    return exact
                logger.warning(
                    "Ambiguous tile reference %r matches data models %s; skipping lineage",
                    table_ref,
                    ", ".join(sorted(self._datamodel_name(match) for match in matches)),
                )
                return None
        return None

    @staticmethod
    def _exact_name_match(table_ref: str, matches: list[OmniTopic]) -> OmniTopic | None:
        """Pick the one same-model match whose name is spelled exactly as the reference's leaf."""
        if len({topic.model_id for topic in matches}) != 1:
            return None
        leaf = table_ref.replace("__", ".").replace("/", ".").rpartition(".")[-1]
        exact = [topic for topic in matches if topic.name == leaf]
        return exact[0] if len(exact) == 1 else None

    def _get_columns(self, fields: list[OmniField]) -> list[Column]:
        columns: list[Column] = []
        for field in fields or []:
            try:
                columns.append(
                    Column(
                        name=truncate_column_name(field.name),
                        displayName=field.label or field.name,
                        dataType=OMNI_DATATYPE_MAP.get((field.data_type or "").lower(), DataType.UNKNOWN),
                        dataTypeDisplay=field.data_type or field.field_type or "Omni Field",
                        description=Markdown(field.description) if field.description else None,
                    )
                )
            except Exception as exc:  # pylint: disable=broad-except
                logger.debug(traceback.format_exc())
                logger.warning("Error building column %s: %s", field.name, exc)
        return columns

    def yield_bulk_datamodel(self, model) -> Iterable[Either]:
        # The producer appends a sentinel after all topics: once we see it, every
        # data model has been yielded, so we flush and draw table lineage. This
        # makes table lineage independent of whether any dashboard exists.
        if model is _DATAMODEL_LINEAGE_SENTINEL:
            yield from self._yield_bulk_datamodel_lineage()
            return
        try:
            datamodel_request = CreateDashboardDataModelRequest(
                name=EntityName(self._datamodel_name(model)),
                displayName=model.label or model.name,
                description=Markdown(model.description) if model.description else None,
                service=FullyQualifiedEntityName(self.context.get().dashboard_service),
                dataModelType=DataModelType.OmniDataModel.value,
                serviceType=self.service_connection.type.value,
                columns=self._get_columns(model.fields),
                project=model.model_name,
            )
            yield Either(right=datamodel_request)
            self.register_record_datamodel(datamodel_request=datamodel_request)
        except Exception as exc:  # pylint: disable=broad-except
            yield Either(
                left=StackTraceError(
                    name=model.name,
                    error=f"Error yielding Data Model [{model.name}]: {exc}",
                    stackTrace=traceback.format_exc(),
                )
            )

    def _yield_bulk_datamodel_lineage(self) -> Iterable[Either]:
        """Flush the written data models, then draw their warehouse-table lineage.

        Runs in the bulk data-model stage (before any dashboard is processed), so
        table lineage is emitted even for models/topics that no dashboard uses.
        """
        # Persist the data models buffered by this stage before resolving them.
        yield Either(right=Barrier(reason="omni_datamodel_lineage_flush"))
        for db_service_prefix in self.get_db_service_prefixes() or [None]:
            for lineage in self._yield_datamodel_table_lineage(db_service_prefix) or []:
                yield from self.yield_lineage_request(lineage)

    def _yield_datamodel_table_lineage(
        self, db_service_prefix: str | None = None
    ) -> Iterable[Either[AddLineageRequest]]:
        """Yield warehouse-table -> data-model lineage for every topic that resolves
        to a physical table, once per configured db-service prefix."""
        prefix_key = db_service_prefix or "__none__"
        if prefix_key in self._datamodel_table_lineage_prefixes:
            return
        self._datamodel_table_lineage_prefixes.add(prefix_key)
        for topic in self.topics:
            if not topic.base_table:
                continue
            datamodel_entity = self._get_datamodel_entity(topic)
            table_entity = self._get_table_entity(topic, db_service_prefix)
            if datamodel_entity and table_entity:
                lineage = self._get_add_lineage_request(to_entity=datamodel_entity, from_entity=table_entity)
                if lineage:
                    yield lineage

    # -- dashboards ---------------------------------------------------------

    def get_dashboards_list(self) -> list[OmniDocument] | None:
        dashboards = []
        for doc in self.client.get_documents() or []:
            if not (doc.hasDashboard or doc.hasApp) or doc.deleted:
                continue
            if filter_by_dashboard(self.source_config.dashboardFilterPattern, doc.name or doc.identifier):
                self.status.filter(doc.name or doc.identifier, "Dashboard Pattern not allowed")
                continue
            dashboards.append(doc)
        return dashboards

    def get_dashboard_name(self, dashboard: OmniDocument) -> str | None:
        return dashboard.name or dashboard.identifier

    def get_project_name(self, dashboard_details: OmniDashboardDetails) -> str | None:
        """Project = the Omni folder the document lives in.

        Returns a non-null value even for folderless documents: the base
        ``DashboardServiceSource`` filters out a dashboard whenever a (possibly
        empty) ``projectFilterPattern`` is set and the project name is null, which
        would silently drop every folderless dashboard.
        """
        folder = dashboard_details.document.folder if dashboard_details and dashboard_details.document else None
        if folder and (folder.path or folder.name):
            return folder.path or folder.name
        return DEFAULT_PROJECT

    def get_dashboard_details(self, dashboard: OmniDocument) -> OmniDashboardDetails | None:
        dashboard_doc = self.client.get_dashboard_document(dashboard.identifier)
        if not dashboard_doc:
            return None
        return OmniDashboardDetails(document=dashboard, dashboard=dashboard_doc)

    def yield_dashboard(self, dashboard_details: OmniDashboardDetails) -> Iterable[Either[CreateDashboardRequest]]:
        if not dashboard_details:
            return
        document = dashboard_details.document
        try:
            dashboard_request = CreateDashboardRequest(
                name=EntityName(document.identifier),
                displayName=document.name,
                description=Markdown(document.description) if document.description else None,
                charts=[
                    FullyQualifiedEntityName(
                        fqn.build(
                            self.metadata,
                            entity_type=Chart,
                            service_name=self.context.get().dashboard_service,
                            chart_name=chart,
                        )
                    )
                    for chart in self.context.get().charts or []
                ],
                service=FullyQualifiedEntityName(self.context.get().dashboard_service),
                sourceUrl=SourceUrl(document.url) if document.url else None,
                owners=self.get_owner_ref(dashboard_details=dashboard_details),
                tags=self.get_tag_labels(
                    entity_fqn=fqn._build(vars(self.context.get())["dashboard_service"], document.identifier),
                    tags=document.label_names,
                    classification_name=OMNI_TAG_CATEGORY,
                ),
            )
            yield Either(right=dashboard_request)
            self.register_record(dashboard_request=dashboard_request)
        except Exception as exc:  # pylint: disable=broad-except
            yield Either(
                left=StackTraceError(
                    name="Dashboard",
                    error=f"Error yielding dashboard for {document.identifier}: {exc}",
                    stackTrace=traceback.format_exc(),
                )
            )

    def yield_dashboard_chart(self, dashboard_details: OmniDashboardDetails) -> Iterable[Either[CreateChartRequest]]:
        if not dashboard_details:
            return
        document = dashboard_details.document
        owners = self.get_owner_ref(dashboard_details=dashboard_details)
        for idx, tile in enumerate(dashboard_details.dashboard.queryPresentations or []):
            try:
                chart_display = tile.name or f"Tile {idx}"
                if filter_by_chart(self.source_config.chartFilterPattern, chart_display):
                    self.status.filter(chart_display, "Chart Pattern not allowed")
                    continue
                chart_request = CreateChartRequest(
                    name=EntityName(f"{document.identifier}.{idx}"),
                    displayName=chart_display,
                    chartType=get_standard_chart_type(tile.chartType) if tile.chartType else None,
                    service=FullyQualifiedEntityName(self.context.get().dashboard_service),
                    sourceUrl=SourceUrl(document.url) if document.url else None,
                    owners=owners,
                )
                yield Either(right=chart_request)
                self.register_record_chart(chart_request=chart_request)
            except Exception as exc:  # pylint: disable=broad-except
                yield Either(
                    left=StackTraceError(
                        name="Chart",
                        error=f"Error yielding chart {idx} for {document.identifier}: {exc}",
                        stackTrace=traceback.format_exc(),
                    )
                )

    # -- tags ---------------------------------------------------------------

    def yield_tags(self, dashboard_details: OmniDashboardDetails) -> Iterable[Either[OMetaTagAndClassification]]:
        """Yield the classification and tags for a document's labels."""
        if not dashboard_details or not self.source_config.includeTags:
            return
        yield from self.yield_tag_definitions(
            tags=dashboard_details.document.label_names,
            classification_name=OMNI_TAG_CATEGORY,
            tag_description="Omni Label",
            classification_description="Labels associated with Omni documents",
        )

    # -- lineage ------------------------------------------------------------

    def _get_table_entity(
        self,
        topic: OmniTopic,
        db_service_prefix: str | None = None,
    ) -> Table | None:
        """Resolve a topic's base view to a warehouse table entity."""
        if not topic.base_table:
            return None
        (
            prefix_service_name,
            prefix_database_name,
            prefix_schema_name,
            prefix_table_name,
        ) = self.parse_db_service_prefix(db_service_prefix)
        try:
            fqn_search_string = build_es_fqn_search_string(
                service_name=prefix_service_name or "*",
                database_name=prefix_database_name or topic.base_database,
                schema_name=prefix_schema_name or topic.base_schema,
                table_name=prefix_table_name or topic.base_table,
            )
            return self.metadata.search_in_any_service(
                entity_type=Table,
                fqn_search_string=fqn_search_string,
            )
        except Exception as exc:  # pylint: disable=broad-except
            logger.debug(traceback.format_exc())
            logger.warning("Error resolving table for topic %s: %s", topic.name, exc)
        return None

    def _get_datamodel_entity(self, topic: OmniTopic) -> DashboardDataModel | None:
        """Resolve (and cache) the persisted data model entity for a topic."""
        key = self._datamodel_name(topic)
        if key not in self._datamodel_cache:
            datamodel_fqn = fqn.build(
                self.metadata,
                entity_type=DashboardDataModel,
                service_name=self.context.get().dashboard_service,
                data_model_name=key,
            )
            self._datamodel_cache[key] = (
                self.metadata.get_by_name(entity=DashboardDataModel, fqn=datamodel_fqn) if datamodel_fqn else None
            )
        return self._datamodel_cache[key]

    def yield_dashboard_lineage_details(
        self,
        dashboard_details: OmniDashboardDetails,
        db_service_prefix: str | None = None,
    ) -> Iterable[Either[AddLineageRequest]]:
        """Yield warehouse-table -> topic -> dashboard lineage for this dashboard, once across all prefixes."""
        db_service_prefixes = self.get_db_service_prefixes()
        if not dashboard_details or db_service_prefix != next(iter(db_service_prefixes), None):
            return

        dashboard_fqn = fqn.build(
            self.metadata,
            entity_type=Dashboard,
            service_name=self.context.get().dashboard_service,
            dashboard_name=dashboard_details.document.identifier,
        )
        dashboard_entity = self.metadata.get_by_name(entity=Dashboard, fqn=dashboard_fqn)

        warehouse_prefixes = self._warehouse_prefixes()
        sql_tiles = self._sql_tiles(dashboard_details)
        sql_tables: list[Table] = []
        if sql_tiles and dashboard_entity and warehouse_prefixes:
            sql_tables, unresolved = self._sql_tile_tables(dashboard_details, sql_tiles, warehouse_prefixes)
            if unresolved:
                keep_existing = bool(self.source_config.overrideLineage)
                yield Either(
                    left=StackTraceError(
                        name=f"{dashboard_details.document.identifier} Lineage",
                        error=(
                            f"{unresolved} table reference(s) in the SQL tiles of document"
                            f" {dashboard_details.document.identifier} could not be resolved completely"
                            + ("; keeping its existing lineage" if keep_existing else "")
                        ),
                        stackTrace=None,
                    ),
                    right=None,
                )
                if keep_existing:
                    return
        elif sql_tiles and not warehouse_prefixes and not self._logged_unscoped_sql_tiles:
            self._logged_unscoped_sql_tiles = True
            logger.info(
                "No usable dbServicePrefixes configured: Omni SQL tiles get lineage from the Omni views they"
                " reference, not from the warehouse tables they name"
            )

        # Data-model -> warehouse-table lineage is emitted from the bulk data-model
        # stage (see ``_yield_bulk_datamodel_lineage``) so it does not depend on a
        # dashboard being present. Here we only draw dashboard <- data-model edges
        # for the tiles of this dashboard.
        dialect = self._prefix_dialect(warehouse_prefixes[0]) if warehouse_prefixes else None
        seen_topics = set()
        for tile in dashboard_details.dashboard.queryPresentations or []:
            for topic in self._tile_topics(tile, dialect):
                if self._datamodel_name(topic) in seen_topics:
                    continue
                seen_topics.add(self._datamodel_name(topic))
                try:
                    datamodel_entity = self._get_datamodel_entity(topic)
                    if datamodel_entity and dashboard_entity:
                        lineage = self._get_add_lineage_request(
                            to_entity=dashboard_entity, from_entity=datamodel_entity
                        )
                        if lineage:
                            yield lineage
                except Exception as exc:  # pylint: disable=broad-except
                    yield Either(
                        left=StackTraceError(
                            name=f"{dashboard_details.document.identifier} Lineage",
                            error=f"Error yielding lineage for topic {topic.name}: {exc}",
                            stackTrace=traceback.format_exc(),
                        ),
                        right=None,
                    )

        if not dashboard_entity:
            return
        for table_entity in sql_tables:
            lineage = self._get_add_lineage_request(to_entity=dashboard_entity, from_entity=table_entity)
            if lineage:
                yield lineage

    def _sql_dialect(self, db_service_name: str) -> Dialect | None:
        db_service = self.metadata.get_by_name(entity=DatabaseService, fqn=db_service_name)
        return ConnectionTypeDialectMapper.dialect_of(db_service.serviceType.value) if db_service else None

    def _warehouse_prefixes(self) -> list[str]:
        """The dbServicePrefixes whose every part is non-blank and free of search wildcards."""
        if self._usable_db_service_prefixes is None:
            prefixes = self.get_db_service_prefixes()
            self._usable_db_service_prefixes = [
                prefix for prefix in prefixes if all(_is_literal_name(part) for part in prefix.split("."))
            ]
            ignored = len(prefixes) - len(self._usable_db_service_prefixes)
            if ignored:
                logger.warning(
                    "Ignoring %d dbServicePrefixes with a blank or wildcard part for Omni SQL tile lineage", ignored
                )
        return self._usable_db_service_prefixes

    def _prefix_dialect(self, db_service_prefix: str) -> Dialect | None:
        """Dialect of a prefix's database service, or None when the service is missing or cannot be read."""
        service_name = self.parse_db_service_prefix(db_service_prefix)[0] or ""
        if service_name not in self._sql_dialects:
            try:
                dialect = self._sql_dialect(service_name)
            except Exception as exc:  # pylint: disable=broad-except
                logger.debug(traceback.format_exc())
                logger.warning("Could not read database service %r for Omni SQL tile lineage: %s", service_name, exc)
                return None
            if dialect is None:
                logger.warning("Database service %r for Omni SQL tile lineage was not found", service_name)
            self._sql_dialects[service_name] = dialect
        return self._sql_dialects[service_name]

    @staticmethod
    def _sql_tiles(dashboard_details: OmniDashboardDetails) -> list[tuple[QueryPresentation, str]]:
        return [
            (tile, tile.query.userEditedSQL)
            for tile in dashboard_details.dashboard.queryPresentations or []
            if tile.query and tile.query.userEditedSQL and tile.query.userEditedSQL.strip()
        ]

    def _sql_tile_references(
        self,
        document_id: str,
        sql_tiles: list[tuple[QueryPresentation, str]],
        dialect: Dialect,
    ) -> set[tuple[str | None, str, str]]:
        """Qualified ``(database, schema, table)`` names read by the SQL tiles, parsed as written."""
        references: set[tuple[str | None, str, str]] = set()
        for tile, sql in sql_tiles:
            try:
                parser = LineageParser(
                    OMNI_SQL_VIEW_REF.sub(OMNI_SQL_VIEW_PLACEHOLDER, sql),
                    dialect,
                    parser_type=self.get_query_parser_type(),
                )
                source_tables = cast("list[Any]", parser.source_tables)
            except Exception as exc:  # pylint: disable=broad-except
                logger.warning(
                    "Could not parse SQL of tile %r in document %s (query %s, dialect %s): %s",
                    tile.name,
                    document_id,
                    LineageParser.get_query_hash(sql),
                    dialect.value,
                    type(exc).__name__,
                )
                continue
            if not source_tables and not parser.query_parsing_success:
                logger.warning(
                    "Could not parse SQL of tile %r in document %s (dialect %s): %s",
                    tile.name,
                    document_id,
                    dialect.value,
                    parser.query_parsing_failure_reason,
                )
            for source_table in source_tables:
                parts = fqn.split(str(source_table))
                table_name = parts[-1]
                schema_name = self.check_database_schema_name(parts[-2]) if len(parts) > 1 else None
                database_name = self.check_database_schema_name(parts[-3]) if len(parts) > 2 else None
                if not schema_name or table_name == OMNI_SQL_VIEW_PLACEHOLDER:
                    continue
                reference = (database_name, schema_name, table_name)
                if all(_is_literal_name(part) for part in reference if part):
                    references.add(reference)
        return references

    def _prefix_admits(self, db_service_prefix: str, reference: tuple[str | None, str, str]) -> bool:
        """Whether a prefix's database, schema and table filters admit a reference."""
        _, prefix_database, prefix_schema, prefix_table = self.parse_db_service_prefix(db_service_prefix)
        database_name, schema_name, table_name = reference
        return not (
            (prefix_table and prefix_table.lower() != table_name.lower())
            or (prefix_schema and prefix_schema.lower() != schema_name.lower())
            or (prefix_database and database_name and prefix_database.lower() != database_name.lower())
        )

    def _sql_table_candidates(
        self, db_service_prefix: str, reference: tuple[str | None, str, str]
    ) -> tuple[str, ...] | None:
        """Every table FQN a prefix holds for a reference; None when the prefix cannot answer completely."""
        service_name, prefix_database, prefix_schema, prefix_table = self.parse_db_service_prefix(db_service_prefix)
        database_name, schema_name, table_name = reference
        try:
            found = self.metadata.search_fqn_candidates(
                entity_type=Table,
                value=build_es_fqn_search_string(
                    service_name=_search_literal(service_name),
                    database_name=_search_literal(prefix_database or database_name),
                    schema_name=_search_literal(prefix_schema or schema_name),
                    table_name=_search_literal(prefix_table or table_name),
                ),
                wildcard=True,
                size=OMNI_SQL_TABLE_CANDIDATES + 1,
            )
        except Exception as exc:  # pylint: disable=broad-except
            logger.debug(traceback.format_exc())
            logger.warning("Table search failed in %r for Omni SQL tile lineage: %s", db_service_prefix, exc)
            return None
        if len(found.fqns) < 2 and (not found.total_is_exact or found.total != len(found.fqns)):
            return None
        return found.fqns

    def _sql_tile_tables(
        self,
        dashboard_details: OmniDashboardDetails,
        sql_tiles: list[tuple[QueryPresentation, str]],
        db_service_prefixes: list[str],
    ) -> tuple[list[Table], int]:
        """Tables matching exactly one table across every eligible prefix, and the count of unresolved references."""
        document_id = dashboard_details.document.identifier
        dialects = {prefix: self._prefix_dialect(prefix) for prefix in db_service_prefixes}
        references_by_dialect = {
            dialect: self._sql_tile_references(document_id, sql_tiles, dialect)
            for dialect in set(dialects.values())
            if dialect
        }
        references: set[tuple[str | None, str, str]] = set().union(*references_by_dialect.values())
        unreadable = [prefix for prefix, dialect in dialects.items() if dialect is None]
        unresolved = 0
        if unreadable and Dialect.ANSI not in references_by_dialect:
            unresolved += sum(
                any(self._prefix_admits(prefix, reference) for prefix in unreadable)
                for reference in self._sql_tile_references(document_id, sql_tiles, Dialect.ANSI) - references
            )

        tables: dict[str, Table] = {}
        for reference in sorted(references, key=str):
            table_fqns: set[str] = set()
            complete = True
            for prefix, dialect in dialects.items():
                if not self._prefix_admits(prefix, reference):
                    continue
                found = (
                    self._sql_table_candidates(prefix, reference)
                    if dialect and reference in references_by_dialect[dialect]
                    else None
                )
                if found is None:
                    complete = False
                else:
                    table_fqns.update(found)
            if len(table_fqns) > 1:
                logger.warning(
                    "Table %r in SQL of document %s matches %d tables across the db service prefixes; skipping lineage",
                    ".".join(part for part in reference if part),
                    document_id,
                    len(table_fqns),
                )
                continue
            if not complete:
                unresolved += 1
                continue
            if not table_fqns:
                continue
            table_fqn = next(iter(table_fqns))
            try:
                table = self.metadata.get_by_name(entity=Table, fqn=table_fqn)
            except Exception as exc:  # pylint: disable=broad-except
                logger.debug(traceback.format_exc())
                logger.warning("Could not read table %r for Omni SQL tile lineage: %s", table_fqn, exc)
                table = None
            if table is None:
                unresolved += 1
                continue
            tables.setdefault(model_str(table.id), table)
        return list(tables.values()), unresolved

    def _tile_topics(self, tile: QueryPresentation, dialect: Dialect | None = None) -> Iterable[OmniTopic]:
        """Resolve every data model a tile reads.

        A tile's ``query.table`` can name a workbook-local query view that is absent
        from the shared model, while the tile's field references
        (``<schema>__<view>.<field>``) still name real views. Reading both keeps a
        dashboard connected to the views it queries through joins, as the Looker
        connector does when it walks an explore's joins.
        """
        if not tile.query:
            return
        refs = [tile.query.table]
        refs.extend(field.split(".")[0] for field in tile.query.fields or [] if "." in field)
        refs.extend(
            ref.split(".")[0]
            for ref in OMNI_SQL_VIEW_REF.findall(scan_omni_sql(tile.query.userEditedSQL or "", dialect))
        )
        # Distinct references can resolve to the same data model (a bare view name
        # and its schema-qualified handle), so dedupe on what they resolve to.
        seen: set[str] = set()
        for ref in refs:
            topic = self._resolve_topic(ref) if ref else None
            if not topic or self._datamodel_name(topic) in seen:
                continue
            seen.add(self._datamodel_name(topic))
            yield topic

    # -- owners -------------------------------------------------------------

    def _load_owner_emails(self) -> None:
        """Index user emails by display name, dropping names shared by several users.

        The document payload identifies an owner by ``id`` and ``name`` only, and
        that ``id`` is not the SCIM user id, so the display name is the only key
        the two directories share.
        """
        emails: dict[str, str | None] = {}
        for user in self.client.get_users() or []:
            name = _fold_display_name(user.displayName)
            email = user.primary_email
            if not name or not email:
                continue
            if name in emails and emails[name] != email:
                emails[name] = None
                logger.debug("Omni display name %r maps to several users; ignoring it", user.displayName)
                continue
            emails[name] = email
        self._owner_email_by_name = {name: email for name, email in emails.items() if email}
        logger.info("Resolved %d Omni owner emails", len(self._owner_email_by_name))

    def get_owner_ref(self, dashboard_details: OmniDashboardDetails) -> EntityReferenceList | None:
        try:
            if not self.source_config.includeOwners or not dashboard_details:
                return None
            owner = dashboard_details.document.owner
            if not owner:
                return None
            email = self._owner_email_by_name.get(_fold_display_name(owner.name))
            if not email:
                logger.debug("No email found for Omni owner %r", owner.name)
                return None
            if email not in self._owner_ref_cache:
                self._owner_ref_cache[email] = self.metadata.get_reference_by_email(email)
            return self._owner_ref_cache[email]
        except Exception as exc:  # pylint: disable=broad-except
            logger.debug(traceback.format_exc())
            logger.warning("Could not fetch owner: %s", exc)
        return None
