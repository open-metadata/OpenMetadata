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
"""What the dbt workflow must persist for the project in ./project, authored from that project.

Raw SQL is read from the project's own model files and compiled SQL is derived from it
by substituting each ref/source with its quoted relation, so no expectation is taken
from the committed artifacts or from what OpenMetadata stored.
"""

from __future__ import annotations

from typing import TYPE_CHECKING

from metadata.generated.schema.entity.data.table import DataType
from metadata.generated.schema.tests.basic import TestCaseStatus

from ..features.dbt.checks import ExpectedDataModel, ExpectedModelColumn, ExpectedTestCase
from .baseline import RAW_CUSTOMERS, RAW_ORDERS, RAW_ORDERS_COMMENT
from .connector import PROJECT

if TYPE_CHECKING:
    from .connector import DbtRedshiftContext

PROJECT_NAME = "e2e_shop"
MART_TAG = "e2e_mart"
KEY_TAG = "e2e_key"

# Model name -> (path under the project, the jinja calls it makes and the relation each names).
_MODELS = {
    "stg_customers": ("models/staging/stg_customers.sql", {"{{ source('raw', 'raw_customers') }}": RAW_CUSTOMERS}),
    "stg_orders": ("models/staging/stg_orders.sql", {"{{ source('raw', 'raw_orders') }}": RAW_ORDERS}),
    "customers": (
        "models/marts/customers.sql",
        {"{{ ref('stg_customers') }}": "stg_customers", "{{ ref('stg_orders') }}": "stg_orders"},
    ),
    "orders": ("models/marts/orders.sql", {"{{ ref('stg_orders') }}": "stg_orders"}),
}
SOURCES_PATH = "models/staging/sources.yml"
MARTS = ("customers", "orders")

DESCRIPTIONS = {
    RAW_CUSTOMERS: "One row per customer, as loaded.",
    RAW_ORDERS: "One row per order, as loaded.",
    "stg_customers": "Customers renamed to the shop's vocabulary.",
    "stg_orders": "Orders renamed to the shop's vocabulary.",
    "customers": "One row per customer with their order totals.",
    "orders": "One row per order.",
}
COLUMN_DESCRIPTIONS = {
    RAW_CUSTOMERS: {"id": "Customer key."},
    RAW_ORDERS: {},
    "stg_customers": {"customer_id": "Customer key."},
    "stg_orders": {},
    "customers": {"customer_id": "Customer key.", "lifetime_value": "Total amount of every order the customer placed."},
    "orders": {"order_id": "Order key.", "status": "Order status."},
}
# The comments the override scenario sets on a model table before ingesting it.
ORDERS_COMMENTS = {
    "table": "Orders table as Redshift documents it.",
    "status": "Status as Redshift documents it.",
    "customer_id": "Customer as Redshift documents it.",
}


def raw_sql(model: str) -> str:
    return (PROJECT / _MODELS[model][0]).read_text(encoding="utf-8").strip()


def compiled_sql(ctx: DbtRedshiftContext, model: str) -> str:
    text = raw_sql(model)
    source = ctx.redshift.source
    for call, relation in _MODELS[model][1].items():
        text = text.replace(call, f'"{source.database}"."{source.schema}"."{relation}"')
    return text


def owner(ctx: DbtRedshiftContext, name: str) -> str:
    """Marts name an owner in meta.openmetadata; everything else falls back to the catalog owner."""
    return ctx.model_owner if name in MARTS else ctx.catalog_owner


def table_tags(ctx: DbtRedshiftContext, name: str) -> frozenset[str]:
    return frozenset({f"{ctx.classification}.{MART_TAG}"}) if name in MARTS else frozenset()


def column_tags(ctx: DbtRedshiftContext, name: str) -> dict[str, frozenset[str]]:
    return {"customer_id": frozenset({f"{ctx.classification}.{KEY_TAG}"})} if name == "customers" else {}


def _columns(ctx: DbtRedshiftContext, name: str) -> tuple[ExpectedModelColumn, ...]:
    tags = column_tags(ctx, name)
    declared = {
        RAW_CUSTOMERS: (("id", DataType.INT, 1),),
        "stg_customers": (("customer_id", DataType.INT, 1),),
        "customers": (("customer_id", DataType.INT, 1), ("lifetime_value", DataType.NUMERIC, 5)),
        "orders": (
            ("order_id", DataType.INT, 1),
            ("customer_id", DataType.INT, 2),
            ("status", DataType.VARCHAR, 4),
        ),
    }.get(name, ())
    return tuple(
        ExpectedModelColumn(
            column,
            data_type,
            position,
            COLUMN_DESCRIPTIONS[name].get(column),
            tags.get(column, frozenset()),
        )
        for column, data_type, position in declared
    )


def data_model(ctx: DbtRedshiftContext, name: str) -> ExpectedDataModel:
    is_source = name not in _MODELS
    upstream = () if is_source else tuple(ctx.redshift.table_fqn(table) for table in _MODELS[name][1].values())
    return ExpectedDataModel(
        resource_type="source" if is_source else "model",
        project=PROJECT_NAME,
        path=SOURCES_PATH if is_source else _MODELS[name][0],
        description=DESCRIPTIONS[name],
        raw_sql=None if is_source else raw_sql(name),
        sql=None if is_source else compiled_sql(ctx, name),
        upstream=upstream,
        owners=frozenset({owner(ctx, name)}),
        tags=table_tags(ctx, name),
        columns=_columns(ctx, name),
    )


def table_description(name: str) -> str:
    """dbt fills an empty table description; a source comment wins while dbtUpdateDescriptions is off."""
    return RAW_ORDERS_COMMENT if name == RAW_ORDERS else DESCRIPTIONS[name]


def upstream(ctx: DbtRedshiftContext, name: str) -> frozenset[str]:
    return (
        frozenset() if name not in _MODELS else frozenset(ctx.redshift.table_fqn(t) for t in _MODELS[name][1].values())
    )


def expected_test_cases(ctx: DbtRedshiftContext, table: str) -> dict[str, ExpectedTestCase]:
    """Every dbt test on the table, keyed by test case FQN; orders.status fails on purpose."""

    def case(column: str, test: str, definition: str, status=TestCaseStatus.Success, result=None, values=""):
        fqn = f"{ctx.redshift.table_fqn(table)}.{column}.{test}"
        link = f"<#E::table::{ctx.redshift.table_fqn(table)}::columns::{column}>"
        # The workflow keeps a generic test's `values` argument, joined, under the test's name.
        parameters = {definition: values}
        return fqn, ExpectedTestCase(link, definition, status, result, parameters)

    cases = {
        RAW_CUSTOMERS: [case("id", "source_not_null_raw_raw_customers_id", "not_null")],
        "customers": [
            case("customer_id", "not_null_customers_customer_id", "not_null"),
            case("customer_id", "unique_customers_customer_id", "unique"),
        ],
        "orders": [
            case("order_id", "unique_orders_order_id", "unique"),
            case(
                "customer_id",
                "relationships_orders_customer_id__customer_id__ref_customers_",
                "relationships",
            ),
            case(
                "status",
                "accepted_values_orders_status__placed__shipped__completed",
                "accepted_values",
                TestCaseStatus.Failed,
                "Got 1 result, configured to fail if != 0",
                "placed,shipped,completed",
            ),
        ],
    }.get(table, [])
    return dict(cases)
