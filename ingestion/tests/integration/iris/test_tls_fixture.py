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
Tests of the `iris_tls` fixture itself, through the driver alone, with no connector code.

The driver takes TLS settings from a settings file named by `ISC_SSLconfigurations` and a
configuration name (`sslconfig`). Each test writes its own settings file. Together, the cases show
that the server really speaks TLS with this session's CA: a connection succeeds with the right CA
and fails with another, while a connection without TLS still works. With TLS required, a connection
without TLS fails, and the fixture's own switches still work, because its administrator connects over
TLS.
"""

import datetime

import iris
import pytest

SETTINGS_VARIABLE = "ISC_SSLconfigurations"
NAME = "omd_fixture_test"


def _connect(cell, tmp_path, monkeypatch, *, ca=None, client=None, verify_host=False, tls=True):
    """Open and close a driver connection as the cell's login; raises on failure."""
    kwargs = {}
    if tls:
        keys = {"TLSMinVersion": 16, "TLSMaxVersion": 32, "VerifyPeer": 2 if ca else 0}
        if ca:
            (tmp_path / "ca.pem").write_text(ca.certificate)
            keys["CAFile"] = tmp_path / "ca.pem"
        if verify_host:
            keys["VerifyHost"] = 1
        if client:
            (tmp_path / "client.pem").write_text(client.certificate)
            (tmp_path / "client.key").write_text(client.key)
            keys |= {"CertFile": tmp_path / "client.pem", "KeyFile": tmp_path / "client.key", "KeyType": 2}
        settings = tmp_path / "tls.ini"
        settings.write_text(f"[{NAME}]\n" + "".join(f"{key}={value}\n" for key, value in keys.items()))
        monkeypatch.setenv(SETTINGS_VARIABLE, str(settings))
        kwargs["sslconfig"] = NAME
    connection = iris.connect(
        cell.host, cell.port, cell.namespace, cell.username, cell.password, sharedmemory=False, **kwargs
    )
    try:
        cursor = connection.cursor()
        cursor.execute("SELECT 1")
        assert cursor.fetchone()[0] == 1
    finally:
        connection.close()


@pytest.mark.iris
def test_connection_without_tls_still_works(iris_tls, iris_cell, tmp_path, monkeypatch):
    _connect(iris_cell, tmp_path, monkeypatch, tls=False)


@pytest.mark.iris
def test_tls_with_the_session_ca(iris_tls, iris_cell, tmp_path, monkeypatch):
    _connect(iris_cell, tmp_path, monkeypatch, ca=iris_tls.ca, verify_host=True)


@pytest.mark.iris
def test_tls_with_another_ca_fails(iris_tls, iris_cell, tmp_path, monkeypatch):
    with pytest.raises(Exception, match="certificate verify failed"):
        _connect(iris_cell, tmp_path, monkeypatch, ca=iris_tls.other_ca)


@pytest.mark.iris
def test_certificate_for_another_host(iris_tls, iris_cell, tmp_path, monkeypatch):
    with iris_tls.certificate_for_another_host():
        _connect(iris_cell, tmp_path, monkeypatch, ca=iris_tls.ca)  # the chain alone is valid
        with pytest.raises(Exception, match="X509_check_host"):
            _connect(iris_cell, tmp_path, monkeypatch, ca=iris_tls.ca, verify_host=True)
    _connect(iris_cell, tmp_path, monkeypatch, ca=iris_tls.ca, verify_host=True)


@pytest.mark.iris
def test_client_certificate_required(iris_tls, iris_cell, tmp_path, monkeypatch):
    with iris_tls.client_certificate_required():
        with pytest.raises(Exception, match="certificate required"):
            _connect(iris_cell, tmp_path, monkeypatch, ca=iris_tls.ca)
        _connect(iris_cell, tmp_path, monkeypatch, ca=iris_tls.ca, client=iris_tls.client)
    _connect(iris_cell, tmp_path, monkeypatch, ca=iris_tls.ca)


@pytest.mark.iris
def test_tls_required(iris_tls, iris_cell, tmp_path, monkeypatch):
    with iris_tls.tls_required():
        with pytest.raises(Exception, match="COMMUNICATION LINK ERROR"):
            _connect(iris_cell, tmp_path, monkeypatch, tls=False)
        _connect(iris_cell, tmp_path, monkeypatch, ca=iris_tls.ca, verify_host=True)
        # The switches below connect as the administrator, over TLS, to change and restore the server.
        with iris_tls.client_certificate_required():
            _connect(iris_cell, tmp_path, monkeypatch, ca=iris_tls.ca, client=iris_tls.client)
        with iris_tls.certificate_for_another_host():
            _connect(iris_cell, tmp_path, monkeypatch, ca=iris_tls.ca)
        _connect(iris_cell, tmp_path, monkeypatch, ca=iris_tls.ca, verify_host=True)
    _connect(iris_cell, tmp_path, monkeypatch, tls=False)


# The tests below need no IRIS. They keep the marker because the matrix and `make test-cell` select
# `-m iris`: without it, they would not run at all.


@pytest.mark.iris
def test_start_takes_optional_or_required_only():
    from tests.integration.iris.tls import IrisTls

    tls = IrisTls("127.0.0.1", 1972, "unused", "unused")
    for level in (0, 3):
        with pytest.raises(ValueError, match="level must be"):
            tls.start(level=level)  # checked before any connection


@pytest.mark.iris
def test_certificate_validity():
    from cryptography import x509
    from tests.integration.iris.tls import IrisTls

    for days in (1, 30):
        tls = IrisTls("127.0.0.1", 1972, "unused", "unused", valid_days=days)
        for pem in (tls.ca, tls.client):
            certificate = x509.load_pem_x509_certificate(pem.certificate.encode())
            validity = certificate.not_valid_after_utc - certificate.not_valid_before_utc
            assert validity == datetime.timedelta(days=days, hours=1)
    with pytest.raises(ValueError, match="valid_days"):
        IrisTls("127.0.0.1", 1972, "unused", "unused", valid_days=0)


@pytest.mark.iris
def test_failed_start_leaves_no_local_files():
    from tests.integration.iris.tls import IrisTls

    tls = IrisTls("127.0.0.1", 1, "unused", "unused")  # nothing listens on port 1
    with pytest.raises(RuntimeError, match="COMMUNICATION LINK ERROR"):  # the driver's error for a closed port
        tls.start()
    local = tls._local  # pylint: disable=protected-access
    assert local is not None and local.exists()  # written for the attempt over TLS
    tls.stop()
    assert not local.exists()
