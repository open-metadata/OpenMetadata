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
"""Dashboard description ingestion for Superset (issue 40658)."""

from types import SimpleNamespace
from unittest.mock import MagicMock

from metadata.ingestion.source.dashboard.superset.models import DashboardResult, FetchDashboard
from metadata.ingestion.source.dashboard.superset.queries import (
    FETCH_DASHBOARDS,
    FETCH_PUBLISHED_DASHBOARDS,
)


def test_models_carry_description():
    assert DashboardResult(id=1, description="api").description == "api"
    assert FetchDashboard(id=1, description="db").description == "db"


def test_db_queries_select_description():
    assert "d.description" in FETCH_DASHBOARDS
    assert "d.description" in FETCH_PUBLISHED_DASHBOARDS


def _source(source_cls):
    source = source_cls.__new__(source_cls)
    source.service_connection = SimpleNamespace(hostPort="http://localhost:8088")
    source.context = MagicMock()
    source.context.get.return_value = SimpleNamespace(dashboard_service="superset", charts=[])
    source.metadata = MagicMock()
    source.get_owner_ref = lambda dashboard_details: None
    source.register_record = lambda dashboard_request: None
    return source


def _yielded_description(source, dashboard):
    results = list(source.yield_dashboard(dashboard))
    assert len(results) == 1
    assert results[0].left is None
    request = results[0].right
    return None if request.description is None else str(request.description.root)


def _api_source():
    from metadata.ingestion.source.dashboard.superset.api_source import SupersetAPISource

    return _source(SupersetAPISource)


def test_api_yield_dashboard_uses_superset7_description():
    dashboard = DashboardResult(id=7, dashboard_title="Sales", url="/superset/dashboard/7/", description="from api")
    assert _yielded_description(_api_source(), dashboard) == "from api"


def test_api_yield_dashboard_null_description_yields_none():
    dashboard = DashboardResult(id=7, dashboard_title="Sales", url="/superset/dashboard/7/", description=None)
    assert _yielded_description(_api_source(), dashboard) is None


def test_api_yield_dashboard_without_description_field_yields_none():
    # Superset 6 and older omit the field; no export fallback.
    dashboard = DashboardResult(id=7, dashboard_title="Sales", url="/superset/dashboard/7/")
    assert _yielded_description(_api_source(), dashboard) is None


def test_db_yield_dashboard_carries_description():
    from metadata.ingestion.source.dashboard.superset.db_source import SupersetDBSource

    dashboard = FetchDashboard(id=7, dashboard_title="Sales", description="from db")
    assert _yielded_description(_source(SupersetDBSource), dashboard) == "from db"
