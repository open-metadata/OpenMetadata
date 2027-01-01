#  Copyright 2026 Collate
#  Licensed under the Collate Community License, Version 1.0 (the "License");
#  you may not use this file except in compliance with the License.
#  You may obtain a copy of the License at
#  https://github.com/open-metadata/OpenMetadata/blob/main/ingestion/LICENSE
#  Unless required by applicable law or agreed to in writing, software
#  distributed under the License is distributed on an "AS IS" BASIS,
#  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
#  See the License for the specific language governing permissions and
#  limitations under the License.
"""Verify the Qlik Sense client TLS settings against a real websocket endpoint."""

import base64
import hashlib
import ssl
from datetime import datetime, timedelta, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from threading import Thread
from types import SimpleNamespace

import pytest
from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.x509.oid import NameOID

from metadata.generated.schema.entity.services.connections.dashboard.qlikSenseConnection import QlikSenseConnection
from metadata.ingestion.source.dashboard.qliksense.client import QlikSenseClient

# Fixed by RFC 6455 for the Sec-WebSocket-Accept header
WEBSOCKET_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
CLIENT_SUBJECT = ((("commonName", "openmetadata"),),)


def _self_signed(directory, common_name):
    key = ec.generate_private_key(ec.SECP256R1())
    name = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, common_name)])
    now = datetime.now(timezone.utc)
    cert = (
        x509.CertificateBuilder()
        .subject_name(name)
        .issuer_name(name)
        .public_key(key.public_key())
        .serial_number(x509.random_serial_number())
        .not_valid_before(now - timedelta(days=1))
        .not_valid_after(now + timedelta(days=1))
        .add_extension(x509.BasicConstraints(ca=True, path_length=None), critical=True)
        .sign(key, hashes.SHA256())
    )
    cert_path = directory / f"{common_name}.pem"
    key_path = directory / f"{common_name}.key"
    cert_path.write_bytes(cert.public_bytes(serialization.Encoding.PEM))
    key_path.write_bytes(
        key.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8, serialization.NoEncryption())
    )
    return cert_path, key_path


@pytest.fixture
def qlik_engine(tmp_path):
    """A server with a self-signed certificate that, like Qlik, asks the client for its certificate"""
    server_cert, server_key = _self_signed(tmp_path, "qlik-server")
    client_cert, client_key = _self_signed(tmp_path, "openmetadata")
    client_subjects = []

    class Handler(BaseHTTPRequestHandler):
        def do_GET(self):
            client_subjects.append(self.connection.getpeercert()["subject"])
            accept = hashlib.sha1((self.headers["Sec-WebSocket-Key"] + WEBSOCKET_GUID).encode()).digest()
            self.send_response(101)
            self.send_header("Upgrade", "websocket")
            self.send_header("Connection", "Upgrade")
            self.send_header("Sec-WebSocket-Accept", base64.b64encode(accept).decode())
            self.end_headers()

        def log_message(self, *_args):
            pass

    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.minimum_version = ssl.TLSVersion.TLSv1_2
    context.load_cert_chain(server_cert, server_key)
    context.load_verify_locations(client_cert)
    context.verify_mode = ssl.CERT_REQUIRED
    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    server.socket = context.wrap_socket(server.socket, server_side=True)
    worker = Thread(target=server.serve_forever, kwargs={"poll_interval": 0.01}, daemon=True)
    worker.start()
    try:
        yield SimpleNamespace(
            url=f"wss://127.0.0.1:{server.server_port}",
            server_cert=server_cert,
            client_cert=client_cert,
            client_key=client_key,
            client_subjects=client_subjects,
        )
    finally:
        server.shutdown()
        server.server_close()
        worker.join(timeout=5)
        assert not worker.is_alive()


@pytest.fixture(params=["file_paths", "values"])
def connect(request, qlik_engine, monkeypatch):
    """Open the websocket with the certificates given in each of the two forms the connection accepts"""
    # connect_websocket replaces this for the whole process
    monkeypatch.setattr(ssl, "match_hostname", None, raising=False)
    clients = []

    def _connect(root_cert, **options):
        certificates = {
            "file_paths": {
                "clientCertificate": str(qlik_engine.client_cert),
                "clientKeyCertificate": str(qlik_engine.client_key),
                "rootCertificate": str(root_cert),
            },
            "values": {
                "sslConfig": {
                    "caCertificate": root_cert.read_text(),
                    "sslCertificate": qlik_engine.client_cert.read_text(),
                    "sslKey": qlik_engine.client_key.read_text(),
                }
            },
        }
        config = QlikSenseConnection(hostPort=qlik_engine.url, certificates=certificates[request.param], **options)
        client = QlikSenseClient(config)
        clients.append(client)
        client.connect_websocket()

    yield _connect
    for client in clients:
        client.close_websocket()


@pytest.mark.parametrize("options", [{}, {"verifySSL": True}, {"verifySSL": None}], ids=["not_set", "true", "null"])
def test_untrusted_server_is_refused(qlik_engine, connect, options):
    with pytest.raises(ssl.SSLCertVerificationError):
        connect(root_cert=qlik_engine.client_cert, **options)

    assert qlik_engine.client_subjects == []


def test_trusted_server_is_accepted(qlik_engine, connect):
    connect(root_cert=qlik_engine.server_cert)

    assert qlik_engine.client_subjects == [CLIENT_SUBJECT]


@pytest.mark.parametrize("validate_host_name", [False, True])
def test_verify_ssl_false_accepts_untrusted_server_and_sends_client_certificate(
    qlik_engine, connect, validate_host_name
):
    connect(root_cert=qlik_engine.client_cert, verifySSL=False, validateHostName=validate_host_name)

    assert qlik_engine.client_subjects == [CLIENT_SUBJECT]
