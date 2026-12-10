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
"""The Redash queries, visualizations and dashboards each test owns, declared independently of the connector.

Queries read the Postgres fixture's `customers` and `transactions` tables in the test's own schema
and name that schema explicitly, which is all the connector's SQL lineage has to go on. A dashboard
chart is a widget: one visualization placed on one dashboard, so the same visualization or query on
two dashboards is two charts.
"""

from __future__ import annotations

from dataclasses import dataclass


@dataclass(frozen=True)
class QuerySeed:
    key: str
    name: str
    sql: str


@dataclass(frozen=True)
class VisualizationSeed:
    """A visualization of one query; `series` is a CHART's `globalSeriesType`."""

    key: str
    query: str
    type: str
    name: str
    description: str | None = None
    series: str | None = None

    def __post_init__(self) -> None:
        if (self.type == "CHART") != (self.series is not None):
            raise ValueError(f"visualization {self.key}: a series type is set exactly on CHART visualizations")


@dataclass(frozen=True)
class DashboardSeed:
    """A published dashboard: an optional text box first, then one widget per visualization, in order.

    `tags` are suffixes; the source prefixes them with the test's namespace so parallel tests never
    share a tag in OM's global `RedashTags` classification.
    """

    key: str
    name: str
    visualizations: tuple[str, ...]
    tags: tuple[str, ...] = ()
    text: str | None = None


def query_seeds(schema: str) -> tuple[QuerySeed, ...]:
    return (
        QuerySeed(
            "revenue",
            "Revenue by customer Query",
            f"SELECT c.full_name, SUM(t.amount) AS revenue FROM {schema}.transactions t "
            f"JOIN {schema}.customers c ON c.id = t.customer_id GROUP BY c.full_name",
        ),
        QuerySeed("transactions", "Transactions Query", f"SELECT id, customer_id, amount FROM {schema}.transactions"),
        QuerySeed("customers", "Customers Query", f"SELECT id, full_name, status FROM {schema}.customers"),
    )


VISUALIZATION_SEEDS = (
    VisualizationSeed(
        "revenue_bars", "revenue", "CHART", "Revenue bars", "Settled revenue per customer.", series="column"
    ),
    VisualizationSeed("transactions_line", "transactions", "CHART", "Transactions over time", series="line"),
    VisualizationSeed("customers_table", "customers", "TABLE", "Customers table", "Every customer."),
    VisualizationSeed("revenue_table", "revenue", "TABLE", "Revenue table"),
)

# The revenue query sits on both dashboards, through a different visualization on each. The text box
# comes first on `sales`, so a description taken from the last widget instead of the text box is lost.
DASHBOARD_SEEDS = (
    DashboardSeed(
        "sales",
        "Sales Overview",
        ("revenue_bars", "transactions_line"),
        tags=("sales", "finance"),
        text="Revenue and transactions.",
    ),
    DashboardSeed("health", "Customer Health", ("customers_table", "revenue_table"), tags=("finance",)),
)
