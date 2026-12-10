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
The queryHistoryTable lineage/usage option reads a user-supplied table instead of the
connector's built-in query history, for any SQL connector.
"""

from datetime import datetime
from unittest.mock import patch

import pytest
from sqlalchemy import create_engine, text
from sqlalchemy.dialects import mssql

from metadata.generated.schema.metadataIngestion.workflow import (
    Source as WorkflowSource,
)
from metadata.ingestion.api.status import Status
from metadata.ingestion.lineage.models import Dialect
from metadata.ingestion.source.database.mssql.lineage import MssqlLineageSource
from metadata.ingestion.source.database.mssql.usage import MssqlUsageSource
from metadata.ingestion.source.database.postgres.lineage import PostgresLineageSource
from metadata.ingestion.source.database.timescale.lineage import TimescaleLineageSource
from metadata.ingestion.source.database.vertica.lineage import VerticaLineageSource

START = datetime(2026, 12, 1)
END = datetime(2026, 12, 3)

ROWS = [
    # (query_text, start_time, database_name, user_name)
    ("INSERT INTO sales.dbo.b SELECT * FROM sales.dbo.a", "2026-12-01 10:00:00.000000", "sales", "etl"),
    ("INSERT INTO sales.dbo.c SELECT * FROM sales.dbo.b", "2026-12-02 11:00:00.000000", "sales", "etl"),
    ("SELECT * FROM hr.dbo.people", "2026-12-02 12:00:00.000000", "hr", "analyst"),
    ("SELECT * FROM sales.dbo.old", "2026-11-20 09:00:00.000000", "sales", "etl"),
]


MSSQL_CONNECTION = {"type": "Mssql", "database": "master", "username": "sa", "hostPort": "localhost:1433"}


def _workflow_source(pipeline_type: str, connection: dict = MSSQL_CONNECTION, **pipeline_config) -> WorkflowSource:
    return WorkflowSource.model_validate(
        {
            "type": connection["type"].lower(),
            "serviceName": "local_service",
            "serviceConnection": {"config": connection},
            "sourceConfig": {
                "config": {"type": pipeline_type, "queryHistoryTable": "om_query_history", **pipeline_config}
            },
        }
    )


@pytest.fixture
def history_engine():
    engine = create_engine("sqlite://")
    with engine.begin() as conn:
        conn.execute(
            text("CREATE TABLE om_query_history (QUERY_TEXT TEXT, START_TIME TEXT, DATABASE_NAME TEXT, USER_NAME TEXT)")
        )
        for query_text, start_time, database_name, user_name in ROWS:
            conn.execute(
                text("INSERT INTO om_query_history VALUES (:q, :s, :d, :u)"),
                {"q": query_text, "s": start_time, "d": database_name, "u": user_name},
            )
    yield engine
    engine.dispose()


def _source(source_cls, config: WorkflowSource, engine):
    source = source_cls.__new__(source_cls)
    source.config = config
    source.source_config = config.sourceConfig.config
    source.service_connection = config.serviceConnection.root.config
    source.dialect = Dialect.TSQL
    source.engine = engine
    source.start, source.end = START, END
    source._result_limit_warned = False
    source.status = Status()
    return source


class TestQueryHistoryTableLineage:
    def test_reads_only_the_lookback_window_from_the_table(self, history_engine):
        source = _source(MssqlLineageSource, _workflow_source("DatabaseLineage"), history_engine)

        queries = list(source.get_table_query())

        assert [q.query for q in queries] == [
            "SELECT * FROM hr.dbo.people",
            "INSERT INTO sales.dbo.c SELECT * FROM sales.dbo.b",
            "INSERT INTO sales.dbo.b SELECT * FROM sales.dbo.a",
        ]
        assert [q.databaseName for q in queries] == ["hr", "sales", "sales"]

    def test_filter_condition_and_result_limit_apply(self, history_engine):
        config = _workflow_source("DatabaseLineage", filterCondition="database_name = 'sales'", resultLimit=1)
        source = _source(MssqlLineageSource, config, history_engine)

        queries = list(source.get_table_query())

        assert [q.query for q in queries] == ["INSERT INTO sales.dbo.c SELECT * FROM sales.dbo.b"]

    def test_a_missing_table_is_reported_as_a_failure(self, history_engine):
        config = _workflow_source("DatabaseLineage")
        config.sourceConfig.config.queryHistoryTable = "no_such_table"
        source = _source(MssqlLineageSource, config, history_engine)

        assert list(source.get_table_query()) == []
        assert [failure.name for failure in source.status.failures] == ["no_such_table"]

    def test_an_or_in_filter_condition_stays_inside_the_window(self, history_engine):
        config = _workflow_source("DatabaseLineage", filterCondition="database_name = 'hr' OR user_name = 'etl'")
        source = _source(MssqlLineageSource, config, history_engine)

        queries = list(source.get_table_query())

        assert "SELECT * FROM sales.dbo.old" not in [q.query for q in queries]
        assert len(queries) == 3

    def test_a_row_without_query_text_is_skipped(self, history_engine):
        with history_engine.begin() as conn:
            conn.execute(
                text("INSERT INTO om_query_history VALUES (NULL, '2026-12-02 13:00:00.000000', 'sales', 'etl')")
            )
        source = _source(MssqlLineageSource, _workflow_source("DatabaseLineage"), history_engine)

        queries = list(source.get_table_query())

        assert len(queries) == 3
        assert all(q.query for q in queries)

    def test_a_source_without_a_sql_connection_keeps_its_own_query_log_read(self):
        """Engine-less sources (e.g. Dremio reads job history over REST) must not lose their read."""
        source = _source(MssqlLineageSource, _workflow_source("DatabaseLineage"), engine=None)

        with patch.object(MssqlLineageSource, "yield_table_query", return_value=iter(["built-in"])) as built_in:
            queries = list(source.get_table_query())

        assert queries == ["built-in"]
        built_in.assert_called_once()


class TestConnectorsThatIterateDatabases:
    """Postgres and Vertica walk every database for their built-in query log. One query
    history table already holds every database's history, so it is read once."""

    @pytest.mark.parametrize("source_cls", [PostgresLineageSource, TimescaleLineageSource])
    def test_postgres_reads_the_table_without_reconnecting(self, history_engine, source_cls):
        connection = {"type": "Postgres", "username": "u", "hostPort": "localhost:5432", "database": "sales"}
        source = _source(source_cls, _workflow_source("DatabaseLineage", connection), history_engine)

        with patch("metadata.ingestion.source.database.postgres.query_parser.get_connection") as get_connection:
            queries = list(source.get_table_query())

        assert len(queries) == 3
        get_connection.assert_not_called()

    def test_vertica_reads_the_table_once_without_listing_databases(self, history_engine):
        connection = {"type": "Vertica", "username": "u", "hostPort": "localhost:5433"}
        source = _source(VerticaLineageSource, _workflow_source("DatabaseLineage", connection), history_engine)

        with patch("metadata.ingestion.source.database.vertica.query_parser.get_connection") as get_connection:
            queries = list(source.get_table_query())

        assert len(queries) == 3
        get_connection.assert_not_called()


class TestQueryHistoryTableUsage:
    def test_one_batch_per_day_with_usage_fields(self, history_engine):
        source = _source(MssqlUsageSource, _workflow_source("DatabaseUsage"), history_engine)

        batches = list(source.get_table_query())

        assert [[q.query for q in batch.queries] for batch in batches] == [
            ["INSERT INTO sales.dbo.b SELECT * FROM sales.dbo.a"],
            ["SELECT * FROM hr.dbo.people", "INSERT INTO sales.dbo.c SELECT * FROM sales.dbo.b"],
        ]
        first = batches[0].queries[0]
        assert first.userName == "etl"
        assert first.databaseName == "sales"
        assert first.startTime == "2026-12-01 10:00:00.000000"
        assert first.endTime is None

    def test_a_row_without_query_text_is_skipped(self, history_engine):
        with history_engine.begin() as conn:
            conn.execute(
                text("INSERT INTO om_query_history VALUES (NULL, '2026-12-01 13:00:00.000000', 'sales', 'etl')")
            )
        source = _source(MssqlUsageSource, _workflow_source("DatabaseUsage"), history_engine)

        batches = list(source.get_table_query())

        assert [len(batch.queries) for batch in batches] == [1, 2]

    def test_a_source_without_a_sql_connection_keeps_its_own_query_log_read(self):
        source = _source(MssqlUsageSource, _workflow_source("DatabaseUsage"), engine=None)

        with patch.object(MssqlUsageSource, "yield_table_queries", return_value=iter(["built-in"])) as built_in:
            batches = list(source.get_table_query())

        assert batches == ["built-in"]
        built_in.assert_called_once()


def test_mssql_renders_the_read_with_top_not_limit():
    config = _workflow_source("DatabaseLineage", resultLimit=50, filterCondition="user_name <> 'sa'")
    source = _source(MssqlLineageSource, config, engine=None)

    sql = str(
        source.query_history_table_statement(START, END).compile(
            dialect=mssql.dialect(), compile_kwargs={"literal_binds": False}
        )
    )

    assert sql.startswith("SELECT TOP")
    assert "LIMIT" not in sql
    assert "FROM om_query_history" in sql
    assert "user_name <> 'sa'" in sql
