# Copyright 2026 SmartMetadata authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0

"""Shared Databricks / Unity Catalog connection, catalog reader, and auth helpers.

Clean-room implementation aligned to Apache OpenMetadata connection schemas
(hostPort + authType PAT|OAuth|AzureAD; httpPath required for Databricks).
Uses official OSS clients: databricks-sql-connector / databricks-sdk.
"""

from __future__ import annotations

import logging
import re
from collections.abc import Mapping, Sequence
from dataclasses import dataclass
from typing import Any, Protocol

from smartmetadata_ingestion.connectors.constraints import nullable_flag
from smartmetadata_ingestion.connectors.ddl import quote_backtick_ident
from smartmetadata_ingestion.connectors.profile_sql import (
    MetricParamsByColumn,
    ProfileOptions,
    SqlProfileReader,
)
from smartmetadata_ingestion.connectors.tags import (
    TagCollector,
    TagMappingConfig,
    map_databricks_tag,
)
from smartmetadata_ingestion.data_quality.sampling import StaticSampleConfig
from smartmetadata_ingestion.errors import WorkflowError
from smartmetadata_ingestion.fqn import build_fqn, quote_name

logger = logging.getLogger(__name__)

_SYSTEM_CATALOGS = frozenset({"system", "samples"})
_SYSTEM_SCHEMAS = frozenset({"information_schema"})
_UNSAFE_IDENT = re.compile(r"[`\\;\n\r\x00]")

AUTH_PAT = "personalAccessToken"
AUTH_OAUTH = "databricksOAuth"
AUTH_AZURE = "azureADSetup"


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
class ViewRow:
    database_name: str
    schema_name: str
    name: str
    definition: str


@dataclass(frozen=True, slots=True)
class TagRow:
    """One ``information_schema`` tag row (pin databricks/queries.py:69-92
    and unitycatalog/queries.py:17-31).

    ``schema_name`` is set for schema/table/column tags, ``table_name``
    for table/column tags and ``column_name`` only for column tags.
    """

    catalog_name: str
    tag_name: str
    tag_value: str | None
    schema_name: str | None = None
    table_name: str | None = None
    column_name: str | None = None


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

    def list_views(self, database: str) -> Sequence[ViewRow]: ...

    def list_changed_tables(
        self, catalog: str, start_timestamp_ms: int
    ) -> Sequence[tuple[Any, ...]]: ...

    def list_deleted_tables(
        self, catalog: str, start_timestamp_ms: int
    ) -> Sequence[tuple[Any, ...]]: ...

    def list_catalog_tags(self, database: str) -> Sequence[TagRow]: ...

    def list_schema_tags(self, database: str) -> Sequence[TagRow]: ...

    def list_table_tags(self, database: str, schema: str) -> Sequence[TagRow]: ...

    def list_column_tags(self, database: str, schema: str) -> Sequence[TagRow]: ...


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
        views: Sequence[ViewRow] = (),
        ddls: Mapping[tuple[str, str, str], str] | None = None,
        changed_tables: Mapping[str, Sequence[tuple[Any, ...]]] | None = None,
        deleted_tables: Mapping[str, Sequence[tuple[Any, ...]]] | None = None,
        catalog_tags: Sequence[TagRow] = (),
        schema_tags: Sequence[TagRow] = (),
        table_tags: Sequence[TagRow] = (),
        column_tags: Sequence[TagRow] = (),
    ) -> None:
        self._databases = list(databases)
        self._schemas = list(schemas)
        self._tables = list(tables)
        self._columns = list(columns)
        self._views = list(views)
        self._ddls = dict(ddls or {})
        self._changed_tables = dict(changed_tables or {})
        self._deleted_tables = dict(deleted_tables or {})
        self._catalog_tags = list(catalog_tags)
        self._schema_tags = list(schema_tags)
        self._table_tags = list(table_tags)
        self._column_tags = list(column_tags)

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

    def list_views(self, database: str) -> Sequence[ViewRow]:
        return [row for row in self._views if row.database_name == database]

    def list_changed_tables(
        self, catalog: str, start_timestamp_ms: int
    ) -> Sequence[tuple[Any, ...]]:
        return list(self._changed_tables.get(catalog, ()))

    def list_deleted_tables(
        self, catalog: str, start_timestamp_ms: int
    ) -> Sequence[tuple[Any, ...]]:
        return list(self._deleted_tables.get(catalog, ()))

    def list_catalog_tags(self, database: str) -> Sequence[TagRow]:
        return [row for row in self._catalog_tags if row.catalog_name == database]

    def list_schema_tags(self, database: str) -> Sequence[TagRow]:
        return [row for row in self._schema_tags if row.catalog_name == database]

    def list_table_tags(self, database: str, schema: str) -> Sequence[TagRow]:
        return [
            row
            for row in self._table_tags
            if row.catalog_name == database and row.schema_name == schema
        ]

    def list_column_tags(self, database: str, schema: str) -> Sequence[TagRow]:
        return [
            row
            for row in self._column_tags
            if row.catalog_name == database and row.schema_name == schema
        ]

    def get_table_ddl(self, database: str, schema: str, table: str) -> str | None:
        return self._ddls.get((database, schema, table))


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


def quote_ident(name: str) -> str:
    if not name or _UNSAFE_IDENT.search(name):
        raise WorkflowError(f"unsafe Databricks identifier {name!r}")
    return "`" + name.replace("`", "``") + "`"


def server_hostname(host_port: str) -> str:
    text = (host_port or "").strip()
    if not text:
        raise WorkflowError("source.connection.hostPort is required")
    for prefix in ("https://", "http://"):
        if text.lower().startswith(prefix):
            text = text[len(prefix) :]
    return text.split("/")[0].strip()


def classify_auth(auth: dict[str, Any] | None) -> str:
    if not isinstance(auth, dict) or not auth:
        raise WorkflowError("source.connection.authType is required")
    if auth.get("token"):
        return AUTH_PAT
    if auth.get("clientId") and auth.get("clientSecret"):
        return AUTH_OAUTH
    if auth.get("azureClientId") and auth.get("azureClientSecret") and auth.get("azureTenantId"):
        return AUTH_AZURE
    raise WorkflowError(
        "authType must be Personal Access Token (token), "
        "Databricks OAuth (clientId+clientSecret), "
        "or Azure AD (azureClientId+azureClientSecret+azureTenantId)"
    )


def run_connection_test(connection: dict[str, Any], *, require_http_path: bool) -> list[str]:
    """Validate required connection fields. Returns list of step labels that passed."""

    steps: list[str] = []
    if not connection.get("hostPort"):
        raise WorkflowError("hostPort is required")
    steps.append("CheckHostPort")
    server_hostname(str(connection["hostPort"]))
    steps.append("ResolveHostname")
    if require_http_path and not connection.get("httpPath"):
        raise WorkflowError("httpPath is required for Databricks")
    if connection.get("httpPath") is not None or require_http_path:
        steps.append("CheckHttpPath")
    classify_auth(connection.get("authType") if isinstance(connection.get("authType"), dict) else None)
    steps.append("CheckAuthType")
    return steps


def build_service_connection_config(
    *,
    service_type: str,
    raw: dict[str, Any],
) -> dict[str, Any] | None:
    if not raw:
        return None
    config: dict[str, Any] = {"type": service_type}
    for key in (
        "hostPort",
        "httpPath",
        "catalog",
        "databaseSchema",
        "queryHistoryTable",
        "connectionTimeout",
        "includeMetricViews",
        "scheme",
    ):
        if raw.get(key) is not None and raw.get(key) != "":
            config[key] = raw[key]
    # Always carried whole: pin sends the full connection on every service
    # upsert, and the server's PUT unmask restores only secrets present in
    # the incoming config — redacting the token strips the stored secret (§8.3).
    auth = raw.get("authType")
    if isinstance(auth, dict) and auth:
        config["authType"] = dict(auth)
    return {"config": config}


def databricks_connect(connection: dict[str, Any]):
    """Return a zero-arg connect() using databricks-sql-connector."""

    host_port = connection.get("hostPort")
    http_path = connection.get("httpPath")
    if not host_port:
        raise WorkflowError("databricks source.connection.hostPort is required")
    if not http_path:
        raise WorkflowError("databricks/unitycatalog live reads need connection.httpPath")
    auth = connection.get("authType")
    if not isinstance(auth, dict):
        raise WorkflowError("databricks source.connection.authType is required")
    kind = classify_auth(auth)
    try:
        from databricks import sql
    except ImportError as exc:
        raise WorkflowError(
            "databricks live reads need the optional extra: "
            "pip install 'smartmetadata-ingestion[databricks]'"
        ) from exc

    hostname = server_hostname(str(host_port))
    timeout = connection.get("connectionTimeout") or 120
    catalog = connection.get("catalog")
    schema = connection.get("databaseSchema")

    def connect():
        kwargs: dict[str, Any] = {
            "server_hostname": hostname,
            "http_path": http_path,
            "_socket_timeout": int(timeout),
        }
        if catalog:
            kwargs["catalog"] = catalog
        if schema:
            kwargs["schema"] = schema
        if kind == AUTH_PAT:
            kwargs["access_token"] = auth["token"]
        elif kind == AUTH_OAUTH:
            kwargs.update(_oauth_kwargs(hostname, auth))
        else:
            kwargs.update(_azure_ad_kwargs(auth))
        return sql.connect(**kwargs)

    return connect


def _oauth_kwargs(hostname: str, auth: dict[str, Any]) -> dict[str, Any]:
    try:
        from databricks.sdk.core import Config, oauth_service_principal
    except ImportError as exc:
        raise WorkflowError(
            "Databricks OAuth needs databricks-sdk: "
            "pip install 'smartmetadata-ingestion[databricks]'"
        ) from exc

    def credential_provider():
        config = Config(
            host=f"https://{hostname}",
            client_id=auth["clientId"],
            client_secret=auth["clientSecret"],
        )
        return oauth_service_principal(config)

    return {"credentials_provider": credential_provider}


def _azure_ad_kwargs(auth: dict[str, Any]) -> dict[str, Any]:
    # databricks-sql-connector accepts azure_* kwargs for AAD SP auth.
    return {
        "auth_type": "azure-service-principal",
        "azure_client_id": auth["azureClientId"],
        "azure_client_secret": auth["azureClientSecret"],
        "azure_tenant_id": auth["azureTenantId"],
    }


class CursorCatalogReader:
    """Reads Unity Catalog / Databricks INFORMATION_SCHEMA through a DB-API connect factory."""

    def __init__(self, connect) -> None:
        self._connect = connect

    def list_databases(self) -> Sequence[DatabaseRow]:
        rows = self._fetch(
            "SELECT catalog_name FROM system.information_schema.catalogs "
            "ORDER BY catalog_name"
        )
        return [DatabaseRow(name=row[0]) for row in rows]

    def list_schemas(self, database: str) -> Sequence[SchemaRow]:
        rows = self._fetch(
            "SELECT catalog_name, schema_name FROM system.information_schema.schemata "
            "WHERE catalog_name = ? ORDER BY schema_name",
            (database,),
        )
        return [SchemaRow(database_name=row[0], name=row[1]) for row in rows]

    def list_tables(self, database: str, schema: str) -> Sequence[TableRow]:
        rows = self._fetch(
            """
            SELECT table_catalog, table_schema, table_name, table_type, comment
            FROM system.information_schema.tables
            WHERE table_catalog = ? AND table_schema = ?
            ORDER BY table_name
            """,
            (database, schema),
        )
        return [
            TableRow(
                database_name=row[0],
                schema_name=row[1],
                name=row[2],
                table_type=row[3] or "BASE TABLE",
                comment=_blank_to_none(row[4]),
            )
            for row in rows
        ]

    def list_columns(self, database: str, schema: str, table: str) -> Sequence[ColumnRow]:
        rows = self._fetch(
            """
            SELECT table_catalog, table_schema, table_name, column_name, full_data_type,
                   ordinal_position, character_maximum_length, comment, is_nullable
            FROM system.information_schema.columns
            WHERE table_catalog = ? AND table_schema = ? AND table_name = ?
            ORDER BY ordinal_position
            """,
            (database, schema, table),
        )
        return [
            ColumnRow(
                database_name=row[0],
                schema_name=row[1],
                table_name=row[2],
                name=row[3],
                data_type=row[4] or "STRING",
                ordinal_position=int(row[5]),
                char_length=row[6],
                comment=_blank_to_none(row[7]),
                is_nullable=nullable_flag(row[8]),
            )
            for row in rows
        ]

    def list_views(self, database: str) -> Sequence[ViewRow]:
        rows = self._fetch(
            """
            SELECT table_catalog, table_schema, table_name, view_definition
            FROM system.information_schema.views
            WHERE table_catalog = ?
            ORDER BY table_schema, table_name
            """,
            (database,),
        )
        return [
            ViewRow(
                database_name=row[0],
                schema_name=row[1],
                name=row[2],
                definition=row[3] or "",
            )
            for row in rows
        ]

    def list_catalog_tags(self, database: str) -> Sequence[TagRow]:
        # Pin DATABRICKS_GET_CATALOGS_TAGS / UNITY_CATALOG_GET_CATALOGS_TAGS:
        # explicit columns instead of pin's SELECT *.
        ident = quote_backtick_ident(database)
        rows = self._fetch(
            f"SELECT catalog_name, tag_name, tag_value "
            f"FROM {ident}.information_schema.catalog_tags"
        )
        return [
            TagRow(catalog_name=row[0], tag_name=row[1], tag_value=row[2])
            for row in rows
        ]

    def list_schema_tags(self, database: str) -> Sequence[TagRow]:
        # Pin DATABRICKS_GET_SCHEMA_TAGS / UNITY_CATALOG_GET_ALL_SCHEMA_TAGS:
        # the whole catalog; the caller keeps its own schema's rows.
        ident = quote_backtick_ident(database)
        rows = self._fetch(
            f"SELECT catalog_name, schema_name, tag_name, tag_value "
            f"FROM {ident}.information_schema.schema_tags"
        )
        return [
            TagRow(
                catalog_name=row[0],
                tag_name=row[2],
                tag_value=row[3],
                schema_name=row[1],
            )
            for row in rows
        ]

    def list_table_tags(self, database: str, schema: str) -> Sequence[TagRow]:
        # Pin UNITY_CATALOG_GET_ALL_TABLE_TAGS filters by schema; pin
        # DATABRICKS_GET_TABLE_TAGS fetches the whole catalog and filters
        # in Python — same rows, bound here with a ? parameter.
        ident = quote_backtick_ident(database)
        rows = self._fetch(
            f"SELECT catalog_name, schema_name, table_name, tag_name, tag_value "
            f"FROM {ident}.information_schema.table_tags WHERE schema_name = ?",
            (schema,),
        )
        return [
            TagRow(
                catalog_name=row[0],
                tag_name=row[3],
                tag_value=row[4],
                schema_name=row[1],
                table_name=row[2],
            )
            for row in rows
        ]

    def list_column_tags(self, database: str, schema: str) -> Sequence[TagRow]:
        # Pin UNITY_CATALOG_GET_ALL_TABLE_COLUMNS_TAGS, same note as
        # list_table_tags.
        ident = quote_backtick_ident(database)
        rows = self._fetch(
            f"SELECT catalog_name, schema_name, table_name, column_name, "
            f"tag_name, tag_value "
            f"FROM {ident}.information_schema.column_tags WHERE schema_name = ?",
            (schema,),
        )
        return [
            TagRow(
                catalog_name=row[0],
                tag_name=row[4],
                tag_value=row[5],
                schema_name=row[1],
                table_name=row[2],
                column_name=row[3],
            )
            for row in rows
        ]

    def get_table_ddl(self, database: str, schema: str, table: str) -> str | None:
        ident = ".".join(
            quote_backtick_ident(part) for part in (database, schema, table)
        )
        rows = self._fetch(f"SHOW CREATE TABLE {ident}")
        if not rows:
            return None
        return rows[0][0]

    def list_changed_tables(
        self, catalog: str, start_timestamp_ms: int
    ) -> Sequence[tuple[Any, ...]]:
        """Tables changed since ``start_timestamp_ms`` (official
        ``UNITY_CATALOG_GET_CHANGED_TABLES``): ``information_schema``
        rows as ``(table_schema, table_name)``.

        The catalog name and timestamp are interpolated, not bound —
        Databricks SQL uses ``?`` params and these queries need the
        name inline. Callers validate the catalog against an
        allowlist first (``UnityCatalogIncrementalTableProcessor``);
        the timestamp is an integer.
        """
        from smartmetadata_ingestion.connectors.unitycatalog_incremental import (
            UNITY_CATALOG_GET_CHANGED_TABLES,
        )

        return self._fetch(
            UNITY_CATALOG_GET_CHANGED_TABLES.format(
                catalog=catalog, start_timestamp=start_timestamp_ms
            )
        )

    def list_deleted_tables(
        self, catalog: str, start_timestamp_ms: int
    ) -> Sequence[tuple[Any, ...]]:
        """Tables deleted since ``start_timestamp_ms`` (official
        ``UNITY_CATALOG_GET_DELETED_TABLES``): ``system.access.audit``
        rows as ``(catalog.schema.table,)``. Same interpolation note
        as ``list_changed_tables``."""
        from smartmetadata_ingestion.connectors.unitycatalog_incremental import (
            UNITY_CATALOG_GET_DELETED_TABLES,
        )

        return self._fetch(
            UNITY_CATALOG_GET_DELETED_TABLES.format(
                catalog=catalog, start_timestamp=start_timestamp_ms
            )
        )

    def _fetch(self, sql: str, params: tuple[Any, ...] = ()) -> list[tuple[Any, ...]]:
        with self._connect() as connection:
            cursor = connection.cursor()
            try:
                cursor.execute(sql, params)
                return list(cursor.fetchall())
            finally:
                cursor.close()


def collect_catalog_tags(
    reader: CatalogReader,
    *,
    service_name: str,
    database_name: str,
    schemas: Sequence[SchemaRow],
    mapping: TagMappingConfig,
    include_tags: bool,
) -> TagCollector | None:
    """Native tags of one catalog, or None when the includeTags gate
    is off.

    Shared by the Databricks and Unity Catalog sources (pin
    ``databricks/metadata.py`` / ``unitycatalog/metadata.py``
    ``yield_tag``): catalog, schema, table and column tags from the
    ``information_schema`` tag tables, mapped with pin's
    ``map_databricks_tag`` (valued tag: classification=name /
    tag=value; valueless tag: shared valueless classification).
    Definitions are registered before the entities they label.
    """
    if not include_tags:
        return None
    try:
        collector = TagCollector()
        database_fqn = build_fqn(service_name, database_name)
        for row in reader.list_catalog_tags(database_name):
            collector.define(
                map_databricks_tag(row.tag_name, row.tag_value, mapping),
                entity_fqn=database_fqn,
            )
        schema_tags = reader.list_schema_tags(database_name)
        for schema in schemas:
            schema_fqn = build_fqn(service_name, database_name, schema.name)
            for row in schema_tags:
                if row.schema_name != schema.name:
                    continue
                collector.define(
                    map_databricks_tag(row.tag_name, row.tag_value, mapping),
                    entity_fqn=schema_fqn,
                )
            for row in reader.list_table_tags(database_name, schema.name):
                if not row.table_name:
                    continue
                collector.define(
                    map_databricks_tag(row.tag_name, row.tag_value, mapping),
                    entity_fqn=f"{schema_fqn}.{quote_name(row.table_name)}",
                )
            for row in reader.list_column_tags(database_name, schema.name):
                if not row.table_name or not row.column_name:
                    continue
                collector.define(
                    map_databricks_tag(row.tag_name, row.tag_value, mapping),
                    entity_fqn=(
                        f"{schema_fqn}.{quote_name(row.table_name)}"
                        f".{quote_name(row.column_name)}"
                    ),
                )
    except Exception as exc:
        # Pin yield_tag tolerates a tag-fetch failure (logs and
        # continues without tags); a missing information_schema tag
        # table must not abort the whole scan.
        logger.warning(
            "skipping tags for catalog %s: %s", database_name, exc
        )
        return None
    return collector


class CursorProfileReader:
    """Live profile reads through a DB-API cursor factory."""

    def __init__(self, connect) -> None:
        self._reader = SqlProfileReader(
            connect,
            quote=quote_ident,
            paramstyle="qmark",
            columns_sql=(
                "SELECT column_name, full_data_type FROM system.information_schema.columns "
                "WHERE table_catalog = {ph} AND table_schema = {ph} AND table_name = {ph} "
                "ORDER BY ordinal_position"
            ),
            columns_params=lambda database, schema, table: (database, schema, table),
            sample_template="SELECT * FROM {ident} LIMIT {limit}",
            ident_style="three",
            stat_row=ProfileStatRow,
            sample_row=SampleRow,
            dialect="databricks",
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


def _split_fqn(value: Any) -> tuple[str, str, str] | None:
    if value is None:
        return None
    parts = [part for part in str(value).split(".") if part]
    if len(parts) < 3:
        return None
    return parts[0], parts[1], parts[2]


def _blank_to_none(value: Any) -> str | None:
    if value is None:
        return None
    text = str(value).strip()
    return text or None


def system_catalogs() -> frozenset[str]:
    return _SYSTEM_CATALOGS


def system_schemas() -> frozenset[str]:
    return _SYSTEM_SCHEMAS
