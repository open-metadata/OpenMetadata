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
"""
What Hex could not read this run is not gone: a failed listing, a request that failed to
build or a lookup that failed must neither mark entities deleted nor unlink them. The real
source and Hex client run against fakes of the Hex API and the OpenMetadata server, and stale
deletion goes through the real delete_entity_from_source.
"""

import uuid
from types import SimpleNamespace
from unittest.mock import MagicMock, patch

import pytest
from requests import HTTPError

from metadata.generated.schema.entity.data.dashboard import Dashboard
from metadata.generated.schema.type.bulkOperationResult import BulkOperationResult
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.generated.schema.type.entityReferenceList import EntityReferenceList
from metadata.ingestion.source.dashboard.hex.cell_lineage import HexCellColumn, HexCellLineage
from metadata.ingestion.source.dashboard.hex.client import HexApiClient
from metadata.ingestion.source.dashboard.hex.metadata import HexSource

SERVICE = "hex_service"
PROJECT = {"id": "proj_1", "title": "Revenue", "type": "PROJECT"}
OTHER_PROJECT = {"id": "proj_2", "title": "Costs", "type": "PROJECT"}
COMPONENT = {"id": "comp_1", "title": "Revenue by region", "type": "COMPONENT"}
EXPORT = "cells:\n  - cellType: COMPONENT_IMPORT\n    cellId: import_1\n    config: {component: {id: comp_1}}\n"


class FakeHexApi:
    """The Hex API: `pages` answer the project listing in turn; an exception fails that page"""

    def __init__(self, pages):
        self.pages = list(pages)
        self.export: str | Exception = EXPORT

    def get(self, path, data=None):
        if path == "/projects":
            page = self.pages.pop(0)
            if isinstance(page, Exception):
                raise page
            return page
        if path == "/users/me":
            return {"org": {"id": "ws"}}
        raise AssertionError(f"Unexpected GET {path}")

    def post(self, path, json=None):
        if isinstance(self.export, Exception):
            raise self.export
        return {"content": self.export}


class FakeOpenMetadata:
    """The server: entities by FQN, lookups of a failing entity type raise, stale deletions are recorded"""

    def __init__(self):
        self.entities = {}
        self.failing: set[type] = set()
        self.stale_deletions = []

    def get_by_name(self, entity, fqn, fields=None):
        if entity in self.failing:
            raise ConnectionError("OpenMetadata is unreachable")
        return self.entities.get(fqn)

    def delete_stale_entities(self, entity, scope_params, live_fqns, recursive=True, allow_empty_seen=False):
        self.stale_deletions.append((entity.__name__, sorted(live_fqns)))
        return BulkOperationResult(numberOfRowsProcessed=0, numberOfRowsPassed=0, numberOfRowsFailed=0)

    def close(self):
        pass


def page(*items, after=None):
    return {"values": list(items), "pagination": {"after": after} if after else None}


@pytest.fixture
def make_source():
    def _make(*pages) -> HexSource:
        client = HexApiClient.__new__(HexApiClient)
        client.config = SimpleNamespace(hostPort="https://app.hex.tech")
        client.client = FakeHexApi(pages or [page(PROJECT, OTHER_PROJECT, COMPONENT)])
        config = {
            "type": "hex",
            "serviceName": SERVICE,
            "serviceConnection": {"config": {"type": "Hex", "hostPort": "https://app.hex.tech", "token": "token"}},
            "sourceConfig": {"config": {"type": "DashboardMetadata", "includeOwners": False, "includeTags": False}},
        }
        with (
            patch("metadata.ingestion.source.dashboard.dashboard_service.create_connection") as create_connection,
            patch("metadata.ingestion.source.dashboard.dashboard_service.run_test_connection"),
        ):
            create_connection.return_value.client = client
            source = HexSource.create(config, FakeOpenMetadata())
        source.context.get().dashboard_service = SERVICE
        return source

    return _make


def stale_deletions(source: HexSource) -> tuple[list, list]:
    """Run the three stale-deletion passes; return what they yielded and asked the server to delete"""
    yielded = [
        either
        for mark_deleted in (
            source.mark_dashboards_as_deleted,
            source.mark_datamodels_as_deleted,
            source.mark_charts_as_deleted,
        )
        for either in mark_deleted()
    ]
    return yielded, source.metadata.stale_deletions


def stored_dashboard(*chart_names: str) -> Dashboard:
    return Dashboard(
        id=uuid.uuid4(),
        name="proj_1",
        fullyQualifiedName=f"{SERVICE}.proj_1",
        service=EntityReference(id=uuid.uuid4(), type="dashboardService"),
        charts=EntityReferenceList([EntityReference(id=uuid.uuid4(), type="chart", name=name) for name in chart_names]),
    )


def model_fqn(name: str) -> str:
    return f"{SERVICE}.model.{name}"


class TestFailedListing:
    def test_a_failed_page_ingests_nothing_and_deletes_nothing(self, make_source):
        source = make_source(page(PROJECT, after="page_2"), ConnectionError("Hex is unreachable"))

        assert list(source.get_dashboard()) == []
        assert [failure.name for failure in source.status.failures] == ["Hex projects"]
        assert "Hex is unreachable" in source.status.failures[0].error
        skipped, sent = stale_deletions(source)
        assert [either.left.error.split(" in ")[0] for either in skipped] == [
            "Not marking any Dashboard",
            "Not marking any DashboardDataModel",
            "Not marking any Chart",
        ]
        assert sent == []

    def test_a_failed_first_page_fails_the_run(self, make_source):
        source = make_source(HTTPError(response=SimpleNamespace(status_code=401)))

        assert list(source.get_dashboard()) == []
        assert [failure.name for failure in source.status.failures] == ["Hex projects"]

    def test_a_complete_listing_sends_what_it_saw(self, make_source):
        source = make_source(page(PROJECT, after="page_2"), page(OTHER_PROJECT))

        for project in source.get_dashboard():
            for either in source.yield_dashboard(project):
                assert either.right is not None

        assert source.status.failures == []
        _, sent = stale_deletions(source)
        assert sent == [
            ("Dashboard", [f"{SERVICE}.proj_1", f"{SERVICE}.proj_2"]),
            ("DashboardDataModel", []),
            ("Chart", []),
        ]


class TestARequestThatFailsToBuildIsNotDeleted:
    """A failing get_project_url stands in for anything that fails while a request is built"""

    @pytest.fixture
    def source(self, make_source):
        source = make_source()
        source.client.get_project_url = MagicMock(side_effect=ValueError("bad project"))
        return source

    def test_dashboard(self, source):
        project = next(iter(source.get_dashboard()))

        (either,) = source.yield_dashboard(project)

        assert either.left.name == "proj_1"
        assert f"{SERVICE}.proj_1" in source.dashboard_source_state

    def test_chart(self, source):
        project = next(iter(source.get_dashboard()))

        (either,) = source.yield_dashboard_chart(project)

        assert either.left.name == "comp_1"
        assert source.chart_source_state == {f"{SERVICE}.comp_1"}

    @pytest.mark.parametrize("stored", [True, False], ids=["stored-chart", "new-chart"])
    def test_a_chart_that_fails_to_build_keeps_only_a_stored_link(self, make_source, stored):
        source = make_source()
        source.metadata.entities[f"{SERVICE}.proj_1"] = Dashboard(
            id=uuid.uuid4(),
            name="proj_1",
            fullyQualifiedName=f"{SERVICE}.proj_1",
            service=EntityReference(id=uuid.uuid4(), type="dashboardService"),
            charts=EntityReferenceList(
                [EntityReference(id=uuid.uuid4(), type="chart", name="comp_1")] if stored else []
            ),
        )
        failing_url = MagicMock(side_effect=ValueError("bad component"))
        source.client.get_project_url = lambda item: failing_url(item) if item.id == "comp_1" else None
        project = next(iter(source.get_dashboard()))

        list(source.yield_dashboard_chart(project))
        (dashboard,) = source.yield_dashboard(project)

        assert [chart.root for chart in dashboard.right.charts] == ([f"{SERVICE}.comp_1"] if stored else [])

    def test_data_model(self, source):
        project = next(iter(source.get_dashboard()))
        cell = HexCellLineage(name="cell_1", label="Revenue", sql="SELECT 1 AS revenue")
        cell.columns.append(HexCellColumn(name="revenue"))
        source._cell_lineage = (project.id, [cell])

        (either,) = source.yield_datamodel(project)

        assert either.left.name == "proj_1"
        assert source.datamodel_source_state == {model_fqn("proj_1")}


class TestFailedLookups:
    def test_charts_neither_side_can_tell_leave_the_dashboard_as_stored(self, make_source):
        source = make_source()
        source.client.client.export = ConnectionError("export timed out")
        source.metadata.failing.add(Dashboard)
        project = next(iter(source.get_dashboard()))

        (chart_error,) = source.yield_dashboard_chart(project)
        dashboards = list(source.yield_dashboard(project))

        assert chart_error.left.name == "proj_1"
        assert dashboards == []
        assert f"{SERVICE}.proj_1" in source.dashboard_source_state
        _, sent = stale_deletions(source)
        assert [entity for entity, _ in sent] == ["Dashboard", "DashboardDataModel"]

    def test_an_unlisted_component_with_an_unreadable_dashboard_leaves_it_as_stored(self, make_source):
        source = make_source(page(PROJECT, OTHER_PROJECT))
        source.metadata.failing.add(Dashboard)
        project = next(iter(source.get_dashboard()))

        (chart_error,) = source.yield_dashboard_chart(project)
        dashboards = list(source.yield_dashboard(project))

        assert chart_error.left.name == "proj_1"
        assert dashboards == []
        _, sent = stale_deletions(source)
        assert "Chart" not in [entity for entity, _ in sent]

    def test_charts_read_from_the_dashboard_are_kept_when_the_export_fails(self, make_source):
        source = make_source()
        source.client.client.export = ConnectionError("export timed out")
        source.metadata.entities[f"{SERVICE}.proj_1"] = Dashboard(
            id=uuid.uuid4(),
            name="proj_1",
            fullyQualifiedName=f"{SERVICE}.proj_1",
            service=EntityReference(id=uuid.uuid4(), type="dashboardService"),
            charts=EntityReferenceList([EntityReference(id=uuid.uuid4(), type="chart", name="comp_1")]),
        )
        project = next(iter(source.get_dashboard()))

        charts = [either.right.name.root for either in source.yield_dashboard_chart(project)]

        assert charts == ["comp_1"]
        assert source.chart_listing.has_failed is False
        assert len(list(source.yield_dashboard(project))) == 1

    def test_a_denied_export_keeps_the_stored_charts_and_fails_the_run_once(self, make_source):
        source = make_source()
        source.client.client.export = HTTPError(response=SimpleNamespace(status_code=403))
        source.metadata.entities[f"{SERVICE}.proj_1"] = stored_dashboard("comp_1")
        project, other_project = source.get_dashboard()

        charts = list(source.yield_dashboard_chart(project))
        other_charts = list(source.yield_dashboard_chart(other_project))
        source.context.get().__dict__["charts"] = [either.right.name.root for either in charts if either.right]
        (dashboard,) = source.yield_dashboard(project)

        assert [either.left.name for either in charts + other_charts if either.left] == ["Hex project export"]
        assert "lacks export permission" in charts[0].left.error
        assert [chart.root for chart in dashboard.right.charts] == [f"{SERVICE}.comp_1"]
        _, sent = stale_deletions(source)
        assert ("Chart", [f"{SERVICE}.comp_1"]) in sent

    def test_a_project_without_an_export_has_no_charts(self, make_source):
        source = make_source()
        source.client.client.export = HTTPError(response=SimpleNamespace(status_code=404))
        source.metadata.entities[f"{SERVICE}.proj_1"] = stored_dashboard("comp_1")
        project = next(iter(source.get_dashboard()))

        assert list(source.yield_dashboard_chart(project)) == []
        (dashboard,) = source.yield_dashboard(project)
        assert dashboard.right.charts == []

    def test_close_releases_the_connections_when_percentiles_fail(self, make_source):
        source = make_source()
        source.source_config.includeUsage = True
        source.metadata.compute_percentile = MagicMock(side_effect=ConnectionError("OpenMetadata is unreachable"))
        source.metadata.close = MagicMock()

        with pytest.raises(ConnectionError):
            source.close()

        source.metadata.close.assert_called_once()
