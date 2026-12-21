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
Snowflake lineage module
"""

import json
import traceback
from collections.abc import Iterable, Iterator
from datetime import datetime, timedelta
from typing import Any

from cachetools import LRUCache
from sqlalchemy import text

from metadata.generated.schema.api.data.createQuery import CreateQueryRequest
from metadata.generated.schema.api.lineage.addLineage import AddLineageRequest
from metadata.generated.schema.entity.data.container import Container
from metadata.generated.schema.entity.data.metric import Metric
from metadata.generated.schema.entity.data.table import Table
from metadata.generated.schema.metadataIngestion.workflow import (
    Source as WorkflowSource,
)
from metadata.generated.schema.type.entityLineage import (
    ColumnLineage,
    EntitiesEdge,
    LineageDetails,
)
from metadata.generated.schema.type.entityLineage import Source as LineageEdgeSource
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.generated.schema.type.tableQuery import TableQuery
from metadata.ingestion.api.models import Either
from metadata.ingestion.lineage.sql_lineage import get_column_fqn
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.ometa.utils import model_str
from metadata.ingestion.source.database.external_table_lineage_mixin import (
    container_lookup_paths,
)
from metadata.ingestion.source.database.lineage_source import LineageSource, LineageSourceRecord
from metadata.ingestion.source.database.snowflake.connection import (
    probe_access_history_available,
)
from metadata.ingestion.source.database.snowflake.identifiers import (
    quote_account_usage_schema,
)
from metadata.ingestion.source.database.snowflake.lineage_utils import get_view_lineage_parser
from metadata.ingestion.source.database.snowflake.models import (
    AccessHistoryRow,
    CopyHistoryRow,
)
from metadata.ingestion.source.database.snowflake.queries import (
    SNOWFLAKE_ACCESS_HISTORY_LINEAGE,
    SNOWFLAKE_ACCESS_HISTORY_VIEW_BASE_LINEAGE,
    SNOWFLAKE_COPY_HISTORY_LINEAGE,
    SNOWFLAKE_GET_STORED_PROCEDURE_QUERIES,
    SNOWFLAKE_SQL_STATEMENT,
)
from metadata.ingestion.source.database.snowflake.query_parser import (
    SNOWFLAKE_QUERY_BATCH_SIZE,
    SnowflakeQueryParserSource,
)
from metadata.ingestion.source.database.snowflake.semantic_view_lineage import (
    SnowflakeSemanticViewLineage,
)
from metadata.ingestion.source.database.stored_procedures_mixin import (
    StoredProcedureLineageMixin,
)
from metadata.utils import fqn
from metadata.utils.db_utils import ViewLineageParserFactory
from metadata.utils.logger import ingestion_logger

logger = ingestion_logger()

TABLE_CACHE_MAX_SIZE = 100

DEFAULT_ACCESS_HISTORY_CHUNK_DAYS = 2

# How far past a stored-procedure window the non-CALL half of the query-history read has
# to reach. A CALL that starts just inside a window keeps running after it closes, and its
# child queries are only joinable if they are in the scan. This is Snowflake's hard ceiling
# on STATEMENT_TIMEOUT_IN_SECONDS (604800 seconds), not its two-day default, because an
# account can raise the timeout and a CALL may then run for up to seven days.
STORED_PROCEDURE_OVERLAP_DAYS = 7

# The stored-procedure history read starts as one statement over the whole window and is
# only split when Snowflake cancels it. Splitting up front is much worse than it looks:
# every ACCOUNT_USAGE statement carries a large fixed cost regardless of how little it
# scans, so a fixed small chunk turns a 30-second read into half an hour of overhead.
STORED_PROCEDURE_MIN_WINDOW = timedelta(days=1)
STORED_PROCEDURE_MAX_SPLIT_DEPTH = 4
# Every statement a fully split window can render: the root plus both halves at each level.
STORED_PROCEDURE_WINDOW_CACHE_SIZE = 2 ** (STORED_PROCEDURE_MAX_SPLIT_DEPTH + 1)

# Snowflake reports both its own statement timeout (000630) and a client-side cancel
# (000604, only when the user sets `network_timeout`) under SQLSTATE 57014. Only those are
# worth retrying on a narrower window: a permission or syntax failure would fail again on
# every half and multiply one error into many.
STATEMENT_CANCELLED_SQLSTATE = "57014"

EXTERNAL_STAGE_PREFIXES = ("s3://", "azure://", "gcs://", "https://")


def _is_statement_cancelled(exc: Exception) -> bool:
    """
    Whether Snowflake cancelled the statement rather than rejecting it. SQLAlchemy wraps the
    driver error, which carries the SQLSTATE on `.sqlstate`. An error without one did not
    come from the Snowflake server, so it is never treated as a cancel.
    """
    driver_error = getattr(exc, "orig", exc)
    return str(getattr(driver_error, "sqlstate", None)) == STATEMENT_CANCELLED_SQLSTATE


LINEAGE_OBJECT_DOMAINS = {
    "Table",
    "View",
    "Materialized view",
    "Dynamic table",
    "External table",
    "Iceberg table",
}


class SnowflakeLineageSource(SnowflakeQueryParserSource, StoredProcedureLineageMixin, LineageSource):
    """
    Snowflake class for Lineage
    """

    sql_stmt = SNOWFLAKE_SQL_STATEMENT

    filters = """
        AND (
            QUERY_TYPE IN ('MERGE', 'UPDATE','CREATE_TABLE_AS_SELECT','COPY','UNLOAD')
            OR (QUERY_TYPE = 'INSERT' and query_text ILIKE '%%insert%%into%%select%%')
            OR (QUERY_TYPE = 'ALTER' and query_text ILIKE '%%alter%%table%%swap%%')
            OR (QUERY_TYPE = 'CREATE_TABLE' and query_text ILIKE '%%clone%%')
            OR (QUERY_TYPE = 'CREATE_VIEW' and query_text ILIKE '%%create%%temporary%%view%%')
        )
    """

    stored_procedure_query = SNOWFLAKE_GET_STORED_PROCEDURE_QUERIES

    def __init__(
        self,
        config: WorkflowSource,
        metadata: OpenMetadata,
        get_engine: bool = True,
    ):
        super().__init__(config, metadata, get_engine=get_engine)
        self._table_cache: LRUCache = LRUCache(maxsize=TABLE_CACHE_MAX_SIZE)
        self._access_history_chunk_days = self._resolve_chunk_days()
        self._use_access_history = self._resolve_use_access_history()
        # Window each rendered stored-procedure statement covers, so a cancelled one can be
        # retried over its halves. Bounded because splitting is capped anyway.
        self._stored_procedure_windows: LRUCache = LRUCache(maxsize=STORED_PROCEDURE_WINDOW_CACHE_SIZE)

    def _resolve_chunk_days(self) -> int:
        """
        Days of ACCESS_HISTORY scanned per query, read from the
        `accessHistoryChunkSize` connection field. Clamp to >= 1 so the
        date-window iterator always makes forward progress.
        """
        configured = getattr(self.service_connection, "accessHistoryChunkSize", None)
        if configured is None:
            return DEFAULT_ACCESS_HISTORY_CHUNK_DAYS
        return max(1, int(configured))

    def _resolve_use_access_history(self) -> bool:
        """
        Select the ACCESS_HISTORY lineage path. Enabled by default via the
        `useAccessHistory` connection field, but it requires the configured role
        to read ACCOUNT_USAGE.ACCESS_HISTORY — probe once at init and fall back
        to the legacy QUERY_HISTORY parser if the probe fails, so a missing grant
        never zeroes out lineage.
        """
        configured = getattr(self.service_connection, "useAccessHistory", True)
        if configured is None:
            configured = True
        if not bool(configured):
            return False
        if self.engine is None:
            return True
        if probe_access_history_available(self.engine, self.service_connection.accountUsageSchema):
            logger.info("ACCESS_HISTORY-based lineage path enabled.")
            return True
        logger.warning(
            "useAccessHistory is enabled but the ACCESS_HISTORY probe failed; "
            "falling back to the legacy QUERY_HISTORY parser path."
        )
        return False

    def _build_filter_condition_clause(self) -> str:
        """
        Render `sourceConfig.filterCondition` as a trailing `WHERE (...)` on the
        final edge result, so it scopes lineage by the edge's tables rather than
        by QUERY_HISTORY. Unqualified column names resolve against the edge
        columns `UPSTREAM_TABLE` / `DOWNSTREAM_TABLE` (Snowflake `DB.SCHEMA.TABLE`
        FQNs) — e.g. `DOWNSTREAM_TABLE LIKE 'MYDB.%'`,
        `UPSTREAM_TABLE ILIKE 'MYDB.MYSCHEMA.%'`.
        """
        condition = getattr(self.source_config, "filterCondition", None)
        if not condition:
            return ""
        return f"WHERE ({condition})"

    def get_stored_procedure_sql_statement(self) -> str:
        """
        Return the SQL statement to get the stored procedure queries over the whole
        configured window. Kept for the mixin's single-statement contract, bounded at
        both ends so it can never scan to `now`.
        """
        return self._render_stored_procedure_query(self.start, self.end)

    def get_stored_procedure_sql_statements(self) -> Iterator[str]:
        """
        Read the whole configured window in one bounded statement, and let
        `narrow_stored_procedure_statement` split it only if Snowflake cancels it.
        """
        yield self._render_stored_procedure_query(self.start, self.end)

    def narrow_stored_procedure_statement(self, statement: str, exc: Exception) -> Iterator[str]:
        """
        Retry a cancelled history read over the two halves of its window.

        `SNOWFLAKE_GET_STORED_PROCEDURE_QUERIES` reads ACCOUNT_USAGE.QUERY_HISTORY twice and
        joins the halves by session. On a busy account with a long `queryLogDuration` that
        read can run past the account's STATEMENT_TIMEOUT_IN_SECONDS, and Snowflake cancels
        it (`000630 (57014): Statement reached its statement or warehouse timeout`).
        Halving converges on a window the account can actually scan, while an account that
        reads its whole window in one go never pays for chunks it does not need. The two
        halves together cover exactly the same CALL rows as the window they replace, since
        the window bound is a half-open interval on the CALL's START_TIME.
        """
        if not _is_statement_cancelled(exc):
            return
        window = self._stored_procedure_windows.get(statement)
        if window is None:
            return
        window_start, window_end, depth = window
        if depth >= STORED_PROCEDURE_MAX_SPLIT_DEPTH or window_end - window_start <= STORED_PROCEDURE_MIN_WINDOW:
            logger.warning(
                "Stored procedure history for %s - %s cannot be narrowed further; "
                "lower queryLogDuration to bring it back under the statement timeout.",
                window_start,
                window_end,
            )
            return
        midpoint = window_start + (window_end - window_start) / 2
        logger.info(
            "Stored procedure history query was cancelled for %s - %s; retrying it as %s - %s and %s - %s.",
            window_start,
            window_end,
            window_start,
            midpoint,
            midpoint,
            window_end,
        )
        yield self._render_stored_procedure_query(window_start, midpoint, depth + 1)
        yield self._render_stored_procedure_query(midpoint, window_end, depth + 1)

    def _render_stored_procedure_query(self, window_start: datetime, window_end: datetime, depth: int = 0) -> str:
        """
        Render the stored-procedure history SQL for one window, remembering which window it
        covers so a cancelled statement can be retried over narrower ones. The non-CALL half
        reaches `STORED_PROCEDURE_OVERLAP_DAYS` past the window so a CALL that starts just
        before the window closes still finds the queries it ran after the boundary.
        """
        statement = self.stored_procedure_query.format(
            start_date=window_start,
            end_date=window_end,
            query_end_date=window_end + timedelta(days=STORED_PROCEDURE_OVERLAP_DAYS),
            account_usage=quote_account_usage_schema(self.service_connection.accountUsageSchema),
        )
        self._stored_procedure_windows[statement] = (window_start, window_end, depth)
        return statement

    def yield_table_query(self) -> Iterator[TableQuery]:
        """
        Given an engine, iterate over the query results to
        yield a TableQuery with query parsing info
        """
        for engine in self.get_engine():
            offset = 0
            total_fetched = 0
            max_results = self.source_config.resultLimit
            while total_fetched < max_results:
                batch_size = min(SNOWFLAKE_QUERY_BATCH_SIZE, max_results - total_fetched)
                rows = []
                row_count = 0
                with engine.connect() as conn:
                    rows = conn.execution_options(stream_results=True, max_row_buffer=100).execute(
                        text(
                            self.get_sql_statement(
                                start_time=self.start,
                                end_time=self.end,
                                offset=offset,
                                limit=batch_size,
                            )
                        )
                    )
                    for row in rows:
                        query_dict = row._asdict()
                        query_dict.update({k.lower(): v for k, v in query_dict.items()})
                        row_count += 1
                        try:
                            yield TableQuery(
                                dialect=self.dialect.value,
                                query=query_dict["query_text"],
                                databaseName=self.get_database_name(query_dict),
                                serviceName=self.config.serviceName,
                                databaseSchema=self.get_schema_name(query_dict),
                            )
                        except Exception as exc:
                            logger.debug(traceback.format_exc())
                            logger.warning("Error processing query_dict %s: %s", query_dict, exc)
                total_fetched += row_count
                if row_count < batch_size:
                    break
                offset += batch_size
                logger.info(
                    "Fetching next page with offset %d (fetched %d/%d) for lineage queries",
                    offset,
                    total_fetched,
                    max_results,
                )

    def yield_query_lineage(
        self,
    ) -> Iterable[Either[AddLineageRequest | CreateQueryRequest]]:
        """
        Dispatch lineage extraction to either the ACCESS_HISTORY path (gated by
        the `useAccessHistory` connection field) or the legacy QUERY_HISTORY +
        client-side parser path.
        """
        if self._use_access_history:
            logger.info("Processing Query Lineage via ACCESS_HISTORY")
            yield from self._yield_access_history_lineage()  # pyright: ignore[reportReturnType]
            return
        yield from super().yield_query_lineage()

    def get_view_lineage_parser_factory(self) -> ViewLineageParserFactory | None:
        """Resolve `IDENTIFIER('<name>')` tables before parsing view lineage."""
        return get_view_lineage_parser

    def _iter(self, *args, **kwargs) -> Iterable[LineageSourceRecord]:
        """Run the base lineage producers, then append semantic view lineage.

        Semantic view lineage stays opt-in behind the same `includeSemanticViews`
        connection flag that gates metadata discovery (default false) so lineage
        runs on non-Enterprise accounts — where the SEMANTIC_* catalog views do
        not exist — never issue the extra per-database queries.
        """
        yield from super()._iter(*args, **kwargs)
        if self._is_semantic_view_lineage_enabled():
            yield from self.yield_semantic_view_lineage()  # pyright: ignore[reportReturnType]

    def _is_semantic_view_lineage_enabled(self) -> bool:
        """Semantic view lineage requires both view lineage processing and the
        `includeSemanticViews` opt-in (Enterprise-only catalog views)."""
        return bool(self.source_config.processViewLineage) and bool(
            getattr(self.service_connection, "includeSemanticViews", False)
        )

    def yield_semantic_view_lineage(self) -> Iterable[Either[AddLineageRequest]]:
        """Build lineage from Snowflake semantic views to their base tables."""
        logger.info("Processing Semantic View Lineage")
        extractor = SnowflakeSemanticViewLineage(
            service_name=self.config.serviceName,  # pyright: ignore[reportArgumentType]
            engine=self.engine,
            database_filter_pattern=self.source_config.databaseFilterPattern,
            resolve_table_by_fqn=self._get_table_by_fqn,
            resolve_metric_by_name=self._get_metric_by_name,
            configured_database=getattr(self.service_connection, "database", None),
        )
        yield from extractor.iter_lineage()

    def _yield_access_history_lineage(self) -> Iterable[Either[AddLineageRequest]]:
        """
        Stream one row per directed table edge from the combined ACCESS_HISTORY
        SQL — column-pairs are aggregated into a VARIANT array per edge inside
        Snowflake, so client memory stays O(1) regardless of catalog size.

        The two phases are isolated: a catastrophic failure in the combined
        ACCESS_HISTORY phase must not stop the COPY_HISTORY phase, and vice versa.
        """
        self.progress_tracking.manual.set_total("LineageRecords", None)
        try:
            for either in self._yield_combined_access_history():
                self.progress_tracking.manual.track("LineageRecords")
                yield either
        except Exception as exc:
            logger.warning("ACCESS_HISTORY combined lineage phase failed: %s", exc)
            logger.debug(traceback.format_exc())
        try:
            for either in self._yield_copy_history_lineage():
                self.progress_tracking.manual.track("LineageRecords")
                yield either
        except Exception as exc:
            logger.warning("COPY_HISTORY lineage phase failed: %s", exc)
            logger.debug(traceback.format_exc())

    def _iter_lineage_date_windows(self) -> Iterable[tuple[datetime, datetime]]:
        """
        Split the configured [start, end] window into `accessHistoryChunkSize`
        day chunks. A single query over a large window (e.g. queryLogDuration=180)
        builds a FLATTEN-heavy plan that Snowflake cancels on a client/server
        timeout. Per-chunk queries keep each scan bounded and let one slow
        window fail without aborting the run.
        """
        window_start = self.start
        while window_start < self.end:
            window_end = min(window_start + timedelta(days=self._access_history_chunk_days), self.end)
            yield window_start, window_end
            window_start = window_end

    def _yield_combined_access_history(self) -> Iterable[Either[AddLineageRequest]]:
        """
        Stream the combined ACCESS_HISTORY query per date window and emit one
        `AddLineageRequest` per row, accumulating counters across all windows.
        Per-row edge building is isolated so a single failing row is skipped
        rather than aborting the rest of the window or the COPY_HISTORY phase.
        """
        emitted = 0
        emitted_with_sql = 0
        skipped = 0
        failed = 0
        for window_start, window_end in self._iter_lineage_date_windows():
            if self.graph is not None:
                self._add_view_base_edges_to_graph(window_start, window_end)
            for row in self._fetch_access_history_rows(window_start, window_end):
                try:
                    edge = self._build_access_history_edge(row)
                except Exception as exc:
                    failed += 1
                    logger.warning("Skipping ACCESS_HISTORY row that failed edge building: %s", exc)
                    logger.debug(traceback.format_exc())
                    continue
                if edge is None:
                    skipped += 1
                    continue
                emitted += 1
                if row.query_text:
                    emitted_with_sql += 1
                yield Either(right=edge)  # pyright: ignore[reportCallIssue]
        logger.info(
            "ACCESS_HISTORY lineage: emitted %d edges (%d with SQL text), "
            "skipped %d (unresolvable downstream/upstream tables), failed %d (row errors)",
            emitted,
            emitted_with_sql,
            skipped,
            failed,
        )

    def _fetch_access_history_rows(
        self,
        window_start: datetime,
        window_end: datetime,
        sql_template: str = SNOWFLAKE_ACCESS_HISTORY_LINEAGE,
    ) -> Iterable[AccessHistoryRow]:
        """
        Run the combined ACCESS_HISTORY query for a single [window_start,
        window_end) window and yield parsed rows. Uses `stream_results=True`
        so the snowflake-sqlalchemy cursor streams rather than buffering.
        A failure on one window is logged and swallowed so the remaining
        windows still run; a single malformed row is skipped so the rest of
        the window still yields.
        """
        sql_statement = sql_template.format(
            account_usage=quote_account_usage_schema(self.service_connection.accountUsageSchema),
            start_time=window_start,
            end_time=window_end,
            filter_condition=self._build_filter_condition_clause(),
        )
        try:
            for engine in self.get_engine():
                if engine is None:
                    continue
                with engine.connect() as conn:
                    logger.debug("Executing ACCESS_HISTORY lineage query for %s - %s", window_start, window_end)
                    rows = conn.execution_options(stream_results=True, max_row_buffer=1000).execute(text(sql_statement))
                    for raw_row in rows:
                        parsed = self._parse_access_history_row(raw_row)
                        if parsed is not None:
                            yield parsed
        except Exception as exc:
            logger.warning(
                "Failed to extract lineage from ACCESS_HISTORY for window %s - %s: %s",
                window_start,
                window_end,
                exc,
            )
            logger.debug(traceback.format_exc())

    def _parse_access_history_row(self, raw_row: Any) -> AccessHistoryRow | None:
        """
        Parse one cursor row into an `AccessHistoryRow`. A single malformed row
        is logged and skipped (returns None) so it doesn't abort the rest of
        the window's results.
        """
        try:
            return AccessHistoryRow(**self._row_to_lower_dict(raw_row))
        except Exception as exc:
            logger.warning("Skipping malformed ACCESS_HISTORY row: %s", exc)
            logger.debug(traceback.format_exc())
            return None

    def _build_access_history_edge(self, row: AccessHistoryRow) -> AddLineageRequest | None:
        """
        Resolve both sides of a table edge to OM Table entities and build the
        AddLineageRequest, attaching column lineage parsed from the row's
        VARIANT `COLUMN_PAIRS` array (already aggregated server-side).
        """
        if not (row.downstream_table and row.upstream_table):
            return None

        downstream_entity = self._resolve_snowflake_table(row.downstream_table)
        upstream_entity = self._resolve_snowflake_table(row.upstream_table)
        if downstream_entity is None or upstream_entity is None:
            if self.graph is not None:
                self._add_temp_lineage_edge(
                    row.upstream_table, upstream_entity, row.downstream_table, downstream_entity
                )
                return None
            logger.debug(
                "Skipping ACCESS_HISTORY edge: table not found in OpenMetadata "
                "(upstream=`%s` found=%s, downstream=`%s` found=%s)",
                row.upstream_table,
                upstream_entity is not None,
                row.downstream_table,
                downstream_entity is not None,
            )
            return None

        column_pairs = self._parse_column_pairs(row.column_pairs)
        columns_lineage = self._build_columns_lineage(downstream_entity, upstream_entity, column_pairs)

        lineage_details = LineageDetails(  # pyright: ignore[reportCallIssue]
            source=LineageEdgeSource.QueryLineage,
            sqlQuery=row.query_text or None,
            columnsLineage=columns_lineage or None,
        )

        return AddLineageRequest(
            edge=EntitiesEdge(
                fromEntity=EntityReference(id=upstream_entity.id.root, type="table"),  # pyright: ignore[reportCallIssue]
                toEntity=EntityReference(id=downstream_entity.id.root, type="table"),  # pyright: ignore[reportCallIssue]
                lineageDetails=lineage_details,
            )
        )

    def _add_temp_lineage_edge(
        self,
        upstream_name: str,
        upstream_entity: Table | None,
        downstream_name: str,
        downstream_entity: Table | None,
    ) -> None:
        """
        Keep an edge with an end that is not in OpenMetadata (a temporary or transient
        table, or a temporary view) in the temp-table lineage graph, so
        `get_lineage_by_graph` can join `A -> tmp -> B` into `A -> B` once the run ends.
        Nodes use Snowflake's fully qualified names, which every ACCESS_HISTORY row carries.
        """
        for name, entity in ((upstream_name, upstream_entity), (downstream_name, downstream_entity)):
            self.graph.add_node(name, fqns=[model_str(entity.fullyQualifiedName)] if entity else [])
        self.graph.add_edge(upstream_name, downstream_name)

    def _add_view_base_edges_to_graph(self, window_start: datetime, window_end: datetime) -> None:
        """
        Add `base table -> view` edges for views missing from OpenMetadata, the hop
        ACCESS_HISTORY never records as an edge. A view that is in OpenMetadata already
        gets its lineage from its definition, and an edge read through `BASE_OBJECTS_ACCESSED`
        would skip any view nested inside it.
        """
        for row in self._fetch_access_history_rows(
            window_start, window_end, SNOWFLAKE_ACCESS_HISTORY_VIEW_BASE_LINEAGE
        ):
            if not (row.upstream_table and row.downstream_table):
                continue
            if self._resolve_snowflake_table(row.downstream_table) is not None:
                continue
            self._add_temp_lineage_edge(
                row.upstream_table,
                self._resolve_snowflake_table(row.upstream_table),
                row.downstream_table,
                None,
            )

    @staticmethod
    def _parse_column_pairs(raw: object) -> list[tuple[str, str]]:
        """
        Decode the `COLUMN_PAIRS` VARIANT returned by the combined SQL into
        a list of (downstream_column, upstream_column) tuples. The snowflake
        driver can hand back either a parsed list or a JSON string depending
        on cursor configuration, so handle both.
        """
        if not raw:
            return []
        if isinstance(raw, str):
            try:
                raw = json.loads(raw)
            except (ValueError, TypeError):
                return []
        if not isinstance(raw, list):
            return []
        pairs: list[tuple[str, str]] = []
        for item in raw:
            if not isinstance(item, dict):
                continue
            d_col = item.get("d") or item.get("D")
            u_col = item.get("u") or item.get("U")
            if d_col and u_col:
                pairs.append((d_col, u_col))
        return pairs

    @staticmethod
    def _build_columns_lineage(
        downstream_entity: Table,
        upstream_entity: Table,
        column_pairs: list[tuple[str, str]],
    ) -> list[ColumnLineage]:
        """
        Convert raw (downstream_col, upstream_col) pairs into ColumnLineage objects
        with fully qualified column names. Drops pairs where either column does
        not exist on its parent table entity.
        """
        result: list[ColumnLineage] = []
        for d_col, u_col in column_pairs:
            d_fqn = get_column_fqn(downstream_entity, d_col)
            u_fqn = get_column_fqn(upstream_entity, u_col)
            if d_fqn and u_fqn:
                result.append(ColumnLineage(fromColumns=[u_fqn], toColumn=d_fqn))  # pyright: ignore[reportCallIssue]
        return result

    def _yield_copy_history_lineage(self) -> Iterable[Either[AddLineageRequest]]:
        """
        Read ACCOUNT_USAGE.COPY_HISTORY for stage→table lineage. Resolve the
        downstream Table and the upstream Container (by stage location URL).
        Skip internal Snowflake stages silently (they don't map to OM Containers).

        The outer try guards query/connection failures; a per-row try isolates a
        single malformed or unresolvable row so it doesn't drop the remaining rows.
        """
        sql_statement = SNOWFLAKE_COPY_HISTORY_LINEAGE.format(
            account_usage=quote_account_usage_schema(self.service_connection.accountUsageSchema),
            start_time=self.start,
            end_time=self.end,
        )
        emitted = 0
        skipped_internal = 0
        skipped_unresolved = 0
        failed = 0
        try:
            for engine in self.get_engine():
                if engine is None:
                    continue
                with engine.connect() as conn:
                    logger.debug("Executing COPY_HISTORY lineage query: %s", sql_statement)
                    rows = conn.execute(text(sql_statement))
                    for raw_row in rows:
                        try:
                            row = CopyHistoryRow(**self._row_to_lower_dict(raw_row))
                            if not self._is_external_stage(row.stage_location or ""):
                                skipped_internal += 1
                                continue
                            edge = self._build_copy_edge(row)
                        except Exception as exc:
                            failed += 1
                            logger.warning("Skipping COPY_HISTORY row that failed processing: %s", exc)
                            logger.debug(traceback.format_exc())
                            continue
                        if edge is None:
                            skipped_unresolved += 1
                            continue
                        emitted += 1
                        yield Either(right=edge)  # pyright: ignore[reportCallIssue]
        except Exception as exc:
            logger.warning("Failed to extract COPY_HISTORY lineage: %s", exc)
            logger.debug(traceback.format_exc())
        logger.info(
            "COPY_HISTORY lineage: emitted %d edges, skipped %d internal stages, "
            "skipped %d unresolved external stages, failed %d (row errors)",
            emitted,
            skipped_internal,
            skipped_unresolved,
            failed,
        )

    def _build_copy_edge(self, row: CopyHistoryRow) -> AddLineageRequest | None:
        """
        Resolve the downstream table and upstream container, then build the
        Container → Table lineage request. Returns None if either side is
        unresolvable in OM (e.g., storage service not ingested).
        """
        if not (row.downstream_database and row.downstream_schema and row.downstream_table and row.stage_location):
            return None

        downstream_fqn = fqn._build(
            self.config.serviceName, row.downstream_database, row.downstream_schema, row.downstream_table
        )
        downstream_entity = self._get_table_by_fqn(downstream_fqn)
        if downstream_entity is None:
            return None

        container_entity = self._resolve_container_by_path(row.stage_location)
        if container_entity is None:
            logger.info(
                "COPY edge unresolved: no Container ingested for stage `%s` (downstream table `%s` skipped)",
                row.stage_location,
                downstream_fqn,
            )
            return None

        return AddLineageRequest(
            edge=EntitiesEdge(
                fromEntity=EntityReference(id=container_entity.id.root, type="container"),  # pyright: ignore[reportCallIssue]
                toEntity=EntityReference(id=downstream_entity.id.root, type="table"),  # pyright: ignore[reportCallIssue]
                lineageDetails=LineageDetails(source=LineageEdgeSource.QueryLineage),  # pyright: ignore[reportCallIssue]
            )
        )

    def _resolve_snowflake_table(self, snowflake_fqn: str) -> Table | None:
        """
        Parse a Snowflake-style `DB.SCHEMA.TABLE` FQN into OM-style and resolve
        to a Table entity. Caches both hits and misses for the run.
        """
        parts = self._split_snowflake_fqn(snowflake_fqn)
        if parts is None:
            return None
        db, schema, table = parts
        om_fqn = fqn._build(self.config.serviceName, db, schema, table)
        return self._get_table_by_fqn(om_fqn)

    def _get_table_by_fqn(self, om_fqn: str) -> Table | None:
        if om_fqn in self._table_cache:
            return self._table_cache[om_fqn]
        try:
            entity = self.metadata.get_by_name(entity=Table, fqn=om_fqn)
        except Exception as exc:
            logger.debug("Failed to resolve Table `%s`: %s", om_fqn, exc)
            entity = None
        self._table_cache[om_fqn] = entity
        return entity

    def _get_metric_by_name(self, name: str) -> Metric | None:
        return self.metadata.get_by_name(entity=Metric, fqn=name)

    def _resolve_container_by_path(self, stage_location: str) -> Container | None:
        try:
            for path in container_lookup_paths(stage_location):
                results = self.metadata.es_search_container_by_path(full_path=path) or []
                if results:
                    return results[0]
        except Exception as exc:
            logger.debug("Failed to resolve Container for path `%s`: %s", stage_location, exc)
        return None

    @staticmethod
    def _split_snowflake_fqn(snowflake_fqn: str) -> tuple[str, str, str] | None:
        """
        Split a Snowflake `DB.SCHEMA.TABLE` FQN into its three parts.
        Handles quoted identifiers (`"My DB"."My.Schema"."Table"`) by
        splitting on unquoted dots and stripping surrounding quotes per part.
        Snowflake escapes embedded `"` inside a quoted identifier as `""`;
        we unescape that to a single `"`.
        Returns None for malformed inputs and logs at DEBUG.
        """
        if not snowflake_fqn:
            return None
        parts: list = []
        current: list = []
        inside_quotes = False
        for ch in snowflake_fqn:
            if ch == '"':
                inside_quotes = not inside_quotes
                current.append(ch)
            elif ch == "." and not inside_quotes:
                parts.append("".join(current))
                current = []
            else:
                current.append(ch)
        parts.append("".join(current))
        if len(parts) != 3:
            logger.debug("Skipping FQN with unexpected part count: %s", snowflake_fqn)
            return None
        normalized = [p[1:-1].replace('""', '"') if p.startswith('"') and p.endswith('"') else p for p in parts]
        if not all(normalized):
            logger.debug("Skipping FQN with empty part: %s", snowflake_fqn)
            return None
        return normalized[0], normalized[1], normalized[2]

    @staticmethod
    def _is_external_stage(stage_location: str) -> bool:
        """
        External stage URLs start with a cloud storage scheme. Internal Snowflake
        stages (`@~/`, `@%table/`, `@db.schema.stage/`) don't map to OM Containers.
        """
        if not stage_location:
            return False
        return stage_location.lower().startswith(EXTERNAL_STAGE_PREFIXES)

    @staticmethod
    def _row_to_lower_dict(row: Any) -> dict:
        """
        Snowflake returns uppercase column names; normalize to a lower-cased
        dict so the Pydantic row models can resolve fields uniformly. Accepts
        anything row-like: a SQLAlchemy `Row` (has `_asdict`) or a plain dict.
        """
        raw = row._asdict() if hasattr(row, "_asdict") else dict(row)
        return {k.lower(): v for k, v in raw.items()}
