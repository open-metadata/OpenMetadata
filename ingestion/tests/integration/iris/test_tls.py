#  Copyright 2025 OpenMetadata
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
TLS through the connector: the cell's own login with `sslConfig`, through
`IrisConnection` and its Test Connection steps, against a real server. The `iris_tls` fixture turns optional TLS on
(latest-em cells only; the other cells skip).
"""

import pytest
from tests.integration.iris.test_connection import _MetadataStub, _steps

from metadata.generated.schema.security.ssl.verifySSLConfig import SslConfig
from metadata.ingestion.source.database.iris.connection import (
    IrisConnection,
    drop_tls_settings_file,
)

pytestmark = pytest.mark.iris

CONNECTED = ["CheckAccess", "GetSchemas", "GetTables", "GetViews"]


@pytest.fixture(autouse=True)
def _settings_file():
    yield
    drop_tls_settings_file()


def _config(base, **ssl):
    return base.model_copy(update={"sslConfig": SslConfig.model_validate(ssl)}) if ssl else base


def _run(config):
    connection = IrisConnection(config)
    try:
        result = connection.test_connection(_MetadataStub(), timeout_seconds=60)
        return _steps(result)
    finally:
        connection.close()


def _passes(steps):
    for name in CONNECTED:
        assert steps[name].passed, f"{name} failed: {steps[name].errorLog}"


def test_the_session_ca_connects_and_lists_schemas(iris_tls, iris_service_connection):
    config = _config(iris_service_connection, caCertificate=iris_tls.ca.certificate)
    steps = _run(config)
    _passes(steps)
    connection = IrisConnection(config)
    try:
        from sqlalchemy import inspect

        assert "Clinic" in inspect(connection.client).get_schema_names()
    finally:
        connection.close()


def test_another_ca_fails_at_the_connect_step(iris_tls, iris_service_connection):
    steps = _run(_config(iris_service_connection, caCertificate=iris_tls.other_ca.certificate))
    assert list(steps) == ["CheckAccess"]
    assert steps["CheckAccess"].passed is False
    assert "certificate verify failed" in steps["CheckAccess"].errorLog


def test_a_certificate_for_another_host_fails(iris_tls, iris_service_connection):
    with iris_tls.certificate_for_another_host():
        steps = _run(_config(iris_service_connection, caCertificate=iris_tls.ca.certificate))
    assert steps["CheckAccess"].passed is False
    assert "X509_check_host" in steps["CheckAccess"].errorLog


def test_a_required_client_certificate(iris_tls, iris_service_connection):
    with iris_tls.client_certificate_required():
        steps = _run(_config(iris_service_connection, caCertificate=iris_tls.ca.certificate))
        assert steps["CheckAccess"].passed is False
        steps = _run(
            _config(
                iris_service_connection,
                caCertificate=iris_tls.ca.certificate,
                sslCertificate=iris_tls.client.certificate,
                sslKey=iris_tls.client.key,
            )
        )
        _passes(steps)


def test_without_ssl_config_plaintext_still_works(iris_tls, iris_service_connection):
    steps = _run(iris_service_connection)
    _passes(steps)
