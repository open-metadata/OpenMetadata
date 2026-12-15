"""Query text must not leave the customer's Databricks workspace: usage and query lineage read nothing."""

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
