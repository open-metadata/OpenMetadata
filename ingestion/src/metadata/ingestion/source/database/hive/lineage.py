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
Hive lineage module
"""

from metadata.generated.schema.entity.services.connections.database.hiveConnection import (
    HiveConnection,
)
from metadata.generated.schema.metadataIngestion.workflow import (
    Source as WorkflowSource,
)
from metadata.ingestion.api.steps import InvalidSourceException
from metadata.ingestion.connections.test_connections import raise_test_connection_exception
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.source.database.hive.connection import (
    HiveConnection as HiveConnectionHandler,
)
from metadata.ingestion.source.database.lineage_source import LineageSource
from metadata.utils.logger import ingestion_logger

logger = ingestion_logger()


class HiveLineageSource(LineageSource):
    """
    Hive lineage source implements view lineage
    """

    def test_connection(self) -> None:
        # View lineage reads view definitions from OpenMetadata, never from
        # HiveServer2, so with a metastore configured validate only the
        # metastore, as metadata ingestion does.
        handler = HiveConnectionHandler(self.service_connection)
        with handler:
            result = handler.test_metastore_connection(self.metadata)
        if result is None:
            super().test_connection()
        else:
            raise_test_connection_exception(result)

    @classmethod
    def create(cls, config_dict, metadata: OpenMetadata, pipeline_name: str | None = None):
        """Create class instance"""
        config: WorkflowSource = WorkflowSource.model_validate(config_dict)
        connection: HiveConnection = config.serviceConnection.root.config
        if not isinstance(connection, HiveConnection):
            raise InvalidSourceException(f"Expected HiveConnection, but got {connection}")
        return cls(config, metadata)
