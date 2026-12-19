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
"""The raw tables the dbt project reads, seeded into the owned Redshift schema.

The models themselves are created from the rendered manifest's compiled SQL, so the
relations in the schema are exactly the ones the artifacts describe.
"""

from __future__ import annotations

from datetime import date

from sqlalchemy import Column, Date, Integer, MetaData, Numeric, String, Table

from ..features.database.source import SqlSourceBaseline, TableSeed

RAW_CUSTOMERS = "raw_customers"
RAW_ORDERS = "raw_orders"
RAW_TABLES = (RAW_CUSTOMERS, RAW_ORDERS)
# A source comment the dbt description must not replace while dbtUpdateDescriptions is off.
RAW_ORDERS_COMMENT = "Orders as the shop exports them."

CUSTOMER_ROWS = [
    {"id": 1, "first_name": "Ada", "last_name": "Lovelace"},
    {"id": 2, "first_name": "Alan", "last_name": "Turing"},
    {"id": 3, "first_name": "Grace", "last_name": "Hopper"},
]
# The returned order fails the project's accepted_values test on orders.status.
ORDER_ROWS = [
    {"id": 1, "user_id": 1, "order_date": date(2026, 1, 5), "status": "completed", "amount": "25.00"},
    {"id": 2, "user_id": 1, "order_date": date(2026, 1, 9), "status": "shipped", "amount": "15.50"},
    {"id": 3, "user_id": 2, "order_date": date(2026, 1, 11), "status": "placed", "amount": "40.00"},
    {"id": 4, "user_id": 3, "order_date": date(2026, 1, 12), "status": "returned", "amount": "12.25"},
]


def build_dbt_baseline(schema: str, *, reference_date: date) -> SqlSourceBaseline:
    metadata = MetaData(schema=schema)
    Table(
        RAW_CUSTOMERS,
        metadata,
        Column("id", Integer, nullable=False),
        Column("first_name", String(64)),
        Column("last_name", String(64)),
    )
    Table(
        RAW_ORDERS,
        metadata,
        Column("id", Integer, nullable=False),
        Column("user_id", Integer),
        Column("order_date", Date),
        Column("status", String(16)),
        Column("amount", Numeric(10, 2)),
        comment=RAW_ORDERS_COMMENT,
    )
    return SqlSourceBaseline(
        metadata=metadata,
        seeds=[TableSeed(RAW_CUSTOMERS, CUSTOMER_ROWS), TableSeed(RAW_ORDERS, ORDER_ROWS)],
    )
