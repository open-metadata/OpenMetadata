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
"""Exercise Snowflake's lifecycle stage against an Account Usage metadata fixture."""

from collections.abc import Iterator
from contextlib import contextmanager
from datetime import datetime, timezone
from unittest.mock import Mock

import pytest
from sqlalchemy import Column, DateTime, MetaData, String, Table, create_engine, text
from sqlalchemy.engine import Engine
from sqlalchemy.exc import SQLAlchemyError

from metadata.generated.schema.entity.data.table import Table as TableEntity
from metadata.generated.schema.entity.services.connections.database.snowflakeConnection import (
    SnowflakeConnection,
)
from metadata.ingestion.api.status import Status
from metadata.ingestion.models.topology import TopologyContextManager
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.source.database.snowflake.metadata import SnowflakeSource
from metadata.ingestion.source.database.snowflake.queries import (
    SNOWFLAKE_LIFE_CYCLE_QUERY,
)

CREATED = datetime(2024, 1, 2, 3, 4, 5, 123000)
CREATED_MILLISECONDS = 1704164645123


@pytest.fixture
def metadata_engine() -> Iterator[Engine]:
    engine = create_engine("sqlite://")
    try:
        yield engine
    finally:
        engine.dispose()


@pytest.fixture(params=["ACCOUNT_USAGE", "custom usage"])
def source_and_tables(request: pytest.FixtureRequest, metadata_engine: Engine) -> tuple[SnowflakeSource, Table]:
    engine = metadata_engine
    schema = request.param
    tables = Table(
        "tables",
        MetaData(),
        Column("table_name", String),
        Column("table_catalog", String),
        Column("table_schema", String),
        Column("created", DateTime),
        Column("deleted", DateTime),
        schema=schema,
    )
    with engine.begin() as connection:
        quoted_schema = engine.dialect.identifier_preparer.quote_identifier(schema)
        connection.exec_driver_sql(f"ATTACH DATABASE ':memory:' AS {quoted_schema}")
        tables.create(bind=connection)
        connection.execute(
            tables.insert(),
            [
                {"table_name": "ORDERS", "table_catalog": "TEST_DB", "table_schema": "PUBLIC", "created": CREATED},
                {
                    "table_name": "ORDERS",
                    "table_catalog": "OTHER_DB",
                    "table_schema": "PUBLIC",
                    "created": datetime(2020, 1, 1),
                },
                {
                    "table_name": "ORDERS",
                    "table_catalog": "TEST_DB",
                    "table_schema": "OTHER_SCHEMA",
                    "created": datetime(2021, 1, 1),
                },
            ],
        )

    # Stage-level tests bypass connection setup; the source, formatter and lifecycle query run unchanged.
    source = object.__new__(SnowflakeSource)
    source.engine = engine
    source.metadata = Mock(spec=OpenMetadata)
    source.status = Status()
    source.service_connection = SnowflakeConnection(
        username="user", account="account", warehouse="warehouse", accountUsageSchema=schema
    )
    source.life_cycle_query = SNOWFLAKE_LIFE_CYCLE_QUERY
    source.context = TopologyContextManager(source.topology)
    for name, value in (
        ("database_service", "service"),
        ("database", "TEST_DB"),
        ("database_schema", "PUBLIC"),
        ("table", "ORDERS"),
    ):
        source.context.get().upsert(name, value)
    return source, tables


def test_metadata_stage_emits_source_creation_without_profiling(source_and_tables):
    source, _ = source_and_tables

    results = list(source.yield_life_cycle_data(None))

    assert len(results) == 1
    assert results[0].left is None
    record = results[0].right
    assert record.entity is TableEntity
    assert record.entity_fqn == "service.TEST_DB.PUBLIC.ORDERS"
    assert record.life_cycle.created.timestamp.root == CREATED_MILLISECONDS
    assert record.life_cycle.updated is None


def test_query_excludes_dropped_incarnations(source_and_tables):
    source, tables = source_and_tables
    with source.engine.begin() as connection:
        connection.execute(
            tables.insert(),
            {
                "table_name": "ORDERS",
                "table_catalog": "TEST_DB",
                "table_schema": "PUBLIC",
                "created": datetime(2019, 1, 1),
                "deleted": datetime(2020, 1, 1),
            },
        )
        rows = connection.execute(text(source.get_life_cycle_query())).all()

    assert len(rows) == 1
    results = list(source.yield_life_cycle_data(None))
    assert results[0].right.life_cycle.created.timestamp.root == CREATED_MILLISECONDS


def test_missing_creation_is_not_replaced_with_ingestion_time(source_and_tables):
    source, tables = source_and_tables
    with source.engine.begin() as connection:
        connection.execute(tables.update().values(created=None))

    assert list(source.yield_life_cycle_data(None)) == []


def test_table_not_yet_visible_in_account_usage_emits_no_timestamp(source_and_tables):
    source, _ = source_and_tables
    source.context.get().upsert("table", "NOT_VISIBLE_YET")

    assert list(source.yield_life_cycle_data(None)) == []


def test_schema_change_reads_its_own_creation_timestamp(source_and_tables):
    source, _ = source_and_tables
    first = list(source.yield_life_cycle_data(None))
    source.context.get().upsert("database_schema", "OTHER_SCHEMA")

    second = list(source.yield_life_cycle_data(None))

    assert first[0].right.life_cycle.created.timestamp.root == CREATED_MILLISECONDS
    assert second[0].right.entity_fqn == "service.TEST_DB.OTHER_SCHEMA.ORDERS"
    assert second[0].right.life_cycle.created.timestamp.root == 1609459200000


def test_database_and_schema_names_with_apostrophes(source_and_tables):
    source, tables = source_and_tables
    database, schema = "TEAM'S_DB", "TEAM'S_SCHEMA"
    with source.engine.begin() as connection:
        connection.execute(
            tables.update()
            .values(table_catalog=database, table_schema=schema)
            .where(tables.c.table_catalog == "TEST_DB", tables.c.table_schema == "PUBLIC")
        )
    source.context.get().upsert("database", database)
    source.context.get().upsert("database_schema", schema)

    results = list(source.yield_life_cycle_data(None))

    assert results[0].left is None
    assert results[0].right.life_cycle.created.timestamp.root == CREATED_MILLISECONDS


@pytest.fixture
def history_boundary(source_and_tables, monkeypatch):
    source, _ = source_and_tables
    source.service_connection = SnowflakeConnection.model_validate(
        source.service_connection.model_dump() | {"includeTableUpdateHistory": True}
    )
    original_connect = source.engine.connect
    event_time = datetime(2026, 12, 1, 12, 0, 0, 123000, tzinfo=timezone.utc)
    event = {
        "table_name": "ORDERS",
        "table_id": 42,
        "source_created_at": CREATED.replace(tzinfo=timezone.utc),
        "current_created_at": CREATED.replace(tzinfo=timezone.utc),
        "query_id": "write-query",
        "query_text": "ALTER TABLE ORDERS ADD COLUMN ADDED INT",
        "query_type": "UPDATE",
        "execution_status": "SUCCESS",
        "start_time": event_time,
        "end_time": event_time,
        "transaction_id": 123,
        "rows_inserted": 0,
        "rows_updated": 1,
        "rows_deleted": 0,
        "objects_modified": [{"objectDomain": "Table", "objectId": 42}],
        "object_modified_by_ddl": None,
    }
    state = {
        "events": [event],
        "history_error": None,
        "transaction": {"id": 123, "state": "committed", "ended_on": event_time},
        "statements": [],
    }

    @contextmanager
    def connect():
        with original_connect() as connection:
            boundary = Mock()

            def execute(statement):
                sql = str(statement)
                state["statements"].append(sql)
                if "ACCESS_HISTORY" in sql:
                    if state["history_error"] is not None:
                        raise state["history_error"]
                    result = Mock()
                    result.mappings.return_value.fetchmany.return_value = state["events"]
                    return result
                if sql.startswith("DESCRIBE TRANSACTION"):
                    result = Mock()
                    result.mappings.return_value.first.return_value = state["transaction"]
                    return result
                return connection.execute(statement)

            boundary.execute.side_effect = execute
            yield boundary

    monkeypatch.setattr(source.engine, "connect", connect)
    return source, state, event_time


@pytest.mark.parametrize("use_access_history", [False, True])
def test_metadata_stage_emits_verified_commit_time_without_profiling(history_boundary, use_access_history):
    source, state, event_time = history_boundary
    source.service_connection.useAccessHistory = use_access_history

    records = list(source.yield_life_cycle_data(None))

    assert len(records) == 1
    assert records[0].left is None
    lifecycle = records[0].right.life_cycle
    assert lifecycle.created.timestamp.root == CREATED_MILLISECONDS
    assert lifecycle.updated.timestamp.root == int(event_time.timestamp() * 1000)
    assert any("ACCESS_HISTORY" in statement for statement in state["statements"])
    assert any(statement.startswith("DESCRIBE TRANSACTION") for statement in state["statements"])


@pytest.mark.parametrize("include_table_update_history", [None, False], ids=["omitted", "disabled"])
@pytest.mark.parametrize("use_access_history", [False, True], ids=["legacy-lineage", "access-history-lineage"])
def test_table_update_history_opt_in_skips_all_history_when_off(
    history_boundary, include_table_update_history, use_access_history
):
    source, state, _ = history_boundary
    config = source.service_connection.model_dump(exclude={"includeTableUpdateHistory"})
    config["useAccessHistory"] = use_access_history
    if include_table_update_history is not None:
        config["includeTableUpdateHistory"] = include_table_update_history
    source.service_connection = SnowflakeConnection.model_validate(config)

    first = list(source.yield_life_cycle_data(None))
    repeated = list(source.yield_life_cycle_data(None))

    assert source.service_connection.includeTableUpdateHistory is False
    for records in (first, repeated):
        assert len(records) == 1
        assert records[0].left is None
        assert records[0].right.life_cycle.created.timestamp.root == CREATED_MILLISECONDS
        assert records[0].right.life_cycle.updated is None
    assert state["statements"] == [source.get_life_cycle_query()]


def test_metadata_stage_omits_rolled_back_history(history_boundary):
    source, state, _ = history_boundary
    state["transaction"]["state"] = "rolled back"

    record = next(iter(source.yield_life_cycle_data(None))).right

    assert record.life_cycle.created.timestamp.root == CREATED_MILLISECONDS
    assert record.life_cycle.updated is None


def test_metadata_stage_emits_verified_column_change(history_boundary):
    source, state, event_time = history_boundary
    state["events"][0].update(
        {
            "query_type": "ALTER_TABLE_ADD_COLUMN",
            "transaction_id": 0,
            "objects_modified": [],
            "object_modified_by_ddl": {
                "objectDomain": "Table",
                "objectId": 42,
                "operationType": "ALTER",
                "properties": {"columns": [{"objectId": 100, "objectName": "ADDED", "subOperationType": "ADD"}]},
            },
        }
    )

    record = next(iter(source.yield_life_cycle_data(None))).right

    assert record.life_cycle.updated.timestamp.root == int(event_time.timestamp() * 1000)


def test_metadata_stage_preserves_creation_when_history_is_inaccessible(history_boundary):
    source, state, _ = history_boundary
    state["history_error"] = SQLAlchemyError("insufficient history privileges")

    records = list(source.yield_life_cycle_data(None))

    assert len(records) == 1
    assert records[0].left is None
    assert records[0].right.life_cycle.created.timestamp.root == CREATED_MILLISECONDS
    assert records[0].right.life_cycle.updated is None


def test_metadata_stage_omits_history_from_stale_alive_incarnation(history_boundary):
    source, state, _ = history_boundary
    state["events"][0]["current_created_at"] = datetime(2025, 1, 1, tzinfo=timezone.utc)

    record = next(iter(source.yield_life_cycle_data(None))).right

    assert record.life_cycle.created.timestamp.root == CREATED_MILLISECONDS
    assert record.life_cycle.updated is None
