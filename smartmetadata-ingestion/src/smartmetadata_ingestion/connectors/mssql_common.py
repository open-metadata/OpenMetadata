# Copyright 2026 SmartMetadata authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0

"""Shared MSSQL connection, catalog/usage readers, and helpers.

Clean-room alignment to Apache OpenMetadata MssqlConnection / service_spec
(metadata, lineage, usage, sampler, data_diff, connection).
OSS locked: sqlalchemy-pytds (default); optional pyodbc / pymssql.
"""

from __future__ import annotations

from collections.abc import Sequence
from dataclasses import dataclass
from typing import Any, Protocol

from smartmetadata_ingestion.connectors.constraints import ConstraintRow, nullable_flag
from smartmetadata_ingestion.connectors.mssql_synonyms import SynonymRow
from smartmetadata_ingestion.connectors.procedures import ProcedureRow
from smartmetadata_ingestion.connectors.profile_sql import (
    MSSQL_TABLE_STATS_SQL,
    MetricParamsByColumn,
    ProfileOptions,
    SqlProfileReader,
    quote_mssql,
)
from smartmetadata_ingestion.data_quality.sampling import StaticSampleConfig
from smartmetadata_ingestion.errors import WorkflowError

SCHEME_PYTDS = "mssql+pytds"
SCHEME_PYODBC = "mssql+pyodbc"
SCHEME_PYMSSQL = "mssql+pymssql"
DEFAULT_SCHEME = SCHEME_PYTDS
DEFAULT_ODBC_DRIVER = "ODBC Driver 18 for SQL Server"

_SYSTEM_DATABASES = frozenset({"msdb", "model", "tempdb"})
_SYSTEM_SCHEMAS = frozenset({"information_schema", "sys", "guest"})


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
class ProfileStatRow:
    column_name: str | None
    row_count: int | None = None
    null_count: int | None = None
    distinct_count: int | None = None
    min_value: Any | None = None
    max_value: Any | None = None
    mean: float | None = None
    column_count: int | None = None
    column_names: list[str] | None = None
    values_count: int | None = None
    count_in_set: int | None = None
    like_count: int | None = None
    ilike_count: int | None = None
    not_like_count: int | None = None
    regex_count: int | None = None
    not_regex_count: int | None = None
    max_length: int | None = None
    min_length: int | None = None
    stddev: float | None = None
    sum_value: float | None = None
    unique_count: int | None = None
    null_missing_count: int | None = None
    distinct_proportion: float | None = None
    unique_proportion: float | None = None
    null_proportion: float | None = None
    duplicate_count: int | None = None
    like_ratio: float | None = None
    ilike_ratio: float | None = None
    median: float | None = None
    first_quartile: float | None = None
    third_quartile: float | None = None
    inter_quartile_range: float | None = None
    non_parametric_skew: float | None = None
    histogram: dict | None = None
    cardinality_distribution: dict | None = None
    size_in_byte: int | None = None
    create_date_time: str | None = None
    profile_sample: float | None = None
    profile_sample_type: str | None = None
    custom_metrics: list[dict] | None = None


@dataclass(frozen=True, slots=True)
class SampleRow:
    values: dict[str, Any]


class CatalogReader(Protocol):
    def list_databases(self) -> Sequence[DatabaseRow]: ...

    def list_schemas(self, database: str) -> Sequence[SchemaRow]: ...

    def list_tables(self, database: str, schema: str) -> Sequence[TableRow]: ...

    def list_columns(self, database: str, schema: str, table: str) -> Sequence[ColumnRow]: ...

    def list_synonyms(self, database: str) -> Sequence[SynonymRow]: ...


class ProfileReader(Protocol):
    def profile_table(
        self,
        database: str,
        schema: str,
        table: str,
        *,
        metric_params: MetricParamsByColumn | None = None,
        sample_config: StaticSampleConfig | None = None,
        options: ProfileOptions | None = None,
    ) -> Sequence[ProfileStatRow]: ...

    def sample_table(
        self, database: str, schema: str, table: str, *, limit: int = 50
    ) -> Sequence[SampleRow]: ...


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
        synonyms: Sequence[SynonymRow] = (),
    ) -> None:
        self._databases = list(databases)
        self._schemas = list(schemas)
        self._tables = list(tables)
        self._columns = list(columns)
        self._procedures = list(procedures)
        self._constraints = list(constraints)
        self._synonyms = list(synonyms)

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

    def list_columns(self, database: str, schema: str, table: str) -> Sequence[ColumnRow]:
        return [
            row
            for row in self._columns
            if row.database_name == database
            and row.schema_name == schema
            and row.table_name == table
        ]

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

    def list_synonyms(self, database: str) -> Sequence[SynonymRow]:
        return [
            row
            for row in self._synonyms
            if not row.database_name or row.database_name == database
        ]


class SequenceProfileReader:
    def __init__(
        self,
        *,
        stats: Sequence[ProfileStatRow] = (),
        samples: Sequence[SampleRow] = (),
    ) -> None:
        self._stats = list(stats)
        self._samples = list(samples)

    def profile_table(
        self,
        database: str,
        schema: str,
        table: str,
        *,
        metric_params: MetricParamsByColumn | None = None,
        sample_config: StaticSampleConfig | None = None,
        options: ProfileOptions | None = None,
    ) -> Sequence[ProfileStatRow]:
        return self._stats

    def sample_table(
        self, database: str, schema: str, table: str, *, limit: int = 50
    ) -> Sequence[SampleRow]:
        return self._samples[:limit]


def system_databases() -> frozenset[str]:
    return _SYSTEM_DATABASES


def system_schemas() -> frozenset[str]:
    return _SYSTEM_SCHEMAS


def normalize_scheme(raw: dict[str, Any]) -> str:
    scheme = str(raw.get("scheme") or DEFAULT_SCHEME).strip()
    if scheme not in {SCHEME_PYTDS, SCHEME_PYODBC, SCHEME_PYMSSQL}:
        raise WorkflowError(
            f"unsupported mssql scheme {scheme!r}; expected "
            f"{SCHEME_PYTDS}, {SCHEME_PYODBC}, or {SCHEME_PYMSSQL}"
        )
    return scheme


def password_of(connection: dict[str, Any]) -> str:
    auth = connection.get("authType")
    if isinstance(auth, dict) and auth.get("password") is not None:
        return str(auth.get("password") or "")
    return str(connection.get("password") or "")


def run_connection_test(connection: dict[str, Any]) -> list[str]:
    steps: list[str] = []
    if not connection.get("database"):
        raise WorkflowError("database is required")
    steps.append("CheckDatabase")
    if connection.get("hostPort"):
        steps.append("CheckHostPort")
    if connection.get("username"):
        steps.append("CheckUsername")
    normalize_scheme(connection)
    steps.append("CheckScheme")
    return steps


def build_service_connection_config(
    *,
    raw: dict[str, Any],
) -> dict[str, Any] | None:
    if not raw:
        return None
    config: dict[str, Any] = {
        "type": "Mssql",
        "scheme": normalize_scheme(raw) if raw.get("scheme") else DEFAULT_SCHEME,
    }
    for key in (
        "hostPort",
        "username",
        "database",
        "driver",
        "encrypt",
        "trustServerCertificate",
        "ingestAllDatabases",
        "includeSynonyms",
    ):
        if raw.get(key) is not None and raw.get(key) != "":
            config[key] = raw[key]
    # Always carried: pin sends the full connection on every service upsert,
    # and the server's PUT unmask restores only secrets present in the
    # incoming config — omitting the password strips the stored secret (§8.3).
    pwd = password_of(raw)
    if pwd:
        config["password"] = pwd
    return {"config": config}


def mssql_connect(connection: dict[str, Any]):
    """Return a zero-arg connect() for the configured scheme."""

    scheme = normalize_scheme(connection)
    host_port = connection.get("hostPort") or "localhost:1433"
    if ":" in str(host_port):
        host, port_text = str(host_port).rsplit(":", 1)
        port = int(port_text)
    else:
        host, port = str(host_port), 1433
    database = connection.get("database")
    username = connection.get("username")
    password = password_of(connection)

    if scheme == SCHEME_PYTDS:
        try:
            import pytds  # type: ignore
        except ImportError as exc:
            raise WorkflowError(
                "mssql+pytds live reads need: pip install 'smartmetadata-ingestion[mssql]'"
            ) from exc

        def connect_pytds():
            return pytds.connect(
                server=host,
                port=port,
                database=database,
                user=username,
                password=password,
            )

        return connect_pytds

    if scheme == SCHEME_PYMSSQL:
        try:
            import pymssql  # type: ignore
        except ImportError as exc:
            raise WorkflowError(
                "mssql+pymssql live reads need: pip install 'smartmetadata-ingestion[mssql-pymssql]'"
            ) from exc

        def connect_pymssql():
            return pymssql.connect(
                server=host,
                port=port,
                user=username,
                password=password,
                database=database,
            )

        return connect_pymssql

    # pyodbc
    try:
        import pyodbc  # type: ignore
    except ImportError as exc:
        raise WorkflowError(
            "mssql+pyodbc live reads need: pip install 'smartmetadata-ingestion[mssql-odbc]'"
        ) from exc
    driver = connection.get("driver") or DEFAULT_ODBC_DRIVER
    encrypt = "yes" if connection.get("encrypt") else "no"
    trust = "yes" if connection.get("trustServerCertificate") else "no"
    conn_str = (
        f"DRIVER={{{driver}}};SERVER={host},{port};DATABASE={database};"
        f"UID={username};PWD={password};Encrypt={encrypt};"
        f"TrustServerCertificate={trust}"
    )

    def connect_pyodbc():
        return pyodbc.connect(conn_str)

    return connect_pyodbc


class CursorCatalogReader:
    """INFORMATION_SCHEMA reads; database list from sys.databases."""

    def __init__(self, connect, *, ingest_all: bool = False, entry_database: str | None = None) -> None:
        self._connect = connect
        self._ingest_all = ingest_all
        self._entry_database = entry_database

    def list_databases(self) -> Sequence[DatabaseRow]:
        if not self._ingest_all and self._entry_database:
            return [DatabaseRow(name=self._entry_database)]
        rows = self._fetch("SELECT name FROM sys.databases ORDER BY name")
        return [DatabaseRow(name=row[0]) for row in rows]

    def list_schemas(self, database: str) -> Sequence[SchemaRow]:
        rows = self._fetch(
            f"SELECT name FROM [{database}].sys.schemas ORDER BY name"
            if self._use_qualified()
            else "SELECT SCHEMA_NAME FROM INFORMATION_SCHEMA.SCHEMATA ORDER BY SCHEMA_NAME"
        )
        if self._use_qualified():
            return [SchemaRow(database_name=database, name=row[0]) for row in rows]
        return [SchemaRow(database_name=database, name=row[0]) for row in rows]

    def list_tables(self, database: str, schema: str) -> Sequence[TableRow]:
        rows = self._fetch(
            """
            SELECT TABLE_SCHEMA, TABLE_NAME, TABLE_TYPE
            FROM INFORMATION_SCHEMA.TABLES
            WHERE TABLE_SCHEMA = ?
            ORDER BY TABLE_NAME
            """,
            (schema,),
        )
        return [
            TableRow(
                database_name=database,
                schema_name=row[0],
                name=row[1],
                table_type=row[2] or "BASE TABLE",
            )
            for row in rows
        ]

    def list_columns(self, database: str, schema: str, table: str) -> Sequence[ColumnRow]:
        rows = self._fetch(
            """
            SELECT TABLE_SCHEMA, TABLE_NAME, COLUMN_NAME, DATA_TYPE,
                   ORDINAL_POSITION, CHARACTER_MAXIMUM_LENGTH, IS_NULLABLE
            FROM INFORMATION_SCHEMA.COLUMNS
            WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ?
            ORDER BY ORDINAL_POSITION
            """,
            (schema, table),
        )
        return [
            ColumnRow(
                database_name=database,
                schema_name=row[0],
                table_name=row[1],
                name=row[2],
                data_type=row[3] or "STRING",
                ordinal_position=int(row[4]),
                char_length=row[5],
                is_nullable=nullable_flag(row[6]),
            )
            for row in rows
        ]

    def list_procedures(self, database: str, schema: str) -> Sequence[ProcedureRow]:
        rows = self._fetch(
            """
            SELECT ROUTINE_SCHEMA, ROUTINE_NAME, ROUTINE_TYPE, ROUTINE_DEFINITION
            FROM INFORMATION_SCHEMA.ROUTINES
            WHERE ROUTINE_SCHEMA = ?
            ORDER BY ROUTINE_NAME
            """,
            (schema,),
        )
        return [
            ProcedureRow(
                database_name=database,
                schema_name=row[0],
                name=row[1],
                routine_type=row[2],
                definition=row[3],
            )
            for row in rows
        ]
    def list_constraints(self, database: str, schema: str) -> Sequence[ConstraintRow]:
        rows = self._fetch(
            """
            SELECT tc.TABLE_SCHEMA, tc.TABLE_NAME, tc.CONSTRAINT_NAME, tc.CONSTRAINT_TYPE,
                   kcu.COLUMN_NAME, kcu.ORDINAL_POSITION,
                   kcu2.TABLE_SCHEMA, kcu2.TABLE_NAME, kcu2.COLUMN_NAME
            FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS tc
            JOIN INFORMATION_SCHEMA.KEY_COLUMN_USAGE kcu
              ON kcu.CONSTRAINT_SCHEMA = tc.CONSTRAINT_SCHEMA
             AND kcu.CONSTRAINT_NAME = tc.CONSTRAINT_NAME
             AND kcu.TABLE_SCHEMA = tc.TABLE_SCHEMA
             AND kcu.TABLE_NAME = tc.TABLE_NAME
            LEFT JOIN INFORMATION_SCHEMA.REFERENTIAL_CONSTRAINTS rc
              ON rc.CONSTRAINT_SCHEMA = tc.CONSTRAINT_SCHEMA
             AND rc.CONSTRAINT_NAME = tc.CONSTRAINT_NAME
            LEFT JOIN INFORMATION_SCHEMA.KEY_COLUMN_USAGE kcu2
              ON kcu2.CONSTRAINT_SCHEMA = rc.UNIQUE_CONSTRAINT_SCHEMA
             AND kcu2.CONSTRAINT_NAME = rc.UNIQUE_CONSTRAINT_NAME
             AND kcu2.ORDINAL_POSITION = kcu.ORDINAL_POSITION
            WHERE tc.TABLE_SCHEMA = ?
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
                referred_schema=row[6],
                referred_table=row[7],
                referred_column=row[8],
            )
            for row in rows
        ]

    def list_synonyms(self, database: str) -> Sequence[SynonymRow]:
        # The database name is an identifier, not a value: it is
        # interpolated, with `]` escaped, like the official query.
        escaped_database = database.replace("]", "]]")
        rows = self._fetch(
            "SELECT sch.name, syn.name, syn.base_object_name "
            f"FROM [{escaped_database}].sys.synonyms syn "
            f"JOIN [{escaped_database}].sys.schemas sch "
            "ON syn.schema_id = sch.schema_id"
        )
        return [
            SynonymRow(
                synonym_schema=row[0],
                synonym_name=row[1],
                base_object_name=row[2],
                database_name=database,
            )
            for row in rows
        ]

    def _use_qualified(self) -> bool:
        return bool(self._ingest_all)

    def _fetch(self, sql: str, params: tuple[Any, ...] = ()) -> list[tuple[Any, ...]]:
        with self._connect() as connection:
            cursor = connection.cursor()
            try:
                if params:
                    cursor.execute(sql, params)
                else:
                    cursor.execute(sql)
                return list(cursor.fetchall())
            finally:
                cursor.close()


class CursorProfileReader:
    """Live profile reads through a DB-API cursor factory."""

    def __init__(self, connect) -> None:
        self._reader = SqlProfileReader(
            connect,
            quote=quote_mssql,
            paramstyle="qmark",
            columns_sql=(
                "SELECT column_name, data_type FROM information_schema.columns "
                "WHERE table_catalog = {ph} AND table_schema = {ph} AND table_name = {ph} "
                "ORDER BY ordinal_position"
            ),
            columns_params=lambda database, schema, table: (database, schema, table),
            sample_template="SELECT TOP ({limit}) * FROM {ident}",
            ident_style="three",
            stat_row=ProfileStatRow,
            sample_row=SampleRow,
            dialect="mssql",
            table_stats_sql=MSSQL_TABLE_STATS_SQL,
            table_stats_params=lambda database, schema, table: (schema, table),
        )

    def profile_table(
        self,
        database: str,
        schema: str,
        table: str,
        *,
        metric_params: MetricParamsByColumn | None = None,
        sample_config: StaticSampleConfig | None = None,
        options: ProfileOptions | None = None,
    ) -> Sequence[ProfileStatRow]:
        return self._reader.profile(
            database,
            schema,
            table,
            metric_params=metric_params,
            sample_config=sample_config,
            options=options,
        )

    def sample_table(
        self, database: str, schema: str, table: str, *, limit: int = 50
    ) -> Sequence[SampleRow]:
        return self._reader.sample(database, schema, table, limit=limit)
