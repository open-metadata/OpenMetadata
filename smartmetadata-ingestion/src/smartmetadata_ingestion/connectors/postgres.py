# Copyright 2026 SmartMetadata authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0

"""Postgres reference connector. Reads information_schema through a CatalogReader."""

from __future__ import annotations

import logging
from collections.abc import Iterable, Mapping, Sequence
from dataclasses import dataclass
from functools import partial
from typing import Any, Protocol

from smartmetadata_ingestion.config import SourceConfig
from smartmetadata_ingestion.connectors import postgres_common
from smartmetadata_ingestion.connectors.constraints import (
    ConstraintRow,
    DeferredForeignKeys,
    DeferredTableConstraints,
    SchemaConstraints,
    column_constraint_from_nullable,
    nullable_flag,
    schema_constraints_for_schema,
)
from smartmetadata_ingestion.connectors.ddl import (
    require_ddl_support,
    table_ddl_for_schema,
)
from smartmetadata_ingestion.connectors.json_schema import (
    attach_json_schemas_for_schema,
    quote_double_ident,
    require_json_sampling_support,
)
from smartmetadata_ingestion.connectors.owners import (
    owner_names_resolver,
    resolve_owner_names,
)
from smartmetadata_ingestion.connectors.parallel import map_ordered
from smartmetadata_ingestion.connectors.procedures import ProcedureRow, procedures_for_schema
from smartmetadata_ingestion.connectors.registry import register_source
from smartmetadata_ingestion.connectors.select import is_selected, is_selected_table
from smartmetadata_ingestion.connectors.table_types import map_table_type as _map_table_type
from smartmetadata_ingestion.connectors.tags import (
    POSTGRES_CLASSIFICATION_NAME,
    TagCollector,
    postgres_tag_definition,
)
from smartmetadata_ingestion.datatypes import check_col_length, map_postgres_type
from smartmetadata_ingestion.errors import WorkflowError
from smartmetadata_ingestion.fqn import build_fqn, quote_name
from smartmetadata_ingestion.records import (
    ColumnRecord,
    DatabaseRecord,
    DatabaseServiceRecord,
    SchemaRecord,
    TableRecord,
    WorkflowRecord,
)

logger = logging.getLogger(__name__)

_SYSTEM_SCHEMAS = frozenset({"information_schema", "pg_catalog", "pg_toast"})


@dataclass(frozen=True, slots=True)
class SchemaRow:
    name: str


@dataclass(frozen=True, slots=True)
class TableRow:
    schema_name: str
    name: str
    table_type: str
    comment: str | None = None


@dataclass(frozen=True, slots=True)
class ColumnRow:
    schema_name: str
    table_name: str
    name: str
    data_type: str
    ordinal_position: int
    char_length: int | None = None
    comment: str | None = None
    is_nullable: bool | None = None


@dataclass(frozen=True, slots=True)
class ViewRow:
    schema_name: str
    name: str
    definition: str


@dataclass(frozen=True, slots=True)
class PolicyTagRow:
    """One ``pg_policy`` row: a Postgres policy tag on a table.

    Pin ``postgres/queries.py:78`` (``POSTGRES_GET_ALL_TABLE_PG_POLICY``):
    the policy name becomes the tag, the classification is the
    connection's ``classificationName``.
    """

    policy_name: str
    table_catalog: str
    table_schema: str
    table_name: str


class CatalogReader(Protocol):
    def list_schemas(self) -> Sequence[SchemaRow]: ...

    def list_tables(self, schema: str) -> Sequence[TableRow]: ...

    def list_columns(self, schema: str, table: str) -> Sequence[ColumnRow]: ...

    def list_policy_tags(self, schema: str, database: str) -> Sequence[PolicyTagRow]: ...

    def list_views(self) -> Sequence[ViewRow]: ...


class SequenceCatalogReader:
    """In-memory catalog used by tests and the static dry-run path."""

    def __init__(
        self,
        *,
        schemas: Sequence[SchemaRow] = (),
        tables: Sequence[TableRow] = (),
        columns: Sequence[ColumnRow] = (),
        views: Sequence[ViewRow] = (),
        procedures: Sequence[ProcedureRow] = (),
        constraints: Sequence[ConstraintRow] = (),
        samples: Mapping[tuple[str, str], list[Any]] | None = None,
        policy_tags: Sequence[PolicyTagRow] = (),
    ) -> None:
        self._schemas = list(schemas)
        self._tables = list(tables)
        self._columns = list(columns)
        self._views = list(views)
        self._procedures = list(procedures)
        self._constraints = list(constraints)
        self._samples = dict(samples or {})
        self._policy_tags = list(policy_tags)

    def list_schemas(self) -> Sequence[SchemaRow]:
        return self._schemas

    def list_tables(self, schema: str) -> Sequence[TableRow]:
        return [row for row in self._tables if row.schema_name == schema]

    def list_columns(self, schema: str, table: str) -> Sequence[ColumnRow]:
        return [
            row for row in self._columns if row.schema_name == schema and row.table_name == table
        ]

    def list_views(self) -> Sequence[ViewRow]:
        return self._views

    def list_procedures(self, schema: str) -> Sequence[ProcedureRow]:
        return [row for row in self._procedures if row.schema_name == schema]

    def list_constraints(self, schema: str) -> Sequence[ConstraintRow]:
        return [row for row in self._constraints if row.schema_name == schema]

    def sample_column_values(
        self, schema: str, table: str, column: str, limit: int
    ) -> list[Any]:
        return list(self._samples.get((schema, table, column), ()))[:limit]

    def list_policy_tags(self, schema: str, database: str) -> Sequence[PolicyTagRow]:
        return [
            row
            for row in self._policy_tags
            if row.table_schema == schema and row.table_catalog == database
        ]


class CursorCatalogReader:
    """Reads Postgres information_schema through a DB-API cursor factory."""

    def __init__(self, connect):
        self._connect = connect

    def list_schemas(self) -> Sequence[SchemaRow]:
        rows = self._fetch(
            "SELECT schema_name FROM information_schema.schemata ORDER BY schema_name"
        )
        return [SchemaRow(name=row[0]) for row in rows]

    def list_tables(self, schema: str) -> Sequence[TableRow]:
        rows = self._fetch(
            """
            SELECT table_schema, table_name, table_type
            FROM information_schema.tables
            WHERE table_schema = %s
            ORDER BY table_name
            """,
            (schema,),
        )
        return [TableRow(schema_name=row[0], name=row[1], table_type=row[2]) for row in rows]

    def list_columns(self, schema: str, table: str) -> Sequence[ColumnRow]:
        rows = self._fetch(
            """
            SELECT table_schema, table_name, column_name, data_type, ordinal_position,
                   character_maximum_length, is_nullable
            FROM information_schema.columns
            WHERE table_schema = %s AND table_name = %s
            ORDER BY ordinal_position
            """,
            (schema, table),
        )
        return [
            ColumnRow(
                schema_name=row[0],
                table_name=row[1],
                name=row[2],
                data_type=row[3],
                ordinal_position=int(row[4]),
                char_length=row[5],
                is_nullable=nullable_flag(row[6]),
            )
            for row in rows
        ]

    def list_views(self) -> Sequence[ViewRow]:
        rows = self._fetch(
            """
            SELECT table_schema, table_name, view_definition
            FROM information_schema.views
            ORDER BY table_schema, table_name
            """
        )
        return [ViewRow(schema_name=row[0], name=row[1], definition=row[2] or "") for row in rows]

    def list_procedures(self, schema: str) -> Sequence[ProcedureRow]:
        rows = self._fetch(
            """
            SELECT routine_schema, routine_name, routine_type, external_language,
                   routine_definition
            FROM information_schema.routines
            WHERE routine_schema = %s
            ORDER BY routine_name
            """,
            (schema,),
        )
        return [
            ProcedureRow(
                schema_name=row[0],
                name=row[1],
                routine_type=row[2],
                language=row[3],
                definition=row[4],
            )
            for row in rows
        ]
    def list_constraints(self, schema: str) -> Sequence[ConstraintRow]:
        rows = self._fetch(
            """
            SELECT tc.table_schema, tc.table_name, tc.constraint_name, tc.constraint_type,
                   kcu.column_name, kcu.ordinal_position,
                   kcu2.table_schema, kcu2.table_name, kcu2.column_name
            FROM information_schema.table_constraints tc
            JOIN information_schema.key_column_usage kcu
              ON kcu.constraint_schema = tc.constraint_schema
             AND kcu.constraint_name = tc.constraint_name
             AND kcu.table_schema = tc.table_schema
             AND kcu.table_name = tc.table_name
            LEFT JOIN information_schema.referential_constraints rc
              ON rc.constraint_schema = tc.constraint_schema
             AND rc.constraint_name = tc.constraint_name
            LEFT JOIN information_schema.key_column_usage kcu2
              ON kcu2.constraint_schema = rc.unique_constraint_schema
             AND kcu2.constraint_name = rc.unique_constraint_name
             AND kcu2.ordinal_position = kcu.ordinal_position
            WHERE tc.table_schema = %s
              AND tc.constraint_type IN ('PRIMARY KEY', 'FOREIGN KEY', 'UNIQUE')
            ORDER BY tc.table_name, tc.constraint_name, kcu.ordinal_position
            """,
            (schema,),
        )
        return [
            ConstraintRow(
                schema_name=row[0],
                table_name=row[1],
                constraint_name=row[2],
                constraint_type=row[3],
                column_name=row[4],
                ordinal_position=int(row[5]),
                referred_schema=row[6],
                referred_table=row[7],
                referred_column=row[8],
            )
            for row in rows
        ]

    def list_policy_tags(self, schema: str, database: str) -> Sequence[PolicyTagRow]:
        rows = self._fetch(
            """
            SELECT pc.oid              AS object_id,
                   pp.polname          AS polname,
                   current_database()  AS table_catalog,
                   pn.nspname          AS table_schema,
                   pc.relname          AS table_name
            FROM      pg_policy    AS pp
            JOIN      pg_class     AS pc ON pp.polrelid    = pc.oid
            JOIN      pg_namespace AS pn ON pc.relnamespace = pn.oid
            WHERE pn.nspname = %s
              AND current_database() = %s
            """,
            (schema, database),
        )
        return [
            PolicyTagRow(
                policy_name=row[1],
                table_catalog=row[2],
                table_schema=row[3],
                table_name=row[4],
            )
            for row in rows
        ]

    def sample_column_values(
        self, schema: str, table: str, column: str, limit: int
    ) -> list[Any]:
        ident = quote_double_ident(column)
        rows = self._fetch(
            f"SELECT {ident} FROM {quote_double_ident(schema)}.{quote_double_ident(table)} "
            f"WHERE {ident} IS NOT NULL LIMIT %s",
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


@register_source("postgres")
class PostgresSource:
    def __init__(
        self,
        config: SourceConfig,
        *,
        reader: CatalogReader | None = None,
        connect=None,
    ) -> None:
        self._config = config
        self._reader = reader or (CursorCatalogReader(connect) if connect is not None else None)
        self._deferred = DeferredForeignKeys()

    def deferred_table_constraints(self) -> list[DeferredTableConstraints]:
        """Foreign keys held back from create requests, for the post-scan
        patch (ADR:2026-11-25-fk-deferral)."""
        return self._deferred.deferred_tables()

    def prepare(self) -> None:
        return None

    def close(self) -> None:
        return None

    def produce(self) -> Iterable[WorkflowRecord]:
        yield self._service_record()
        database_name = self._database_name()
        if not is_selected(
            database_name,
            include=self._config.include_databases,
            exclude=self._config.exclude_databases,
            fqn=build_fqn(self._config.service_name, database_name),
            use_fqn=self._config.use_fqn_for_filtering,
        ):
            # A filtered-out single database yields the service
            # record only: nothing below it was listed.
            return
        reader = self._require_reader()
        require_ddl_support(reader, "Postgres", enabled=self._config.include_ddl)
        require_json_sampling_support(reader, "Postgres", enabled=self._config.extract_json_schema)
        schemas = self._selected_schemas(reader, database_name)
        # Policy tags of the selected schemas, defined before the
        # database they label (pin postgres/metadata.py yield_tag,
        # gated on includeTags; definitions first, as pin
        # _drain_tag_definitions does).
        collector = self._collect_tags(reader, database_name, schemas)
        if collector is not None:
            yield from collector.definitions()
        yield DatabaseRecord(name=database_name, service=self._config.service_name)
        for schema in schemas:
            database_fqn = build_fqn(self._config.service_name, database_name)
            yield SchemaRecord(name=schema.name, database=database_fqn)
            schema_fqn = build_fqn(self._config.service_name, database_name, schema.name)
            constraints = schema_constraints_for_schema(
                reader,
                service_name=self._config.service_name,
                database_name=database_name,
                schema_name=schema.name,
            )
            # Per-table extraction runs through map_ordered: sequential
            # for the default threads=1, parallel table ingestion in
            # input order for threads>1 (pin topology_runner threads).
            for record in map_ordered(
                reader.list_tables(schema.name),
                partial(
                    self._table_record,
                    reader=reader,
                    database_name=database_name,
                    schema=schema,
                    constraints=constraints,
                    schema_fqn=schema_fqn,
                    tags=collector,
                ),
                workers=self._config.threads,
            ):
                if record is not None:
                    yield record
            yield from procedures_for_schema(
                reader,
                schema_fqn=schema_fqn,
                schema_name=schema.name,
                include=self._config.include_stored_procedures,
                exclude=self._config.exclude_stored_procedures,
                enabled=self._config.include_stored_procedures_enabled,
                use_fqn=self._config.use_fqn_for_filtering,
                owner_names_for=owner_names_resolver(
                    self._config.owner_config,
                    service_name=self._config.service_name,
                    database_name=database_name,
                    schema_name=schema.name,
                ),
            )

    def _collect_tags(
        self,
        reader: CatalogReader,
        database_name: str,
        schemas: list[SchemaRow],
    ) -> TagCollector | None:
        """Policy tags of the selected schemas, or None when the
        includeTags gate is off.

        Pin ``postgres/metadata.py`` (``yield_tag``): one query over
        ``pg_policy`` joined to ``pg_class`` / ``pg_namespace``,
        classification = the connection's ``classificationName``
        (default ``PostgresPolicyTags``), tag = the policy name.
        """
        if not self._config.include_tags:
            return None
        # Pin postgres/metadata.py: the classification is the
        # connection's classificationName, default PostgresPolicyTags.
        classification_name = str(
            (self._config.connection or {}).get("classificationName")
            or POSTGRES_CLASSIFICATION_NAME
        )
        try:
            collector = TagCollector()
            for schema in schemas:
                schema_fqn = build_fqn(
                    self._config.service_name, database_name, schema.name
                )
                for row in reader.list_policy_tags(schema.name, database_name):
                    collector.define(
                        postgres_tag_definition(
                            row.policy_name, classification_name=classification_name
                        ),
                        entity_fqn=f"{schema_fqn}.{quote_name(row.table_name)}",
                    )
        except Exception as exc:
            # Pin yield_tag tolerates a tag-fetch failure (logs and
            # continues without tags); a failed pg_policy read must
            # not abort the whole scan.
            logger.warning(
                "skipping Postgres tags for database %s: %s", database_name, exc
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
        this table's rows plus read-only shared state and the
        lock-guarded deferred-keys store.
        """
        table_type = _map_table_type(table.table_type)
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
        # Foreign keys stay out of the create request: the server
        # rejects a create whose referred table is not cataloged
        # yet, and the referred table may land later in this run
        # (ADR:2026-11-25-fk-deferral). The held-back keys are
        # patched on after the scan, once every table has landed.
        table_fqn = f"{schema_fqn}.{quote_name(table.name)}"
        table_constraints = self._deferred.hold_foreign_keys(
            table_fqn, constraints.for_table(table.name)
        )
        ddl = table_ddl_for_schema(
            reader,
            "Postgres",
            schema_name=schema.name,
            table_name=table.name,
            enabled=self._config.include_ddl,
        )
        attach_json_schemas_for_schema(
            reader,
            "Postgres",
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
        table_tags = tags.labels_for(table_fqn) if tags is not None else []
        return TableRecord(
            name=table.name,
            database_schema=schema_fqn,
            table_type=table_type,
            description=table.comment,
            columns=columns,
            table_constraints=table_constraints,
            owner_names=owner_names,
            schema_definition=ddl,
            tags=table_tags,
        )

    def _service_record(self) -> DatabaseServiceRecord:
        connection = postgres_common.build_service_connection_config(
            raw=self._config.connection or {},
        )
        return DatabaseServiceRecord(
            name=self._config.service_name,
            service_type="Postgres",
            display_name=self._config.service_display_name,
            description=None,
            connection=connection,
        )

    def _database_name(self) -> str:
        from smartmetadata_ingestion.naming import resolve_connection_defaults

        database, _ = resolve_connection_defaults(self._config.connection, "postgres")
        if not database:
            raise WorkflowError("postgres source.connection.database is required")
        return str(database)

    def _require_reader(self) -> CatalogReader:
        if self._reader is not None:
            return self._reader
        return CursorCatalogReader(_psycopg_connect(self._config.connection))

    def _selected_schemas(
        self, reader: CatalogReader, database_name: str
    ) -> list[SchemaRow]:
        exclude = list(self._config.exclude_schemas) + list(_SYSTEM_SCHEMAS)
        return [
            schema
            for schema in reader.list_schemas()
            if is_selected(
                schema.name,
                include=self._config.include_schemas,
                exclude=exclude,
                fqn=build_fqn(self._config.service_name, database_name, schema.name),
                use_fqn=self._config.use_fqn_for_filtering,
            )
        ]

    def _columns(self, reader: CatalogReader, table: TableRow) -> list[ColumnRecord]:
        columns = []
        for column in reader.list_columns(table.schema_name, table.name):
            data_type = map_postgres_type(column.data_type)
            columns.append(
                ColumnRecord(
                    name=column.name,
                    constraint=column_constraint_from_nullable(column.is_nullable),
                    data_type=data_type,
                    data_type_display=column.data_type,
                    description=column.comment,
                    ordinal_position=column.ordinal_position,
                    data_length=check_col_length(data_type, column.char_length),
                )
            )
        return columns


def _psycopg_connect(connection: dict[str, Any]):
    try:
        import psycopg
    except ImportError as exc:
        raise WorkflowError(
            "postgres live reads need the optional extra: "
            "pip install 'smartmetadata-ingestion[postgres]'"
        ) from exc
    host_port = connection.get("hostPort") or connection.get("host_port") or "localhost:5432"
    if ":" in host_port:
        host, port_text = host_port.rsplit(":", 1)
        port = int(port_text)
    else:
        host, port = host_port, 5432

    def connect():
        return psycopg.connect(
            host=host,
            port=port,
            user=connection.get("username"),
            # Same rule as postgres_common.password_of: the server returns
            # authType-only configs, so a top-level-only read sends an empty
            # password (same defect class as the MySQL source, fixed step 6).
            password=postgres_common.password_of(connection),
            dbname=connection.get("database"),
        )

    return connect
