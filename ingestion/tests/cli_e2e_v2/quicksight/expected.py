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
"""Expected OM dashboards, charts and data models for one test's QuickSight run.

Dashboards are named by their dashboard ID, charts by their sheet ID and data models by their dataset
ID, all chosen by the suite. Display names, descriptions, URLs and column types are authored here
from the seeds, not taken from the connector or from OM.
"""

from __future__ import annotations

from typing import TYPE_CHECKING

from metadata.generated.schema.entity.data.chart import ChartType

from ..features.dashboard.catalog import ExpectedChart, ExpectedDashboard, ExpectedDashboardCatalog, ExpectedDataModel
from .baseline import DATASETS, FULL_LAYOUT, TABLES

if TYPE_CHECKING:
    from collections.abc import Iterable, Mapping

    from metadata.generated.schema.entity.data.table import DataType

    from .source import QuickSightSource


def dashboard_url(source: QuickSightSource, key: str) -> str:
    return f"https://{source.account.region}.quicksight.aws.amazon.com/sn/dashboards/{source.dashboard_id(key)}"


def quicksight_expected(
    service_name: str,
    source: QuickSightSource,
    layout: Mapping[str, tuple[str, ...]] = FULL_LAYOUT,
    *,
    datasets: Iterable[str] = (),
) -> ExpectedDashboardCatalog:
    """The complete catalog when exactly the dashboards in `layout` hold exactly the listed sheets.

    The connector sets a dashboard's URL while it walks the dashboard's charts, so a dashboard whose
    every sheet is filtered out keeps whatever URL the previous dashboard left; that URL is unchecked.
    The connector never links data models to dashboards, so dashboards declare none.
    """
    charts = []
    dashboards = []
    for key, sheets in layout.items():
        url = dashboard_url(source, key)
        names = []
        for sheet in sheets:
            name = source.sheet_id(key, sheet)
            names.append(name)
            charts.append(
                ExpectedChart(
                    name, display_name=source.sheet_title(key, sheet), chart_type=ChartType.Other, source_url=url
                )
            )
        dashboards.append(
            ExpectedDashboard(
                source.dashboard_id(key),
                frozenset(names),
                display_name=source.dashboard_name(key),
                description=source.dashboards[key].description,
                source_url=url if sheets else None,
            )
        )
    models = tuple(
        ExpectedDataModel(source.dataset_id(key), display_name=source.dataset_title(key)) for key in datasets
    )
    return ExpectedDashboardCatalog(service_name, tuple(dashboards), tuple(charts), models)


def datamodel_columns(dataset: str) -> dict[str, DataType]:
    return {column.name: column.om_type for column in TABLES[DATASETS[dataset].table].columns}
