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
TLS mapping of the IRIS connector: the three `sslConfig` fields become one section in a
per-process settings file, `ISC_SSLconfigurations` names that file, and `sslconfig` names the section. Offline: no
driver and no server are involved.
"""

import configparser
import gc
import logging
import os
import stat
import sys
from pathlib import Path
from types import ModuleType

import pytest

from metadata.generated.schema.entity.services.connections.database.irisConnection import (
    IrisConnection as IrisConnectionConfig,
)
from metadata.ingestion.source.database.iris import connection as iris_connection
from metadata.ingestion.source.database.iris.connection import (
    IrisConnection,
    drop_tls_settings_file,
    prepare_tls,
    with_timeout_hint,
)

ENV = "ISC_SSLconfigurations"
CA, CERT, KEY = "CA-PEM-SECRET", "CERT-PEM-SECRET", "KEY-PEM-SECRET"


def config(**ssl) -> IrisConnectionConfig:
    return IrisConnectionConfig(
        username="u",
        authType={"password": "p"},
        hostPort="h:1972",
        namespace="USER",
        **({"sslConfig": ssl} if ssl else {}),
    )


@pytest.fixture(autouse=True)
def clean(monkeypatch):
    monkeypatch.delenv(ENV, raising=False)
    drop_tls_settings_file()
    yield
    drop_tls_settings_file()


def sections(path: str) -> configparser.ConfigParser:
    parser = configparser.ConfigParser(interpolation=None)
    parser.optionxform = str  # IRIS keys are case-sensitive
    parser.read(path)
    return parser


def test_no_ssl_config_changes_nothing(monkeypatch):
    arguments, manager = prepare_tls(config())
    assert (arguments, manager) == ({}, None)
    assert ENV not in os.environ
    monkeypatch.setenv(ENV, "/user/file.ini")
    assert prepare_tls(config()) == ({}, None)
    assert os.environ[ENV] == "/user/file.ini"


def test_ca_only_verifies_chain_and_host():
    arguments, manager = prepare_tls(config(caCertificate=CA))
    name = arguments["sslconfig"]
    section = sections(os.environ[ENV])[name]
    assert dict(section) == {
        "TLSMinVersion": "16",
        "TLSMaxVersion": "32",
        "VerifyPeer": "2",
        "VerifyHost": "1",
        "CAFile": manager.ca_file_path,
    }
    assert Path(manager.ca_file_path).read_text(encoding="utf-8") == CA


def test_ca_certificate_and_key_add_the_client_files():
    arguments, manager = prepare_tls(config(caCertificate=CA, sslCertificate=CERT, sslKey=KEY))
    section = sections(os.environ[ENV])[arguments["sslconfig"]]
    assert section["VerifyPeer"] == "2" and section["CAFile"] == manager.ca_file_path
    assert (section["CertFile"], section["KeyFile"], section["KeyType"]) == (
        manager.cert_file_path,
        manager.key_file_path,
        "2",
    )


def test_certificate_and_key_without_ca_do_not_verify_the_server():
    arguments, manager = prepare_tls(config(sslCertificate=CERT, sslKey=KEY))
    section = sections(os.environ[ENV])[arguments["sslconfig"]]
    assert section["VerifyPeer"] == "0" and "CAFile" not in section and "VerifyHost" not in section
    assert section["CertFile"] == manager.cert_file_path


@pytest.mark.parametrize(
    "ssl, missing",
    [
        ({"caCertificate": CA, "sslCertificate": CERT}, "SSL Key is missing"),
        ({"caCertificate": CA, "sslKey": KEY}, "SSL Certificate is missing"),
    ],
)
def test_an_incomplete_pair_raises_before_connecting(ssl, missing):
    with pytest.raises(ValueError, match=missing):
        prepare_tls(config(**ssl))
    assert ENV not in os.environ


def test_two_connections_give_two_sections_in_one_file():
    first, _ = prepare_tls(config(caCertificate=CA))
    path = os.environ[ENV]
    second, _ = prepare_tls(config(caCertificate="OTHER-CA"))
    assert os.environ[ENV] == path
    assert first["sslconfig"] != second["sslconfig"]
    assert set(sections(path).sections()) == {first["sslconfig"], second["sslconfig"]}


def test_a_user_file_is_copied_first(monkeypatch, tmp_path):
    user = tmp_path / "user.ini"
    user.write_text("[mine]\nVerifyPeer=2\n")
    monkeypatch.setenv(ENV, str(user))
    arguments, _ = prepare_tls(config(caCertificate=CA))
    assert os.environ[ENV] != str(user)
    assert {"mine", arguments["sslconfig"]} <= set(sections(os.environ[ENV]).sections())
    # the second connection must not copy the connector's own file again
    prepare_tls(config(caCertificate=CA))
    assert len([s for s in sections(os.environ[ENV]).sections() if s == "mine"]) == 1
    assert user.read_text() == "[mine]\nVerifyPeer=2\n"


def test_files_are_user_only_gone_after_clean_up_and_secrets_not_logged(caplog):
    caplog.set_level(logging.DEBUG)
    _, manager = prepare_tls(config(caCertificate=CA, sslCertificate=CERT, sslKey=KEY))
    settings = os.environ[ENV]
    files = [manager.ca_file_path, manager.cert_file_path, manager.key_file_path, settings]
    for path in files:
        assert stat.S_IMODE(Path(path).stat().st_mode) == 0o600
    manager.cleanup_temp_files()
    drop_tls_settings_file()
    assert not any(Path(path).exists() for path in files)
    assert not any(secret in caplog.text for secret in (CA, CERT, KEY))


@pytest.mark.parametrize("has_tls, hinted", [(False, True), (True, False)])
def test_the_timeout_hint_only_without_ssl_config(has_tls, hinted):
    def step():
        raise RuntimeError("<COMMUNICATION LINK ERROR> Error message: Communication timed out")

    with pytest.raises(RuntimeError) as raised:
        with_timeout_hint(step, has_tls)()
    assert ("fill in the SSL settings" in str(raised.value)) is hinted
    assert "Communication timed out" in str(raised.value)


def test_other_errors_are_not_changed():
    def step():
        raise RuntimeError("password expired")

    with pytest.raises(RuntimeError, match=r"^password expired$"):
        with_timeout_hint(step, False)()


# --- the PEM files follow the engine's lifetime ---


class _Engine:
    """Stands in for the SQLAlchemy engine: a plain object that supports weak references."""

    def dispose(self):
        """Nothing to release."""


@pytest.fixture
def client_factory(monkeypatch):
    """`_get_client` without the driver or a server; the managers it builds are recorded."""
    managers = []
    real_prepare = iris_connection.prepare_tls

    def prepare(connection):
        arguments, manager = real_prepare(connection)
        managers.append(manager)
        return arguments, manager

    monkeypatch.setitem(sys.modules, "sqlalchemy_intersystems_iris", ModuleType("sqlalchemy_intersystems_iris"))
    monkeypatch.setattr(iris_connection, "prepare_tls", prepare)
    monkeypatch.setattr(iris_connection, "create_generic_db_connection", lambda **_: _Engine())
    monkeypatch.setattr(iris_connection.event, "listen", lambda *_, **__: None)
    return managers


def _pem_files(manager):
    return [Path(manager.ca_file_path), Path(manager.cert_file_path), Path(manager.key_file_path)]


def test_the_pem_files_are_removed_when_the_engine_is_collected(client_factory):
    """The framework drops the connection owner and keeps the engine; nothing calls `close()`."""
    engine = IrisConnection(config(caCertificate=CA, sslCertificate=CERT, sslKey=KEY))._get_client()
    files = _pem_files(client_factory[0])
    assert all(path.exists() for path in files)
    del engine
    gc.collect()
    assert not any(path.exists() for path in files)


def test_a_disposed_engine_keeps_its_files_and_a_later_close_is_harmless(client_factory):
    """A disposed engine may open new connections, which read the files again."""
    owner = IrisConnection(config(caCertificate=CA, sslCertificate=CERT, sslKey=KEY))
    engine = owner._get_client()
    files = _pem_files(client_factory[0])
    engine.dispose()
    assert all(path.exists() for path in files)
    owner.close()
    assert not any(path.exists() for path in files)
    del engine
    gc.collect()  # the finalizer runs on files that are already gone
