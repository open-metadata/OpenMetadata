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

import io
import zipfile
from unittest.mock import MagicMock

from metadata.ingestion.source.dashboard.superset.client import SupersetAPIClient
from metadata.ingestion.source.dashboard.superset.models import DashboardResult, FetchDashboard
from metadata.ingestion.source.dashboard.superset.queries import (
    FETCH_DASHBOARDS,
    FETCH_PUBLISHED_DASHBOARDS,
)


def _client_with_export(content: bytes, status_code: int = 200) -> SupersetAPIClient:
    client = SupersetAPIClient.__new__(SupersetAPIClient)
    response = MagicMock(status_code=status_code, content=content)
    client.client = MagicMock()
    client.client.get_raw.return_value = response
    return client


def _bundle(yaml_text: str) -> bytes:
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w") as bundle:
        bundle.writestr("dashboard_export_20261215T101500/dashboards/Sales_7.yaml", yaml_text)
    return buffer.getvalue()


def test_export_bundle_multiline_description():
    client = _client_with_export(_bundle("dashboard_title: Sales\ndescription: |\n  Line one\n  Line two\n"))
    assert client.fetch_dashboard_description(7) == "Line one\nLine two"
    client.client.get_raw.assert_called_once_with("/dashboard/export/?q=!(7)", retries=0)


def test_export_bundle_without_description():
    client = _client_with_export(_bundle("dashboard_title: Sales\n"))
    assert client.fetch_dashboard_description(7) is None


def test_export_bundle_permission_failure_degrades_to_none():
    client = _client_with_export(b"forbidden", status_code=403)
    assert client.fetch_dashboard_description(7) is None


def test_export_permission_failure_disables_further_calls():
    client = _client_with_export(b"forbidden", status_code=403)
    assert client.fetch_dashboard_description(7) is None
    assert client.fetch_dashboard_description(8) is None
    client.client.get_raw.assert_called_once()


def test_export_unauthorized_disables_further_calls():
    client = _client_with_export(b"unauthorized", status_code=401)
    assert client.fetch_dashboard_description(7) is None
    assert client.fetch_dashboard_description(8) is None
    client.client.get_raw.assert_called_once()


def test_export_other_failures_do_not_disable_further_calls():
    for status_code in (404, 500):
        client = _client_with_export(b"error", status_code=status_code)
        assert client.fetch_dashboard_description(7) is None
        assert client.fetch_dashboard_description(8) is None
        assert client.client.get_raw.call_count == 2


def test_export_bundle_corrupt_zip_degrades_to_none():
    client = _client_with_export(b"not a zip")
    assert client.fetch_dashboard_description(7) is None


def test_models_carry_description():
    assert DashboardResult(id=1, description="api").description == "api"
    assert FetchDashboard(id=1, description="db").description == "db"


def test_db_queries_select_description():
    assert "d.description" in FETCH_DASHBOARDS
    assert "d.description" in FETCH_PUBLISHED_DASHBOARDS


def _api_source(export_description):
    from types import SimpleNamespace

    from metadata.ingestion.source.dashboard.superset.api_source import SupersetAPISource

    source = SupersetAPISource.__new__(SupersetAPISource)
    source.client = MagicMock()
    source.client.fetch_dashboard_description.return_value = export_description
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


def test_api_yield_dashboard_uses_superset7_description_without_export():
    source = _api_source("from export")
    dashboard = DashboardResult(id=7, dashboard_title="Sales", url="/superset/dashboard/7/", description="from api")
    assert _yielded_description(source, dashboard) == "from api"
    source.client.fetch_dashboard_description.assert_not_called()


def test_api_yield_dashboard_null_description_falls_back_to_none_without_export():
    source = _api_source("from export")
    dashboard = DashboardResult(id=7, dashboard_title="Sales", url="/superset/dashboard/7/", description=None)
    assert _yielded_description(source, dashboard) is None
    source.client.fetch_dashboard_description.assert_not_called()


def test_api_yield_dashboard_without_description_field_uses_export():
    source = _api_source("from export")
    dashboard = DashboardResult(id=7, dashboard_title="Sales", url="/superset/dashboard/7/")
    assert _yielded_description(source, dashboard) == "from export"
    source.client.fetch_dashboard_description.assert_called_once_with(7)


def test_api_yield_dashboard_failed_export_still_yields_dashboard():
    source = _api_source(None)
    source.client = _client_with_export(b"forbidden", status_code=403)
    dashboard = DashboardResult(id=7, dashboard_title="Sales", url="/superset/dashboard/7/")
    assert _yielded_description(source, dashboard) is None


def test_db_yield_dashboard_carries_description():
    from types import SimpleNamespace

    from metadata.ingestion.source.dashboard.superset.db_source import SupersetDBSource

    source = SupersetDBSource.__new__(SupersetDBSource)
    source.service_connection = SimpleNamespace(hostPort="http://localhost:8088")
    source.context = MagicMock()
    source.context.get.return_value = SimpleNamespace(dashboard_service="superset", charts=[])
    source.metadata = MagicMock()
    source.get_owner_ref = lambda dashboard_details: None
    source.register_record = lambda dashboard_request: None
    dashboard = FetchDashboard(id=7, dashboard_title="Sales", description="from db")
    assert _yielded_description(source, dashboard) == "from db"
