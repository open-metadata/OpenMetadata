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

from unittest.mock import MagicMock, patch

from metadata.generated.schema.entity.services.connections.metadata.purviewConnection import (
    PurviewConnection as PurviewConnectionConfig,
)
from metadata.ingestion.source.metadata.purview.connection import PurviewConnection
from metadata.ingestion.source.metadata.purview.metadata import PurviewSource
from metadata.ingestion.source.metadata.purview.service_spec import ServiceSpec


def test_service_spec_uses_purview_source_and_connection():
    assert ServiceSpec.metadata_source_class == f"{PurviewSource.__module__}.PurviewSource"
    assert ServiceSpec.connection_class == f"{PurviewConnection.__module__}.PurviewConnection"


def test_connection_delegates_to_read_only_catalog_probe():
    config = PurviewConnectionConfig(
        accountName="catalog",
        tenantId="tenant",
        clientId="client",
        authType={"clientSecret": "secret"},
    )
    client = MagicMock()
    with (
        patch.object(PurviewConnection, "_get_client", return_value=client),
        patch("metadata.ingestion.source.metadata.purview.connection.test_connection_steps") as steps,
    ):
        owner = PurviewConnection(config)
        owner.test_connection(MagicMock())

    assert config.dryRun is True
    test_fn = steps.call_args.kwargs["test_fn"]
    assert set(test_fn) == {"ReadCuratedMetadata"}
    test_fn["ReadCuratedMetadata"]()
    client.test_connection.assert_called_once()
    assert steps.call_args.kwargs["service_type"] == "Purview"
