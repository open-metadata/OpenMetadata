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
TLS on the cell's IRIS, for the `iris_tls` fixture (contracts/test-interface.md).

Each session generates its own certificates (valid one day unless `valid_days` says otherwise):
- a CA;
- a server certificate for the cell's host;
- a client certificate;
- a second CA that signed nothing on the server.

The administrator works in %SYS through the driver's Native API, so no Docker access is needed. It:
- writes the server files into the instance;
- turns TLS on, on the default superserver. The fixture uses **optional** TLS, so every other test
  keeps connecting without TLS. `start(level=SSL_REQUIRED)` makes TLS required instead (the
  demo's), and `tls_required()` does it for one block.

While TLS is required, the server refuses connections without TLS, so the administrator connects over
TLS too: with this session's CA, through a settings file of its own (the driver reads
`ISC_SSLconfigurations` on each connect, and the variable is set only for that connect). The variable
belongs to the whole process: the previous value comes back after each connect, so code that sets it
in the same thread (the connector, the demo) is not affected, but a connect in another thread
while the administrator connects would read the administrator's file.

`stop()` puts back the superserver's previous TLS settings and deletes the SSL configuration and the
files. `start()` first removes what a killed session may have left, connecting over TLS without
checking the server if a connection without TLS is refused (that session's CA is gone). If `start()`
fails before it records the previous settings, `stop()` does nothing, and the next session fixes what
a killed session left.

The fixture is session-scoped, and pytest-xdist gives each worker its own session. Under xdist, run with
`--dist loadgroup`: the root integration conftest puts every test in `tests/integration/iris/` in
`xdist_group("iris_suite")`, so they all run on one worker and only one `start()` runs.
"""

import datetime
import ipaddress
import os
import shutil
import tempfile
from collections.abc import Iterator
from contextlib import contextmanager
from dataclasses import dataclass
from pathlib import Path

import iris
from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import rsa
from cryptography.x509.oid import NameOID

CONFIG_NAME = "OMDTestTLS"
DIRECTORY_NAME = "omd-test-tls"
# Security.Servers.SSLSupportLevel: 0 off, 1 optional, 2 required.
SSL_OFF = 0
SSL_OPTIONAL = 1
SSL_REQUIRED = 2
LEVELS = (SSL_OPTIONAL, SSL_REQUIRED)
# Security.SSLConfigs.VerifyPeer for a server: 0 none, 1 request, 3 require a client certificate.
VERIFY_NONE = 0
VERIFY_REQUIRE_CLIENT = 3

# The administrator's own client settings, used while TLS is required.
SETTINGS_VARIABLE = "ISC_SSLconfigurations"
ADMIN_SECTION = "omd_tls_admin"
_VERIFIED = "verified"  # TLS, the server checked against this session's CA
_UNVERIFIED = "unverified"  # TLS, no check: only to recover from a killed session or a foreign setting


@dataclass(frozen=True)
class KeyPair:
    certificate: str
    key: str = ""


def _name(common_name: str) -> x509.Name:
    return x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, common_name)])


def _san(host: str) -> x509.GeneralName:
    try:
        return x509.IPAddress(ipaddress.ip_address(host))
    except ValueError:
        return x509.DNSName(host)


def _issue(common_name: str, days: int, issuer: tuple | None = None, hosts: tuple[str, ...] = ()) -> tuple:
    """A certificate and its key: a self-signed CA without `issuer`, else a leaf signed by it."""
    key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    now = datetime.datetime.now(datetime.timezone.utc)
    issuer_certificate, issuer_key = issuer or (None, key)
    builder = (
        x509.CertificateBuilder()
        .subject_name(_name(common_name))
        .issuer_name(issuer_certificate.subject if issuer_certificate else _name(common_name))
        .public_key(key.public_key())
        .serial_number(x509.random_serial_number())
        .not_valid_before(now - datetime.timedelta(hours=1))
        .not_valid_after(now + datetime.timedelta(days=days))
        .add_extension(x509.BasicConstraints(ca=issuer is None, path_length=None), critical=True)
        .add_extension(x509.SubjectKeyIdentifier.from_public_key(key.public_key()), critical=False)
        .add_extension(x509.AuthorityKeyIdentifier.from_issuer_public_key(issuer_key.public_key()), critical=False)
    )
    if hosts:
        builder = builder.add_extension(
            x509.SubjectAlternativeName([_san(host) for host in dict.fromkeys(hosts)]), critical=False
        )
    return builder.sign(issuer_key, hashes.SHA256()), key


def _pem(certificate, key=None) -> KeyPair:
    key_pem = ""
    if key is not None:
        key_pem = key.private_bytes(
            serialization.Encoding.PEM, serialization.PrivateFormat.TraditionalOpenSSL, serialization.NoEncryption()
        ).decode()
    return KeyPair(certificate.public_bytes(serialization.Encoding.PEM).decode(), key_pem)


class IrisTls:
    """TLS on the cell's default superserver, with this session's certificates.

    Optional by default; `start(level=SSL_REQUIRED)` makes it required. Tests use `ca`, `other_ca` and
    `client` (PEM text), and the three context managers to switch the server for one block.
    """

    def __init__(self, host: str, port: int, admin_user: str, admin_password: str, valid_days: int = 1):
        if valid_days < 1:
            raise ValueError(f"iris_tls: valid_days must be at least 1, not {valid_days}")
        self.host = host
        ca = _issue("omd-test-ca", valid_days)
        self.ca = _pem(*ca)
        self.other_ca = _pem(*_issue("omd-test-other-ca", valid_days))
        self.client = _pem(*_issue("omd-test-client", valid_days, ca))
        self._server = _pem(*_issue("omd-test-server", valid_days, ca, (host, "localhost", "127.0.0.1")))
        self._wrong_host = _pem(*_issue("omd-test-wrong-host", valid_days, ca, ("wronghost.invalid",)))
        self._login = (host, port, "%SYS", admin_user, admin_password)
        self._connection = None
        self._native = None
        self._files: dict[str, str] = {}
        self._previous: tuple[str, int] | None = None
        self._level = SSL_OPTIONAL
        self._mode: str | None = None  # how the administrator connects: None (no TLS), _VERIFIED or _UNVERIFIED
        self._local: Path | None = None  # local directory for the administrator's client settings

    # --- administrator connections

    def _open(self, mode: str | None):
        """A new administrator connection to %SYS, without TLS (`mode` None) or over TLS."""
        if mode is None:
            return iris.connect(*self._login, sharedmemory=False)
        previous = os.environ.get(SETTINGS_VARIABLE)
        os.environ[SETTINGS_VARIABLE] = self._admin_settings(verify=mode == _VERIFIED)
        try:
            return iris.connect(*self._login, sharedmemory=False, sslconfig=ADMIN_SECTION)
        finally:
            if previous is None:
                os.environ.pop(SETTINGS_VARIABLE, None)
            else:
                os.environ[SETTINGS_VARIABLE] = previous

    def _admin_settings(self, verify: bool) -> str:
        """Write the administrator's client settings file and return its path."""
        if self._local is None:
            self._local = Path(tempfile.mkdtemp(prefix="omd-tls-admin-"))
        ca, certificate, key = (self._local / name for name in ("ca.pem", "client.pem", "client.key"))
        ca.write_text(self.ca.certificate, encoding="utf-8")
        certificate.write_text(self.client.certificate, encoding="utf-8")
        key.write_text(self.client.key, encoding="utf-8")
        # The client certificate is always offered, so the administrator still connects inside
        # client_certificate_required(). No hostname check: certificate_for_another_host() must not lock it out.
        keys: dict[str, object] = {"TLSMinVersion": 16, "TLSMaxVersion": 32, "VerifyPeer": 2 if verify else 0}
        if verify:
            keys["CAFile"] = ca
        keys |= {"CertFile": certificate, "KeyFile": key, "KeyType": 2}
        settings = self._local / "admin.ini"
        settings.write_text(
            f"[{ADMIN_SECTION}]\n" + "".join(f"{name}={value}\n" for name, value in keys.items()), encoding="utf-8"
        )
        return str(settings)

    @contextmanager
    def _admin(self, connection=None) -> Iterator[None]:
        """An administrator connection to %SYS for one operation: `connection`, or a new one.

        A connection kept open across a change of the superserver's TLS settings stopped answering
        (timeout at teardown), so none is kept between operations.
        """
        self._connection = connection if connection is not None else self._open(self._mode)
        self._native = iris.createIRIS(self._connection)
        try:
            yield
        finally:
            self._connection.close()
            self._connection = self._native = None

    def _first_connection(self):
        """For `start()`: without TLS, else over TLS without checking the server.

        A killed session may have left TLS required, and its CA is gone with it.
        """
        try:
            return self._open(None)
        except Exception as plain_error:  # pylint: disable=broad-except
            try:
                return self._open(_UNVERIFIED)
            except Exception:  # pylint: disable=broad-except
                raise plain_error from None

    @staticmethod
    def _mode_for(level: int) -> str | None:
        return _VERIFIED if level == SSL_REQUIRED else None

    @property
    def _directory(self) -> str:
        manager = self._native.classMethodString("%File", "ManagerDirectory")
        return self._native.classMethodString("%File", "SubDirectoryName", manager, DIRECTORY_NAME)

    # --- lifecycle

    def start(self, level: int = SSL_OPTIONAL) -> None:
        """Turn TLS on: optional (the fixture's default) or required (`SSL_REQUIRED`)."""
        if level not in LEVELS:
            raise ValueError(f"iris_tls: level must be SSL_OPTIONAL (1) or SSL_REQUIRED (2), not {level}")
        with self._admin(self._first_connection()):
            server_id, ssl_config, previous_level = self._default_server()
            if ssl_config == CONFIG_NAME:
                # A killed session left the server on our configuration: back to the image default, no TLS.
                ssl_config, previous_level = "", SSL_OFF
                self._set_server(server_id, ssl_config, previous_level)
        self._previous = (ssl_config, previous_level)
        self._mode = None if previous_level < SSL_REQUIRED else _UNVERIFIED
        with self._admin():
            self._create_configuration()
            self._set_server(server_id, CONFIG_NAME, level)
        self._level = level
        self._mode = self._mode_for(level)

    def _create_configuration(self) -> None:
        self._remove_configuration()
        self._native.classMethodValue("%File", "CreateDirectoryChain", self._directory)
        files = self._files
        for name, pem in (
            ("ca.pem", self.ca.certificate),
            ("server.pem", self._server.certificate),
            ("server.key", self._server.key),
            ("wrong-host.pem", self._wrong_host.certificate),
            ("wrong-host.key", self._wrong_host.key),
        ):
            files[name] = self._write(name, pem)
        config = self._native.classMethodObject("Security.SSLConfigs", "%New")
        for prop, value in (
            ("Name", CONFIG_NAME),
            ("Description", "Integration tests (iris_tls); removed at session end"),
            ("Type", 1),
            ("Enabled", 1),
            ("VerifyPeer", VERIFY_NONE),
            ("CAFile", files["ca.pem"]),
            ("CertificateFile", files["server.pem"]),
            ("PrivateKeyFile", files["server.key"]),
        ):
            config.set(prop, value)
        self._check(config.invoke("%Save"), "create the SSL configuration")

    def stop(self) -> None:
        """Undo what `start()` did.

        If `start()` failed before it recorded the previous settings, this session changed nothing on the
        server, so there is nothing to undo there. A server that a killed session left on `OMDTestTLS`
        stays that way, and the next session's `start()` fixes it. Deleting the configuration here would
        leave the server pointing at a configuration that no longer exists. The local directory is removed
        in every case: `start()` may have written it while trying to connect over TLS.
        """
        try:
            if self._previous is None:
                return
            with self._admin():
                server_id, ssl_config, _ = self._default_server()
                if ssl_config == CONFIG_NAME:
                    self._set_server(server_id, *self._previous)
                    self._mode = None if self._previous[1] < SSL_REQUIRED else _UNVERIFIED
            with self._admin():
                self._remove_configuration()
        finally:
            if self._local is not None:
                shutil.rmtree(self._local, ignore_errors=True)
                self._local = None

    # --- switches for one test

    @contextmanager
    def tls_required(self) -> Iterator[None]:
        """The server refuses connections without TLS (`SSLSupportLevel` 2)."""
        self._set_level(SSL_REQUIRED)
        try:
            yield
        finally:
            self._set_level(self._level)

    @contextmanager
    def client_certificate_required(self) -> Iterator[None]:
        """The server asks for a client certificate signed by `ca` (mutual TLS)."""
        self._modify_configuration(VerifyPeer=VERIFY_REQUIRE_CLIENT)
        try:
            yield
        finally:
            self._modify_configuration(VerifyPeer=VERIFY_NONE)

    @contextmanager
    def certificate_for_another_host(self) -> Iterator[None]:
        """The server presents a certificate signed by `ca`, but for `wronghost.invalid`."""
        self._modify_configuration(
            CertificateFile=self._files["wrong-host.pem"], PrivateKeyFile=self._files["wrong-host.key"]
        )
        try:
            yield
        finally:
            self._modify_configuration(
                CertificateFile=self._files["server.pem"], PrivateKeyFile=self._files["server.key"]
            )

    # --- helpers

    def _check(self, status, what: str) -> None:
        if str(status) != "1":
            text = self._native.classMethodString("%SYSTEM.Status", "GetErrorText", status)
            raise RuntimeError(f"iris_tls: could not {what}: {text}")

    def _default_server(self) -> tuple[str, str, int]:
        cursor = self._connection.cursor()
        cursor.execute("SELECT ID, SSLConfig, SSLSupportLevel, SystemDefault FROM Security.Servers")
        # SystemDefault arrives in display format over xDBC ('Yes'), not as 1.
        rows = [row for row in cursor.fetchall() if str(row[3]) in ("Yes", "1", "True")]
        if len(rows) != 1:
            raise RuntimeError(f"iris_tls: expected one default superserver in Security.Servers, found {len(rows)}")
        server_id, ssl_config, level, _ = rows[0]
        return str(server_id), ssl_config or "", int(level or 0)

    def _set_server(self, server_id: str, ssl_config: str, level: int) -> None:
        server = self._native.classMethodObject("Security.Servers", "%OpenId", server_id)
        server.set("SSLConfig", ssl_config)
        server.set("SSLSupportLevel", level)
        self._check(server.invoke("%Save"), f"set TLS on the superserver {server_id}")

    def _set_level(self, level: int) -> None:
        with self._admin():
            server_id, _, _ = self._default_server()
            self._set_server(server_id, CONFIG_NAME, level)
        self._mode = self._mode_for(level)

    def _modify_configuration(self, **values) -> None:
        with self._admin():
            config = self._native.classMethodObject("Security.SSLConfigs", "%OpenId", CONFIG_NAME)
            for prop, value in values.items():
                config.set(prop, value)
            self._check(config.invoke("%Save"), "change the SSL configuration")

    def _write(self, name: str, content: str) -> str:
        path = self._native.classMethodString("%File", "NormalizeFilename", name, self._directory)
        stream = self._native.classMethodObject("%Stream.FileCharacter", "%New")
        self._check(stream.invoke("LinkToFile", path), f"open {path}")
        self._check(stream.invoke("Write", content), f"write {path}")
        self._check(stream.invoke("%Save"), f"save {path}")
        return path

    def _remove_configuration(self) -> None:
        if self._native.classMethodBoolean("Security.SSLConfigs", "Exists", CONFIG_NAME):
            self._check(
                self._native.classMethodValue("Security.SSLConfigs", "Delete", CONFIG_NAME),
                "delete the SSL configuration",
            )
        self._native.classMethodValue("%File", "RemoveDirectoryTree", self._directory)
