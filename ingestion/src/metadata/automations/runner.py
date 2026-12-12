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
Run the Automation Workflow for OpenMetadata
"""

from metadata.automations.execute_runner import run_workflow
from metadata.generated.schema.entity.automations.testServiceConnection import (
    TestServiceConnectionRequest,
)
from metadata.generated.schema.entity.automations.workflow import (
    Workflow as AutomationWorkflow,
)
from metadata.ingestion.connections.secrets import copy_connection_settings
from metadata.ingestion.connections.test_connections import (
    raise_test_connection_exception,
)
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.source.connections import (
    create_connection,
    get_connection,
    get_test_connection_fn,
)
from metadata.utils.helpers import with_docker_host
from metadata.utils.ssl_manager import SSLManager, check_ssl_and_init


@run_workflow.register
def _(
    request: TestServiceConnectionRequest,
    automation_workflow: AutomationWorkflow,
    metadata: OpenMetadata,
):
    """
    Run the test connection
    """
    connection_config = copy_connection_settings(request.connection.config)
    manager = check_ssl_and_init(connection_config)
    ssl_manager = manager if isinstance(manager, SSLManager) else None
    try:
        if ssl_manager:
            connection_config = ssl_manager.setup_ssl(connection_config)
        try:
            host_port = getattr(connection_config, "hostPort", None)
            if "localhost" in str(host_port or ""):
                result = _test_connection(metadata, connection_config)
                raise_test_connection_exception(result)
            _test_connection(metadata, connection_config, automation_workflow)
        except Exception:
            host_port = getattr(connection_config, "hostPort", None)
            if host_port is None or "localhost" not in str(host_port):
                raise
            _test_connection(metadata, with_docker_host(connection_config), automation_workflow)
    finally:
        if ssl_manager:
            ssl_manager.cleanup_temp_files()


def _test_connection(
    metadata: OpenMetadata,
    config,
    automation_workflow: AutomationWorkflow | None = None,
):
    """
    Test the connection
    """
    owned = create_connection(config)
    if owned is not None:
        with owned:
            return owned.test_connection(metadata, automation_workflow=automation_workflow)
    # Non-migrated / custom connector: legacy module-level test_connection.
    # Migrated connectors go through create_connection above, so this always
    # resolves to the legacy (metadata, connection, config) signature.
    test_connection_fn = get_test_connection_fn(config)
    connection = get_connection(config)
    return test_connection_fn(metadata, connection, config, automation_workflow=automation_workflow)
