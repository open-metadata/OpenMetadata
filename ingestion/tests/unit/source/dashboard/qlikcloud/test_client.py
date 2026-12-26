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
"""Unit tests for the Qlik Cloud API client."""

import json
import ssl
from unittest.mock import MagicMock, patch

import requests

from metadata.generated.schema.entity.services.connections.dashboard.qlikCloudConnection import (
    QlikCloudConnection,
)
from metadata.ingestion.source.dashboard.qlikcloud.client import QlikCloudClient

CLIENT_MODULE = "metadata.ingestion.source.dashboard.qlikcloud.client"


def test_websocket_requires_certificate_verification():
    config = QlikCloudConnection(hostPort="https://tenant.qlikcloud.com", token="secret")

    with (
        patch(f"{CLIENT_MODULE}.TrackedREST"),
        patch("websocket.create_connection") as create_connection,
    ):
        client = QlikCloudClient(config)
        client.connect_websocket("dashboard-id")

    create_connection.assert_called_once_with(
        "wss://tenant.qlikcloud.com/app/dashboard-id",
        sslopt={"cert_reqs": ssl.CERT_REQUIRED},
        header={"Authorization": "Bearer secret"},
    )
    create_connection.return_value.recv.assert_called_once_with()


def _config() -> QlikCloudConnection:
    return QlikCloudConnection(hostPort="https://tenant.qlikcloud.com", token="secret")


def _client_with_mocked_rest():
    """QlikCloudClient whose TrackedREST boundary is a mock.

    Pagination is driven by ``client.client.get.side_effect`` / ``return_value``.
    """
    with patch(f"{CLIENT_MODULE}.TrackedREST"):
        return QlikCloudClient(_config())


def _apps_page(app_ids, next_href=None):
    links = {"next": {"href": next_href}} if next_href else {}
    return {"data": [{"id": aid, "name": f"app-{aid}"} for aid in app_ids], "links": links}


def test_get_dashboards_list_terminates_on_falsy_response():
    # A falsy response (None from the REST client for an error it cannot classify)
    # must end pagination instead of re-requesting the same URL forever.
    client = _client_with_mocked_rest()
    client.client.get.return_value = None

    result = list(client.get_dashboards_list())

    assert result == []
    assert client.client.get.call_count == 1


def test_get_projects_list_terminates_on_falsy_response():
    client = _client_with_mocked_rest()
    client.client.get.return_value = None

    result = list(client.get_projects_list())

    assert result == []
    assert client.client.get.call_count == 1


def test_get_dashboards_list_paginates_across_multiple_pages():
    client = _client_with_mocked_rest()
    client.client.get.side_effect = [_apps_page(["a1", "a2"], next_href="next"), _apps_page(["a3"])]

    result = list(client.get_dashboards_list())

    assert [app.id for app in result] == ["a1", "a2", "a3"]
    assert client.client.get.call_count == 2


def test_get_dashboards_list_handles_empty_data_page_without_error():
    # A valid page with empty data is truthy: it must be handled by the existing
    # no-next-link branch, not misclassified as an error by the falsy guard.
    client = _client_with_mocked_rest()
    client.client.get.return_value = {"data": [], "links": {}}

    result = list(client.get_dashboards_list())

    assert result == []
    assert client.client.get.call_count == 1


def _error_response(status: int, body: dict) -> requests.Response:
    resp = requests.Response()
    resp.status_code = status
    resp._content = json.dumps(body).encode()
    resp.headers["Content-Type"] = "application/json"
    resp.url = "https://tenant.qlikcloud.com/api/v1/items?resourceType=app&limit=100"
    return resp


def _client_with_real_rest_and_session(resp: requests.Response) -> QlikCloudClient:
    """Real QlikCloudClient (genuine TrackedREST/REST) whose underlying requests
    session answers `resp`, exercising the real ``REST._one_request`` code path.
    """
    client = QlikCloudClient(_config())
    client.client._session = MagicMock()
    client.client._session.request.return_value = resp
    return client


def test_get_dashboards_list_terminates_on_qlik_nested_error_envelope():
    # Reproduces the reported hang end-to-end: a non-retryable 4xx with Qlik's
    # documented nested error envelope ({"errors":[{"code":...}]}) makes the
    # shared REST client return None (it cannot classify the body); the
    # pagination loop must terminate instead of re-requesting the same URL forever.
    # Without the fix this test hangs (infinite loop) and times out.
    client = _client_with_real_rest_and_session(
        _error_response(
            401,
            {"errors": [{"code": "HTTP-4001", "title": "Unauthorized", "detail": "Token expired"}]},
        )
    )

    result = list(client.get_dashboards_list())

    assert result == []
    # One HTTP request only: no infinite loop, no API flood, no hang.
    assert client.client._session.request.call_count == 1
