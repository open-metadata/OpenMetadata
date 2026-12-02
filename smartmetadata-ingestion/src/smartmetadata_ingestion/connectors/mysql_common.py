# Copyright 2026 SmartMetadata authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0

"""Shared Mysql connection, catalog reader, and helpers.

Clean-room alignment to Apache OpenMetadata MysqlConnection / service_spec
(metadata + lineage + profiler + connection). No usage/sampler/data_diff invent.
OSS: PyMySQL (mysql-family; no dedicated plugins["mysql"] key in setup.py).
"""

from __future__ import annotations

from collections.abc import Sequence
from dataclasses import dataclass
from typing import Any, Protocol

from smartmetadata_ingestion.connectors.profile_sql import (
    MYSQL_TABLE_STATS_SQL,
    MetricParamsByColumn,
    ProfileOptions,
    SqlProfileReader,
    quote_mysql,
)
from smartmetadata_ingestion.data_quality.sampling import StaticSampleConfig
from smartmetadata_ingestion.errors import WorkflowError

DEFAULT_SCHEME = "mysql+pymysql"
_SYSTEM_SCHEMAS = frozenset({"information_schema", "mysql", "performance_schema", "sys"})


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
    def list_schemas(self) -> Sequence[SchemaRow]: ...
    def list_tables(self, schema: str) -> Sequence[TableRow]: ...
    def list_columns(self, schema: str, table: str) -> Sequence[ColumnRow]: ...


class ProfileReader(Protocol):
    def profile_table(
        self,
        schema: str,
        table: str,
        *,
        metric_params: MetricParamsByColumn | None = None,
        sample_config: StaticSampleConfig | None = None,
        options: ProfileOptions | None = None,
    ) -> Sequence[ProfileStatRow]: ...
    def sample_table(self, schema: str, table: str, *, limit: int = 50) -> Sequence[SampleRow]: ...


class SequenceCatalogReader:
    def __init__(
        self,
        *,
        schemas: Sequence[SchemaRow] = (),
        tables: Sequence[TableRow] = (),
        columns: Sequence[ColumnRow] = (),
    ) -> None:
        self._schemas = list(schemas)
        self._tables = list(tables)
        self._columns = list(columns)

    def list_schemas(self) -> Sequence[SchemaRow]:
        return self._schemas

    def list_tables(self, schema: str) -> Sequence[TableRow]:
        return [row for row in self._tables if row.schema_name == schema]

    def list_columns(self, schema: str, table: str) -> Sequence[ColumnRow]:
        return [
            row
            for row in self._columns
            if row.schema_name == schema and row.table_name == table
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
        schema: str,
        table: str,
        *,
        metric_params: MetricParamsByColumn | None = None,
        sample_config: StaticSampleConfig | None = None,
        options: ProfileOptions | None = None,
    ) -> Sequence[ProfileStatRow]:
        return self._stats

    def sample_table(self, schema: str, table: str, *, limit: int = 50) -> Sequence[SampleRow]:
        return self._samples[:limit]


def system_schemas() -> frozenset[str]:
    return _SYSTEM_SCHEMAS


def password_of(connection: dict[str, Any]) -> str:
    auth = connection.get("authType")
    if isinstance(auth, dict) and auth.get("password") is not None:
        return str(auth.get("password") or "")
    return str(connection.get("password") or "")


def run_connection_test(connection: dict[str, Any]) -> list[str]:
    steps: list[str] = []
    if not connection.get("hostPort"):
        raise WorkflowError("hostPort is required")
    steps.append("CheckHostPort")
    if not connection.get("username"):
        raise WorkflowError("username is required")
    steps.append("CheckUsername")
    return steps


def test_live_connection(connection: dict[str, Any], *, connect=None) -> None:
    """Open the connection and run ``SELECT 1``; raises WorkflowError on failure.

    This is the live half of a test connection (``run_connection_test``
    above only checks the shape). ``connect`` is the injectable factory
    used by tests; production uses :func:`mysql_connect`.
    """
    factory = connect or mysql_connect(connection)
    try:
        with factory() as conn:
            cursor = conn.cursor()
            try:
                cursor.execute("SELECT 1")
                cursor.fetchone()
            finally:
                cursor.close()
    except WorkflowError:
        raise
    except Exception as exc:  # noqa: BLE001 - surfaced as a workflow error
        raise WorkflowError(f"mysql test connection failed: {exc}") from exc


def build_service_connection_config(
    *,
    raw: dict[str, Any],
) -> dict[str, Any] | None:
    if not raw:
        return None
    config: dict[str, Any] = {
        "type": "Mysql",
        "scheme": raw.get("scheme") or DEFAULT_SCHEME,
    }
    for key in (
        "hostPort",
        "username",
        "databaseName",
        "databaseSchema",
        "useSlowLogs",
        "queryHistoryTable",
        "supportsMetadataExtraction",
        "supportsDBTExtraction",
        "supportsProfiler",
        "supportsQueryComment",
        "supportsDataDiff",
        "supportsUsageExtraction",
        "supportsLineageExtraction",
    ):
        if raw.get(key) is not None and raw.get(key) != "":
            config[key] = raw[key]
    for key in (
        "schemaFilterPattern",
        "tableFilterPattern",
        "databaseFilterPattern",
        "storedProcedureFilterPattern",
        "sslConfig",
        "connectionOptions",
        "connectionArguments",
        "authType",
    ):
        if isinstance(raw.get(key), dict) and raw.get(key):
            config[key] = dict(raw[key])
    # Always carried: pin sends the full connection on every service upsert,
    # and the server's PUT unmask restores only secrets present in the
    # incoming config — a top-level password left out here strips the stored
    # secret (§8.3). (authType itself is copied in the dict loop above.)
    pwd = password_of(raw)
    if pwd:
        # Prefer authType password shape when present; else top-level password.
        if isinstance(config.get("authType"), dict):
            config["authType"] = {**config["authType"], "password": pwd}
        else:
            config["authType"] = {"password": pwd}
    return {"config": config}


def connection_database(connection: dict[str, Any]) -> str | None:
    """The database a pymysql connection opens, per pin's URL rule.

    Official ``get_connection_url_common`` (pin a3012259ca,
    ``connections/builders.py``) puts ``/database`` in the URL path
    when the connection carries ``database``, else ``/databaseSchema``
    when set; ``databaseName`` never enters the URL — it only names
    the OpenMetadata Database entity. All four pymysql builders share
    this one rule so they cannot disagree again.
    """
    database = connection.get("database") or connection.get("databaseSchema")
    return str(database) if database else None


def mysql_connect(connection: dict[str, Any]):
    try:
        import pymysql
    except ImportError as exc:
        raise WorkflowError(
            "mysql live reads need the optional extra: "
            "pip install 'smartmetadata-ingestion[mysql]'"
        ) from exc
    host_port = connection.get("hostPort") or "localhost:3306"
    if ":" in str(host_port):
        host, port_text = str(host_port).rsplit(":", 1)
        port = int(port_text)
    else:
        host, port = str(host_port), 3306
    database = connection_database(connection)

    def connect():
        return pymysql.connect(
            host=host,
            port=port,
            user=connection.get("username"),
            password=password_of(connection),
            database=database,
        )

    return connect


class CursorCatalogReader:
    def __init__(self, connect) -> None:
        self._connect = connect

    def list_schemas(self) -> Sequence[SchemaRow]:
        rows = self._fetch(
            "SELECT schema_name FROM information_schema.schemata ORDER BY schema_name"
        )
        return [SchemaRow(name=row[0]) for row in rows]

    def list_tables(self, schema: str) -> Sequence[TableRow]:
        rows = self._fetch(
            """
            SELECT table_schema, table_name, table_type, table_comment
            FROM information_schema.tables
            WHERE table_schema = %s
            ORDER BY table_name
            """,
            (schema,),
        )
        return [
            TableRow(
                schema_name=row[0],
                name=row[1],
                table_type=row[2] or "BASE TABLE",
                comment=_blank_to_none(row[3]),
            )
            for row in rows
        ]

    def list_columns(self, schema: str, table: str) -> Sequence[ColumnRow]:
        rows = self._fetch(
            """
            SELECT table_schema, table_name, column_name, data_type, ordinal_position,
                   character_maximum_length, column_comment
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
                data_type=row[3] or "STRING",
                ordinal_position=int(row[4]),
                char_length=row[5],
                comment=_blank_to_none(row[6]),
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


def _blank_to_none(value: Any) -> str | None:
    if value is None:
        return None
    text = str(value).strip()
    return text or None


class CursorProfileReader:
    """Live profile reads through a DB-API cursor factory."""

    def __init__(self, connect) -> None:
        self._reader = SqlProfileReader(
            connect,
            quote=quote_mysql,
            paramstyle="format",
            columns_sql=(
                "SELECT column_name, data_type FROM information_schema.columns "
                "WHERE table_schema = {ph} AND table_name = {ph} "
                "ORDER BY ordinal_position"
            ),
            columns_params=lambda database, schema, table: (schema, table),
            sample_template="SELECT * FROM {ident} LIMIT {limit}",
            ident_style="two",
            stat_row=ProfileStatRow,
            sample_row=SampleRow,
            dialect="mysql",
            table_stats_sql=MYSQL_TABLE_STATS_SQL,
            table_stats_params=lambda database, schema, table: (schema, table),
        )

    def profile_table(
        self,
        schema: str,
        table: str,
        *,
        metric_params: MetricParamsByColumn | None = None,
        sample_config: StaticSampleConfig | None = None,
        options: ProfileOptions | None = None,
    ) -> Sequence[ProfileStatRow]:
        return self._reader.profile(
            None,
            schema,
            table,
            metric_params=metric_params,
            sample_config=sample_config,
            options=options,
        )

    def sample_table(self, schema: str, table: str, *, limit: int = 50) -> Sequence[SampleRow]:
        return self._reader.sample(None, schema, table, limit=limit)
