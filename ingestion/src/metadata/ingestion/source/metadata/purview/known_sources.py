#  Copyright 2026 Collate
#  Licensed under the Collate Community License, Version 1.0 (the "License");
#  you may not use this file except in compliance with the License.
#  You may obtain a copy of the License at
#  https://github.com/open-metadata/OpenMetadata/blob/main/ingestion/LICENSE
#  Unless required by applicable law or agreed to in writing, software
#  distributed under the License is distributed on an "AS IS" BASIS,
#  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
#  See the License for the specific language governing permissions and
#  limitations under the License.
"""Purview asset types whose qualified names the connector reads without an asset mapping.

Each pattern follows the qualifiedNamePattern Purview publishes in the type's own definition
(`options.purviewEntityExtDef` in the Data Map typedefs). Azure SQL and Redshift were also checked
against a live scan. Where Purview publishes only the view pattern (Managed Instance, dedicated
pools, Synapse and on-premises SQL Server tables), the table uses the same path. A wrong pattern
cannot write to the wrong asset: the name must match in full and the asset it points to must
already exist, otherwise the asset is reported and skipped.

The `server` group names the source the way Purview does, and `service_servers` reads the same
value from an OpenMetadata service's connection. Sources whose Purview names carry nothing a
connection holds (a BigQuery project, Power BI) fit any service of their type, unless a target
service pins them with its Purview server. A Databricks metastore id matches only a service pinned
to it, since two metastores share catalog.schema.table names.
"""

import re
from dataclasses import dataclass
from typing import Any, cast

from metadata.generated.schema.entity.data.container import Container
from metadata.generated.schema.entity.data.dashboard import Dashboard
from metadata.generated.schema.entity.data.dashboardDataModel import DashboardDataModel
from metadata.generated.schema.entity.data.pipeline import Pipeline
from metadata.generated.schema.entity.data.table import Table
from metadata.utils import fqn

DEFAULT_DATABASE = "default"

SERVICE_CATEGORIES: dict[type, str] = {
    Table: "databaseServices",
    Dashboard: "dashboardServices",
    DashboardDataModel: "dashboardServices",
    Pipeline: "pipelineServices",
    Container: "storageServices",
}


@dataclass(frozen=True)
class KnownSource:
    pattern: re.Pattern[str]
    service_types: frozenset[str]
    entity: type = Table

    @property
    def service_category(self) -> str:
        return SERVICE_CATEGORIES[self.entity]


_SEG = r"[^/]+"
_OBJ = r"[^/#]+"
_HASH_COLUMN = r"#(?P<column>.+)"
_LABELLED_COLUMN = r"/columns/(?P<column>[^/]+)"
_SLASH_COLUMN = r"/(?P<column>[^/]+)"


def _family(service_types: set[str], prefix: str, path: str, column: str, column_names: tuple[str, str]) -> dict:
    """Table, view and column entries of one source. `path` holds `{kind}` where the object kind
    (tables or views) is spelled out; `column_names` are the table and view column type suffixes."""
    table_column, view_column = column_names
    kinds = {
        f"{prefix}_table": ("tables", None),
        f"{prefix}_view": ("views", None),
        f"{prefix}_{table_column}": ("tables", column),
        f"{prefix}_{view_column}": ("views", column),
    }
    return {
        purview_type: KnownSource(
            re.compile(path.replace("{kind}", kind) + (column_suffix or "")), frozenset(service_types)
        )
        for purview_type, (kind, column_suffix) in kinds.items()
    }


_MSSQL = {"Mssql", "AzureSQL", "Synapse"}
_MSSQL_PATH = rf"mssql://(?P<server>{_SEG})/(?P<database>{_SEG})/(?P<schema>{_SEG})/(?P<table>{_OBJ})"
_ON_PREMISES = rf"mssql://(?P<server>{_SEG})/{_SEG}/(?P<database>{_SEG})/(?P<schema>{_SEG})/(?P<table>{_OBJ})"
_SQL_COLUMNS = ("column", "view_column")
_COLUMNS = ("table_column", "view_column")


def _labelled(scheme: str, server: str, database: str = "databases") -> str:
    return rf"{scheme}://{server}/{database}/(?P<database>{_SEG})/schemas/(?P<schema>{_SEG})/{{kind}}/(?P<table>{_SEG})"


KNOWN_SOURCES: dict[str, KnownSource] = {
    # SQL Server family
    **_family(_MSSQL, "azure_sql", _MSSQL_PATH, _HASH_COLUMN, _SQL_COLUMNS),
    **_family(_MSSQL, "azure_sql_mi", _MSSQL_PATH, _HASH_COLUMN, _SQL_COLUMNS),
    **_family(_MSSQL, "azure_sql_dw", _MSSQL_PATH, _HASH_COLUMN, _SQL_COLUMNS),
    **_family(_MSSQL, "azure_synapse_dedicated_sql", _MSSQL_PATH, _HASH_COLUMN, _SQL_COLUMNS),
    **_family(_MSSQL, "azure_synapse_serverless_sql", _MSSQL_PATH, _HASH_COLUMN, _SQL_COLUMNS),
    **_family(_MSSQL, "mssql", _ON_PREMISES, _HASH_COLUMN, _SQL_COLUMNS),
    # Labelled paths: .../databases/{db}/schemas/{schema}/tables|views/{name}[/columns/{column}]
    **_family({"Redshift"}, "aws_redshift", _labelled("redshift", rf"(?P<server>{_SEG})"), _LABELLED_COLUMN, _COLUMNS),
    **_family({"Snowflake"}, "snowflake", _labelled("snowflake", rf"(?P<server>{_SEG})"), _LABELLED_COLUMN, _COLUMNS),
    **_family({"SapHana"}, "sap_hana", _labelled("sap_hana", rf"(?P<server>{_SEG})"), _LABELLED_COLUMN, _COLUMNS),
    **_family(
        {"Databricks", "UnityCatalog"},
        "databricks",
        _labelled("databricks", rf"(?P<server>{_SEG})", database="catalogs"),
        _LABELLED_COLUMN,
        _COLUMNS,
    ),
    # PostgreSQL: Azure and RDS name the server directly, self-hosted servers are labelled
    **_family(
        {"Postgres"},
        "azure_postgresql",
        rf"postgresql://(?P<server>{_SEG})/(?P<database>{_SEG})/(?P<schema>{_SEG})/(?P<table>{_OBJ})",
        _HASH_COLUMN,
        _COLUMNS,
    ),
    **_family(
        {"Postgres"},
        "aws_rds_postgresql",
        rf"postgresql://(?P<server>{_SEG})/(?P<database>{_SEG})/(?P<schema>{_SEG})/(?P<table>{_OBJ})",
        _HASH_COLUMN,
        _COLUMNS,
    ),
    **_family(
        {"Postgres"},
        "postgresql",
        _labelled("postgresql", rf"servers/(?P<server>{_SEG})", database="dbs"),
        _LABELLED_COLUMN,
        _COLUMNS,
    ),
    # MySQL has no schema level: its databases are OpenMetadata schemas under the service's database
    **_family(
        {"Mysql", "MariaDB"},
        "azure_mysql",
        rf"mysql://(?P<server>{_SEG})/(?P<schema>{_SEG})/(?P<table>{_OBJ})",
        _HASH_COLUMN,
        _COLUMNS,
    ),
    **_family(
        {"Mysql", "MariaDB"},
        "aws_rds_mysql",
        rf"mysql://(?P<server>{_SEG})/(?P<schema>{_SEG})/(?P<table>{_OBJ})",
        _HASH_COLUMN,
        _COLUMNS,
    ),
    **_family(
        {"Mysql", "MariaDB"},
        "mysql",
        rf"mysql://servers/(?P<server>{_SEG})/dbs/(?P<schema>{_SEG})/{{kind}}/(?P<table>{_SEG})",
        _LABELLED_COLUMN,
        _COLUMNS,
    ),
    # Oracle has no database level either; a BigQuery project is the OpenMetadata database
    **_family(
        {"Oracle"},
        "oracle",
        rf"oracle://(?P<server>{_SEG})/(?P<schema>{_SEG})/(?P<table>{_SEG})",
        _SLASH_COLUMN,
        _COLUMNS,
    ),
    **_family(
        {"BigQuery"},
        "bigquery",
        rf"bigquery://(?P<database>{_SEG})/(?P<schema>{_SEG})/(?P<table>{_SEG})",
        _SLASH_COLUMN,
        _COLUMNS,
    ),
    # Power BI reports and dashboards are OpenMetadata dashboards, datasets are data models
    "powerbi_report": KnownSource(
        re.compile(rf"https://app\.powerbi\.com/groups/{_SEG}/reports/(?P<dashboard>{_SEG})"),
        frozenset({"PowerBI"}),
        Dashboard,
    ),
    "powerbi_dashboard": KnownSource(
        re.compile(rf"https://app\.powerbi\.com/groups/{_SEG}/dashboards/(?P<dashboard>{_SEG})"),
        frozenset({"PowerBI"}),
        Dashboard,
    ),
    "powerbi_dataset": KnownSource(
        re.compile(rf"https://app\.powerbi\.com/groups/{_SEG}/datasets/(?P<data_model>{_SEG})"),
        frozenset({"PowerBI"}),
        DashboardDataModel,
    ),
    "adf_pipeline": KnownSource(
        re.compile(
            rf"/subscriptions/{_SEG}/resourceGroups/{_SEG}/providers/Microsoft\.DataFactory"
            rf"/factories/(?P<server>{_SEG})/pipelines/(?P<pipeline>{_SEG})",
            re.IGNORECASE,
        ),
        frozenset({"DataFactory"}),
        Pipeline,
    ),
    # A Data Lake file system or blob container is a root OpenMetadata container of its account
    "azure_datalake_gen2_filesystem": KnownSource(
        re.compile(r"https://(?P<server>[^/.]+)\.dfs\.core\.[^/]+/(?P<container>[^/]+)/?"),
        frozenset({"ADLS"}),
        Container,
    ),
    "azure_blob_container": KnownSource(
        re.compile(r"https://(?P<server>[^/.]+)\.blob\.core\.[^/]+/(?P<container>[^/]+)/?"),
        frozenset({"ADLS"}),
        Container,
    ),
}

# Service types whose Purview names carry nothing their connections hold
ANY_SERVER_TYPES = frozenset({"BigQuery", "PowerBI"})

# Purview names a Databricks asset by its metastore id, which no connection holds, and two metastores
# share catalog.schema.table names: such a service matches only once pinned to its metastore.
PINNED_ONLY_TYPES = frozenset({"Databricks", "UnityCatalog"})

_SCHEME = re.compile(r"^[a-z][a-z0-9+.-]*://")


def normalize_server(value: str) -> str:
    """The bare host of a server, host:port, URL or Purview qualified name, compared case-insensitively.

    A SQL Server named instance (host\\instance) compares as its host, a private endpoint as the public name.
    """
    server = _SCHEME.sub("", value.strip().casefold())
    server = re.split(r"[/#?\\]", server, maxsplit=1)[0].rsplit("@", 1)[-1]
    host, _, port = server.rpartition(":")
    server = (host if host and port.isdigit() else server).rstrip(".")
    return server.replace(".privatelink.", ".")


def service_servers(service_type: str | None, config: dict[str, Any]) -> frozenset[str] | None:
    """How a service's connection names its source, comparable to a Purview server; None fits any."""
    if service_type in ANY_SERVER_TYPES:
        return None
    if service_type in PINNED_ONLY_TYPES:
        return frozenset()
    if service_type == "Snowflake":
        account = config.get("account")
        values = [account, f"{account}.snowflakecomputing.com"] if account else []
    elif service_type == "DataFactory":
        values = [config.get("factory_name")]
    elif service_type == "ADLS":
        values = [(config.get("credentials") or {}).get("accountName")]
    elif service_type == "SapHana":
        values = [(config.get("connection") or {}).get("hostPort")]
    else:
        values = [config.get("hostPort")]
    return frozenset(normalize_server(value) for value in values if isinstance(value, str) and value)


def service_database(config: dict[str, Any]) -> str:
    """The OpenMetadata database of a source whose Purview names have no database level."""
    return config.get("databaseName") or config.get("database") or DEFAULT_DATABASE


def target_fqn(known: KnownSource, service: str, names: dict[str, str | None], database: str) -> str:
    """The fully qualified name of the OpenMetadata asset a known Purview name points to."""
    return cast("str", _build_fqn(known, service, names, database))


def _build_fqn(known: KnownSource, service: str, names: dict[str, Any], database: str) -> str | None:
    if known.entity is Dashboard:
        return fqn.build(None, Dashboard, service_name=service, dashboard_name=names["dashboard"])
    if known.entity is DashboardDataModel:
        return fqn.build(None, DashboardDataModel, service_name=service, data_model_name=names["data_model"])
    if known.entity is Pipeline:
        return fqn.build(None, Pipeline, service_name=service, pipeline_name=names["pipeline"])
    if known.entity is Container:
        return fqn.build(None, Container, service_name=service, container_name=names["container"], skip_es_search=True)
    return fqn.build(
        None,
        Table,
        service_name=service,
        database_name=names.get("database") or database,
        schema_name=names["schema"],
        table_name=names["table"],
        skip_es_search=True,
    )
