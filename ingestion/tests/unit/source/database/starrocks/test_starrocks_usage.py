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
StarRocks usage: the audit-loader `starrocks_audit_db__.starrocks_audit_tbl__`,
whose `timestamp` the FE audit-loader plugin writes in the FE JVM's default timezone
"""

from copy import deepcopy
from datetime import datetime
from unittest.mock import MagicMock, patch

import sqlglot

from metadata.ingestion.source.database.starrocks.lineage import StarRocksLineageSource
from metadata.ingestion.source.database.starrocks.queries import (
    STARROCKS_SQL_STATEMENT,
    STARROCKS_SQL_STATEMENT_TEST,
)
from metadata.ingestion.source.database.starrocks.usage import StarRocksUsageSource

USAGE_SOURCE = {
    "type": "starrocks-usage",
    "serviceName": "local_starrocks",
    "serviceConnection": {
        "config": {
            "type": "StarRocks",
            "username": "root",
            "hostPort": "localhost:9030",
            "password": "test",
        }
    },
    "sourceConfig": {"config": {"type": "DatabaseUsage", "resultLimit": 500}},
}

# The columns yield_table_queries reads from each row of the query log
QUERY_LOG_COLUMNS = [
    "start_time",
    "end_time",
    "duration",
    "database_name",
    "schema_name",
    "user_name",
    "aborted",
    "query_id",
    "query_text",
]


def usage_source(**source_config) -> StarRocksUsageSource:
    config = deepcopy(USAGE_SOURCE)
    config["sourceConfig"]["config"].update(source_config)
    with patch("metadata.ingestion.source.database.query_parser_source.QueryParserSource.test_connection"):
        return StarRocksUsageSource.create(config, MagicMock())


def test_usage_and_lineage_share_the_audit_query_statement():
    assert StarRocksUsageSource.sql_stmt is STARROCKS_SQL_STATEMENT
    assert StarRocksLineageSource.sql_stmt is STARROCKS_SQL_STATEMENT


def test_query_log_window_is_converted_to_the_starrocks_time_zone():
    sql = usage_source().get_sql_statement(start_time=datetime(2026, 11, 19), end_time=datetime(2026, 11, 20))

    parsed = sqlglot.parse_one(sql, read="mysql")

    assert parsed.named_selects == QUERY_LOG_COLUMNS
    assert parsed.args["limit"].expression.this == "500"
    # `timestamp` itself stays bare in the WHERE clause, so StarRocks prunes the daily
    # partitions of the audit table; the UTC window is converted to the session time_zone.
    assert "`timestamp` >= CONVERT_TZ('2026-11-19 00:00:00', '+00:00', @@time_zone)" in sql
    assert "`timestamp` < CONVERT_TZ('2026-11-20 00:00:00', '+00:00', @@time_zone)" in sql
    # The selected timestamp is converted back to UTC for output.
    assert "CONVERT_TZ(`timestamp`, @@time_zone, '+00:00') AS start_time" in sql


def test_end_time_is_also_converted_back_to_utc():
    sql = usage_source().get_sql_statement(start_time=datetime(2026, 11, 19), end_time=datetime(2026, 11, 20))

    # Both the start_time and the end_time (DATE_ADD on the converted timestamp) must
    # operate on the UTC-converted value, so usage/lineage report the correct UTC instant.
    assert "DATE_ADD(CONVERT_TZ(`timestamp`, @@time_zone, '+00:00'), INTERVAL queryTime/1000 SECOND) AS end_time" in sql


def test_bare_utc_literal_does_not_appear_in_the_predicate():
    """Regression guard: before the fix the UTC window was injected bare, comparing a UTC
    wall-clock literal against the FE-local `timestamp` column. The fix must wrap both
    bounds in CONVERT_TZ."""
    sql = usage_source().get_sql_statement(start_time=datetime(2026, 11, 19), end_time=datetime(2026, 11, 20))

    assert "`timestamp` >= '2026-11-19 00:00:00'" not in sql
    assert "`timestamp` < '2026-11-20 00:00:00'" not in sql


def test_test_statement_is_not_converted():
    """The probe statement reads a single row without filtering by time, so it needs no
    conversion: it only checks the audit table is reachable and has the expected columns."""
    assert "CONVERT_TZ" not in STARROCKS_SQL_STATEMENT_TEST


def test_usage_filters_are_applied():
    sql = usage_source().get_sql_statement(start_time=datetime(2026, 11, 19), end_time=datetime(2026, 11, 20))

    assert "AND isQuery = true" in sql
    assert "ORDER BY `timestamp` DESC" in sql
