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
"""
Unit tests for TestCaseRunner.filter_incompatible_test_cases
"""

import uuid
from unittest.mock import MagicMock

import pytest

from metadata.data_quality.processor.test_case_runner import TestCaseRunner
from metadata.generated.schema.entity.data.table import Column, DataType, Table
from metadata.generated.schema.entity.services.databaseService import DatabaseServiceType
from metadata.generated.schema.tests.testDefinition import (
    EntityType,
    TestDefinition,
    TestPlatform,
)
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.utils.entity_link import get_entity_link

TABLE_FQN = "service.database.schema.users"


def _make_table() -> Table:
    return Table(
        id=uuid.uuid4(),
        name="users",
        fullyQualifiedName=TABLE_FQN,
        columns=[Column(name="age", dataType=DataType.INT)],
    )


def _make_nested_table() -> Table:
    return Table(
        id=uuid.uuid4(),
        name="users",
        columns=[
            Column(
                name="address",
                dataType=DataType.STRUCT,
                children=[Column(name="city", dataType=DataType.VARCHAR)],
            )
        ],
    )


def _make_test_definition(supported_data_types) -> TestDefinition:
    return TestDefinition(
        id=uuid.uuid4(),
        name="myGenericTest",
        entityType=EntityType.COLUMN,
        testPlatforms=[TestPlatform.OpenMetadata],
        supportedDataTypes=supported_data_types,
    )


def _make_test_case(test_definition: TestDefinition, *, table_fqn: str = TABLE_FQN, column: str = "age") -> MagicMock:
    test_case = MagicMock()
    test_case.name.root = "myTestCase"
    test_case.entityLink.root = f"<#E::table::{table_fqn}::columns::{column}>"
    test_case.testDefinition = EntityReference(id=test_definition.id.root, type="testDefinition")

    return test_case


def _filter(test_definition: TestDefinition, *, table: Table | None = None, column: str = "age"):
    """Run the filter with a runner stubbed down to the two members it touches."""
    runner = TestCaseRunner.__new__(TestCaseRunner)
    runner.metadata = MagicMock()
    runner.metadata.get_by_id.return_value = test_definition
    runner.status = MagicMock()

    test_case = _make_test_case(test_definition, column=column)
    kept = runner.filter_incompatible_test_cases(table or _make_table(), [test_case])

    return kept, test_case, runner.status


def test_filter_keeps_test_case_with_matching_data_type():
    kept, test_case, status = _filter(_make_test_definition([DataType.INT]))

    assert kept == [test_case]
    status.failed.assert_not_called()


def test_filter_drops_test_case_with_incompatible_data_type():
    kept, _, status = _filter(_make_test_definition([DataType.STRING]))

    assert kept == []
    status.failed.assert_called_once()


def test_filter_keeps_test_case_when_no_data_types_are_declared():
    """A test definition that declares no data types is generic — see issue #27718."""
    for supported_data_types in (None, []):
        kept, test_case, status = _filter(_make_test_definition(supported_data_types))

        assert kept == [test_case]
        status.failed.assert_not_called()


def test_filter_drops_nested_column_test_case_instead_of_crashing():
    """A nested-column link (address.city) must not make the filter raise StopIteration when it
    only looks at table.columns: it is dropped with a clean "not supported" failure."""
    kept, _, status = _filter(
        _make_test_definition([DataType.VARCHAR]),
        table=_make_nested_table(),
        column="address.city",
    )

    assert kept == []
    status.failed.assert_called_once()
    assert "nested column" in status.failed.call_args[0][0].error


def test_filter_recognizes_nested_column_with_literal_quote_and_dot():
    table = Table(
        id=uuid.uuid4(),
        name="users",
        columns=[
            Column(name="address", dataType=DataType.STRUCT, children=[Column(name='a"b.c', dataType=DataType.VARCHAR)])
        ],
    )
    kept, _, status = _filter(
        _make_test_definition([DataType.VARCHAR]),
        table=table,
        column='address."a__reserved__quote__b.c"',
    )

    assert kept == []
    assert "targets nested column" in status.failed.call_args[0][0].error


def test_filter_fails_a_link_whose_column_is_missing_instead_of_crashing():
    """Resolving a column gone from the table must fail the test case, not the whole runner."""
    kept, _, status = _filter(_make_test_definition([DataType.INT]), table=_make_table(), column="dropped")

    assert kept == []
    status.failed.assert_called_once()


def test_filter_keeps_a_dotted_literal_column_name():
    """A legacy link carrying an unquoted dotted column name matches the literal column."""
    table = Table(
        id=uuid.uuid4(),
        name="users",
        columns=[Column(name="a.b", dataType=DataType.INT)],
    )
    kept, test_case, status = _filter(_make_test_definition([DataType.INT]), table=table, column="a.b")

    assert kept == [test_case]
    status.failed.assert_not_called()


def test_filter_keeps_columns_with_plus_and_percent_hex_sequences():
    """Regression test for #38351: '+' and '%XX' in column names must round-trip verbatim."""
    special_columns = ["total+sales", "discount%20rate", "tax%2Bfee", "ratio%FF"]
    table = Table(
        id=uuid.uuid4(),
        name="orders",
        fullyQualifiedName=TABLE_FQN,
        columns=[Column(name=col, dataType=DataType.INT) for col in special_columns],
    )
    test_definition = _make_test_definition([DataType.INT])

    for column_name in special_columns:
        runner = TestCaseRunner.__new__(TestCaseRunner)
        runner.metadata = MagicMock()
        runner.metadata.get_by_id.return_value = test_definition
        runner.status = MagicMock()

        test_case = _make_test_case(test_definition, column=column_name)
        test_case.entityLink.root = get_entity_link(Table, fqn=TABLE_FQN, column_name=column_name)

        kept = runner.filter_incompatible_test_cases(table, [test_case])
        assert kept == [test_case]
        runner.status.failed.assert_not_called()


def test_filter_does_not_mistarget_space_column_when_plus_column_exists():
    """A test targeting 'total+sales' (INT) must not resolve to 'total sales' (VARCHAR)."""
    table = Table(
        id=uuid.uuid4(),
        name="orders",
        fullyQualifiedName=TABLE_FQN,
        columns=[
            Column(name="total sales", dataType=DataType.VARCHAR),
            Column(name="total+sales", dataType=DataType.INT),
        ],
    )
    kept, test_case, status = _filter(
        _make_test_definition([DataType.INT]),
        table=table,
        column="total+sales",
    )

    assert kept == [test_case]
    status.failed.assert_not_called()


@pytest.mark.parametrize(
    "service",
    [
        DatabaseServiceType.BigQuery,
        DatabaseServiceType.Databricks,
        DatabaseServiceType.UnityCatalog,
        DatabaseServiceType.Athena,
        DatabaseServiceType.Snowflake,
    ],
)
def test_filter_allows_supported_nested_leaf_type(service):
    table = _make_nested_table()
    table.serviceType = service
    kept, test_case, status = _filter(_make_test_definition([DataType.VARCHAR]), table=table, column="address.city")
    assert kept == [test_case]
    status.failed.assert_not_called()


@pytest.mark.parametrize(
    "service",
    [
        DatabaseServiceType.BigQuery,
        DatabaseServiceType.Databricks,
        DatabaseServiceType.UnityCatalog,
        DatabaseServiceType.Athena,
        DatabaseServiceType.Snowflake,
    ],
)
def test_filter_checks_nested_leaf_not_struct_type(service):
    table = _make_nested_table()
    table.serviceType = service
    kept, _, status = _filter(_make_test_definition([DataType.INT]), table=table, column="address.city")
    assert kept == []
    assert "VARCHAR" in status.failed.call_args[0][0].error


@pytest.mark.parametrize("column", ["items.price", "address.details"])
def test_filter_rejects_nested_paths_without_projection(column):
    table = _make_nested_table()
    table.serviceType = DatabaseServiceType.BigQuery
    table.columns.append(
        Column(name="items", dataType=DataType.ARRAY, children=[Column(name="price", dataType=DataType.INT)])
    )
    table.columns[0].children.append(
        Column(name="details", dataType=DataType.STRUCT, children=[Column(name="city", dataType=DataType.VARCHAR)])
    )
    kept, _, status = _filter(_make_test_definition(None), table=table, column=column)
    assert kept == []
    assert "nested column" in status.failed.call_args[0][0].error


def test_filter_handles_unrepresentable_newline_nested_field_locally():
    table = Table(
        id=uuid.uuid4(),
        name="users",
        fullyQualifiedName=TABLE_FQN,
        serviceType=DatabaseServiceType.BigQuery,
        columns=[
            Column(
                name="address",
                dataType=DataType.STRUCT,
                children=[Column(name="postal\ncode", dataType=DataType.VARCHAR)],
            ),
            Column(name="age", dataType=DataType.INT),
        ],
    )
    definition = _make_test_definition(None)
    newline_case = _make_test_case(definition, column="address.postal__reserved__newline__code")
    valid_case = _make_test_case(definition, column="age")

    runner = TestCaseRunner.__new__(TestCaseRunner)
    runner.metadata = MagicMock()
    runner.metadata.get_by_id.return_value = definition
    runner.status = MagicMock()

    kept = runner.filter_incompatible_test_cases(table, [newline_case, valid_case])

    assert kept == [valid_case]
    assert runner.status.failed.call_count == 1
    assert "nested column" in runner.status.failed.call_args[0][0].error
