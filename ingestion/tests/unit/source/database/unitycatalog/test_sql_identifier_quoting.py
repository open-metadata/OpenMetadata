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
"""
Catalog, schema and table names are enumerated from Unity Catalog, which allows a
backtick in them. SHOW CREATE TABLE wraps each part in backticks, so an embedded
backtick has to be doubled or the name breaks out of the identifier.
"""

from unittest.mock import MagicMock

from databricks.sdk.service.catalog import TableInfo

from metadata.generated.schema.entity.data.table import TableType
from metadata.ingestion.source.database.unitycatalog.metadata import UnitycatalogSource


def _show_create_table_for(catalog, schema, table):
    source = MagicMock()
    source.source_config.includeDDL = True
    source.context.get.return_value.database = catalog
    source.context.get.return_value.database_schema = schema

    UnitycatalogSource.get_schema_definition(source, table, TableType.Regular, TableInfo(name=table))

    return str(source.sql_connection.execute.call_args.args[0])


def test_show_create_table_doubles_backticks():
    assert _show_create_table_for("c`x", "s`--", "t`; DROP TABLE x") == (
        "SHOW CREATE TABLE `c``x`.`s``--`.`t``; DROP TABLE x`"
    )


def test_show_create_table_quotes_benign_names_once():
    assert _show_create_table_for("demo", "default", "orders") == "SHOW CREATE TABLE `demo`.`default`.`orders`"
