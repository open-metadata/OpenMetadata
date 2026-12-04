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
"""The reviewed PowerBI fixture, declared independently of the connector.

The source workspace is shared with the v1 nightly and with people, so the suite never changes it.
Each test exports the three lineage reports from it, imports them into a workspace the test owns,
and ingests only that workspace. Everything here is checked against the live source before use: a
difference is fixture drift and fails setup loudly; update this file in a reviewed PR, never loosen
the check.

The service principal cannot create dashboard tiles (Clone Tile answers 401 for every target), so
an owned dashboard is always empty. The one tile the suite covers is read, check-only, from the
source workspace's `Lineage Test 1 Dashboard`.
"""

from __future__ import annotations

from dataclasses import dataclass

SOURCE_WORKSPACE_ID = "9d3cbb66-bdd8-4681-9ecf-acbe27fbccb5"
SOURCE_WORKSPACE_NAME = "Test_Workspace_2"

OWNED_WORKSPACE_PREFIX = "cli-e2e-v2-"
OWNED_DASHBOARD = "Owned empty dashboard"


@dataclass(frozen=True)
class Page:
    name: str
    display_name: str


@dataclass(frozen=True)
class Column:
    name: str
    source_type: str
    om_type: str


@dataclass(frozen=True)
class Table:
    name: str
    columns: tuple[Column, ...]
    redshift_table: str
    """The `dev.dbt_jaffle` table the table's M expression reads."""


@dataclass(frozen=True)
class Report:
    """A report and its dataset; both keep their names when imported, and both get new IDs."""

    key: str
    source_id: str
    source_dataset_id: str
    pages: tuple[Page, ...]
    dataset_description: str | None
    tables: tuple[Table, ...]

    @property
    def name(self) -> str:
        return self.key


def _columns(*pairs: tuple[str, str]) -> tuple[Column, ...]:
    om_types = {"Int64": "BIGINT", "String": "STRING", "DateTime": "DATETIME"}
    return tuple(Column(name, source_type, om_types[source_type]) for name, source_type in pairs)


_CUSTOMER_COLUMNS = _columns(
    ("customer_id", "Int64"),
    ("first_name", "String"),
    ("last_name", "String"),
    ("first_order", "DateTime"),
    ("most_recent_order", "DateTime"),
    ("number_of_orders", "Int64"),
    ("customer_lifetime_value", "Int64"),
)
_ORDER_COLUMNS = _columns(
    ("order_id", "Int64"),
    ("customer_id", "Int64"),
    ("order_date", "DateTime"),
    ("status", "String"),
    ("credit_card_amount", "Int64"),
    ("coupon_amount", "Int64"),
    ("bank_transfer_amount", "Int64"),
    ("gift_card_amount", "Int64"),
    ("amount", "Int64"),
)
_CUSTOMERS = Table("customers", _CUSTOMER_COLUMNS, "customers")
_ORDERS = Table("orders", _ORDER_COLUMNS, "orders")

REPORTS: tuple[Report, ...] = (
    Report(
        "lineagetest",
        "872e1f0c-500e-4e28-84d5-9eb067b4a05f",
        "f4fd30a6-57d6-4cf9-bd4b-de9c82d0a86c",
        (Page("ReportSection", "lineagetest1"), Page("ReportSectiona6ccd421ac8304526a0f", "test2")),
        "This is to test the description for powerbi",
        (_CUSTOMERS, _ORDERS),
    ),
    Report(
        "redshift_report_lineage",
        "3c8875f2-f68c-4d9a-bacb-4c4b6bf03a12",
        "c5bf4b57-1de4-4c7f-ae3a-b151f36a8260",
        (
            Page("ReportSection", "count of status by year"),
            Page("ReportSection6937772d99d42eb76e55", "sum of customers"),
        ),
        "description for redshift_report_lineage",
        (_CUSTOMERS, _ORDERS),
    ),
    Report(
        "pie_chart_redshift_lineage",
        "c9b7a5c2-ffaa-4411-a8e9-9099f584dbe9",
        "a7026844-8de5-4419-b312-3162da41ff41",
        (Page("ReportSection", "Page 1"),),
        None,
        (Table("customers_model", _CUSTOMER_COLUMNS, "customers_model"),),
    ),
)
REPORTS_BY_KEY = {report.key: report for report in REPORTS}

REDSHIFT_DATABASE = "dev"
REDSHIFT_SCHEMA = "dbt_jaffle"
REDSHIFT_TABLES = tuple(sorted({table.redshift_table for report in REPORTS for table in report.tables}))


@dataclass(frozen=True)
class SourceTile:
    id: str
    title: str
    report_key: str


@dataclass(frozen=True)
class SourceDashboard:
    """The check-only dashboard: one tile pinned from the `lineagetest` report."""

    id: str
    display_name: str
    tiles: tuple[SourceTile, ...]


TILE_DASHBOARD = SourceDashboard(
    "4590880a-70e0-482f-8e10-480a3999b165",
    "Lineage Test 1 Dashboard",
    (SourceTile("141233b0-6421-41dc-9dfb-eaa6ce6a6544", "lineagetest", "lineagetest"),),
)
