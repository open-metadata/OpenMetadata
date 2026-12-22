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
"""Dashboard catalog and lineage checks reject wrong generated observations, offline."""

from copy import deepcopy
from dataclasses import replace
from types import SimpleNamespace

import pytest

from metadata.generated.schema.entity.data.chart import Chart, ChartType
from metadata.generated.schema.entity.data.dashboard import Dashboard
from metadata.generated.schema.entity.data.dashboardDataModel import DashboardDataModel
from metadata.generated.schema.entity.services.connections.metadata.openMetadataConnection import (
    OpenMetadataConnection,
)
from metadata.generated.schema.entity.services.dashboardService import DashboardService
from metadata.ingestion.ometa.ometa_api import OpenMetadata

from ..features.dashboard.catalog import (
    DashboardSnapshot,
    ExpectedChart,
    ExpectedDashboard,
    ExpectedDashboardCatalog,
    ExpectedDataModel,
    catalog_unchanged,
    dashboard_catalog_matches,
    read_dashboard_catalog,
)
from ..features.dashboard.entities import is_deleted
from ..features.dashboard.lineage import finds_exactly, lineage_neighbors_are

SERVICE_ID = "00000000-0000-0000-0000-0000000000aa"


def _id(number: int) -> str:
    return f"00000000-0000-0000-0000-{number:012d}"


def _chart(name: str, number: int, **fields) -> Chart:
    return Chart.model_validate(
        {
            "id": _id(number),
            "name": name,
            "fullyQualifiedName": f"svc.{name}",
            "service": {"id": SERVICE_ID, "type": "dashboardService"},
            **fields,
        }
    )


def _dashboard(name: str, number: int, charts, **fields) -> Dashboard:
    return Dashboard.model_validate(
        {
            "id": _id(number),
            "name": name,
            "fullyQualifiedName": f"svc.{name}",
            "service": {"id": SERVICE_ID, "type": "dashboardService"},
            "charts": charts,
            **fields,
        }
    )


def _ref(chart: Chart, **overrides) -> dict:
    return {"id": str(chart.id.root), "type": "chart", "fullyQualifiedName": chart.fullyQualifiedName.root, **overrides}


@pytest.fixture
def charts():
    return (
        _chart("101", 101, displayName="Daily revenue", chartType="Bar"),
        _chart("102", 102, displayName="Costs", chartType="Table"),
    )


@pytest.fixture
def snapshot(charts):
    revenue, costs = charts
    return DashboardSnapshot(
        DashboardService.model_validate({"id": SERVICE_ID, "name": "svc", "serviceType": "Metabase"}),
        (
            _dashboard("42", 42, [_ref(revenue)], displayName="Revenue", project="Finance"),
            _dashboard("43", 43, [_ref(costs)], displayName="Costs"),
        ),
        charts,
    )


@pytest.fixture
def expected():
    return ExpectedDashboardCatalog(
        "svc",
        dashboards=(
            ExpectedDashboard("42", frozenset({"101"}), display_name="Revenue", project="Finance"),
            ExpectedDashboard("43", frozenset({"102"}), display_name="Costs"),
        ),
        charts=(
            ExpectedChart("101", display_name="Daily revenue", chart_type=ChartType.Bar),
            ExpectedChart("102", display_name="Costs", chart_type=ChartType.Table),
        ),
    )


def test_matching_snapshot_passes(snapshot, expected):
    dashboard_catalog_matches(expected)(snapshot)


def _replace(snapshot, **changes):
    return DashboardSnapshot(**{**snapshot.__dict__, **changes})


@pytest.mark.parametrize(
    "mutate, message",
    [
        pytest.param(
            lambda s, c: _replace(s, dashboards=(s.dashboards[0],)),
            "dashboard[svc.43]: missing",
            id="missing-dashboard",
        ),
        pytest.param(
            lambda s, c: _replace(s, charts=(*s.charts, _chart("103", 103))),
            "chart[svc.103]: unexpected",
            id="extra-chart",
        ),
        pytest.param(
            lambda s, c: _replace(s, charts=(*s.charts, s.charts[0])),
            "chart[svc.101]: duplicate",
            id="duplicate-fqn",
        ),
        pytest.param(
            lambda s, c: _replace(
                s,
                dashboards=(
                    _dashboard("42", 42, [_ref(c[1])], displayName="Revenue", project="Finance"),
                    s.dashboards[1],
                ),
            ),
            "dashboard[svc.42].charts: missing ['svc.101'], unexpected ['svc.102']",
            id="wrong-link",
        ),
        pytest.param(
            lambda s, c: _replace(
                s, dashboards=(_dashboard("42", 42, None, displayName="Revenue", project="Finance"), s.dashboards[1])
            ),
            "dashboard[svc.42].charts: missing (None)",
            id="charts-none",
        ),
        pytest.param(
            lambda s, c: _replace(
                s,
                dashboards=(
                    _dashboard("42", 42, [_ref(c[0]), _ref(c[0])], displayName="Revenue", project="Finance"),
                    s.dashboards[1],
                ),
            ),
            "duplicate links ['svc.101']",
            id="duplicate-link",
        ),
        pytest.param(
            lambda s, c: _replace(
                s,
                dashboards=(
                    _dashboard("42", 42, [_ref(c[0], id=_id(102))], displayName="Revenue", project="Finance"),
                    s.dashboards[1],
                ),
            ),
            "reference id",
            id="reference-uuid",
        ),
        pytest.param(
            lambda s, c: _replace(
                s,
                dashboards=(
                    _dashboard("42", 42, [_ref(c[0], type="dashboard")], displayName="Revenue", project="Finance"),
                    s.dashboards[1],
                ),
            ),
            "reference type 'dashboard'",
            id="reference-type",
        ),
        pytest.param(
            lambda s, c: _replace(
                s,
                dashboards=(
                    _dashboard("42", 42, [_ref(c[0])], displayName="Revenue", project="Sales"),
                    s.dashboards[1],
                ),
            ),
            "dashboard[svc.42].project: expected 'Finance', actual 'Sales'",
            id="project",
        ),
        pytest.param(
            lambda s, c: _replace(
                s, charts=(_chart("101", 101, displayName="Daily revenue", chartType="Line"), s.charts[1])
            ),
            "chart[svc.101].chartType",
            id="chart-type",
        ),
        pytest.param(
            lambda s, c: _replace(
                s,
                datamodels=(
                    DashboardDataModel.model_validate(
                        {
                            "id": _id(7),
                            "name": "m",
                            "fullyQualifiedName": "svc.model.m",
                            "dataModelType": "MetabaseDataModel",
                            "columns": [],
                        }
                    ),
                ),
            ),
            "dataModel[svc.model.m]: unexpected",
            id="extra-datamodel",
        ),
        pytest.param(lambda s, c: _replace(s, service=None), "dashboard service svc missing", id="no-service"),
    ],
)
def test_wrong_observations_fail(snapshot, charts, expected, mutate, message):
    with pytest.raises(AssertionError, match=None) as error:
        dashboard_catalog_matches(expected)(mutate(snapshot, charts))
    assert message in str(error.value)


@pytest.mark.parametrize(
    "build, error",
    [
        (lambda: ExpectedDashboardCatalog("svc", (ExpectedDashboard("42", frozenset({"9"})),)), "undeclared charts"),
        (lambda: ExpectedDashboardCatalog("svc", (ExpectedDashboard("42"), ExpectedDashboard("42"))), "duplicate"),
        (lambda: ExpectedDashboardCatalog("", ()), "service_name"),
        (lambda: ExpectedDashboardCatalog("svc", [ExpectedDashboard("42")]), "tuple"),
        (
            lambda: ExpectedDashboardCatalog(
                "svc", (ExpectedDashboard("42", datamodels=frozenset({"m"})),), datamodels=(ExpectedDataModel("n"),)
            ),
            "undeclared data models",
        ),
        (lambda: ExpectedDashboardCatalog("svc", (ExpectedDashboard("42", tags={"Src.a"}),)), "tags must be"),
    ],
)
def test_invalid_expectations_fail_before_polling(build, error):
    with pytest.raises((TypeError, ValueError), match=error):
        build()


def _tagged(*tags: str) -> list[dict]:
    return [{"tagFQN": tag, "source": "Classification", "labelType": "Automated", "state": "Confirmed"} for tag in tags]


@pytest.mark.parametrize(
    "observed, message",
    [
        pytest.param(_tagged("Src.a", "Src.b"), None, id="exact"),
        pytest.param(_tagged("Src.a"), "tags: expected", id="missing-tag"),
        pytest.param(_tagged("Src.a", "Src.b", "Src.c"), "tags: expected", id="extra-tag"),
        pytest.param(None, "tags: expected", id="no-tags"),
    ],
)
def test_dashboard_tags_are_exact_when_declared(snapshot, charts, expected, observed, message):
    revenue = charts[0]
    tagged = _dashboard("42", 42, [_ref(revenue)], displayName="Revenue", project="Finance", tags=observed)
    observation = _replace(snapshot, dashboards=(tagged, snapshot.dashboards[1]))
    declared = ExpectedDashboardCatalog(
        "svc",
        (replace(expected.dashboards[0], tags=frozenset({"Src.a", "Src.b"})), expected.dashboards[1]),
        expected.charts,
    )
    # Undeclared tags stay unchecked, so the shared expectation still matches any observed tags.
    dashboard_catalog_matches(expected)(observation)
    if message is None:
        dashboard_catalog_matches(declared)(observation)
        return
    with pytest.raises(AssertionError) as error:
        dashboard_catalog_matches(declared)(observation)
    assert message in str(error.value)


def test_an_empty_tag_set_requires_an_untagged_dashboard(snapshot, charts, expected):
    tagged = _dashboard("42", 42, [_ref(charts[0])], displayName="Revenue", project="Finance", tags=_tagged("Src.a"))
    declared = ExpectedDashboardCatalog(
        "svc", (replace(expected.dashboards[0], tags=frozenset()), expected.dashboards[1]), expected.charts
    )
    dashboard_catalog_matches(declared)(snapshot)
    with pytest.raises(AssertionError, match=r"tags: expected frozenset\(\), actual"):
        dashboard_catalog_matches(declared)(_replace(snapshot, dashboards=(tagged, snapshot.dashboards[1])))


def test_reader_consumes_every_page_so_a_page_two_extra_fails(snapshot, charts, expected):
    """A dashboard only on the second page still reaches the checker and fails it."""
    extra = _dashboard("44", 44, [], displayName="Extra")

    def payload(entity):
        return entity.model_dump(mode="json", exclude_none=True)

    routes = {
        "/dashboards?limit=100&fields=charts,dataModels,tags": (
            [payload(item) for item in snapshot.dashboards],
            {"after": "page-2"},
        ),
        "/dashboards?limit=100&after=page-2&fields=charts,dataModels,tags": ([payload(extra)], {}),
        "/charts?limit=100": ([payload(item) for item in charts], {}),
        "/dashboard/datamodels?limit=100": ([], {}),
    }

    def get(path, data=None, **_options):
        if path == "/services/dashboardServices/name/svc":
            return payload(snapshot.service)
        entities, paging = routes[path]
        assert data == {"service": "svc"}
        return {"data": entities, "paging": {"total": len(entities), **paging}}

    om = OpenMetadata(
        OpenMetadataConnection(
            hostPort="http://127.0.0.1:9/api",
            authProvider="openmetadata",
            securityConfig={"jwtToken": "placeholder"},
            enableVersionValidation=False,
        )
    )
    om.client = SimpleNamespace(get=get)
    observed = read_dashboard_catalog(om, "svc")
    assert [item.name.root for item in observed.dashboards] == ["42", "43", "44"]
    with pytest.raises(AssertionError, match=r"dashboard\[svc.44\]: unexpected"):
        dashboard_catalog_matches(expected)(observed)


def _graph():
    return {
        "entity": {"id": "d", "type": "dashboard", "fullyQualifiedName": "svc.42"},
        "nodes": [
            {"id": "t1", "type": "table", "fullyQualifiedName": "db.e2e.s.orders"},
            {"id": "t2", "type": "table", "fullyQualifiedName": "db.e2e.s.customers"},
            {"id": "c", "type": "chart", "fullyQualifiedName": "svc.101"},
        ],
        "upstreamEdges": [
            {"fromEntity": "t1", "toEntity": "d"},
            {"fromEntity": "t2", "toEntity": "t1"},
        ],
        "downstreamEdges": [{"fromEntity": "d", "toEntity": "c"}],
    }


def test_lineage_neighbors_are_exact_and_directional():
    graph = _graph()
    lineage_neighbors_are(upstream=[("table", "db.e2e.s.orders")], downstream=[("chart", "svc.101")])(graph)
    wrong = [
        {
            "upstream": [("table", "db.e2e.s.orders"), ("table", "db.e2e.s.customers")],
            "downstream": [("chart", "svc.101")],
        },
        {"upstream": [], "downstream": [("chart", "svc.101")]},
        {"upstream": [("table", "db.e2e.s.orders")]},
        {"upstream": [("chart", "svc.101")], "downstream": [("table", "db.e2e.s.orders")]},
        {"upstream": [("dashboard", "db.e2e.s.orders")], "downstream": [("chart", "svc.101")]},
    ]
    for neighbors in wrong:
        with pytest.raises(AssertionError):
            lineage_neighbors_are(**neighbors)(deepcopy(graph))
    with pytest.raises(AssertionError, match="entity not found"):
        lineage_neighbors_are()(None)


def test_lineage_and_search_options_fail_before_polling():
    for neighbors in ([("table",)], [("", "x")], [("table", "x"), ("table", "x")]):
        with pytest.raises(ValueError):
            lineage_neighbors_are(upstream=neighbors)
    with pytest.raises(ValueError):
        finds_exactly()
    finds_exactly("a", "b")(("a", "b"))
    with pytest.raises(AssertionError):
        finds_exactly("a")(("a", "b"))


def test_deleted_state_requires_the_entity(charts):
    is_deleted(deleted=False)(charts[0])
    with pytest.raises(AssertionError):
        is_deleted(deleted=True)(charts[0])
    with pytest.raises(AssertionError, match="entity missing"):
        is_deleted(deleted=False)(None)


def test_an_unchanged_catalog_keeps_every_id_and_version(snapshot, charts, expected):
    _, costs = charts
    assert set(snapshot.identities()) == {"Dashboard:svc.42", "Dashboard:svc.43", "Chart:svc.101", "Chart:svc.102"}
    unchanged = catalog_unchanged(expected, snapshot)
    unchanged(replace(snapshot))
    # Same names and fields, so only the identity check can tell them apart.
    re_versioned = replace(
        snapshot, charts=(_chart("101", 101, version=0.2, displayName="Daily revenue", chartType="Bar"), costs)
    )
    new = _chart("101", 901, displayName="Daily revenue", chartType="Bar")
    relinked = _dashboard("42", 42, [_ref(new)], displayName="Revenue", project="Finance")
    recreated = replace(snapshot, dashboards=(relinked, snapshot.dashboards[1]), charts=(new, costs))
    for changed in (re_versioned, recreated):
        dashboard_catalog_matches(expected)(changed)
        with pytest.raises(AssertionError, match=r"re-versioned unchanged entities: \['Chart:svc.101'\]"):
            unchanged(changed)


def test_a_dashboard_version_change_is_seen_when_a_chart_shares_its_fqn():
    """Metabase dashboard 7 and chart 7 share `svc.7`; an unchanged chart must not hide the dashboard."""
    chart = _chart("7", 107, displayName="Seven", chartType="Bar")
    dashboard = _dashboard("7", 7, [_ref(chart)], displayName="Seven")
    service = DashboardService.model_validate({"id": SERVICE_ID, "name": "svc", "serviceType": "Metabase"})
    before = DashboardSnapshot(service, (dashboard,), (chart,))
    expected = ExpectedDashboardCatalog(
        "svc",
        dashboards=(ExpectedDashboard("7", frozenset({"7"}), display_name="Seven"),),
        charts=(ExpectedChart("7", display_name="Seven", chart_type=ChartType.Bar),),
    )
    re_versioned = replace(before, dashboards=(_dashboard("7", 7, [_ref(chart)], version=0.2, displayName="Seven"),))
    with pytest.raises(AssertionError, match=r"\['Dashboard:svc.7'\]"):
        catalog_unchanged(expected, before)(re_versioned)
