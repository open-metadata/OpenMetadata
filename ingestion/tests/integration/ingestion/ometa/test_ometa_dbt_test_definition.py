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

"""Persist dotted singular dbt tests through the source processors and real API."""

from types import SimpleNamespace
from uuid import uuid4

import pytest

from ingestion.tests.integration.integration_base import get_create_entity
from metadata.generated.schema.api.tests.createTestSuite import CreateTestSuiteRequest
from metadata.generated.schema.entity.data.database import Database
from metadata.generated.schema.entity.data.databaseSchema import DatabaseSchema
from metadata.generated.schema.entity.data.table import Table
from metadata.generated.schema.tests.testCase import TestCase
from metadata.generated.schema.tests.testDefinition import EntityType, TestDefinition
from metadata.generated.schema.tests.testSuite import TestSuite
from metadata.ingestion.ometa.utils import model_str
from metadata.ingestion.source.database.dbt.constants import DbtCommonEnum
from metadata.ingestion.source.database.dbt.metadata import DbtSource

from .conftest import _safe_delete  # noqa: TID252


@pytest.fixture
def dbt_table(metadata, database_service):
    database = metadata.create_or_update(
        data=get_create_entity(entity=Database, reference=database_service.fullyQualifiedName)
    )
    try:
        schema = metadata.create_or_update(
            data=get_create_entity(entity=DatabaseSchema, reference=database.fullyQualifiedName)
        )
        yield metadata.create_or_update(data=get_create_entity(entity=Table, reference=schema.fullyQualifiedName))
    finally:
        _safe_delete(metadata, entity=Database, entity_id=database.id, recursive=True, hard_delete=True)


@pytest.fixture
def dbt_test_suite(metadata, dbt_table):
    suite = metadata.create_or_update_executable_test_suite(
        CreateTestSuiteRequest(
            name=f"{model_str(dbt_table.fullyQualifiedName)}.TestSuite",
            basicEntityReference=dbt_table.fullyQualifiedName,
        )
    )
    yield suite
    metadata.delete_executable_test_suite(entity=TestSuite, entity_id=suite.id, recursive=True, hard_delete=True)


def test_dotted_singular_definition_and_case_survive_repeat_ingestion(metadata, dbt_table, dbt_test_suite):
    source = object.__new__(DbtSource)
    source.metadata = metadata
    test_name = f"om39248_{uuid4().hex}.coverage"
    definition_name = f"{test_name}_table"
    definition_fqn = f'"{definition_name}"'
    table_fqn = model_str(dbt_table.fullyQualifiedName)
    case_fqn = f'{table_fqn}."{test_name}"'
    dbt_test = {
        DbtCommonEnum.MANIFEST_NODE.value: SimpleNamespace(name=test_name, description=None),
        DbtCommonEnum.UPSTREAM.value: [table_fqn],
    }
    definition = None
    case = None
    try:
        definitions = list(source.create_dbt_tests_definition(dbt_test))
        assert len(definitions) == 1
        assert definitions[0].left is None, definitions[0].left
        assert model_str(definitions[0].right.name) == definition_name
        definition = metadata.create_or_update(data=definitions[0].right)

        cases = list(source.create_dbt_test_case(dbt_test))
        assert len(cases) == 1
        assert cases[0].left is None, cases[0].left
        case = metadata.create_or_update(data=cases[0].right)

        stored_definition = metadata.get_by_name(entity=TestDefinition, fqn=definition_fqn)
        stored_case = metadata.get_by_name(entity=TestCase, fqn=case_fqn, fields=["testDefinition", "testSuite"])
        assert stored_definition is not None
        assert stored_case is not None
        assert model_str(stored_definition.name) == definition_name
        assert model_str(stored_definition.fullyQualifiedName) == definition_fqn
        assert stored_definition.entityType == EntityType.TABLE
        assert model_str(stored_case.name) == test_name
        assert stored_case.testDefinition.id == stored_definition.id == definition.id
        assert model_str(stored_case.testDefinition.fullyQualifiedName) == definition_fqn
        assert stored_case.testSuite.id == dbt_test_suite.id
        assert model_str(stored_case.entityLink) == f"<#E::table::{table_fqn}>"

        assert list(source.create_dbt_tests_definition(dbt_test)) == []
        assert list(source.create_dbt_test_case(dbt_test)) == []

        repeated_definition = metadata.get_by_name(entity=TestDefinition, fqn=definition_fqn)
        repeated_case = metadata.get_by_name(entity=TestCase, fqn=case_fqn, fields=["testDefinition", "testSuite"])
        assert repeated_definition.id == definition.id
        assert repeated_definition.version == stored_definition.version
        assert repeated_case.id == stored_case.id == case.id
        assert repeated_case.testDefinition.id == definition.id
        assert model_str(repeated_case.testDefinition.fullyQualifiedName) == definition_fqn
    finally:
        if case is not None:
            _safe_delete(metadata, entity=TestCase, entity_id=case.id, hard_delete=True)
        if definition is not None:
            _safe_delete(metadata, entity=TestDefinition, entity_id=definition.id, hard_delete=True)
