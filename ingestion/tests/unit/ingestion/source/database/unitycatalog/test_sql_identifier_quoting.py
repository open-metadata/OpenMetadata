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
Catalog, schema and table names are enumerated from Unity Catalog, which forbids
only `.`, space, `/` and control characters, so a name may carry a backtick or a
quote. Backtick-quoted parts double an embedded backtick; the schema filter of the
tag queries is a string literal, which Databricks escapes with a backslash.
"""

from unittest.mock import MagicMock

from databricks.sdk.service.catalog import TableInfo

from metadata.generated.schema.entity.data.table import TableType
from metadata.ingestion.source.database.unitycatalog.connection import read_tag_tables
from metadata.ingestion.source.database.unitycatalog.metadata import UnitycatalogSource
from metadata.ingestion.source.database.unitycatalog.models import DatabricksTable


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


def _tag_queries(method, *args):
    source = MagicMock()
    source.context.get.return_value.database = "c`x"
    list(getattr(UnitycatalogSource, method)(source, *args))
    mapping = source._yield_tags_for_queries.call_args.args[0]
    return [query.strip() for query, _ in mapping]


def test_catalog_and_schema_tag_queries_escape_the_catalog():
    assert _tag_queries("yield_database_tag", "c`x") == [
        "SELECT * FROM `c``x`.information_schema.catalog_tags;",
        "SELECT * FROM `c``x`.information_schema.schema_tags;",
    ]


def test_table_and_column_tag_queries_escape_the_schema_literal():
    assert _tag_queries("yield_tag", "x' OR schema_name <> 'x") == [
        "SELECT * FROM `c``x`.information_schema.table_tags WHERE schema_name = 'x\\' OR schema_name <> \\'x';",
        "SELECT * FROM `c``x`.information_schema.column_tags WHERE schema_name = 'x\\' OR schema_name <> \\'x';",
    ]


def test_tag_test_connection_escapes_catalog_and_schema():
    engine = MagicMock()
    connection = engine.connect.return_value.__enter__.return_value

    read_tag_tables(engine, DatabricksTable(catalog_name="c`x", schema_name="o'brien"))

    executed = [str(call.args[0]).strip() for call in connection.execute.call_args_list]
    assert executed == [
        "SELECT * FROM `c``x`.information_schema.catalog_tags limit 1;",
        "SELECT * FROM `c``x`.information_schema.schema_tags limit 1;",
        "SELECT * FROM `c``x`.information_schema.table_tags WHERE schema_name = 'o\\'brien' limit 1;",
        "SELECT * FROM `c``x`.information_schema.column_tags WHERE schema_name = 'o\\'brien' limit 1;",
    ]
