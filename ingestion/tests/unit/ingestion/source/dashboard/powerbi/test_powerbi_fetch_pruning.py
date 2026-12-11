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
Non-admin PowerBI reads tiles and dataset tables only for the dashboards and data models the
filters keep. Filtering itself, and its counters and reports, stay where they were.
"""

from unittest.mock import MagicMock, patch

import pytest

from metadata.ingestion.source.dashboard.powerbi.metadata import PowerbiSource
from metadata.ingestion.source.dashboard.powerbi.models import Dataset, Group, PowerBIDashboard

SERVICE_NAME = "powerbi_pruning"


@pytest.fixture
def make_source():
    def _make(**pipeline) -> PowerbiSource:
        config = {
            "type": "powerbi",
            "serviceName": SERVICE_NAME,
            "serviceConnection": {
                "config": {
                    "type": "PowerBI",
                    "clientId": "client_id",
                    "clientSecret": "secret",
                    "tenantId": "tenant_id",
                    "useAdminApis": False,
                }
            },
            "sourceConfig": {"config": {"type": "DashboardMetadata", "includeOwners": False, **pipeline}},
        }
        with (
            patch("metadata.ingestion.source.dashboard.dashboard_service.DashboardServiceSource.test_connection"),
            patch("metadata.ingestion.source.dashboard.dashboard_service.create_connection") as create_connection,
        ):
            create_connection.return_value.client = False
            source = PowerbiSource.create(config, MagicMock())
        source.client = MagicMock()
        source.context.get = MagicMock(return_value=MagicMock(dashboard_service=SERVICE_NAME))
        api = source.client.api_client
        api.fetch_all_workspaces.return_value = [Group(id="ws-1", name="Sales")]
        api.fetch_all_org_dashboards.return_value = [
            PowerBIDashboard(id="d-keep", displayName="kept board"),
            PowerBIDashboard(id="d-skip", displayName="skip board"),
        ]
        api.fetch_all_org_reports.return_value = []
        api.fetch_all_org_datasets.return_value = [
            Dataset(id="ds-keep", name="kept model"),
            Dataset(id="ds-skip", name="skip model"),
        ]
        api.fetch_all_org_tiles.return_value = []
        api.fetch_dataset_tables.return_value = []
        return source

    return _make


def _read_workspaces(source: PowerbiSource) -> list[Group]:
    return list(source.get_org_workspace_data())


def test_tiles_are_read_only_for_dashboards_the_filter_keeps(make_source):
    source = make_source(dashboardFilterPattern={"excludes": ["skip.*"]})

    _read_workspaces(source)

    fetched = [c.kwargs["dashboard_id"] for c in source.client.api_client.fetch_all_org_tiles.call_args_list]
    assert fetched == ["d-keep"]


def test_dataset_tables_are_read_only_for_data_models_the_filter_keeps(make_source):
    source = make_source(dataModelFilterPattern={"excludes": ["skip.*"]})

    _read_workspaces(source)

    fetched = [c.kwargs["dataset_id"] for c in source.client.api_client.fetch_dataset_tables.call_args_list]
    assert fetched == ["ds-keep"]


def test_without_filters_every_dashboard_and_data_model_is_read(make_source):
    source = make_source()

    _read_workspaces(source)

    api = source.client.api_client
    assert [c.kwargs["dashboard_id"] for c in api.fetch_all_org_tiles.call_args_list] == ["d-keep", "d-skip"]
    assert [c.kwargs["dataset_id"] for c in api.fetch_dataset_tables.call_args_list] == ["ds-keep", "ds-skip"]


def test_excluded_items_are_still_listed_counted_and_reported_once(make_source):
    source = make_source(
        dashboardFilterPattern={"excludes": ["skip.*"]},
        dataModelFilterPattern={"excludes": ["skip.*"]},
    )
    (workspace,) = _read_workspaces(source)
    source.context.get.return_value.workspace = workspace
    source.state.enter(workspace)

    # The workspace still carries every item, so the listing counters see the excluded ones.
    assert [d.id for d in workspace.dashboards] == ["d-keep", "d-skip"]
    assert [d.id for d in workspace.datasets] == ["ds-keep", "ds-skip"]
    assert [d.id for d in source._filtered_datamodels()] == ["ds-keep"]
    assert source.status.filtered == [{"skip model": "Data model filtered out."}]
