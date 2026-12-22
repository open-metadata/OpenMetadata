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

"""Tests for Azure Data Lake dataframe reader authentication."""

import pytest
from adlfs import AzureBlobFileSystem
from azure.identity.aio import DefaultAzureCredential

from metadata.generated.schema.entity.services.connections.database.datalake.azureConfig import (
    AzureConfig,
)
from metadata.generated.schema.security.credentials.azureCredentials import (
    AzureCredentials,
)
from metadata.readers.file.adls import return_azure_storage_options

ACCOUNT = "mystorageaccount"


@pytest.mark.parametrize(
    "credentials",
    [
        None,
        AzureCredentials(accountName=ACCOUNT),
        AzureCredentials(accountName=ACCOUNT, clientSecret="test-secret"),
        AzureCredentials(accountName=ACCOUNT, tenantId="test-tenant", clientId="test-client"),
    ],
    ids=["no-security-config", "account-only", "secret-only", "missing-secret"],
)
def test_incomplete_service_principal_leaves_storage_options_empty(credentials):
    config = AzureConfig(securityConfig=credentials)

    assert return_azure_storage_options(config) == {}


def test_complete_service_principal_is_forwarded():
    config = AzureConfig(
        securityConfig=AzureCredentials(
            accountName=ACCOUNT,
            tenantId="test-tenant",
            clientId="test-client",
            clientSecret="test-secret",
        )
    )

    assert return_azure_storage_options(config) == {
        "tenant_id": "test-tenant",
        "client_id": "test-client",
        "client_secret": "test-secret",
    }


def test_adlfs_selects_default_credentials_when_service_principal_is_incomplete(monkeypatch):
    for setting in (
        "ANON",
        "ACCOUNT_KEY",
        "SAS_TOKEN",
        "CONNECTION_STRING",
        "TENANT_ID",
        "CLIENT_ID",
        "CLIENT_SECRET",
    ):
        monkeypatch.delenv(f"AZURE_STORAGE_{setting}", raising=False)

    config = AzureConfig(
        securityConfig=AzureCredentials(accountName=ACCOUNT, tenantId="test-tenant", clientId="test-client")
    )
    filesystem = AzureBlobFileSystem(
        account_name=ACCOUNT,
        skip_instance_cache=True,
        **return_azure_storage_options(config),
    )

    assert isinstance(filesystem.credential, DefaultAzureCredential)
