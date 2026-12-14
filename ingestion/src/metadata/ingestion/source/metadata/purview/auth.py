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
"""Microsoft Entra ID service principal sign-in for Purview, with a client secret or a certificate.

The connection reuses the service principal credential shapes of the Microsoft Fabric connection
schema, so the certificate checks match what those connectors report.
"""

import re
import threading
import traceback
from dataclasses import dataclass, field
from datetime import datetime, timezone
from enum import Enum
from time import sleep
from typing import Any, cast

import msal
from cryptography import x509
from cryptography.exceptions import UnsupportedAlgorithm
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import rsa
from cryptography.hazmat.primitives.asymmetric.types import PrivateKeyTypes

from metadata.utils.logger import ingestion_logger

logger = ingestion_logger()

CERTIFICATE_BLOCK = re.compile(r"-----BEGIN CERTIFICATE-----.+?-----END CERTIFICATE-----", re.DOTALL)
PRIVATE_KEY_BLOCK = re.compile(
    r"-----BEGIN (?P<label>(?:RSA |EC |ENCRYPTED )?PRIVATE KEY)-----.+?-----END (?P=label)-----",
    re.DOTALL,
)
LEGACY_ENCRYPTION_HEADER = "Proc-Type: 4,ENCRYPTED"


class CertificateProblem(str, Enum):
    """Why a service principal certificate cannot authenticate, one diagnosis each"""

    MALFORMED_CERTIFICATE = "MalformedCertificate"
    MISSING_PRIVATE_KEY = "MissingPrivateKey"
    MALFORMED_PRIVATE_KEY = "MalformedPrivateKey"
    PASSPHRASE_REQUIRED = "PassphraseRequired"
    WRONG_PASSPHRASE = "WrongPassphrase"
    UNSUPPORTED_KEY_TYPE = "UnsupportedKeyType"
    KEY_MISMATCH = "KeyMismatch"
    EXPIRED = "Expired"
    NOT_YET_VALID = "NotYetValid"


class CertificateError(ValueError):
    """A certificate credential that cannot authenticate, with the reason in ``problem``"""

    def __init__(self, problem: CertificateProblem, message: str) -> None:
        super().__init__(message)
        self.problem = problem


@dataclass(frozen=True)
class CertificateCredential:
    """A validated service principal certificate in the form MSAL signs client assertions with"""

    private_key: str = field(repr=False)
    thumbprint: str
    public_certificate: str = field(repr=False)

    def msal_credential(self) -> dict[str, str]:
        return {
            "private_key": self.private_key,
            "thumbprint": self.thumbprint,
            "public_certificate": self.public_certificate,
        }


# OAuth token errors that retrying cannot fix: the request, the grant or the credential is wrong
FINAL_TOKEN_ERRORS = frozenset(
    {
        "invalid_request",
        "invalid_client",
        "invalid_grant",
        "unauthorized_client",
        "unsupported_grant_type",
        "invalid_scope",
    }
)


class PurviewAuthenticator:
    """Acquires app-only tokens for a service principal through MSAL, retrying transient failures."""

    def __init__(
        self,
        tenant_id: str,
        client_id: str,
        client_secret: str | None = None,
        authority_uri: str = "https://login.microsoftonline.com/",
        certificate: CertificateCredential | None = None,
        max_attempts: int = 5,
        retry_wait: int = 5,
    ):
        if (client_secret is None) == (certificate is None):
            raise ValueError("Provide exactly one service principal credential: a client secret or a certificate")
        self.tenant_id = tenant_id
        self.client_id = client_id
        self.client_secret = client_secret
        self.certificate = certificate
        self.authority_uri = authority_uri
        self.max_attempts = max_attempts
        self.retry_wait = retry_wait
        self._msal_client: msal.ConfidentialClientApplication | None = None
        self._msal_client_lock = threading.Lock()

    @property
    def msal_client(self) -> msal.ConfidentialClientApplication:
        """Create the MSAL client once, across threads"""
        if self._msal_client is None:
            with self._msal_client_lock:
                if self._msal_client is None:
                    self._msal_client = msal.ConfidentialClientApplication(
                        client_id=self.client_id,
                        client_credential=self.certificate.msal_credential()
                        if self.certificate
                        else self.client_secret,
                        authority=f"{self.authority_uri}{self.tenant_id}",
                    )
        return self._msal_client

    def get_token(self, scopes: list[str]) -> tuple[str, int]:
        """Return an access token for the scopes and its lifetime in seconds"""
        response = self._token_from_cache(scopes) or self._new_token(scopes) or {}
        access_token = response.get("access_token")
        if not access_token:
            raise ValueError(f"Failed to acquire token: {response.get('error_description', 'Unknown error')}")
        return access_token, response.get("expires_in", 3600)

    def _new_token(self, scopes: list[str]) -> dict[str, Any]:
        """Ask Entra ID for a token, retrying a raised failure and an error MSAL returns that may pass.

        MSAL returns most failures, throttling and outages included, as a response with an ``error``;
        only the OAuth errors that say the request or the credential is wrong are final.
        """
        attempts_left = self.max_attempts
        while True:
            try:
                response = cast("dict[str, Any]", self.msal_client.acquire_token_for_client(scopes=scopes))
            except Exception as exc:
                logger.debug(traceback.format_exc())
                attempts_left -= 1
                if not attempts_left:
                    raise ValueError(f"Failed to acquire token: {exc}") from exc
                reason: Any = exc
            else:
                attempts_left -= 1
                error = (response or {}).get("error")
                if not error or error in FINAL_TOKEN_ERRORS or not attempts_left:
                    return response
                reason = response.get("error_description") or error
            logger.warning("Error acquiring a token, retrying in %s seconds: %s", self.retry_wait, reason)
            sleep(self.retry_wait)

    def _token_from_cache(self, scopes: list[str]) -> dict[str, Any] | None:
        try:
            return cast("dict[str, Any] | None", self.msal_client.acquire_token_silent(scopes=scopes, account=None))
        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.warning("Error reading the token cache, acquiring a new token: %s", exc)
            return None


def load_certificate_credential(certificate: str, private_key: str, passphrase: str | None) -> CertificateCredential:
    """Validate PEM content and build the MSAL certificate credential from it.

    The certificate may carry its issuing chain, and either field may hold one PEM file
    with both the key and the certificate. The leaf is the certificate the key belongs to.
    Errors name the problem and never repeat the key, the certificate or the passphrase.
    """
    certificates = _load_certificates(certificate)
    key = _load_private_key(private_key, passphrase)
    leaf = _leaf_certificate(certificates, key)
    _check_validity(leaf)
    chain = [leaf, *(cert for cert in certificates if cert is not leaf)]
    return CertificateCredential(
        private_key=key.private_bytes(
            serialization.Encoding.PEM,
            serialization.PrivateFormat.PKCS8,
            serialization.NoEncryption(),
        ).decode(),
        # Microsoft Entra ID matches the uploaded certificate by its SHA-1 thumbprint (x5t)
        thumbprint=leaf.fingerprint(hashes.SHA1()).hex(),
        public_certificate="".join(cert.public_bytes(serialization.Encoding.PEM).decode() for cert in chain),
    )


def _load_certificates(certificate: str) -> list[x509.Certificate]:
    blocks = CERTIFICATE_BLOCK.findall(certificate)
    if not blocks:
        raise CertificateError(
            CertificateProblem.MALFORMED_CERTIFICATE,
            "The certificate holds no PEM certificate block (BEGIN CERTIFICATE). "
            "Convert .pfx, .p12, .cer or .der files to PEM with openssl.",
        )
    try:
        return [x509.load_pem_x509_certificate(block.encode()) for block in blocks]
    except ValueError:
        raise CertificateError(
            CertificateProblem.MALFORMED_CERTIFICATE,
            "The certificate is not a valid PEM-encoded X.509 certificate.",
        ) from None


def _load_private_key(private_key: str, passphrase: str | None) -> rsa.RSAPrivateKey:
    match = PRIVATE_KEY_BLOCK.search(private_key)
    if match is None:
        raise CertificateError(
            CertificateProblem.MISSING_PRIVATE_KEY,
            "The private key holds no PEM private key block "
            "(BEGIN PRIVATE KEY, BEGIN ENCRYPTED PRIVATE KEY or BEGIN RSA PRIVATE KEY).",
        )
    block = match.group(0)
    encrypted = match.group("label") == "ENCRYPTED PRIVATE KEY" or LEGACY_ENCRYPTION_HEADER in block
    if encrypted and not passphrase:
        raise CertificateError(
            CertificateProblem.PASSPHRASE_REQUIRED, "The private key is encrypted. Enter its passphrase."
        )
    key = _deserialize_private_key(block, passphrase if encrypted else None)
    if not isinstance(key, rsa.RSAPrivateKey):
        raise CertificateError(
            CertificateProblem.UNSUPPORTED_KEY_TYPE,
            "The private key is not an RSA key. Microsoft Entra ID certificate credentials need an RSA key.",
        )
    return key


def _deserialize_private_key(block: str, passphrase: str | None) -> PrivateKeyTypes:
    try:
        return serialization.load_pem_private_key(block.encode(), password=passphrase.encode() if passphrase else None)
    except (ValueError, TypeError, UnsupportedAlgorithm):
        if passphrase:
            raise CertificateError(
                CertificateProblem.WRONG_PASSPHRASE,
                "The private key could not be decrypted: the passphrase is incorrect or the key is damaged.",
            ) from None
        raise CertificateError(
            CertificateProblem.MALFORMED_PRIVATE_KEY,
            "The private key is not a valid PEM-encoded private key.",
        ) from None


def _leaf_certificate(certificates: list[x509.Certificate], key: rsa.RSAPrivateKey) -> x509.Certificate:
    key_numbers = key.public_key().public_numbers()
    for certificate in certificates:
        public_key = certificate.public_key()
        if isinstance(public_key, rsa.RSAPublicKey) and public_key.public_numbers() == key_numbers:
            return certificate
    raise CertificateError(
        CertificateProblem.KEY_MISMATCH,
        "The private key does not belong to the certificate. Provide the key the certificate was issued for.",
    )


def _check_validity(certificate: x509.Certificate) -> None:
    now = datetime.now(timezone.utc)
    if now > certificate.not_valid_after_utc:
        raise CertificateError(
            CertificateProblem.EXPIRED,
            f"The certificate expired on {certificate.not_valid_after_utc:%Y-%m-%d %H:%M} UTC. "
            "Upload a renewed certificate to the application and update the connection.",
        )
    if now < certificate.not_valid_before_utc:
        raise CertificateError(
            CertificateProblem.NOT_YET_VALID,
            f"The certificate is not valid before {certificate.not_valid_before_utc:%Y-%m-%d %H:%M} UTC.",
        )
