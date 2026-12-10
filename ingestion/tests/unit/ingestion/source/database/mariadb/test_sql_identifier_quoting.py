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
The schema name is enumerated from MariaDB, so anyone with CREATE rights there
chooses it. The stored-procedure listing binds it instead of inlining it into a
string literal, where a quote would end the literal and change the filter.
"""

from unittest.mock import MagicMock

import pytest

from metadata.ingestion.source.database.mariadb.metadata import MariadbSource
from metadata.ingestion.source.database.mariadb.queries import (
    MARIADB_GET_FUNCTIONS,
    MARIADB_GET_STORED_PROCEDURES,
)


@pytest.mark.parametrize("query", [MARIADB_GET_STORED_PROCEDURES, MARIADB_GET_FUNCTIONS])
def test_routine_listing_binds_the_schema(query):
    source = MagicMock()
    source.context.get.return_value.database_schema = "s' OR '1'='1"
    connection = source.engine.connect.return_value.__enter__.return_value
    connection.execute.return_value.all.return_value = []

    list(MariadbSource._get_stored_procedures_internal(source, query))

    statement, params = connection.execute.call_args.args
    assert "ROUTINE_SCHEMA = :schema_name" in str(statement)
    assert "'1'='1" not in str(statement)
    assert params == {"schema_name": "s' OR '1'='1"}
