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
unity catalog usage module
"""

from metadata.ingestion.source.database.databricks.usage import DatabricksUsageSource
from metadata.ingestion.source.database.unitycatalog.query_parser import (
    UnityCatalogQueryParserSource,
)


class UnitycatalogUsageSource(UnityCatalogQueryParserSource, DatabricksUsageSource):
    """
    UnityCatalog Usage Source: Databricks usage over the Unity Catalog SQL warehouse.
    """

    def get_engine(self):
        yield self.sql_client
