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
Tests that dbt test cases reference the dbt test type
(manifest_node.test_metadata.name, e.g. "unique") as their TestDefinition
instead of the per-test-case node name (e.g. "unique_dim_customers_customer_id").

Regression tests for https://github.com/open-metadata/OpenMetadata/issues/28710
"""

from types import SimpleNamespace
from unittest.mock import MagicMock

import pytest

from metadata.generated.schema.entity.data.table import Column, DataType, Table
from metadata.generated.schema.tests.testDefinition import EntityType, TestDefinition
from metadata.ingestion.source.database.dbt.constants import DbtCommonEnum
from metadata.ingestion.source.database.dbt.dbt_utils import get_dbt_test_definition_name
from metadata.ingestion.source.database.dbt.metadata import DbtSource

UPSTREAM_TABLE_FQN = "local_bigquery.ecommerce.dbt_jaffle.dim_customers"
DBT_TEST_CASE_NAME = "unique_dim_customers_customer_id"
DBT_TEST_TYPE = "unique"
SINGULAR_TEST_NAME = "assert_total_payment_amount_is_positive"


def _make_generic_test_node():
    node = MagicMock()
    node.name = DBT_TEST_CASE_NAME
    node.description = None
    node.column_name = "customer_id"
    node.test_metadata.name = DBT_TEST_TYPE
    node.test_metadata.kwargs = {
        "column_name": "customer_id",
        "model": "{{ get_where_subquery(ref('dim_customers')) }}",
    }
    return node


def _make_singular_test_node():
    node = MagicMock(spec=["name", "description"])
    node.name = SINGULAR_TEST_NAME
    node.description = None
    return node


def _make_dbt_test(manifest_node):
    return {
        DbtCommonEnum.MANIFEST_NODE.value: manifest_node,
        DbtCommonEnum.UPSTREAM.value: [UPSTREAM_TABLE_FQN],
    }


def _make_dbt_source(existing_test_definition=None):
    source = object.__new__(DbtSource)
    source.metadata = MagicMock()
    source.metadata.get_by_name.return_value = existing_test_definition
    return source


class TestGetDbtTestDefinitionName:
    def test_generic_test_returns_test_type(self):
        assert get_dbt_test_definition_name(_make_generic_test_node(), EntityType.COLUMN) == DBT_TEST_TYPE

    def test_singular_test_falls_back_to_node_name(self):
        # No column on a singular test -> TABLE-scoped -> suffixed, so it never
        # shares a TestDefinition with a column-scoped test of the same name.
        assert (
            get_dbt_test_definition_name(_make_singular_test_node(), EntityType.TABLE) == f"{SINGULAR_TEST_NAME}_table"
        )


class TestDbtTestDefinitionFromTestType:
    def test_test_case_uses_dbt_test_type_as_test_definition(self):
        source = _make_dbt_source()

        results = list(source.create_dbt_test_case(_make_dbt_test(_make_generic_test_node())))

        assert len(results) == 1
        assert results[0].left is None, results[0].left
        request = results[0].right

        assert request.name.root == DBT_TEST_CASE_NAME
        assert request.testDefinition.root == DBT_TEST_TYPE

    def test_test_case_for_singular_test_falls_back_to_node_name(self):
        source = _make_dbt_source()

        results = list(source.create_dbt_test_case(_make_dbt_test(_make_singular_test_node())))

        assert len(results) == 1
        assert results[0].left is None, results[0].left
        request = results[0].right

        assert request.name.root == SINGULAR_TEST_NAME
        # TABLE-scoped (no column) -> suffixed TestDefinition name, see above.
        assert request.testDefinition.root == f"{SINGULAR_TEST_NAME}_table"

    def test_test_definition_entity_is_named_after_dbt_test_type(self):
        source = _make_dbt_source()

        results = list(source.create_dbt_tests_definition(_make_dbt_test(_make_generic_test_node())))

        assert len(results) == 1
        assert results[0].left is None, results[0].left
        request = results[0].right

        assert request.name.root == DBT_TEST_TYPE
        source.metadata.get_by_name.assert_called_once()
        assert source.metadata.get_by_name.call_args.kwargs["fqn"] == DBT_TEST_TYPE

    def test_test_definition_not_recreated_when_test_type_exists(self):
        source = _make_dbt_source(existing_test_definition=MagicMock())

        results = list(source.create_dbt_tests_definition(_make_dbt_test(_make_generic_test_node())))

        assert results == []


@pytest.fixture(
    params=[
        ("quality.coverage", None, None, "quality.coverage_table", '"quality.coverage_table"'),
        ("quality_coverage", None, None, "quality_coverage_table", "quality_coverage_table"),
        ("unique.dim_customers", "unique", "customer_id", "unique", "unique"),
        ("unique.dim_customers", "unique", None, "unique_table", "unique_table"),
    ],
    ids=["dotted-singular-table", "undotted-singular-table", "generic-column", "generic-table"],
)
def definition_reference(request):
    name, test_type, column, definition_name, reference = request.param
    node = SimpleNamespace(name=name, description=None, column_name=column)
    if test_type:
        node.test_metadata = SimpleNamespace(name=test_type, kwargs={"column_name": column})
    return node, definition_name, reference


def test_definition_lookup_preserves_literal_creation_name(definition_reference):
    node, definition_name, reference = definition_reference
    source = _make_dbt_source()

    results = list(source.create_dbt_tests_definition(_make_dbt_test(node)))

    assert len(results) == 1
    assert results[0].left is None, results[0].left
    assert results[0].right.name.root == definition_name
    assert results[0].right.entityType == (EntityType.COLUMN if node.column_name else EntityType.TABLE)
    assert source.metadata.get_by_name.call_args.kwargs["fqn"] == reference


def test_case_reference_preserves_literal_case_name(definition_reference):
    node, _, reference = definition_reference
    source = _make_dbt_source()
    source.metadata.get_by_name.side_effect = lambda entity, fqn, **kwargs: (
        SimpleNamespace(columns=[Column(name="customer_id", dataType=DataType.INT)]) if entity is Table else None
    )

    results = list(source.create_dbt_test_case(_make_dbt_test(node)))

    assert len(results) == 1
    assert results[0].left is None, results[0].left
    assert results[0].right.name.root == node.name
    assert results[0].right.testDefinition.root == reference


def test_existing_definition_is_found_by_canonical_reference(definition_reference):
    node, _, reference = definition_reference
    source = _make_dbt_source()
    source.metadata.get_by_name.side_effect = lambda entity, fqn: (
        SimpleNamespace(fullyQualifiedName=reference) if entity is TestDefinition and fqn == reference else None
    )

    results = list(source.create_dbt_tests_definition(_make_dbt_test(node)))

    assert results == []
