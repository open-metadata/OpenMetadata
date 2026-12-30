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
"""The Metabase questions and dashboards each test owns, declared independently of the connector.

Questions read the Postgres fixture's `customers` and `transactions` tables in the test's own schema.
Native questions name the schema explicitly, so the connector's SQL lineage resolves them the same
way the query-builder questions resolve through Metabase's table metadata.
"""

from __future__ import annotations

from dataclasses import dataclass


@dataclass(frozen=True)
class CardSeed:
    """A Metabase question: native SQL (`sql`) or a query-builder read of one table (`source_table`)."""

    key: str
    name: str
    slug: str
    display: str
    description: str | None = None
    sql: str | None = None
    source_table: str | None = None

    def __post_init__(self) -> None:
        if (self.sql is None) == (self.source_table is None):
            raise ValueError(f"card {self.key} needs exactly one of sql and source_table")


@dataclass(frozen=True)
class DashboardSeed:
    key: str
    name: str
    slug: str
    cards: tuple[str, ...]
    description: str | None = None


def card_seeds(schema: str) -> tuple[CardSeed, ...]:
    return (
        CardSeed(
            "revenue",
            "Revenue by customer Query",
            "revenue-by-customer-query",
            "bar",
            "Settled revenue per customer.",
            sql=(
                f"SELECT c.name, SUM(t.amount) AS revenue FROM {schema}.transactions t "
                f"JOIN {schema}.customers c ON c.id = t.customer_id GROUP BY c.name"
            ),
        ),
        CardSeed("transactions", "Transactions Query", "transactions-query", "line", source_table="transactions"),
        CardSeed(
            "customers",
            "Customers Question",
            "customers-question",
            "table",
            "Every customer.",
            source_table="customers",
        ),
        CardSeed(
            "statuses",
            "Customer statuses Question",
            "customer-statuses-question",
            "pie",
            sql=f"SELECT status, COUNT(*) AS customers FROM {schema}.customers GROUP BY status",
        ),
    )


# `revenue` sits on both dashboards; `statuses` sits on none, so the connector files it under its
# synthetic `default` dashboard.
DASHBOARD_SEEDS = (
    DashboardSeed(
        "sales", "Sales overview", "sales-overview", ("revenue", "transactions"), "Revenue and transactions."
    ),
    DashboardSeed("health", "Customer health", "customer-health", ("customers", "revenue")),
)
