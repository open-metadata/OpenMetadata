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
"""Explore LookML definition is attached to the data model's ``sql`` field.

``BulkLkmlParser.parsed_files`` keys are the base-path-prefixed filesystem paths
produced by ``LocalReader.get_local_files`` (e.g.
``/tmp/.../repo/hello/explores/e.explore.lkml``), while ``_get_explore_sql``
looked them up by a repo-relative path derived from ``get_path_from_link``
(e.g. ``hello/explores/e.explore.lkml``). The two forms never matched, so the
explore LookML was silently dropped on every ingestion with repository credentials.
"""

from pathlib import Path
from unittest.mock import MagicMock, PropertyMock, patch

import pytest
from looker_sdk.sdk.api40.models import LookmlModelExplore, LookmlModelExploreFieldset

from metadata.generated.schema.entity.data.dashboardDataModel import DataModelType
from metadata.generated.schema.entity.services.dashboardService import DashboardServiceType
from metadata.generated.schema.metadataIngestion.dashboardServiceMetadataPipeline import (
    DashboardServiceMetadataPipeline,
)
from metadata.ingestion.source.dashboard.looker.bulk_parser import BulkLkmlParser
from metadata.ingestion.source.dashboard.looker.links import get_path_from_link
from metadata.ingestion.source.dashboard.looker.metadata import LookerSource
from metadata.readers.file.local import LocalReader
from metadata.utils.singleton import Singleton

EXPLORE_LKML = """\
include: "views/orders.view.lkml"
explore: orders {
  join: orders {
    from: orders
    sql_on: ${orders.id} = ${orders.id} ;;
    relationship: one_to_one
  }
}
"""

NESTED_EXPLORE_LKML = """\
explore: nested_explore {}
"""


def _make_parser(tmp_path: Path, files: dict[str, str], base: str | Path = ".") -> BulkLkmlParser:
    for name, content in files.items():
        path = tmp_path / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content)
    return BulkLkmlParser(reader=LocalReader(base_path=tmp_path / base))


@pytest.fixture(autouse=True)
def clear_singleton():
    """BulkLkmlParser is a process-wide singleton"""
    Singleton.clear_all()
    yield
    Singleton.clear_all()


# ---------------------------------------------------------------------------
# BulkLkmlParser.get_parsed_file
# ---------------------------------------------------------------------------


class TestGetParsedFile:
    """get_parsed_file resolves a repo-relative path to the stored file content."""

    def test_resolves_a_file_in_the_repo_root(self, tmp_path):
        parser = _make_parser(tmp_path, {"orders.explore.lkml": EXPLORE_LKML})

        result = parser.get_parsed_file("orders.explore.lkml")

        assert result == EXPLORE_LKML

    def test_resolves_a_nested_file(self, tmp_path):
        parser = _make_parser(tmp_path, {"hello/explores/my_explore.explore.lkml": NESTED_EXPLORE_LKML})

        result = parser.get_parsed_file("hello/explores/my_explore.explore.lkml")

        assert result == NESTED_EXPLORE_LKML

    def test_returns_none_for_a_missing_file(self, tmp_path):
        parser = _make_parser(tmp_path, {"orders.explore.lkml": EXPLORE_LKML})

        assert parser.get_parsed_file("does_not_exist.explore.lkml") is None

    def test_the_old_relative_lookup_missed_and_the_new_one_hits(self, tmp_path):
        """The bug: ``parsed_files.get(Includes(relative_path))`` missed because keys are
        base-path-prefixed. ``get_parsed_file`` normalises the key and hits."""
        from metadata.ingestion.source.dashboard.looker.models import Includes

        parser = _make_parser(tmp_path, {"hello/explores/e.explore.lkml": EXPLORE_LKML})
        relative_path = "hello/explores/e.explore.lkml"

        assert parser.parsed_files.get(Includes(relative_path)) is None
        assert parser.get_parsed_file(relative_path) == EXPLORE_LKML

    def test_resolves_a_file_from_an_additional_reader(self, tmp_path):
        primary = tmp_path / "primary"
        other = tmp_path / "other"
        primary.mkdir()
        other.mkdir()
        (primary / "views_local.view.lkml").write_text("view: local_view {}\n")
        (other / "shared.explore.lkml").write_text(EXPLORE_LKML)

        parser = BulkLkmlParser(
            reader=LocalReader(base_path=primary),
            additional_readers=[LocalReader(base_path=other)],
        )

        assert parser.get_parsed_file("shared.explore.lkml") == EXPLORE_LKML
        assert parser.get_parsed_file("views_local.view.lkml") is not None

    def test_returns_none_when_no_reader_has_the_file(self, tmp_path):
        primary = tmp_path / "primary"
        other = tmp_path / "other"
        primary.mkdir()
        other.mkdir()
        (primary / "a.view.lkml").write_text("view: a {}\n")

        parser = BulkLkmlParser(
            reader=LocalReader(base_path=primary),
            additional_readers=[LocalReader(base_path=other)],
        )

        assert parser.get_parsed_file("missing.explore.lkml") is None


# ---------------------------------------------------------------------------
# LookerSource._get_explore_sql
# ---------------------------------------------------------------------------


def _looker_source_with_parser(parser: BulkLkmlParser, project: str = "my_project") -> LookerSource:
    """A LookerSource whose ``parser`` property serves the given parser."""
    source = object.__new__(LookerSource)
    source._repo_credentials = "set"  # truthy: enables the credentials branch
    source._project_parsers = {project: parser}
    return source


class TestGetExploreSql:
    """_get_explore_sql attaches the explore LookML from the parsed repository."""

    def test_returns_the_explore_file_content(self, tmp_path):
        parser = _make_parser(tmp_path, {"hello/explores/my_explore.explore.lkml": EXPLORE_LKML})
        source = _looker_source_with_parser(parser, project="my_project")

        explore = LookmlModelExplore(
            name="my_explore",
            model_name="my_model",
            project_name="my_project",
            fields=LookmlModelExploreFieldset(dimensions=[], measures=[]),
            lookml_link="/projects/my_project/files/hello/explores/my_explore.explore.lkml",
        )

        with patch.object(LookerSource, "parser", new_callable=PropertyMock, return_value={"my_project": parser}):
            result = source._get_explore_sql(explore)

        assert result == EXPLORE_LKML

    def test_returns_the_explore_file_content_from_url_encoded_link(self, tmp_path):
        parser = _make_parser(tmp_path, {"hello/explores/my_explore.explore.lkml": EXPLORE_LKML})
        source = _looker_source_with_parser(parser, project="my_project")

        explore = LookmlModelExplore(
            name="my_explore",
            model_name="my_model",
            project_name="my_project",
            fields=LookmlModelExploreFieldset(dimensions=[], measures=[]),
            lookml_link="/projects/my_project/files/hello%2Fexplores%2Fmy_explore.explore.lkml?line=13",
        )

        with patch.object(LookerSource, "parser", new_callable=PropertyMock, return_value={"my_project": parser}):
            result = source._get_explore_sql(explore)

        assert result == EXPLORE_LKML

    def test_returns_none_when_no_credentials(self, tmp_path):
        parser = _make_parser(tmp_path, {"orders.explore.lkml": EXPLORE_LKML})
        source = _looker_source_with_parser(parser, project="my_project")
        source._repo_credentials = None
        source.service_connection = MagicMock(gitCredentials=None)

        explore = LookmlModelExplore(
            name="my_explore",
            model_name="my_model",
            project_name="my_project",
            fields=LookmlModelExploreFieldset(dimensions=[], measures=[]),
            lookml_link="/projects/my_project/files/orders.explore.lkml",
        )

        with patch.object(LookerSource, "parser", new_callable=PropertyMock, return_value={"my_project": parser}):
            assert source._get_explore_sql(explore) is None

    def test_returns_none_when_project_parser_is_missing(self, tmp_path):
        parser = _make_parser(tmp_path, {"orders.explore.lkml": EXPLORE_LKML})
        source = _looker_source_with_parser(parser, project="my_project")

        explore = LookmlModelExplore(
            name="my_explore",
            model_name="my_model",
            project_name="other_project",
            fields=LookmlModelExploreFieldset(dimensions=[], measures=[]),
            lookml_link="/projects/other_project/files/orders.explore.lkml",
        )

        with patch.object(LookerSource, "parser", new_callable=PropertyMock, return_value={"my_project": parser}):
            assert source._get_explore_sql(explore) is None

    def test_returns_none_when_the_file_is_not_in_the_repo(self, tmp_path):
        parser = _make_parser(tmp_path, {"orders.explore.lkml": EXPLORE_LKML})
        source = _looker_source_with_parser(parser, project="my_project")

        explore = LookmlModelExplore(
            name="my_explore",
            model_name="my_model",
            project_name="my_project",
            fields=LookmlModelExploreFieldset(dimensions=[], measures=[]),
            lookml_link="/projects/my_project/files/missing.explore.lkml",
        )

        with patch.object(LookerSource, "parser", new_callable=PropertyMock, return_value={"my_project": parser}):
            assert source._get_explore_sql(explore) is None

    def test_resolves_explore_file_from_additional_reader(self, tmp_path):
        primary = tmp_path / "primary"
        other = tmp_path / "other"
        primary.mkdir()
        other.mkdir()
        (primary / "local.view.lkml").write_text("view: local {}\n")
        (other / "shared.explore.lkml").write_text(EXPLORE_LKML)

        parser = BulkLkmlParser(
            reader=LocalReader(base_path=primary),
            additional_readers=[LocalReader(base_path=other)],
        )
        source = _looker_source_with_parser(parser, project="my_project")

        explore = LookmlModelExplore(
            name="shared_explore",
            model_name="my_model",
            project_name="my_project",
            fields=LookmlModelExploreFieldset(dimensions=[], measures=[]),
            lookml_link="/projects/my_project/files/shared.explore.lkml",
        )

        with patch.object(LookerSource, "parser", new_callable=PropertyMock, return_value={"my_project": parser}):
            assert source._get_explore_sql(explore) == EXPLORE_LKML


# ---------------------------------------------------------------------------
# End-to-end: yield_bulk_datamodel populates the sql field
# ---------------------------------------------------------------------------


class TestYieldBulkDatamodelSql:
    """The ``sql`` field of an explore data model carries the LookML definition."""

    def test_explore_datamodel_carries_the_lookml_definition(self, tmp_path):
        parser = _make_parser(tmp_path, {"hello/explores/my_explore.explore.lkml": EXPLORE_LKML})
        source = object.__new__(LookerSource)
        source._repo_credentials = "set"
        source._project_parsers = {"my_project": parser}
        source._pending_explores = []
        source._metric_candidates = {}
        source._metric_explores = {}
        source._pending_view_lineage = []
        source._pending_standalone_lineage = []
        source._processed_view_names = set()
        source._project_views_cache = {}
        source._views_cache = {}
        source._explores_cache = {}
        source._unparsed_views = {}
        source._unparsed_view_targets = {}
        source._lookml_constants_map = {}
        source._view_data_model = None
        source._added_lineage = {}
        source._pending_views = []
        source.source_config = DashboardServiceMetadataPipeline(
            includeDataModels=True,
            includeMetrics=False,
            includeTags=False,
        )
        source.context = MagicMock()
        source.context.get().dashboard_service = "looker_service"
        source.status = MagicMock()
        source.service_connection = MagicMock(displayUrl=None, hostPort="https://looker.example.com")

        explore = LookmlModelExplore(
            name="my_explore",
            model_name="my_model",
            project_name="my_project",
            fields=LookmlModelExploreFieldset(dimensions=[], measures=[]),
            lookml_link="/projects/my_project/files/hello/explores/my_explore.explore.lkml",
            joins=[],
        )

        with (
            patch.object(LookerSource, "parser", new_callable=PropertyMock, return_value={"my_project": parser}),
            patch.object(LookerSource, "register_record_datamodel", return_value=None),
            patch.object(LookerSource, "_collect_explore_measures", return_value=None),
            patch.object(LookerSource, "progress_tracking", new_callable=PropertyMock, return_value=MagicMock()),
        ):
            results = [r for r in source.yield_bulk_datamodel(explore) if r.right is not None]

        assert len(results) == 1
        request = results[0].right
        assert request.dataModelType == DataModelType.LookMlExplore
        assert request.serviceType == DashboardServiceType.Looker
        assert request.sql.root == EXPLORE_LKML


def test_get_path_from_link_returns_repo_relative_path():
    """The lookup key: get_path_from_link returns the repo-relative path that
    get_parsed_file joins to the reader's base_path."""
    assert get_path_from_link("/projects/my_project/files/hello.explore.lkml") == "hello.explore.lkml"
    assert (
        get_path_from_link("/projects/my_project/files/hello%2Fexplores%2Fmy_explore.explore.lkml?line=13")
        == "hello/explores/my_explore.explore.lkml"
    )
