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
Test PowerBI API Client
"""

import base64
import json
import logging
from unittest.mock import MagicMock, patch

import pytest
from requests import HTTPError

from metadata.generated.schema.entity.services.connections.dashboard.powerBIConnection import (
    PowerBIConnection,
)
from metadata.ingestion.source.dashboard.powerbi.client import FABRIC_OPERATION_TIMEOUT_SECONDS, PowerBiApiClient
from metadata.utils.logger import utils_logger

CONNECTION_CONFIG = {
    "clientId": "client_id",
    "clientSecret": "client_secret",
    "tenantId": "tenant_id",
}


@pytest.mark.parametrize(
    "configured, expected",
    [(None, 100), (1, 1), (100, 100), (5000, 5000), (100_000, 5000)],
    ids=["null", "one", "old-ceiling", "at-ceiling", "above-ceiling"],
)
@patch("metadata.ingestion.source.dashboard.powerbi.client.msal")
def test_page_size_is_clamped_to_the_groups_ceiling(_msal, configured, expected):
    """GetGroupsAsAdmin documents a $top ceiling of 5000, and the field is nullable."""
    connection = PowerBIConnection(**CONNECTION_CONFIG, pagination_entity_per_page=configured)

    assert PowerBiApiClient(connection).pagination_entity_per_page == expected


@pytest.mark.parametrize(
    "response, expected",
    [
        (
            {"@odata.context": "ctx", "value": [{"name": "ReportSection", "displayName": "Overview", "order": 0}]},
            [("ReportSection", "Overview")],
        ),
        ({"@odata.context": "ctx", "value": None}, []),
        ({"@odata.context": "ctx", "value": []}, []),
        (None, None),
        (ConnectionError("connection reset"), None),
    ],
    ids=["pages", "null-value", "no-pages", "error-status", "network-error"],
)
@patch("metadata.ingestion.source.dashboard.powerbi.client.msal")
def test_fetch_report_pages_tells_no_pages_from_a_failed_read(_msal, response, expected):
    """A report with no pages loses its page charts; one whose pages cannot be read keeps them."""
    api_client = PowerBiApiClient(PowerBIConnection(**CONNECTION_CONFIG))
    api_client.client = MagicMock()
    api_client.client.get.side_effect = [response]

    pages = api_client.fetch_report_pages("ws-1", "report-1")

    assert (None if pages is None else [(page.name, page.displayName) for page in pages]) == expected
    api_client.client.get.assert_called_once_with("/myorg/groups/ws-1/reports/report-1/pages")


@pytest.mark.parametrize(
    "response, logged",
    [
        ({"@odata.context": "ctx", "value": [{"name": "ReportSection", "displayName": "Overview"}]}, False),
        ({"@odata.context": "ctx", "value": None}, True),
        ({"@odata.context": "ctx", "value": []}, True),
        (None, True),
    ],
    ids=["pages", "null-value", "no-pages", "empty-response"],
)
@patch("metadata.ingestion.source.dashboard.powerbi.client.msal")
def test_fetch_report_pages_logs_an_empty_response(_msal, response, logged, caplog):
    api_client = PowerBiApiClient(PowerBIConnection(**CONNECTION_CONFIG))
    api_client.client = MagicMock()
    api_client.client.get.return_value = response

    with caplog.at_level(logging.DEBUG, logger=utils_logger().name):
        api_client.fetch_report_pages("ws-1", "report-1")

    empty_logs = [
        record
        for record in caplog.records
        if record.levelno == logging.DEBUG and "for report [report-1] in workspace [ws-1]" in record.getMessage()
    ]
    assert bool(empty_logs) is logged


def _groups_page(*workspace_ids: str, count: int) -> dict:
    return {
        "@odata.context": "ctx",
        "@odata.count": count,
        "value": [{"id": workspace_id, "name": workspace_id} for workspace_id in workspace_ids],
    }


@pytest.mark.parametrize(
    "responses, listed, is_incomplete",
    [
        (
            [_groups_page("ws-1", count=2), _groups_page("ws-1", count=2), _groups_page("ws-2", count=2)],
            ["ws-1", "ws-2"],
            False,
        ),
        ([_groups_page("ws-1", count=2), _groups_page("ws-1", count=2), None, None], ["ws-1"], True),
        ([None, _groups_page("ws-1", count=2)], ["ws-1"], True),
    ],
    ids=["complete", "page-lost-after-retry", "unreadable-count"],
)
@patch("metadata.ingestion.source.dashboard.powerbi.client.msal")
def test_fetch_all_workspaces_reports_a_listing_short_of_its_count(_msal, responses, listed, is_incomplete):
    """Stale deletion trusts an empty run only after a workspace listing that is known to be whole."""
    api_client = PowerBiApiClient(PowerBIConnection(**CONNECTION_CONFIG, pagination_entity_per_page=1))
    api_client.client = MagicMock()
    api_client.client.get.side_effect = responses
    on_incomplete = MagicMock()

    workspaces = api_client.fetch_all_workspaces(on_incomplete=on_incomplete)

    assert [workspace.id for workspace in workspaces] == listed
    assert on_incomplete.called is is_incomplete


def _fabric_definition(mashup: str, queries_metadata: dict) -> dict:
    parts = {"queryMetadata.json": json.dumps({"queriesMetadata": queries_metadata}), "mashup.pq": mashup}
    return {
        "definition": {
            "parts": [
                {"path": path, "payload": base64.b64encode(content.encode()).decode(), "payloadType": "InlineBase64"}
                for path, content in parts.items()
            ]
        }
    }


FABRIC_DEFINITION = _fabric_definition(
    "section Section1;\r\nshared Orders = let\r\n    Source = 1\r\nin\r\n    Source;\r\n",
    {"Orders": {"queryName": "Orders"}, "P_DB": {"queryName": "P_DB", "loadEnabled": False}},
)


def _fabric_response(status_code: int, headers: dict | None = None, body: dict | None = None) -> MagicMock:
    response = MagicMock(status_code=status_code, headers=headers or {})
    response.json.return_value = body
    if status_code >= 400:
        response.raise_for_status.side_effect = HTTPError(f"{status_code} Client Error")
    return response


@patch("metadata.ingestion.source.dashboard.powerbi.client.sleep")
@patch("metadata.ingestion.source.dashboard.powerbi.client.msal")
def test_fetch_dataflow_definition(_msal, _sleep):
    """A 200 carries the definition; queries without loadEnabled are the ones that load"""
    api_client = PowerBiApiClient(PowerBIConnection(**CONNECTION_CONFIG))
    api_client.fabric_client = MagicMock()
    api_client.fabric_client._request.return_value = _fabric_response(200, body=FABRIC_DEFINITION)

    export = api_client.fetch_dataflow_definition(workspace_id="ws-1", dataflow_id="df-1")

    assert export.mashup.document.startswith("section Section1;")
    assert {name: meta["loadEnabled"] for name, meta in export.mashup.queriesMetadata.items()} == {
        "Orders": True,
        "P_DB": False,
    }
    api_client.fabric_client._request.assert_called_once_with(
        "POST", "/workspaces/ws-1/dataflows/df-1/getDefinition", raw=True
    )


@patch("metadata.ingestion.source.dashboard.powerbi.client.sleep")
@patch("metadata.ingestion.source.dashboard.powerbi.client.msal")
def test_fetch_dataflow_definition_polls_long_running_operation(_msal, _sleep):
    """getDefinition may answer 202 and hand out the definition once its operation succeeds"""
    api_client = PowerBiApiClient(PowerBIConnection(**CONNECTION_CONFIG))
    api_client.fabric_client = MagicMock()
    api_client.fabric_client._request.return_value = _fabric_response(
        202, headers={"x-ms-operation-id": "op-1", "Retry-After": "1"}
    )
    replies = {
        "/operations/op-1": [{"status": "Running"}, {"status": "Succeeded"}],
        "/operations/op-1/result": [FABRIC_DEFINITION],
    }
    api_client.fabric_client.get.side_effect = lambda path: replies[path].pop(0)

    export = api_client.fetch_dataflow_definition(workspace_id="ws-1", dataflow_id="df-1")

    assert export.mashup.document.startswith("section Section1;")
    assert replies == {"/operations/op-1": [], "/operations/op-1/result": []}


@patch("metadata.ingestion.source.dashboard.powerbi.client.msal")
def test_fetch_dataflow_definition_skips_sovereign_clouds(_msal, caplog):
    """The Fabric host is the public cloud's, so another apiURL gets a clear warning instead of a failed call"""
    api_client = PowerBiApiClient(PowerBIConnection(**CONNECTION_CONFIG, apiURL="https://api.powerbigov.us"))
    api_client.fabric_client = MagicMock()

    with caplog.at_level(logging.WARNING, logger=utils_logger().name):
        assert api_client.fetch_dataflow_definition(workspace_id="ws-1", dataflow_id="df-1") is None

    api_client.fabric_client._request.assert_not_called()
    assert "public cloud" in caplog.text


@pytest.mark.parametrize(
    "response, operation_status",
    [(_fabric_response(401), None), (_fabric_response(202, headers={"x-ms-operation-id": "op-1"}), "Failed")],
    ids=["no-fabric-access", "operation-failed"],
)
@patch("metadata.ingestion.source.dashboard.powerbi.client.sleep")
@patch("metadata.ingestion.source.dashboard.powerbi.client.msal")
def test_fetch_dataflow_definition_failure_warns_with_required_access(
    _msal, _sleep, response, operation_status, caplog
):
    api_client = PowerBiApiClient(PowerBIConnection(**CONNECTION_CONFIG))
    api_client.fabric_client = MagicMock()
    api_client.fabric_client._request.return_value = response
    api_client.fabric_client.get.return_value = {"status": operation_status}

    with caplog.at_level(logging.WARNING, logger=utils_logger().name):
        assert api_client.fetch_dataflow_definition(workspace_id="ws-1", dataflow_id="df-1") is None

    assert "Fabric public APIs" in caplog.text


@patch("metadata.ingestion.source.dashboard.powerbi.client.msal")
def test_fetch_dataflow_definition_gives_up_after_timeout(_msal, caplog):
    """A stuck operation with a huge Retry-After stops within the wall-clock budget and still returns None"""
    clock = {"now": 0.0}
    sleeps = []

    def fake_sleep(seconds):
        sleeps.append(seconds)
        clock["now"] += seconds

    api_client = PowerBiApiClient(PowerBIConnection(**CONNECTION_CONFIG))
    api_client.fabric_client = MagicMock()
    api_client.fabric_client._request.return_value = _fabric_response(
        202, headers={"x-ms-operation-id": "op-1", "Retry-After": "600"}
    )
    api_client.fabric_client.get.return_value = {"status": "Running"}

    with (
        patch("metadata.ingestion.source.dashboard.powerbi.client.sleep", side_effect=fake_sleep),
        patch("metadata.ingestion.source.dashboard.powerbi.client.monotonic", side_effect=lambda: clock["now"]),
        caplog.at_level(logging.WARNING, logger=utils_logger().name),
    ):
        assert api_client.fetch_dataflow_definition(workspace_id="ws-1", dataflow_id="df-1") is None

    assert sum(sleeps) == FABRIC_OPERATION_TIMEOUT_SECONDS
    assert "did not finish within" in caplog.text
