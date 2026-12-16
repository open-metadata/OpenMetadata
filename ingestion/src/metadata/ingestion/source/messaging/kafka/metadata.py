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
Kafka source ingestion
"""

from metadata.generated.schema.entity.services.connections.messaging.kafkaConnection import (
    KafkaConnection,
)
from metadata.generated.schema.metadataIngestion.workflow import (
    Source as WorkflowSource,
)
from metadata.ingestion.api.steps import InvalidSourceException
from metadata.ingestion.connections.secrets import copy_connection_settings
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.source.messaging.common_broker_source import CommonBrokerSource
from metadata.utils.helpers import with_service_connection
from metadata.utils.ssl_manager import SSLManager, check_ssl_and_init


class KafkaSource(CommonBrokerSource):
    def __init__(self, config: WorkflowSource, metadata: OpenMetadata):
        self.ssl_manager = None
        assert config.serviceConnection is not None
        self.service_connection = copy_connection_settings(config.serviceConnection.root.config)
        manager = check_ssl_and_init(self.service_connection)
        self.ssl_manager = manager if isinstance(manager, SSLManager) else None
        try:
            if self.ssl_manager:
                self.service_connection = self.ssl_manager.setup_ssl(self.service_connection)
            super().__init__(with_service_connection(config, self.service_connection), metadata)
        except Exception:
            if self.ssl_manager:
                self.ssl_manager.cleanup_temp_files()
            raise

    def close(self):
        try:
            super().close()
        finally:
            if self.ssl_manager:
                self.ssl_manager.cleanup_temp_files()
                self.ssl_manager = None

    @classmethod
    def create(cls, config_dict, metadata: OpenMetadata, pipeline_name: str | None = None):
        config: WorkflowSource = WorkflowSource.model_validate(config_dict)
        connection: KafkaConnection = config.serviceConnection.root.config
        if not isinstance(connection, KafkaConnection):
            raise InvalidSourceException(f"Expected KafkaConnection, but got {connection}")
        return cls(config, metadata)
