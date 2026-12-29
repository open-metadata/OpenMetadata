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
from metadata.utils.logger import METADATA_LOGGER

WORKSPACE_ID = "sales-workspace"
DATASET_ID = "revenue-dataset"


def refresh_path(dataset_id: str) -> str:
    return f"/v1.0/myorg/groups/{WORKSPACE_ID}/datasets/{dataset_id}/refreshes"


REFRESH_PATH = refresh_path(DATASET_ID)
SUCCESS_TIMESTAMP = int(datetime(2026, 12, 8, 15, 45, 0, 125_000, tzinfo=timezone.utc).timestamp() * 1000)
NOT_FOUND = (404, {"error": {"code": "ItemNotFound"}})
ADMIN_APIS = {"useAdminApis": True}
EMPTY_HISTORY = (200, {"value": []})


@pytest.fixture
def powerbi_over_http(monkeypatch):
    def build(routes, connection=None, **pipeline_config):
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
                        **(connection or {}),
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
    # Source.run() attaches this handler, which counts every warning logged on the ingestion logger in the run summary.
    source._activate_handler()
    try:
        for discovered in source.get_dashboard():
            for result in source.yield_datamodel(discovered):
                assert result.left is None
                models[result.right.name.root] = result.right
    finally:
        source._deactivate_handler()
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


@pytest.mark.parametrize("end_time", ["2026-12-10T15:45:00", "malformed"], ids=["no-timezone", "unparseable"])
def test_ignored_completion_time_is_logged_with_its_model(powerbi_over_http, caplog, end_time):
    source, _ = powerbi_over_http({REFRESH_PATH: (200, {"value": [{"status": "Completed", "endTime": end_time}]})})

    with caplog.at_level(logging.DEBUG, logger=METADATA_LOGGER):
        model = ingest_models(source)[DATASET_ID]

    assert model.lifeCycle is None
    assert any(DATASET_ID in message and end_time in message for message in caplog.messages)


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


@pytest.mark.parametrize(
    "listed",
    [
        {"isRefreshable": False},
        {"contentProviderType": "PbixInDirectQueryMode"},
        {"contentProviderType": "InDirectQueryMode"},
    ],
    ids=["workspace-listing", "admin-scan-pbix", "admin-scan"],
)
def test_direct_query_models_are_ingested_without_a_history_read(powerbi_over_http, listed):
    source, calls = powerbi_over_http({})

    model = ingest_models(source, datasets=[Dataset.model_validate({"id": DATASET_ID, "name": "Revenue", **listed})])[
        DATASET_ID
    ]

    assert model.lifeCycle is None
    assert calls == []


@pytest.mark.parametrize(
    "listed",
    [
        {"isRefreshable": True},
        {"contentProviderType": "PbixInCompositeMode"},
        {"contentProviderType": "RealTime"},
    ],
    ids=["refreshable", "composite", "push"],
)
def test_models_that_refresh_keep_their_history_read(powerbi_over_http, listed):
    source, calls = powerbi_over_http(
        {REFRESH_PATH: (200, {"value": [{"status": "Completed", "endTime": "2026-12-08T15:45:00.125Z"}]})}
    )

    model = ingest_models(source, datasets=[Dataset.model_validate({"id": DATASET_ID, "name": "Revenue", **listed})])[
        DATASET_ID
    ]

    assert model.lifeCycle is not None
    assert model.lifeCycle.updated is not None
    assert model.lifeCycle.updated.timestamp.root == SUCCESS_TIMESTAMP
    assert calls == [("GET", REFRESH_PATH, {"$top": 60})]


def test_history_power_bi_does_not_keep_is_not_reported_as_a_failure(powerbi_over_http, caplog):
    source, _ = powerbi_over_http(
        {REFRESH_PATH: (415, {"error": {"message": "This API can only be called on a Model-based dataset"}})}
    )

    with caplog.at_level(logging.DEBUG, logger=METADATA_LOGGER):
        model = ingest_models(source)[DATASET_ID]

    assert model.lifeCycle is None
    assert source.status.warnings == []
    assert not any(record.levelno >= logging.WARNING and DATASET_ID in record.getMessage() for record in caplog.records)
    assert any(
        record.levelno == logging.DEBUG
        and DATASET_ID in record.getMessage()
        and "keeps no refresh history" in record.getMessage()
        for record in caplog.records
    )


def test_admin_mode_skips_the_rest_of_a_workspace_it_cannot_reach(powerbi_over_http):
    source, calls = powerbi_over_http(
        {REFRESH_PATH: NOT_FOUND, refresh_path("costs"): EMPTY_HISTORY}, connection=ADMIN_APIS
    )

    models = ingest_models(
        source,
        datasets=[Dataset(id=DATASET_ID, name="Revenue"), Dataset(id="costs", name="Costs")],
    )

    assert set(models) == {DATASET_ID, "costs"}
    assert calls == [("GET", REFRESH_PATH, {"$top": 60})]


def test_admin_mode_keeps_reading_a_workspace_after_one_model_succeeded(powerbi_over_http):
    source, calls = powerbi_over_http(
        {REFRESH_PATH: EMPTY_HISTORY, refresh_path("costs"): NOT_FOUND, refresh_path("margin"): EMPTY_HISTORY},
        connection=ADMIN_APIS,
    )

    ingest_models(
        source,
        datasets=[
            Dataset(id=DATASET_ID, name="Revenue"),
            Dataset(id="costs", name="Costs"),
            Dataset(id="margin", name="Margin"),
        ],
    )

    assert [path for _, path, _ in calls] == [REFRESH_PATH, refresh_path("costs"), refresh_path("margin")]


def test_member_mode_keeps_reading_a_workspace_after_not_found(powerbi_over_http):
    source, calls = powerbi_over_http(
        {REFRESH_PATH: NOT_FOUND, refresh_path("costs"): EMPTY_HISTORY},
        connection={"useAdminApis": False},
    )

    ingest_models(
        source,
        datasets=[Dataset(id=DATASET_ID, name="Revenue"), Dataset(id="costs", name="Costs")],
    )

    assert [path for _, path, _ in calls] == [REFRESH_PATH, refresh_path("costs")]


@pytest.mark.parametrize(
    ("response", "advice", "logged_models"),
    [
        ((403, {"error": {"code": "PowerBINotAuthorizedException"}}), "write permission", [DATASET_ID, "costs"]),
        # Admin mode skips the rest of a workspace it cannot reach, so only the first model is logged.
        (NOT_FOUND, "member of the workspace", [DATASET_ID]),
    ],
    ids=["forbidden", "workspace-unreachable"],
)
def test_history_the_identity_cannot_access_is_logged_without_a_run_summary_warning(
    powerbi_over_http, caplog, response, advice, logged_models
):
    source, _ = powerbi_over_http({REFRESH_PATH: response, refresh_path("costs"): response}, connection=ADMIN_APIS)

    with caplog.at_level(logging.INFO, logger=METADATA_LOGGER):
        ingest_models(
            source,
            datasets=[Dataset(id=DATASET_ID, name="Revenue"), Dataset(id="costs", name="Costs")],
        )

    assert source.status.warnings == []
    info_lines = [
        record.getMessage()
        for record in caplog.records
        if record.levelno == logging.INFO and advice in record.getMessage().lower()
    ]
    assert len(info_lines) == len(logged_models), info_lines
    for model, line in zip(logged_models, info_lines, strict=True):
        assert WORKSPACE_ID in line and model in line, line


@pytest.mark.parametrize(
    ("response", "advice", "failed_models"),
    [
        # A throttled read skips the remaining reads, so only the first model fails.
        ((429, {"error": {"code": "TooManyRequests"}}), "throttled", [DATASET_ID]),
        ((500, {"error": {"code": "InternalServerError"}}), "availability", [DATASET_ID, "costs"]),
        (Timeout("request timed out"), "availability", [DATASET_ID, "costs"]),
    ],
    ids=["throttled", "server-error", "transport-error"],
)
def test_history_read_failures_reach_the_run_summary(powerbi_over_http, monkeypatch, response, advice, failed_models):
    source, _ = powerbi_over_http({REFRESH_PATH: response, refresh_path("costs"): response}, connection=ADMIN_APIS)
    monkeypatch.setattr("metadata.ingestion.ometa.client.time.sleep", lambda _: None)

    ingest_models(
        source,
        datasets=[Dataset(id=DATASET_ID, name="Revenue"), Dataset(id="costs", name="Costs")],
    )

    reasons = [reason for warning in source.status.warnings for reason in warning.values()]
    assert len(reasons) == len(failed_models), reasons
    for model, reason in zip(failed_models, reasons, strict=True):
        assert model in reason and advice in reason.lower(), reason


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
