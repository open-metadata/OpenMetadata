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
A failed Superset listing page must not delete what is on it
"""

from types import SimpleNamespace
from unittest.mock import MagicMock, patch

import pytest

from metadata.ingestion.api.delete import SourceListing
from metadata.ingestion.api.status import Status
from metadata.ingestion.source.dashboard.dashboard_service import DashboardServiceSource
from metadata.ingestion.source.dashboard.superset.api_source import SupersetAPISource
from metadata.ingestion.source.dashboard.superset.client import SupersetAPIClient

PAGE_SIZE = 25


def _client(path_prefix: str, total: int) -> SupersetAPIClient:
    """A client whose second page of `path_prefix` fails"""

    def get(path: str):
        if path.endswith("page_size:1)"):
            return {"count": total}
        if path.startswith(path_prefix) and "page:1," in path:
            raise ConnectionError("Superset is unreachable")
        page = int(path.split("page:")[1].split(",", maxsplit=1)[0])
        ids = list(range(page * PAGE_SIZE, min(total, (page + 1) * PAGE_SIZE)))
        if path_prefix == "/dashboard/":
            result = [{"id": i, "dashboard_title": f"d{i}", "published": True} for i in ids]
        else:
            result = [{"id": i, "slice_name": f"c{i}"} for i in ids]
        return {"count": total, "ids": ids, "result": result}

    client = SupersetAPIClient.__new__(SupersetAPIClient)
    client.client = SimpleNamespace(get=get)
    return client


def _source(client: SupersetAPIClient) -> SupersetAPISource:
    source = SupersetAPISource.__new__(SupersetAPISource)
    source.client = client
    source.status = Status()
    source.dashboard_listing = SourceListing()
    source.all_charts = {}
    source.source_config = MagicMock(includeOwners=True, includeDraftDashboard=True)
    return source


@pytest.mark.parametrize("fetch", ["fetch_dashboards", "fetch_charts"])
def test_a_failed_page_raises(fetch):
    """Returning an empty page for a failed one drops its entries from the listing"""
    client = _client("/dashboard/" if fetch == "fetch_dashboards" else "/chart/", total=30)
    getattr(client, fetch)(0, PAGE_SIZE)
    with pytest.raises(ConnectionError):
        getattr(client, fetch)(1, PAGE_SIZE)


def test_a_failed_dashboard_page_lists_no_dashboard():
    """A dashboard yielded before the failed page would make the seen-set non-empty"""
    source = _source(_client("/dashboard/", total=30))

    assert list(source.get_dashboards_list()) == []
    assert source.dashboard_listing.has_failed
    assert [failure.name for failure in source.status.failures] == ["Superset dashboards"]


def test_a_failed_chart_page_deletes_no_chart():
    """The charts of the read pages are in the seen-set, so a deletion would remove the others"""
    source = _source(_client("/chart/", total=30))

    source.prepare()

    assert sorted(source.all_charts) == list(range(PAGE_SIZE))
    with patch.object(DashboardServiceSource, "mark_charts_as_deleted", return_value=iter(["deletion"])):
        assert list(source.mark_charts_as_deleted()) == []
    assert [failure.name for failure in source.status.failures] == ["Superset charts"]


@pytest.mark.parametrize("listing", ["dashboards", "charts"])
def test_a_failed_count_deletes_nothing(listing):
    """A count of 0 still reads the first page, which would then stand for the whole listing"""
    client = _client("/none/", total=30)
    get = client.client.get

    def get_with_failed_count(path: str):
        if path.endswith("page_size:1)"):
            raise ConnectionError("Superset is unreachable")
        return get(path)

    client.client = SimpleNamespace(get=get_with_failed_count)
    source = _source(client)

    if listing == "dashboards":
        assert list(source.get_dashboards_list()) == []
        assert source.dashboard_listing.has_failed
    else:
        source.prepare()
        with patch.object(DashboardServiceSource, "mark_charts_as_deleted", return_value=iter(["deletion"])):
            assert list(source.mark_charts_as_deleted()) == []
    assert [failure.name for failure in source.status.failures] == [f"Superset {listing}"]


def test_every_page_is_listed_when_none_fails():
    """The listing still reads past the first page"""
    source = _source(_client("/none/", total=30))

    assert [dashboard.id for dashboard in source.get_dashboards_list()] == list(range(30))
    source.prepare()
    assert sorted(source.all_charts) == list(range(30))
