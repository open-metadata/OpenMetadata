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

from types import SimpleNamespace
from unittest.mock import MagicMock
from urllib.parse import unquote

import pytest

from metadata.generated.schema.entity.data.container import Container
from metadata.generated.schema.entity.data.dashboard import Dashboard
from metadata.generated.schema.entity.data.dashboardDataModel import DashboardDataModel
from metadata.generated.schema.entity.data.pipeline import Pipeline
from metadata.generated.schema.entity.data.table import Column, ColumnName, Table
from metadata.generated.schema.entity.services.connections.metadata.purviewConnection import (
    AssetMapping,
    TargetService,
)
from metadata.ingestion.ometa.client import APIError
from metadata.ingestion.source.metadata.purview.asset_mapper import AssetMappingError, AssetMatch, AssetMatcher


def mapping(**overrides) -> AssetMapping:
    values = {
        "purviewType": "azure_sql_table",
        "targetEntity": "Table",
        "serviceName": "sql",
        "qualifiedNamePattern": r"mssql://[^/]+/(?P<database>[^/]+)/(?P<schema>[^/]+)/(?P<table>[^/]+)",
        "targetFqnTemplate": "{service}.{database}.{schema}.{table}",
    }
    return AssetMapping(**{**values, **overrides})


def test_mapping_uses_qualified_name_only_to_find_existing_asset():
    metadata = MagicMock()
    metadata.get_by_name.return_value = object()
    matcher = AssetMatcher(metadata, [mapping()])

    match = matcher.match("Azure_SQL_Table", "mssql://host/db/dbo/orders", "purview-guid")
    resolved = matcher.lookup(match)

    assert resolved.fqn == "sql.db.dbo.orders"
    assert resolved.entity_type is Table
    metadata.get_by_name.assert_called_once_with(
        entity=Table,
        fqn="sql.db.dbo.orders",
        fields=["description", "owners", "tags", "extension", "entityStatus"],
    )


def test_missing_target_and_ambiguous_rules_fail_without_creation():
    metadata = MagicMock()
    matcher = AssetMatcher(metadata, [mapping(), mapping()])
    with pytest.raises(AssetMappingError, match="Multiple"):
        matcher.match("azure_sql_table", "mssql://host/db/dbo/orders", "guid")

    unmatched = AssetMatcher(metadata, [mapping()])
    with pytest.raises(AssetMappingError, match="No asset mapping"):
        unmatched.match("azure_sql_table", "not-a-match", "guid")
    metadata.create.assert_not_called()
    metadata.create_or_update.assert_not_called()


def test_invalid_column_rule_fails_during_initialization():
    with pytest.raises(ValueError, match="only for Table"):
        AssetMatcher(
            MagicMock(),
            [mapping(targetEntity="Database", columnNameGroup="column")],
        )
    with pytest.raises(ValueError, match="not present"):
        AssetMatcher(MagicMock(), [mapping(columnNameGroup="column")])


def test_duplicate_nested_column_names_fail_lookup():
    metadata = MagicMock()
    metadata.get_by_name.return_value = Table.model_construct(
        columns=[
            Column.model_construct(name=ColumnName("id"), dataType="INT"),
            Column.model_construct(name=ColumnName("id"), dataType="INT"),
        ]
    )
    matcher = AssetMatcher(metadata, [mapping(columnNameGroup="table")])
    match = AssetMatch(Table, "sql.db.dbo.orders", "id")

    with pytest.raises(AssetMappingError, match="ambiguous"):
        matcher.lookup(match)


def test_a_bad_pattern_or_template_is_rejected_at_configuration():
    with pytest.raises(ValueError, match="Invalid Purview qualifiedNamePattern"):
        AssetMatcher(MagicMock(), [mapping(qualifiedNamePattern="mssql://(?P<db>")])
    with pytest.raises(ValueError, match="Unknown target FQN template fields"):
        AssetMatcher(MagicMock(), [mapping(targetFqnTemplate="{service}.{catalog}.{table}")])


@pytest.mark.parametrize("qualified_name", [None, ""])
def test_an_asset_without_a_qualified_name_matches_nothing(qualified_name):
    with pytest.raises(AssetMappingError, match="No asset mapping"):
        AssetMatcher(MagicMock(), [mapping()]).match("azure_sql_table", qualified_name, "guid")


def test_the_pattern_must_match_the_whole_qualified_name():
    matcher = AssetMatcher(metadata_with(), [mapping()])

    with pytest.raises(AssetMappingError):
        matcher.match("azure_sql_table", "mssql://host/db/dbo/orders/extra", "guid")
    with pytest.raises(AssetMappingError):
        matcher.match("azure_sql_view", "mssql://host/db/dbo/orders", "guid")


def test_templates_can_use_the_whole_qualified_name_and_the_purview_id():
    matcher = AssetMatcher(
        MagicMock(), [mapping(targetFqnTemplate="{service}.{database}.{schema}.{table}", serviceName="prod sql")]
    )
    assert matcher.match("azure_sql_table", "mssql://h/db/dbo/orders", "g").fqn == "prod sql.db.dbo.orders"

    by_id = AssetMatcher(
        MagicMock(),
        [mapping(qualifiedNamePattern=".*", targetFqnTemplate="{service}.ids.{purviewId}", targetEntity="Container")],
    )
    match = by_id.match("azure_sql_table", "anything", "guid-1")
    assert (match.fqn, match.entity_type.__name__) == ("sql.ids.guid-1", "Container")


def test_column_mappings_resolve_nested_columns_by_name_or_fqn_case_insensitively():
    metadata = MagicMock()
    nested = Column.model_construct(
        name=ColumnName("street"), fullyQualifiedName=None, dataType="STRING", children=None
    )
    address = Column.model_construct(
        name=ColumnName("address"), fullyQualifiedName=None, dataType="STRUCT", children=[nested]
    )
    metadata.get_by_name.return_value = Table.model_construct(columns=[address])
    matcher = AssetMatcher(
        metadata,
        [
            mapping(
                qualifiedNamePattern=r"mssql://[^/]+/(?P<database>[^/]+)/(?P<schema>[^/]+)/(?P<table>[^/#]+)#(?P<column>.+)",
                columnNameGroup="column",
            )
        ],
    )

    match = matcher.lookup(matcher.match("azure_sql_table", "mssql://h/db/dbo/orders#STREET", "g"))

    assert match.column_name == "STREET"
    assert metadata.get_by_name.call_args.kwargs["fields"][-1] == "columns"
    with pytest.raises(AssetMappingError, match="was not found"):
        matcher.lookup(AssetMatch(Table, "sql.db.dbo.orders", "missing"))


def test_an_asset_missing_from_collate_is_not_created():
    metadata = MagicMock()
    metadata.get_by_name.return_value = None
    matcher = AssetMatcher(metadata, [mapping()])

    with pytest.raises(AssetMappingError, match="was not found"):
        matcher.lookup(matcher.match("azure_sql_table", "mssql://h/db/dbo/orders", "g"))
    metadata.create_or_update.assert_not_called()


SQL_SERVER = "sales.database.windows.net"
REDSHIFT_SERVER = "cluster.abc.us-east-2.redshift.amazonaws.com"
VERIFIED_NAMES = [
    ("azure_sql_table", f"mssql://{SQL_SERVER}/sales/dbo/orders", "azure_sales"),
    ("azure_sql_column", f"mssql://{SQL_SERVER}/sales/dbo/orders#customer_name", "azure_sales"),
    ("aws_redshift_table", f"redshift://{REDSHIFT_SERVER}/databases/dev/schemas/shop/tables/orders", "redshift_shop"),
    ("aws_redshift_view", f"redshift://{REDSHIFT_SERVER}/databases/dev/schemas/shop/views/big_orders", "redshift_shop"),
    (
        "aws_redshift_table_column",
        f"redshift://{REDSHIFT_SERVER}/databases/dev/schemas/shop/tables/orders/columns/customer_id",
        "redshift_shop",
    ),
]
# The rules a live migration of these two sources ran with before the connector matched them on its own.
VERIFIED_RULES = {
    "azure_sql_table": r"mssql://[^/]+/(?P<database>[^/]+)/(?P<schema>[^/]+)/(?P<table>[^/#]+)",
    "azure_sql_column": r"mssql://[^/]+/(?P<database>[^/]+)/(?P<schema>[^/]+)/(?P<table>[^/#]+)#(?P<column>.+)",
    "aws_redshift_table": r"redshift://[^/]+/databases/(?P<database>[^/]+)/schemas/(?P<schema>[^/]+)/tables/(?P<table>[^/]+)$",
    "aws_redshift_view": r"redshift://[^/]+/databases/(?P<database>[^/]+)/schemas/(?P<schema>[^/]+)/views/(?P<table>[^/]+)$",
    "aws_redshift_table_column": (
        r"redshift://[^/]+/databases/(?P<database>[^/]+)/schemas/(?P<schema>[^/]+)/tables/(?P<table>[^/]+)"
        r"/columns/(?P<column>.+)$"
    ),
}


def service(name: str, service_type: str, host_port: str | None = None, **config) -> dict:
    config = {**({"hostPort": host_port} if host_port else {}), **config}
    return {"name": name, "serviceType": service_type, "connection": {"config": config}}


class FakeServices:
    """The OpenMetadata service endpoints: a paged list per kind, and a lookup by name."""

    def __init__(self, page_size: int = 100, **kinds: list[dict]) -> None:
        self.kinds = kinds
        self.page_size = page_size
        self.calls: list[tuple[str, dict]] = []

    def get(self, path: str, data: dict) -> dict:
        self.calls.append((path, dict(data)))
        parts = path.strip("/").split("/")
        services = self.kinds.get(parts[1], [])
        if len(parts) == 4:
            found = [service for service in services if service["name"] == unquote(parts[3])]
            if not found:
                raise APIError({"message": "not found"}, SimpleNamespace(response=SimpleNamespace(status_code=404)))
            return found[0]
        start = int(data.get("after") or 0)
        end = start + self.page_size
        return {"data": services[start:end], "paging": {"after": str(end)} if end < len(services) else {}}


def metadata_with(page_size: int = 100, **kinds: list[dict]) -> MagicMock:
    metadata = MagicMock()
    metadata.client = FakeServices(page_size, **kinds)
    return metadata


def two_services() -> MagicMock:
    return metadata_with(
        databaseServices=[
            service("azure_sales", "Mssql", f"{SQL_SERVER}:1433"),
            service("redshift_shop", "Redshift", f"{REDSHIFT_SERVER}:5439"),
        ]
    )


def targets(*names: str, **servers: str) -> list[TargetService]:
    return [TargetService(service=name, purviewServer=servers.get(name)) for name in names]


@pytest.mark.parametrize(("purview_type", "qualified_name", "service_name"), VERIFIED_NAMES)
def test_known_types_match_exactly_what_their_verified_rules_matched(purview_type, qualified_name, service_name):
    rule = mapping(
        purviewType=purview_type,
        serviceName=service_name,
        qualifiedNamePattern=VERIFIED_RULES[purview_type],
        columnNameGroup="column" if purview_type.endswith("column") else None,
    )
    by_rule = AssetMatcher(MagicMock(), [rule]).match(purview_type, qualified_name, "guid")

    on_its_own = AssetMatcher(two_services(), []).match(purview_type, qualified_name, "guid")

    assert on_its_own == by_rule


SNOWFLAKE_ACCOUNT = "xy12345.east-us-2.azure"
METASTORE = "66666666-6666-4666-8666-000000000000"
WORKSPACE = "77777777-7777-4777-8777-000000000000"
# Purview's own qualifiedNameSample for each type, with the server swapped for a configured one.
PURVIEW_SAMPLES = [
    (
        "azure_sql_view",
        f"mssql://{SQL_SERVER}/AdventureWorks/SalesLT/Address",
        "sql.AdventureWorks.SalesLT.Address",
        None,
    ),
    (
        "azure_sql_mi_view_column",
        "mssql://adcsqlmi.1bed77b0fc93.database.windows.net/AdventureWorks/SalesLT/Address#City",
        "sql_mi.AdventureWorks.SalesLT.Address",
        "City",
    ),
    (
        "azure_synapse_dedicated_sql_view",
        "mssql://myworkspace.sql.azuresynapse.net/mydedicate/dbo/testView",
        "synapse.mydedicate.dbo.testView",
        None,
    ),
    (
        "mssql_view",
        "mssql://127.0.0.1/MSSQLSERVER/AdventureWorks/SalesLT/Address",
        "sql_onprem.AdventureWorks.SalesLT.Address",
        None,
    ),
    (
        "snowflake_table_column",
        f"snowflake://{SNOWFLAKE_ACCOUNT}.snowflakecomputing.com/databases/SAMPLE/schemas/TESTDB/tables/FOO/columns/K",
        "snowflake.SAMPLE.TESTDB.FOO",
        "K",
    ),
    (
        "databricks_view",
        f"databricks://{METASTORE}/catalogs/main/schemas/default/views/sample",
        "databricks.main.default.sample",
        None,
    ),
    (
        "postgresql_table",
        "postgresql://servers/40.90.170.245:5432/dbs/mititestdb/schemas/mitischema/tables/city",
        "postgres.mititestdb.mitischema.city",
        None,
    ),
    (
        "azure_postgresql_table_column",
        "postgresql://server.postgres.database.azure.com/db/schema/table#col",
        "azure_postgres.db.schema.table",
        "col",
    ),
    ("azure_mysql_table", "mysql://server.mysql.database.azure.com/db/table", "mysql.default.db.table", None),
    (
        "mysql_view_column",
        "mysql://servers/20.190.193.208:3306/dbs/TestDataBase/views/MyView/columns/c",
        "mysql_onprem.default.TestDataBase.MyView",
        "c",
    ),
    ("oracle_table_column", "oracle://192.168.56.51/SCOTT/EMP/ENAME", "oracle.ORCL.SCOTT.EMP", "ENAME"),
    ("sap_hana_view", "sap_hana://168.63.253.59/databases/hdb/schemas/system/views/vw", "hana.hdb.system.vw", None),
    (
        "bigquery_table_column",
        "bigquery://sampleproject/sampledataset/sampletable/c",
        "bigquery.sampleproject.sampledataset.sampletable",
        "c",
    ),
    ("powerbi_report", f"https://app.powerbi.com/groups/{WORKSPACE}/reports/r-1", "powerbi.r-1", None),
    ("powerbi_dashboard", f"https://app.powerbi.com/groups/{WORKSPACE}/dashboards/d-1", "powerbi.d-1", None),
    ("powerbi_dataset", f"https://app.powerbi.com/groups/{WORKSPACE}/datasets/ds-1", "powerbi.model.ds-1", None),
    (
        "adf_pipeline",
        "/subscriptions/sub/resourcegroups/rg/providers/Microsoft.DataFactory/factories/Sales-ADF/pipelines/load_orders",
        "adf.load_orders",
        None,
    ),
    ("azure_datalake_gen2_filesystem", "https://salesdata.dfs.core.windows.net/raw", "adls.raw", None),
    ("azure_blob_container", "https://salesdata.blob.core.windows.net/landing", "adls.landing", None),
]


def every_kind_of_service() -> MagicMock:
    return metadata_with(
        databaseServices=[
            service("sql", "AzureSQL", f"{SQL_SERVER}:1433"),
            service("sql_mi", "AzureSQL", "adcsqlmi.1bed77b0fc93.database.windows.net:3342"),
            service("synapse", "Synapse", "myworkspace.sql.azuresynapse.net"),
            service("sql_onprem", "Mssql", "127.0.0.1\\MSSQLSERVER"),
            service("snowflake", "Snowflake", account=SNOWFLAKE_ACCOUNT.upper()),
            service("databricks", "UnityCatalog", "adb-1.azuredatabricks.net:443"),
            service("postgres", "Postgres", "40.90.170.245:5432"),
            service("azure_postgres", "Postgres", "server.privatelink.postgres.database.azure.com:5432"),
            service("mysql", "Mysql", "server.mysql.database.azure.com:3306"),
            service("mysql_onprem", "Mysql", "20.190.193.208:3306"),
            service("oracle", "Oracle", "192.168.56.51:1521", databaseName="ORCL"),
            # SAP HANA keeps its host one level down, under the SQL or HDB connection it uses.
            service("hana", "SapHana", connection={"hostPort": "168.63.253.59:30015"}),
            service("bigquery", "BigQuery"),
        ],
        dashboardServices=[service("powerbi", "PowerBI")],
        pipelineServices=[service("adf", "DataFactory", factory_name="sales-adf")],
        storageServices=[service("adls", "ADLS", credentials={"accountName": "salesdata"})],
    )


@pytest.mark.parametrize(("purview_type", "qualified_name", "target", "column"), PURVIEW_SAMPLES)
def test_each_known_source_finds_its_service_from_the_connection(purview_type, qualified_name, target, column):
    match = AssetMatcher(every_kind_of_service(), []).match(purview_type, qualified_name, "guid")

    assert (match.fqn, match.column_name) == (target, column)


def test_known_sources_reach_the_asset_kind_their_service_holds():
    matcher = AssetMatcher(every_kind_of_service(), [])

    kinds = {
        purview_type: matcher.match(purview_type, name, "guid").entity_type
        for purview_type, name, _, _ in PURVIEW_SAMPLES
        if not purview_type.startswith(
            (
                "azure_sql",
                "mssql",
                "azure_synapse",
                "snowflake",
                "databricks",
                "postgresql",
                "azure_postgresql",
                "azure_mysql",
                "mysql",
                "oracle",
                "sap_hana",
                "bigquery",
            )
        )
    }

    assert kinds == {
        "powerbi_report": Dashboard,
        "powerbi_dashboard": Dashboard,
        "powerbi_dataset": DashboardDataModel,
        "adf_pipeline": Pipeline,
        "azure_datalake_gen2_filesystem": Container,
        "azure_blob_container": Container,
    }


def test_listing_one_of_two_services_on_a_server_chooses_it():
    metadata = metadata_with(
        databaseServices=[
            service("redshift_shop", "Redshift", f"{REDSHIFT_SERVER}:5439"),
            service("redshift_copy", "Redshift", REDSHIFT_SERVER),
        ]
    )

    with pytest.raises(AssetMappingError, match="redshift_copy, redshift_shop all fit for"):
        AssetMatcher(metadata, []).match("aws_redshift_table", VERIFIED_NAMES[2][1], "guid")
    listed = AssetMatcher(metadata, [], targets("redshift_shop"))
    assert listed.match("aws_redshift_table", VERIFIED_NAMES[2][1], "guid").fqn == "redshift_shop.dev.shop.orders"


def test_listed_services_are_the_only_candidates_and_are_read_by_name():
    metadata = two_services()
    matcher = AssetMatcher(metadata, [], targets("azure_sales", "missing"))

    assert matcher.match("azure_sql_table", VERIFIED_NAMES[0][1], "guid").fqn == "azure_sales.sales.dbo.orders"
    with pytest.raises(AssetMappingError, match=r"No Redshift service for .* is listed in Target Services"):
        matcher.match("aws_redshift_table", VERIFIED_NAMES[2][1], "guid")
    assert [path for path, _ in metadata.client.calls] == [
        "/services/databaseServices/name/azure_sales",
        "/services/databaseServices/name/missing",
    ]


def test_a_purview_server_on_a_target_service_pins_a_source_its_connection_names_differently():
    metadata = metadata_with(databaseServices=[service("redshift_shop", "Redshift", "10.0.0.5:5439")])
    pinned = targets("redshift_shop", redshift_shop=f"REDSHIFT://{REDSHIFT_SERVER.upper()}:5439/databases/dev")

    with pytest.raises(AssetMappingError, match="No Redshift service"):
        AssetMatcher(metadata, []).match("aws_redshift_table", VERIFIED_NAMES[2][1], "guid")
    match = AssetMatcher(metadata, [], pinned).match("aws_redshift_table", VERIFIED_NAMES[2][1], "guid")
    assert match.fqn == "redshift_shop.dev.shop.orders"


def test_a_pinned_service_wins_over_services_that_fit_any_server():
    metadata = metadata_with(
        databaseServices=[service("uc_sales", "UnityCatalog", "adb-1.net"), service("uc_hr", "Databricks", "adb-2.net")]
    )
    name = f"databricks://{METASTORE}/catalogs/main/schemas/default/tables/t"

    with pytest.raises(AssetMappingError, match="uc_hr, uc_sales all fit"):
        AssetMatcher(metadata, []).match("databricks_table", name, "guid")
    pinned = AssetMatcher(metadata, [], targets("uc_sales", "uc_hr", uc_sales=METASTORE))
    assert pinned.match("databricks_table", name, "guid").fqn == "uc_sales.main.default.t"


def test_a_second_metastore_is_not_matched_to_the_service_the_first_fell_back_to():
    metadata = metadata_with(databaseServices=[service("uc_sales", "UnityCatalog", "adb-1.net")])
    other = "77777777-7777-4777-8777-000000000000"
    matcher = AssetMatcher(metadata, [])

    first = matcher.match("databricks_table", f"databricks://{METASTORE}/catalogs/main/schemas/default/tables/t", "a")
    assert first.fqn == "uc_sales.main.default.t"
    with pytest.raises(AssetMappingError, match=f"uc_sales already holds the assets of {METASTORE}"):
        matcher.match("databricks_table", f"databricks://{other}/catalogs/main/schemas/default/tables/t", "b")
    again = matcher.match("databricks_table", f"databricks://{METASTORE}/catalogs/main/schemas/default/tables/u", "c")
    assert again.fqn == "uc_sales.main.default.u"


def test_a_server_without_a_service_of_a_fitting_type_names_the_source():
    metadata = metadata_with(
        databaseServices=[service("postgres_on_same_host", "Postgres", f"{SQL_SERVER}:5432"), service("bare", "Mssql")]
    )

    with pytest.raises(AssetMappingError, match=f"No AzureSQL/Mssql/Synapse service for {SQL_SERVER} is found"):
        AssetMatcher(metadata, []).match("azure_sql_table", VERIFIED_NAMES[0][1], "guid")


def test_services_are_read_once_per_kind_across_their_pages():
    metadata = metadata_with(
        page_size=1,
        databaseServices=[
            service("azure_sales", "AzureSQL", SQL_SERVER),
            service("redshift_shop", "Redshift", REDSHIFT_SERVER),
        ],
    )
    matcher = AssetMatcher(metadata, [])

    matched = [matcher.match(purview_type, name, "guid").fqn for purview_type, name, _ in VERIFIED_NAMES]

    assert matched[0] == "azure_sales.sales.dbo.orders"
    assert matched[2] == "redshift_shop.dev.shop.orders"
    assert [data.get("after") for _, data in metadata.client.calls] == [None, "1"]


def test_an_advanced_mapping_for_a_known_type_replaces_its_own_matching():
    matcher = AssetMatcher(
        two_services(), [mapping(qualifiedNamePattern=r"mssql://nowhere/(?P<database>x)/(?P<schema>y)/(?P<table>z)")]
    )

    with pytest.raises(AssetMappingError, match="No asset mapping matched"):
        matcher.match("azure_sql_table", VERIFIED_NAMES[0][1], "guid")
    assert matcher.match("aws_redshift_table", VERIFIED_NAMES[2][1], "guid").fqn == "redshift_shop.dev.shop.orders"


def test_unknown_types_and_unexpected_names_ask_for_an_advanced_mapping():
    matcher = AssetMatcher(two_services(), [])

    with pytest.raises(AssetMappingError, match="teradata_table is not matched on its own"):
        matcher.match("teradata_table", "teradata://host/db/t", "guid")
    with pytest.raises(AssetMappingError, match="not in the expected form"):
        matcher.match("azure_sql_table", f"mssql://{SQL_SERVER}/sales", "guid")
