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
"""Unit tests for NiFi connection handling."""

from unittest.mock import MagicMock, patch

from requests import Response, Session

from metadata.generated.schema.entity.services.connections.pipeline.nifi.clientCertificateAuth import (
    NifiClientCertificateAuth,
)
from metadata.generated.schema.entity.services.connections.pipeline.nifiConnection import (
    NifiConnection as NifiConnectionConfig,
)
from metadata.ingestion.connections.connection import BaseConnection
from metadata.ingestion.source.pipeline.nifi.connection import NifiConnection

CONNECTION_MODULE = "metadata.ingestion.source.pipeline.nifi.connection"


def test_nifi_connection_is_base_connection():
    assert issubclass(NifiConnection, BaseConnection)


def test_get_client_builds_the_client():
    with patch(f"{CONNECTION_MODULE}.NifiClient") as mock_builder:
        conn = NifiConnection(MagicMock())
        client = conn.client

    assert client is mock_builder.return_value
    mock_builder.assert_called_once()


def test_test_connection_runs_steps():
    conn = NifiConnection(MagicMock())
    conn._client = MagicMock()
    with patch(f"{CONNECTION_MODULE}.test_connection_steps") as mock_step:
        result = conn.test_connection(metadata=MagicMock())

    assert result is mock_step.return_value


def test_certificate_auth_lists_process_groups_on_nifi_2():
    host = "https://nifi.example.com"
    conn = NifiConnection(
        NifiConnectionConfig(
            hostPort=host,
            nifiConfig=NifiClientCertificateAuth(
                certificateAuthorityPath="ca.pem",
                clientCertificatePath="client.pem",
                clientkeyPath="client.key",
            ),
        )
    )
    responses = {
        f"{host}/nifi-api/resources": b'{"resources":[{"identifier":"/process-groups/demo"}]}',
        f"{host}/nifi-api/flow/process-groups/demo": b'{"processGroupFlow":{"id":"demo"}}',
    }

    def request(method, url, **kwargs):
        response = Response()
        response.url = str(url)
        body = responses.get(response.url) if method == "GET" else None
        response.status_code = 200 if body else 404
        response._content = body or b"Not Found"
        return response

    with patch.object(Session, "request", side_effect=request):
        assert list(conn.client.list_process_groups()) == [{"processGroupFlow": {"id": "demo"}}]
