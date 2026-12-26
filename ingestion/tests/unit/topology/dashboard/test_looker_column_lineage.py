#  Copyright 2025 Collate
#  Licensed under the Collate Community License, Version 1.0 (the "License");
#  you may not use this file except in compliance with the License.
#  You may obtain a copy of the License at
#  https://github.com/open-metadata/OpenMetadata/blob/main/ingestion/LICENSE
#  Unless required by applicable law or agreed to in writing, software
#  distributed under the License is distributed on an "AS IS" BASIS,
#  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
#  See the License for the specific language governing permissions and
#  limitations under the License.
"""Tests for Looker column-level lineage extraction."""

import uuid

import lkml
import pytest

from metadata.generated.schema.entity.data.dashboardDataModel import (
    DashboardDataModel,
    DataModelType,
)
from metadata.generated.schema.entity.data.table import Column, DataType, Table
from metadata.generated.schema.type.entityLineage import ColumnLineage
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.ingestion.ometa.utils import model_str
from metadata.ingestion.source.dashboard.looker.columns import DEFAULT_TIMEFRAMES, get_columns_from_model
from metadata.ingestion.source.dashboard.looker.metadata import LookerSource
from metadata.ingestion.source.dashboard.looker.models import LkmlFile, LookMlField, LookMlView


@pytest.fixture
def looker_source() -> LookerSource:
    return object.__new__(LookerSource)


def _parse_view(lookml: str) -> LookMlView:
    return LkmlFile.model_validate(lkml.load(lookml)).views[0]


def _data_model(
    name: str, columns: list[Column], data_model_type: DataModelType = DataModelType.LookMlView
) -> DashboardDataModel:
    return DashboardDataModel(
        id=uuid.uuid4(),
        name=name,
        displayName=name,
        service=EntityReference(id=uuid.uuid4(), type="dashboardService"),
        dataModelType=data_model_type,
        columns=[
            Column.model_validate(
                {
                    **column.model_dump(exclude_none=True),
                    "fullyQualifiedName": f"looker.{name}.{model_str(column.name)}",
                }
            )
            for column in columns
        ],
    )


@pytest.mark.parametrize(
    ("sql", "expected_source_column"),
    [
        ("${TABLE}.CUSTOMER_ID", "CUSTOMER_ID"),
        ('${TABLE}."CUSTOMER_ID"', "CUSTOMER_ID"),
        ('${TABLE}."Customer Id"', "Customer Id"),
        ("${TABLE}.`Customer Id`", "Customer Id"),
        ("${TABLE}.[Customer Id]", "Customer Id"),
    ],
)
def test_extracts_table_column_references(
    looker_source: LookerSource,
    sql: str,
    expected_source_column: str,
) -> None:
    view = LookMlView(
        name="orders",
        dimensions=[LookMlField(name="customer_id", sql=sql)],
    )

    assert looker_source._extract_column_lineage(view) == [(expected_source_column, "customer_id")]


def test_resolves_indirect_field_references(looker_source: LookerSource) -> None:
    view = LookMlView(
        name="orders",
        dimensions=[
            LookMlField(name="customer_id", sql='${TABLE}."Customer Id"'),
            LookMlField(name="customer_label", sql="${customer_id}"),
        ],
    )

    assert set(looker_source._extract_column_lineage(view)) == {
        ("Customer Id", "customer_id"),
        ("Customer Id", "customer_label"),
    }


def test_maps_source_column_to_looker_field(looker_source: LookerSource) -> None:
    source_column_fqn = 'snowflake.db.schema.orders."Customer Id"'
    target_column_fqn = "looker.orders_view.customer_id"
    source_table = Table(
        id=uuid.uuid4(),
        name="orders",
        databaseSchema=EntityReference(id=uuid.uuid4(), type="databaseSchema"),
        columns=[
            Column(
                name="Customer Id",
                dataType=DataType.STRING,
                fullyQualifiedName=source_column_fqn,
            )
        ],
    )
    target_data_model = DashboardDataModel(
        id=uuid.uuid4(),
        name="orders_view",
        service=EntityReference(id=uuid.uuid4(), type="dashboardService"),
        dataModelType=DataModelType.LookMlView,
        columns=[
            Column(
                name="customer_id",
                dataType=DataType.STRING,
                fullyQualifiedName=target_column_fqn,
            )
        ],
    )

    result = looker_source._process_and_validate_column_lineage(
        [("Customer Id", "customer_id")],
        source_table,
        target_data_model,
    )

    assert result == [
        ColumnLineage(
            fromColumns=[source_column_fqn],
            toColumn=target_column_fqn,
        )
    ]


@pytest.mark.parametrize("group_type", ["type: time", ""], ids=["typed", "untyped"])
@pytest.mark.parametrize("reference", ["${published_date}", "${published_date::date}"])
def test_time_group_and_dimension_with_the_same_name_have_distinct_columns(
    looker_source: LookerSource,
    reference: str,
    group_type: str,
) -> None:
    view = _parse_view(
        f"""
view: orders {{
  dimension: published {{ type: date sql: {reference} ;; }}
  dimension_group: published {{
    {group_type}
    timeframes: [date, month]
    sql: ${{TABLE}}.published_at ;;
  }}
}}
"""
    )

    columns = get_columns_from_model(view)

    assert [model_str(column.name) for column in columns] == [
        "published",
        "published_date",
        "published_month",
    ]
    assert set(looker_source._extract_column_lineage(view)) == {
        ("published_at", "published"),
        ("published_at", "published_date"),
        ("published_at", "published_month"),
    }


def test_yesno_timeframe_does_not_duplicate_a_dimension_of_the_same_name(looker_source: LookerSource) -> None:
    view = _parse_view(
        """
view: orders {
  dimension: published { type: yesno sql: ${TABLE}.is_published ;; }
  dimension_group: published {
    type: time
    timeframes: [date, yesno]
    sql: ${TABLE}.published_at ;;
  }
}
"""
    )

    assert [model_str(column.name) for column in get_columns_from_model(view)] == ["published", "published_date"]
    assert set(looker_source._extract_column_lineage(view)) == {
        ("is_published", "published"),
        ("published_at", "published_date"),
    }


def test_generated_time_field_does_not_duplicate_a_measure_of_the_same_name() -> None:
    view = LookMlView(
        name="orders",
        dimension_groups=[LookMlField(name="created", type="time", timeframes=["date", "month"])],
        measures=[LookMlField(name="created_date", type="count")],
    )

    assert [(model_str(column.name), column.dataType) for column in get_columns_from_model(view)] == [
        ("created_month", DataType.DATE),
        ("created_date", DataType.NUMBER),
    ]


@pytest.mark.parametrize(
    ("lookml", "expected_columns", "expected_lineage"),
    [
        ('view: c { extends: [p] dimension_group: created { label: "Ordered" } }', [], set()),
        ("view: c { extends: [p] dimension_group: created { type: time hidden: yes } }", [], set()),
        (
            "view: c { extends: [p] dimension: created { sql: ${TABLE}.created_flag ;; }"
            " dimension_group: created { hidden: yes } }",
            ["created"],
            {("created_flag", "created")},
        ),
        (
            "view: c { extends: [p] dimension_group: created { type: time timeframes: [date, month]"
            " sql: ${TABLE}.created_at ;; } }",
            ["created_date", "created_month"],
            {("created_at", "created_date"), ("created_at", "created_month")},
        ),
        (
            "view: c { extends: [p] dimension_group: created { timeframes: [date] sql: ${TABLE}.created_at ;; } }",
            ["created_date"],
            {("created_at", "created_date")},
        ),
        (
            "view: c { extends: [p] dimension_group: created { type: time timeframes: [] sql: ${TABLE}.created_at ;; } }",
            [f"created_{timeframe}" for timeframe in DEFAULT_TIMEFRAMES],
            {("created_at", f"created_{timeframe}") for timeframe in DEFAULT_TIMEFRAMES},
        ),
        (
            "view: c { extends: [] dimension_group: created { timeframes: [date] sql: ${TABLE}.created_at ;; } }",
            ["created_date"],
            {("created_at", "created_date")},
        ),
    ],
    ids=[
        "untyped-label-only",
        "typed-hidden-only",
        "dimension-of-the-same-name",
        "typed-fully-stated",
        "untyped-fully-stated",
        "empty-timeframes-select-defaults",
        "empty-extends",
    ],
)
def test_group_that_may_inherit_its_definition_is_skipped(
    looker_source: LookerSource,
    lookml: str,
    expected_columns: list[str],
    expected_lineage: set[tuple[str, str]],
) -> None:
    view = _parse_view(lookml)

    assert [model_str(column.name) for column in get_columns_from_model(view)] == expected_columns
    assert set(looker_source._extract_column_lineage(view)) == expected_lineage


LABEL_COLLISION_VIEW = """
view: orders {
  dimension: created { label: "created_date" sql: ${TABLE}.created_flag ;; }
  dimension_group: created { type: time timeframes: [date] sql: ${TABLE}.created_at ;; }
}
"""


def test_a_label_naming_another_field_does_not_take_its_warehouse_lineage(looker_source: LookerSource) -> None:
    view = _parse_view(LABEL_COLLISION_VIEW)
    view_data_model = _data_model("orders", get_columns_from_model(view))
    warehouse_table = Table(
        id=uuid.uuid4(),
        name="orders",
        databaseSchema=EntityReference(id=uuid.uuid4(), type="databaseSchema"),
        columns=[
            Column(name=name, dataType=DataType.STRING, fullyQualifiedName=f"bq.db.s.orders.{name}")
            for name in ("created_flag", "created_at")
        ],
    )

    warehouse_edges = looker_source._process_and_validate_column_lineage(
        looker_source._extract_column_lineage(view), warehouse_table, view_data_model
    )

    assert sorted(warehouse_edges, key=lambda edge: model_str(edge.toColumn)) == [
        ColumnLineage(fromColumns=["bq.db.s.orders.created_flag"], toColumn="looker.orders.created"),
        ColumnLineage(fromColumns=["bq.db.s.orders.created_at"], toColumn="looker.orders.created_date"),
    ]


def test_a_label_naming_another_field_does_not_take_its_explore_lineage(looker_source: LookerSource) -> None:
    looker_source._view_data_model = _data_model("orders", get_columns_from_model(_parse_view(LABEL_COLLISION_VIEW)))
    explore = _data_model(
        "orders_explore",
        [Column(name="orders.created_date", dataType=DataType.DATE)],
        DataModelType.LookMlExplore,
    )

    assert looker_source._get_explore_column_lineage(explore) == [
        ColumnLineage(fromColumns=["looker.orders.created_date"], toColumn="looker.orders_explore.orders.created_date")
    ]


@pytest.mark.parametrize("timeframes", [None, []])
def test_time_group_defaults_do_not_create_a_bare_group_column(timeframes) -> None:
    view = LookMlView(
        name="orders",
        dimension_groups=[LookMlField(name="created", type="time", timeframes=timeframes)],
    )

    names = {model_str(column.name) for column in get_columns_from_model(view)}

    assert "created" not in names
    assert {"created_date", "created_month", "created_day_of_week", "created_year"} <= names
    assert "created_raw" not in names
    assert "created_fiscal_year" not in names


def test_time_group_implicit_sql_reaches_the_source_column(looker_source: LookerSource) -> None:
    view = LookMlView(
        name="orders",
        dimension_groups=[LookMlField(name="created", type="time", timeframes=["date", "month"])],
    )

    assert set(looker_source._extract_column_lineage(view)) == {
        ("created", "created_date"),
        ("created", "created_month"),
    }


def test_time_group_special_timeframes_keep_looker_names_and_types() -> None:
    view = LookMlView(
        name="orders",
        dimension_groups=[
            LookMlField(
                name="created",
                type="time",
                timeframes=[
                    "raw",
                    "yesno",
                    "month_name",
                    "year",
                    "hour6",
                    "minute15",
                    "millisecond250",
                    "date",
                    "date",
                ],
            )
        ],
    )

    columns = get_columns_from_model(view)

    assert [(model_str(column.name), column.dataType) for column in columns] == [
        ("created_raw", DataType.TIMESTAMP),
        ("created", DataType.BOOLEAN),
        ("created_month_name", DataType.STRING),
        ("created_year", DataType.NUMBER),
        ("created_hour6", DataType.TIMESTAMP),
        ("created_minute15", DataType.TIMESTAMP),
        ("created_millisecond250", DataType.TIMESTAMP),
        ("created_date", DataType.DATE),
    ]


def test_expanding_a_time_group_does_not_change_its_definition() -> None:
    group = LookMlField(
        name="created",
        type="time",
        label="Created",
        timeframes=["date", "month"],
        description="When the order was created.",
        sql="${TABLE}.created_at",
    )
    view = LookMlView(name="orders", dimension_groups=[group])

    columns = get_columns_from_model(view)

    assert group.name == "created"
    assert group.type == "time"
    assert [column.displayName for column in columns] == ["Created Date", "Created Month"]
    assert all(column.description.root == group.description for column in columns)


def test_time_expansion_preserves_other_fields_and_their_order() -> None:
    view = LookMlView(
        name="orders",
        dimensions=[LookMlField(name="customer", type="string")],
        dimension_groups=[
            LookMlField(name="created", type="time", timeframes=["date"]),
            LookMlField(name="elapsed", type="duration"),
        ],
        measures=[LookMlField(name="orders", type="count")],
    )

    assert [(column.name.root, column.dataType) for column in get_columns_from_model(view)] == [
        ("customer", DataType.STRING),
        ("created_date", DataType.DATE),
        ("elapsed", DataType.NUMBER),
        ("orders", DataType.NUMBER),
    ]
