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
"""Expected OM dashboards and charts for one test's Redash content.

Dashboards are named by their Redash ID and charts by their widget ID, both assigned at creation.
Display names, descriptions, tags, chart types and URLs are authored here from the seeds, not taken
from the connector or from OM: a chart shows its query's name, a dashboard's description is its text
box, and a CHART visualization's type is its series type.
"""

from __future__ import annotations

from typing import TYPE_CHECKING

from metadata.generated.schema.entity.data.chart import ChartType

from ..features.dashboard.catalog import ExpectedChart, ExpectedDashboard, ExpectedDashboardCatalog

if TYPE_CHECKING:
    from collections.abc import Mapping

    from .source import RedashSource

TAG_CLASSIFICATION = "RedashTags"

CHART_TYPES = {
    "revenue_bars": ChartType.Bar,
    "transactions_line": ChartType.Line,
    "customers_table": ChartType.Table,
    "revenue_table": ChartType.Table,
}

FULL_LAYOUT: dict[str, tuple[str, ...]] = {
    "sales": ("revenue_bars", "transactions_line"),
    "health": ("customers_table", "revenue_table"),
}


def dashboard_url(source: RedashSource, key: str) -> str:
    return f"{source.instance.base_url}/dashboards/{source.dashboard_ids[key]}"


def redash_expected(
    service_name: str,
    source: RedashSource,
    layout: Mapping[str, tuple[str, ...]] = FULL_LAYOUT,
    *,
    tags: bool = True,
) -> ExpectedDashboardCatalog:
    """The complete catalog when exactly the dashboards in `layout` hold exactly the listed visualizations.

    Every widget listed in `layout` is expected as a chart; no other is. With `tags=False` every
    dashboard must carry no tag at all.
    """
    charts = []
    dashboards = []
    for key, visualizations in layout.items():
        seed = source.dashboards[key]
        url = dashboard_url(source, key)
        chart_names = []
        for visualization in visualizations:
            name = str(source.widget_ids[f"{key}.{visualization}"])
            declared = source.visualizations[visualization]
            chart_names.append(name)
            charts.append(
                ExpectedChart(
                    name,
                    display_name=source.queries[declared.query].name,
                    chart_type=CHART_TYPES[visualization],
                    description=declared.description,
                    source_url=url,
                )
            )
        dashboards.append(
            ExpectedDashboard(
                str(source.dashboard_ids[key]),
                frozenset(chart_names),
                display_name=seed.name,
                description=seed.text,
                source_url=url,
                tags=frozenset(f"{TAG_CLASSIFICATION}.{tag}" for tag in source.tags(key)) if tags else frozenset(),
            )
        )
    return ExpectedDashboardCatalog(service_name, tuple(dashboards), tuple(charts))
