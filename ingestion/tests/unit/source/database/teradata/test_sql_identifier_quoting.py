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
Database and procedure names are enumerated from Teradata, so anyone with CREATE
rights there chooses them. The listing binds the database name, and SHOW PROCEDURE
quotes both names through the dialect preparer, which doubles an embedded `"`.
"""

from unittest.mock import MagicMock

from teradatasqlalchemy.dialect import TeradataDialect

from metadata.ingestion.source.database.teradata.metadata import TeradataSource
from metadata.ingestion.source.database.teradata.models import TeradataStoredProcedure


def _source():
    source = MagicMock()
    source.engine.dialect = TeradataDialect()
    return source, source.engine.connect.return_value.__enter__.return_value


def test_stored_procedure_listing_binds_the_database():
    source, connection = _source()
    source.source_config.includeStoredProcedures = True
    source.context.get.return_value.database_schema = "db' OR '1'='1"
    connection.execute.return_value.all.return_value = []

    list(TeradataSource.get_stored_procedures(source))

    statement, params = connection.execute.call_args.args
    assert "T.DatabaseName = :schema_name" in str(statement)
    assert "'1'='1" not in str(statement)
    assert params == {"schema_name": "db' OR '1'='1"}


def test_show_procedure_quotes_database_and_procedure():
    source, connection = _source()
    connection.execute.return_value.first.return_value = ["REPLACE PROCEDURE ..."]
    procedure = TeradataStoredProcedure(procedure_name='p"; DROP TABLE x', database_schema="d b")

    TeradataSource.describe_procedure_definition(source, procedure)

    assert str(connection.execute.call_args.args[0]).strip() == 'SHOW PROCEDURE "d b"."p""; DROP TABLE x";'
