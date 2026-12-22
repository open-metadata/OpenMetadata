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
"""Service principal sign-in for Purview: certificate loading and token acquisition."""

from datetime import datetime, timedelta, timezone
from unittest.mock import MagicMock, patch

import pytest
from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec, rsa
from cryptography.x509.oid import NameOID

from metadata.ingestion.source.metadata.purview.auth import (
    CertificateError,
    CertificateProblem,
    PurviewAuthenticator,
    load_certificate_credential,
)

PASSPHRASE = "correct horse battery staple"
NOW = datetime.now(timezone.utc)


def _rsa_key() -> rsa.RSAPrivateKey:
    return rsa.generate_private_key(public_exponent=65537, key_size=2048)


def _certificate(
    key,
    common_name: str = "omd-purview-test",
    issuer_key=None,
    issuer_name: str | None = None,
    not_before: datetime = NOW - timedelta(days=1),
    not_after: datetime = NOW + timedelta(days=90),
) -> x509.Certificate:
    return (
        x509.CertificateBuilder()
        .subject_name(x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, common_name)]))
        .issuer_name(x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, issuer_name or common_name)]))
        .public_key(key.public_key())
        .serial_number(x509.random_serial_number())
        .not_valid_before(not_before)
        .not_valid_after(not_after)
        .sign(issuer_key or key, hashes.SHA256())
    )


def _cert_pem(certificate: x509.Certificate) -> str:
    return certificate.public_bytes(serialization.Encoding.PEM).decode()


def _key_pem(
    key,
    key_format: serialization.PrivateFormat = serialization.PrivateFormat.PKCS8,
    passphrase: str | None = None,
) -> str:
    encryption = (
        serialization.BestAvailableEncryption(passphrase.encode()) if passphrase else serialization.NoEncryption()
    )
    return key.private_bytes(serialization.Encoding.PEM, key_format, encryption).decode()


KEY = _rsa_key()
CERT = _certificate(KEY)
CERT_PEM = _cert_pem(CERT)
KEY_PEM = _key_pem(KEY)
ENCRYPTED_KEY_PEM = _key_pem(KEY, passphrase=PASSPHRASE)


def _public_numbers(private_key_pem: str):
    return serialization.load_pem_private_key(private_key_pem.encode(), password=None).public_key().public_numbers()


class TestLoadCertificateCredential:
    """
    A valid certificate and key become the MSAL certificate credential
    """

    def test_pkcs8_key_builds_credential_with_leaf_thumbprint(self):
        credential = load_certificate_credential(CERT_PEM, KEY_PEM, None)

        assert credential.thumbprint == CERT.fingerprint(hashes.SHA1()).hex()
        assert CERT_PEM.strip() in credential.public_certificate
        assert _public_numbers(credential.private_key) == KEY.public_key().public_numbers()

    def test_pkcs1_key_is_accepted(self):
        pkcs1_pem = _key_pem(KEY, serialization.PrivateFormat.TraditionalOpenSSL)

        credential = load_certificate_credential(CERT_PEM, pkcs1_pem, None)

        assert credential.thumbprint == CERT.fingerprint(hashes.SHA1()).hex()

    def test_encrypted_key_is_decrypted_with_its_passphrase(self):
        credential = load_certificate_credential(CERT_PEM, ENCRYPTED_KEY_PEM, PASSPHRASE)

        # MSAL receives a key it can load without the passphrase
        assert _public_numbers(credential.private_key) == KEY.public_key().public_numbers()

    def test_passphrase_for_an_unencrypted_key_is_ignored(self):
        credential = load_certificate_credential(CERT_PEM, KEY_PEM, PASSPHRASE)

        assert credential.thumbprint == CERT.fingerprint(hashes.SHA1()).hex()

    def test_one_combined_pem_works_in_both_fields(self):
        combined = KEY_PEM + CERT_PEM

        credential = load_certificate_credential(combined, combined, None)

        assert credential.thumbprint == CERT.fingerprint(hashes.SHA1()).hex()

    def test_leaf_is_found_by_its_key_when_the_chain_comes_first(self):
        ca_key = _rsa_key()
        ca_cert = _certificate(ca_key, common_name="omd-test-ca")
        leaf = _certificate(KEY, issuer_key=ca_key, issuer_name="omd-test-ca")

        credential = load_certificate_credential(_cert_pem(ca_cert) + _cert_pem(leaf), KEY_PEM, None)

        assert credential.thumbprint == leaf.fingerprint(hashes.SHA1()).hex()
        assert _cert_pem(ca_cert).strip() in credential.public_certificate

    def test_msal_credential_carries_key_thumbprint_and_certificate(self):
        credential = load_certificate_credential(CERT_PEM, KEY_PEM, None)

        assert credential.msal_credential() == {
            "private_key": credential.private_key,
            "thumbprint": credential.thumbprint,
            "public_certificate": credential.public_certificate,
        }

    def test_repr_hides_the_private_key(self):
        credential = load_certificate_credential(CERT_PEM, KEY_PEM, None)

        assert "PRIVATE KEY" not in repr(credential)


OTHER_KEY = _rsa_key()
EC_KEY = ec.generate_private_key(ec.SECP256R1())

INVALID_INPUTS = {
    "malformed certificate": ("not a certificate", KEY_PEM, None, CertificateProblem.MALFORMED_CERTIFICATE),
    "key in certificate field": (KEY_PEM, KEY_PEM, None, CertificateProblem.MALFORMED_CERTIFICATE),
    "no key block": (CERT_PEM, CERT_PEM, None, CertificateProblem.MISSING_PRIVATE_KEY),
    "corrupt key block": (
        CERT_PEM,
        "-----BEGIN PRIVATE KEY-----\nbm90IGEga2V5\n-----END PRIVATE KEY-----\n",
        None,
        CertificateProblem.MALFORMED_PRIVATE_KEY,
    ),
    "encrypted key without passphrase": (CERT_PEM, ENCRYPTED_KEY_PEM, None, CertificateProblem.PASSPHRASE_REQUIRED),
    "wrong passphrase": (CERT_PEM, ENCRYPTED_KEY_PEM, "wrong passphrase", CertificateProblem.WRONG_PASSPHRASE),
    "key of another certificate": (CERT_PEM, _key_pem(OTHER_KEY), None, CertificateProblem.KEY_MISMATCH),
    "non RSA key": (_cert_pem(_certificate(EC_KEY)), _key_pem(EC_KEY), None, CertificateProblem.UNSUPPORTED_KEY_TYPE),
    "expired": (
        _cert_pem(_certificate(KEY, not_before=NOW - timedelta(days=90), not_after=NOW - timedelta(days=1))),
        KEY_PEM,
        None,
        CertificateProblem.EXPIRED,
    ),
    "not yet valid": (
        _cert_pem(_certificate(KEY, not_before=NOW + timedelta(days=1), not_after=NOW + timedelta(days=90))),
        KEY_PEM,
        None,
        CertificateProblem.NOT_YET_VALID,
    ),
}


class TestCertificateProblems:
    """
    Each unusable certificate or key fails with its own problem and no secret material
    """

    @pytest.mark.parametrize(
        ("certificate", "private_key", "passphrase", "problem"),
        INVALID_INPUTS.values(),
        ids=INVALID_INPUTS.keys(),
    )
    def test_invalid_input_is_rejected_with_its_problem(self, certificate, private_key, passphrase, problem):
        with pytest.raises(CertificateError) as exc_info:
            load_certificate_credential(certificate, private_key, passphrase)

        assert exc_info.value.problem == problem

    @pytest.mark.parametrize(
        ("certificate", "private_key", "passphrase", "problem"),
        INVALID_INPUTS.values(),
        ids=INVALID_INPUTS.keys(),
    )
    def test_error_message_never_echoes_secret_material(self, certificate, private_key, passphrase, problem):
        with pytest.raises(CertificateError) as exc_info:
            load_certificate_credential(certificate, private_key, passphrase)

        message = str(exc_info.value)
        assert "-----BEGIN" not in message
        assert PASSPHRASE not in message
        assert "wrong passphrase" not in message

    def test_expired_certificate_message_names_its_expiry(self):
        expired_on = NOW - timedelta(days=1)
        expired = _cert_pem(_certificate(KEY, not_before=NOW - timedelta(days=90), not_after=expired_on))

        with pytest.raises(CertificateError) as exc_info:
            load_certificate_credential(expired, KEY_PEM, None)

        assert expired_on.date().isoformat() in str(exc_info.value)


MSAL_APP = "metadata.ingestion.source.metadata.purview.auth.msal.ConfidentialClientApplication"
SCOPE = ["https://purview.azure.net/.default"]


def _authenticator(**overrides) -> PurviewAuthenticator:
    return PurviewAuthenticator(
        **{"tenant_id": "tenant", "client_id": "client", "client_secret": "secret", "retry_wait": 0, **overrides}
    )


class TestPurviewAuthenticator:
    """
    Tokens come from the MSAL cache first, then from Entra ID, retrying transient failures
    """

    def test_a_cached_token_is_used_without_asking_entra(self):
        with patch(MSAL_APP) as app:
            app.return_value.acquire_token_silent.return_value = {"access_token": "cached", "expires_in": 60}

            assert _authenticator().get_token(SCOPE) == ("cached", 60)

        app.return_value.acquire_token_for_client.assert_not_called()

    def test_a_new_token_is_requested_for_the_scope_on_a_cache_miss(self):
        with patch(MSAL_APP) as app:
            app.return_value.acquire_token_silent.return_value = None
            app.return_value.acquire_token_for_client.return_value = {"access_token": "fresh"}

            assert _authenticator().get_token(SCOPE) == ("fresh", 3600)

        app.return_value.acquire_token_for_client.assert_called_once_with(scopes=SCOPE)
        assert app.call_args.kwargs["authority"] == "https://login.microsoftonline.com/tenant"
        assert app.call_args.kwargs["client_credential"] == "secret"

    def test_a_transient_failure_is_retried(self):
        with patch(MSAL_APP) as app:
            app.return_value.acquire_token_silent.return_value = None
            app.return_value.acquire_token_for_client.side_effect = [ConnectionError("reset"), {"access_token": "t"}]

            assert _authenticator(max_attempts=2).get_token(SCOPE)[0] == "t"

    def test_an_error_msal_returns_is_retried_unless_it_is_final(self):
        throttled = {"error": "temporarily_unavailable", "error_description": "AADSTS50196: throttled"}
        with patch(MSAL_APP) as app:
            app.return_value.acquire_token_silent.return_value = None
            app.return_value.acquire_token_for_client.side_effect = [throttled, {"access_token": "t"}]

            assert _authenticator(max_attempts=2).get_token(SCOPE)[0] == "t"

        with patch(MSAL_APP) as app:
            app.return_value.acquire_token_silent.return_value = None
            app.return_value.acquire_token_for_client.return_value = {
                "error": "invalid_client",
                "error_description": "AADSTS7000215: bad secret",
            }

            with pytest.raises(ValueError, match="AADSTS7000215"):
                _authenticator(max_attempts=3).get_token(SCOPE)

        assert app.return_value.acquire_token_for_client.call_count == 1

    def test_the_last_failure_is_raised_once_attempts_run_out(self):
        with patch(MSAL_APP) as app:
            app.return_value.acquire_token_silent.return_value = None
            app.return_value.acquire_token_for_client.side_effect = ConnectionError("reset")

            with pytest.raises(ValueError, match="reset"):
                _authenticator(max_attempts=2).get_token(SCOPE)

        assert app.return_value.acquire_token_for_client.call_count == 2

    def test_an_entra_rejection_names_its_reason(self):
        with patch(MSAL_APP) as app:
            app.return_value.acquire_token_silent.return_value = None
            app.return_value.acquire_token_for_client.return_value = {"error_description": "AADSTS7000215: bad secret"}

            with pytest.raises(ValueError, match="AADSTS7000215"):
                _authenticator().get_token(SCOPE)

    def test_a_certificate_is_handed_to_msal(self):
        credential = load_certificate_credential(CERT_PEM, KEY_PEM, None)
        with patch(MSAL_APP) as app:
            app.return_value.acquire_token_silent.return_value = {"access_token": "t"}

            _authenticator(client_secret=None, certificate=credential).get_token(SCOPE)

        assert app.call_args.kwargs["client_credential"] == credential.msal_credential()

    @pytest.mark.parametrize(
        "credentials",
        [{"client_secret": None}, {"client_secret": "secret", "certificate": MagicMock()}],
        ids=["neither", "both"],
    )
    def test_exactly_one_credential_is_required(self, credentials):
        with pytest.raises(ValueError, match="exactly one"):
            _authenticator(**credentials)
