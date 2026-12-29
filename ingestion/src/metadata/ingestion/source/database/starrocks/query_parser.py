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
StarRocks query parser module - base for Usage and Lineage
"""

from abc import ABC
from datetime import datetime

from metadata.generated.schema.entity.services.connections.database.starrocksConnection import (
    StarRocksConnection,
)
from metadata.generated.schema.metadataIngestion.workflow import (
    Source as WorkflowSource,
)
from metadata.ingestion.api.steps import InvalidSourceException
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.source.database.query_parser_source import QueryParserSource
from metadata.ingestion.source.database.starrocks.utils import external_catalog
from metadata.utils.logger import ingestion_logger

logger = ingestion_logger()


class StarRocksQueryParserSource(QueryParserSource, ABC):
    """
    StarRocks base class for Usage and Lineage extraction.
    Queries the FE audit log plugin table for query history.
    """

    @classmethod
    def create(cls, config_dict, metadata: OpenMetadata, pipeline_name: str | None = None):
        config: WorkflowSource = WorkflowSource.model_validate(config_dict)
        connection: StarRocksConnection = config.serviceConnection.root.config
        if not isinstance(connection, StarRocksConnection):
            raise InvalidSourceException(f"Expected StarRocksConnection, but got {connection}")
        return cls(config, metadata)

    def get_sql_statement(self, start_time: datetime, end_time: datetime) -> str:
        """
        Returns the SQL statement to fetch query logs from the audit table.
        """
        return self.sql_stmt.format(
            audit_catalog="default_catalog." if external_catalog(self.service_connection.catalog) else "",
            start_time=start_time,
            end_time=end_time,
            filters=self.get_filters(),
            result_limit=self.source_config.resultLimit,  # pyright: ignore[reportAttributeAccessIssue]
        )
