# Copyright 2026 SmartMetadata authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0

"""Snowflake connector. Reads INFORMATION_SCHEMA through a CatalogReader."""

from __future__ import annotations

import logging
import re
from collections.abc import Iterable, Mapping, Sequence
from dataclasses import dataclass
from functools import partial
from typing import TYPE_CHECKING, Any, Protocol

from smartmetadata_ingestion.config import SourceConfig
from smartmetadata_ingestion.connectors import snowflake_common
from smartmetadata_ingestion.connectors.constraints import (
    ConstraintRow,
    SchemaConstraints,
    column_constraint_from_nullable,
    nullable_flag,
    schema_constraints_for_database_schema,
)
from smartmetadata_ingestion.connectors.ddl import (
    require_ddl_support,
    table_ddl_for_database_schema,
)
from smartmetadata_ingestion.connectors.json_schema import (
    attach_json_schemas_for_database_schema,
    require_json_sampling_support,
)
from smartmetadata_ingestion.connectors.owners import (
    owner_names_resolver,
    resolve_owner_names,
)
from smartmetadata_ingestion.connectors.parallel import map_ordered
from smartmetadata_ingestion.connectors.procedures import (
    ProcedureRow,
    epoch_ms,
    procedures_for_database_schema,
)
from smartmetadata_ingestion.connectors.registry import register_source
from smartmetadata_ingestion.connectors.select import is_selected, is_selected_table
from smartmetadata_ingestion.connectors.snowflake_semantic import (
    SEMANTIC_CATALOG_VIEWS,
    SEMANTIC_DIMENSIONS,
    SEMANTIC_FACTS,
    SEMANTIC_METRICS,
    SEMANTIC_VIEW_COLUMN_KINDS,
    SemanticObjectRow,
    build_metric_record,
    merge_semantic_view_column,
)
from smartmetadata_ingestion.connectors.table_types import map_table_type
from smartmetadata_ingestion.connectors.tags import (
    TagCollector,
    snowflake_tag_definition,
)
from smartmetadata_ingestion.datatypes import check_col_length, map_snowflake_type
from smartmetadata_ingestion.errors import WorkflowError
from smartmetadata_ingestion.fqn import build_fqn, quote_name
from smartmetadata_ingestion.records import (
    ColumnRecord,
    DatabaseRecord,
    DatabaseServiceRecord,
    MetricRecord,
    SchemaRecord,
    TableRecord,
    WorkflowRecord,
)

if TYPE_CHECKING:
    from smartmetadata_ingestion.incremental import ResolvedIncremental

logger = logging.getLogger(__name__)

_SYSTEM_DATABASES = frozenset({"snowflake", "snowflake_sample_data"})
_SYSTEM_SCHEMAS = frozenset({"information_schema"})
# Pin snowflake connection default for accountUsageSchema.
DEFAULT_ACCOUNT_USAGE_SCHEMA = "SNOWFLAKE.ACCOUNT_USAGE"
_UNSAFE_IDENT = re.compile(r'["\\;\n\r\x00]')


@dataclass(frozen=True, slots=True)
class DatabaseRow:
    name: str


@dataclass(frozen=True, slots=True)
class SchemaRow:
    database_name: str
    name: str


@dataclass(frozen=True, slots=True)
class TableRow:
    database_name: str
    schema_name: str
    name: str
    table_type: str
    comment: str | None = None


@dataclass(frozen=True, slots=True)
class IncrementalTableRow:
    """One row of the incremental table listing: a table changed
    since the watermark, or dropped since it (``deleted``).

    ``comment`` is the table COMMENT fetched separately from the
    listing (pin ``get_table_comment`` → ``SNOWFLAKE_GET_COMMENTS``):
    the incremental listing query itself carries no COMMENT column,
    yet incremental tables still get a description, exactly as in
    official's per-table processing.
    """

    name: str
    table_type: str
    deleted: bool = False
    comment: str | None = None


# Incremental table listing (official
# ``SNOWFLAKE_INCREMENTAL_GET_TABLE_NAMES``): rank every row of a
# name with the alive one first, so the dropped twin left by CREATE
# OR REPLACE (whose LAST_DDL is later) never wins. Alive rows bypass
# the window filter so a replace straddling the cutoff still finds
# its live row; the window is applied to the name's latest DDL
# instead. ``{account_usage}``, ``{include_transient_tables}`` and
# ``{include_views}`` are interpolated; database, schema and the
# watermark (twice) are ``%s`` binds.
SNOWFLAKE_INCREMENTAL_GET_TABLE_NAMES = """
select TABLE_NAME, DELETED, COMPUTED_TABLE_TYPE as TABLE_TYPE
from (
    select
        TABLE_NAME,
        DELETED,
        CASE
            WHEN IS_TRANSIENT = 'YES' THEN 'TRANSIENT TABLE'
            WHEN IS_DYNAMIC = 'YES' THEN 'DYNAMIC TABLE'
            WHEN IS_ICEBERG = 'YES' THEN 'ICEBERG TABLE'
            ELSE TABLE_TYPE
        END as COMPUTED_TABLE_TYPE,
        ROW_NUMBER() over (
            partition by TABLE_NAME order by DELETED desc nulls first, LAST_DDL desc
        ) as ROW_NUMBER,
        max(DATE_PART(epoch_millisecond, LAST_DDL)) over (partition by TABLE_NAME) as NAME_LAST_DDL
    from {account_usage}.tables
    where TABLE_CATALOG = %s
    and TABLE_SCHEMA = %s
    and {include_transient_tables}
    and (DELETED is null or DATE_PART(epoch_millisecond, LAST_DDL) >= %s)
    and {include_views}
)
where ROW_NUMBER = 1
and NAME_LAST_DDL >= %s
"""


@dataclass(frozen=True, slots=True)
class ColumnRow:
    database_name: str
    schema_name: str
    table_name: str
    name: str
    data_type: str
    ordinal_position: int
    char_length: int | None = None
    comment: str | None = None
    is_nullable: bool | None = None


@dataclass(frozen=True, slots=True)
class TagRow:
    """One ``tag_references`` row (pin snowflake/queries.py:94,104,117).

    ``object_name`` is the tagged table for table tags and the tagged
    schema for schema tags; ``column_name`` is set only for
    column-level tags.
    """

    tag_name: str
    tag_value: str | None
    object_database: str | None = None
    object_schema: str | None = None
    object_name: str | None = None
    column_name: str | None = None


class CatalogReader(Protocol):
    def list_databases(self) -> Sequence[DatabaseRow]: ...

    def list_schemas(self, database: str) -> Sequence[SchemaRow]: ...

    def list_tables(self, database: str, schema: str) -> Sequence[TableRow]: ...

    def list_columns(self, database: str, schema: str, table: str) -> Sequence[ColumnRow]: ...

    def list_semantic_view_names(self, database: str, schema: str) -> Sequence[str]:
        """Semantic view names in a schema (pin ``get_semantic_view_names``).

        Reads ``INFORMATION_SCHEMA.SEMANTIC_VIEWS`` — an Enterprise-only
        catalog view, so a reader may raise on accounts without it; the
        caller treats that as "no semantic views" and continues.
        """
        ...

    def list_semantic_view_objects(
        self, database: str, schema: str, view: str
    ) -> Mapping[str, Sequence[SemanticObjectRow]]:
        """Semantic objects of one view, keyed by catalog view name.

        One entry per ``SEMANTIC_CATALOG_VIEWS`` view (dimensions, facts,
        metrics), each a list of ``SemanticObjectRow`` in pin row layout.
        """
        ...

    def list_incremental_tables(
        self,
        database: str,
        schema: str,
        *,
        start_timestamp_ms: int,
        include_transient: bool = True,
        include_views: bool = True,
    ) -> Sequence[IncrementalTableRow]: ...

    def list_table_tags(self, database: str, schema: str) -> Sequence[TagRow]: ...

    def list_schema_tags(self, database: str, schema: str) -> Sequence[TagRow]: ...

    def list_database_tags(self, database: str) -> Sequence[TagRow]: ...


class SequenceCatalogReader:
    def __init__(
        self,
        *,
        databases: Sequence[DatabaseRow] = (),
        schemas: Sequence[SchemaRow] = (),
        tables: Sequence[TableRow] = (),
        columns: Sequence[ColumnRow] = (),
        procedures: Sequence[ProcedureRow] = (),
        constraints: Sequence[ConstraintRow] = (),
        ddls: Mapping[tuple[str, str, str], str] | None = None,
        samples: Mapping[tuple[str, str, str], list[Any]] | None = None,
        incremental_tables: Mapping[tuple[str, str], Sequence[IncrementalTableRow]] | None = None,
        table_tags: Sequence[TagRow] = (),
        schema_tags: Sequence[TagRow] = (),
        database_tags: Sequence[TagRow] = (),
        semantic_views: Sequence[tuple[str, str, str]] = (),
        semantic_objects: (
            Mapping[tuple[str, str, str], Mapping[str, Sequence[SemanticObjectRow]]]
            | None
        ) = None,
    ) -> None:
        self._databases = list(databases)
        self._schemas = list(schemas)
        self._tables = list(tables)
        self._columns = list(columns)
        self._procedures = list(procedures)
        self._constraints = list(constraints)
        self._ddls = dict(ddls or {})
        self._samples = dict(samples or {})
        self._incremental_tables = dict(incremental_tables or {})
        self._table_tags = list(table_tags)
        self._schema_tags = list(schema_tags)
        self._database_tags = list(database_tags)
        self._semantic_views = list(semantic_views)
        self._semantic_objects = dict(semantic_objects or {})

    def list_databases(self) -> Sequence[DatabaseRow]:
        return self._databases

    def list_schemas(self, database: str) -> Sequence[SchemaRow]:
        return [row for row in self._schemas if row.database_name == database]

    def list_tables(self, database: str, schema: str) -> Sequence[TableRow]:
        return [
            row
            for row in self._tables
            if row.database_name == database and row.schema_name == schema
        ]

    def list_incremental_tables(
        self,
        database: str,
        schema: str,
        *,
        start_timestamp_ms: int,
        include_transient: bool = True,
        include_views: bool = True,
    ) -> Sequence[IncrementalTableRow]:
        return list(self._incremental_tables.get((database, schema), ()))

    def list_columns(self, database: str, schema: str, table: str) -> Sequence[ColumnRow]:
        return [
            row
            for row in self._columns
            if row.database_name == database
            and row.schema_name == schema
            and row.table_name == table
        ]

    def list_semantic_view_names(self, database: str, schema: str) -> Sequence[str]:
        return [
            view
            for db, sch, view in self._semantic_views
            if db == database and sch == schema
        ]

    def list_semantic_view_objects(
        self, database: str, schema: str, view: str
    ) -> Mapping[str, Sequence[SemanticObjectRow]]:
        return dict(self._semantic_objects.get((database, schema, view), {}))

    def list_table_tags(self, database: str, schema: str) -> Sequence[TagRow]:
        return [
            row
            for row in self._table_tags
            if row.object_database == database and row.object_schema == schema
        ]

    def list_schema_tags(self, database: str, schema: str) -> Sequence[TagRow]:
        return [
            row
            for row in self._schema_tags
            if row.object_database == database and row.object_name == schema
        ]

    def list_database_tags(self, database: str) -> Sequence[TagRow]:
        return [row for row in self._database_tags if row.object_database == database]

    def list_procedures(self, database: str, schema: str) -> Sequence[ProcedureRow]:
        return [
            row
            for row in self._procedures
            if row.database_name == database and row.schema_name == schema
        ]

    def list_constraints(self, database: str, schema: str) -> Sequence[ConstraintRow]:
        return [
            row
            for row in self._constraints
            if row.database_name == database and row.schema_name == schema
        ]

    def get_table_ddl(self, database: str, schema: str, table: str) -> str | None:
        return self._ddls.get((database, schema, table))

    def sample_column_values(
        self, database: str, schema: str, table: str, column: str, limit: int
    ) -> list[Any]:
        return list(self._samples.get((database, schema, table, column), ()))[:limit]


class CursorCatalogReader:
    """Reads Snowflake INFORMATION_SCHEMA through a DB-API cursor factory."""

    def __init__(self, connect, *, account_usage: str | None = None):
        self._connect = connect
        # Pin snowflake connection default: SNOWFLAKE.ACCOUNT_USAGE.
        self._account_usage = account_usage or DEFAULT_ACCOUNT_USAGE_SCHEMA

    def _account_usage_ident(self) -> str:
        """The account-usage schema as a quoted dotted identifier."""
        return ".".join(
            quote_snowflake_ident(part) for part in self._account_usage.split(".")
        )

    def list_databases(self) -> Sequence[DatabaseRow]:
        rows = self._fetch(
            "SELECT DATABASE_NAME FROM INFORMATION_SCHEMA.DATABASES ORDER BY DATABASE_NAME"
        )
        return [DatabaseRow(name=row[0]) for row in rows]

    def list_schemas(self, database: str) -> Sequence[SchemaRow]:
        ident = quote_snowflake_ident(database)
        rows = self._fetch(
            f"SELECT CATALOG_NAME, SCHEMA_NAME FROM {ident}.INFORMATION_SCHEMA.SCHEMATA "
            "ORDER BY SCHEMA_NAME"
        )
        return [SchemaRow(database_name=row[0], name=row[1]) for row in rows]

    def list_tables(self, database: str, schema: str) -> Sequence[TableRow]:
        ident = quote_snowflake_ident(database)
        rows = self._fetch(
            f"""
            SELECT TABLE_CATALOG, TABLE_SCHEMA, TABLE_NAME, TABLE_TYPE, COMMENT
            FROM {ident}.INFORMATION_SCHEMA.TABLES
            WHERE TABLE_SCHEMA = %s
            ORDER BY TABLE_NAME
            """,
            (schema,),
        )
        return [
            TableRow(
                database_name=row[0],
                schema_name=row[1],
                name=row[2],
                table_type=row[3],
                comment=_blank_to_none(row[4]),
            )
            for row in rows
        ]

    def list_incremental_tables(
        self,
        database: str,
        schema: str,
        *,
        start_timestamp_ms: int,
        include_transient: bool = True,
        include_views: bool = True,
    ) -> Sequence[IncrementalTableRow]:
        """Tables changed or dropped since ``start_timestamp_ms``.

        Reads the account-usage tables view (official
        ``SNOWFLAKE_INCREMENTAL_GET_TABLE_NAMES``). The account-usage
        schema is quoted per segment; the transient/views filters
        follow the connection and source flags, with the official
        defaults (transient included, views included).
        """
        account_usage = self._account_usage_ident()
        sql = SNOWFLAKE_INCREMENTAL_GET_TABLE_NAMES.format(
            account_usage=account_usage,
            include_transient_tables=(
                "TRUE"
                if include_transient
                else "COALESCE(IS_TRANSIENT, 'NO') != 'YES'"
            ),
            include_views="TRUE" if include_views else "TABLE_TYPE != 'VIEW'",
        )
        rows = self._fetch(
            sql,
            (database, schema, start_timestamp_ms, start_timestamp_ms),
        )
        comments = self._table_comments(database, schema)
        return [
            IncrementalTableRow(
                name=row[0],
                table_type=row[2] or "BASE TABLE",
                deleted=row[1] is not None,
                comment=None if row[1] is not None else comments.get(row[0]),
            )
            for row in rows
        ]

    def list_semantic_view_names(self, database: str, schema: str) -> Sequence[str]:
        ident = quote_snowflake_ident(database)
        rows = self._fetch(
            f"""
            SELECT NAME FROM {ident}.INFORMATION_SCHEMA.SEMANTIC_VIEWS
            WHERE SCHEMA = %s
            ORDER BY NAME
            """,
            (schema,),
        )
        return [row[0] for row in rows]

    def list_semantic_view_objects(
        self, database: str, schema: str, view: str
    ) -> Mapping[str, Sequence[SemanticObjectRow]]:
        """One per-view query per catalog view (pin's 90030 fallback shape).

        The schema-wide batch is a pin optimization; the product fetches
        per table everywhere else, so per-view queries keep the reader
        uniform. The catalog view name is interpolated from the module
        constant only — never from caller input.
        """
        ident = quote_snowflake_ident(database)
        objects: dict[str, list[SemanticObjectRow]] = {}
        for catalog_view in SEMANTIC_CATALOG_VIEWS:
            rows = self._fetch(
                f"""
                SELECT TABLE_NAME, NAME, DATA_TYPE, EXPRESSION, COMMENT, SYNONYMS
                FROM {ident}.INFORMATION_SCHEMA.{catalog_view}
                WHERE SEMANTIC_VIEW_SCHEMA = %s AND SEMANTIC_VIEW_NAME = %s
                """,
                (schema, view),
            )
            objects[catalog_view] = [
                SemanticObjectRow(
                    table_name=row[0],
                    name=row[1],
                    data_type=row[2],
                    expression=row[3],
                    comment=row[4],
                    synonyms=row[5],
                )
                for row in rows
            ]
        return objects

    def _table_comments(self, database: str, schema: str) -> Mapping[str, str]:
        """COMMENT per table in one schema.

        Pin ``get_table_comment`` runs the schema-wide
        ``SNOWFLAKE_GET_COMMENTS`` query (``information_schema.TABLES``)
        and looks each table up in the result; this is the same fetch,
        scoped to the schema being listed. A failure here only drops
        descriptions — pin's ``get_table_description`` likewise warns
        and continues — so a role without INFORMATION_SCHEMA access
        never aborts the incremental run.
        """
        try:
            ident = quote_snowflake_ident(database)
            rows = self._fetch(
                f"""
                SELECT TABLE_NAME, COMMENT
                FROM {ident}.INFORMATION_SCHEMA.TABLES
                WHERE TABLE_SCHEMA = %s AND COMMENT IS NOT NULL
                """,
                (schema,),
            )
        except Exception as exc:
            logger.warning(
                "skipping Snowflake table comments for %s.%s: %s",
                database,
                schema,
                exc,
            )
            return {}
        return {
            row[0]: comment
            for row in rows
            if (comment := _blank_to_none(row[1])) is not None
        }

    def list_columns(self, database: str, schema: str, table: str) -> Sequence[ColumnRow]:
        ident = quote_snowflake_ident(database)
        rows = self._fetch(
            f"""
            SELECT TABLE_CATALOG, TABLE_SCHEMA, TABLE_NAME, COLUMN_NAME, DATA_TYPE,
                   ORDINAL_POSITION, CHARACTER_MAXIMUM_LENGTH, COMMENT, IS_NULLABLE
            FROM {ident}.INFORMATION_SCHEMA.COLUMNS
            WHERE TABLE_SCHEMA = %s AND TABLE_NAME = %s
            ORDER BY ORDINAL_POSITION
            """,
            (schema, table),
        )
        return [
            ColumnRow(
                database_name=row[0],
                schema_name=row[1],
                table_name=row[2],
                name=row[3],
                data_type=row[4],
                ordinal_position=int(row[5]),
                char_length=row[6],
                comment=_blank_to_none(row[7]),
                is_nullable=nullable_flag(row[8]),
            )
            for row in rows
        ]

    def list_table_tags(self, database: str, schema: str) -> Sequence[TagRow]:
        # Pin SNOWFLAKE_FETCH_TABLE_TAGS (queries.py:94): one row per
        # table or column tag, COLUMN_NAME set only for column tags.
        rows = self._fetch(
            f"""
            SELECT TAG_NAME, TAG_VALUE, OBJECT_DATABASE, OBJECT_SCHEMA,
                   OBJECT_NAME, COLUMN_NAME
            FROM {self._account_usage_ident()}.tag_references
            WHERE OBJECT_DATABASE = %s AND OBJECT_SCHEMA = %s
              AND OBJECT_DELETED IS NULL
            """,
            (database, schema),
        )
        return [
            TagRow(
                tag_name=row[0],
                tag_value=row[1],
                object_database=row[2],
                object_schema=row[3],
                object_name=row[4],
                column_name=row[5],
            )
            for row in rows
        ]

    def list_schema_tags(self, database: str, schema: str) -> Sequence[TagRow]:
        # Pin SNOWFLAKE_FETCH_SCHEMA_TAGS (queries.py:104).
        rows = self._fetch(
            f"""
            SELECT TAG_NAME, TAG_VALUE, OBJECT_NAME
            FROM {self._account_usage_ident()}.tag_references
            WHERE OBJECT_DATABASE = %s AND OBJECT_SCHEMA IS NULL
              AND OBJECT_NAME IS NOT NULL AND COLUMN_NAME IS NULL
              AND DOMAIN = 'SCHEMA' AND OBJECT_DELETED IS NULL
            """,
            (database,),
        )
        return [
            TagRow(
                tag_name=row[0],
                tag_value=row[1],
                object_database=database,
                object_name=row[2],
            )
            for row in rows
            if row[2] == schema
        ]

    def list_database_tags(self, database: str) -> Sequence[TagRow]:
        # Pin SNOWFLAKE_FETCH_DATABASE_TAGS (queries.py:117).
        rows = self._fetch(
            f"""
            SELECT TAG_NAME, TAG_VALUE, OBJECT_DATABASE
            FROM {self._account_usage_ident()}.tag_references
            WHERE OBJECT_DATABASE = %s AND OBJECT_SCHEMA IS NULL
              AND OBJECT_NAME IS NULL AND COLUMN_NAME IS NULL
              AND DOMAIN = 'DATABASE' AND OBJECT_DELETED IS NULL
            """,
            (database,),
        )
        return [
            TagRow(
                tag_name=row[0],
                tag_value=row[1],
                object_database=row[2],
            )
            for row in rows
        ]

    def list_procedures(self, database: str, schema: str) -> Sequence[ProcedureRow]:
        ident = quote_snowflake_ident(database)
        rows = self._fetch(
            f"""
            SELECT PROCEDURE_CATALOG, PROCEDURE_SCHEMA, PROCEDURE_NAME, 'PROCEDURE',
                   PROCEDURE_LANGUAGE, PROCEDURE_DEFINITION, COMMENT, CREATED, LAST_ALTERED
            FROM {ident}.INFORMATION_SCHEMA.PROCEDURES
            WHERE PROCEDURE_SCHEMA = %s
            UNION ALL
            SELECT FUNCTION_CATALOG, FUNCTION_SCHEMA, FUNCTION_NAME, 'FUNCTION',
                   FUNCTION_LANGUAGE, FUNCTION_DEFINITION, COMMENT, CREATED, LAST_ALTERED
            FROM {ident}.INFORMATION_SCHEMA.FUNCTIONS
            WHERE FUNCTION_SCHEMA = %s
            ORDER BY 3
            """,
            (schema, schema),
        )
        return [
            ProcedureRow(
                database_name=row[0],
                schema_name=row[1],
                name=row[2],
                routine_type=row[3],
                language=row[4],
                definition=row[5],
                comment=_blank_to_none(row[6]),
                created_ms=epoch_ms(row[7]),
                updated_ms=epoch_ms(row[8]),
            )
            for row in rows
        ]
    def list_constraints(self, database: str, schema: str) -> Sequence[ConstraintRow]:
        # No referential join: the INFORMATION_SCHEMA referential view is
        # unverified for Snowflake, so foreign keys carry no referred
        # columns (schema-valid: nothing in tableConstraint is required).
        ident = quote_snowflake_ident(database)
        rows = self._fetch(
            f"""
            SELECT tc.TABLE_SCHEMA, tc.TABLE_NAME, tc.CONSTRAINT_NAME, tc.CONSTRAINT_TYPE,
                   kcu.COLUMN_NAME, kcu.ORDINAL_POSITION
            FROM {ident}.INFORMATION_SCHEMA.TABLE_CONSTRAINTS tc
            JOIN {ident}.INFORMATION_SCHEMA.KEY_COLUMN_USAGE kcu
              ON kcu.CONSTRAINT_SCHEMA = tc.CONSTRAINT_SCHEMA
             AND kcu.CONSTRAINT_NAME = tc.CONSTRAINT_NAME
             AND kcu.TABLE_SCHEMA = tc.TABLE_SCHEMA
             AND kcu.TABLE_NAME = tc.TABLE_NAME
            WHERE tc.TABLE_SCHEMA = %s
              AND tc.CONSTRAINT_TYPE IN ('PRIMARY KEY', 'FOREIGN KEY', 'UNIQUE')
            ORDER BY tc.TABLE_NAME, tc.CONSTRAINT_NAME, kcu.ORDINAL_POSITION
            """,
            (schema,),
        )
        return [
            ConstraintRow(
                database_name=database,
                schema_name=row[0],
                table_name=row[1],
                constraint_name=row[2],
                constraint_type=row[3],
                column_name=row[4],
                ordinal_position=int(row[5]),
            )
            for row in rows
        ]

    def get_table_ddl(self, database: str, schema: str, table: str) -> str | None:
        name = ".".join(
            quote_snowflake_ident(part) for part in (database, schema, table)
        )
        rows = self._fetch("SELECT GET_DDL('TABLE', %s)", (name,))
        if not rows:
            return None
        return rows[0][0]

    def sample_column_values(
        self, database: str, schema: str, table: str, column: str, limit: int
    ) -> list[Any]:
        ident = quote_snowflake_ident(column)
        table_ident = ".".join(
            quote_snowflake_ident(part) for part in (database, schema, table)
        )
        rows = self._fetch(
            f"SELECT {ident} FROM {table_ident} WHERE {ident} IS NOT NULL LIMIT %s",
            (limit,),
        )
        return [row[0] for row in rows]

    def _fetch(self, sql: str, params: tuple[Any, ...] = ()) -> list[tuple[Any, ...]]:
        with self._connect() as connection:
            cursor = connection.cursor()
            try:
                cursor.execute(sql, params)
                return list(cursor.fetchall())
            finally:
                cursor.close()


@register_source("snowflake")
class SnowflakeSource:
    def __init__(
        self,
        config: SourceConfig,
        *,
        reader: CatalogReader | None = None,
        connect=None,
        incremental: ResolvedIncremental | None = None,
    ) -> None:
        self._config = config
        self._reader = reader or (
            CursorCatalogReader(connect, account_usage=self._account_usage())
            if connect is not None
            else None
        )
        self._incremental = incremental
        self._deleted_table_fqns: list[str] = []

    def _account_usage(self) -> str:
        """The configured accountUsageSchema, pin default
        SNOWFLAKE.ACCOUNT_USAGE."""
        return str(
            (self._config.connection or {}).get("accountUsageSchema")
            or DEFAULT_ACCOUNT_USAGE_SCHEMA
        )

    def prepare(self) -> None:
        return None

    def close(self) -> None:
        return None

    def deleted_table_fqns(self) -> list[str]:
        """FQNs of tables the incremental listing reported as dropped
        during this run (empty on a full run)."""
        return list(self._deleted_table_fqns)

    def produce(self) -> Iterable[WorkflowRecord]:
        yield self._service_record()
        reader = self._require_reader()
        require_ddl_support(reader, "Snowflake", enabled=self._config.include_ddl)
        require_json_sampling_support(reader, "Snowflake", enabled=self._config.extract_json_schema)
        for database in self._selected_databases(reader):
            schemas = self._selected_schemas(reader, database.name)
            # Account-usage tags of this database, defined before the
            # entities they label (pin snowflake/metadata.py yield_tag /
            # yield_database_tag, gated on includeTags).
            collector = self._collect_tags(reader, database.name, schemas)
            if collector is not None:
                yield from collector.definitions()
            database_fqn = build_fqn(self._config.service_name, database.name)
            yield DatabaseRecord(
                name=database.name,
                service=self._config.service_name,
                tags=collector.labels_for(database_fqn) if collector is not None else [],
            )
            for schema in schemas:
                schema_fqn = build_fqn(self._config.service_name, database.name, schema.name)
                yield SchemaRecord(
                    name=schema.name,
                    database=database_fqn,
                    tags=collector.labels_for(schema_fqn) if collector is not None else [],
                )
                constraints = schema_constraints_for_database_schema(
                    reader,
                    database.name,
                    service_name=self._config.service_name,
                    schema_name=schema.name,
                )
                tables = self._tables_for_schema(
                    reader, database.name, schema.name, schema_fqn
                )
                for record in map_ordered(
                    tables,
                    partial(
                        self._table_record,
                        reader=reader,
                        database_name=database.name,
                        schema=schema,
                        constraints=constraints,
                        schema_fqn=schema_fqn,
                        tags=collector,
                    ),
                    workers=self._config.threads,
                ):
                    if record is not None:
                        yield record
                yield from self._semantic_view_metrics(
                    reader, database.name, schema, schema_fqn, tables
                )
                yield from procedures_for_database_schema(
                    reader,
                    database.name,
                    schema_fqn=schema_fqn,
                    schema_name=schema.name,
                    include=self._config.include_stored_procedures,
                    exclude=self._config.exclude_stored_procedures,
                    enabled=self._config.include_stored_procedures_enabled,
                    use_fqn=self._config.use_fqn_for_filtering,
                    owner_names_for=owner_names_resolver(
                        self._config.owner_config,
                        service_name=self._config.service_name,
                        database_name=database.name,
                        schema_name=schema.name,
                    ),
                )

    def _collect_tags(
        self,
        reader: CatalogReader,
        database_name: str,
        schemas: list[SchemaRow],
    ) -> TagCollector | None:
        """Account-usage tags of one database, or None when the
        includeTags gate is off.

        Pin ``snowflake/metadata.py`` (``yield_tag`` /
        ``yield_database_tag``): classification = TAG_NAME, tag =
        TAG_VALUE; a tag without a value carries no meaning and is
        skipped (``snowflake_tag_definition`` / pin ``has_tag_value``).
        Table rows with COLUMN_NAME set label that column.
        """
        if not self._config.include_tags:
            return None
        try:
            collector = TagCollector()
            database_fqn = build_fqn(self._config.service_name, database_name)
            for row in reader.list_database_tags(database_name):
                collector.define(
                    snowflake_tag_definition(row.tag_name, row.tag_value),
                    entity_fqn=database_fqn,
                )
            for schema in schemas:
                schema_fqn = build_fqn(
                    self._config.service_name, database_name, schema.name
                )
                for row in reader.list_schema_tags(database_name, schema.name):
                    collector.define(
                        snowflake_tag_definition(row.tag_name, row.tag_value),
                        entity_fqn=schema_fqn,
                    )
                for row in reader.list_table_tags(database_name, schema.name):
                    if not row.object_name:
                        continue
                    table_fqn = f"{schema_fqn}.{quote_name(row.object_name)}"
                    entity_fqn = (
                        f"{table_fqn}.{quote_name(row.column_name)}"
                        if row.column_name
                        else table_fqn
                    )
                    collector.define(
                        snowflake_tag_definition(row.tag_name, row.tag_value),
                        entity_fqn=entity_fqn,
                    )
        except Exception as exc:
            # Pin yield_tag tolerates a tag-fetch failure (logs and
            # continues without tags); a role without ACCOUNT_USAGE
            # access must not abort the whole scan.
            logger.warning(
                "skipping Snowflake tags for database %s: %s", database_name, exc
            )
            return None
        return collector

    def _table_record(
        self,
        table: TableRow,
        *,
        reader: CatalogReader,
        database_name: str,
        schema: SchemaRow,
        constraints: SchemaConstraints,
        schema_fqn: str,
        tags: TagCollector | None = None,
    ) -> TableRecord | None:
        """One table's record, or None when the table is filtered out.

        Runs in a worker thread when ``threads > 1``: it only touches
        this table's rows plus read-only shared state.
        """
        table_type = map_table_type(table.table_type)
        if not is_selected_table(
            table.name,
            table_type,
            include_tables=self._config.include_tables,
            exclude_tables=self._config.exclude_tables,
            include_views=self._config.include_views,
            include_tables_enabled=self._config.include_tables_enabled,
            fqn=f"{schema_fqn}.{quote_name(table.name)}",
            use_fqn=self._config.use_fqn_for_filtering,
        ):
            return None
        columns = self._columns(reader, table)
        constraints.apply(table.name, columns)
        ddl = table_ddl_for_database_schema(
            reader,
            "Snowflake",
            database_name,
            schema_name=schema.name,
            table_name=table.name,
            enabled=self._config.include_ddl,
        )
        attach_json_schemas_for_database_schema(
            reader,
            "Snowflake",
            database_name,
            schema.name,
            table.name,
            columns,
            self._config,
        )
        owner_names = resolve_owner_names(
            self._config.owner_config,
            service_name=self._config.service_name,
            database_name=database_name,
            schema_name=schema.name,
            entity_name=table.name,
        )
        table_fqn = f"{schema_fqn}.{quote_name(table.name)}"
        if tags is not None:
            for column in columns:
                column.tags = tags.labels_for(
                    f"{table_fqn}.{quote_name(column.name)}"
                )
        return TableRecord(
            name=table.name,
            database_schema=schema_fqn,
            table_type=table_type,
            description=table.comment,
            columns=columns,
            table_constraints=constraints.for_table(table.name),
            owner_names=owner_names,
            schema_definition=ddl,
            tags=tags.labels_for(table_fqn) if tags is not None else [],
        )

    def _service_record(self) -> DatabaseServiceRecord:
        connection = snowflake_common.build_service_connection_config(
            raw=self._config.connection or {},
        )
        return DatabaseServiceRecord(
            name=self._config.service_name,
            service_type="Snowflake",
            display_name=self._config.service_display_name,
            description=None,
            connection=connection,
        )

    def _require_reader(self) -> CatalogReader:
        if self._reader is not None:
            return self._reader
        return CursorCatalogReader(
            _snowflake_connect(self._config.connection),
            account_usage=self._account_usage(),
        )

    def _tables_for_schema(
        self,
        reader: CatalogReader,
        database: str,
        schema: str,
        schema_fqn: str,
    ) -> list[TableRow]:
        """Tables to ingest for one schema.

        On an incremental run the account-usage listing replaces the
        full listing: only changed tables are produced, and dropped
        tables are recorded for the workflow's delete step instead
        (official ``SnowflakeTableList.get_deleted``). The listing
        rows already carry each table's COMMENT (fetched separately,
        as in official's ``get_table_comment``), so changed tables
        ingest with their description.
        """
        if self._incremental is not None and self._incremental.enabled:
            start_ms = self._incremental.start_timestamp_ms
            if start_ms is None:
                return []
            rows = reader.list_incremental_tables(
                database,
                schema,
                start_timestamp_ms=start_ms,
                include_transient=bool(
                    (self._config.connection or {}).get(
                        "includeTransientTables", True
                    )
                ),
                include_views=self._config.include_views,
            )
            tables: list[TableRow] = []
            for row in rows:
                if row.deleted:
                    self._deleted_table_fqns.append(
                        build_fqn(
                            self._config.service_name, database, schema, row.name
                        )
                    )
                    continue
                tables.append(
                    TableRow(
                        database_name=database,
                        schema_name=schema,
                        name=row.name,
                        table_type=row.table_type,
                        comment=row.comment,
                    )
                )
            return tables
        tables = list(reader.list_tables(database, schema))
        if self._include_semantic_views():
            try:
                for name in reader.list_semantic_view_names(database, schema):
                    tables.append(
                        TableRow(
                            database_name=database,
                            schema_name=schema,
                            name=name,
                            table_type="SEMANTIC_VIEW",
                        )
                    )
            except Exception as exc:
                # Non-Enterprise accounts have no SEMANTIC_VIEWS catalog
                # view: warn and continue without semantic views.
                logger.warning(
                    "skipping Snowflake semantic views for %s.%s: %s",
                    database,
                    schema,
                    exc,
                )
        return tables

    def _include_databases(self) -> list[str]:
        if self._config.include_databases:
            return list(self._config.include_databases)
        database = self._config.connection.get("database")
        return [str(database)] if database else []

    def _selected_databases(self, reader: CatalogReader) -> list[DatabaseRow]:
        exclude = list(self._config.exclude_databases) + list(_SYSTEM_DATABASES)
        return [
            database
            for database in reader.list_databases()
            if is_selected(
                database.name,
                include=self._include_databases(),
                exclude=exclude,
                fqn=build_fqn(self._config.service_name, database.name),
                use_fqn=self._config.use_fqn_for_filtering,
            )
        ]

    def _selected_schemas(self, reader: CatalogReader, database: str) -> list[SchemaRow]:
        exclude = list(self._config.exclude_schemas) + list(_SYSTEM_SCHEMAS)
        return [
            schema
            for schema in reader.list_schemas(database)
            if is_selected(
                schema.name,
                include=self._config.include_schemas,
                exclude=exclude,
                fqn=build_fqn(self._config.service_name, database, schema.name),
                use_fqn=self._config.use_fqn_for_filtering,
            )
        ]

    def _include_semantic_views(self) -> bool:
        """The includeSemanticViews connection flag (pin default false)."""
        return bool((self._config.connection or {}).get("includeSemanticViews"))

    def _semantic_view_metrics(
        self,
        reader: CatalogReader,
        database_name: str,
        schema: SchemaRow,
        schema_fqn: str,
        tables: list[TableRow],
    ) -> Iterable[MetricRecord]:
        """One MetricRecord per metric on each semantic view in the schema.

        Pin ``yield_table_metrics``: a separate stage that re-reads the
        semantic catalog for the view, so it runs after the view's
        TableRecord has been yielded (the sink flushes buffered tables
        before writing a metric, so the assets back-reference resolves).
        Failures are swallowed per view (warn + continue) so an
        unsupported account never fails ingestion of the other views.
        """
        if not self._include_semantic_views():
            return
        for table in tables:
            if table.table_type != "SEMANTIC_VIEW":
                continue
            try:
                objects = reader.list_semantic_view_objects(
                    database_name, schema.name, table.name
                )
            except Exception as exc:
                logger.warning(
                    "skipping Snowflake semantic view metrics for %s.%s.%s: %s",
                    database_name,
                    schema.name,
                    table.name,
                    exc,
                )
                continue
            metric_rows = objects.get(SEMANTIC_METRICS, ())
            if not metric_rows:
                continue
            view_fqn = build_fqn(
                self._config.service_name, database_name, schema.name, table.name
            )
            for metric_row in metric_rows:
                yield build_metric_record(
                    service=self._config.service_name,
                    database=database_name,
                    schema=schema.name,
                    view=table.name,
                    view_fqn=view_fqn,
                    metric_row=metric_row,
                    dimension_rows=list(
                        objects.get(SEMANTIC_DIMENSIONS, ())
                    ),
                    fact_rows=list(objects.get(SEMANTIC_FACTS, ())),
                )

    def _semantic_view_columns(
        self, reader: CatalogReader, table: TableRow
    ) -> list[ColumnRecord]:
        """Dimensions/facts of a semantic view as columns (pin
        ``_fetch_semantic_view_columns``).

        Failures are swallowed (warn + empty columns) so an unsupported
        account or missing catalog view never fails ingestion of the
        semantic view itself. Names deduplicate first-wins across the
        dimension and fact catalogs.
        """
        try:
            objects = reader.list_semantic_view_objects(
                table.database_name, table.schema_name, table.name
            )
        except Exception as exc:
            logger.warning(
                "failed to fetch semantic view columns for [%s.%s]: %s",
                table.schema_name,
                table.name,
                exc,
            )
            return []
        merged: dict[str, SemanticObjectRow] = {}
        for _kind, catalog_view in SEMANTIC_VIEW_COLUMN_KINDS:
            for row in objects.get(catalog_view, ()):
                merge_semantic_view_column(merged, row)
        return [
            ColumnRecord(
                name=row.name,
                data_type=map_snowflake_type(row.data_type),
                data_type_display=row.data_type,
                description=row.comment,
                ordinal_position=index,
            )
            for index, row in enumerate(merged.values())
        ]

    def _columns(self, reader: CatalogReader, table: TableRow) -> list[ColumnRecord]:
        if table.table_type == "SEMANTIC_VIEW":
            return self._semantic_view_columns(reader, table)
        columns = []
        for column in reader.list_columns(table.database_name, table.schema_name, table.name):
            data_type = map_snowflake_type(column.data_type)
            columns.append(
                ColumnRecord(
                    name=column.name,
                    constraint=column_constraint_from_nullable(column.is_nullable),
                    data_type=data_type,
                    data_type_display=column.data_type,
                    description=column.comment,
                    ordinal_position=column.ordinal_position,
                    data_length=check_col_length(data_type, _as_int(column.char_length)),
                )
            )
        return columns


def quote_snowflake_ident(name: str) -> str:
    if not name or _UNSAFE_IDENT.search(name):
        raise WorkflowError(f"unsafe Snowflake identifier {name!r}")
    return '"' + name.replace('"', '""') + '"'


def _blank_to_none(value: Any) -> str | None:
    if value is None:
        return None
    text = str(value).strip()
    return text or None


def _as_int(value: Any) -> int | None:
    if value is None:
        return None
    return int(value)


def _snowflake_connect(connection: dict[str, Any]):
    if not connection.get("account"):
        raise WorkflowError("snowflake source.connection.account is required")
    try:
        import snowflake.connector
    except ImportError as exc:
        raise WorkflowError(
            "snowflake live reads need the optional extra: "
            "pip install 'smartmetadata-ingestion[snowflake]'"
        ) from exc

    def connect():
        kwargs: dict[str, Any] = {
            "user": connection.get("username"),
            "password": connection.get("password"),
            "account": connection.get("account"),
            "warehouse": connection.get("warehouse"),
            "database": connection.get("database"),
            "role": connection.get("role"),
        }
        return snowflake.connector.connect(**{key: value for key, value in kwargs.items() if value})

    return connect
