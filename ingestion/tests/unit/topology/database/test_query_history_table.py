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

import pytest
from sqlalchemy import create_engine, text
from sqlalchemy.dialects import mssql

from metadata.generated.schema.metadataIngestion.workflow import (
    Source as WorkflowSource,
)
from metadata.ingestion.lineage.models import Dialect
from metadata.ingestion.source.database.mssql.lineage import MssqlLineageSource
from metadata.ingestion.source.database.mssql.usage import MssqlUsageSource

START = datetime(2026, 12, 1)
END = datetime(2026, 12, 3)

ROWS = [
    # (query_text, start_time, database_name, user_name)
    ("INSERT INTO sales.dbo.b SELECT * FROM sales.dbo.a", "2026-12-01 10:00:00.000000", "sales", "etl"),
    ("INSERT INTO sales.dbo.c SELECT * FROM sales.dbo.b", "2026-12-02 11:00:00.000000", "sales", "etl"),
    ("SELECT * FROM hr.dbo.people", "2026-12-02 12:00:00.000000", "hr", "analyst"),
    ("SELECT * FROM sales.dbo.old", "2026-11-20 09:00:00.000000", "sales", "etl"),
]


def _workflow_source(pipeline_type: str, **pipeline_config) -> WorkflowSource:
    return WorkflowSource.model_validate(
        {
            "type": "mssql",
            "serviceName": "local_mssql",
            "serviceConnection": {
                "config": {"type": "Mssql", "database": "master", "username": "sa", "hostPort": "localhost:1433"}
            },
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

    def test_a_missing_table_yields_nothing_instead_of_failing(self, history_engine):
        config = _workflow_source("DatabaseLineage")
        config.sourceConfig.config.queryHistoryTable = "no_such_table"
        source = _source(MssqlLineageSource, config, history_engine)

        assert list(source.get_table_query()) == []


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
