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
"""Tests for Cloudberry connection discovery."""

import tempfile
from pathlib import Path
from unittest.mock import Mock

import psycopg2
import pytest

from metadata.generated.schema.entity.services.connections.database.cloudberryConnection import (
    CloudberryConnection,
)
from metadata.generated.schema.entity.services.databaseService import DatabaseConnection
from metadata.ingestion.source.connections import create_connection
from metadata.ingestion.source.database.cloudberry.metadata import CloudberrySource
from metadata.utils.filters import filter_by_schema
from metadata.utils.ssl_manager import check_ssl_and_init, get_ssl_connection


@pytest.fixture
def cloudberry_config():
    return CloudberryConnection.model_validate(
        {
            "username": "catalog",
            "authType": {"password": "test-password"},
            "hostPort": "localhost:5432",
            "database": "analytics",
        }
    )


@pytest.mark.parametrize(
    "database", ["analytics?application_name=other", "analytics/name", "dbname=other", "analytics #1"]
)
def test_selected_database_is_a_literal_driver_value(cloudberry_config, monkeypatch, database):
    config = CloudberryConnection.model_validate(
        {
            **cloudberry_config.model_dump(),
            "database": database,
            "connectionOptions": {"dbname": "other"},
            "connectionArguments": {"database": "other"},
        }
    )
    captured = {}

    def connect(*args, **kwargs):
        captured.update(kwargs)
        raise RuntimeError("driver reached")

    monkeypatch.setattr(psycopg2, "connect", connect)
    with create_connection(config) as owner, pytest.raises(RuntimeError, match="driver reached"):
        owner.client.connect()
    assert captured["dbname"] == database
    assert "database" not in captured
    assert "application_name" not in captured


@pytest.mark.parametrize("field", ["caCertificate", "sslCertificate", "sslKey"])
def test_tls_materialization_failure_prevents_connection(cloudberry_config, monkeypatch, field):
    config = CloudberryConnection.model_validate(
        {**cloudberry_config.model_dump(), "sslMode": "require", "sslConfig": {field: "certificate"}}
    )

    def cannot_write(*args, **kwargs):
        raise OSError("certificate could not be written")

    monkeypatch.setattr("metadata.utils.secure_tempfile.tempfile.mkstemp", cannot_write)
    with pytest.raises(OSError, match="certificate could not be written"):
        get_ssl_connection(config)


def test_verify_full_without_ca_prevents_connection(cloudberry_config):
    config = CloudberryConnection.model_validate({**cloudberry_config.model_dump(), "sslMode": "verify-full"})
    with pytest.raises(ValueError, match="CA certificate is required"):
        get_ssl_connection(config)


@pytest.mark.parametrize("mode", ["verify-ca", "verify-full"])
@pytest.mark.parametrize("entrypoint", ["connection", "ssl_manager", "metadata"])
def test_rejected_tls_creates_no_files(cloudberry_config, monkeypatch, tmp_path, mode, entrypoint):
    config = CloudberryConnection.model_validate(
        {
            **cloudberry_config.model_dump(),
            "sslMode": mode,
            "sslConfig": {"sslCertificate": "certificate", "sslKey": "key"},
        }
    )
    created = []
    mkstemp = tempfile.mkstemp

    def record_temp_file(*args, **kwargs):
        result = mkstemp(*args, **{**kwargs, "dir": tmp_path})
        created.append(result[1])
        return result

    monkeypatch.setattr(tempfile, "mkstemp", record_temp_file)
    with pytest.raises(ValueError, match="CA certificate is required"):
        if entrypoint == "connection":
            get_ssl_connection(config)
        elif entrypoint == "ssl_manager":
            check_ssl_and_init(config)
        else:
            CloudberrySource.create(
                {
                    "type": "cloudberry",
                    "serviceName": "test",
                    "serviceConnection": {"config": config.model_dump()},
                    "sourceConfig": {"config": {"type": "DatabaseMetadata"}},
                },
                Mock(),
            )
    assert list(tmp_path.iterdir()) == []
    assert created == []


@pytest.mark.parametrize("mode", [None, "disable"])
def test_certificate_requires_enabled_tls(cloudberry_config, mode):
    config = CloudberryConnection.model_validate(
        {**cloudberry_config.model_dump(), "sslMode": mode, "sslConfig": {"caCertificate": "certificate"}}
    )
    with pytest.raises(ValueError, match="requires an enabled sslMode"):
        get_ssl_connection(config)


def test_connection_applies_tls_before_reaching_driver(cloudberry_config, monkeypatch):
    config = CloudberryConnection.model_validate(
        {**cloudberry_config.model_dump(), "sslMode": "verify-full", "sslConfig": {"caCertificate": "certificate"}}
    )
    captured = {}

    def connect(*args, **kwargs):
        captured.update(kwargs)
        assert Path(kwargs["sslrootcert"]).read_text() == "certificate"
        raise RuntimeError("driver reached")

    monkeypatch.setattr(psycopg2, "connect", connect)
    engine = get_ssl_connection(config)
    try:
        with pytest.raises(RuntimeError, match="driver reached"):
            engine.connect()
    finally:
        engine.dispose()
    assert captured["sslmode"] == "verify-full"
    assert not Path(captured["sslrootcert"]).exists()
    assert config.connectionArguments is None


@pytest.mark.parametrize(
    ("schema", "excluded"),
    [
        ("information_schema", True),
        ("gp_toolkit", True),
        ("pg_catalog", True),
        ("pg_toast", True),
        ("pg_aoseg", True),
        ("pg_bitmapindex", True),
        ("pg_temp_123", True),
        ("public", False),
        ("warehouse", False),
        ("gp_reporting", False),
    ],
)
def test_cloudberry_default_schema_filters(schema, excluded):
    config = CloudberryConnection.model_validate(
        {
            "username": "catalog",
            "authType": {"password": "test-password"},
            "hostPort": "localhost:5432",
            "database": "analytics",
        }
    )
    assert bool(filter_by_schema(config.schemaFilterPattern, schema)) is excluded


def test_cloudberry_config_resolves_to_postgresql_engine():
    connection = DatabaseConnection.model_validate(
        {
            "config": {
                "type": "Cloudberry",
                "username": "catalog",
                "authType": {"password": "p@ss:word"},
                "hostPort": "localhost:5432",
                "database": "analytics",
            }
        }
    ).config

    assert isinstance(connection, CloudberryConnection)
    owner = create_connection(connection)
    assert owner is not None
    with owner:
        url = owner.client.url
        assert (url.drivername, url.username, url.password, url.database) == (
            "postgresql+psycopg2",
            "catalog",
            "p@ss:word",
            "analytics",
        )


def test_cloudberry_tls_config_reaches_psycopg2():
    config = CloudberryConnection.model_validate(
        {
            "username": "catalog",
            "authType": {"password": "test-password"},
            "hostPort": "localhost:5432",
            "database": "analytics",
            "sslMode": "verify-full",
            "sslConfig": {"caCertificate": "test-ca"},
        }
    )
    ssl_manager = check_ssl_and_init(config)
    assert ssl_manager is not None
    try:
        ssl_manager.setup_ssl(config)
        assert config.connectionArguments.root["sslmode"] == "verify-full"
        assert config.connectionArguments.root["sslrootcert"] == ssl_manager.ca_file_path
    finally:
        ssl_manager.cleanup_temp_files()
