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

"""Exercise the HTTP response for live and deleted automation workflows."""

from http import HTTPStatus
from unittest.mock import patch

import pytest
from flask import Blueprint, Flask

from metadata.automations import execute_runner
from metadata.generated.schema.entity.automations.workflow import Workflow
from openmetadata_managed_apis.api.routes import run_automation
from openmetadata_managed_apis.utils import security_compat


@pytest.fixture
def client(monkeypatch):
    monkeypatch.setattr(security_compat, "requires_access_decorator", lambda _: lambda view: view)
    app = Flask(__name__)
    blueprint = Blueprint("test-run-automation", __name__)
    run_automation.get_fn(blueprint)
    app.register_blueprint(blueprint)
    return app.test_client()


@pytest.mark.parametrize(
    ("workflow_exists", "expected_message"),
    [
        (False, "Workflow [test-connection] no longer exists. Skipped."),
        (True, "Workflow [test-connection] has been triggered."),
    ],
    ids=["deleted", "live"],
)
def test_run_automation_reports_workflow_outcome(client, workflow_exists, expected_message):
    payload = {
        "id": "00000000-0000-0000-0000-000000000001",
        "name": "test-connection",
        "workflowType": "TEST_CONNECTION",
        "request": {
            "connection": {"config": {"type": "SQLite"}},
            "serviceType": "Database",
            "connectionType": "SQLite",
        },
        "openMetadataServerConnection": {"hostPort": "http://openmetadata:8585/api"},
    }
    with (
        patch.object(execute_runner, "OpenMetadata", autospec=True) as metadata_class,
        patch("metadata.automations.runner._test_connection") as test_connection,
    ):
        metadata_class.return_value.get_by_name.return_value = (
            Workflow.model_validate(payload) if workflow_exists else None
        )
        response = client.post("/run_automation", json=payload)

    assert response.status_code == HTTPStatus.OK
    assert response.get_json() == {"message": expected_message}
    assert test_connection.call_count == int(workflow_exists)
