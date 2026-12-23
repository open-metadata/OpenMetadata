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
"""A Power BI source whose REST calls are answered from a route table, run through the data model stage."""

import json
from unittest.mock import patch
from urllib.parse import urlsplit

from requests import Response

from metadata.generated.schema.metadataIngestion.workflow import OpenMetadataWorkflowConfig
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.source.dashboard.powerbi.client import PowerBiApiClient, PowerBiClient
from metadata.ingestion.source.dashboard.powerbi.metadata import PowerbiSource
from metadata.ingestion.source.dashboard.powerbi.models import Dataset, Group

WORKSPACE_ID = "sales-workspace"
DATASET_ID = "revenue-dataset"


def build_powerbi_source(monkeypatch, routes, connection=None, **pipeline_config):
    """Routes map a request path to (status, body) or to an exception to raise; returns (source, calls)."""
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
