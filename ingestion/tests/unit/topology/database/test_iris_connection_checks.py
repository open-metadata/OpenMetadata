#  Copyright 2025 OpenMetadata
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
The Test Connection steps that list tables and views
(ADR:2026-12-22-iris-test-connection-passes-when-a-table-or-a-view-is-visible). The checks run on a stub inspector.
No IRIS.
"""

import pytest

from metadata.generated.schema.type.filterPattern import FilterPattern
from metadata.ingestion.source.database.iris import connection

SYSTEM_ONLY = FilterPattern(excludes=["^%"])


class _Inspector:
    """The schemas of a Namespace, each with its tables and views; records the view lookups."""

    def __init__(self, schemas: dict[str, tuple[list[str], list[str]]]):
        self.schemas = schemas
        self.view_lookups: list[str] = []

    def get_schema_names(self) -> list[str]:
        return list(self.schemas)

    def get_table_names(self, schema: str) -> list[str]:
        return self.schemas[schema][0]

    def get_view_names(self, schema: str) -> list[str]:
        self.view_lookups.append(schema)
        return self.schemas[schema][1]


@pytest.fixture
def namespace(monkeypatch):
    def build(schemas) -> _Inspector:
        inspector = _Inspector(schemas)
        monkeypatch.setattr(connection, "inspect", lambda _engine: inspector)
        return inspector

    return build


def test_a_visible_table_passes_without_a_view_lookup(namespace):
    inspector = namespace({"Clinic": (["Patient"], ["ActivePatient"])})
    connection._check_tables(None, SYSTEM_ONLY)
    assert inspector.view_lookups == []


def test_a_visible_view_passes_when_there_is_no_table(namespace):
    namespace({"Empty": ([], []), "Reports": ([], ["ActivePatient"])})
    connection._check_tables(None, SYSTEM_ONLY)


def test_neither_a_table_nor_a_view_fails_and_names_both(namespace):
    namespace({"Empty": ([], []), "%SYS": (["Hidden"], ["HiddenView"])})
    with pytest.raises(RuntimeError, match="No table or view is visible") as error:
        connection._check_tables(None, SYSTEM_ONLY)
    assert "Namespace" in str(error.value) and "SELECT" in str(error.value)


def test_views_step_still_fails_when_no_schema_passes_the_filter(namespace):
    namespace({"%SYS": (["Hidden"], [])})
    with pytest.raises(RuntimeError, match="No schema passes the schema filter pattern"):
        connection._check_views(None, SYSTEM_ONLY)
