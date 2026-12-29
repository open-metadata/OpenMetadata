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
"""Tests for sqlalchemy_utils DDL helpers."""

import logging

from sqlalchemy import String, column, create_engine, inspect, text
from sqlalchemy.dialects import postgresql

from metadata.utils.sqlalchemy_utils import compile_literal_sql, get_all_table_ddls


def test_get_all_table_ddls_failure_logs_warning(caplog):
    """A reflection failure drops DDL for the whole schema, so it must be
    visible at WARNING, not only DEBUG (#40870). The failure here is a
    closed connection; any reflection error takes the same log path.
    """
    engine = create_engine("sqlite://")
    connection = engine.connect()
    connection.execute(text("CREATE TABLE a (id INTEGER)"))
    inspector = inspect(connection)
    connection.close()

    try:
        with caplog.at_level(logging.WARNING):
            get_all_table_ddls(inspector, connection, None, "main")

        assert inspector.all_table_ddls == {}
        assert any(
            record.levelno == logging.WARNING and "Failed to get table ddls for main" in record.getMessage()
            for record in caplog.records
        )
    finally:
        engine.dispose()


def test_compile_literal_sql_without_schema_translate_map():
    predicate = column("name", String()) == "a%b"

    assert compile_literal_sql(predicate, postgresql.dialect()) == "name = 'a%b'"
