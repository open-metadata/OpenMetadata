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
Tests for ``return_azure_storage_options`` — the ADLS dataframe reader credential
helper.

The helper must tolerate any valid ``AzureCredentials`` configuration, including
the partial-credential setups the schema marks optional (managed identity /
``DefaultAzureCredential`` with only ``accountName``, or a lone ``clientSecret``).
Before the fix this helper crashed with ``AttributeError`` whenever
``clientSecret`` was unset, and silently leaked ``None`` values for unset
``tenantId`` / ``clientId`` into adlfs. Mirroring ``AzureClient.create_client``,
the helper now returns ``{}`` unless all three service-principal fields are set,
so any partial config falls back to adlfs's own credential resolution.
"""

import unittest
from unittest.mock import patch

from metadata.generated.schema.entity.services.connections.database.datalake.azureConfig import (
    AzureConfig,
)
from metadata.generated.schema.security.credentials.azureCredentials import (
    AzureCredentials,
)
from metadata.readers.file.adls import return_azure_storage_options

ACCOUNT = "mystorageaccount"


class TestReturnAzureStorageOptions(unittest.TestCase):
    """Validate that only set credential fields end up in storage_options."""

    def test_full_service_principal(self):
        """All three SP fields set -> all three keys present and unmasked."""
        config = AzureConfig(
            securityConfig=AzureCredentials(
                tenantId="tenant-123",
                clientId="client-456",
                clientSecret="secret-789",
                accountName=ACCOUNT,
            )
        )

        storage_options = return_azure_storage_options(config)

        self.assertEqual(
            storage_options,
            {
                "tenant_id": "tenant-123",
                "client_id": "client-456",
                "client_secret": "secret-789",
            },
        )

    def test_managed_identity_account_name_only_does_not_crash(self):
        """accountName-only (DefaultAzureCredential) config must not raise.

        This is the regression: previously
        ``connection_args.clientSecret.get_secret_value()`` raised
        ``AttributeError: 'NoneType' object has no attribute
        'get_secret_value'``.
        """
        config = AzureConfig(securityConfig=AzureCredentials(accountName=ACCOUNT))

        storage_options = return_azure_storage_options(config)

        self.assertEqual(storage_options, {})

    def test_only_client_secret_set_no_none_leakage(self):
        """A lone ``clientSecret`` is a partial service-principal set, so the
        helper must return ``{}`` (matching ``AzureClient.create_client``) and
        let adlfs use its default credentials — no ``None`` SP fields."""
        config = AzureConfig(securityConfig=AzureCredentials(clientSecret="secret-789"))

        storage_options = return_azure_storage_options(config)

        self.assertEqual(storage_options, {})
        self.assertNotIn("tenant_id", storage_options)
        self.assertNotIn("client_id", storage_options)
        self.assertNotIn("client_secret", storage_options)

    def test_tenant_and_client_without_secret_does_not_crash(self):
        """Missing ``clientSecret`` but present ids is a partial set, so the
        helper must return ``{}`` rather than forwarding an unusable partial
        credential set to adlfs."""
        config = AzureConfig(securityConfig=AzureCredentials(tenantId="tenant-123", clientId="client-456"))

        storage_options = return_azure_storage_options(config)

        self.assertEqual(storage_options, {})


# Credential shapes that must all be accepted by the read path, paired with the
# exact ``storage_options`` the helper must produce. Partial sets return ``{}``
# (matching ``AzureClient.create_client``) so adlfs uses its default credentials.
PARTIAL_CREDENTIAL_CASES = [
    (
        "full_service_principal",
        AzureCredentials(accountName=ACCOUNT, tenantId="t", clientId="c", clientSecret="s"),
        {"tenant_id": "t", "client_id": "c", "client_secret": "s"},
    ),
    ("account_name_only", AzureCredentials(accountName=ACCOUNT), {}),
    (
        "client_secret_only",
        AzureCredentials(accountName=ACCOUNT, clientSecret="s"),
        {},
    ),
    (
        "tenant_and_client_only",
        AzureCredentials(accountName=ACCOUNT, tenantId="t", clientId="c"),
        {},
    ),
]


class TestReaderSpreadsStorageOptions(unittest.TestCase):
    """Drive the real (un-mocked) helper through the parquet reader to prove
    that ``**storage_options`` never leaks a ``None`` credential into adlfs —
    the exact line that crashed for managed-identity configs before the fix."""

    def test_parquet_reader_azure_construction_for_partial_creds(self):
        """The parquet reader builds ``AzureBlobFileSystem(account_name=...,
        **storage_options)`` eagerly during ``_read``, before the lazy read
        generator is consumed. Assert the construction kwargs for every cred
        shape — this is the exact call that raised ``AttributeError`` for
        ``account_name_only`` / ``tenant_and_client_only`` before the fix."""
        from metadata.readers.dataframe.parquet import ParquetDataFrameReader

        for name, creds, expected_options in PARTIAL_CREDENTIAL_CASES:
            with self.subTest(case=name):
                config = AzureConfig(securityConfig=creds)
                reader = ParquetDataFrameReader(config, None)

                with patch("adlfs.AzureBlobFileSystem") as mock_fs:
                    mock_fs.return_value.info.return_value = {"size": 10, "type": "file"}

                    # Used to raise AttributeError for partial-cred cases.
                    reader._read(key="k.parquet", bucket_name="b")

                    _, kwargs = mock_fs.call_args
                    self.assertEqual(kwargs["account_name"], ACCOUNT, msg=name)
                    # No credential value is None
                    for key, value in kwargs.items():
                        if key == "account_name":
                            continue
                        self.assertIsNotNone(
                            value,
                            msg=f"credential kwarg '{key}' must not be None for case '{name}'",
                        )
                    # The forwarded credential keys match the helper output exactly
                    forwarded = {k: v for k, v in kwargs.items() if k != "account_name"}
                    self.assertEqual(forwarded, expected_options, msg=name)


if __name__ == "__main__":
    unittest.main()
