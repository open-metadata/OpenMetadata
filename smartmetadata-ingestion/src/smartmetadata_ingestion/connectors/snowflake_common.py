# Copyright 2026 SmartMetadata authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0

"""Shared Snowflake connection, catalog/usage readers, and helpers.

Clean-room alignment to Apache OpenMetadata SnowflakeConnection / service_spec.
service_spec: metadata + lineage + usage + profiler + sampler + DQ + data_diff + connection.
Schema: supportsSystemProfile / supportsDataDiff / supportsProfiler / etc.
OSS: OM plugins["snowflake"] (snowflake-sqlalchemy / snowflake-connector-python). No collate-data-diff.
"""

from __future__ import annotations

from collections.abc import Sequence
from dataclasses import dataclass
from typing import Any, Protocol

from smartmetadata_ingestion.connectors.profile_sql import (
    SNOWFLAKE_TABLE_STATS_SQL,
    MetricParamsByColumn,
    ProfileOptions,
    SqlProfileReader,
    quote_ansi,
)
from smartmetadata_ingestion.data_quality.sampling import StaticSampleConfig
from smartmetadata_ingestion.errors import WorkflowError

DEFAULT_SCHEME = "snowflake"
DEFAULT_PORT = 443
_SYSTEM_DATABASES = frozenset({"snowflake", "snowflake_sample_data"})
_SYSTEM_SCHEMAS = frozenset({"information_schema", "pg_catalog", "pg_toast"})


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
    ) -> None:
        self._databases = list(databases)
        self._schemas = list(schemas)
        self._tables = list(tables)
        self._columns = list(columns)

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


def password_of(connection: dict[str, Any]) -> str:
    if connection.get("password") is not None:
        return str(connection.get("password") or "")
    auth = connection.get("authType")
    if isinstance(auth, dict) and auth.get("password") is not None:
        return str(auth.get("password") or "")
    return ""


def run_connection_test(connection: dict[str, Any]) -> list[str]:
    steps: list[str] = []
    if not connection.get("account"):
        raise WorkflowError("account is required")
    steps.append("CheckAccount")
    if not connection.get("username"):
        raise WorkflowError("username is required")
    steps.append("CheckUsername")
    if not connection.get("warehouse"):
        raise WorkflowError("warehouse is required")
    steps.append("CheckWarehouse")
    if not connection.get("database"):
        raise WorkflowError("database is required")
    steps.append("CheckDatabase")
    return steps


def build_service_connection_config(
    *,
    raw: dict[str, Any],
) -> dict[str, Any] | None:
    if not raw:
        return None
    config: dict[str, Any] = {
        "type": "Snowflake",
        "scheme": raw.get("scheme") or DEFAULT_SCHEME,
    }
    for key in (
        "username",
        "account",
        "role",
        "database",
        "warehouse",
        "queryTag",
        "accountUsageSchema",
        "systemMetricsBatchSize",
        "includeTransientTables",
        "includeStreams",
        "includeStages",
        "includeSemanticViews",
        "clientSessionKeepAlive",
        "useAccessHistory",
        "accessHistoryChunkSize",
        "creditCost",
        "snowflakeSourceHost",
        "supportsMetadataExtraction",
        "supportsIncrementalMetadataExtraction",
        "supportsUsageExtraction",
        "supportsLineageExtraction",
        "supportsDBTExtraction",
        "supportsProfiler",
        "supportsDatabase",
        "supportsQueryComment",
        "supportsSystemProfile",
        "supportsDataDiff",
    ):
        if raw.get(key) is not None and raw.get(key) != "":
            config[key] = raw[key]
    for key in (
        "schemaFilterPattern",
        "tableFilterPattern",
        "databaseFilterPattern",
        "storedProcedureFilterPattern",
        "connectionOptions",
        "connectionArguments",
        "policyAgentConfig",
    ):
        if isinstance(raw.get(key), dict) and raw.get(key):
            config[key] = dict(raw[key])
    # Always carried: pin sends the full connection on every service upsert,
    # and the server's PUT unmask restores only secrets present in the
    # incoming config — omitting them strips the stored secrets (§8.3).
    if raw.get("password"):
        config["password"] = str(raw["password"])
    if raw.get("privateKey"):
        config["privateKey"] = str(raw["privateKey"])
    if raw.get("snowflakePrivatekeyPassphrase"):
        config["snowflakePrivatekeyPassphrase"] = str(raw["snowflakePrivatekeyPassphrase"])
    return {"config": config}


def snowflake_connect(connection: dict[str, Any]):
    """Return a zero-arg connect() using snowflake-connector-python."""
    try:
        import snowflake.connector
    except ImportError as exc:
        raise WorkflowError(
            "snowflake live reads need the optional extra: "
            "pip install 'smartmetadata-ingestion[snowflake]'"
        ) from exc

    def connect():
        kwargs: dict[str, Any] = {
            "account": connection.get("account"),
            "user": connection.get("username"),
            "password": password_of(connection),
            "warehouse": connection.get("warehouse"),
            "database": connection.get("database"),
        }
        if connection.get("role"):
            kwargs["role"] = connection.get("role")
        if connection.get("privateKey"):
            kwargs["private_key"] = connection.get("privateKey")
        return snowflake.connector.connect(**kwargs)

    return connect


class CursorCatalogReader:
    """information_schema / pg_database reads for postgres-family engines."""

    def __init__(
        self, connect, *, ingest_all: bool = False, entry_database: str | None = None
    ) -> None:
        self._connect = connect
        self._ingest_all = ingest_all
        self._entry_database = entry_database

    def list_databases(self) -> Sequence[DatabaseRow]:
        if not self._ingest_all and self._entry_database:
            return [DatabaseRow(name=self._entry_database)]
        rows = self._fetch(
            "SELECT datname FROM pg_database WHERE datistemplate = false ORDER BY datname"
        )
        return [DatabaseRow(name=row[0]) for row in rows]

    def list_schemas(self, database: str) -> Sequence[SchemaRow]:
        rows = self._fetch(
            "SELECT schema_name FROM information_schema.schemata ORDER BY schema_name"
        )
        return [SchemaRow(database_name=database, name=row[0]) for row in rows]

    def list_tables(self, database: str, schema: str) -> Sequence[TableRow]:
        rows = self._fetch(
            """
            SELECT table_schema, table_name, table_type
            FROM information_schema.tables
            WHERE table_schema = %s
            ORDER BY table_name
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
            SELECT table_schema, table_name, column_name, data_type,
                   ordinal_position, character_maximum_length
            FROM information_schema.columns
            WHERE table_schema = %s AND table_name = %s
            ORDER BY ordinal_position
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
            )
            for row in rows
        ]

    def _fetch(self, sql: str, params: tuple[Any, ...] = ()) -> list[tuple[Any, ...]]:
        with self._connect() as connection:
            cursor = connection.cursor()
            try:
                cursor.execute(sql, params)
                return list(cursor.fetchall())
            finally:
                cursor.close()


class CursorProfileReader:
    """Live profile reads through a DB-API cursor factory."""

    def __init__(self, connect) -> None:
        self._reader = SqlProfileReader(
            connect,
            quote=quote_ansi,
            paramstyle="format",
            columns_sql=(
                "SELECT column_name, data_type FROM information_schema.columns "
                "WHERE table_catalog = {ph} AND table_schema = {ph} AND table_name = {ph} "
                "ORDER BY ordinal_position"
            ),
            columns_params=lambda database, schema, table: (database, schema, table),
            sample_template="SELECT * FROM {ident} LIMIT {limit}",
            ident_style="three",
            stat_row=ProfileStatRow,
            sample_row=SampleRow,
            dialect="snowflake",
            table_stats_sql=SNOWFLAKE_TABLE_STATS_SQL,
            table_stats_params=lambda database, schema, table: (database, schema, table),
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
