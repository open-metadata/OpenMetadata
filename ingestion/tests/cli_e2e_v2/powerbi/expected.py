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
"""Expected OM entities for one owned workspace, and for the check-only tile dashboard.

Names are the IDs PowerBI assigned at import; display names, pages, URLs, types and columns are
authored from `baseline.py`, never read back from the connector or from OM.
"""

from __future__ import annotations

from dataclasses import dataclass
from typing import TYPE_CHECKING

from metadata.generated.schema.entity.data.chart import ChartType
from metadata.generated.schema.entity.data.dashboard import DashboardType
from metadata.generated.schema.entity.data.dashboardDataModel import DataModelType

from ..features.dashboard.catalog import (
    ExpectedChart,
    ExpectedDashboard,
    ExpectedDashboardCatalog,
    ExpectedDataModel,
)
from .baseline import (
    OWNED_DASHBOARD,
    REPORTS,
    REPORTS_BY_KEY,
    SOURCE_WORKSPACE_ID,
    SOURCE_WORKSPACE_NAME,
    TILE_DASHBOARD,
)

if TYPE_CHECKING:
    from collections.abc import Iterable, Mapping

    from .source import OwnedWorkspace

APP = "https://app.powerbi.com"
ALL_REPORTS = tuple(report.key for report in REPORTS)


def report_url(workspace_id: str, report_id: str, page: str) -> str:
    return f"{APP}/groups/{workspace_id}/reports/{report_id}/{page}?experience=power-bi"


@dataclass(frozen=True)
class ExpectedColumn:
    name: str
    data_type: str
    data_type_display: str
    children: tuple[ExpectedColumn, ...] = ()


@dataclass(frozen=True)
class ExpectedPowerBIModel:
    """A dataset's data model: its type, description and every table with its columns, in order."""

    name: str
    display_name: str
    description: str | None
    model_type: DataModelType
    project: str
    source_url: str
    columns: tuple[ExpectedColumn, ...]


def _report_charts(workspace_id: str, report_id: str, key: str, pages: Iterable[str] | None) -> list[ExpectedChart]:
    return [
        ExpectedChart(
            f"{report_id}_{page.name}",
            display_name=page.display_name,
            chart_type=ChartType.Other,
            source_url=report_url(workspace_id, report_id, page.name),
        )
        for page in REPORTS_BY_KEY[key].pages
        if pages is None or page.display_name in pages
    ]


def owned_expected(
    service_name: str,
    workspace: OwnedWorkspace,
    *,
    reports: Iterable[str] = ALL_REPORTS,
    pages: Mapping[str, Iterable[str]] | None = None,
    dashboard: bool = True,
    datamodels: Iterable[str] = (),
) -> ExpectedDashboardCatalog:
    """The complete catalog when exactly these reports (with these page display names), the empty
    dashboard when `dashboard`, and these datasets reach the service."""
    pages = pages or {}
    dashboards: list[ExpectedDashboard] = []
    charts: list[ExpectedChart] = []
    for key in reports:
        report_id = workspace.report_ids[key]
        report_charts = _report_charts(workspace.id, report_id, key, pages.get(key))
        charts.extend(report_charts)
        dashboards.append(
            ExpectedDashboard(
                report_id,
                frozenset(chart.name for chart in report_charts),
                display_name=key,
                project=workspace.name,
                source_url=report_url(workspace.id, report_id, REPORTS_BY_KEY[key].pages[0].name),
            )
        )
    if dashboard:
        assert workspace.dashboard_id is not None
        dashboards.append(
            ExpectedDashboard(
                workspace.dashboard_id,
                display_name=OWNED_DASHBOARD,
                project=workspace.name,
                source_url=f"{APP}/groups/{workspace.id}/dashboards/{workspace.dashboard_id}?experience=power-bi",
            )
        )
    models = tuple(ExpectedDataModel(workspace.dataset_ids[key], display_name=key) for key in datamodels)
    return ExpectedDashboardCatalog(service_name, tuple(dashboards), tuple(charts), models)


def dashboard_types(workspace: OwnedWorkspace, *, reports: Iterable[str] = ALL_REPORTS, dashboard: bool = True):
    """Dashboard name -> PowerBI kind: reports and dashboards are both OM dashboards."""
    types = {workspace.report_ids[key]: DashboardType.Report for key in reports}
    if dashboard:
        assert workspace.dashboard_id is not None
        types[workspace.dashboard_id] = DashboardType.Dashboard
    return types


def owned_models(workspace: OwnedWorkspace, keys: Iterable[str] = ALL_REPORTS) -> tuple[ExpectedPowerBIModel, ...]:
    return tuple(
        ExpectedPowerBIModel(
            name=workspace.dataset_ids[key],
            display_name=key,
            description=None,  # the import drops the source dataset's description
            model_type=DataModelType.PowerBIDataModel,
            project=workspace.name,
            source_url=f"{APP}/groups/{workspace.id}/datasets/{workspace.dataset_ids[key]}/details?experience=power-bi",
            columns=tuple(
                ExpectedColumn(
                    table.name,
                    "TABLE",
                    # The server lower-cases a top-level column's dataTypeDisplay, for every entity.
                    "powerbi table",
                    tuple(ExpectedColumn(column.name, column.om_type, column.source_type) for column in table.columns),
                )
                for table in REPORTS_BY_KEY[key].tables
            ),
        )
        for key in keys
    )


def tile_dashboard_expected(
    service_name: str, report_id: str
) -> tuple[ExpectedDashboardCatalog, dict[str, DashboardType]]:
    """The check-only slice of the source workspace: the tile dashboard and the report its tile pins."""
    (tile,) = TILE_DASHBOARD.tiles
    key = tile.report_key
    report_charts = _report_charts(SOURCE_WORKSPACE_ID, report_id, key, None)
    tile_chart = ExpectedChart(
        tile.id,
        display_name=tile.title,
        chart_type=ChartType.Other,
        source_url=f"{APP}/groups/{SOURCE_WORKSPACE_ID}/reports/{report_id}",
    )
    catalog = ExpectedDashboardCatalog(
        service_name,
        (
            ExpectedDashboard(
                TILE_DASHBOARD.id,
                frozenset({tile.id}),
                display_name=TILE_DASHBOARD.display_name,
                project=SOURCE_WORKSPACE_NAME,
                source_url=f"{APP}/groups/{SOURCE_WORKSPACE_ID}/dashboards/{TILE_DASHBOARD.id}?experience=power-bi",
            ),
            ExpectedDashboard(
                report_id,
                frozenset(chart.name for chart in report_charts),
                display_name=key,
                project=SOURCE_WORKSPACE_NAME,
                source_url=report_url(SOURCE_WORKSPACE_ID, report_id, REPORTS_BY_KEY[key].pages[0].name),
            ),
        ),
        (tile_chart, *report_charts),
    )
    return catalog, {TILE_DASHBOARD.id: DashboardType.Dashboard, report_id: DashboardType.Report}
