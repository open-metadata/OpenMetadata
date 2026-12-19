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

"""A deleted automation workflow must not crash the runner (issue #38521)."""

from unittest.mock import MagicMock, patch

from metadata.automations import execute_runner
from metadata.automations.execute_runner import WORKFLOW_NOT_FOUND
from metadata.generated.schema.entity.automations.testServiceConnection import (
    TestServiceConnectionRequest,
)
from metadata.generated.schema.entity.services.connections.database.sqliteConnection import (
    SQLiteConnection,
)
from metadata.generated.schema.entity.services.databaseService import DatabaseConnection


def _build_test_connection_request() -> TestServiceConnectionRequest:
    return TestServiceConnectionRequest(
        connection=DatabaseConnection(config=SQLiteConnection()),
        ingestionRunner="test-runner",
    )


def test_execute_skips_deleted_workflow():
    encrypted = MagicMock()
    encrypted.name.root = "deleted-test-workflow"
    client = MagicMock()
    client.get_by_name.return_value = None

    with patch.object(execute_runner, "OpenMetadata", return_value=client):
        result = execute_runner.execute(encrypted)

    assert result is WORKFLOW_NOT_FOUND

    request = _build_test_connection_request()
    workflow = MagicMock()
    with patch("metadata.automations.runner._test_connection") as test_connection:
        execute_runner.run_workflow(request, workflow, client)

    test_connection.assert_called_once_with(client, request.connection.config, workflow)


def test_execute_still_runs_existing_workflow():
    encrypted = MagicMock()
    encrypted.name.root = "live-workflow"
    workflow = MagicMock()
    workflow.name = encrypted.name
    workflow.request = _build_test_connection_request()
    client = MagicMock()
    client.get_by_name.return_value = workflow

    with (
        patch.object(execute_runner, "OpenMetadata", return_value=client),
        patch("metadata.automations.runner._test_connection") as test_connection,
    ):
        result = execute_runner.execute(encrypted)

    assert result is None
    test_connection.assert_called_once_with(client, workflow.request.connection.config, workflow)
