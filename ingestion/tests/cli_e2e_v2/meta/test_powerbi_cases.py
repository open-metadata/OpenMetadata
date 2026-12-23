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
"""PowerBI invocations stay scoped to one workspace, ration admin APIs and never carry secrets, offline."""

import ast
from pathlib import Path
from types import SimpleNamespace

import pytest

from metadata.generated.schema.entity.data.chart import Chart
from metadata.generated.schema.entity.data.dashboard import Dashboard
from metadata.generated.schema.entity.data.dashboardDataModel import DashboardDataModel
from metadata.generated.schema.metadataIngestion.dashboardServiceMetadataPipeline import (
    DashboardServiceMetadataPipeline,
)
from metadata.ingestion.source.dashboard.powerbi.client import PowerBiApiClient

from ..features.dashboard.catalog import DashboardSnapshot
from ..powerbi import connector
from ..powerbi.baseline import REDSHIFT_TABLES, REPORTS, TILE_DASHBOARD
from ..powerbi.checks import catalog_and_types_match, column_lineage_is, datamodels_match
from ..powerbi.connector import (
    ADMIN_CONTRACTS,
    TILE_DASHBOARD_FILTER,
    PowerBIContext,
    check_only_invocation,
    powerbi_invocation,
    redshift_tables_invocation,
)
from ..powerbi.expected import dashboard_types, owned_expected, owned_models
from ..powerbi.source import OwnedWorkspace
from ..server import ServerConfig

_SECRETS = {
    "E2E_POWERBI_CLIENT_ID": "client-id-value",
    "E2E_POWERBI_CLIENT_SECRET": "client-secret-value",
    "E2E_POWERBI_TENANT_ID": "tenant-id-value",
    "E2E_REDSHIFT_HOST_PORT": "redshift.invalid:5439",
    "E2E_REDSHIFT_USERNAME": "redshift-user-value",
    "E2E_REDSHIFT_PASSWORD": "redshift-password-value",
    "E2E_REDSHIFT_DB": "dev",
}
_WORKSPACE = "cli-e2e-v2-0123456789abcdef0123456789abcdef"


@pytest.fixture(autouse=True)
def credentials(monkeypatch):
    for key, value in _SECRETS.items():
        monkeypatch.setenv(key, value)
    monkeypatch.setenv("OM_JWT_TOKEN", "token")


@pytest.fixture
def server():
    return ServerConfig(server_url="http://127.0.0.1:1/api", jwt_token="token", token_source="env")


def _workspace() -> OwnedWorkspace:
    workspace = OwnedWorkspace(SimpleNamespace(), _WORKSPACE, "11111111-1111-1111-1111-111111111111")
    for number, report in enumerate(REPORTS):
        workspace.report_ids[report.key] = f"20000000-0000-0000-0000-00000000000{number}"
        workspace.dataset_ids[report.key] = f"30000000-0000-0000-0000-00000000000{number}"
    workspace.dashboard_id = "40000000-0000-0000-0000-000000000000"
    return workspace


def _source(invocation) -> dict:
    return invocation.config["source"]


def test_every_run_is_scoped_to_one_anchored_workspace_without_literal_secrets(server):
    invocation = powerbi_invocation(
        service_name="svc",
        project=f"^{_WORKSPACE}$",
        options=DashboardServiceMetadataPipeline(),
        server=server,
        admin=False,
    )
    source = _source(invocation)
    assert source["sourceConfig"]["config"]["projectFilterPattern"] == {"includes": [f"^{_WORKSPACE}$"]}
    assert source["serviceConnection"]["config"]["useAdminApis"] is False
    rendered = repr(invocation.config)
    assert not [value for value in _SECRETS.values() if value in rendered and value != "dev"]


@pytest.mark.parametrize(
    "project", [_WORKSPACE, f"^{_WORKSPACE}", f".*{_WORKSPACE}.*", "^cli\\-e2e\\-v2$", "^a|b$", "^Test.Workspace$"]
)
def test_project_must_be_an_anchored_plain_name(server, project):
    with pytest.raises(ValueError, match="anchored plain name"):
        powerbi_invocation(
            service_name="svc", project=project, options=DashboardServiceMetadataPipeline(), server=server, admin=False
        )


def test_tests_cannot_set_their_own_project_filter(server):
    options = DashboardServiceMetadataPipeline(projectFilterPattern={"includes": [".*"]})
    with pytest.raises(ValueError, match="project filter is set from the owned workspace"):
        powerbi_invocation(service_name="svc", project=f"^{_WORKSPACE}$", options=options, server=server, admin=False)


def test_connector_sends_the_owned_workspace_as_one_exact_odata_match():
    client = object.__new__(PowerBiApiClient)
    assert client.regex_to_odata_condition(f"^{_WORKSPACE}$") == f"trim(name) eq '{_WORKSPACE}'"


@pytest.mark.parametrize(
    "options",
    [
        DashboardServiceMetadataPipeline(includeDataModels=False),
        DashboardServiceMetadataPipeline(dashboardFilterPattern={"includes": [".*"]}, includeDataModels=False),
        DashboardServiceMetadataPipeline(
            dashboardFilterPattern={"includes": list(TILE_DASHBOARD_FILTER), "excludes": ["^x$"]},
            includeDataModels=False,
        ),
        DashboardServiceMetadataPipeline(dashboardFilterPattern={"includes": list(TILE_DASHBOARD_FILTER)}),
    ],
)
def test_the_shared_workspace_is_read_only_through_the_fixture_filter(server, options):
    with pytest.raises(ValueError):
        check_only_invocation(service_name="svc", options=options, server=server)


def test_check_only_run_reads_the_fixture_without_admin_apis(server):
    options = DashboardServiceMetadataPipeline(
        dashboardFilterPattern={"includes": list(TILE_DASHBOARD_FILTER)}, includeDataModels=False
    )
    source = _source(check_only_invocation(service_name="svc", options=options, server=server))
    assert source["serviceConnection"]["config"]["useAdminApis"] is False
    assert source["sourceConfig"]["config"]["projectFilterPattern"] == {"includes": ["^Test_Workspace_2$"]}


def test_a_test_gets_one_admin_run(server):
    context = PowerBIContext(workspace=_workspace(), service_name="svc", server=server, om=SimpleNamespace())
    assert _source(context.admin_invocation())["serviceConnection"]["config"]["useAdminApis"] is True
    assert _source(context.invocation())["serviceConnection"]["config"]["useAdminApis"] is False
    with pytest.raises(RuntimeError, match="one admin-API run"):
        context.admin_invocation()


def _admin_contracts() -> set[str]:
    """Contract IDs of the PowerBI tests whose body asks for an admin run."""
    found = set()
    for path in (Path(connector.__file__).parent).glob("test_*.py"):
        for node in ast.walk(ast.parse(path.read_text())):
            if not isinstance(node, ast.FunctionDef):
                continue
            calls = {
                call.func.attr
                for call in ast.walk(node)
                if isinstance(call, ast.Call) and isinstance(call.func, ast.Attribute)
            }
            if "admin_invocation" not in calls:
                continue
            for decorator in node.decorator_list:
                if isinstance(decorator, ast.Call) and getattr(decorator.func, "attr", None) == "e2e_contract":
                    found.add(decorator.args[0].value)
    return found


def test_only_the_declared_contracts_spend_admin_quota():
    assert _admin_contracts() == ADMIN_CONTRACTS


def test_lineage_tables_are_read_from_dev_scoped_to_the_fixture_tables(server, monkeypatch):
    source = _source(redshift_tables_invocation(service_name="db", server=server))
    config = source["sourceConfig"]["config"]
    assert config["schemaFilterPattern"] == {"includes": ["^dbt_jaffle$"]}
    assert config["tableFilterPattern"] == {"includes": [f"^{table}$" for table in REDSHIFT_TABLES]}
    assert source["serviceConnection"]["config"]["database"] == "${E2E_REDSHIFT_DB}"
    monkeypatch.setenv("E2E_REDSHIFT_DB", "connectors")
    with pytest.raises(ValueError, match="must be dev"):
        redshift_tables_invocation(service_name="db", server=server)


def _entity(model, name: str, number: int, **fields):
    return model.model_validate(
        {
            "id": f"00000000-0000-0000-0000-{number:012d}",
            "name": name,
            "fullyQualifiedName": f"svc.{name}",
            "service": {"id": "00000000-0000-0000-0000-0000000000aa", "type": "dashboardService"},
            **fields,
        }
    )


def test_owned_catalog_names_every_page_and_rejects_a_wrong_dashboard_type():
    workspace = _workspace()
    expected = owned_expected("svc", workspace)
    assert {chart.name for chart in expected.charts} == {
        f"{workspace.report_ids[report.key]}_{page.name}" for report in REPORTS for page in report.pages
    }
    charts = tuple(
        _entity(
            Chart, chart.name, 100 + n, displayName=chart.display_name, chartType="Other", sourceUrl=chart.source_url
        )
        for n, chart in enumerate(expected.charts)
    )
    by_name = {chart.name.root: chart for chart in charts}
    types = dashboard_types(workspace)
    dashboards = tuple(
        _entity(
            Dashboard,
            item.name,
            200 + n,
            displayName=item.display_name,
            project=item.project,
            sourceUrl=item.source_url,
            dashboardType=types[item.name].value,
            charts=[
                {"id": str(by_name[c].id.root), "type": "chart", "fullyQualifiedName": f"svc.{c}"} for c in item.charts
            ],
        )
        for n, item in enumerate(expected.dashboards)
    )
    snapshot = DashboardSnapshot(SimpleNamespace(), dashboards, charts)
    catalog_and_types_match(expected, types)(snapshot)
    swapped = {**types, workspace.dashboard_id: types[workspace.report_ids["lineagetest"]]}
    with pytest.raises(AssertionError, match="dashboardType"):
        catalog_and_types_match(expected, swapped)(snapshot)


def test_datamodel_check_compares_ordered_columns_and_types():
    workspace = _workspace()
    (declared,) = owned_models(workspace, ("pie_chart_redshift_lineage",))

    def model(columns):
        return _entity(
            DashboardDataModel,
            declared.name,
            300,
            displayName=declared.display_name,
            dataModelType=declared.model_type.value,
            project=declared.project,
            sourceUrl=declared.source_url,
            columns=columns,
        )

    columns = [
        {
            "name": column.name,
            "dataType": column.data_type,
            "dataTypeDisplay": column.data_type_display,
            "children": [
                {"name": child.name, "dataType": child.data_type, "dataTypeDisplay": child.data_type_display}
                for child in column.children
            ],
        }
        for column in declared.columns
    ]
    datamodels_match([declared])((model(columns),))
    reordered = [{**columns[0], "children": list(reversed(columns[0]["children"]))}]
    with pytest.raises(AssertionError, match="columns"):
        datamodels_match([declared])((model(reordered),))
    retyped = [
        {**columns[0], "children": [{**columns[0]["children"][0], "dataType": "INT"}, *columns[0]["children"][1:]]}
    ]
    with pytest.raises(AssertionError, match="columns"):
        datamodels_match([declared])((model(retyped),))


def test_column_lineage_check_requires_each_column_on_its_own_table():
    graph = {
        "entity": {"id": "m"},
        "nodes": [{"id": "t", "fullyQualifiedName": "db.dev.s.orders"}],
        "upstreamEdges": [
            {
                "fromEntity": "t",
                "toEntity": "m",
                "lineageDetails": {
                    "columnsLineage": [
                        {
                            "fromColumns": ["db.dev.s.orders.customer_id"],
                            "toColumn": "svc.model.m.customers.customer_id",
                        }
                    ]
                },
            }
        ],
    }
    wrong_table = [("db.dev.s.orders.customer_id", "svc.model.m.customers.customer_id")]
    column_lineage_is("db.dev.s.orders", wrong_table)(graph)
    with pytest.raises(AssertionError, match="column lineage"):
        column_lineage_is("db.dev.s.orders", [("db.dev.s.orders.customer_id", "svc.model.m.orders.customer_id")])(graph)


def test_the_tile_fixture_pins_a_declared_report():
    assert {tile.report_key for tile in TILE_DASHBOARD.tiles} <= {report.key for report in REPORTS}
