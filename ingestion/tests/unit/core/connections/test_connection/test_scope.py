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
"""The shared probe scope and probe helper every connector's test connection builds on."""

from types import SimpleNamespace
from unittest.mock import MagicMock, patch

import pytest

from metadata.core.connections.test_connection.scope import ProbeScope, probe_first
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


class RefusedError(Exception):
    pass


def _probe_first(candidates, probe, **options):
    defaults = {"keep": lambda _: True, "probe": probe, "scan_limit": 100, "probe_limit": 10}
    return probe_first(iter(candidates), **{**defaults, **options})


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


def test_probe_first_returns_the_first_kept_candidate_that_answers():
    probed = []

    def probe(name):
        probed.append(name)
        return f"{name} ok" if name == "b" else None

    run = _probe_first(["skip", "a", "b", "c"], probe, keep=lambda name: name != "skip")

    assert run.found == ("b", "b ok")
    assert probed == ["a", "b"]
    assert (run.scanned, run.probed, run.cut_short) == (3, 2, False)


def test_probe_first_stops_reading_once_a_candidate_answers():
    read = []

    def candidates():
        for name in ["a", "b", "c"]:
            read.append(name)
            yield name

    _probe_first(candidates(), lambda name: name)

    assert read == ["a"]


def test_probe_first_fails_on_a_kept_target_it_cannot_read_by_default():
    def probe(name):
        raise RefusedError(name)

    with pytest.raises(RefusedError):
        _probe_first(["denied", "ok"], probe)


def test_probe_first_moves_past_a_refusal_the_connector_lists():
    def probe(name):
        if name == "denied":
            raise RefusedError(name)
        return name

    run = _probe_first(["denied", "ok"], probe, skip_on=(RefusedError,))

    assert run.found == ("ok", "ok")
    assert [name for name, _ in run.skipped] == ["denied"]


def test_probe_first_reports_every_target_refused():
    def probe(name):
        raise RefusedError(name)

    run = _probe_first(["a", "b"], probe, skip_on=(RefusedError,))

    assert run.found is None
    assert [name for name, _ in run.skipped] == ["a", "b"]


def test_probe_first_stops_after_the_probe_limit():
    probed = []

    def probe(name):
        probed.append(name)

    run = _probe_first(range(50), probe, probe_limit=3)

    assert probed == [0, 1, 2]
    assert run.found is None
    assert not run.cut_short


def test_probe_first_flags_a_scan_cut_short_by_the_scan_limit():
    run = _probe_first(range(50), lambda _: None, keep=lambda _: False, scan_limit=5)

    assert (run.scanned, run.probed, run.cut_short) == (5, 0, True)


def test_probe_first_does_not_flag_candidates_of_exactly_the_scan_limit():
    run = _probe_first(range(5), lambda _: None, keep=lambda _: False, scan_limit=5)

    assert not run.cut_short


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
        probe_first(
            iter(["hr", "sales"]),
            keep=lambda name: self._keeps(scope, name),
            probe=self.read.append,
            scan_limit=10,
            probe_limit=10,
        )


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
