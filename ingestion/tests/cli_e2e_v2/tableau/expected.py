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
"""Expected OM entities for Tableau workbooks, from the baseline and what Tableau REST returned.

OM names a dashboard by its workbook LUID, a chart by its view LUID and a data model by its
Metadata API ID. Those IDs, names and URLs come from Tableau when setup reads or publishes the
content; nothing here is read back from the connector or from OM.
"""

from __future__ import annotations

from typing import TYPE_CHECKING
from urllib.parse import urlparse

from metadata.generated.schema.entity.data.chart import ChartType
from metadata.generated.schema.entity.data.dashboardDataModel import DataModelType
from metadata.generated.schema.entity.data.table import DataType

from ..features.dashboard.catalog import ExpectedChart, ExpectedDashboard, ExpectedDashboardCatalog, ExpectedDataModel
from ..server import Env
from . import baseline
from .checks import ExpectedColumn, ExpectedTableauDataModel

if TYPE_CHECKING:
    from collections.abc import Iterable

    from .catalog import WorkbookCatalog
    from .source import PublishedView, PublishedWorkbook

TAG_CLASSIFICATION = "TableauTags"


def _host() -> str:
    return Env("E2E_TABLEAU_HOST_PORT").get().rstrip("/")


def dashboard_url(workbook: PublishedWorkbook) -> str:
    """The workbook's own web page, `<host>/#/site/<site>/workbooks/<id>/views`."""
    return f"{_host()}/#{urlparse(workbook.webpage_url).fragment}/views"


def chart_url(workbook: PublishedWorkbook, view: PublishedView) -> str:
    """The view's page; REST gives its content URL as `<workbook>/sheets/<view>`."""
    workbook_part, sheets, view_part = view.content_url.split("/")
    assert sheets == "sheets" and workbook_part == workbook.content_url, view.content_url
    return f"{_host()}#/site/{Env('E2E_TABLEAU_SITE').get()}/views/{workbook_part}/{view_part}"


def tag_fqns(tags: Iterable[str]) -> frozenset[str]:
    return frozenset(f"{TAG_CLASSIFICATION}.{tag}" for tag in tags)


def expected_charts(workbook: PublishedWorkbook, views: Iterable[str] | None = None) -> tuple[ExpectedChart, ...]:
    names = {view.name for view in baseline.VIEWS} if views is None else set(views)
    return tuple(
        ExpectedChart(
            view.luid,
            display_name=view.name,
            # Tableau's sheet types (worksheet, dashboard, story) have no OM equivalent.
            chart_type=ChartType.Other,
            source_url=chart_url(workbook, view),
        )
        for view in workbook.views
        if view.name in names
    )


def expected_dashboard(
    workbook: PublishedWorkbook,
    charts: tuple[ExpectedChart, ...],
    datamodels: frozenset[str] = frozenset(),
) -> ExpectedDashboard:
    return ExpectedDashboard(
        workbook.luid,
        frozenset(chart.name for chart in charts),
        datamodels,
        display_name=workbook.name,
        project=workbook.project,
        source_url=dashboard_url(workbook),
    )


def tableau_expected(
    service_name: str,
    workbooks: Iterable[tuple[PublishedWorkbook, Iterable[str] | None]],
    catalog: WorkbookCatalog | None = None,
) -> ExpectedDashboardCatalog:
    """The complete service: each workbook with the named views (all when `None`).

    With `catalog`, the workbook's embedded and published data sources are expected too, both
    linked to the dashboard.
    """
    dashboards, charts = [], []
    for workbook, views in workbooks:
        workbook_charts = expected_charts(workbook, views)
        charts.extend(workbook_charts)
        models = (
            frozenset({catalog.embedded_datasource_id, catalog.published_datasource_id})
            if catalog is not None
            else frozenset()
        )
        dashboards.append(expected_dashboard(workbook, workbook_charts, models))
    datamodels = (
        (
            ExpectedDataModel(catalog.embedded_datasource_id, display_name=baseline.DATASOURCE_NAME),
            ExpectedDataModel(catalog.published_datasource_id, display_name=baseline.DATASOURCE_NAME),
        )
        if catalog is not None
        else ()
    )
    return ExpectedDashboardCatalog(service_name, tuple(dashboards), tuple(charts), datamodels)


# Tableau's remote type names for Redshift columns -> OM column types.
_OM_TYPES = {"i4": DataType.INT, "wstr": DataType.STRING, "numeric": DataType.NUMERIC, "date": DataType.DATE}
_TABLEAU_FIELD = "tableau field"


def expected_columns() -> dict[str, ExpectedColumn]:
    """A field mirroring one same-named column takes that column's type. Any other field is a RECORD
    whose children are the upstream columns it reads: one per column for a calculated field, none
    for the custom-SQL table field, which reads none."""
    columns = {name: ExpectedColumn(_OM_TYPES[remote], remote) for name, remote in baseline.REMOTE_TYPES.items()}
    for name in baseline.PUBLISHED_FIELDS.keys() - baseline.REMOTE_TYPES.keys():
        reads = baseline.CALCULATED_FIELD_COLUMNS.get(name, ())
        columns[name] = ExpectedColumn(DataType.RECORD, _TABLEAU_FIELD, len(reads))
    return columns


def expected_datamodels(
    catalog: WorkbookCatalog, *, columns: bool = False, sql: bool = False
) -> dict[str, ExpectedTableauDataModel]:
    """Both data sources of the template, in its project; optionally their columns and custom SQL."""
    common = {
        "project": baseline.TEMPLATE_PROJECT,
        "columns": expected_columns() if columns else None,
        "sql": baseline.CUSTOM_SQL if sql else None,
        "check_sql": sql,
    }
    return {
        catalog.embedded_datasource_id: ExpectedTableauDataModel(DataModelType.TableauEmbeddedDatasource, **common),
        catalog.published_datasource_id: ExpectedTableauDataModel(DataModelType.TableauPublishedDatasource, **common),
    }
