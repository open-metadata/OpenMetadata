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

"""Verify history-derived Snowflake observations at the SQL connection boundary."""

from datetime import datetime, timedelta, timezone
from unittest.mock import MagicMock, Mock

import pytest
from sqlalchemy.engine import Engine
from sqlalchemy.exc import SQLAlchemyError

from metadata.ingestion.source.database.snowflake import lifecycle

START = datetime(2026, 12, 8, 1, tzinfo=timezone.utc)
END = START + timedelta(seconds=1)
COMMITTED = END + timedelta(seconds=5)


def history_event(**changes) -> dict[str, object]:
    values = {
        "table_name": "ORDERS",
        "table_id": 101,
        "source_created_at": START - timedelta(days=1),
        "current_created_at": START - timedelta(days=1),
        "query_id": "query-1",
        "query_type": "UPDATE",
        "query_text": "ALTER TABLE ORDERS ADD COLUMN EXTRA INT",
        "execution_status": "SUCCESS",
        "start_time": START,
        "end_time": END,
        "transaction_id": 123,
        "rows_inserted": 0,
        "rows_updated": 1,
        "rows_deleted": 0,
        "objects_modified": [{"objectDomain": "Table", "objectId": 101}],
        "object_modified_by_ddl": None,
    }
    values.update(changes)
    return values


def make_history_engine(
    history: list[dict[str, object]], transactions: dict[int, dict[str, object] | SQLAlchemyError | None]
) -> tuple[Engine, list[str]]:
    engine = MagicMock(spec=Engine)
    connection = engine.connect.return_value.__enter__.return_value
    statements: list[str] = []

    def execute(statement):
        sql = str(statement)
        statements.append(sql)
        result = Mock()
        if sql.startswith("DESCRIBE TRANSACTION "):
            description = transactions.get(int(sql.rsplit(maxsplit=1)[-1]))
            if isinstance(description, SQLAlchemyError):
                raise description
            result.mappings.return_value.first.return_value = description
        else:
            result.mappings.return_value.fetchmany.side_effect = lambda size: history[:size]
        return result

    connection.execute.side_effect = execute
    return engine, statements


def read_history(history, transactions):
    engine, statements = make_history_engine(history=history, transactions=transactions)
    values = lifecycle.read_updated_at(
        engine=engine, account_usage_schema="SNOWFLAKE.ACCOUNT_USAGE", database_name="DB", schema_name="PUBLIC"
    )
    return values, statements


def committed(transaction_id: int = 123, ended_on: datetime = COMMITTED) -> dict[str, object]:
    return {"id": transaction_id, "state": "committed", "ended_on": ended_on}


@pytest.mark.parametrize("query_type", ["INSERT", "UPDATE", "DELETE", "MERGE"])
def test_data_changes_use_verified_commit_time(query_type):
    values, _ = read_history([history_event(query_type=query_type)], {123: committed()})

    assert values == {"ORDERS": COMMITTED}


def test_commit_can_precede_query_finalization():
    commit_time = END - timedelta(milliseconds=34)

    values, _ = read_history([history_event()], {123: committed(ended_on=commit_time)})

    assert values == {"ORDERS": commit_time}


def test_latest_commit_wins_even_when_statement_order_differs():
    later_statement = history_event(
        query_id="query-2", transaction_id=456, start_time=END, end_time=END + timedelta(seconds=1)
    )

    values, _ = read_history(
        [later_statement, history_event()],
        {123: committed(), 456: committed(transaction_id=456, ended_on=END + timedelta(seconds=2))},
    )

    assert values == {"ORDERS": COMMITTED}


@pytest.mark.parametrize(
    "changes",
    [
        {"current_created_at": START - timedelta(hours=12)},
        {"current_created_at": None},
        {"source_created_at": None},
        {"source_created_at": START + timedelta(seconds=1), "current_created_at": START + timedelta(seconds=1)},
    ],
)
def test_stale_incarnations_and_unverified_current_identity_are_absent(changes):
    values, statements = read_history([history_event(**changes)], {123: committed()})

    assert values == {}
    assert not any(sql.startswith("DESCRIBE TRANSACTION ") for sql in statements)


def test_committed_row_write_counts_even_when_assigned_values_are_unchanged():
    values, _ = read_history([history_event(query_text="UPDATE ORDERS SET V=V")], {123: committed()})

    assert values == {"ORDERS": COMMITTED}


@pytest.mark.parametrize(
    "description",
    [
        None,
        {"id": 123, "state": "rolled back", "ended_on": COMMITTED},
        {"id": 123, "state": "running", "ended_on": None},
        {"id": 456, "state": "committed", "ended_on": COMMITTED},
        {"id": 123, "state": "committed", "ended_on": START - timedelta(seconds=1)},
        {"id": 123, "state": "committed", "ended_on": COMMITTED.replace(tzinfo=None)},
        {"id": 123, "state": "committed", "ended_on": None},
        SQLAlchemyError("insufficient privileges"),
    ],
)
def test_unverified_transaction_does_not_emit_update(description):
    values, _ = read_history([history_event()], {123: description})

    assert values == {}


@pytest.mark.parametrize(
    "changes",
    [
        {"execution_status": "FAIL"},
        {"query_type": "SELECT"},
        {"rows_updated": 0},
        {"rows_updated": None, "rows_inserted": None, "rows_deleted": None},
        {"transaction_id": 0},
        {"transaction_id": None},
        {"transaction_id": 2**63},
        {"transaction_id": "123; DROP TABLE ORDERS"},
        {"objects_modified": []},
        {"objects_modified": [{"objectDomain": "Table", "objectId": 102}]},
        {"objects_modified": [{"objectDomain": "View", "objectId": 101}]},
        {"objects_modified": [{"objectDomain": "Table", "objectId": 101}, {"objectDomain": "Table", "objectId": 102}]},
        {"objects_modified": "TRUNCATED"},
        {"end_time": END.replace(tzinfo=None)},
        {"end_time": START - timedelta(seconds=1)},
    ],
)
def test_nonqualifying_history_does_not_emit_or_describe(changes):
    values, statements = read_history([history_event(**changes)], {123: committed()})

    assert values == {}
    assert not any(sql.startswith("DESCRIBE TRANSACTION ") for sql in statements)


@pytest.mark.parametrize(
    "columns",
    [
        [{"objectId": 201, "objectName": "EXTRA", "subOperationType": "ADD"}],
        [{"objectId": 201, "objectName": "EXTRA", "subOperationType": "DROP"}],
        {"EXTRA": {"objectId": {"value": 201}, "subOperationType": "ADD"}},
    ],
)
@pytest.mark.parametrize("query_type", ["ALTER", "ALTER_TABLE", "ALTER_TABLE_ADD_COLUMN", "ALTER_TABLE_DROP_COLUMN"])
def test_structural_column_changes_use_successful_ddl_end(columns, query_type):
    event = history_event(
        query_type=query_type,
        transaction_id=0,
        objects_modified=[],
        object_modified_by_ddl={
            "objectDomain": "Table",
            "objectId": 101,
            "operationType": "ALTER",
            "properties": {"columns": columns},
        },
    )

    values, statements = read_history([event], {})

    assert values == {"ORDERS": END}
    assert len(statements) == 1


@pytest.mark.parametrize(
    "properties",
    [
        {},
        {"comment": {"value": "a new description"}},
        {"dataRetentionTimeInDays": {"value": 7}},
        {"columns": [{"objectId": 201, "objectName": "EXTRA", "subOperationType": "ALTER", "comment": "text"}]},
        {"columns": [{"objectId": 201, "objectName": "EXTRA"}]},
        {"columns": [{"objectId": -1, "objectName": "TRUNCATED", "subOperationType": "ADD"}]},
        {"columns": "TRUNCATED"},
    ],
)
def test_metadata_only_or_unproven_ddl_is_absent(properties):
    event = history_event(
        query_type="ALTER_TABLE",
        objects_modified=[],
        object_modified_by_ddl={
            "objectDomain": "Table",
            "objectId": 101,
            "operationType": "ALTER",
            "properties": properties,
        },
    )

    values, _ = read_history([event], {})

    assert values == {}


@pytest.mark.parametrize(
    "changes",
    [
        {"objectDomain": "View"},
        {"objectId": 102},
        {"operationType": "REPLACE"},
        {"operationType": "SHOW"},
    ],
)
def test_structural_evidence_requires_the_current_table_and_alter(changes):
    ddl = {
        "objectDomain": "Table",
        "objectId": 101,
        "operationType": "ALTER",
        "properties": {"columns": [{"objectId": 201, "objectName": "EXTRA", "subOperationType": "ADD"}]},
    }
    ddl.update(changes)

    values, _ = read_history([history_event(query_type="ALTER_TABLE_ADD_COLUMN", object_modified_by_ddl=ddl)], {})

    assert values == {}


def test_json_payloads_from_snowflake_connector_are_supported():
    values, _ = read_history(
        [history_event(objects_modified='[{"objectDomain":"Table","objectId":101}]')], {123: committed()}
    )

    assert values == {"ORDERS": COMMITTED}


def test_json_null_optional_ddl_does_not_hide_data_change():
    values, _ = read_history([history_event(object_modified_by_ddl="null")], {123: committed()})

    assert values == {"ORDERS": COMMITTED}


def test_json_null_modified_objects_does_not_hide_structural_change():
    event = history_event(
        query_type="ALTER_TABLE_ADD_COLUMN",
        objects_modified="null",
        object_modified_by_ddl={
            "objectDomain": "Table",
            "objectId": 101,
            "operationType": "ALTER",
            "properties": {"columns": [{"objectId": 201, "objectName": "EXTRA", "subOperationType": "ADD"}]},
        },
    )

    values, _ = read_history([event], {})

    assert values == {"ORDERS": END}


@pytest.mark.parametrize(
    "query_text",
    [
        None,
        "ALTER TABLE ORDERS ADD COLUMN IF NOT EXISTS EXTRA INT",
        "ALTER TABLE ORDERS DROP COLUMN if exists EXTRA",
        'ALTER TABLE ORDERS ADD COLUMN "IF" INT',
        "ALTER TABLE ORDERS ADD COLUMN EXTRA INT /* IF anything */",
    ],
)
def test_conditional_or_unknown_ddl_is_not_assumed_to_change_columns(query_text):
    event = history_event(
        query_type="ALTER_TABLE_ADD_COLUMN",
        query_text=query_text,
        object_modified_by_ddl={
            "objectDomain": "Table",
            "objectId": 101,
            "operationType": "ALTER",
            "properties": {"columns": [{"objectId": 201, "objectName": "EXTRA", "subOperationType": "ADD"}]},
        },
    )

    values, _ = read_history([event], {})

    assert values == {}


def test_json_ddl_payload_from_snowflake_connector_is_supported():
    values, _ = read_history(
        [
            history_event(
                query_type="ALTER_TABLE_ADD_COLUMN",
                objects_modified="[]",
                object_modified_by_ddl='{"objectDomain":"Table","objectId":101,"operationType":"ALTER","properties":{"columns":[{"objectId":201,"objectName":"EXTRA","subOperationType":"ADD"}]}}',
            )
        ],
        {},
    )

    assert values == {"ORDERS": END}


def test_reader_does_not_hide_programming_errors():
    engine = MagicMock(spec=Engine)
    engine.connect.return_value.__enter__.return_value.execute.side_effect = RuntimeError("broken adapter")

    with pytest.raises(RuntimeError, match="broken adapter"):
        lifecycle.read_updated_at(engine, "SNOWFLAKE.ACCOUNT_USAGE", "DB", "PUBLIC")


def test_transaction_descriptions_cache_successes_and_misses():
    events = [history_event(query_id=f"query-{index}") for index in range(3)]

    values, statements = read_history(events, {123: committed()})

    assert values == {"ORDERS": COMMITTED}
    assert statements.count("DESCRIBE TRANSACTION 123") == 1

    values, statements = read_history(events, {123: SQLAlchemyError("unavailable")})

    assert values == {}
    assert statements.count("DESCRIBE TRANSACTION 123") == 1


def test_excess_history_is_not_partially_published(monkeypatch):
    monkeypatch.setattr(lifecycle, "MAX_HISTORY_ROWS", 2)

    values, statements = read_history([history_event()] * 3, {123: committed()})

    assert values == {}
    assert len(statements) == 1


def test_transaction_budget_preserves_verified_observations(monkeypatch):
    monkeypatch.setattr(lifecycle, "MAX_TRANSACTION_DESCRIPTIONS", 1)
    events = [history_event(), history_event(table_name="OTHER", transaction_id=456)]

    values, statements = read_history(events, {123: committed(), 456: committed(transaction_id=456)})

    assert values == {"ORDERS": COMMITTED}
    assert statements.count("DESCRIBE TRANSACTION 123") == 1
    assert "DESCRIBE TRANSACTION 456" not in statements


def test_history_permission_failure_is_an_absent_observation():
    engine = MagicMock(spec=Engine)
    engine.connect.return_value.__enter__.return_value.execute.side_effect = SQLAlchemyError("access denied")

    assert lifecycle.read_updated_at(engine, "SNOWFLAKE.ACCOUNT_USAGE", "DB", "PUBLIC") == {}


def test_query_quotes_configured_schema_and_literals():
    query = lifecycle.get_lifecycle_history_query('CUSTOM_DB."custom usage"', "O'BRIEN", "back\\slash")

    assert '"CUSTOM_DB"."custom usage".ACCESS_HISTORY' in query
    assert '"CUSTOM_DB"."custom usage".QUERY_HISTORY' in query
    assert "'O''BRIEN'" in query
    assert "'back\\\\slash'" in query
    assert "LAST_ALTERED" not in query
    assert "LAST_DDL" not in query
    assert "LIMIT 10001" in query


def test_query_checks_current_information_schema_identity():
    query = lifecycle.get_lifecycle_history_query("SNOWFLAKE.ACCOUNT_USAGE", "database.with.dots", "PUBLIC")

    assert '"database.with.dots".INFORMATION_SCHEMA.TABLES' in query
    assert "t.CREATED = current_tables.CREATED" in query
    assert 't.CREATED AS "source_created_at"' in query
    assert 'current_tables.CREATED AS "current_created_at"' in query
