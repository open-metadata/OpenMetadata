from datetime import datetime, timedelta, timezone
from unittest.mock import MagicMock, Mock, create_autospec, patch

import pytest
from sqlalchemy.engine.result import IteratorResult, SimpleResultMetaData
from sqlalchemy.orm import Session
from sqlalchemy.sql import coercions, roles

from metadata.generated.schema.entity.data.table import (
    DmlOperationType,
    Table,
    TableType,
)
from metadata.generated.schema.entity.services.connections.database.snowflakeConnection import (
    SnowflakeConnection,
)
from metadata.ingestion.source.database.snowflake.models import (
    SnowflakeDynamicTableRefreshEntry,
    SnowflakeQueryLogEntry,
)
from metadata.profiler.metrics.system.snowflake.system import (
    PUBLIC_SCHEMA,
    SnowflakeSystemMetricsComputer,
    SnowflakeTableResovler,
    _cache,
    _parse_query,
)
from metadata.profiler.metrics.system.system import SystemMetricsWindow
from metadata.utils.profiler_utils import get_identifiers_from_string

WINDOW = SystemMetricsWindow.for_run(datetime(2024, 1, 1, tzinfo=timezone.utc), 2)


@pytest.mark.parametrize(
    "schema_name, expected_search_paths",
    [
        ("test_schema", "[db.test_schema.test_table] OR [db.PUBLIC.test_table]"),
        (PUBLIC_SCHEMA, "[db.PUBLIC.test_table]"),
        (None, "[db.PUBLIC.test_table]"),
    ],
)
@pytest.mark.parametrize(
    "existing_tables",
    [
        ["db.test_schema.test_table", "db.PUBLIC.test_table"],
        ["db.test_schema.test_table"],
        ["db.PUBLIC.test_table"],
        [],
    ],
)
def test_resolve_snoflake_fqn(schema_name, expected_search_paths, existing_tables):
    def expected_result(schema_name, existing_tables):
        if len(existing_tables) == 0:
            return RuntimeError
        if schema_name == "test_schema":
            if "db.test_schema.test_table" in existing_tables:
                return "db", "test_schema", "test_table"
            if "db.PUBLIC.test_table" in existing_tables:
                return "db", PUBLIC_SCHEMA, "test_table"
        if schema_name in [None, PUBLIC_SCHEMA] and "db.PUBLIC.test_table" in existing_tables:
            return "db", PUBLIC_SCHEMA, "test_table"
        return RuntimeError

    resolver = SnowflakeTableResovler(Mock())

    def mock_show_tables(_, schema, table):  # noqa: RET503
        for t in existing_tables:
            if t == f"db.{schema}.{table}":
                return True

    resolver.show_tables = mock_show_tables
    expected = expected_result(schema_name, existing_tables)
    if expected == RuntimeError:  # noqa: E721
        with pytest.raises(expected) as exc_info:
            resolver.resolve_implicit_fqn("db", schema_name, "test_table")
        assert str(exc_info.value) == f"Could not find the table {expected_search_paths}."
    else:
        result = resolver.resolve_implicit_fqn("db", schema_name, "test_table")
        assert result == expected


@pytest.mark.parametrize("context_database", [None, "context_db"])
@pytest.mark.parametrize("context_schema", [None, "context_schema", PUBLIC_SCHEMA])
@pytest.mark.parametrize(
    "identifier",
    [
        "",
        "test_table",
        "id_schema.test_table",
        "PUBLIC.test_table",
        "id_db.test_schema.test_table",
        "id_db.PUBLIC.test_table",
    ],
)
@pytest.mark.parametrize(
    "resolved_schema",
    [
        PUBLIC_SCHEMA,
        "context_schema",
        RuntimeError("could not resolve schema"),
    ],
)
def test_get_identifiers(
    context_database,
    context_schema,
    identifier,
    resolved_schema,
):
    def expected_result():
        if identifier == "":
            return RuntimeError("Could not extract the table name.")
        db, id_schema, table = get_identifiers_from_string(identifier.upper())
        if db is None and context_database is None:
            return RuntimeError("Could not resolve database name.")
        if id_schema is None and isinstance(resolved_schema, RuntimeError):
            return RuntimeError("could not resolve schema")
        return (
            (db or context_database),
            (id_schema or resolved_schema or context_schema),
            table,
        )

    resolver = SnowflakeTableResovler(Mock())
    if isinstance(resolved_schema, RuntimeError):
        resolver.resolve_implicit_fqn = MagicMock(side_effect=resolved_schema)
    else:
        resolver.resolve_implicit_fqn = MagicMock(return_value=(context_database, resolved_schema, identifier.upper()))

    expected_value = expected_result()
    if isinstance(expected_value, RuntimeError):
        with pytest.raises(type(expected_value), match=str(expected_value)) as e:  # noqa: F841
            resolver.resolve_snowflake_fqn(context_database, context_schema, identifier)
    else:
        assert expected_value == resolver.resolve_snowflake_fqn(context_database, context_schema, identifier)


def show_tables_session(rows):
    """Build a session double that applies SQLAlchemy 2.x statement coercion and yields rows."""

    class _Session:
        def execute(self, statement):
            coercions.expect(roles.StatementRole, statement)
            metadata = SimpleResultMetaData(["created_on", "name", "database_name", "schema_name"])
            return IteratorResult(metadata, iter(rows))

    return _Session()


def show_tables_row(name):
    return ("2026-07-20 00:00:00", name, "MY_DB", "MY_SCHEMA")


@pytest.mark.parametrize("first_exists", [True, False])
def test_table_exists_distinguishes_dotted_database_and_schema_names(first_exists):
    session = Mock()
    rows = [show_tables_row("T")]
    session.execute.return_value.fetchall.side_effect = [rows, []] if first_exists else [[], rows]
    resolver = SnowflakeTableResovler(session)

    assert resolver.table_exists("A.B", "C", "T") is first_exists
    assert resolver.table_exists("A", "B.C", "T") is (not first_exists)


def test_show_tables_statement_is_accepted_by_sqlalchemy_2x():
    resolver = SnowflakeTableResovler(show_tables_session([show_tables_row("MY_TABLE")]))

    assert resolver.show_tables("MY_DB", "MY_SCHEMA", "MY_TABLE")[1] == "MY_TABLE"


def test_show_tables_matches_uppercase_stored_identifiers():
    resolver = SnowflakeTableResovler(show_tables_session([show_tables_row("MY_TABLE")]))

    assert resolver.resolve_snowflake_fqn("MY_DB", "MY_SCHEMA", "my_table") == ("MY_DB", "MY_SCHEMA", "MY_TABLE")


def test_show_tables_skips_rows_matched_only_by_like_wildcards():
    rows = [show_tables_row("MYATABLE"), show_tables_row("My_Table"), show_tables_row("MY_TABLE")]
    resolver = SnowflakeTableResovler(show_tables_session(rows))

    assert resolver.show_tables("MY_DB", "MY_SCHEMA", "MY_TABLE")[1] == "MY_TABLE"


def test_resolve_implicit_fqn_checks_later_pages_before_public():
    first_page = [show_tables_row(f"A{i:03}Z") for i in range(100)]
    exact_match = [show_tables_row("A___Z")]

    def execute(statement):
        sql = str(statement)
        if '"PUBLIC"' in sql or sql.endswith(" FROM 'A099Z'"):
            return show_tables_session(exact_match).execute(statement)
        return show_tables_session(first_page).execute(statement)

    resolver = SnowflakeTableResovler(Mock(execute=execute))

    assert resolver.resolve_implicit_fqn("MY_DB", "MY_SCHEMA", "A___Z") == ("MY_DB", "MY_SCHEMA", "A___Z")


def test_show_tables_returns_none_when_only_wildcard_matches_exist():
    resolver = SnowflakeTableResovler(show_tables_session([show_tables_row("MYATABLE")]))

    assert resolver.show_tables("MY_DB", "MY_SCHEMA", "MY_TABLE") is None


class TestSnowflakeSystemMetricsComputerDynamicTable:
    """Test class for dynamic table system metrics"""

    @pytest.fixture
    def mock_runner(self):
        runner = Mock()
        runner.table_name = "test_dynamic_table"
        runner.schema_name = "test_schema"
        mock_bind = Mock()
        mock_bind.url.database = "test_db"
        runner.session.get_bind.return_value = mock_bind
        return runner

    @pytest.fixture
    def mock_session(self):
        return Mock()

    @pytest.fixture
    def mock_service_connection_config(self):
        config = Mock(spec=SnowflakeConnection)
        config.accountUsageSchema = "SNOWFLAKE.ACCOUNT_USAGE"
        return config

    @pytest.fixture
    def dynamic_table_entity(self):
        entity = Mock(spec=Table)
        entity.tableType = TableType.Dynamic
        return entity

    @pytest.fixture
    def regular_table_entity(self):
        entity = Mock(spec=Table)
        entity.tableType = TableType.Regular
        return entity

    def test_is_dynamic_table_true(
        self,
        mock_session,
        mock_runner,
        mock_service_connection_config,
        dynamic_table_entity,
    ):
        computer = SnowflakeSystemMetricsComputer(
            window=WINDOW,
            session=mock_session,
            runner=mock_runner,
            service_connection_config=mock_service_connection_config,
            table_entity=dynamic_table_entity,
        )
        assert computer.is_dynamic_table is True

    def test_is_dynamic_table_false(
        self,
        mock_session,
        mock_runner,
        mock_service_connection_config,
        regular_table_entity,
    ):
        computer = SnowflakeSystemMetricsComputer(
            window=WINDOW,
            session=mock_session,
            runner=mock_runner,
            service_connection_config=mock_service_connection_config,
            table_entity=regular_table_entity,
        )
        assert computer.is_dynamic_table is False

    def test_get_dynamic_table_system_profile_inserts(
        self,
        mock_session,
        mock_runner,
        mock_service_connection_config,
        dynamic_table_entity,
    ):
        computer = SnowflakeSystemMetricsComputer(
            window=WINDOW,
            session=mock_session,
            runner=mock_runner,
            service_connection_config=mock_service_connection_config,
            table_entity=dynamic_table_entity,
        )

        mock_entries = [
            SnowflakeDynamicTableRefreshEntry(
                table_name="test_dynamic_table",
                start_time=datetime(2024, 1, 1, 12, 0, 0),
                rows_inserted=100,
                rows_updated=0,
                rows_deleted=0,
            ),
            SnowflakeDynamicTableRefreshEntry(
                table_name="test_dynamic_table",
                start_time=datetime(2024, 1, 1, 13, 0, 0),
                rows_inserted=50,
                rows_updated=10,
                rows_deleted=5,
            ),
        ]

        with patch.object(computer, "_get_dynamic_table_refresh_entries", return_value=mock_entries):
            result = computer.get_inserts()

        assert len(result) == 2
        assert result[0].operation == DmlOperationType.INSERT
        assert result[0].rowsAffected == 100
        assert result[1].rowsAffected == 50

    def test_get_dynamic_table_system_profile_updates(
        self,
        mock_session,
        mock_runner,
        mock_service_connection_config,
        dynamic_table_entity,
    ):
        computer = SnowflakeSystemMetricsComputer(
            window=WINDOW,
            session=mock_session,
            runner=mock_runner,
            service_connection_config=mock_service_connection_config,
            table_entity=dynamic_table_entity,
        )

        mock_entries = [
            SnowflakeDynamicTableRefreshEntry(
                table_name="test_dynamic_table",
                start_time=datetime(2024, 1, 1, 12, 0, 0),
                rows_inserted=100,
                rows_updated=25,
                rows_deleted=0,
            ),
        ]

        with patch.object(computer, "_get_dynamic_table_refresh_entries", return_value=mock_entries):
            result = computer.get_updates()

        assert len(result) == 1
        assert result[0].operation == DmlOperationType.UPDATE
        assert result[0].rowsAffected == 25

    def test_get_dynamic_table_system_profile_deletes(
        self,
        mock_session,
        mock_runner,
        mock_service_connection_config,
        dynamic_table_entity,
    ):
        computer = SnowflakeSystemMetricsComputer(
            window=WINDOW,
            session=mock_session,
            runner=mock_runner,
            service_connection_config=mock_service_connection_config,
            table_entity=dynamic_table_entity,
        )

        mock_entries = [
            SnowflakeDynamicTableRefreshEntry(
                table_name="test_dynamic_table",
                start_time=datetime(2024, 1, 1, 12, 0, 0),
                rows_inserted=0,
                rows_updated=0,
                rows_deleted=15,
            ),
        ]

        with patch.object(computer, "_get_dynamic_table_refresh_entries", return_value=mock_entries):
            result = computer.get_deletes()

        assert len(result) == 1
        assert result[0].operation == DmlOperationType.DELETE
        assert result[0].rowsAffected == 15

    def test_get_dynamic_table_filters_zero_rows(
        self,
        mock_session,
        mock_runner,
        mock_service_connection_config,
        dynamic_table_entity,
    ):
        computer = SnowflakeSystemMetricsComputer(
            window=WINDOW,
            session=mock_session,
            runner=mock_runner,
            service_connection_config=mock_service_connection_config,
            table_entity=dynamic_table_entity,
        )

        mock_entries = [
            SnowflakeDynamicTableRefreshEntry(
                table_name="test_dynamic_table",
                start_time=datetime(2024, 1, 1, 12, 0, 0),
                rows_inserted=0,
                rows_updated=0,
                rows_deleted=0,
            ),
        ]

        with patch.object(computer, "_get_dynamic_table_refresh_entries", return_value=mock_entries):
            inserts = computer.get_inserts()
            updates = computer.get_updates()
            deletes = computer.get_deletes()

        assert len(inserts) == 0
        assert len(updates) == 0
        assert len(deletes) == 0

    def test_get_dynamic_table_filters_by_table_name(
        self,
        mock_session,
        mock_runner,
        mock_service_connection_config,
        dynamic_table_entity,
    ):
        computer = SnowflakeSystemMetricsComputer(
            window=WINDOW,
            session=mock_session,
            runner=mock_runner,
            service_connection_config=mock_service_connection_config,
            table_entity=dynamic_table_entity,
        )

        mock_entries = [
            SnowflakeDynamicTableRefreshEntry(
                table_name="other_table",
                start_time=datetime(2024, 1, 1, 12, 0, 0),
                rows_inserted=100,
                rows_updated=50,
                rows_deleted=25,
            ),
            SnowflakeDynamicTableRefreshEntry(
                table_name="test_dynamic_table",
                start_time=datetime(2024, 1, 1, 13, 0, 0),
                rows_inserted=10,
                rows_updated=5,
                rows_deleted=2,
            ),
        ]

        with patch.object(computer, "_get_dynamic_table_refresh_entries", return_value=mock_entries):
            inserts = computer.get_inserts()

        assert len(inserts) == 1
        assert inserts[0].rowsAffected == 10


def test_it_turns_sql_alchemy_response_to_snowflake_query_log_entries() -> None:
    start_time = datetime.now()

    session = create_autospec(Session, instance=True)

    # Set up test data
    row_metadata = SimpleResultMetaData(
        [
            "query_id",
            "query_text",
            "query_type",
            "start_time",
            "database_name",
            "schema_name",
            "rows_inserted",
            "rows_updated",
            "rows_deleted",
        ]
    )
    result = IteratorResult(
        row_metadata,
        iter(
            [
                (
                    "1",
                    "INSERT INTO Foo (c, b) VALUES (1, 2), (2, 3)",
                    "INSERT",
                    start_time,
                    "TEST",
                    "TEST_SCHEMA",
                    2,
                    0,
                    0,
                ),
                (
                    "2",
                    "DELETE FROM Foo WHERE c = 1",
                    "DELETE",
                    start_time + timedelta(hours=1),
                    "TEST",
                    "TEST_SCHEMA",
                    0,
                    0,
                    1,
                ),
                (
                    "3",
                    "UPDATE Foo SET b = 5",
                    "UPDATE",
                    start_time + timedelta(hours=2),
                    "TEST",
                    "TEST_SCHEMA",
                    0,
                    1,
                    0,
                ),
            ]
        ),
    )
    session.execute.return_value = result

    # Mock connection
    snowflake_connection = SnowflakeConnection.model_construct(accountUsageSchema="SNOWFLAKE.ACCOUNT_USAGE")

    queries = SnowflakeQueryLogEntry.get_for_table(
        session=session,
        tablename="Foo",
        service_connection_config=snowflake_connection,
    )

    assert queries == [
        SnowflakeQueryLogEntry(
            query_id="1",
            query_text="INSERT INTO Foo (c, b) VALUES (1, 2), (2, 3)",
            query_type="INSERT",
            start_time=start_time,
            database_name="TEST",
            schema_name="TEST_SCHEMA",
            rows_inserted=2,
            rows_updated=0,
            rows_deleted=0,
        ),
        SnowflakeQueryLogEntry(
            query_id="2",
            query_text="DELETE FROM Foo WHERE c = 1",
            query_type="DELETE",
            start_time=start_time + timedelta(hours=1),
            database_name="TEST",
            schema_name="TEST_SCHEMA",
            rows_inserted=0,
            rows_updated=0,
            rows_deleted=1,
        ),
        SnowflakeQueryLogEntry(
            query_id="3",
            query_text="UPDATE Foo SET b = 5",
            query_type="UPDATE",
            start_time=start_time + timedelta(hours=2),
            database_name="TEST",
            schema_name="TEST_SCHEMA",
            rows_inserted=0,
            rows_updated=1,
            rows_deleted=0,
        ),
    ]


@pytest.fixture
def isolated_parse_query_cache():
    _cache.clear()
    yield
    _cache.clear()


def test_it_turns_sql_alchemy_response_to_snowflake_dynamic_table_refresh_entries() -> None:
    """Regression test for the SQLAlchemy 2.x Row parsing bug.

    ``SnowflakeDynamicTableRefreshEntry.get_for_table`` built the dict for each
    row with ``ExtendedDict(r)`` which, under SQLAlchemy 2.x, iterates a ``Row``
    as positional *values* rather than key/value pairs and raises ``ValueError``.
    It must use ``ExtendedDict(r._asdict())``-the same fix already applied to the
    sibling ``SnowflakeQueryLogEntry.get_for_table``.

    The columns below match ``SNOWFLAKE_DYNAMIC_TABLE_REFRESH_HISTORY_QUERY``,
    which returns ``TABLE_NAME``, ``START_TIME``, ``ROWS_INSERTED`` and
    ``ROWS_DELETED`` (there is no ``ROWS_UPDATED`` column, so the optional
    ``rows_updated`` field resolves to ``None``).
    """
    start_time = datetime.now()

    session = create_autospec(Session, instance=True)

    row_metadata = SimpleResultMetaData(
        [
            "TABLE_NAME",
            "START_TIME",
            "ROWS_INSERTED",
            "ROWS_DELETED",
        ]
    )
    result = IteratorResult(
        row_metadata,
        iter(
            [
                (
                    "test_dynamic_table",
                    start_time,
                    100,
                    0,
                ),
                (
                    "test_dynamic_table",
                    start_time + timedelta(hours=1),
                    0,
                    15,
                ),
                (
                    "other_dynamic_table",
                    start_time + timedelta(hours=2),
                    50,
                    5,
                ),
            ]
        ),
    )
    session.execute.return_value = result

    snowflake_connection = SnowflakeConnection.model_construct(accountUsageSchema="SNOWFLAKE.ACCOUNT_USAGE")

    entries = SnowflakeDynamicTableRefreshEntry.get_for_table(
        session=session,
        tablename="test_dynamic_table",
        service_connection_config=snowflake_connection,
    )

    assert entries == [
        SnowflakeDynamicTableRefreshEntry(
            table_name="test_dynamic_table",
            start_time=start_time,
            rows_inserted=100,
            rows_updated=None,
            rows_deleted=0,
        ),
        SnowflakeDynamicTableRefreshEntry(
            table_name="test_dynamic_table",
            start_time=start_time + timedelta(hours=1),
            rows_inserted=0,
            rows_updated=None,
            rows_deleted=15,
        ),
        SnowflakeDynamicTableRefreshEntry(
            table_name="other_dynamic_table",
            start_time=start_time + timedelta(hours=2),
            rows_inserted=50,
            rows_updated=None,
            rows_deleted=5,
        ),
    ]


@pytest.mark.parametrize(
    "query, expected_identifier",
    [
        # --- Existing working cases (no leading whitespace/comments) ---
        (
            "INSERT INTO my_schema.my_table (col1) VALUES (1)",
            "my_schema.my_table",
        ),
        (
            "INSERT OVERWRITE INTO my_schema.my_table SELECT * FROM src",
            "my_schema.my_table",
        ),
        (
            "UPDATE my_db.my_schema.my_table SET col1 = 1 WHERE id = 2",
            "my_db.my_schema.my_table",
        ),
        (
            "MERGE INTO target_table USING source ON target_table.id = source.id WHEN MATCHED THEN UPDATE SET col = source.col",
            "target_table",
        ),
        (
            "DELETE FROM my_table WHERE id = 1",
            "my_table",
        ),
        (
            "INSERT INTO IDENTIFIER('MY_DB.MY_SCHEMA.MY_TABLE') SELECT * FROM src",
            "MY_DB.MY_SCHEMA.MY_TABLE",
        ),
        # --- Leading whitespace ---
        (
            "  INSERT INTO my_schema.my_table (col1) VALUES (1)",
            "my_schema.my_table",
        ),
        (
            "\tINSERT INTO my_schema.my_table (col1) VALUES (1)",
            "my_schema.my_table",
        ),
        (
            "\n\nDELETE FROM my_table WHERE id = 1",
            "my_table",
        ),
        (
            "   UPDATE my_table SET col = 1 WHERE id = 2",
            "my_table",
        ),
        # --- Leading single-line SQL comments ---
        (
            "-- populate staging table\nINSERT INTO staging.my_table SELECT * FROM raw",
            "staging.my_table",
        ),
        (
            "-- first comment\n-- second comment\nDELETE FROM my_schema.my_table WHERE expired = TRUE",
            "my_schema.my_table",
        ),
        (
            "  -- comment with leading spaces\n  UPDATE my_table SET col = 1",
            "my_table",
        ),
        # --- Leading multi-line SQL comments ---
        (
            "/* batch load */\nINSERT INTO my_table SELECT * FROM src",
            "my_table",
        ),
        (
            "/* first comment */\n/* second comment */\nDELETE FROM my_table WHERE id = 1",
            "my_table",
        ),
        (
            "/* multi\n   line\n   comment */\nMERGE INTO my_table USING src ON my_table.id = src.id WHEN MATCHED THEN UPDATE SET col = src.col",
            "my_table",
        ),
        # --- Non-DML queries return None ---
        (
            "SELECT * FROM my_table",
            None,
        ),
        (
            "  SELECT * FROM my_table",
            None,
        ),
        (
            "-- a comment\nSELECT col FROM my_table WHERE id = 1",
            None,
        ),
        # --- Comment bodies with DML must NOT affect parsing ---
        (
            "-- INSERT INTO old_table VALUES (1)\nINSERT INTO new_table VALUES (2)",
            "new_table",
        ),
        (
            "-- DELETE FROM wrong_table\nUPDATE real_table SET col = 1 WHERE id = 2",
            "real_table",
        ),
        (
            "/* INSERT INTO wrong_table VALUES (1) */\nINSERT INTO new_table VALUES (2)",
            "new_table",
        ),
        (
            "/* UPDATE wrong_table SET col = 0 */\nDELETE FROM real_table WHERE id = 1",
            "real_table",
        ),
        (
            "/* this was the old approach:\n   INSERT INTO legacy_table SELECT * FROM raw\n*/\nINSERT INTO current_table SELECT * FROM raw",
            "current_table",
        ),
        # --- Terminator cases: semicolon and end-of-string ---
        (
            "DELETE FROM my_table",
            "my_table",
        ),
        (
            "INSERT INTO my_schema.my_table;",
            "my_schema.my_table",
        ),
        (
            "DELETE FROM my_table; SELECT * FROM rest",
            "my_table",
        ),
        # --- Trailing parenthesised column list stripped ---
        (
            "INSERT INTO my_table(col1) VALUES (1)",
            "my_table",
        ),
        (
            "INSERT INTO my_table(col1, col2) VALUES (1, 2)",
            "my_table",
        ),
        (
            "UPDATE my_schema.my_table(col1) SET col1 = 1 WHERE id = 2",
            "my_schema.my_table",
        ),
        # --- Quoted identifiers are not truncated ---
        ('INSERT INTO "sales-orders" VALUES (1)', '"sales-orders"'),
        ('UPDATE "sales orders" SET x=1', '"sales orders"'),
        (
            """DELETE FROM IDENTIFIER('db."sales data"."old-orders"') WHERE id = 1""",
            'db."sales data"."old-orders"',
        ),
        (
            'INSERT INTO "my(table)" VALUES (1)',
            '"my(table)"',
        ),
        (
            'UPDATE "my_schema"."my(table)"(col1) SET col1 = 1',
            '"my_schema"."my(table)"',
        ),
        # --- Block comments inside qualified identifiers ---
        (
            "UPDATE S/* note */.T SET x=1",
            "S.T",
        ),
        (
            "INSERT INTO my_schema./*inline*/my_table VALUES (1)",
            "my_schema.my_table",
        ),
        (
            "DELETE FROM db./*comment*/schema./*comment*/my_table WHERE id = 1",
            "db.schema.my_table",
        ),
        # --- None / empty input ---
        (None, None),
        ("", None),
    ],
)
def test_parse_query(query, expected_identifier, isolated_parse_query_cache):
    result = _parse_query(query)
    assert result == expected_identifier


def test_show_tables_escapes_untrusted_names():
    """Names parsed from the query history are untrusted: a single quote and a
    backslash are escaped in the LIKE literal, a double quote in the identifiers."""
    session = MagicMock()
    session.execute.return_value.fetchall.return_value = []
    resolver = SnowflakeTableResovler(session)

    resolver.show_tables('my"db', 'my"schema', "it's\\")

    assert str(session.execute.call_args[0][0]) == (
        'SHOW TABLES LIKE \'it\'\'s\\\\\' IN SCHEMA "my""db"."my""schema" LIMIT 100'
    )
