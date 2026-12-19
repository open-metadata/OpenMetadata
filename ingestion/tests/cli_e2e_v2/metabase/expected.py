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
"""Expected OM dashboards and charts for one test's Metabase content.

Names are the IDs Metabase assigned at creation; display names, descriptions, chart types and URLs
are authored here from the seeds, not taken from the connector or from OM.
"""

from __future__ import annotations

from typing import TYPE_CHECKING

from metadata.generated.schema.entity.data.chart import ChartType

from ..features.dashboard.catalog import ExpectedChart, ExpectedDashboard, ExpectedDashboardCatalog

if TYPE_CHECKING:
    from collections.abc import Mapping

    from .source import MetabaseSource

DEFAULT_DASHBOARD = "default"
"""The synthetic dashboard the connector files questions under when no dashboard holds them."""

CHART_TYPES = {
    "revenue": ChartType.Bar,
    "transactions": ChartType.Line,
    "customers": ChartType.Table,
    "statuses": ChartType.Pie,
}

FULL_LAYOUT: dict[str, tuple[str, ...]] = {
    "sales": ("revenue", "transactions"),
    "health": ("customers", "revenue"),
    DEFAULT_DASHBOARD: ("statuses",),
}


def metabase_expected(
    service_name: str,
    source: MetabaseSource,
    layout: Mapping[str, tuple[str, ...]] = FULL_LAYOUT,
) -> ExpectedDashboardCatalog:
    """The complete catalog when exactly the dashboards in `layout` hold exactly the listed charts.

    Every chart linked anywhere in `layout` is expected; no other chart is.
    """
    base_url = source.instance.base_url
    chart_keys = {key for keys in layout.values() for key in keys}
    charts = tuple(
        ExpectedChart(
            str(source.card_ids[key]),
            display_name=source.cards[key].name,
            chart_type=CHART_TYPES[key],
            description=source.cards[key].description,
            source_url=f"{base_url}/question/{source.card_ids[key]}-{source.cards[key].slug}",
        )
        for key in sorted(chart_keys)
    )
    dashboards = []
    for key, linked in layout.items():
        chart_names = frozenset(str(source.card_ids[card]) for card in linked)
        if key == DEFAULT_DASHBOARD:
            dashboards.append(ExpectedDashboard(DEFAULT_DASHBOARD, chart_names, project=DEFAULT_DASHBOARD))
            continue
        seed = source.dashboards[key]
        dashboard_id = source.dashboard_ids[key]
        dashboards.append(
            ExpectedDashboard(
                str(dashboard_id),
                chart_names,
                display_name=seed.name,
                description=seed.description,
                project=source.collection_name,
                source_url=f"{base_url}/dashboard/{dashboard_id}-{seed.slug}",
            )
        )
    return ExpectedDashboardCatalog(service_name, tuple(dashboards), charts)
