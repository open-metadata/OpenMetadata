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
"""The shared scope a test connection picks its targets with: the run's filters, matched as ingestion matches them."""

from types import SimpleNamespace
from unittest.mock import MagicMock, patch

import pytest

from metadata.core.connections.test_connection.scope import ProbeScope
from metadata.generated.schema.metadataIngestion.dashboardServiceMetadataPipeline import (
    DashboardServiceMetadataPipeline,
)
from metadata.generated.schema.metadataIngestion.databaseServiceMetadataPipeline import (
    DatabaseServiceMetadataPipeline,
)
from metadata.generated.schema.type.filterPattern import FilterPattern
from metadata.ingestion.connections.connection import BaseConnection
from metadata.ingestion.source.dashboard.dashboard_service import DashboardServiceSource
from metadata.ingestion.source.database.database_service import DatabaseServiceSource

ONLY_SALES = FilterPattern(includes=["^sales$"])
ONLY_HR = FilterPattern(includes=["^hr$"])


def test_scope_matches_plain_names_as_ingestion_does():
    scope = ProbeScope(
        database=ONLY_SALES,
        schema=FilterPattern(excludes=["^tmp"]),
        table=FilterPattern(excludes=["^tmp"]),
        project=ONLY_SALES,
    )

    assert scope.keeps_database("sales")
    assert not scope.keeps_database("hr")
    assert scope.keeps_schema("public", "sales")
    assert not scope.keeps_schema("TMP_stage", "sales")  # case-insensitive, like ingestion
    assert not scope.keeps_table("tmp_orders", "public", "sales")
    assert scope.keeps_project("sales")
    assert not scope.keeps_project("eu_sales")


def test_scope_matches_fully_qualified_names_when_the_pipeline_filters_by_fqn():
    pipeline = DatabaseServiceMetadataPipeline(
        useFqnForFiltering=True,
        databaseFilterPattern=FilterPattern(includes=[r"^svc\.sales$"]),
        schemaFilterPattern=FilterPattern(includes=[r"^svc\.sales\.public$"]),
        tableFilterPattern=FilterPattern(excludes=[r"^svc\.sales\.public\.tmp_"]),
    )

    with patch("metadata.utils.fqn.search_table_from_es") as search:
        scope = ProbeScope.of_pipeline(pipeline, service_name="svc")
        assert scope.keeps_database("sales")
        assert not scope.keeps_database("hr")
        assert scope.keeps_schema("public", "sales")
        assert not scope.keeps_table("tmp_orders", "public", "sales")
        assert scope.keeps_table("orders", "public", "sales")

    search.assert_not_called()


def test_pipeline_scope_takes_the_pipeline_patterns_and_ignores_fqn_mode_when_off():
    pipeline = DatabaseServiceMetadataPipeline(schemaFilterPattern=ONLY_SALES)

    scope = ProbeScope.of_pipeline(pipeline, service_name="svc")

    assert scope == ProbeScope(schema=ONLY_SALES)


def test_connection_scope_takes_the_connection_patterns():
    connection = MagicMock(spec=["databaseFilterPattern", "projectFilterPattern"])
    connection.databaseFilterPattern = ONLY_SALES
    connection.projectFilterPattern = None

    assert ProbeScope.of_connection(connection) == ProbeScope(database=ONLY_SALES)


class _ReadRecordingConnection(BaseConnection):
    """A real connection whose check lists ``hr`` then ``sales`` and records every one it reads."""

    def __init__(self, keeps):
        # The connection's own filter keeps only ``hr``; a pipeline's ``sales`` filter must win.
        super().__init__(SimpleNamespace(schemaFilterPattern=ONLY_HR, projectFilterPattern=ONLY_HR))
        self._keeps = keeps
        self.read = []

    def _get_client(self):
        return None

    def run_check(self):
        scope = self.probe_scope()
        target = next((name for name in ["hr", "sales"] if self._keeps(scope, name)), None)
        if target is not None:
            self.read.append(target)


def _keeps_schema(scope, name):
    return scope.keeps_schema(name, "db")


def _keeps_project(scope, name):
    return scope.keeps_project(name)


STARTUP_CASES = [
    pytest.param(
        DatabaseServiceSource,
        DatabaseServiceMetadataPipeline(
            useFqnForFiltering=True, schemaFilterPattern=FilterPattern(includes=[r"^svc\.db\.sales$"])
        ),
        _keeps_schema,
        id="database",
    ),
    pytest.param(
        DashboardServiceSource,
        DashboardServiceMetadataPipeline(projectFilterPattern=ONLY_SALES),
        _keeps_project,
        id="dashboard",
    ),
]


@pytest.mark.parametrize("source_class, pipeline, keeps", STARTUP_CASES)
def test_the_startup_test_connection_reads_only_what_the_pipeline_keeps(source_class, pipeline, keeps):
    connection = _ReadRecordingConnection(keeps)
    source = MagicMock(source_config=pipeline, _connection=connection)
    source.config.serviceName = "svc"

    with patch(f"{source_class.__module__}.run_test_connection", side_effect=lambda _, conn: conn.run_check()):
        source_class.test_connection(source)

    assert connection.read == ["sales"]


@pytest.mark.parametrize("keeps", [_keeps_schema, _keeps_project])
def test_a_standalone_test_connection_reads_what_the_connection_keeps(keeps):
    connection = _ReadRecordingConnection(keeps)

    connection.run_check()

    assert connection.read == ["hr"]
