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

"""Query text must not leave the customer's Databricks workspace: query history is never read."""

from unittest.mock import MagicMock

import pytest

from metadata.ingestion.source.database.databricks.lineage import DatabricksLineageSource
from metadata.ingestion.source.database.databricks.query_parser import DatabricksQueryParserSource
from metadata.ingestion.source.database.databricks.usage import DatabricksUsageSource
from metadata.ingestion.source.database.unitycatalog.usage import UnitycatalogUsageSource


@pytest.mark.parametrize("source_class", [DatabricksUsageSource, DatabricksLineageSource, UnitycatalogUsageSource])
def test_query_history_is_never_read(source_class):
    assert source_class.get_table_query is DatabricksQueryParserSource.get_table_query

    source = MagicMock()
    assert list(source_class.get_table_query(source)) == []
    source.engine.connect.assert_not_called()
    source.yield_table_queries_from_logs.assert_not_called()
