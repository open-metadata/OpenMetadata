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
Source connection handler
"""

from copy import deepcopy
from typing import Any
from urllib.parse import urlsplit

from sqlalchemy.engine import Engine

from metadata.generated.schema.entity.automations.workflow import (
    Workflow as AutomationWorkflow,
)
from metadata.generated.schema.entity.services.connections.database.verticaConnection import (
    VerticaConnection as VerticaConnectionConfig,
)
from metadata.generated.schema.entity.services.connections.testConnectionResult import (
    TestConnectionResult,
)
from metadata.ingestion.connections.builders import (
    get_connection_args_common,
    get_connection_options_dict,
)
from metadata.ingestion.connections.connection import BaseConnection
from metadata.ingestion.connections.strategies import BasicAuthStrategy
from metadata.ingestion.connections.test_connections import (
    SourceConnectionException,
    test_connection_db_common,
)
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.source.database.vertica.queries import (
    VERTICA_LIST_DATABASES,
    VERTICA_TEST_GET_QUERIES,
)
from metadata.utils.constants import THREE_MIN

DEFAULT_VERTICA_PORT = 5433


class VerticaConnection(BaseConnection[VerticaConnectionConfig, Engine]):
    def _get_client(self) -> Engine:
        """
        Return the SQLAlchemy Engine for Vertica.
        """
        return BasicAuthStrategy(self.service_connection).build()

    def get_connection_dict(self) -> dict[str, Any]:
        """Return the connection parameters for data-diff.

        Preferred over a rendered URL because credentials reach vertica_python
        verbatim. connectionOptions and connectionArguments pass through as they
        are, the way the ingestion engine hands them to vertica_python, so any
        service that ingests already holds values the driver accepts.
        """
        connection = deepcopy(self.service_connection)
        # The engine's own connect_args reader; it also resolves secret references
        # in both options and arguments, which is why it runs before the options read.
        arguments = get_connection_args_common(connection)
        host_port = connection.hostPort or ""
        try:
            # Reads a bracketed IPv6 "[::1]:5433" the way the ingestion engine's URL does.
            address = urlsplit(f"//{host_port}")
            host, port = address.hostname, address.port
        except ValueError:
            address = None
            host, port = None, None
        # urlsplit would quietly drop credentials typed into hostPort ("user:pw@host"),
        # trailing path/query/fragment delimiters, or stripped control characters.
        if not host or address is None or address.netloc != host_port or any(char in host_port for char in "@/?#"):
            # Not a ValueError: BaseTableParameter._get_service_connection_config
            # catches that and silently falls back to the rendered URL.
            raise SourceConnectionException(
                "Vertica hostPort is not 'host' or 'host:port', so the table diff cannot connect. "
                "Set 'Host and Port' on the service connection."
            )
        return {
            **(get_connection_options_dict(connection) or {}),
            **arguments,
            "driver": "vertica",
            "host": host,
            "port": DEFAULT_VERTICA_PORT if port is None else port,
            "user": connection.username,
            "password": connection.password.get_secret_value() if connection.password else None,
            "database": connection.database,
        }

    def test_connection(
        self,
        metadata: OpenMetadata,
        automation_workflow: AutomationWorkflow | None = None,
        timeout_seconds: int | None = THREE_MIN,
    ) -> TestConnectionResult:
        """
        Test connection. This can be executed either as part
        of a metadata workflow or during an Automation Workflow
        """
        queries = {
            "GetQueries": VERTICA_TEST_GET_QUERIES,
            "GetDatabases": VERTICA_LIST_DATABASES,
        }
        return test_connection_db_common(
            metadata=metadata,
            engine=self.client,
            service_connection=self.service_connection,
            automation_workflow=automation_workflow,
            queries=queries,
            timeout_seconds=timeout_seconds,
        )
