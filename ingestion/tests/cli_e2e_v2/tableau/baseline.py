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
"""The Tableau content each test republishes into its own project, declared independently of the connector.

The template is the workbook and published datasource the v1 suite reads. Setup downloads both,
checks them against this declaration and fails on any difference before publishing a copy, so a
change to the template is a reviewed edit here, never a silent change of what the suite asserts.
"""

from __future__ import annotations

import re
from dataclasses import dataclass

TEMPLATE_WORKBOOK_LUID = "6c602fd5-7a2c-4af5-881f-165d734c4169"
TEMPLATE_DATASOURCE_LUID = "1ebf458c-dd0e-4c72-b2ab-12157724fae9"
TEMPLATE_DATASOURCE_CONTENT_URL = "SalesSummary"
TEMPLATE_PROJECT = "Analytics"
# A republished template fails as drift: re-review it, then move these.
TEMPLATE_UPDATED_AT = {"workbook": "2025-09-02T04:48:14+00:00", "datasource": "2025-09-02T04:46:05+00:00"}

WORKBOOK_NAME = "Analytics Workbook"
DATASOURCE_NAME = "Sales Summary"
TAGS = frozenset({"Analytics", "workbook"})


@dataclass(frozen=True)
class ViewSeed:
    name: str
    kind: str
    """`worksheet`, `dashboard` or `story`, as the workbook XML declares it."""


VIEWS = (
    ViewSeed("Calculated sheet", "worksheet"),
    ViewSeed("Category Measure Sheet", "worksheet"),
    ViewSeed("Product Measure Sheet", "worksheet"),
    ViewSeed("Product vs Category Dashboard", "dashboard"),
    ViewSeed("Sales Story", "story"),
)

DASHBOARD_ZONES = {"Product vs Category Dashboard": frozenset({"Category Measure Sheet", "Product Measure Sheet"})}

# Field name -> the Tableau data type the Metadata API reports for it.
PUBLISHED_FIELDS = {
    "order_id": "INTEGER",
    "order_date": "DATETIME",
    "customer_id": "INTEGER",
    "customer_name": "STRING",
    "state": "STRING",
    "region": "STRING",
    "product_id": "INTEGER",
    "product_name": "STRING",
    "category_name": "STRING",
    "quantity": "INTEGER",
    "price_at_purchase": "REAL",
    # Redshift makes `quantity * price_at_purchase` NUMERIC, but Tableau reports INTEGER and the
    # connector can only echo what Tableau reports.
    "line_total": "INTEGER",
    "Sales Summary (Custom SQL)": "TABLE",
    "CalculatedFieldExample": "STRING",
}
CALCULATED_FIELDS = frozenset({"CalculatedFieldExample"})

# Field name -> the Redshift type Tableau reports for the column the field mirrors (`remoteType`).
# The custom-SQL table field and the calculated field mirror no single same-named column.
REMOTE_TYPES = {
    "order_id": "i4",
    "order_date": "date",
    "customer_id": "i4",
    "customer_name": "wstr",
    "state": "wstr",
    "region": "wstr",
    "product_id": "i4",
    "product_name": "wstr",
    "category_name": "wstr",
    "quantity": "i4",
    "price_at_purchase": "numeric",
    "line_total": "numeric",
}
# Calculated field -> the upstream columns its formula reads.
CALCULATED_FIELD_COLUMNS = {"CalculatedFieldExample": ("customer_id",)}

UPSTREAM_TABLES = (
    ("dev", "sales", "orders"),
    ("dev", "sales", "customers"),
    ("dev", "sales", "order_items"),
    ("dev", "inventory", "products"),
    ("dev", "inventory", "categories"),
)

CUSTOM_SQL = """SELECT
    o.order_id,
    o.order_date,
    c.customer_id,
    c.first_name || ' ' || c.last_name AS customer_name,
    c.state,
    c.region,
    p.product_id,
    p.product_name,
    cat.category_name,
    oi.quantity,
    oi.price_at_purchase,
    (oi.quantity * oi.price_at_purchase) AS line_total
FROM
    sales.orders AS o
JOIN
    sales.customers AS c ON o.customer_id = c.customer_id
JOIN
    sales.order_items AS oi ON o.order_id = oi.order_id
JOIN
    inventory.products AS p ON oi.product_id = p.product_id
JOIN
    inventory.categories AS cat ON p.category_id = cat.category_id"""


def normalized_sql(sql: str) -> str:
    return re.sub(r"\s+", " ", sql).strip()
