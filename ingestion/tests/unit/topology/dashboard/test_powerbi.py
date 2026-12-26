import base64
import json
import uuid
from unittest import TestCase
from unittest.mock import MagicMock, patch

import pytest

from metadata.generated.schema.entity.data.dashboardDataModel import (
    DashboardDataModel,
    DataModelType,
)
from metadata.generated.schema.entity.data.table import Column, DataType, Table
from metadata.generated.schema.metadataIngestion.workflow import (
    OpenMetadataWorkflowConfig,
)
from metadata.generated.schema.type.entityLineage import ColumnLineage
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.generated.schema.type.entityReferenceList import EntityReferenceList
from metadata.generated.schema.type.filterPattern import FilterPattern
from metadata.ingestion.api.models import Either
from metadata.ingestion.lineage.models import Dialect
from metadata.ingestion.lineage.parser import LineageParser
from metadata.ingestion.models.barrier import Barrier
from metadata.ingestion.models.topology import TopologyContextManager
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.ometa.utils import model_str
from metadata.ingestion.source.dashboard.powerbi.client import dataflow_definition_to_export
from metadata.ingestion.source.dashboard.powerbi.metadata import PowerbiSource
from metadata.ingestion.source.dashboard.powerbi.models import (
    Dataflow,
    DataflowEntity,
    DataflowEntityAttribute,
    DataflowExportResponse,
    DataflowMashup,
    Datamart,
    Dataset,
    Datasource,
    DatasourceConnectionDetails,
    FabricDataflow,
    Group,
    PowerBiColumns,
    PowerBIDashboard,
    PowerBiMeasures,
    PowerBIReport,
    PowerBiTable,
    PowerBITableSource,
    PowerBIUser,
    Tile,
    UpstreaDataflow,
    UpstreamDatamart,
    Workspaces,
)
from metadata.ingestion.source.dashboard.powerbi.workspace_state import WorkspaceState
from metadata.utils import fqn

# A Dataflow Gen2 with CI/CD as the Fabric getDefinition API returns it (captured from a test tenant)
FABRIC_DATAFLOW_MASHUP = (
    '[StagingDefinition = [Kind = "FastCopy"]]\r\n'
    "section Section1;\r\n"
    "shared T_ORDERS = let\r\n"
    '    Source = Value.NativeQuery(Snowflake.Databases("acme"&Snowflake_Connections&".snowflakecomputing.com",'
    'Snowflake_Warehouse,[Implementation="2.0"]){[Name= Snowflake_DB ]}[Data], "SELECT distinct * FROM " '
    "& Snowflake_DB_Schema & \".ORDERS WHERE STATUS = 'OPEN'\", null, [EnableFolding=true])\r\n"
    "in\r\n"
    "    Source;\r\n"
    'shared Snowflake_Connections = "-prd" meta [IsParameterQuery = true, Type = type text];\r\n'
    'shared Snowflake_DB = "SALES_DB" meta [IsParameterQuery = true, Type = type text];\r\n'
    'shared Snowflake_DB_Schema = "SALES_DB.REPORTING" meta [IsParameterQuery = true, Type = type text];\r\n'
    'shared Snowflake_Warehouse = "COMPUTE_WH" meta [IsParameterQuery = true, Type = type text];\r\n'
)
FABRIC_DATAFLOW_QUERY_METADATA = {
    "formatVersion": "202502",
    "name": "orders_gen2",
    "queriesMetadata": {
        "Snowflake_Connections": {"queryId": "q1", "queryName": "Snowflake_Connections", "loadEnabled": False},
        "Snowflake_DB": {"queryId": "q2", "queryName": "Snowflake_DB", "loadEnabled": False},
        "Snowflake_DB_Schema": {"queryId": "q3", "queryName": "Snowflake_DB_Schema", "loadEnabled": False},
        "Snowflake_Warehouse": {"queryId": "q4", "queryName": "Snowflake_Warehouse", "loadEnabled": False},
        "T_ORDERS": {"queryId": "q5", "queryName": "T_ORDERS"},
    },
}


def _inline_part(path: str, content: str) -> dict:
    return {"path": path, "payload": base64.b64encode(content.encode()).decode(), "payloadType": "InlineBase64"}


FABRIC_DATAFLOW_DEFINITION = {
    "definition": {
        "parts": [
            _inline_part("queryMetadata.json", json.dumps(FABRIC_DATAFLOW_QUERY_METADATA)),
            _inline_part("mashup.pq", FABRIC_DATAFLOW_MASHUP),
            _inline_part(".platform", json.dumps({"metadata": {"type": "Dataflow"}})),
        ]
    }
}

# Scan result workspace with a Dataflow Gen2 with CI/CD, trimmed from a test tenant's admin scan
SCAN_WORKSPACE_WITH_FABRIC_DATAFLOW = {
    "id": "ws-1",
    "name": "Test Workspace",
    "dataflows": [],
    "Dataflow": [
        {
            "id": "gen2-df-1",
            "name": "orders_gen2",
            "description": "Orders from Snowflake",
            "state": "Active",
            "modifiedBy": "owner@example.com",
            "users": [
                {
                    "artifactUserAccessRight": "ReadWriteReshareExecute",
                    "emailAddress": "owner@example.com",
                    "displayName": "Owner",
                    "principalType": "User",
                    "userType": "Member",
                }
            ],
        }
    ],
    "datasets": [
        {
            "id": "ds-1",
            "name": "Sales Model",
            # The scan links a model to a Dataflow Gen2 with CI/CD only through relations
            "relations": [
                {"dependentOnArtifactId": "gen2-df-1", "workspaceId": "ws-1", "relationType": "Association"},
                {
                    "dependentOnArtifactId": "staging-lakehouse",
                    "workspaceId": "ws-1",
                    "relationType": "HiddenInWorkspace",
                },
            ],
        }
    ],
}

MOCK_REDSHIFT_EXP = """
let
Source = AmazonRedshift.Database("redsshift-cluster.redshift.amazonaws.com:5439","dev"),
demo_dbt_jaffle = Source{[Name="demo_dbt_jaffle"]}[Data],
customers_clean1 = demo_dbt_jaffle{[Name="customers_clean"]}[Data]
in
customers_clean1
"""

MOCK_REDSHIFT_EXP_INVALID = """
let
Source = Database("redsshift-cluster.redshift.amazonaws.com:5439","dev"),
demo_dbt_jaffle = Source{[Name="demo_dbt_jaffle"]}[Data],
customers_clean1 = demo_dbt_jaffle{[Name="customers_clean"]}[Data]
in
customers_clean1
"""

MOCK_REDSHIFT_EXP_INVALID_V2 = """
let
Source = AmazonRedshift.Database("redsshift-cluster.redshift.amazonaws.com:5439","dev"),
customers_clean1 = demo_dbt_jaffle{[Name="customers_clean"]}[Data]
in
customers_clean1
"""

EXPECTED_REDSHIFT_RESULT = [
    {
        "database": "dev",
        "schema": "demo_dbt_jaffle",
        "table": "customers_clean",
    }
]


MOCK_SNOWFLAKE_EXP = """let
    Source = Snowflake.Databases("abcd-123.snowflakecomputing.com","COMPUTE_WH"),
    DEMO_STAGE_Database = Source{[Name="DEMO_STAGE",Kind="Database"]}[Data],
    PUBLIC_Schema = DEMO_STAGE_Database{[Name="PUBLIC",Kind="Schema"]}[Data],
    STG_CUSTOMERS_View = PUBLIC_Schema{[Name="STG_CUSTOMERS",Kind="View"]}[Data]
in
    STG_CUSTOMERS_View"""

MOCK_SNOWFLAKE_EXP_INVALID = """let
    Source = Snowflake("abcd-123.snowflakecomputing.com","COMPUTE_WH"),
    DEMO_STAGE_Database = Source{[Name="DEMO_STAGE",Kind="Database"]}[Data],
in
    STG_CUSTOMERS_View"""

EXPECTED_SNOWFLAKE_RESULT = [
    {
        "database": "DEMO_STAGE",
        "schema": "PUBLIC",
        "table": "STG_CUSTOMERS",
    }
]

MOCK_DATABRICKS_EXP = """let
    Source = Databricks.Catalogs(Databricks_Server, Databricks_HTTP_Path, [Catalog = "", Database = ""]),
    test_database = Source{[Name="DEMO_STAGE",Kind="Database"]}[Data],
    test_schema = test_database{[Name="PUBLIC",Kind="Schema"]}[Data],
    test_table = test_schema{[Name="STG_CUSTOMERS",Kind="Table"]}[Data]
in 
    Source"""  # noqa: W291

MOCK_DATABRICKS_MULTICLOUD_EXP = """let
    Source = DatabricksMultiCloud.Catalogs(Databricks_Server, Databricks_HTTP_Path, [Catalog = "", Database = ""]),
    test_database = Source{[Name="DEMO_STAGE",Kind="Database"]}[Data],
    test_schema = test_database{[Name="PUBLIC",Kind="Schema"]}[Data],
    test_table = test_schema{[Name="STG_CUSTOMERS",Kind="Table"]}[Data]
in
    Source"""

MOCK_DATABRICKS_NATIVE_EXP = """let
    Source = Value.NativeQuery(Databricks.Catalogs(Databricks_Server, Databricks_HTTP_Path, [Catalog="DEMO_CATALOG", Database=null, EnableAutomaticProxyDiscovery=null]){[Name="DEMO_STAGE",Kind="Database"]}[Data], "PUBLIC.STG_CUSTOMERS", null, [EnableFolding=true])
in
    Source"""

MOCK_DATABRICKS_NATIVE_QUERY_EXP = """let 
    Source = Value.NativeQuery(Databricks.Catalogs(Databricks_Server, Databricks_HTTP_Path,  
        [Catalog="DEMO_CATALOG", Database=null, EnableAutomaticProxyDiscovery=null]) 
        {[Name="DEMO_STAGE",Kind="Database"]}[Data],  
            "select * from PUBLIC.STG_CUSTOMERS", null, [EnableFolding=true]) 
in 
    "Source" """  # noqa: W291

EXPECTED_DATABRICKS_RESULT = [{"database": "DEMO_STAGE", "schema": "PUBLIC", "table": "STG_CUSTOMERS"}]

MOCK_DATABRICKS_NATIVE_QUERY_EXP_WITH_EXPRESSION = """let
    Source = Value.NativeQuery(Databricks.Catalogs(Databricks_Server, Databricks_HTTP_Path, [   Catalog=   "DEMO_CATALOG", Database=null, EnableAutomaticProxyDiscovery=null]){[Name=DB, Kind=   "Database"]}[Data], "SELECT * FROM PUBLIC.STG_CUSTOMERS", null, [EnableFolding=true])
in
    Source"""
EXPECTED_DATABRICKS_RESULT_WITH_EXPRESSION = [{"database": "MY_DB", "schema": "PUBLIC", "table": "STG_CUSTOMERS"}]


MOCK_DATABRICKS_NATIVE_INVALID_QUERY_EXP = """let
    Source = Value.NativeQuery(Databricks.Catalogs(Databricks_Server, Databricks_HTTP_Path, [Catalog="DEMO_CATALOG", Database=null, EnableAutomaticProxyDiscovery=null]){[Name="DEMO_STAGE",Kind = "Database"]}[Data], "WITH test as (select) Select test", null, [EnableFolding=true])
in
    Source"""

MOCK_DATABRICKS_NATIVE_INVALID_EXP = """let
    Source = Value.NativeQuery(Databricks.Catalogs(Databricks_Server, Databricks_HTTP_Path, [Catalog="DEMO_CATALOG", Database=null, EnableAutomaticProxyDiscovery=null]){[Name="DEMO_STAGE",Kind=  "Database"]}[Data], null, [EnableFolding=true])
in
    Source"""

MOCK_BIGQUERY_DIRECT_EXP = """let
    Source = GoogleBigQuery.Database([BillingProject="my-gcp-project"]),
    project = Source{[Name="my-gcp-project"]}[Data],
    dataset = project{[Name="my_dataset",Kind="Schema"]}[Data],
    table = dataset{[Name="my_table",Kind="Table"]}[Data]
in
    table"""

EXPECTED_BIGQUERY_DIRECT_RESULT = [{"database": "my-gcp-project", "schema": "my_dataset", "table": "my_table"}]

MOCK_BIGQUERY_DIRECT_VIEW_EXP = """let
    Source = GoogleBigQuery.Database([BillingProject="my-gcp-project"]),
    project = Source{[Name="my-gcp-project"]}[Data],
    dataset = project{[Name="analytics",Kind="Schema"]}[Data],
    view = dataset{[Name="daily_stats",Kind="View"]}[Data]
in
    view"""

EXPECTED_BIGQUERY_DIRECT_VIEW_RESULT = [{"database": "my-gcp-project", "schema": "analytics", "table": "daily_stats"}]

MOCK_BIGQUERY_NATIVE_QUERY_EXP = (
    "let\n"
    "    Source = Value.NativeQuery(GoogleBigQuery.Database("
    '[BillingProject="my-gcp-project"])'
    '{[Name="my-gcp-project"]}[Data], '
    '"SELECT p.id, p.name#(lf)'
    "FROM `my_dataset.products` AS p#(lf)"
    'JOIN `my_dataset.categories` AS c ON p.category_id = c.id", '
    "null, [EnableFolding=true])\n"
    "in\n"
    "    Source"
)

EXPECTED_BIGQUERY_NATIVE_QUERY_RESULT = [
    {"database": "my-gcp-project", "schema": "my_dataset", "table": "categories"},
    {"database": "my-gcp-project", "schema": "my_dataset", "table": "products"},
]

MOCK_BIGQUERY_NATIVE_QUERY_WITH_COMMENTS_EXP = (
    "let\n"
    "    Source = Value.NativeQuery(GoogleBigQuery.Database("
    '[UseStorageApi=false, BillingProject="my-gcp-project"])'
    '{[Name="my-gcp-project"]}[Data], '
    '"WITH cte AS (#(lf)'
    "SELECT id, name#(lf)"
    "FROM `dataset_a.table_one` t1 -- main table#(lf)"
    "JOIN `dataset_b.table_two` t2 ON t1.id = t2.fk_id#(tab)#(lf)"
    ")#(lf)"
    'SELECT * FROM cte", '
    "null, [EnableFolding=true])\n"
    "in\n"
    "    Source"
)

EXPECTED_BIGQUERY_NATIVE_QUERY_WITH_COMMENTS_RESULT = [
    {"database": "my-gcp-project", "schema": "dataset_a", "table": "table_one"},
    {"database": "my-gcp-project", "schema": "dataset_b", "table": "table_two"},
]

MOCK_BIGQUERY_NATIVE_QUERY_MULTI_CTE_EXP = (
    "let\n"
    "    Source = Value.NativeQuery(GoogleBigQuery.Database("
    '[BillingProject="prod-project"])'
    '{[Name="prod-project"]}[Data], '
    '"WITH staging AS (#(lf)'
    "SELECT id FROM `raw_data.events`#(lf)"
    "),#(lf)"
    "agg AS (#(lf)"
    "SELECT id FROM staging#(lf)"
    "JOIN `analytics.dimensions` d ON staging.id = d.event_id#(lf)"
    ")#(lf)"
    "SELECT * FROM agg#(lf)"
    'JOIN `reporting.summary` s ON agg.id = s.id", '
    "null, [EnableFolding=true])\n"
    "in\n"
    "    Source"
)

EXPECTED_BIGQUERY_NATIVE_QUERY_MULTI_CTE_RESULT = [
    {"database": "prod-project", "schema": "analytics", "table": "dimensions"},
    {"database": "prod-project", "schema": "raw_data", "table": "events"},
    {"database": "prod-project", "schema": "reporting", "table": "summary"},
]

MOCK_BIGQUERY_INVALID_EXP = """let
    Source = SomeOther.Database("not-bigquery"),
    table = Source{[Name="test"]}[Data]
in
    table"""

MOCK_BIGQUERY_NATIVE_QUERY_WITH_TRANSFORMS_EXP = (
    "let\n"
    "    Source = Value.NativeQuery(GoogleBigQuery.Database("
    '[BillingProject="my-project"])'
    '{[Name="my-project"]}[Data], '
    '"SELECT id, name FROM `sales.orders`", '
    "null, [EnableFolding=true]),\n"
    '    #"Replaced Value" = Table.ReplaceValue(Source,"old","new",'
    'Replacer.ReplaceText,{"name"}),\n'
    '    #"Changed Type" = Table.TransformColumnTypes('
    '#"Replaced Value",{{"id", type text}})\n'
    "in\n"
    '    #"Changed Type"'
)

EXPECTED_BIGQUERY_NATIVE_QUERY_WITH_TRANSFORMS_RESULT = [
    {"database": "my-project", "schema": "sales", "table": "orders"}
]

MOCK_BIGQUERY_NATIVE_QUERY_BLOCK_COMMENTS_EXP = (
    "let\n"
    "/*Original source*/\n"
    "//    Source = Value.NativeQuery(GoogleBigQuery.Database("
    '[BillingProject="my-gcp-project"])'
    '{[Name="my-gcp-project"]}[Data], '
    '"SELECT * FROM DW_PowerBI.View_MRS_Business_Performance", '
    "null, [EnableFolding=true]),\n"
    "\n"
    "/*New source - with weeks*/\n"
    "    Source = Value.NativeQuery(GoogleBigQuery.Database("
    '[BillingProject="my-gcp-project", '
    "UseStorageApi=false])"
    '{[Name="my-gcp-project"]}[Data], '
    '"with migrated as #(lf)(#(lf)#(lf)'
    "  SELECT distinct  en.Master_Account_Holder_ID,#(lf)"
    "case when #(lf)"
    "          count( distinct case when Financial_institution_ID "
    "like '%STRIPE%' then 'STRIPE' else 'Payfac' end) > 1#(lf)"
    "          then 1 else 0 end as migrated_to_stripe,#(lf)"
    "max(case when Financial_institution_ID like '%STRIPE%' "
    "then 1 else 0 end ) ind_stripe#(lf)"
    "FROM DW_Main.View_Fact_MRS_Billing_Postings bp#(lf)"
    "left join `my-gcp-project."
    "DW_Main.View_Dim_Entities` en#(lf)"
    "on en.Entity_ID=bp.Merchant_ID#(lf)"
    "WHERE 1=1#(lf)"
    "AND bp.Posting_Type_Name='OPERATION' and "
    "bp.Posting_Sub_Type_Name='DEBIT'#(lf)"
    "and bp.Merchant_ID IS NOT NULL#(lf)"
    "-- and bp.Merchant_ID in (63501474, 65499418)#(lf)"
    "and bp.Billing_Amount_USD>1--------------new 24.04.2024#(lf)"
    '--and bp.Financial_institution_ID in (""STRIPEUSEP"",'
    '""STRIPEHKEP"")#(lf)'
    "--AND entity_id = 90728196#(lf)"
    "--and Master_Account_Holder_ID = '001Nv00000HXfp9IAD'#(lf)"
    "group by all#(lf)"
    "having count( distinct case when Financial_institution_ID "
    "like '%STRIPE%' then 'STRIPE' else 'Payfac' end) > 1#(lf)"
    "          #(lf)#(lf)"
    ")#(lf)#(lf)#(lf)"
    "select *#(lf)"
    ",case when a.Master_Account_ID=m.Master_Account_Holder_ID "
    "then 1 else 0 end as ind_migrated#(lf)"
    ",case when      DATE_TRUNC(DATE_SUB(CURRENT_DATE(), "
    "INTERVAL 1 MONTH), MONTH)=Month_first_date then  1 else 0 "
    "end as Last_month#(lf)"
    ",case when      DATE_TRUNC(CURRENT_DATE(), MONTH)<>"
    "Month_first_date and extract(quarter from  Month_first_date)"
    "=extract(quarter from  CURRENT_DATE()) and extract(year from "
    " Month_first_date)=extract(year from  CURRENT_DATE()) then "
    " 1 else 0 end as Last_FULL_Q#(lf)"
    ",case when     DATE_TRUNC(CURRENT_DATE(), MONTH)<>"
    "Month_first_date  and extract(year from  Month_first_date)"
    "=extract(year from  CURRENT_DATE()) then  1 else 0 end as "
    "Last_FULL_Y#(lf)from `DA_Business_Analytics_VIEWS_Manual."
    "View_NEW_MRS_check` a#(lf)"
    "left join migrated m #(lf)"
    'on a.Master_Account_ID=m.Master_Account_Holder_ID", '
    "null, [EnableFolding=true]),\n"
    '    #"Added Custom" = Table.AddColumn(Source, "Monthyear", '
    "each Date.StartOfMonth([DayDate])),\n"
    '    #"Changed Type1" = Table.TransformColumnTypes('
    '#"Added Custom",{{"Monthyear", type date}})\n'
    "in\n"
    '    #"Changed Type1"'
)

EXPECTED_BIGQUERY_NATIVE_QUERY_BLOCK_COMMENTS_RESULT = [
    {
        "database": "my-gcp-project",
        "schema": "DA_Business_Analytics_VIEWS_Manual",
        "table": "View_NEW_MRS_check",
    },
    {
        "database": "my-gcp-project",
        "schema": "DW_Main",
        "table": "View_Fact_MRS_Billing_Postings",
    },
    {
        "database": "my-gcp-project",
        "schema": "DW_Main",
        "table": "View_Dim_Entities",
    },
]

# =============================================================================
# Dataflow M Document Test Data
# =============================================================================

# Pattern 1: Sql.Database with inline Query parameter
MOCK_DATAFLOW_INLINE_QUERY_BLOCK = (
    "BookToBill_Unite = let\n"
    '  Source = Sql.Database("dwsql", "dw_integration", '
    '[Query = "  SELECT [AccountID]#(lf)      ,[ProductID]#(lf)'
    "  FROM [DW_Integration].[DataWarehouse].[v_FactUnitePurchases]#(lf)"
    '  where IsDeleted = 0", EnableCrossDatabaseFolding = true]),\n'
    '  #"Changed column type" = Table.TransformColumnTypes(Source, '
    '{{"CycleStartDate", type date}})\n'
    "in\n"
    '  #"Changed column type";\r\n'
)

# Pattern 2: Value.NativeQuery with Sql.Database source
MOCK_DATAFLOW_NATIVE_QUERY_BLOCK = (
    "AccountSalesForceProperties = let\n"
    '    Source = Sql.Database("dwsql", "operationaldatastore"),\n'
    "    AccountSalesForceProperties =\n"
    "        Value.NativeQuery(\n"
    "            Source,\n"
    '            "\n'
    "            SELECT\n"
    "                AccountID,\n"
    "                SalesForceBroadVertical\n"
    "            FROM Snowflake.AccountSalesForceProperties\n"
    '            "\n'
    "        )\n"
    "in\n"
    "    AccountSalesForceProperties;\r\n"
)

# Pattern 3: Sql.Database with Schema/Item catalog access
MOCK_DATAFLOW_CATALOG_ACCESS_BLOCK = (
    "Accounts = let\n"
    '  Source = Sql.Database("dwsql", "dw_datawarehouse"),\n'
    '  dbo_DimAccounts = Source{[Schema = "dbo", Item = "DimAccounts"]}[Data],\n'
    '  #"Removed Other Columns" = Table.SelectColumns(dbo_DimAccounts, '
    '{"AccountKey", "AccountID"})\n'
    "in\n"
    '  #"Removed Other Columns";\r\n'
)

# PostgreSQL.Database with Schema/Item catalog access (issue #40711)
MOCK_POSTGRESQL_CATALOG_ACCESS_BLOCK = (
    "rpt_fct_nfbca_view = let\n"
    '  Source = PostgreSQL.Database("pghost", "dw"),\n'
    '  mart_reporting_audience_rpt_fct_nfbca_view = Source{[Schema = "mart_reporting_audience", '
    'Item = "rpt_fct_nfbca_view"]}[Data]\n'
    "in\n"
    "  mart_reporting_audience_rpt_fct_nfbca_view;\r\n"
)

# PostgreSQL.Database with an options record before catalog access
MOCK_POSTGRESQL_OPTIONS_CATALOG_ACCESS_BLOCK = (
    "Accounts = let\n"
    '  Source = PostgreSQL.Database("pghost", "dw", [CreateNavigationProperties = false]),\n'
    '  public_Accounts = Source{[Schema = "public", Item = "Accounts"]}[Data]\n'
    "in\n"
    "  public_Accounts;\r\n"
)

# PostgreSQL.Database with inline Query parameter
MOCK_POSTGRESQL_INLINE_QUERY_BLOCK = (
    "Accounts = let\n"
    '  Source = PostgreSQL.Database("pghost", "dw", '
    '[Query = "SELECT id::text FROM mart_reporting_audience.rpt_fct_nfbca_view '
    "WHERE name ~ 'a.*'\"])\n"
    "in\n"
    "  Source;\r\n"
)

# Value.NativeQuery over a PostgreSQL.Database source
MOCK_POSTGRESQL_NATIVE_QUERY_BLOCK = (
    "Accounts = let\n"
    '  Source = PostgreSQL.Database("pghost", "dw"),\n'
    '  Accounts = Value.NativeQuery(Source, "SELECT * FROM public.accounts")\n'
    "in\n"
    "  Accounts;\r\n"
)

# Non-SQL source (PowerPlatform.Dataflows) - should be skipped
MOCK_DATAFLOW_NON_SQL_BLOCK = (
    '#"Channel Group Mapping(Sharepoint)" = let\r\n'
    "  Source = PowerPlatform.Dataflows([]),\r\n"
    '  #"Navigation 1" = Source{[Id = "Workspaces"]}[Data]\r\n'
    "in\r\n"
    '  #"Navigation 1";\r\n'
)

# Computed query (no Sql.Database) - should be skipped
MOCK_DATAFLOW_COMPUTED_BLOCK = (
    '#"AOP by MRR" = let\n'
    '  Source = #"AOP by MRR(Sharepoint)",\n'
    '  #"Changed Type1" = Table.TransformColumnTypes(Source, '
    '{{"Month", type date}})\n'
    "in\n"
    '  #"Changed Type1";\r\n'
)

# No let block - should be skipped
MOCK_DATAFLOW_NO_LET_BLOCK = (
    "UTC_to_PST = let\n"
    "  Query = (datetimecolumn as datetime) =>\n"
    "let\n"
    "  date = DateTime.Date(datetimecolumn)\n"
    "in\n"
    "  date;\r\n"
)

# Full M document combining multiple patterns
MOCK_DATAFLOW_FULL_DOCUMENT = (
    "section Section1;\r\n"
    "shared "
    + MOCK_DATAFLOW_CATALOG_ACCESS_BLOCK
    + "shared "
    + MOCK_DATAFLOW_INLINE_QUERY_BLOCK
    + "shared "
    + MOCK_DATAFLOW_NON_SQL_BLOCK
    + "shared "
    + MOCK_DATAFLOW_COMPUTED_BLOCK
    + "shared "
    + MOCK_DATAFLOW_NATIVE_QUERY_BLOCK
)

MOCK_DATAFLOW_QUERIES_METADATA = {
    "Accounts": {"queryId": "q1", "queryName": "Accounts", "loadEnabled": True},
    "BookToBill_Unite": {
        "queryId": "q2",
        "queryName": "BookToBill_Unite",
        "loadEnabled": True,
    },
    "Channel Group Mapping(Sharepoint)": {
        "queryId": "q3",
        "queryName": "Channel Group Mapping(Sharepoint)",
    },
    "AOP by MRR": {"queryId": "q4", "queryName": "AOP by MRR", "loadEnabled": True},
    "AccountSalesForceProperties": {
        "queryId": "q5",
        "queryName": "AccountSalesForceProperties",
        "loadEnabled": True,
    },
}

MOCK_DATAFLOW_EXPORT = DataflowExportResponse(
    name="DimensionTables",
    description="Test dataflow",
    version="1.0",
    entities=[
        DataflowEntity(
            name="Accounts",
            description="",
            attributes=[
                DataflowEntityAttribute(name="AccountKey", dataType="int64"),
                DataflowEntityAttribute(name="AccountID", dataType="int64"),
            ],
        ),
        DataflowEntity(
            name="BookToBill_Unite",
            description="",
            attributes=[
                DataflowEntityAttribute(name="AccountID", dataType="int64"),
                DataflowEntityAttribute(name="ProductID", dataType="int64"),
            ],
        ),
        DataflowEntity(
            name="AccountSalesForceProperties",
            description="",
            attributes=[
                DataflowEntityAttribute(name="AccountID", dataType="int64"),
                DataflowEntityAttribute(name="SalesForceBroadVertical", dataType="string"),
            ],
        ),
    ],
    **{
        "pbi:mashup": DataflowMashup(
            document=MOCK_DATAFLOW_FULL_DOCUMENT,
            queriesMetadata=MOCK_DATAFLOW_QUERIES_METADATA,
        )
    },
)

# Dataflow export with no mashup
MOCK_DATAFLOW_EXPORT_NO_MASHUP = DataflowExportResponse(
    name="EmptyDataflow",
    entities=[],
)

# Dataflow export with empty document
MOCK_DATAFLOW_EXPORT_EMPTY_DOC = DataflowExportResponse(
    name="EmptyDocDataflow",
    entities=[],
    **{"pbi:mashup": DataflowMashup(document="", queriesMetadata={})},
)
MOCK_BIGQUERY_NATIVE_QUERY_FQN_BACKTICK_EXP = (
    "let\n"
    "    Source = Value.NativeQuery(GoogleBigQuery.Database("
    '[BillingProject="payoneer-prod-eu-svc-data-016f"])'
    '{[Name="payoneer-prod-eu-svc-data-016f"]}[Data], '
    '"SELECT e.Master_Account_Holder_ID, e.Entity_ID#(lf)'
    "FROM `payoneer-prod-eu-svc-data-016f.DW_Main.View_Dim_Entities` e#(lf)"
    "JOIN `payoneer-prod-eu-svc-data-016f.DW_Main.View_Dim_Master_Accounts` m "
    'ON e.Master_Account_Holder_ID = m.Master_Account_Holder_ID", '
    "null, [EnableFolding=true])\n"
    "in\n"
    "    Source"
)

EXPECTED_BIGQUERY_NATIVE_QUERY_FQN_BACKTICK_RESULT = [
    {
        "database": "payoneer-prod-eu-svc-data-016f",
        "schema": "DW_Main",
        "table": "View_Dim_Entities",
    },
    {
        "database": "payoneer-prod-eu-svc-data-016f",
        "schema": "DW_Main",
        "table": "View_Dim_Master_Accounts",
    },
]

mock_config = {
    "source": {
        "type": "powerbi",
        "serviceName": "mock_metabase",
        "serviceConnection": {
            "config": {
                "type": "PowerBI",
                "clientId": "client_id",
                "clientSecret": "secret",
                "tenantId": "tenant_id",
            },
        },
        "sourceConfig": {
            "config": {
                "type": "DashboardMetadata",
                "includeOwners": True,
            }
        },
    },
    "sink": {"type": "metadata-rest", "config": {}},
    "workflowConfig": {
        "loggerLevel": "DEBUG",
        "openMetadataServerConfig": {
            "hostPort": "http://localhost:8585/api",
            "authProvider": "openmetadata",
            "enableVersionValidation": "false",
            "securityConfig": {
                "jwtToken": "eyJraWQiOiJHYjM4OWEtOWY3Ni1nZGpzLWE5MmotMDI0MmJrOTQzNTYiLCJ0eXAiOiJKV1QiLCJhbGc"
                "iOiJSUzI1NiJ9.eyJzdWIiOiJhZG1pbiIsImlzQm90IjpmYWxzZSwiaXNzIjoib3Blbi1tZXRhZGF0YS5vcmciLCJpYXQiOjE"
                "2NjM5Mzg0NjIsImVtYWlsIjoiYWRtaW5Ab3Blbm1ldGFkYXRhLm9yZyJ9.tS8um_5DKu7HgzGBzS1VTA5uUjKWOCU0B_j08WXB"
                "iEC0mr0zNREkqVfwFDD-d24HlNEbrqioLsBuFRiwIWKc1m_ZlVQbG7P36RUxhuv2vbSp80FKyNM-Tj93FDzq91jsyNmsQhyNv_fN"
                "r3TXfzzSPjHt8Go0FMMP66weoKMgW2PbXlhVKwEuXUHyakLLzewm9UMeQaEiRzhiTMU3UkLXcKbYEJJvfNFcLwSl9W8JCO_l0Yj3u"
                "d-qt_nQYEZwqW6u5nfdQllN133iikV4fM5QZsMCnm8Rq1mvLR0y9bmJiD7fwM1tmJ791TUWqmKaTnP49U493VanKpUAfzIiOiIbhg"
            },
        },
    },
}

MOCK_DASHBOARD_WITH_OWNERS = {
    "id": "dashboard1",
    "displayName": "Test Dashboard",
    "webUrl": "https://test.com",
    "embedUrl": "https://test.com/embed",
    "tiles": [],
    "users": [
        {
            "displayName": "John Doe",
            "emailAddress": "john.doe@example.com",
            "dashboardUserAccessRight": "Owner",
            "userType": "Member",
        },
        {
            "displayName": "Jane Smith",
            "emailAddress": "jane.smith@example.com",
            "dashboardUserAccessRight": "Owner",
            "userType": "Member",
        },
    ],
}

MOCK_DATASET_WITH_OWNERS = {
    "id": "dataset1",
    "name": "Test Dataset",
    "tables": [],
    "description": "Test dataset description",
    "users": [
        {
            "displayName": "John Doe",
            "emailAddress": "john.doe@example.com",
            "datasetUserAccessRight": "Owner",
            "userType": "Member",
        }
    ],
}

MOCK_USER_1_ENITYTY_REF_LIST = EntityReferenceList(
    root=[EntityReference(id=uuid.uuid4(), name="John Doe", type="user")]
)
MOCK_USER_2_ENITYTY_REF_LIST = EntityReferenceList(
    root=[EntityReference(id=uuid.uuid4(), name="Jane Smith", type="user")]
)

MOCK_SNOWFLAKE_EXP_V2 = 'let\n    Source = Snowflake.Databases(Snowflake_URL,Warehouse,[Role=Role]),\n    Database = Source{[Name=DB,Kind="Database"]}[Data],\n    DB_Schema = Database{[Name=Schema,Kind="Schema"]}[Data],\n    Table = DB_Schema{[Name="CUSTOMER_TABLE",Kind="Table"]}[Data],\n    #"Andere entfernte Spalten" = Table.SelectColumns(Table,{"ID_BERICHTSMONAT", "ID_AKQUISE_VERMITTLER", "ID_AKQUISE_OE", "ID_SPARTE", "ID_RISIKOTRAEGER", "ID_KUNDE", "STUECK", "BBE"})\nin\n    #"Andere entfernte Spalten"'
MOCK_SNOWFLAKE_EXP_V3 = 'let\n    Source = Snowflake.Databases(Snowflake_URL,Warehouse,[Role=Role]),\n    Database = Source{[Name=P_Database_name,Kind="Database"]}[Data],\n    DB_Schema = Database{[Name=P_Schema_name,Kind="Schema"]}[Data],\n    Table = DB_Schema{[Name="CUSTOMER_TABLE",Kind="Table"]}[Data],\n    #"Andere entfernte Spalten" = Table.SelectColumns(Table,{"ID_BERICHTSMONAT", "ID_AKQUISE_VERMITTLER", "ID_AKQUISE_OE", "ID_SPARTE", "ID_RISIKOTRAEGER", "ID_KUNDE", "STUECK", "BBE"})\nin\n    #"Andere entfernte Spalten"'
EXPECTED_SNOWFLAKE_RESULT_V2 = [
    {
        "database": "MY_DB",
        "schema": "MY_SCHEMA",
        "table": "CUSTOMER_TABLE",
    }
]
MOCK_DATASET_FROM_WORKSPACE = Dataset(
    id="testdataset",
    name="Test Dataset",
    tables=[],
    expressions=[
        {
            "name": "DB",
            "expression": '"MY_DB" meta [IsParameterQuery=true, List={"MY_DB_DEV", "MY_DB", "MY_DB_PROD"}, DefaultValue="MY_DB", Type="Text", IsParameterQueryRequired=true]',
        },
        {
            "name": "Schema",
            "expression": '"MY_SCHEMA" meta [IsParameterQuery=true, List={"MY_SCHEMA", "MY_SCHEMA_PROD"}, DefaultValue="MY_SCHEMA", Type="Text", IsParameterQueryRequired=true]',
        },
    ],
)
MOCK_DATASET_FROM_WORKSPACE_V2 = Dataset(
    id="testdataset",
    name="Test Dataset",
    tables=[],
    expressions=[
        {
            "name": "DB",
        },
        {
            "name": "Schema",
        },
    ],
)
MOCK_DATASET_FROM_WORKSPACE_V3 = Dataset(
    id="testdataset",
    name="Test Dataset",
    tables=[],
    expressions=[
        {
            "name": "P_Database_name",
            "description": "The parameter contains the name of the database",
            "expression": '"MANUFACTURING_BUSINESS_DATA_PRODUCTS" meta [IsParameterQuery=true, List={"DEVELOPMENT_BUSINESS_DATA_PRODUCTS", "MANUFACTURING_BUSINESS_DATA_PRODUCTS"}, DefaultValue="DEVELOPMENT_BUSINESS_DATA_PRODUCTS", Type="Text", IsParameterQueryRequired=true]',
        },
        {
            "name": "P_Schema_name",
            "description": "The parameter contains the schema name",
            "expression": '"INVENTORY_BY_PURPOSE" meta [IsParameterQuery=true, List={"MVANGENE_INVENTORY_BY_PURPOSE", "INVENTORY_BY_PURPOSE", "ANORRBRI_INVENTORY_BY_PURPOSE"}, DefaultValue="MVANGENE_INVENTORY_BY_PURPOSE", Type="Text", IsParameterQueryRequired=true]',
        },
    ],
)
MOCK_DATASET_WITH_QUERY_PARAMETERS = Dataset(
    id="testdataset",
    name="Test Dataset",
    tables=[],
    expressions=[
        {"name": "P_SNOWFLAKE", "expression": '"-acct-" meta [IsParameterQuery=true, Type="Text"]'},
        {"name": "P_SNOWFLAKE_DB", "expression": '"SALES_DB" meta [IsParameterQuery=true, Type="Text"]'},
        {"name": "P_SNOWFLAKE_SCHEMA", "expression": '"REPORTING" meta [IsParameterQuery=true, Type="Text"]'},
        {"name": "DBSchema", "expression": '"SALES_DB.REPORTING." meta [IsParameterQuery=true, Type="Text"]'},
    ],
)


def _snowflake_native_query(sql: str) -> str:
    return (
        'let\n    Source = Value.NativeQuery(Snowflake.Databases("org"&P_SNOWFLAKE&"east1.snowflakecomputing.com",'
        f'"WH"){{[Name="SALES_DB"]}}[Data], "{sql}", null, [EnableFolding=true])\nin\n    Source'
    )


MOCK_DASHBOARD_DATA_MODEL = DashboardDataModel(
    name="dummy_datamodel",
    id=uuid.uuid4(),
    columns=[],
    dataModelType=DataModelType.PowerBIDataModel.value,
)
MOCK_DATAMODEL_ENTITY = DashboardDataModel(
    name="dummy_dataflow_id_a",
    id=uuid.uuid4(),
    dataModelType=DataModelType.PowerBIDataFlow.value,
    columns=[],
)
MOCK_DATAMART = Datamart(
    id="datamart_b",
    name="sales_datamart",
    description="Sales datamart",
    modifiedBy="jane.doe@example.com",
    users=[
        PowerBIUser(
            displayName="Jane Doe",
            emailAddress="jane.doe@example.com",
            datamartUserAccessRight="ReadWriteReshare",
            userType="Member",
        )
    ],
    upstreamDatamarts=[
        UpstreamDatamart(
            groupId="ws-1",
            targetDatamartId="datamart_a",
        ),
        UpstreamDatamart(
            groupId="ws-1",
            targetDatamartId="datamart_b",
        ),
    ],
)


class PowerBIUnitTest(TestCase):
    """
    Implements the necessary methods to extract
    powerbi Dashboard Unit Test
    """

    @patch("metadata.ingestion.source.dashboard.dashboard_service.DashboardServiceSource.test_connection")
    @patch("metadata.ingestion.source.dashboard.dashboard_service.create_connection")
    def setUp(self, create_connection, test_connection) -> None:
        create_connection.return_value.client = False
        test_connection.return_value = False
        self.config = OpenMetadataWorkflowConfig.model_validate(mock_config)
        self.powerbi: PowerbiSource = PowerbiSource.create(
            mock_config["source"],
            OpenMetadata(self.config.workflowConfig.openMetadataServerConfig),
        )
        self.powerbi.context = TopologyContextManager(self.powerbi.topology)

    @pytest.mark.order(1)
    @patch.object(
        WorkspaceState,
        "find_dataset",
        return_value=MOCK_DATASET_FROM_WORKSPACE,
    )
    def test_parse_database_source(self, *_):
        # Test with valid redshift source
        result = self.powerbi._parse_redshift_source(MOCK_REDSHIFT_EXP)
        self.assertEqual(result, EXPECTED_REDSHIFT_RESULT)

        # Test with invalid redshift source
        result = self.powerbi._parse_redshift_source(MOCK_REDSHIFT_EXP_INVALID)
        self.assertEqual(result, None)

        # Test with invalid redshift source
        result = self.powerbi._parse_redshift_source(MOCK_REDSHIFT_EXP_INVALID_V2)
        self.assertEqual(result, None)

        # Test with valid snowflake source
        result = self.powerbi._parse_snowflake_source(MOCK_SNOWFLAKE_EXP, MOCK_DASHBOARD_DATA_MODEL)
        self.assertEqual(result, EXPECTED_SNOWFLAKE_RESULT)

        # Test with invalid snowflake source
        result = self.powerbi._parse_snowflake_source(MOCK_SNOWFLAKE_EXP_INVALID, MOCK_DASHBOARD_DATA_MODEL)
        self.assertEqual(result, None)

        result = self.powerbi._parse_snowflake_source(MOCK_SNOWFLAKE_EXP_V2, MOCK_DASHBOARD_DATA_MODEL)
        self.assertEqual(result, EXPECTED_SNOWFLAKE_RESULT_V2)

        test_snowflaek_query_expression = 'let\n    Source = Value.NativeQuery(Snowflake.Databases("dummy_host",(Warehouse)){[Name=(Database)]}[Data], "select * from "& Database &".""STG"".""STATIC_AOPANDLE""", null, [EnableFolding=true]),\n    #"Renamed Columns" = Table.RenameColumns(Source,{{"AOP_IMPRESSIONS", "AOP Impressions"}, {"AOP_ORDERS", "AOP Orders"}, {"AOP_SPEND", "AOP Spend"}, {"AOP_TOTAL_REV", "AOP Total Revenue"}, {"AOP_UNITS", "AOP Units"}, {"AOP_VISITS", "AOP Visits"}, {"LE_IMPRESSIONS", "LE Impressions"}, {"LE_ORDERS", "LE Orders"}, {"LE_SPEND", "LE Spend"}, {"LE_TOTAL_REV", "LE Total Revenue"}, {"LE_UNITS", "LE Units"}, {"LE_VISITS", "LE Visits"}, {"SITEID", "SiteID"}, {"COUNTRY", "Country"}, {"REGION", "Region"}, {"CHANNEL", "Channel"}, {"DATE", "Date"}, {"AOP_CONV", "AOP_Conv"}, {"LE_CONV", "LE_Conv"}}),\n    #"Changed Type" = Table.TransformColumnTypes(#"Renamed Columns",{{"SiteID", type text}, {"AOP Impressions", type number}, {"AOP Visits", type number}, {"AOP Orders", type number}, {"AOP Units", type number}, {"AOP Total Revenue", type number}, {"AOP Spend", type number}, {"AOP_Conv", type number}, {"AOP_UPT", type number}, {"AOP_ASP", type number}, {"AOP_AOV", type number}, {"AOP_CTR", type number}, {"LE Impressions", type number}, {"LE Visits", type number}, {"LE Orders", type number}, {"LE Units", type number}, {"LE Total Revenue", type number}, {"LE Spend", type number}, {"LE_Conv", type number}, {"LE_UPT", type number}, {"LE_ASP", type number}, {"LE_AOV", type number}, {"LE_CTR", type number}}),\n    #"Duplicated Column" = Table.DuplicateColumn(#"Changed Type", "Date", "Date - Copy"),\n    #"Split Column by Delimiter" = Table.SplitColumn(#"Duplicated Column", "Date - Copy", Splitter.SplitTextByDelimiter("-", QuoteStyle.None), {"Date - Copy.1", "Date - Copy.2", "Date - Copy.3"}),\n    #"Changed Type1" = Table.TransformColumnTypes(#"Split Column by Delimiter",{{"Date - Copy.1", type text}, {"Date - Copy.2", type text}, {"Date - Copy.3", type text}}),\n    #"Inserted Merged Column" = Table.AddColumn(#"Changed Type1", "Merged", each Text.Combine({[#"Date - Copy.1"], [#"Date - Copy.2"], [#"Date - Copy.3"]}, ""), type text),\n    #"Renamed Columns1" = Table.RenameColumns(#"Inserted Merged Column",{{"Merged", "DateKey"}}),\n    #"Removed Columns" = Table.RemoveColumns(#"Renamed Columns1",{"Date - Copy.1", "Date - Copy.2", "Date - Copy.3"}),\n    #"Added Custom" = Table.AddColumn(#"Removed Columns", "Brand", each "CROCS"),\n    #"Changed Type2" = Table.TransformColumnTypes(#"Added Custom",{{"Brand", type text}})\nin\n    #"Changed Type2"'
        result = self.powerbi._parse_snowflake_source(test_snowflaek_query_expression, MOCK_DASHBOARD_DATA_MODEL)
        # Test should parse the Snowflake query and extract table info
        self.assertIsNotNone(result)
        self.assertEqual(len(result), 1)
        result_table = result[0]
        self.assertEqual(result_table.get("schema"), "STG")
        self.assertEqual(result_table.get("table"), "STATIC_AOPANDLE")

        # Test with valid databricks native source
        result = self.powerbi._parse_databricks_source(
            MOCK_DATABRICKS_NATIVE_QUERY_EXP_WITH_EXPRESSION, MOCK_DASHBOARD_DATA_MODEL
        )
        self.assertEqual(result, EXPECTED_DATABRICKS_RESULT_WITH_EXPRESSION)

        result = self.powerbi._parse_databricks_source(MOCK_DATABRICKS_NATIVE_EXP, MOCK_DASHBOARD_DATA_MODEL)
        self.assertEqual(result, EXPECTED_DATABRICKS_RESULT)

        result = self.powerbi._parse_databricks_source(MOCK_DATABRICKS_NATIVE_QUERY_EXP, MOCK_DASHBOARD_DATA_MODEL)
        self.assertEqual(result, EXPECTED_DATABRICKS_RESULT)

        result = self.powerbi._parse_databricks_source(MOCK_DATABRICKS_EXP, MOCK_DASHBOARD_DATA_MODEL)
        self.assertEqual(result, EXPECTED_DATABRICKS_RESULT)

        result = self.powerbi._parse_databricks_source(MOCK_DATABRICKS_MULTICLOUD_EXP, MOCK_DASHBOARD_DATA_MODEL)
        self.assertEqual(result, EXPECTED_DATABRICKS_RESULT)

        result = self.powerbi._parse_databricks_source(
            MOCK_DATABRICKS_NATIVE_INVALID_QUERY_EXP, MOCK_DASHBOARD_DATA_MODEL
        )
        # sqlglot parses this sql and returns empty source list vs sqlfluff raising the error, hence adjusting test
        self.assertEqual(result, [])

        result = self.powerbi._parse_databricks_source(MOCK_DATABRICKS_NATIVE_INVALID_EXP, MOCK_DASHBOARD_DATA_MODEL)
        self.assertIsNone(result)

        # Test with valid BigQuery direct navigation source
        table = PowerBiTable(name="test_table")
        result = self.powerbi._parse_bigquery_source(MOCK_BIGQUERY_DIRECT_EXP, MOCK_DASHBOARD_DATA_MODEL, table)
        self.assertEqual(result, EXPECTED_BIGQUERY_DIRECT_RESULT)

        # Test with BigQuery direct navigation source (View)
        result = self.powerbi._parse_bigquery_source(MOCK_BIGQUERY_DIRECT_VIEW_EXP, MOCK_DASHBOARD_DATA_MODEL, table)
        self.assertEqual(result, EXPECTED_BIGQUERY_DIRECT_VIEW_RESULT)

        # Test with BigQuery Value.NativeQuery source
        result = self.powerbi._parse_bigquery_source(MOCK_BIGQUERY_NATIVE_QUERY_EXP, MOCK_DASHBOARD_DATA_MODEL, table)
        self.assertEqual(result, EXPECTED_BIGQUERY_NATIVE_QUERY_RESULT)

        # Test with BigQuery NativeQuery containing SQL comments and #(tab)
        result = self.powerbi._parse_bigquery_source(
            MOCK_BIGQUERY_NATIVE_QUERY_WITH_COMMENTS_EXP,
            MOCK_DASHBOARD_DATA_MODEL,
            table,
        )
        self.assertEqual(result, EXPECTED_BIGQUERY_NATIVE_QUERY_WITH_COMMENTS_RESULT)

        # Test with BigQuery NativeQuery with multiple CTEs
        result = self.powerbi._parse_bigquery_source(
            MOCK_BIGQUERY_NATIVE_QUERY_MULTI_CTE_EXP,
            MOCK_DASHBOARD_DATA_MODEL,
            table,
        )
        self.assertEqual(result, EXPECTED_BIGQUERY_NATIVE_QUERY_MULTI_CTE_RESULT)

        # Test with non-BigQuery expression returns None
        result = self.powerbi._parse_bigquery_source(MOCK_BIGQUERY_INVALID_EXP, MOCK_DASHBOARD_DATA_MODEL, table)
        self.assertIsNone(result)

        # Test with BigQuery NativeQuery followed by Table transforms
        result = self.powerbi._parse_bigquery_source(
            MOCK_BIGQUERY_NATIVE_QUERY_WITH_TRANSFORMS_EXP,
            MOCK_DASHBOARD_DATA_MODEL,
            table,
        )
        self.assertEqual(result, EXPECTED_BIGQUERY_NATIVE_QUERY_WITH_TRANSFORMS_RESULT)

        # Test with BigQuery NativeQuery containing block comments and commented-out source
        result = self.powerbi._parse_bigquery_source(
            MOCK_BIGQUERY_NATIVE_QUERY_BLOCK_COMMENTS_EXP,
            MOCK_DASHBOARD_DATA_MODEL,
            table,
        )
        self.assertEqual(result, EXPECTED_BIGQUERY_NATIVE_QUERY_BLOCK_COMMENTS_RESULT)

        # Test with BigQuery NativeQuery using fully-qualified backtick-quoted tables
        # e.g. `project.dataset.table` — parser returns "project.dataset" as schema,
        # which must be split into database and schema
        result = self.powerbi._parse_bigquery_source(
            MOCK_BIGQUERY_NATIVE_QUERY_FQN_BACKTICK_EXP,
            MOCK_DASHBOARD_DATA_MODEL,
            table,
        )
        self.assertEqual(result, EXPECTED_BIGQUERY_NATIVE_QUERY_FQN_BACKTICK_RESULT)

    @pytest.mark.order(2)
    @patch("metadata.ingestion.ometa.ometa_api.OpenMetadata.get_reference_by_email")
    def test_owner_ingestion(self, get_reference_by_email):
        # Mock responses for dashboard owners
        self.powerbi.metadata.get_reference_by_email.side_effect = [
            MOCK_USER_1_ENITYTY_REF_LIST,
            MOCK_USER_2_ENITYTY_REF_LIST,
        ]
        # Test dashboard owner ingestion
        dashboard = PowerBIDashboard.model_validate(MOCK_DASHBOARD_WITH_OWNERS)
        owner_ref = self.powerbi.get_owner_ref(dashboard)
        self.assertIsNotNone(owner_ref)
        self.assertEqual(len(owner_ref.root), 2)
        self.assertEqual(owner_ref.root[0].name, "John Doe")
        self.assertEqual(owner_ref.root[1].name, "Jane Smith")

        # Verify get_reference_by_email was called with correct emails
        self.powerbi.metadata.get_reference_by_email.assert_any_call("john.doe@example.com")
        self.powerbi.metadata.get_reference_by_email.assert_any_call("jane.smith@example.com")

        # Reset mock for dataset test
        self.powerbi.metadata.get_reference_by_email.reset_mock()
        self.powerbi.metadata.get_reference_by_email.side_effect = [MOCK_USER_1_ENITYTY_REF_LIST]

        # Test dataset owner ingestion
        dataset = Dataset.model_validate(MOCK_DATASET_WITH_OWNERS)
        owner_ref = self.powerbi.get_owner_ref(dataset)
        self.assertIsNotNone(owner_ref.root)
        self.assertEqual(len(owner_ref.root), 1)
        self.assertEqual(owner_ref.root[0].name, "John Doe")

        # Verify get_reference_by_email was called with correct email
        self.powerbi.metadata.get_reference_by_email.assert_called_once_with("john.doe@example.com")

        # Reset mock for no owners test
        self.powerbi.metadata.get_reference_by_email.reset_mock()

        # Test with no owners
        dashboard_no_owners = PowerBIDashboard.model_validate(
            {
                "id": "dashboard2",
                "displayName": "Test Dashboard 2",
                "webUrl": "https://test.com",
                "embedUrl": "https://test.com/embed",
                "tiles": [],
                "users": [],
            }
        )
        owner_ref = self.powerbi.get_owner_ref(dashboard_no_owners)
        self.assertIsNone(owner_ref)

        # Verify get_reference_by_email was not called when there are no owners
        self.powerbi.metadata.get_reference_by_email.assert_not_called()

        # Reset mock for invalid owners test
        self.powerbi.metadata.get_reference_by_email.reset_mock()
        # Test with invalid owners
        dashboard_invalid_owners = PowerBIDashboard.model_validate(
            {
                "id": "dashboard3",
                "displayName": "Test Dashboard 3",
                "webUrl": "https://test.com",
                "embedUrl": "https://test.com/embed",
                "tiles": [],
                "users": [
                    {
                        "displayName": "Kane Williams",
                        "emailAddress": "kane.williams@example.com",
                        "dashboardUserAccessRight": "Read",
                        "userType": "Member",
                    },
                ],
            }
        )
        owner_ref = self.powerbi.get_owner_ref(dashboard_invalid_owners)
        self.assertIsNone(owner_ref)

        # Verify get_reference_by_email was not called when there are no owners
        self.powerbi.metadata.get_reference_by_email.assert_not_called()

    @pytest.mark.order(3)
    def test_parse_table_info_from_source_exp(self):
        table = PowerBiTable(
            name="test_table",
            source=[PowerBITableSource(expression=MOCK_REDSHIFT_EXP)],
        )
        result = self.powerbi._parse_table_info_from_source_exp(table, MOCK_DASHBOARD_DATA_MODEL)
        self.assertEqual(result, EXPECTED_REDSHIFT_RESULT)

        # no source expression
        table = PowerBiTable(
            name="test_table",
            source=[PowerBITableSource(expression=None)],
        )
        result = self.powerbi._parse_table_info_from_source_exp(table, MOCK_DASHBOARD_DATA_MODEL)
        self.assertEqual(result, None)

        # no source
        table = PowerBiTable(
            name="test_table",
            source=[],
        )
        result = self.powerbi._parse_table_info_from_source_exp(table, MOCK_DASHBOARD_DATA_MODEL)
        self.assertEqual(result, None)

    @pytest.mark.order(4)
    @patch.object(
        WorkspaceState,
        "find_dataset",
        return_value=MOCK_DATASET_FROM_WORKSPACE_V2,
    )
    def test_parse_dataset_expressions(self, *_):
        # test with valid snowflake source but no
        # dataset expression value
        result = self.powerbi._parse_snowflake_source(MOCK_SNOWFLAKE_EXP_V2, MOCK_DASHBOARD_DATA_MODEL)
        result = result[0]
        self.assertIsNone(result["database"])
        self.assertIsNone(result["schema"])
        self.assertEqual(result["table"], "CUSTOMER_TABLE")

    @pytest.mark.order(5)
    @patch.object(OpenMetadata, "get_by_name", return_value=MOCK_DATAMODEL_ENTITY)
    @patch.object(fqn, "build", return_value="powerbi.dataflow_a")
    def test_upstream_dataflow_lineage(self, *_):
        MOCK_DATAMODEL_ENTITY_2 = DashboardDataModel(  # noqa: N806
            name="dummy_dataflow_id_b",
            id=uuid.uuid4(),
            dataModelType=DataModelType.PowerBIDataFlow.value,
            columns=[],
        )
        MOCK_DATAMODEL_2 = Dataflow(  # noqa: N806
            name="dataflow_b",
            objectId="dummy_dataflow_id_b",
            upstreamDataflows=[
                UpstreaDataflow(
                    targetDataflowId="dataflow_a",
                )
            ],
        )
        lineage_request = list(
            self.powerbi.create_dataflow_upstream_dataflow_lineage(MOCK_DATAMODEL_2, MOCK_DATAMODEL_ENTITY_2)
        )
        assert lineage_request[0].right is not None

    @pytest.mark.order(6)
    def test_include_owners_flag_enabled(self):
        """
        Test that when includeOwners is True, owner information is processed
        """
        # Mock the source config to have includeOwners = True
        self.powerbi.source_config.includeOwners = True

        # Test that owner information is processed when includeOwners is True
        self.assertTrue(self.powerbi.source_config.includeOwners)

        # Test with a dashboard that has owners
        dashboard_with_owners = PowerBIDashboard.model_validate(MOCK_DASHBOARD_WITH_OWNERS)

        # Mock the metadata.get_reference_by_email method to return different users for different emails
        with patch.object(self.powerbi.metadata, "get_reference_by_email") as mock_get_ref:

            def mock_get_ref_by_email(email):
                if email == "john.doe@example.com":
                    return EntityReferenceList(root=[EntityReference(id=uuid.uuid4(), name="John Doe", type="user")])
                elif email == "jane.smith@example.com":  # noqa: RET505
                    return EntityReferenceList(root=[EntityReference(id=uuid.uuid4(), name="Jane Smith", type="user")])
                return EntityReferenceList(root=[])

            mock_get_ref.side_effect = mock_get_ref_by_email

            # Test get_owner_ref with includeOwners = True
            result = self.powerbi.get_owner_ref(dashboard_with_owners)

            # Should return owner reference when includeOwners is True
            self.assertIsNotNone(result)
            self.assertEqual(len(result.root), 2)
            # Check that both owners are present
            owner_names = [owner.name for owner in result.root]
            self.assertIn("John Doe", owner_names)
            self.assertIn("Jane Smith", owner_names)

    @pytest.mark.order(7)
    def test_include_owners_flag_disabled(self):
        """
        Test that when includeOwners is False, owner information is not processed
        """
        # Mock the source config to have includeOwners = False
        self.powerbi.source_config.includeOwners = False

        # Test that owner information is not processed when includeOwners is False
        self.assertFalse(self.powerbi.source_config.includeOwners)

        # Test with a dashboard that has owners
        dashboard_with_owners = PowerBIDashboard.model_validate(MOCK_DASHBOARD_WITH_OWNERS)

        # Test get_owner_ref with includeOwners = False
        result = self.powerbi.get_owner_ref(dashboard_with_owners)

        # Should return None when includeOwners is False
        self.assertIsNone(result)

    @pytest.mark.order(8)
    def test_include_owners_flag_in_config(self):
        """
        Test that the includeOwners flag is properly set in the configuration
        """
        # Check that the mock configuration includes the includeOwners flag
        config = mock_config["source"]["sourceConfig"]["config"]
        self.assertIn("includeOwners", config)
        self.assertTrue(config["includeOwners"])

    @pytest.mark.order(9)
    def test_include_owners_flag_with_no_owners(self):
        """
        Test that when includeOwners is True but dashboard has no owners, returns None
        """
        # Mock the source config to have includeOwners = True
        self.powerbi.source_config.includeOwners = True

        # Create a dashboard with no owners
        dashboard_no_owners = PowerBIDashboard.model_validate(
            {
                "id": "dashboard_no_owners",
                "displayName": "Test Dashboard No Owners",
                "webUrl": "https://test.com",
                "embedUrl": "https://test.com/embed",
                "tiles": [],
                "users": [],  # No users/owners
            }
        )

        # Test get_owner_ref with no owners
        result = self.powerbi.get_owner_ref(dashboard_no_owners)

        # Should return None when there are no owners
        self.assertIsNone(result)

    @pytest.mark.order(10)
    def test_include_owners_flag_with_exception(self):
        """
        Test that when includeOwners is True but an exception occurs, it's handled gracefully
        """
        # Mock the source config to have includeOwners = True
        self.powerbi.source_config.includeOwners = True

        # Test with a dashboard that has owners
        dashboard_with_owners = PowerBIDashboard.model_validate(MOCK_DASHBOARD_WITH_OWNERS)

        # Mock the metadata.get_reference_by_email method to raise an exception
        with patch.object(
            self.powerbi.metadata,
            "get_reference_by_email",
            side_effect=Exception("API Error"),
        ):
            # Test get_owner_ref with exception
            result = self.powerbi.get_owner_ref(dashboard_with_owners)

            # Should return None when exception occurs
            self.assertIsNone(result)

    @pytest.mark.order(11)
    @patch.object(
        WorkspaceState,
        "find_dataset",
        return_value=MOCK_DATASET_FROM_WORKSPACE_V3,
    )
    def test_parse_dataset_expressions_v2(self, *_):
        # test with valid snowflake source but no
        # dataset expression value
        result = self.powerbi._parse_snowflake_source(MOCK_SNOWFLAKE_EXP_V3, MOCK_DASHBOARD_DATA_MODEL)
        result = result[0]
        self.assertEqual(result["database"], "MANUFACTURING_BUSINESS_DATA_PRODUCTS")
        self.assertEqual(result["schema"], "INVENTORY_BY_PURPOSE")
        self.assertEqual(result["table"], "CUSTOMER_TABLE")

    @patch.object(WorkspaceState, "find_dataset", return_value=MOCK_DATASET_WITH_QUERY_PARAMETERS)
    def test_snowflake_native_query_resolves_dataset_parameters(self, *_):
        expected = [{"database": "SALES_DB", "schema": "REPORTING", "table": "ORDERS_WEEKLY"}]
        for sql in (
            'select distinct * from  " & P_SNOWFLAKE_DB &"." & P_SNOWFLAKE_SCHEMA & ".ORDERS_WEEKLY where Period_Type<>\'WEEK\'',
            'select * from "&DBSchema&"ORDERS_WEEKLY',
        ):
            with self.subTest(sql=sql):
                result = self.powerbi._parse_snowflake_source(_snowflake_native_query(sql), MOCK_DASHBOARD_DATA_MODEL)
                self.assertEqual(result, expected)

    @patch.object(WorkspaceState, "find_dataset", return_value=MOCK_DATASET_WITH_QUERY_PARAMETERS)
    def test_snowflake_native_query_multiline_layout(self, *_):
        expression = (
            "let\n    Source =\n        Value.NativeQuery(\n            Snowflake.Databases(\n"
            '                "org" & P_SNOWFLAKE & "east1.snowflakecomputing.com", "WH"\n'
            '            ){[Name="SALES_DB"]}[Data],\n            "select * from " & DBSchema & "ORDERS_WEEKLY"  , null\n'
            "        )\nin\n    Source"
        )
        result = self.powerbi._parse_snowflake_source(expression, MOCK_DASHBOARD_DATA_MODEL)
        assert result == [{"database": "SALES_DB", "schema": "REPORTING", "table": "ORDERS_WEEKLY"}]

    @patch.object(WorkspaceState, "find_dataset", return_value=MOCK_DATASET_WITH_QUERY_PARAMETERS)
    def test_snowflake_native_query_unknown_parameter_stays_unresolved(self, *_):
        sql = 'select * from " & P_UNKNOWN & ".REPORTING.ORDERS_WEEKLY'
        result = self.powerbi._parse_snowflake_source(_snowflake_native_query(sql), MOCK_DASHBOARD_DATA_MODEL)
        assert result == [{"database": None, "schema": "REPORTING", "table": "ORDERS_WEEKLY"}]

    @patch.object(WorkspaceState, "find_dataset", return_value=MOCK_DATASET_WITH_QUERY_PARAMETERS)
    def test_snowflake_native_query_skips_commented_out_step(self, *_):
        old_step = _snowflake_native_query("select * from SALES_DB.REPORTING.ORDERS_OLD")
        expression = (
            f"/* {old_step} */\n// {old_step.splitlines()[1]}\n"
            f"{_snowflake_native_query('select * from SALES_DB.REPORTING.ORDERS_WEEKLY')}"
        )
        result = self.powerbi._parse_snowflake_source(expression, MOCK_DASHBOARD_DATA_MODEL)
        assert result == [{"database": "SALES_DB", "schema": "REPORTING", "table": "ORDERS_WEEKLY"}]

    @pytest.mark.order(12)
    def test_create_dataset_upstream_dataset_column_lineage(self):
        """
        Test column lineage creation between dataset and upstream dataset
        """
        upstream_entity = DashboardDataModel(
            name="upstream_dataset",
            id=uuid.uuid4(),
            dataModelType=DataModelType.PowerBIDataModel.value,
            columns=[
                Column(
                    name="orders",
                    dataType=DataType.STRUCT,
                    children=[
                        Column(
                            name="order_id",
                            dataType=DataType.INT,
                            fullyQualifiedName="service.upstream_dataset.orders.order_id",
                        ),
                        Column(
                            name="amount",
                            dataType=DataType.FLOAT,
                            fullyQualifiedName="service.upstream_dataset.orders.amount",
                        ),
                    ],
                ),
            ],
        )

        downstream_entity = DashboardDataModel(
            name="downstream_dataset",
            id=uuid.uuid4(),
            dataModelType=DataModelType.PowerBIDataModel.value,
            columns=[
                Column(
                    name="orders",
                    dataType=DataType.STRUCT,
                    children=[
                        Column(
                            name="order_id",
                            dataType=DataType.INT,
                            fullyQualifiedName="service.downstream_dataset.orders.order_id",
                        ),
                        Column(
                            name="amount",
                            dataType=DataType.FLOAT,
                            fullyQualifiedName="service.downstream_dataset.orders.amount",
                        ),
                    ],
                ),
            ],
        )

        result = self.powerbi._create_dataset_upstream_dataset_column_lineage(
            datamodel_entity=downstream_entity,
            upstream_dataset_entity=upstream_entity,
        )

        self.assertIsNotNone(result)
        self.assertEqual(len(result), 2)
        self.assertIsInstance(result[0], ColumnLineage)
        self.assertEqual(result[0].fromColumns[0].root, "service.upstream_dataset.orders.order_id")
        self.assertEqual(result[0].toColumn.root, "service.downstream_dataset.orders.order_id")

    @pytest.mark.order(13)
    def test_get_report_url(self):
        """
        The report url opens on the given page, and on the report itself without one
        """
        workspace_id = "test-workspace-123"
        dashboard_id = "test-dashboard-456"
        report_url = f"https://app.powerbi.com/groups/{workspace_id}/reports/{dashboard_id}"
        dashboard_details = PowerBIReport(id=dashboard_id, name="Test Report")

        assert (
            self.powerbi._get_report_url(workspace_id, dashboard_details, page_name="page1")
            == f"{report_url}/page1?experience=power-bi"
        )
        assert self.powerbi._get_report_url(workspace_id, dashboard_details) == f"{report_url}?experience=power-bi"

    @pytest.mark.order(14)
    def test_powerbi_report_description_parsing(self):
        """
        Test that PowerBIReport model correctly parses the description field
        from API responses, which is used in yield_dashboard for reports
        """
        report_id = "test-report-456"

        # Test with description present
        mock_response_with_description = {
            "id": report_id,
            "name": "Test Report",
            "datasetId": "dataset-789",
            "description": "Test report description",
        }

        result = PowerBIReport(**mock_response_with_description)

        assert result is not None
        assert result.id == report_id
        assert result.name == "Test Report"
        assert result.datasetId == "dataset-789"
        assert result.description == "Test report description"

        # Test with None description
        mock_response_no_description = {
            "id": report_id,
            "name": "Test Report Without Description",
            "datasetId": "dataset-789",
        }

        result = PowerBIReport(**mock_response_no_description)

        assert result is not None
        assert result.id == report_id
        assert result.name == "Test Report Without Description"
        assert result.description is None

        # Test with empty string description
        mock_response_empty_description = {
            "id": report_id,
            "name": "Test Report Empty Description",
            "datasetId": "dataset-789",
            "description": "",
        }

        result = PowerBIReport(**mock_response_empty_description)

        assert result is not None
        assert result.description == ""

    @pytest.mark.order(15)
    def test_paginate_project_filter_pattern_none(self):
        """
        Test _paginate_project_filter_pattern when filter_pattern is None
        Should return default filter pattern that includes all workspaces
        """
        result = self.powerbi._paginate_project_filter_pattern(None)

        self.assertEqual(len(result), 1)
        self.assertEqual(result[0].includes, [".*"])
        self.assertIsNone(result[0].excludes)

    @pytest.mark.order(16)
    def test_paginate_project_filter_pattern_only_excludes(self):
        """
        Test _paginate_project_filter_pattern with only exclude filters
        Should return the original filter pattern without pagination
        """
        filter_pattern = FilterPattern(excludes=["workspace1", "workspace2"])

        result = self.powerbi._paginate_project_filter_pattern(filter_pattern)

        self.assertEqual(len(result), 1)
        self.assertIsNone(result[0].includes)
        self.assertEqual(result[0].excludes, ["workspace1", "workspace2"])

    @pytest.mark.order(17)
    def test_paginate_project_filter_pattern_includes_under_limit(self):
        """
        Test _paginate_project_filter_pattern with include filters = 15
        Should return two batches
        """
        includes = [f"workspace{i}" for i in range(15)]
        filter_pattern = FilterPattern(includes=includes)

        result = self.powerbi._paginate_project_filter_pattern(filter_pattern)

        self.assertEqual(len(result), 2)
        self.assertEqual(result[0].includes, includes[:10])

    @pytest.mark.order(18)
    def test_paginate_project_filter_pattern_includes_at_limit(self):
        """
        Test _paginate_project_filter_pattern with exactly 20 include filters
        Should return two batches
        """
        includes = [f"workspace{i}" for i in range(20)]
        filter_pattern = FilterPattern(includes=includes)

        result = self.powerbi._paginate_project_filter_pattern(filter_pattern)

        self.assertEqual(len(result), 2)
        self.assertEqual(len(result[0].includes), 10)
        self.assertEqual(len(result[1].includes), 10)

    @pytest.mark.order(19)
    def test_paginate_project_filter_pattern_includes_over_limit(self):
        """
        Test _paginate_project_filter_pattern with include filters over the limit = 45
        Should paginate into multiple batches
        """
        includes = [f"workspace{i}" for i in range(45)]
        filter_pattern = FilterPattern(includes=includes)

        result = self.powerbi._paginate_project_filter_pattern(filter_pattern)

        self.assertEqual(len(result), 5)
        self.assertEqual(len(result[0].includes), 10)
        self.assertEqual(len(result[4].includes), 5)
        self.assertEqual(result[1].includes, includes[10:20])
        self.assertEqual(result[4].includes, includes[40:45])

    @pytest.mark.order(20)
    def test_paginate_project_filter_pattern_with_includes_and_excludes(self):
        """
        Test _paginate_project_filter_pattern with both includes and excludes
        Excludes should be preserved across all paginated batches
        """
        includes = [f"workspace{i}" for i in range(25)]
        excludes = ["excluded1", "excluded2"]
        filter_pattern = FilterPattern(includes=includes, excludes=excludes)

        result = self.powerbi._paginate_project_filter_pattern(filter_pattern)

        self.assertEqual(len(result), 3)
        self.assertEqual(len(result[0].includes), 10)
        self.assertEqual(len(result[2].includes), 5)
        self.assertEqual(result[0].excludes, excludes)
        self.assertEqual(result[1].excludes, excludes)

    @pytest.mark.order(21)
    def test_paginate_project_filter_pattern_empty_includes(self):
        """
        Test _paginate_project_filter_pattern with empty includes list
        Should return the original filter pattern
        """
        filter_pattern = FilterPattern(includes=[], excludes=["excluded1"])

        result = self.powerbi._paginate_project_filter_pattern(filter_pattern)

        self.assertEqual(len(result), 1)
        self.assertEqual(result[0].includes, [])
        self.assertEqual(result[0].excludes, ["excluded1"])

    @pytest.mark.order(22)
    def test_paginate_project_filter_pattern_large_batch(self):
        """
        Test _paginate_project_filter_pattern with a large number of includes
        Should correctly paginate into multiple batches
        """
        includes = [f"workspace{i}" for i in range(100)]
        filter_pattern = FilterPattern(includes=includes)

        result = self.powerbi._paginate_project_filter_pattern(filter_pattern)

        self.assertEqual(len(result), 10)
        for i in range(9):
            self.assertEqual(len(result[i].includes), 10)
        self.assertEqual(len(result[9].includes), 10)
        total_includes = sum(len(batch.includes) for batch in result)
        self.assertEqual(total_includes, 100)

    @pytest.mark.order(23)
    def test_table_name_fallback_when_source_expression_parsing_fails(self):
        """
        Test that when _parse_table_info_from_source_exp returns None,
        the _get_table_and_datamodel_lineage method falls back to using
        the PowerBI table name for lineage.
        """
        from unittest.mock import MagicMock

        table = PowerBiTable(
            name="my_powerbi_table",
            source=[],
            columns=[],
        )

        mock_table_entity = MagicMock()
        mock_table_entity.id = uuid.uuid4()
        mock_table_entity.fullyQualifiedName = "service.database.schema.my_powerbi_table"

        with (
            patch.object(self.powerbi, "_parse_table_info_from_source_exp", return_value=None),
            patch.object(
                self.powerbi.metadata,
                "search_in_any_service",
                return_value=mock_table_entity,
            ) as mock_search,
            patch.object(self.powerbi, "_get_column_lineage", return_value=[]),
            patch.object(self.powerbi, "_get_add_lineage_request") as mock_lineage_request,
        ):
            mock_lineage_request.return_value = MagicMock()

            list(
                self.powerbi._get_table_and_datamodel_lineage(
                    db_service_prefix=None,
                    table=table,
                    datamodel_entity=MOCK_DASHBOARD_DATA_MODEL,
                )
            )

            mock_search.assert_called_once()
            call_args = mock_search.call_args
            fqn_search_string = call_args.kwargs.get("fqn_search_string") or call_args[1].get("fqn_search_string")
            self.assertIn("my_powerbi_table", fqn_search_string)

    @pytest.mark.order(24)
    def test_table_name_fallback_with_valid_source_expression(self):
        """
        Test that when _parse_table_info_from_source_exp returns valid table info,
        the parsed table name is used instead of the PowerBI table name.
        """
        from unittest.mock import MagicMock

        table = PowerBiTable(
            name="powerbi_table_name",
            source=[PowerBITableSource(expression=MOCK_REDSHIFT_EXP)],
            columns=[],
        )

        mock_table_entity = MagicMock()
        mock_table_entity.id = uuid.uuid4()
        mock_table_entity.fullyQualifiedName = "service.dev.demo_dbt_jaffle.customers_clean"

        with (
            patch.object(
                self.powerbi.metadata,
                "search_in_any_service",
                return_value=mock_table_entity,
            ) as mock_search,
            patch.object(self.powerbi, "_get_column_lineage", return_value=[]),
            patch.object(self.powerbi, "_get_add_lineage_request") as mock_lineage_request,
        ):
            mock_lineage_request.return_value = MagicMock()

            list(
                self.powerbi._get_table_and_datamodel_lineage(
                    db_service_prefix=None,
                    table=table,
                    datamodel_entity=MOCK_DASHBOARD_DATA_MODEL,
                )
            )

            mock_search.assert_called_once()
            call_args = mock_search.call_args
            fqn_search_string = call_args.kwargs.get("fqn_search_string") or call_args[1].get("fqn_search_string")
            self.assertIn("customers_clean", fqn_search_string)
            self.assertNotIn("powerbi_table_name", fqn_search_string)

    def test_parse_table_info_from_directlake_entity_source(self):
        cases = [
            ("dim_customer", "silver", [{"schema": "silver", "table": "dim_customer", "unique_match": True}]),
            # lakehouse without schemas: the scan gives no schemaName
            ("dim_customer", None, [{"schema": None, "table": "dim_customer", "unique_match": True}]),
            ('ROW ( "_Ordre", 0 )', "silver", None),
            ("let Source = Foo.Bar(1) in Source", "silver", None),
            (
                MOCK_DATAFLOW_CATALOG_ACCESS_BLOCK,
                "silver",
                [{"database": "dw_datawarehouse", "schema": "dbo", "table": "DimAccounts"}],
            ),
        ]
        for expression, schema_name, expected in cases:
            with self.subTest(expression=expression, schema_name=schema_name):
                table = PowerBiTable(
                    name="Customer",
                    source=[PowerBITableSource(expression=expression, schemaName=schema_name)],
                )
                result = self.powerbi._parse_table_info_from_source_exp(table, MOCK_DASHBOARD_DATA_MODEL)
                assert result == expected

    def test_directlake_renamed_table_lineage_searches_source_table(self):
        table = PowerBiTable.model_validate(
            {
                "name": "Customer",
                "storageMode": "DirectLake",
                "columns": [{"name": "CustomerName", "dataType": "String", "isHidden": False, "columnType": "Data"}],
                "measures": [],
                "source": [{"expression": "dim_customer", "schemaName": "silver"}],
            }
        )

        source_table = MagicMock()
        cases = [([source_table], [source_table]), ([source_table, MagicMock()], [])]
        for search_result, expected_sources in cases:
            with (
                self.subTest(matches=len(search_result)),
                patch.object(self.powerbi.metadata, "search_in_any_service", return_value=search_result) as mock_search,
                patch.object(self.powerbi, "_get_column_lineage", return_value=[]),
                patch.object(self.powerbi, "_get_add_lineage_request") as mock_add_lineage,
            ):
                list(
                    self.powerbi._get_table_and_datamodel_lineage(
                        db_service_prefix=None,
                        table=table,
                        datamodel_entity=MOCK_DASHBOARD_DATA_MODEL,
                    )
                )

                assert mock_search.call_args.kwargs["fqn_search_string"] == "*.*.silver.dim_customer"
                assert mock_search.call_args.kwargs["fetch_multiple_entities"] is True
                assert [c.kwargs["from_entity"] for c in mock_add_lineage.call_args_list] == expected_sources

    def test_unresolved_table_lineage_logs_expression_and_search(self):
        """A debug log alone must say why a model table got no lineage, without asking for the scan"""
        datamodel = MOCK_DASHBOARD_DATA_MODEL.model_copy(update={"displayName": "Sales Model"})
        expression = 'let Source = AnalysisServices.Database("srv", "Model") in Source'
        long_expression = "let Source = " + "x" * 5000 + " in Source"
        cases = [
            (expression, expression),
            (long_expression, long_expression[:2000] + f"... ({len(long_expression)} chars)"),
        ]
        for source_expression, logged_expression in cases:
            table = PowerBiTable(name="Customer", source=[PowerBITableSource(expression=source_expression)])
            with (
                self.subTest(chars=len(source_expression)),
                patch.object(self.powerbi.metadata, "search_in_any_service", return_value=None),
                self.assertLogs("metadata.Ingestion", level="DEBUG") as logs,
            ):
                assert list(self.powerbi._get_table_and_datamodel_lineage(None, table, datamodel)) == []

            output = "\n".join(logs.output)
            assert (
                "No parser recognised the source of PowerBI table 'Customer' of data model "
                f"'Sales Model' [dummy_datamodel] (schemaName=None); expression: {logged_expression}"
            ) in output
            assert "No table in OpenMetadata matches *.*.*.Customer for PowerBI table 'Customer'" in output
            assert "GoogleBigQuery.Database not found" not in output

    @pytest.mark.order(25)
    def test_get_dataflow_column_info(self):
        """
        Test that _get_dataflow_column_info correctly extracts tables and columns
        from the dataflow export API response
        """
        dataflow_export = DataflowExportResponse(
            name="test_dataflow",
            description="Test dataflow description",
            version="1.0",
            entities=[
                DataflowEntity(
                    name="queryinsights exec_requests_history",
                    description="Query insights table",
                    attributes=[
                        DataflowEntityAttribute(
                            name="distributed_statement_id",
                            dataType="string",
                            description="Statement ID",
                        ),
                        DataflowEntityAttribute(
                            name="submit_time",
                            dataType="dateTime",
                        ),
                        DataflowEntityAttribute(
                            name="total_elapsed_time_ms",
                            dataType="int64",
                        ),
                    ],
                ),
                DataflowEntity(
                    name="Query",
                    description="",
                    attributes=[
                        DataflowEntityAttribute(
                            name="Column1",
                            dataType="string",
                        ),
                        DataflowEntityAttribute(
                            name="Column2",
                            dataType="string",
                        ),
                    ],
                ),
            ],
        )

        result = self.powerbi._get_dataflow_column_info(dataflow_export)

        self.assertIsNotNone(result)
        self.assertEqual(len(result), 2)

        first_table = result[0]
        self.assertEqual(first_table.name.root, "queryinsights exec_requests_history")
        self.assertEqual(first_table.dataType, DataType.TABLE)
        self.assertEqual(first_table.description.root, "Query insights table")
        self.assertEqual(len(first_table.children), 3)

        first_column = first_table.children[0]
        self.assertEqual(first_column.name.root, "distributed_statement_id")
        self.assertEqual(first_column.description.root, "Statement ID")

        second_table = result[1]
        self.assertEqual(second_table.name.root, "Query")
        self.assertEqual(len(second_table.children), 2)

    @pytest.mark.order(26)
    def test_get_dataflow_column_info_empty_entities(self):
        """
        Test that _get_dataflow_column_info handles empty entities list
        """
        dataflow_export = DataflowExportResponse(
            name="empty_dataflow",
            entities=[],
        )

        result = self.powerbi._get_dataflow_column_info(dataflow_export)

        self.assertIsNotNone(result)
        self.assertEqual(len(result), 0)

    @pytest.mark.order(27)
    def test_get_dataflow_column_info_entity_without_attributes(self):
        """
        Test that _get_dataflow_column_info handles entities without attributes
        """
        dataflow_export = DataflowExportResponse(
            name="dataflow_no_attrs",
            entities=[
                DataflowEntity(
                    name="EmptyTable",
                    description="Table with no columns",
                    attributes=[],
                ),
            ],
        )

        result = self.powerbi._get_dataflow_column_info(dataflow_export)

        self.assertIsNotNone(result)
        self.assertEqual(len(result), 1)
        self.assertEqual(result[0].name.root, "EmptyTable")
        self.assertEqual(len(result[0].children), 0)

    @pytest.mark.order(28)
    def test_get_dataset_ids_from_report_datasources(self):
        """
        Test that _get_dataset_ids_from_report_datasources extracts dataset IDs
        from the report datasources API response by parsing the
        connectionDetails.database field with pattern sobe_wowvirtualserver-{DATASET_ID}
        """
        from unittest.mock import MagicMock

        mock_api_client = MagicMock()
        self.powerbi.client = MagicMock()
        self.powerbi.client.api_client = mock_api_client

        mock_context = MagicMock()
        mock_context.workspace.id = "test-workspace-id"

        with patch.object(self.powerbi, "context") as mock_ctx:
            mock_ctx.get.return_value = mock_context

            mock_api_client.fetch_report_datasources.return_value = [
                Datasource(
                    name="TestDatasource",
                    datasourceType="AnalysisServices",
                    connectionDetails=DatasourceConnectionDetails(
                        server="pbiazure://api.powerbi.com/",
                        database="sobe_wowvirtualserver-45812303-926b-49b3-9eb2-8c8209acfaa2",
                    ),
                    datasourceId="3bb310b9-daee-4442-aa3a-f344038e17d8",
                    gatewayId="1ce5fe9c-93eb-410e-8cb8-05ec0b7f3ac6",
                ),
            ]

            result = self.powerbi._get_dataset_ids_from_report_datasources(report_id="test-report-id")

            self.assertEqual(len(result), 1)
            self.assertEqual(result[0], "45812303-926b-49b3-9eb2-8c8209acfaa2")
            mock_api_client.fetch_report_datasources.assert_called_once_with(
                group_id="test-workspace-id", report_id="test-report-id"
            )

            mock_api_client.fetch_report_datasources.return_value = [
                Datasource(
                    name="NoDB",
                    datasourceType="Web",
                    connectionDetails=DatasourceConnectionDetails(
                        server="https://example.com",
                        database=None,
                    ),
                ),
            ]

            result = self.powerbi._get_dataset_ids_from_report_datasources(report_id="test-report-id")
            self.assertEqual(result, [])

            mock_api_client.fetch_report_datasources.return_value = None
            result = self.powerbi._get_dataset_ids_from_report_datasources(report_id="test-report-id")
            self.assertEqual(result, [])

    @pytest.mark.order(29)
    def test_column_name_truncated_when_exceeding_max_length(self):
        """
        Test that column names longer than 256 characters are truncated
        and the full name is preserved in displayName
        """
        long_column_name = "A" * 300
        long_table_name = "B" * 300
        dataset = Dataset(
            id="test-dataset-id",
            name="test-dataset",
            tables=[
                PowerBiTable(
                    name=long_table_name,
                    columns=[
                        PowerBiColumns(
                            name=long_column_name,
                            dataType="string",
                        ),
                    ],
                ),
            ],
        )

        result = self.powerbi._get_column_info(dataset)

        assert len(result) == 1
        table_column = result[0]
        assert len(table_column.name.root) == 256
        assert table_column.name.root == long_table_name[:256]
        assert table_column.displayName == long_table_name

        child_column = table_column.children[0]
        assert len(child_column.name.root) == 256
        assert child_column.name.root == long_column_name[:256]
        assert child_column.displayName == long_column_name

    @pytest.mark.order(30)
    def test_parse_sql_source_pattern1_inline_query(self):
        """
        Pattern 1: Sql.Database("server", "db", [Query = "SQL"])
        """
        result = self.powerbi._parse_sql_source(MOCK_DATAFLOW_INLINE_QUERY_BLOCK)
        assert result is not None
        assert len(result) >= 1
        table_info = result[0]
        assert table_info["database"] == "DW_Integration"
        assert table_info["schema"] == "DataWarehouse"
        assert table_info["table"] == "v_FactUnitePurchases"

    @pytest.mark.order(31)
    def test_parse_sql_source_pattern2_native_query(self):
        """
        Pattern 2: Value.NativeQuery(Source, "SQL") with Sql.Database source
        """
        result = self.powerbi._parse_sql_source(MOCK_DATAFLOW_NATIVE_QUERY_BLOCK)
        assert result is not None
        assert len(result) >= 1
        table_info = result[0]
        assert table_info["database"] == "operationaldatastore"
        assert table_info["table"] == "AccountSalesForceProperties"

    @pytest.mark.order(32)
    def test_parse_sql_source_pattern3_catalog_access(self):
        """
        Pattern 3: Sql.Database("server", "db") + Source{[Schema="x", Item="y"]}[Data]
        """
        result = self.powerbi._parse_sql_source(MOCK_DATAFLOW_CATALOG_ACCESS_BLOCK)
        assert result is not None
        assert len(result) == 1
        assert result[0] == {
            "database": "dw_datawarehouse",
            "schema": "dbo",
            "table": "DimAccounts",
        }

    def test_parse_sql_source_postgresql_catalog_access(self):
        result = self.powerbi._parse_sql_source(MOCK_POSTGRESQL_CATALOG_ACCESS_BLOCK)
        assert result == [
            {
                "database": "dw",
                "schema": "mart_reporting_audience",
                "table": "rpt_fct_nfbca_view",
            }
        ]

    def test_parse_sql_source_postgresql_options_catalog_access(self):
        result = self.powerbi._parse_sql_source(MOCK_POSTGRESQL_OPTIONS_CATALOG_ACCESS_BLOCK)
        assert result == [{"database": "dw", "schema": "public", "table": "Accounts"}]

    def test_parse_sql_source_inline_query_uses_its_own_database(self):
        # The inline Query belongs to the second connector call, so its
        # tables resolve against that call's database, not the first
        # connector call in the block.
        block = (
            "Orders = let\n"
            '  A = Sql.Database("h", "dbA"),\n'
            '  B = Sql.Database("h", "dbB", [Query = "SELECT * FROM dbo.orders"])\n'
            "in\n"
            "  B;\r\n"
        )
        result = self.powerbi._parse_sql_source(block)
        assert result is not None
        assert len(result) == 1
        assert result[0]["database"] == "dbB"
        assert result[0]["schema"] == "dbo"
        assert result[0]["table"] == "orders"
        assert "unique_match" not in result[0]

    def test_parse_sql_source_inline_query_parameterised_database_is_unique_match(self):
        block = (
            "Orders = let\n"
            '  A = Sql.Database("h", "dbA"),\n'
            '  B = Sql.Database("h", DatabaseParam, [Query = "SELECT * FROM dbo.orders"])\n'
            "in\n"
            "  B;\r\n"
        )
        result = self.powerbi._parse_sql_source(block)
        assert result is not None
        assert result[0]["database"] is None
        assert result[0]["unique_match"] is True

    def test_parse_sql_source_mysql_inline_query_uses_its_own_database_as_schema(self):
        block = (
            "Accounts = let\n"
            '  A = MySql.Database("h", "dbA"),\n'
            '  B = MySql.Database("h", "dbB", [Query = "SELECT * FROM accounts"])\n'
            "in\n"
            "  B;\r\n"
        )
        result = self.powerbi._parse_sql_source(block)
        assert result is not None
        assert result[0]["database"] is None
        assert result[0]["schema"] == "dbB"
        assert result[0]["table"] == "accounts"

    def test_parse_sql_source_native_query_inline_connector_uses_its_own_database(self):
        for connector_args, expected_database in (
            ('"h", "dbB"', "dbB"),
            ('"h", "dbB" ', "dbB"),
            ('\n    "h",\n    "dbB"\n  ', "dbB"),
            ('"h", "dbB", [CommandTimeout=#duration(0,0,10,0)]', "dbB"),
            ("ServerParam, DatabaseParam", None),
        ):
            block = (
                "Accounts = let\n"
                '  A = PostgreSQL.Database("h", "dbA"),\n'
                f'  B = Value.NativeQuery(PostgreSQL.Database({connector_args}), "SELECT * FROM public.accounts")\n'
                "in\n"
                "  B;\r\n"
            )
            result = self.powerbi._parse_sql_source(block)
            assert result is not None
            assert result[0]["database"] == expected_database
            assert result[0]["schema"] == "public"
            assert result[0]["table"] == "accounts"
            if expected_database is None:
                assert result[0]["unique_match"] is True

    def test_parse_sql_source_native_query_computed_server_keeps_lineage(self):
        # Each connection argument stands on its own: a computed server
        # does not discard the literal database, and a computed
        # database is unknown rather than its first literal "dw".
        # Neither borrows the first connector call's database.
        for connector_args, expected_database in (
            ('"pg-" & Environment, "dw"', "dw"),
            ('"h", "dw" & Suffix', None),
        ):
            block = (
                "Accounts = let\n"
                '  A = PostgreSQL.Database("h", "dbA"),\n'
                f"  B = Value.NativeQuery(PostgreSQL.Database({connector_args}), "
                '"SELECT * FROM public.accounts")\n'
                "in\n"
                "  B;\r\n"
            )
            result = self.powerbi._parse_sql_source(block)
            assert result is not None
            assert result[0]["database"] == expected_database
            assert result[0]["schema"] == "public"
            assert result[0]["table"] == "accounts"
            if expected_database is None:
                assert result[0]["unique_match"] is True

    def test_parse_sql_source_uses_the_step_the_query_uses(self):
        # A commented-out or unused PostgreSQL step must not redirect
        # SQL Server lineage to its database: the connector comes from
        # the step the query or navigation actually uses.
        blocks = [
            (
                "Orders = let\n"
                '  // Old = PostgreSQL.Database("pg", "archive"),\n'
                '  Source = Sql.Database("srv", "dw"),\n'
                '  Orders = Value.NativeQuery(Source, "SELECT * FROM dbo.orders")\n'
                "in\n"
                "  Orders;\r\n"
            ),
            (
                "Orders = let\n"
                '  Old = PostgreSQL.Database("pg", "archive"),\n'
                '  Source = Sql.Database("srv", "dw"),\n'
                '  dbo_orders = Source{[Schema = "dbo", Item = "orders"]}[Data]\n'
                "in\n"
                "  dbo_orders;\r\n"
            ),
            (
                "Orders = let\n"
                '  Old = PostgreSQL.Database("pg", "archive"),\n'
                '  Source = Sql.Database("srv", "dw", [Query = "SELECT * FROM dbo.orders"])\n'
                "in\n"
                "  Source;\r\n"
            ),
        ]
        for block in blocks:
            result = self.powerbi._parse_sql_source(block)
            assert result is not None
            assert result[0]["database"] == "dw"
            assert result[0]["schema"] == "dbo"
            assert result[0]["table"] == "orders"

    def test_parse_sql_source_mysql_documented_spelling(self):
        # Power Query documents MySQL.Database; MySql.Database is the
        # spelling older expressions carry. Both resolve the same way.
        for connector in ("MySQL.Database", "MySql.Database"):
            block = (
                "Accounts = let\n"
                f'  Source = {connector}("mysqlhost", "dw"),\n'
                '  dw_Accounts = Source{[Schema = "dw", Item = "Accounts"]}[Data]\n'
                "in\n"
                "  dw_Accounts;\r\n"
            )
            result = self.powerbi._parse_sql_source(block)
            assert result == [{"database": None, "schema": "dw", "table": "Accounts", "unique_match": True}]

    def test_parse_sql_source_computed_arguments_keep_known_database(self):
        # A computed server keeps the literal database in every
        # pattern, and a computed database never resolves to the
        # partial literal it starts with.
        blocks = [
            (
                "Orders = let\n"
                '  Source = Sql.Database("srv-" & Environment, "dw", '
                '[Query = "SELECT * FROM dbo.orders"])\n'
                "in\n"
                "  Source;\r\n",
                "dw",
            ),
            (
                "Orders = let\n"
                '  Source = Sql.Database("srv", "dw" & Suffix),\n'
                '  dbo_orders = Source{[Schema = "dbo", Item = "orders"]}[Data]\n'
                "in\n"
                "  dbo_orders;\r\n",
                None,
            ),
        ]
        for block, expected_database in blocks:
            result = self.powerbi._parse_sql_source(block)
            assert result is not None
            assert result[0]["database"] == expected_database
            assert result[0]["table"] == "orders"
            if expected_database is None:
                assert result[0]["unique_match"] is True

    def test_parse_sql_source_postgresql_dotted_and_unqualified_schema(self):
        # A quoted "sales.eu" schema is one schema, not a database and
        # schema; an unqualified table names no schema, so it links
        # only on a unique match instead of the first across schemas.
        for query, expected_schema, unique in (
            ('SELECT * FROM ""sales.eu"".orders', "sales.eu", False),
            ("SELECT * FROM dw.sales.orders", "sales", False),
            ("SELECT * FROM orders", None, True),
        ):
            block = (
                "Orders = let\n"
                '  Source = PostgreSQL.Database("pghost", "dw"),\n'
                f'  Orders = Value.NativeQuery(Source, "{query}")\n'
                "in\n"
                "  Orders;\r\n"
            )
            result = self.powerbi._parse_sql_source(block)
            assert result is not None
            assert result[0]["database"] == "dw"
            assert result[0]["schema"] == expected_schema
            assert result[0]["table"] == "orders"
            assert ("unique_match" in result[0]) is unique

    def test_parse_sql_source_concatenated_sql_keeps_leading_literal(self):
        # Concatenated SQL still names its tables in the leading
        # literal, unlike a computed server or database argument.
        blocks = [
            (
                "Orders = let\n"
                '  Source = Sql.Database("srv", "dw", '
                '[Query = "SELECT * FROM dbo.orders " & WhereClause])\n'
                "in\n"
                "  Source;\r\n"
            ),
            (
                "Orders = let\n"
                '  Source = Sql.Database("srv", "dw"),\n'
                '  Orders = Value.NativeQuery(Source, "SELECT * FROM dbo.orders WHERE d >= "'
                ' & Text.From(StartDate) & " AND 1=1")\n'
                "in\n"
                "  Orders;\r\n"
            ),
        ]
        for block in blocks:
            result = self.powerbi._parse_sql_source(block)
            assert result is not None
            assert result[0]["database"] == "dw"
            assert result[0]["schema"] == "dbo"
            assert result[0]["table"] == "orders"

    def test_parse_sql_source_connector_call_in_text_literal_is_not_a_call(self):
        # A connector call named inside a text literal is not a call:
        # it must not skew the single-call fallback for a renamed
        # source step away from the one real connector call.
        block = (
            "Orders = let\n"
            '  Note = "PostgreSQL.Database(""pg"", ""archive"")",\n'
            '  Source = Sql.Database("srv", "dw"),\n'
            '  T = Renamed{[Schema = "dbo", Item = "orders"]}[Data]\n'
            "in\n"
            "  T;\r\n"
        )
        result = self.powerbi._parse_sql_source(block)
        assert result == [{"database": "dw", "schema": "dbo", "table": "orders"}]

        # A Query field nested in a sub-record is not the connector's
        # query either
        block = (
            "Orders = let\n"
            '  Source = Sql.Database("srv", "dw", [Options = [Query = "SELECT * FROM archive.orders"], '
            'Query = "SELECT * FROM dbo.orders"])\n'
            "in\n"
            "  Source;\r\n"
        )
        result = self.powerbi._parse_sql_source(block)
        assert result is not None
        assert result[0]["database"] == "dw"
        assert result[0]["schema"] == "dbo"
        assert result[0]["table"] == "orders"

    def test_parse_sql_source_result_expression_containing_in(self):
        # An ``in`` in the result expression is not the let/in
        # separator: the reachable step still wins over an unused one.
        block = (
            "Orders = let\n"
            '  Old = PostgreSQL.Database("pg", "archive"),\n'
            '  OldT = Old{[Schema = "public", Item = "orders"]}[Data],\n'
            '  Source = Sql.Database("srv", "dw"),\n'
            '  T = Source{[Schema = "dbo", Item = "orders"]}[Data]\n'
            "in\n"
            '  Table.SelectRows(T, each [status] in {"a"});\r\n'
        )
        result = self.powerbi._parse_sql_source(block)
        assert result == [{"database": "dw", "schema": "dbo", "table": "orders"}]

    def test_parse_sql_source_postgresql_mixed_quoted_and_unquoted_dotted_schema(self):
        # Quoting is judged per reference: "sales.eu" is one schema in
        # the connector database, while unquoted sales.eu names the
        # sales catalog and eu schema, in the same query.
        block = (
            "Orders = let\n"
            '  Source = PostgreSQL.Database("pghost", "dw"),\n'
            '  Orders = Value.NativeQuery(Source, "SELECT * FROM ""sales.eu"".orders '
            'JOIN sales.eu.customers ON 1=1")\n'
            "in\n"
            "  Orders;\r\n"
        )
        result = self.powerbi._parse_sql_source(block)
        assert result is not None
        by_table = {table["table"]: table for table in result}
        assert by_table["orders"]["database"] == "dw"
        assert by_table["orders"]["schema"] == "sales.eu"
        assert by_table["customers"]["database"] == "sales"
        assert by_table["customers"]["schema"] == "eu"

    def test_parse_sql_source_postgresql_three_part_name(self):
        # An unquoted catalog.schema.table resolves even when the
        # connector database is a parameter or differs only in case.
        for database_arg in ("DbParam", '"DW"'):
            block = (
                "Orders = let\n"
                f'  Source = PostgreSQL.Database("pghost", {database_arg}),\n'
                '  Orders = Value.NativeQuery(Source, "SELECT * FROM dw.sales.orders")\n'
                "in\n"
                "  Orders;\r\n"
            )
            result = self.powerbi._parse_sql_source(block)
            assert result is not None
            assert result[0]["database"].lower() == "dw"
            assert result[0]["schema"] == "sales"
            assert result[0]["table"] == "orders"

    def test_parse_sql_source_result_expression_and_direct_navigation(self):
        blocks = [
            (
                "Orders = let\n"
                '  Old = PostgreSQL.Database("pg", "archive"),\n'
                '  OldT = Old{[Schema = "public", Item = "orders"]}[Data],\n'
                '  Source = Sql.Database("srv", "dw"),\n'
                '  T = Source{[Schema = "dbo", Item = "orders"]}[Data]\n'
                "in\n"
                "  Table.Buffer(T);\r\n"
            ),
            ('Orders = let\n  T = Sql.Database("srv", "dw"){[Schema = "dbo", Item = "orders"]}[Data]\nin\n  T;\r\n'),
        ]
        for block in blocks:
            result = self.powerbi._parse_sql_source(block)
            assert result == [{"database": "dw", "schema": "dbo", "table": "orders"}]

    def test_parse_sql_source_postgresql_inline_query(self):
        result = self.powerbi._parse_sql_source(MOCK_POSTGRESQL_INLINE_QUERY_BLOCK)
        assert result is not None
        assert result[0]["database"] == "dw"
        assert result[0]["schema"] == "mart_reporting_audience"
        assert result[0]["table"] == "rpt_fct_nfbca_view"

    def test_parse_sql_source_postgresql_native_query(self):
        result = self.powerbi._parse_sql_source(MOCK_POSTGRESQL_NATIVE_QUERY_BLOCK)
        assert result is not None
        assert result[0]["database"] == "dw"
        assert result[0]["schema"] == "public"
        assert result[0]["table"] == "accounts"

    def test_parse_sql_source_parameterised_sql_native_query(self):
        block = (
            "Orders = let\n"
            '  Source = Sql.Database(ServerParam, "dw"),\n'
            '  Orders = Value.NativeQuery(Source, "SELECT * FROM dbo.Orders")\n'
            "in\n"
            "  Orders;\r\n"
        )
        result = self.powerbi._parse_sql_source(block)
        assert result is not None
        assert result[0]["database"] == "dw"
        assert result[0]["schema"] == "dbo"
        assert result[0]["table"] == "Orders"

    def test_parse_sql_source_parameterised_postgresql_catalog_access(self):
        block = (
            "Accounts = let\n"
            "  Source = PostgreSQL.Database(ServerParam, DatabaseParam),\n"
            '  public_Accounts = Source{[Schema = "public", Item = "Accounts"]}[Data]\n'
            "in\n"
            "  public_Accounts;\r\n"
        )
        result = self.powerbi._parse_sql_source(block)
        assert result == [{"database": None, "schema": "public", "table": "Accounts", "unique_match": True}]

    def test_parse_sql_source_mysql_catalog_access(self):
        block = (
            "Accounts = let\n"
            '  Source = MySql.Database("mysqlhost", "dw"),\n'
            '  dw_Accounts = Source{[Schema = "dw", Item = "Accounts"]}[Data]\n'
            "in\n"
            "  dw_Accounts;\r\n"
        )
        result = self.powerbi._parse_sql_source(block)
        # The MySQL database "dw" is an OpenMetadata schema, not a
        # database, so it must not be matched as the database.
        assert result == [{"database": None, "schema": "dw", "table": "Accounts", "unique_match": True}]

    def test_parse_sql_source_mysql_native_query(self):
        # Unqualified tables take the connector database as their
        # schema; an explicit qualifier wins over it.
        for query, expected_schema in (
            ("SELECT * FROM accounts", "dw"),
            ("SELECT * FROM dw.accounts", "dw"),
            ("SELECT * FROM other.accounts", "other"),
        ):
            block = (
                "Accounts = let\n"
                '  Source = MySql.Database("mysqlhost", "dw"),\n'
                f'  Accounts = Value.NativeQuery(Source, "{query}")\n'
                "in\n"
                "  Accounts;\r\n"
            )
            result = self.powerbi._parse_sql_source(block)
            assert result is not None
            assert result[0]["database"] is None
            assert result[0]["schema"] == expected_schema
            assert result[0]["table"] == "accounts"
            assert result[0]["unique_match"] is True

    def test_parse_sql_source_mysql_inline_query(self):
        block = (
            "Accounts = let\n"
            '  Source = MySql.Database("mysqlhost", "dw", [Query = "SELECT * FROM accounts"])\n'
            "in\n"
            "  Source;\r\n"
        )
        result = self.powerbi._parse_sql_source(block)
        assert result is not None
        assert result[0]["database"] is None
        assert result[0]["schema"] == "dw"
        assert result[0]["table"] == "accounts"

    def test_parse_sql_source_dialect_follows_connector(self):
        mock_table = MagicMock()
        mock_table.raw_name = "accounts"
        mock_table.schema.raw_name = "public"
        mock_parser = MagicMock()
        mock_parser.source_tables = [mock_table]
        mysql_native_block = (
            "Accounts = let\n"
            '  Source = MySql.Database("mysqlhost", "dw"),\n'
            '  Accounts = Value.NativeQuery(Source, "SELECT * FROM dw.accounts")\n'
            "in\n"
            "  Accounts;\r\n"
        )
        cases = [
            (MOCK_POSTGRESQL_NATIVE_QUERY_BLOCK, Dialect.POSTGRES),
            (MOCK_DATAFLOW_NATIVE_QUERY_BLOCK, Dialect.TSQL),
            (mysql_native_block, Dialect.MYSQL),
        ]
        for block, dialect in cases:
            with patch(
                "metadata.ingestion.source.dashboard.powerbi.metadata.LineageParser",
                return_value=mock_parser,
            ) as mock_lineage_parser:
                result = self.powerbi._parse_sql_source(block)
            assert result is not None
            assert mock_lineage_parser.call_args.kwargs["dialect"] == dialect

    def test_parse_sql_source_postgresql_quoted_step_native_query(self):
        block = (
            "Accounts = let\n"
            '  Source = PostgreSQL.Database("pghost", "dw"),\n'
            '  Accounts = Value.NativeQuery(#"PostgreSQL Source", "SELECT * FROM public.accounts")\n'
            "in\n"
            "  Accounts;\r\n"
        )
        result = self.powerbi._parse_sql_source(block)
        assert result is not None
        assert result[0]["database"] == "dw"
        assert result[0]["table"] == "accounts"

    def test_parse_sql_source_postgresql_inline_connector_native_query(self):
        block = (
            "Accounts = let\n"
            "  Accounts = Value.NativeQuery("
            'PostgreSQL.Database("pghost", "dw", [CommandTimeout = #duration(0, 0, 5, 0)]), '
            '"SELECT * FROM public.accounts")\n'
            "in\n"
            "  Accounts;\r\n"
        )
        result = self.powerbi._parse_sql_source(block)
        assert result is not None
        assert result[0]["database"] == "dw"
        assert result[0]["table"] == "accounts"

    def test_parse_table_info_from_postgresql_source_exp(self):
        table = PowerBiTable(
            name="rpt_fct_nfbca_view",
            source=[PowerBITableSource(expression=MOCK_POSTGRESQL_CATALOG_ACCESS_BLOCK)],
        )
        result = self.powerbi._parse_table_info_from_source_exp(table, MOCK_DASHBOARD_DATA_MODEL)
        assert result == [
            {
                "database": "dw",
                "schema": "mart_reporting_audience",
                "table": "rpt_fct_nfbca_view",
            }
        ]

    @pytest.mark.order(33)
    def test_parse_sql_source_non_sql(self):
        """
        Non-SQL sources (PowerPlatform.Dataflows) should return None
        """
        result = self.powerbi._parse_sql_source(MOCK_DATAFLOW_NON_SQL_BLOCK)
        assert result is None

    @pytest.mark.order(34)
    def test_parse_sql_source_computed_query(self):
        """
        Computed queries without Sql.Database should return None
        """
        result = self.powerbi._parse_sql_source(MOCK_DATAFLOW_COMPUTED_BLOCK)
        assert result is None

    @pytest.mark.order(35)
    def test_parse_dataflow_m_document_full(self):
        """
        Test full M document parsing with loadEnabled filtering.
        Should extract: Accounts (pattern 3), BookToBill_Unite (pattern 1),
        AccountSalesForceProperties (pattern 2).
        Should skip: Channel Group Mapping(Sharepoint) (no loadEnabled),
        AOP by MRR (computed, no Sql.Database).
        """
        result = self.powerbi._parse_dataflow_m_document(MOCK_DATAFLOW_EXPORT)
        assert result is not None
        entity_names = [r["entity_name"] for r in result]

        assert "Accounts" in entity_names
        assert "BookToBill_Unite" in entity_names
        assert "AccountSalesForceProperties" in entity_names
        assert "Channel Group Mapping(Sharepoint)" not in entity_names
        assert "AOP by MRR" not in entity_names

        accounts_entry = next(r for r in result if r["entity_name"] == "Accounts")
        assert accounts_entry["tables"][0]["schema"] == "dbo"
        assert accounts_entry["tables"][0]["table"] == "DimAccounts"
        assert accounts_entry["sql"] is None

        booktobill_entry = next(r for r in result if r["entity_name"] == "BookToBill_Unite")
        assert booktobill_entry["tables"][0]["database"] == "DW_Integration"
        assert booktobill_entry["sql"] is not None

    @pytest.mark.order(36)
    def test_parse_dataflow_m_document_no_mashup(self):
        """
        Dataflow export with no mashup should return empty list
        """
        result = self.powerbi._parse_dataflow_m_document(MOCK_DATAFLOW_EXPORT_NO_MASHUP)
        assert result == []

    @pytest.mark.order(37)
    def test_parse_dataflow_m_document_empty_document(self):
        """
        Dataflow export with empty document should return empty list
        """
        result = self.powerbi._parse_dataflow_m_document(MOCK_DATAFLOW_EXPORT_EMPTY_DOC)
        assert result == []

    @pytest.mark.order(38)
    def test_parse_dataflow_m_document_load_enabled_filtering(self):
        """
        Test that entities without loadEnabled=true are filtered out
        """
        doc = "section Section1;\r\nshared " + MOCK_DATAFLOW_CATALOG_ACCESS_BLOCK
        queries_metadata_disabled = {
            "Accounts": {
                "queryId": "q1",
                "queryName": "Accounts",
                "loadEnabled": False,
            },
        }
        export = DataflowExportResponse(
            name="TestDataflow",
            entities=[],
            **{
                "pbi:mashup": DataflowMashup(
                    document=doc,
                    queriesMetadata=queries_metadata_disabled,
                )
            },
        )
        result = self.powerbi._parse_dataflow_m_document(export)
        assert result == []

    @pytest.mark.order(39)
    def test_extract_tables_from_sql_with_powerbi_special_chars(self):
        """
        Test SQL extraction with PowerBI special characters #(lf), #(tab), ""
        """
        result = self.powerbi._extract_tables_from_sql(
            "SELECT [AccountID]#(lf)FROM [DW_Integration].[DataWarehouse].[v_FactUnitePurchases]#(lf)where IsDeleted = 0",
            "dw_integration",
            "dwsql",
        )
        assert result is not None
        assert len(result) >= 1
        tables = [t["table"] for t in result]
        assert "v_FactUnitePurchases" in tables

    @pytest.mark.order(40)
    def test_extract_tables_from_sql_empty(self):
        """
        Test SQL extraction with empty SQL
        """
        result = self.powerbi._extract_tables_from_sql("", "db", "server")
        assert result is None

    @pytest.mark.order(40)
    def test_extract_tables_from_sql_line_comment_ends_at_its_line(self):
        """
        A -- comment must only comment out its own #(lf)-separated line,
        not every table referenced after it.
        """
        result = self.powerbi._extract_tables_from_sql(
            "SELECT yr.res_id,--some comment#(lf)  yr.res_periodTo#(lf)"
            "FROM yachtReservation yr#(lf)"
            "LEFT JOIN V_reservationSubCategory  vrsc ON vrsc.res_id = yr.res_id",
            "MyDb",
            "server",
        )
        assert result is not None
        tables = {t["table"] for t in result}
        assert tables == {"yachtReservation", "V_reservationSubCategory"}

        result = self.powerbi._extract_tables_from_sql(
            "WITH cte AS (SELECT id FROM dbo.first_table) -- first CTE#(lf)"
            "SELECT * FROM cte#(lf)"
            "JOIN dbo.second_table s ON s.id = cte.id",
            "MyDb",
            "server",
        )
        assert result is not None
        tables = {t["table"] for t in result}
        assert tables == {"first_table", "second_table"}

    @pytest.mark.order(40)
    def test_extract_tables_from_sql_keeps_dashes_in_string_literals(self):
        """
        `--` inside a string literal is not a comment
        """
        with patch(
            "metadata.ingestion.source.dashboard.powerbi.metadata.LineageParser",
            wraps=LineageParser,
        ) as parser_spy:
            result = self.powerbi._extract_tables_from_sql(
                "SELECT id#(lf)FROM orders#(lf)WHERE note = 'a--b'#(lf)  AND status = 1",
                "MyDb",
                "server",
            )
        assert result is not None
        assert {t["table"] for t in result} == {"orders"}
        assert "'a--b'" in parser_spy.call_args.args[0]

    @pytest.mark.order(40)
    def test_extract_tables_from_sql_keeps_dashes_in_bracketed_identifiers(self):
        """
        `--` inside a [bracketed identifier] is not a comment
        """
        with patch(
            "metadata.ingestion.source.dashboard.powerbi.metadata.LineageParser",
            wraps=LineageParser,
        ) as parser_spy:
            result = self.powerbi._extract_tables_from_sql(
                "SELECT [a--b]#(lf)FROM dbo.orders",
                "MyDb",
                "server",
            )
        assert result is not None
        assert {t["table"] for t in result} == {"orders"}
        assert "[a--b]" in parser_spy.call_args.args[0]

    @pytest.mark.order(40)
    def test_extract_tables_from_sql_keeps_dashes_in_block_comments(self):
        """
        `--` inside a /* block comment */ does not hide the rest of the query
        """
        result = self.powerbi._extract_tables_from_sql(
            "SELECT o.id#(lf)FROM dbo.orders o /* -- legacy */#(lf)JOIN dbo.customers c ON c.id = o.customer_id",
            "MyDb",
            "server",
        )
        assert result is not None
        assert {t["table"] for t in result} == {"orders", "customers"}

    @pytest.mark.order(41)
    def test_create_dataflow_table_lineage(self):
        """
        Test end-to-end dataflow table lineage creation
        """
        from unittest.mock import MagicMock

        mock_table_entity = MagicMock()
        mock_table_entity.id = uuid.uuid4()
        mock_table_entity.fullyQualifiedName = "sql_service.dw_datawarehouse.dbo.DimAccounts"
        mock_table_entity.columns = [
            Column(
                name="AccountKey",
                dataType=DataType.INT,
                fullyQualifiedName="sql_service.dw_datawarehouse.dbo.DimAccounts.AccountKey",
            ),
        ]

        mock_datamodel_entity = DashboardDataModel(
            name="test_dataflow_id",
            id=uuid.uuid4(),
            dataModelType=DataModelType.PowerBIDataFlow.value,
            columns=[
                Column(
                    name="Accounts",
                    dataType=DataType.TABLE,
                    children=[
                        Column(
                            name="AccountKey",
                            dataType=DataType.INT,
                            fullyQualifiedName="service.test_dataflow_id.Accounts.AccountKey",
                        ),
                        Column(
                            name="AccountID",
                            dataType=DataType.INT,
                            fullyQualifiedName="service.test_dataflow_id.Accounts.AccountID",
                        ),
                    ],
                ),
            ],
        )

        mock_datamodel = Dataflow(
            name="DimensionTables",
            objectId="test_dataflow_id",
        )

        with (
            patch.object(
                self.powerbi.metadata,
                "search_in_any_service",
                return_value=mock_table_entity,
            ) as mock_search,
            patch.object(self.powerbi, "_get_add_lineage_request") as mock_lineage_request,
        ):
            mock_lineage_request.return_value = MagicMock()

            results = list(
                self.powerbi.create_dataflow_table_lineage(
                    datamodel=mock_datamodel,
                    datamodel_entity=mock_datamodel_entity,
                    dataflow_export=MOCK_DATAFLOW_EXPORT,
                    db_service_prefix=None,
                )
            )

            assert len(results) > 0
            assert mock_search.call_count >= 1
            assert mock_lineage_request.call_count >= 1

    def test_create_dataflow_table_lineage_ambiguous_unique_match_creates_no_edge(self):
        # A unique_match source whose schema.table matches more than one
        # table gets no lineage edge instead of the first hit
        mock_datamodel = Dataflow(name="Accounts", objectId="test_dataflow_id")
        mock_datamodel_entity = DashboardDataModel(
            name="test_dataflow_id",
            id=uuid.uuid4(),
            dataModelType=DataModelType.PowerBIDataFlow.value,
            columns=[],
        )
        parsed_entities = [
            {
                "entity_name": "Accounts",
                "tables": [{"database": None, "schema": "public", "table": "Accounts", "unique_match": True}],
                "sql": None,
            }
        ]
        with (
            patch.object(self.powerbi, "_parse_dataflow_m_document", return_value=parsed_entities),
            patch.object(
                self.powerbi.metadata,
                "search_in_any_service",
                return_value=[MagicMock(), MagicMock()],
            ) as mock_search,
            patch.object(self.powerbi, "_get_add_lineage_request") as mock_lineage_request,
        ):
            results = list(
                self.powerbi.create_dataflow_table_lineage(
                    datamodel=mock_datamodel,
                    datamodel_entity=mock_datamodel_entity,
                    dataflow_export=MOCK_DATAFLOW_EXPORT_NO_MASHUP,
                    db_service_prefix=None,
                )
            )
        assert results == []
        assert mock_search.call_args.kwargs["fetch_multiple_entities"] is True
        mock_lineage_request.assert_not_called()

    @pytest.mark.order(42)
    def test_create_dataflow_table_lineage_no_parsed_entities(self):
        """
        Test that lineage creation returns empty when no entities are parsed
        """
        mock_datamodel = Dataflow(
            name="EmptyDataflow",
            objectId="empty_id",
        )
        mock_datamodel_entity = DashboardDataModel(
            name="empty_id",
            id=uuid.uuid4(),
            dataModelType=DataModelType.PowerBIDataFlow.value,
            columns=[],
        )

        results = list(
            self.powerbi.create_dataflow_table_lineage(
                datamodel=mock_datamodel,
                datamodel_entity=mock_datamodel_entity,
                dataflow_export=MOCK_DATAFLOW_EXPORT_NO_MASHUP,
                db_service_prefix=None,
            )
        )
        assert results == []

    @pytest.mark.order(43)
    def test_get_dataflow_column_lineage(self):
        """
        Test column lineage matching between database table and dataflow entity
        """
        from unittest.mock import MagicMock

        mock_table_entity = MagicMock()
        mock_table_entity.columns = [
            Column(
                name="AccountKey",
                dataType=DataType.INT,
                fullyQualifiedName="service.db.schema.DimAccounts.AccountKey",
            ),
            Column(
                name="AccountID",
                dataType=DataType.INT,
                fullyQualifiedName="service.db.schema.DimAccounts.AccountID",
            ),
            Column(
                name="UnmatchedCol",
                dataType=DataType.VARCHAR,
                fullyQualifiedName="service.db.schema.DimAccounts.UnmatchedCol",
            ),
        ]

        mock_datamodel_entity = DashboardDataModel(
            name="test_dataflow_id",
            id=uuid.uuid4(),
            dataModelType=DataModelType.PowerBIDataFlow.value,
            columns=[
                Column(
                    name="Accounts",
                    dataType=DataType.TABLE,
                    children=[
                        Column(
                            name="AccountKey",
                            dataType=DataType.INT,
                            fullyQualifiedName="svc.test_dataflow_id.Accounts.AccountKey",
                        ),
                        Column(
                            name="AccountID",
                            dataType=DataType.INT,
                            fullyQualifiedName="svc.test_dataflow_id.Accounts.AccountID",
                        ),
                    ],
                ),
            ],
        )

        result = self.powerbi._get_dataflow_column_lineage(
            table_entity=mock_table_entity,
            datamodel_entity=mock_datamodel_entity,
            entity_name="Accounts",
            entity_attributes=["AccountKey", "AccountID"],
        )

        assert len(result) == 2
        assert all(isinstance(cl, ColumnLineage) for cl in result)
        from_cols = [cl.fromColumns[0].root for cl in result]
        assert "service.db.schema.DimAccounts.AccountKey" in from_cols
        assert "service.db.schema.DimAccounts.AccountID" in from_cols

    @pytest.mark.order(44)
    def test_get_dataflow_column_lineage_no_matches(self):
        """
        Test column lineage when no columns match
        """
        from unittest.mock import MagicMock

        mock_table_entity = MagicMock()
        mock_table_entity.columns = [
            Column(
                name="SomeOtherCol",
                dataType=DataType.INT,
                fullyQualifiedName="service.db.schema.Table.SomeOtherCol",
            ),
        ]

        mock_datamodel_entity = DashboardDataModel(
            name="test_dataflow_id",
            id=uuid.uuid4(),
            dataModelType=DataModelType.PowerBIDataFlow.value,
            columns=[
                Column(
                    name="Accounts",
                    dataType=DataType.TABLE,
                    children=[
                        Column(
                            name="AccountKey",
                            dataType=DataType.INT,
                            fullyQualifiedName="svc.test_dataflow_id.Accounts.AccountKey",
                        ),
                    ],
                ),
            ],
        )

        result = self.powerbi._get_dataflow_column_lineage(
            table_entity=mock_table_entity,
            datamodel_entity=mock_datamodel_entity,
            entity_name="Accounts",
            entity_attributes=["AccountKey"],
        )

        assert result == []

    @pytest.mark.order(45)
    def test_parse_dataflow_m_document_quoted_entity_names(self):
        """
        Test that quoted entity names like #"Channel Categories" are parsed correctly
        """
        doc = (
            "section Section1;\r\n"
            'shared #"Channel Categories" = let\n'
            '  Source = Sql.Database("dwsql", "dw_datawarehouse"),\n'
            '  dbo_DimChannels = Source{[Schema = "dbo", Item = "DimChannels"]}[Data]\n'
            "in\n"
            "  dbo_DimChannels;\r\n"
        )
        queries_metadata = {
            "Channel Categories": {
                "queryId": "q1",
                "queryName": "Channel Categories",
                "loadEnabled": True,
            },
        }
        export = DataflowExportResponse(
            name="TestDataflow",
            entities=[],
            **{
                "pbi:mashup": DataflowMashup(
                    document=doc,
                    queriesMetadata=queries_metadata,
                )
            },
        )
        result = self.powerbi._parse_dataflow_m_document(export)
        assert len(result) == 1
        assert result[0]["entity_name"] == "Channel Categories"
        assert result[0]["tables"][0]["table"] == "DimChannels"
        assert result[0]["tables"][0]["schema"] == "dbo"

    @pytest.mark.order(45)
    def test_parse_dataflow_m_document_snowflake_native_query(self):
        """
        Snowflake Value.NativeQuery entities of a dataflow resolve `" & PARAM & "` from the
        dataflow's own parameter queries, whatever the layout of the NativeQuery call.
        """
        source = (
            'Value.NativeQuery(Snowflake.Databases("acme"&P_Account&".snowflakecomputing.com",'
            "P_Warehouse){[Name=P_DB]}[Data], "
        )
        doc = (
            "section Section1;\r\n"
            f'shared Orders = let\n  Source = {source}"SELECT * // all columns#(lf)FROM " & P_DB_Schema & ".ORDERS", null, '
            "[EnableFolding=true])\nin\n  Source;\r\n"
            "shared Customers = let\n  Source =\n    Value.NativeQuery(\n      Snowflake.Databases(\n"
            '        "acme" & P_Account & ".snowflakecomputing.com",\n        P_Warehouse\n'
            '      ){[Name=P_DB]}[Data],\n      "select *\n from " & P_DB_Schema & ".CUSTOMERS"  , null,\n'
            "      [EnableFolding=true]\n    )\nin\n  Source;\r\n"
            "shared Invoices = // replaced the old source\n"
            f'/* let Source = {source}"SELECT * FROM " & P_DB_Schema & ".INVOICES_V1", null) */\n'
            f'// let Source = {source}"SELECT * FROM " & P_DB_Schema & ".INVOICES_OLD", null)\n'
            f'let\n  Source = {source}"SELECT * FROM " & P_DB_Schema & ".INVOICES", null)\nin\n  Source;\r\n'
            f'shared Refunds = let\n  Source = {source}"SELECT * FROM REPORTING.REFUNDS", null)\nin\n  Source;\r\n'
            'shared Users = let\n  Source = Sql.Database("dwsql", "dw", [Query="SELECT a FROM dbo.Users '
            "WHERE u LIKE '% //%'\"])\nin\n  Source;\r\n"
            'shared P_DB_Schema = "SALES_DB.REPORTING" meta [IsParameterQuery = true, Type = type text];\r\n'
            'shared P_DB = "SALES_DB" meta [IsParameterQuery = true, Type = type text];\r\n'
        )
        entities = ["Orders", "Customers", "Invoices", "Refunds", "Users"]
        export = DataflowExportResponse(
            name="TestDataflow",
            entities=[],
            **{
                "pbi:mashup": DataflowMashup(
                    document=doc,
                    queriesMetadata={name: {"queryName": name, "loadEnabled": True} for name in entities},
                )
            },
        )
        result = {entry["entity_name"]: entry["tables"] for entry in self.powerbi._parse_dataflow_m_document(export)}
        assert result == {
            "Orders": [{"database": "SALES_DB", "schema": "REPORTING", "table": "ORDERS"}],
            "Customers": [{"database": "SALES_DB", "schema": "REPORTING", "table": "CUSTOMERS"}],
            "Invoices": [{"database": "SALES_DB", "schema": "REPORTING", "table": "INVOICES"}],
            "Refunds": [{"database": "SALES_DB", "schema": "REPORTING", "table": "REFUNDS"}],
            "Users": [{"database": "dw", "schema": "dbo", "table": "Users"}],
        }

    @pytest.mark.order(46)
    def test_parse_sql_source_multiple_databases(self):
        """
        Test M expression with Sql.Database pointing to a different database
        than the inline query references
        """
        block = (
            "CustomerMapping = let\n"
            '  Source = Sql.Database("dwsql", "dw_datawarehouse", '
            '[Query = ";WITH A as (SELECT [CustomerID] '
            "FROM [DW_DataWarehouse].[dbo].[DimAccounts] "
            'GROUP BY [CustomerID]) SELECT CustomerID FROM A"'
            ", CreateNavigationProperties = false]),\n"
            '  #"Changed column type" = Table.TransformColumnTypes(Source, '
            '{{"CustomerCreateDate", type date}})\n'
            "in\n"
            '  #"Changed column type";\r\n'
        )
        result = self.powerbi._parse_sql_source(block)
        assert result is not None
        tables = [t["table"] for t in result]
        assert "DimAccounts" in tables

    @pytest.mark.order(47)
    def test_yield_dashboard_chart_populates_dashboard_charts_mapping(self):
        """
        Test that yield_dashboard_chart correctly populates the dashboard_charts
        mapping so each dashboard ID maps only to its own tile IDs.
        """
        from unittest.mock import MagicMock

        dashboard_1 = PowerBIDashboard(
            id="dash-1",
            displayName="Dashboard One",
            tiles=[
                Tile(id="tile-1a", title="Tile 1A"),
                Tile(id="tile-1b", title="Tile 1B"),
            ],
        )
        dashboard_2 = PowerBIDashboard(
            id="dash-2",
            displayName="Dashboard Two",
            tiles=[
                Tile(id="tile-2a", title="Tile 2A"),
            ],
        )
        dashboard_3 = PowerBIDashboard(
            id="dash-3",
            displayName="Dashboard Three",
            tiles=[
                Tile(id="tile-3a", title="Tile 3A"),
                Tile(id="tile-3b", title="Tile 3B"),
                Tile(id="tile-3c", title="Tile 3C"),
            ],
        )

        for d in (dashboard_1, dashboard_2, dashboard_3):
            self.powerbi.state.add_filtered_dashboard(d)

        mock_context = MagicMock()
        mock_context.workspace = Group(id="ws-1", name="Test Workspace")
        mock_context.dashboard_service = "test_powerbi_service"
        self.powerbi.context.get = MagicMock(return_value=mock_context)

        workspace = Group(id="ws-1", name="Test Workspace")
        charts = list(self.powerbi.yield_dashboard_chart(workspace))

        assert self.powerbi.state.pop_dashboard_chart_ids("dash-1") == ["tile-1a", "tile-1b"]
        assert self.powerbi.state.pop_dashboard_chart_ids("dash-2") == ["tile-2a"]
        assert self.powerbi.state.pop_dashboard_chart_ids("dash-3") == [
            "tile-3a",
            "tile-3b",
            "tile-3c",
        ]

        successful_charts = [c for c in charts if c.right is not None]
        assert len(successful_charts) == 6

    @pytest.mark.order(49)
    def test_yield_dashboard_chart_filtered_chart_not_in_mapping(self):
        """
        Test that charts excluded by chartFilterPattern are not added
        to the dashboard_charts mapping.
        """
        from unittest.mock import MagicMock

        dashboard = PowerBIDashboard(
            id="dash-filter",
            displayName="Filter Dashboard",
            tiles=[
                Tile(id="tile-keep", title="Keep Me"),
                Tile(id="tile-skip", title="Skip Me"),
            ],
        )
        self.powerbi.state.add_filtered_dashboard(dashboard)
        self.powerbi.source_config.chartFilterPattern = FilterPattern(excludes=["Skip Me"])

        mock_context = MagicMock()
        mock_context.workspace = Group(id="ws-1", name="Test Workspace")
        mock_context.dashboard_service = "test_powerbi_service"
        self.powerbi.context.get = MagicMock(return_value=mock_context)

        list(self.powerbi.yield_dashboard_chart(Group(id="ws-1", name="Test Workspace")))

        assert self.powerbi.state.pop_dashboard_chart_ids("dash-filter") == ["tile-keep"]

    @pytest.mark.order(50)
    @patch.object(fqn, "build", side_effect=lambda *args, **kwargs: kwargs.get("chart_name"))
    def test_yield_dashboard_uses_per_dashboard_charts(self, *_):
        """
        Test that yield_dashboard associates only the correct charts with each
        dashboard, not all charts from the workspace.
        """
        from unittest.mock import MagicMock

        dashboard_1 = PowerBIDashboard(
            id="dash-1",
            displayName="Dashboard One",
            tiles=[
                Tile(id="tile-1a", title="Tile 1A"),
            ],
        )
        dashboard_2 = PowerBIDashboard(
            id="dash-2",
            displayName="Dashboard Two",
            tiles=[
                Tile(id="tile-2a", title="Tile 2A"),
                Tile(id="tile-2b", title="Tile 2B"),
            ],
        )
        dashboard_3 = PowerBIDashboard(
            id="dash-3",
            displayName="Dashboard Three",
            tiles=[],
        )

        for d in (dashboard_1, dashboard_2, dashboard_3):
            self.powerbi.state.add_filtered_dashboard(d)
        self.powerbi.state.add_dashboard_chart("dash-1", "tile-1a")
        self.powerbi.state.add_dashboard_chart("dash-2", "tile-2a")
        self.powerbi.state.add_dashboard_chart("dash-2", "tile-2b")
        # dash-3 intentionally has no charts

        mock_context = MagicMock()
        mock_context.workspace = Group(id="ws-1", name="Test Workspace")
        mock_context.dashboard_service = "test_powerbi_service"
        self.powerbi.context.get = MagicMock(return_value=mock_context)

        workspace = Group(id="ws-1", name="Test Workspace")
        results = list(self.powerbi.yield_dashboard(workspace))

        dashboards = [r.right for r in results if r.right is not None]
        assert len(dashboards) == 3

        dash_1_result = next(d for d in dashboards if d.name.root == "dash-1")
        assert len(dash_1_result.charts) == 1
        assert dash_1_result.charts[0].root == "tile-1a"

        dash_2_result = next(d for d in dashboards if d.name.root == "dash-2")
        assert len(dash_2_result.charts) == 2

        dash_3_result = next(d for d in dashboards if d.name.root == "dash-3")
        assert len(dash_3_result.charts) == 0

    @pytest.mark.order(51)
    def test_tsql_dialect_required_for_bracket_quoted_identifiers(self):
        """
        Regression guard, outcome-based: the queries PowerBI dataflows produce
        through `Sql.Database` / `Value.NativeQuery` use T-SQL bracket-quoted
        identifiers (e.g. [Column Name], [db].[schema].[table]). Parsing
        these under ANSI fails at the sqlglot/sqlfluff layer; parsing under
        TSQL succeeds. `_extract_tables_from_sql` must therefore use TSQL.

        We cannot observe this difference through `_parse_sql_source`'s return
        value alone: LineageParser falls back to the permissive SqlParse
        analyzer, which recovers source tables even when the higher-fidelity
        parsers fail. Instead we run LineageParser directly on the
        representative queries and assert that the connector's chosen dialect
        is the one for which the real parsers succeed.
        """
        from metadata.ingestion.lineage.models import Dialect
        from metadata.ingestion.lineage.parser import LineageParser

        bracket_queries = [
            "SELECT CE_UNIQUE_ID, [FUNCT_ACCOUNT ALT_L2] FROM cub.v_md_FunctAccount_with_CostElement",
            "SELECT ORGANIZATION_ID, [Level], [ORGANIZATION ID AND DESCRIPTION] FROM cub.v_md_Organization_FLAT",
            "SELECT * FROM [NBS_GENIE].[QS].[Company_v2]",
            "SELECT SORT_ORDER, SOURCE FROM cub.[v_md_SourceSystem (FAC)]",
            "SELECT TOP 100 IBI_DETAILS_ID, [YEAR] FROM cub.v_fact_IBI_vs_BPC_Delta WHERE [YEAR] = 2024",
        ]

        for sql in bracket_queries:
            ansi_parser = LineageParser(sql, dialect=Dialect.ANSI, timeout_seconds=10)
            tsql_parser = LineageParser(sql, dialect=Dialect.TSQL, timeout_seconds=10)

            assert ansi_parser.query_parsing_success is False, (
                f"Expected ANSI to fail on bracket-quoted T-SQL: {sql!r}. "
                "If ANSI now parses this, the dialect choice in "
                "_extract_tables_from_sql may no longer matter and this "
                "test should be re-evaluated."
            )
            assert tsql_parser.query_parsing_success is True, (
                f"Expected TSQL to parse bracket-quoted T-SQL: {sql!r}. "
                "If this fails, the underlying parsers (sqlglot/sqlfluff) "
                "have regressed and PowerBI dataflow lineage will be lost."
            )

    @pytest.mark.order(52)
    def test_extract_tables_from_sql_tsql_bracket_queries(self):
        """
        End-to-end smoke test: 5 representative T-SQL queries from the
        production PowerBI ingestion log that previously failed parsing under
        the ANSI dialect. With the TSQL dialect, each must successfully parse
        and yield the expected source table.

        Cases:
          1. Bracket-quoted column with embedded space  ([FUNCT_ACCOUNT ALT_L2])
          2. Multi-word bracket-quoted column           ([ORGANIZATION ID AND DESCRIPTION])
          3. Three-part fully-bracketed table reference ([db].[schema].[table])
          4. Bracket-quoted table with space + parens   (cub.[v_md_SourceSystem (FAC)])
          5. T-SQL TOP clause with bracket-quoted col   (SELECT TOP n ... [YEAR])
        """
        cases = [
            (
                "bracket-quoted column with space",
                "SELECT CE_UNIQUE_ID, [FUNCT_ACCOUNT ALT_L2] FROM cub.v_md_FunctAccount_with_CostElement",
                "v_md_FunctAccount_with_CostElement",
            ),
            (
                "multi-word bracket-quoted column",
                "SELECT ORGANIZATION_ID, [Level], [ORGANIZATION ID AND DESCRIPTION] FROM cub.v_md_Organization_FLAT",
                "v_md_Organization_FLAT",
            ),
            (
                "three-part bracketed table reference",
                "SELECT * FROM [NBS_GENIE].[QS].[Company_v2]",
                "Company_v2",
            ),
            (
                "bracketed table name with space and parens",
                "SELECT SORT_ORDER, SOURCE FROM cub.[v_md_SourceSystem (FAC)]",
                "v_md_SourceSystem (FAC)",
            ),
            (
                "T-SQL TOP clause with bracket-quoted reserved word",
                "SELECT TOP 100 IBI_DETAILS_ID, [YEAR] FROM cub.v_fact_IBI_vs_BPC_Delta WHERE [YEAR] = 2024",
                "v_fact_IBI_vs_BPC_Delta",
            ),
        ]

        for label, sql, expected_table in cases:
            m_expression = (
                f'TestEntity = let\n  Source = Sql.Database("server", "db", [Query = "{sql}"])\nin\n  Source;\r\n'
            )
            result = self.powerbi._parse_sql_source(m_expression)
            assert result is not None, f"[{label}] _parse_sql_source returned None"
            assert any(expected_table.lower() in t["table"].lower() for t in result), (
                f"[{label}] expected table '{expected_table}' not found in result {[t['table'] for t in result]}"
            )

    def test_yield_dashboard_lineage_yields_barrier_first(self):
        """The override must emit a ``Barrier`` as its first record so the sink
        flushes before ``super().yield_dashboard_lineage`` runs its
        ``get_by_name`` lookups. Subsequent yields come from ``super``.
        """
        ws_id = "test-workspace-id"
        mock_workspace = MagicMock()
        mock_workspace.id = ws_id
        mock_ctx = MagicMock()
        mock_ctx.get.return_value = MagicMock(workspace=mock_workspace)

        sentinel_super_records = [
            Either(right=MagicMock(name="lineage-1")),
            Either(right=MagicMock(name="lineage-2")),
        ]

        with (
            patch.object(self.powerbi, "context", mock_ctx),
            patch(
                "metadata.ingestion.source.dashboard.dashboard_service.DashboardServiceSource.yield_dashboard_lineage",
                return_value=iter(sentinel_super_records),
            ),
        ):
            emitted = list(self.powerbi.yield_dashboard_lineage(MagicMock()))

        # First record is a Barrier carrying the workspace id in its reason.
        assert len(emitted) == 1 + len(sentinel_super_records)
        first = emitted[0]
        assert isinstance(first.right, Barrier)
        assert ws_id in (first.right.reason or "")

        # Subsequent records are exactly what super yielded, in order.
        for actual, expected in zip(emitted[1:], sentinel_super_records, strict=True):
            assert actual is expected

    @pytest.mark.order(53)
    @patch.object(OpenMetadata, "get_by_name", return_value=MOCK_DATAMODEL_ENTITY)
    @patch.object(fqn, "build", return_value="powerbi.datamart_a")
    def test_upstream_datamart_lineage(self, *_):
        """`create_datamart_upstream_datamart_lineage` should emit one lineage
        request per non-self upstream datamart reference. The self-reference in
        MOCK_DATAMART (targetDatamartId == datamart_b == datamart.id) must be
        filtered out.
        """
        MOCK_DATAMART_ENTITY = DashboardDataModel(  # noqa: N806
            name="datamart_b",
            id=uuid.uuid4(),
            dataModelType=DataModelType.PowerBIDatamart.value,
            columns=[],
        )

        lineage_requests = list(
            self.powerbi.create_datamart_upstream_datamart_lineage(MOCK_DATAMART, MOCK_DATAMART_ENTITY)
        )

        successful = [r for r in lineage_requests if r.right is not None]
        assert len(successful) == 1

    @pytest.mark.order(55)
    @patch.object(fqn, "build", side_effect=lambda *args, **kwargs: kwargs.get("chart_name"))
    def test_yield_dashboard_advances_workspace_progress(self, *_):
        self.powerbi.state = WorkspaceState()
        self.powerbi.__dict__.pop("_progress_tracking", None)

        for dash in (
            PowerBIDashboard(id="dash-1", displayName="One", tiles=[]),
            PowerBIDashboard(id="dash-2", displayName="Two", tiles=[]),
        ):
            self.powerbi.state.add_filtered_dashboard(dash)

        mock_context = MagicMock()
        mock_context.workspace = Group(id="ws-1", name="Sales")
        mock_context.dashboard_service = "test_powerbi_service"
        self.powerbi.context.get = MagicMock(return_value=mock_context)

        self.powerbi._open_group_progress(
            "Sales",
            {"Dashboard": None, "Chart": None, "DashboardDataModel": None},
        )
        list(self.powerbi.yield_dashboard(Group(id="ws-1", name="Sales")))

        assert self.powerbi.progress_tracking.registry.assets_ingested() == 2
        out = self.powerbi.progress_tracking.registry.render_cli()
        assert "Sales.Dashboard" in out
        assert "Dashboard 2" in out

    @pytest.mark.order(56)
    def test_get_dashboard_tracks_workspace_group(self):
        self.powerbi.state = WorkspaceState()
        self.powerbi.__dict__.pop("_progress_tracking", None)

        ws_a = Group(id="wa", name="Alpha")
        ws_b = Group(id="wb", name="Beta")
        self.powerbi._prepare_workspace_data = MagicMock(return_value=iter([ws_a, ws_b]))
        self.powerbi.get_dashboards_list = MagicMock(return_value=[])
        self.powerbi.context.get = MagicMock(return_value=MagicMock())

        produced = list(self.powerbi.get_dashboard())

        assert [w.id for w in produced] == ["wa", "wb"]
        assert self.powerbi.progress_tracking.registry.global_counters() == [("Workspaces", 2, None)]
        assert self.powerbi.progress_tracking.registry.snapshot() is None

    @pytest.mark.order(56)
    def test_get_dashboard_does_not_count_workspace_failing_before_open(self):
        self.powerbi.state = WorkspaceState()
        self.powerbi.__dict__.pop("_progress_tracking", None)

        ws_ok = Group(id="ok", name="Ok")
        ws_bad = Group(id="bad", name="Bad")
        self.powerbi._prepare_workspace_data = MagicMock(return_value=iter([ws_bad, ws_ok]))
        self.powerbi.context.get = MagicMock(return_value=MagicMock())
        self.powerbi.get_dashboards_list = MagicMock(side_effect=[RuntimeError("boom"), []])

        produced = list(self.powerbi.get_dashboard())

        assert [w.id for w in produced] == ["ok"]
        assert self.powerbi.progress_tracking.registry.global_counters() == [("Workspaces", 1, None)]

    @pytest.mark.order(57)
    def test_admin_workspace_progress_total_reconciles_to_active_scan_results(self):
        self.powerbi.__dict__.pop("_progress_tracking", None)
        self.powerbi.pagination_entity_per_page = 100

        candidate_workspaces = [Group(id=f"ws-{index}", name=f"Workspace {index}") for index in range(46)]
        active_workspaces = [Group(id=f"ws-{index}", name=f"Workspace {index}", state="Active") for index in range(40)]
        skipped_workspaces = [
            Group(id=f"ws-{index}", name=f"Workspace {index}", state="Deleted") for index in range(40, 44)
        ]
        self.powerbi.client = MagicMock()
        self.powerbi.client.api_client = MagicMock()
        self.powerbi.client.api_client.fetch_all_workspaces = MagicMock(return_value=candidate_workspaces)
        self.powerbi.client.api_client.initiate_workspace_scan = MagicMock(return_value=MagicMock(id="scan-1"))
        self.powerbi.client.api_client.wait_for_scan_complete = MagicMock(return_value=True)
        self.powerbi.client.api_client.fetch_workspace_scan_result = MagicMock(
            return_value=Workspaces(workspaces=active_workspaces + skipped_workspaces)
        )

        produced = list(self.powerbi.get_admin_workspace_data())

        assert [workspace.id for workspace in produced] == [f"ws-{index}" for index in range(40)]
        assert self.powerbi.progress_tracking.registry.global_counters() == [("Workspaces", 0, 40)]

    @pytest.mark.order(58)
    @patch.object(fqn, "build", side_effect=lambda *args, **kwargs: kwargs.get("chart_name"))
    def test_unnamed_workspace_keys_progress_on_id(self, *_):
        self.powerbi.__dict__.pop("_progress_tracking", None)

        self.powerbi.state.add_filtered_dashboard(PowerBIDashboard(id="dash-1", displayName="One", tiles=[]))

        mock_context = MagicMock()
        mock_context.workspace = Group(id="ws-x", name=None)
        mock_context.dashboard_service = "test_powerbi_service"
        self.powerbi.context.get = MagicMock(return_value=mock_context)

        assert self.powerbi._progress_group_name() == "ws-x"

        self.powerbi._open_group_progress("ws-x", {"Dashboard": None})
        list(self.powerbi.yield_dashboard(Group(id="ws-x", name=None)))

        out = self.powerbi.progress_tracking.registry.render_cli()
        assert "ws-x.Dashboard" in out
        assert "None.Dashboard" not in out

    @pytest.mark.order(54)
    def test_yield_datamodel_for_datamart(self):
        """`yield_datamodel` should emit a CreateDashboardDataModelRequest with
        dataModelType=PowerBIDatamart, no columns, and the datamart-specific
        sourceUrl when the workspace contains a Datamart.
        """
        mock_context = MagicMock()
        mock_context.workspace = Group(
            id="ws-1",
            name="Test Workspace",
            datasets=[],
            dataflows=[],
            datamarts=[MOCK_DATAMART],
        )
        mock_context.dashboard_service = "test_powerbi_service"
        self.powerbi.context.get = MagicMock(return_value=mock_context)
        self.powerbi.source_config.includeDataModels = True
        self.powerbi.source_config.includeOwners = False
        self.powerbi.state.set_filtered_datamodels(None)

        results = list(self.powerbi.yield_datamodel(mock_context.workspace))
        successful = [r.right for r in results if r.right is not None]

        assert len(successful) == 1
        request = successful[0]
        assert request.dataModelType == DataModelType.PowerBIDatamart
        assert request.columns == []
        assert request.sourceUrl.root.endswith("/groups/ws-1/datamarts/datamart_b?experience=power-bi")

    def _dataset_with_hidden_fields(self) -> Dataset:
        return Dataset(
            id="hidden-dataset-id",
            name="hidden-dataset",
            tables=[
                PowerBiTable(
                    name="Fact",
                    columns=[
                        PowerBiColumns(name="Amount", dataType="Double"),
                        PowerBiColumns(name="InternalKey", dataType="Int64", isHidden=True),
                    ],
                    measures=[
                        PowerBiMeasures(name="Total", expression="SUM(Fact[Amount])"),
                        PowerBiMeasures(name="HelperMeasure", expression="1", isHidden=True),
                    ],
                ),
                PowerBiTable(
                    name="Helper",
                    isHidden=True,
                    columns=[PowerBiColumns(name="Key", dataType="Int64")],
                ),
            ],
        )

    @pytest.mark.order(59)
    def test_hidden_fields_skipped_when_include_hidden_fields_disabled(self):
        """
        Hidden tables, columns and measures are not ingested into the data model
        when includeHiddenFields is False
        """
        with patch.object(self.powerbi.service_connection, "includeHiddenFields", False):
            result = self.powerbi._get_column_info(self._dataset_with_hidden_fields())

        assert [table.displayName for table in result] == ["Fact"]
        assert [child.displayName for child in result[0].children] == ["Amount", "Total"]

    @pytest.mark.order(60)
    def test_hidden_fields_kept_when_include_hidden_fields_enabled(self):
        """
        With includeHiddenFields True, hidden objects are ingested as before
        and hidden measures keep the MEASURE_HIDDEN type
        """
        with patch.object(self.powerbi.service_connection, "includeHiddenFields", True):
            result = self.powerbi._get_column_info(self._dataset_with_hidden_fields())

        assert [table.displayName for table in result] == ["Fact", "Helper"]
        children = {child.displayName: child.dataType for child in result[0].children}
        assert list(children) == ["Amount", "InternalKey", "Total", "HelperMeasure"]
        assert children["HelperMeasure"] == DataType.MEASURE_HIDDEN

    def _lineage_columns(self, table: PowerBiTable) -> list[tuple[str, str]] | None:
        """
        Column lineage from the warehouse table behind `table` to a data model that
        holds a visible Fact table with Key and Amount columns
        """
        warehouse_table = Table(
            id=uuid.uuid4(),
            name=table.name,
            fullyQualifiedName=f"warehouse.db.schema.{table.name}",
            columns=[
                Column(
                    name=column.name,
                    dataType=DataType.INT,
                    fullyQualifiedName=f"warehouse.db.schema.{table.name}.{column.name}",
                )
                for column in table.columns
            ],
        )
        datamodel = DashboardDataModel(
            name="hidden_lineage_datamodel",
            id=uuid.uuid4(),
            dataModelType=DataModelType.PowerBIDataModel.value,
            columns=[
                Column(
                    name="Fact",
                    dataType=DataType.TABLE,
                    children=[
                        Column(name=name, dataType=DataType.INT, fullyQualifiedName=f"model.Fact.{name}")
                        for name in ["Key", "Amount"]
                    ],
                )
            ],
        )
        with patch.object(self.powerbi.metadata, "search_in_any_service", return_value=warehouse_table):
            results = list(
                self.powerbi._get_table_and_datamodel_lineage(
                    db_service_prefix=None, table=table, datamodel_entity=datamodel
                )
            )
        if not results:
            return None
        lineage = results[0].right.edge.lineageDetails.columnsLineage or []
        return [(model_str(item.fromColumns[0]), model_str(item.toColumn)) for item in lineage]

    @pytest.mark.order(61)
    def test_hidden_table_keeps_table_lineage_without_columns_when_include_hidden_fields_disabled(self):
        """
        A hidden table still feeds the data model, so it keeps its table-level edge, but its
        columns are not in the data model, so its Key column must not link to Fact.Key
        """
        helper = PowerBiTable(name="Helper", isHidden=True, source=[], columns=[PowerBiColumns(name="Key")])

        with patch.object(self.powerbi.service_connection, "includeHiddenFields", False):
            assert self._lineage_columns(helper) == []

    @pytest.mark.order(62)
    def test_column_lineage_stays_on_the_table_it_loads(self):
        """
        Two tables of one dataset share a column name; each warehouse column links to the
        column of the data model table it loads, not to the first same-named column
        """
        orders = PowerBiTable(
            name="orders",
            source=[],
            columns=[PowerBiColumns(name="order_id"), PowerBiColumns(name="customer_id")],
        )
        warehouse_orders = Table(
            id=uuid.uuid4(),
            name="orders",
            fullyQualifiedName="warehouse.db.schema.orders",
            columns=[
                Column(name=name, dataType=DataType.INT, fullyQualifiedName=f"warehouse.db.schema.orders.{name}")
                for name in ["order_id", "customer_id"]
            ],
        )
        datamodel = DashboardDataModel(
            name="shared_column_datamodel",
            id=uuid.uuid4(),
            dataModelType=DataModelType.PowerBIDataModel.value,
            columns=[
                Column(
                    name=table,
                    dataType=DataType.TABLE,
                    children=[
                        Column(name=name, dataType=DataType.INT, fullyQualifiedName=f"model.{table}.{name}")
                        for name in names
                    ],
                )
                for table, names in [("customers", ["customer_id", "name"]), ("orders", ["order_id", "customer_id"])]
            ],
        )
        with patch.object(self.powerbi.metadata, "search_in_any_service", return_value=warehouse_orders):
            (result,) = list(
                self.powerbi._get_table_and_datamodel_lineage(
                    db_service_prefix=None, table=orders, datamodel_entity=datamodel
                )
            )
        lineage = result.right.edge.lineageDetails.columnsLineage
        assert [(model_str(item.fromColumns[0]), model_str(item.toColumn)) for item in lineage] == [
            ("warehouse.db.schema.orders.order_id", "model.orders.order_id"),
            ("warehouse.db.schema.orders.customer_id", "model.orders.customer_id"),
        ]

    @pytest.mark.order(62)
    def test_column_lineage_matches_columns_renamed_in_the_model(self):
        """
        DirectLake scans give no sourceColumn, so a model column renamed from the warehouse
        column ('Card Number' from card_number) links when only one warehouse column has that
        name once case, spaces and punctuation are ignored
        """
        model_columns = ["Card Number", "Amount (EUR)", "Status", "Card Id"]
        warehouse_columns = ["card_number", "amount_eur", "STATUS", "card_id", "cardid"]
        cards = PowerBiTable(name="Card", source=[], columns=[PowerBiColumns(name=name) for name in model_columns])
        warehouse_cards = Table(
            id=uuid.uuid4(),
            name="dim_card",
            fullyQualifiedName="warehouse.db.sales.dim_card",
            columns=[
                Column(name=name, dataType=DataType.STRING, fullyQualifiedName=f"warehouse.db.sales.dim_card.{name}")
                for name in warehouse_columns
            ],
        )
        datamodel = DashboardDataModel(
            name="renamed_column_datamodel",
            id=uuid.uuid4(),
            dataModelType=DataModelType.PowerBIDataModel.value,
            columns=[
                Column(
                    name="Card",
                    dataType=DataType.TABLE,
                    children=[
                        Column(name=name, dataType=DataType.STRING, fullyQualifiedName=f"model.Card.{name}")
                        for name in model_columns
                    ],
                )
            ],
        )
        with patch.object(self.powerbi.metadata, "search_in_any_service", return_value=warehouse_cards):
            (result,) = list(
                self.powerbi._get_table_and_datamodel_lineage(
                    db_service_prefix=None, table=cards, datamodel_entity=datamodel
                )
            )
        lineage = result.right.edge.lineageDetails.columnsLineage
        # 'Card Id' matches both card_id and cardid, so it gets no edge rather than a guessed one
        assert [(model_str(item.fromColumns[0]), model_str(item.toColumn)) for item in lineage] == [
            ("warehouse.db.sales.dim_card.card_number", "model.Card.Card Number"),
            ("warehouse.db.sales.dim_card.amount_eur", "model.Card.Amount (EUR)"),
            ("warehouse.db.sales.dim_card.STATUS", "model.Card.Status"),
        ]

    @pytest.mark.order(62)
    def test_hidden_column_lineage_skipped_when_include_hidden_fields_disabled(self):
        """
        Only visible columns of a visible table get column lineage when includeHiddenFields is False;
        with the default True, hidden columns keep theirs
        """
        fact = PowerBiTable(
            name="Fact",
            source=[],
            columns=[PowerBiColumns(name="Key", isHidden=True), PowerBiColumns(name="Amount")],
        )

        with patch.object(self.powerbi.service_connection, "includeHiddenFields", False):
            assert self._lineage_columns(fact) == [("warehouse.db.schema.Fact.Amount", "model.Fact.Amount")]

        with patch.object(self.powerbi.service_connection, "includeHiddenFields", True):
            assert self._lineage_columns(fact) == [
                ("warehouse.db.schema.Fact.Key", "model.Fact.Key"),
                ("warehouse.db.schema.Fact.Amount", "model.Fact.Amount"),
            ]

    def _yield_fabric_dataflow_datamodels(self, definition):
        workspace = Group(**SCAN_WORKSPACE_WITH_FABRIC_DATAFLOW)
        mock_context = MagicMock()
        mock_context.workspace = workspace
        mock_context.dashboard_service = "test_powerbi_service"
        self.powerbi.context.get = MagicMock(return_value=mock_context)
        self.powerbi.source_config.includeDataModels = True
        self.powerbi.source_config.includeOwners = False
        self.powerbi.state.set_filtered_datamodels(None)
        self.powerbi.client = MagicMock()
        self.powerbi.client.api_client.fetch_dataflow_definition.return_value = definition
        self.powerbi.client.api_client.fetch_dataflow_export.side_effect = AssertionError("admin export rejects Gen2")
        return [r.right for r in self.powerbi.yield_datamodel(workspace) if r.right is not None]

    def test_scan_lists_fabric_dataflow_as_dataflow(self):
        """A Dataflow Gen2 with CI/CD comes under the scan's `Dataflow` key, keyed by `id`"""
        workspace = Group(**SCAN_WORKSPACE_WITH_FABRIC_DATAFLOW)

        assert workspace.dataflows == []
        assert [(df.id, df.name, type(df)) for df in workspace.fabric_dataflows] == [
            ("gen2-df-1", "orders_gen2", FabricDataflow)
        ]
        assert workspace.fabric_dataflows[0].users[0].artifactUserAccessRight == "ReadWriteReshareExecute"

    def test_fabric_dataflow_definition_resolves_table_lineage(self):
        """The Fabric definition feeds the dataflow M parser; a query without loadEnabled is a loaded one"""
        export = dataflow_definition_to_export(FABRIC_DATAFLOW_DEFINITION)

        parsed = self.powerbi._parse_dataflow_m_document(export)

        assert export.name == "orders_gen2"
        assert [(entry["entity_name"], entry["tables"]) for entry in parsed] == [
            ("T_ORDERS", [{"database": "SALES_DB", "schema": "REPORTING", "table": "ORDERS"}])
        ]

    def test_yield_datamodel_for_fabric_dataflow(self):
        """A Gen2 CI/CD dataflow becomes a dataflow data model, its definition read through the Fabric API"""
        definition = dataflow_definition_to_export(FABRIC_DATAFLOW_DEFINITION)

        requests = self._yield_fabric_dataflow_datamodels(definition)

        dataflow_requests = [r for r in requests if r.dataModelType == DataModelType.PowerBIDataFlow]
        assert [(model_str(r.name), r.displayName) for r in dataflow_requests] == [("gen2-df-1", "orders_gen2")]
        assert self.powerbi.state.get_dataflow_export("gen2-df-1") is definition

    def test_yield_datamodel_for_fabric_dataflow_without_fabric_access(self):
        """Without Fabric API access the dataflow is still created, so the dataset -> dataflow edge resolves"""
        requests = self._yield_fabric_dataflow_datamodels(None)

        assert [model_str(r.name) for r in requests if r.dataModelType == DataModelType.PowerBIDataFlow] == [
            "gen2-df-1"
        ]
        assert self.powerbi.state.get_dataflow_export("gen2-df-1") is None

    def test_dataset_lineage_from_fabric_dataflow_relation(self):
        """A model loading from a Dataflow Gen2 with CI/CD gets lineage from it through its Association relation"""
        model = Group(**SCAN_WORKSPACE_WITH_FABRIC_DATAFLOW).datasets[0]
        model_entity = DashboardDataModel(
            name="ds-1", id=uuid.uuid4(), dataModelType=DataModelType.PowerBIDataModel.value, columns=[]
        )
        dataflow_entity = DashboardDataModel(
            name="gen2-df-1", id=uuid.uuid4(), dataModelType=DataModelType.PowerBIDataFlow.value, columns=[]
        )
        mock_context = MagicMock()
        mock_context.dashboard_service = "test_powerbi_service"
        self.powerbi.context.get = MagicMock(return_value=mock_context)

        other_entity = DashboardDataModel(
            name="other", id=uuid.uuid4(), dataModelType=DataModelType.PowerBIDataModel.value, columns=[]
        )

        # Every id resolves, so only the relation type keeps the hidden staging lakehouse out
        with patch.object(
            OpenMetadata,
            "get_by_name",
            side_effect=lambda entity, fqn: dataflow_entity if fqn.endswith(".gen2-df-1") else other_entity,
        ):
            results = list(self.powerbi.create_dataset_upstream_dataflow_lineage(model, model_entity))

        edges = [(r.right.edge.fromEntity.id, r.right.edge.toEntity.id) for r in results]
        assert edges == [(dataflow_entity.id, model_entity.id)]

    def test_fabric_dataflow_owner_from_artifact_access_right(self):
        """Users of a Dataflow Gen2 with CI/CD carry artifactUserAccessRight, not dataflowUserAccessRight"""
        dataflow = Group(**SCAN_WORKSPACE_WITH_FABRIC_DATAFLOW).fabric_dataflows[0]
        owner = EntityReferenceList(root=[EntityReference(id=uuid.uuid4(), name="owner", type="user")])
        self.powerbi.source_config.includeOwners = True

        with patch.object(self.powerbi.metadata, "get_reference_by_email", return_value=owner):
            owners = self.powerbi.get_owner_ref(dashboard_details=dataflow)

        assert [ref.name for ref in owners.root] == ["owner"]
