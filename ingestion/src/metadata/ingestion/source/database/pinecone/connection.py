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
Source connection handler for Pinecone.

Pinecone is reached over REST: a check's reported ``command`` is the endpoint it
called, and failures arrive as ``requests`` errors carrying the HTTP status.
"""

from __future__ import annotations

from typing import TYPE_CHECKING
from urllib.parse import urlparse

from pydantic import SecretStr
from requests.exceptions import SSLError

from metadata.core.connections.test_connection import (
    ErrorPack,
    Matchers,
    check,
    when,
)
from metadata.core.connections.test_connection.checks.database import DatabaseStep
from metadata.core.connections.test_connection.checks.rest import (
    call_endpoint,
    http_status,
    verify_access,
)
from metadata.core.connections.test_connection.checks.summary import enumerated
from metadata.core.connections.test_connection.network import NETWORK_ERRORS, probe_or_fail
from metadata.core.connections.test_connection.records import Diagnosis, Evidence
from metadata.generated.schema.entity.services.connections.database.pineconeConnection import (
    PineconeConnection as PineconeConnectionConfig,
)
from metadata.ingestion.connections.connection import BaseConnection
from metadata.ingestion.source.database.pinecone.client import (
    DataPlaneError,
    NoPrivateEndpointError,
    PineconeClient,
)
from metadata.utils.credentials import normalize_pem_string
from metadata.utils.ssl_manager import SSLManager
from metadata.utils.ssl_registry import get_verify_ssl_fn

if TYPE_CHECKING:
    from metadata.core.connections.lifetime import Borrowed
    from metadata.core.connections.test_connection import ChecksProvider
    from metadata.ingestion.source.database.pinecone.models import IndexDescription

DEFAULT_API_URL = "https://api.pinecone.io"
PEM_HEADER = "-----BEGIN"
HTTPS_PORT = 443
HTTP_PORT = 80

LIST_INDEXES_COMMAND = "GET /indexes"
LIST_NAMESPACES_COMMAND = "GET /namespaces"
DESCRIBE_STATS_COMMAND = "POST /describe_index_stats"

PINECONE_ERRORS = ErrorPack(
    when(Matchers.exception(NoPrivateEndpointError)).diagnose(
        "No private endpoint for the index",
        fix="Create a private endpoint in the index's region (Settings > Network in the Pinecone console), "
        "or turn off Use Private Endpoints.",
    ),
    when(Matchers.all_of(Matchers.exception(DataPlaneError), http_status(401))).diagnose(
        "Index data refused",
        fix="The project accepted the API key but its indexes refused it. Projects that only accept traffic "
        "through private endpoints (Settings > Network in the Pinecone console) refuse requests from anywhere "
        "else: turn on Use Private Endpoints and run the ingestion where those endpoints resolve.",
    ),
    when(http_status(401)).diagnose(
        "API key rejected",
        fix="Check the API key. Keys belong to one project and stop working once deleted in the Pinecone console.",
    ),
    when(http_status(403)).diagnose(
        "API key lacks permission",
        fix="Use an API key whose role can read the project's indexes and their data.",
    ),
    when(Matchers.exception(SSLError)).diagnose(
        "TLS certificate not trusted",
        fix="When going through a proxy, set Verify SSL with the proxy's CA certificate.",
    ),
).including(NETWORK_ERRORS)


def api_host_and_port(api_url: str) -> tuple[str, int]:
    parsed = urlparse(api_url)
    default_port = HTTP_PORT if parsed.scheme == "http" else HTTPS_PORT
    return parsed.hostname or api_url, parsed.port or default_port


def api_url_of(connection: PineconeConnectionConfig) -> str:
    return str(connection.hostPort or DEFAULT_API_URL)


class PineconeChecks:
    """Test-connection checks for Pinecone."""

    errors = PINECONE_ERRORS

    def __init__(self, client: Borrowed[PineconeClient], connection: PineconeConnectionConfig) -> None:
        self._client = client
        self._connection = connection
        self._indexes: list[IndexDescription] = []

    @check(DatabaseStep.CheckAccess)
    def check_access(self) -> Evidence:
        probe_or_fail(*api_host_and_port(api_url_of(self._connection)))
        return verify_access(self._client.client.list_indexes, LIST_INDEXES_COMMAND)

    @check(DatabaseStep.GetSchemas)
    def get_indexes(self) -> Evidence:
        self._indexes = call_endpoint(self._client.client.list_indexes, LIST_INDEXES_COMMAND)
        if not self._indexes:
            return Evidence(
                summary="no indexes enumerated",
                command=LIST_INDEXES_COMMAND,
                caveat=Diagnosis(
                    title="No indexes visible",
                    remediation="The project has no indexes yet, or the API key belongs to another project; "
                    "ingestion would collect nothing as configured.",
                ),
            )
        plural = "index" if len(self._indexes) == 1 else "indexes"
        return Evidence(summary=f"{len(self._indexes)} {plural} enumerated", command=LIST_INDEXES_COMMAND)

    @check(DatabaseStep.GetTables)
    def get_namespaces(self) -> Evidence:
        if not self._indexes:
            return Evidence(summary="no index to read namespaces from", command=LIST_NAMESPACES_COMMAND)
        index = self._indexes[0]
        command = LIST_NAMESPACES_COMMAND if index.is_serverless else DESCRIBE_STATS_COMMAND
        namespaces = call_endpoint(lambda: self._client.client.list_namespaces(index), command)
        return Evidence(
            summary=f"{enumerated(len(namespaces), 'namespace')} in index '{index.name}'",
            command=command,
        )


class PineconeConnection(BaseConnection[PineconeConnectionConfig, PineconeClient]):
    def _verify_ssl(self) -> bool | str | None:
        """What requests verifies the server certificate against.

        The UI stores a CA certificate's content and YAML usually its path; requests needs a path,
        so content is written to a file for the life of the connection.
        """
        connection = self.service_connection
        verify_ssl = get_verify_ssl_fn(connection.verifySSL)(connection.sslConfig) if connection.verifySSL else None
        if isinstance(verify_ssl, str) and PEM_HEADER in verify_ssl:
            manager = SSLManager(ca=SecretStr(normalize_pem_string(verify_ssl)))
            self._on_close(manager.cleanup_temp_files)
            verify_ssl = manager.ca_file_path
        return verify_ssl

    def _get_client(self) -> PineconeClient:
        connection = self.service_connection
        verify_ssl = self._verify_ssl()
        client = PineconeClient(
            api_key=connection.apiKey.get_secret_value(),
            api_url=api_url_of(connection),
            verify_ssl=verify_ssl,
            use_private_endpoints=bool(connection.usePrivateEndpoints),
        )
        self._on_close(client.close)
        return client

    def checks(self) -> ChecksProvider:
        return PineconeChecks(client=self.borrow(), connection=self.service_connection)
