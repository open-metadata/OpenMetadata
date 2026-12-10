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
"""Power BI refresh history enrichment through the data model ingestion stage."""

import json
import logging
from datetime import datetime, timezone
from unittest.mock import patch
from urllib.parse import urlsplit

import pytest
from requests import Response
from requests.exceptions import Timeout

from metadata.generated.schema.metadataIngestion.workflow import OpenMetadataWorkflowConfig
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.source.dashboard.powerbi.client import PowerBiApiClient, PowerBiClient
from metadata.ingestion.source.dashboard.powerbi.metadata import PowerbiSource
from metadata.ingestion.source.dashboard.powerbi.models import Dataflow, Datamart, Dataset, Group

WORKSPACE_ID = "sales-workspace"
DATASET_ID = "revenue-dataset"
REFRESH_PATH = f"/v1.0/myorg/groups/{WORKSPACE_ID}/datasets/{DATASET_ID}/refreshes"
SUCCESS_TIMESTAMP = int(datetime(2026, 12, 8, 15, 45, 0, 125_000, tzinfo=timezone.utc).timestamp() * 1000)


@pytest.fixture
def powerbi_over_http(monkeypatch):
    def build(routes, **pipeline_config):
        config = {
            "source": {
                "type": "powerbi",
                "serviceName": "powerbi_refresh_test",
                "serviceConnection": {
                    "config": {
                        "type": "PowerBI",
                        "clientId": "client_id",
                        "clientSecret": "secret",
                        "tenantId": "tenant_id",
                    }
                },
                "sourceConfig": {"config": {"type": "DashboardMetadata", "includeOwners": False, **pipeline_config}},
            },
            "sink": {"type": "metadata-rest", "config": {}},
            "workflowConfig": {
                "openMetadataServerConfig": {
                    "hostPort": "http://localhost:8585/api",
                    "authProvider": "openmetadata",
                    "securityConfig": {"jwtToken": "token"},
                }
            },
        }
        workflow = OpenMetadataWorkflowConfig.model_validate(config)
        metadata = OpenMetadata(workflow.workflowConfig.openMetadataServerConfig)
        with (
            patch("metadata.ingestion.source.dashboard.dashboard_service.DashboardServiceSource.test_connection"),
            patch("metadata.ingestion.source.dashboard.dashboard_service.create_connection"),
            patch("metadata.ingestion.source.dashboard.powerbi.client.msal"),
        ):
            source = PowerbiSource.create(config["source"], metadata)
            api_client = PowerBiApiClient(source.service_connection)
            api_client.msal_client.acquire_token_silent.return_value = {
                "access_token": "powerbi-test-token",
                "expires_in": 3600,
            }

        calls = []

        def request(method, url, params=None, **_):
            path = urlsplit(str(url)).path
            calls.append((method, path, params))
            route = routes[path]
            if isinstance(route, Exception):
                raise route
            status, body = route
            response = Response()
            response.status_code = status
            response.url = str(url)
            response._content = json.dumps(body).encode()
            return response

        monkeypatch.setattr(api_client.client._session, "request", request)
        source.client = PowerBiClient(api_client=api_client, file_client=None)
        source.context.get().__dict__["dashboard_service"] = "powerbi_refresh_test"
        return source, calls

    return build


def ingest_models(source, *, datasets=None, dataflows=None, datamarts=None):
    workspace = Group(
        id=WORKSPACE_ID,
        name="Sales",
        datasets=datasets if datasets is not None else [Dataset(id=DATASET_ID, name="Revenue")],
        dataflows=dataflows or [],
        datamarts=datamarts or [],
    )
    source._prepare_workspace_data = lambda: iter([workspace])
    models = {}
    for discovered in source.get_dashboard():
        for result in source.yield_datamodel(discovered):
            assert result.left is None
            models[result.right.name.root] = result.right
    return models


def test_last_successful_refresh_reaches_model_lifecycle(powerbi_over_http):
    source, calls = powerbi_over_http(
        {
            REFRESH_PATH: (
                200,
                {
                    "value": [
                        {"status": "Failed", "endTime": "2026-12-10T15:45:00Z"},
                        {"status": "Unknown", "startTime": "2026-12-09T15:45:00Z"},
                        {"status": "Completed", "endTime": "2026-12-07T15:45:00Z"},
                        {"status": "Completed", "endTime": "malformed"},
                        {"status": "Completed", "endTime": "2026-12-08T21:15:00.1250000+05:30"},
                        {"status": "Completed", "endTime": "2026-12-10T15:45:00"},
                        {"status": "Completed", "startTime": "2026-12-10T15:45:00Z"},
                    ],
                    "@odata.nextLink": "https://api.powerbi.com/v1.0/unused-next-page",
                },
            )
        }
    )

    model = ingest_models(source)[DATASET_ID]

    assert model.lifeCycle is not None
    assert model.lifeCycle.updated is not None
    assert model.lifeCycle.updated.timestamp.root == SUCCESS_TIMESTAMP
    assert calls == [("GET", REFRESH_PATH, {"$top": 60})]


def test_refresh_history_ignores_results_beyond_the_requested_window(powerbi_over_http):
    history = [
        *({"status": "Unknown"} for _ in range(59)),
        {"status": "Completed", "endTime": "2026-12-08T15:45:00.125Z"},
        {"status": "Completed", "endTime": "2026-12-09T15:45:00Z"},
    ]
    source, calls = powerbi_over_http({REFRESH_PATH: (200, {"value": history})})

    model = ingest_models(source)[DATASET_ID]

    assert model.lifeCycle is not None
    assert model.lifeCycle.updated is not None
    assert model.lifeCycle.updated.timestamp.root == SUCCESS_TIMESTAMP
    assert calls == [("GET", REFRESH_PATH, {"$top": 60})]


@pytest.mark.parametrize(
    "history",
    [
        [],
        [{"status": "Failed", "endTime": "2026-12-10T15:45:00Z"}],
        [{"status": "Completed", "startTime": "2026-12-10T15:45:00Z"}],
    ],
    ids=["empty", "failed-only", "completion-time-absent"],
)
def test_without_completed_end_time_model_has_no_lifecycle_observation(powerbi_over_http, history):
    source, calls = powerbi_over_http({REFRESH_PATH: (200, {"value": history})})

    assert ingest_models(source)[DATASET_ID].lifeCycle is None
    assert calls == [("GET", REFRESH_PATH, {"$top": 60})]


@pytest.mark.parametrize(
    "response",
    [
        (400, {"error": {"code": "InvalidRequest"}}),
        (403, {"error": {"code": "PowerBINotAuthorizedException"}}),
        (200, {"value": None}),
        Timeout("request timed out"),
    ],
    ids=["unsupported", "forbidden", "malformed-history", "transport-error"],
)
def test_unavailable_refresh_history_still_ingests_the_model(powerbi_over_http, response):
    source, calls = powerbi_over_http({REFRESH_PATH: response})

    model = ingest_models(source)[DATASET_ID]

    assert model.displayName == "Revenue"
    assert model.lifeCycle is None
    assert calls == [("GET", REFRESH_PATH, {"$top": 60})]


def test_forbidden_refresh_history_logs_dataset_permission(powerbi_over_http, caplog):
    source, _ = powerbi_over_http({REFRESH_PATH: (403, {"error": {"code": "PowerBINotAuthorizedException"}})})

    with caplog.at_level(logging.WARNING):
        ingest_models(source)

    assert any(
        WORKSPACE_ID in message and DATASET_ID in message and "write" in message.lower() for message in caplog.messages
    )


def test_rate_limited_history_skips_remaining_history_reads(powerbi_over_http, monkeypatch):
    source, calls = powerbi_over_http({REFRESH_PATH: (429, {"error": {"code": "TooManyRequests"}})})
    waits = []
    monkeypatch.setattr("metadata.ingestion.ometa.client.time.sleep", waits.append)

    models = ingest_models(
        source,
        datasets=[Dataset(id=DATASET_ID, name="Revenue"), Dataset(id="costs", name="Costs")],
    )

    assert set(models) == {DATASET_ID, "costs"}
    assert all(model.lifeCycle is None for model in models.values())
    assert calls == [("GET", REFRESH_PATH, {"$top": 60})]
    assert waits == []


def test_refresh_history_is_skipped_when_data_model_ingestion_is_disabled(powerbi_over_http):
    source, calls = powerbi_over_http({}, includeDataModels=False)

    assert ingest_models(source) == {}
    assert calls == []


def test_refresh_history_is_only_requested_for_unfiltered_datasets(powerbi_over_http):
    export_path = "/v1.0/myorg/admin/dataflows/flow-1/export"
    source, calls = powerbi_over_http(
        {
            REFRESH_PATH: (200, {"value": []}),
            export_path: (200, {}),
        },
        dataModelFilterPattern={"excludes": ["^Private$"]},
    )

    models = ingest_models(
        source,
        datasets=[Dataset(id=DATASET_ID, name="Revenue"), Dataset(id="private", name="Private")],
        dataflows=[Dataflow(objectId="flow-1", name="Flow")],
        datamarts=[Datamart(id="mart-1", name="Mart")],
    )

    assert set(models) == {DATASET_ID, "flow-1", "mart-1"}
    assert calls == [("GET", REFRESH_PATH, {"$top": 60}), ("GET", export_path, None)]
