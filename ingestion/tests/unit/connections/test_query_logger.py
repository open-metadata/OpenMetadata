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
Tests for ``QueryLogger`` operation-type classification and its wiring under the
query-comment header listener.

Regression for the bug where every source DB query was recorded under
``operation='/*'``: SQLAlchemy delivers the *modified* statement to
``after_cursor_execute`` (after ``inject_query_header`` prepended the
``/* {"app": "OpenMetadata", ...} */`` comment), so classifying the event
``statement`` returned ``/*`` instead of ``SELECT``/``INSERT``/etc.
"""

import threading
from functools import partial
from types import SimpleNamespace

import pytest
from sqlalchemy import text

from metadata.generated.schema.entity.services.connections.database.common.basicAuth import (
    BasicAuth,
)
from metadata.generated.schema.entity.services.connections.database.mysqlConnection import (
    MysqlConnection,
)
from metadata.ingestion.connections.builders import create_generic_db_connection
from metadata.ingestion.connections.headers import inject_query_header_by_conn
from metadata.ingestion.connections.query_logger import (
    QueryLogger,
    attach_query_tracker,
)
from metadata.utils.operation_metrics import OperationMetricsState
from metadata.utils.singleton import Singleton

# The header ``inject_query_header`` prepends to every statement by default
# (``render_query_header`` in headers.py).
OM_HEADER = '/* {"app": "OpenMetadata", "version": "1.9.0.0.dev0"} */'


@pytest.fixture(autouse=True)
def wait_for_thread_start(monkeypatch):
    # ``OperationMetricsState`` starts a background worker thread; avoid filelock's
    # Python <3.12 tracing race (see tests/unit/metadata/utils/test_operation_metrics.py).
    class ReadyThread(threading.Thread):
        def start(self):
            ready = threading.Event()
            run = self.run

            def run_when_ready():
                ready.set()
                run()

            self.run = run_when_ready
            super().start()
            assert ready.wait(timeout=10), f"Thread {self.name} did not initialize"

    monkeypatch.setattr(threading, "Thread", ReadyThread)


def _stop_metrics_worker():
    """Stop the background worker on any live ``OperationMetricsState``.

    ``Singleton.clear_all`` drops the instance from the registry but leaves its
    daemon worker thread and ``atexit`` callback referencing the old instance, so
    each test that records metrics would leak a worker until pytest exits. Shut
    the worker down explicitly before clearing the singleton.
    """
    instance = Singleton._instances.get(OperationMetricsState)
    if instance is not None:
        instance._shutdown_worker()


@pytest.fixture(autouse=True)
def reset_metrics():
    """The query logger records into the ``OperationMetricsState`` singleton."""
    _stop_metrics_worker()
    Singleton.clear_all()
    yield
    _stop_metrics_worker()
    Singleton.clear_all()


class TestExtractQueryType:
    """``QueryLogger._extract_query_type`` returns the statement's SQL keyword."""

    @pytest.mark.parametrize(
        ("statement", "expected"),
        [
            ("SELECT 1", "SELECT"),
            ("select 1", "SELECT"),
            ("Select id From t", "SELECT"),
            ("  \n SELECT 1", "SELECT"),
            ("\tINSERT INTO t VALUES (1)", "INSERT"),
            ("UPDATE t SET a = 1", "UPDATE"),
            ("DELETE FROM t", "DELETE"),
            ("CREATE TABLE t (id int)", "CREATE"),
            ("DROP TABLE t", "DROP"),
            ("ALTER TABLE t ADD c int", "ALTER"),
            ("WITH x AS (SELECT 1) SELECT * FROM x", "WITH"),
            ("SHOW TABLES", "SHOW"),
            ("DESCRIBE t", "DESCRIBE"),
            ("EXPLAIN SELECT 1", "EXPLAIN"),
            ("CALL my_proc()", "CALL"),
            ("CREATE OR REPLACE VIEW v AS SELECT 1", "CREATE"),
        ],
    )
    def test_returns_first_keyword(self, statement, expected):
        assert QueryLogger._extract_query_type(statement) == expected

    @pytest.mark.parametrize(
        ("statement", "expected"),
        [
            # OpenMetadata query-comment header prepended by inject_query_header
            # (default dispatch used by ~two dozen database connectors).
            (f"{OM_HEADER}\nSELECT 1", "SELECT"),
            (f"{OM_HEADER}\nINSERT INTO t VALUES (1)", "INSERT"),
            (f"{OM_HEADER}\nSHOW TABLES", "SHOW"),
            (f"{OM_HEADER}\nDESCRIBE t", "DESCRIBE"),
            (f"{OM_HEADER}\nDROP TABLE t", "DROP"),
            # User-supplied leading comments must also be skipped, not classified.
            ("/* dbt */ SELECT 1", "SELECT"),
            ("-- a note\nSELECT 1", "SELECT"),
            ("--note\nSELECT 1", "SELECT"),
            ("/* one */ /* two */ SELECT 1", "SELECT"),
            ("-- a\n/* b */\nCREATE TABLE t (id int)", "CREATE"),
            # T-SQL nests block comments; the keyword after the *outer* close is SELECT.
            ("/* outer /* inner */ */ SELECT 1", "SELECT"),
            ("/* outer /* inner */ AND c */ SELECT 1", "SELECT"),
        ],
    )
    def test_skips_leading_comments(self, statement, expected):
        assert QueryLogger._extract_query_type(statement) == expected

    @pytest.mark.parametrize(
        "statement",
        [
            "",
            "   ",
            "\n\t  ",
        ],
    )
    def test_empty_or_whitespace_returns_unknown(self, statement):
        assert QueryLogger._extract_query_type(statement) == "UNKNOWN"

    @pytest.mark.parametrize(
        "statement",
        [
            # Comment-only: nothing executable to anchor on.
            "/* nothing to run */",
            "-- just a comment",
            "/* outer /* unterminated */",
            # Block comment that is never closed.
            "/* never closed SELECT 1",
        ],
    )
    def test_comment_only_or_unterminated_returns_unknown(self, statement):
        assert QueryLogger._extract_query_type(statement) == "UNKNOWN"

    def test_text_clause_is_supported(self):
        clause = text("SELECT 1")
        assert QueryLogger._extract_query_type(clause) == "SELECT"

    def test_text_clause_with_leading_comment_is_skipped(self):
        clause = text(f"{OM_HEADER}\nSELECT 1")
        assert QueryLogger._extract_query_type(clause) == "SELECT"


class TestAfterCursorExecuteRecordsPristineStatement:
    """``after_cursor_execute`` must classify the statement captured in
    ``before_cursor_execute`` (``query.statement``), not the event ``statement``
    SQLAlchemy passes after a ``retval=True`` listener has modified it."""

    def test_classifies_pristine_statement_not_modified_event_argument(self):
        tracker = QueryLogger()
        # before_cursor_execute sees the pristine statement (it runs before the
        # header listener, which is registered second in create_generic_db_connection).
        tracker.before_cursor_execute(None, None, "SELECT 1", None, None, False)
        # after_cursor_execute receives a *different* statement, as SQLAlchemy does
        # once the header listener reassigns it. The recorded operation must match
        # the pristine statement, not this argument.
        tracker.after_cursor_execute(None, None, "INSERT INTO t VALUES (1)", None, None, False)

        ops = OperationMetricsState().get_summary().get("source_db_queries", {})
        assert "SELECT" in ops
        assert "INSERT" not in ops

    def test_without_pristine_capture_nothing_is_recorded(self):
        # If before_cursor_execute never ran, after_cursor_execute is a no-op and
        # records nothing (no KeyError, no spurious "UNKNOWN").
        tracker = QueryLogger()
        tracker.after_cursor_execute(None, None, f"{OM_HEADER}\nSELECT 1", None, None, False)

        assert OperationMetricsState().get_summary().get("source_db_queries", {}) == {}


class TestConcurrentExecutionsKeepOwnStatement:
    """A shared engine (one ``QueryLogger``) serving concurrent workers must keep
    each execution's pristine statement on its own SQLAlchemy execution context --
    not on an engine-wide slot that the next ``before_cursor_execute`` overwrites.

    Regression for the concurrency review note: interleaving
    ``before_A, before_B, after_A, after_B`` must record ``SELECT`` for A and
    ``SHOW`` for B, never both under whichever worker started last.
    """

    def test_interleaved_executions_record_each_own_keyword(self):
        tracker = QueryLogger()
        ctx_a = SimpleNamespace()
        ctx_b = SimpleNamespace()

        # Worker A starts a SELECT; worker B starts before A finishes.
        tracker.before_cursor_execute(None, None, "SELECT 1", None, ctx_a, False)
        tracker.before_cursor_execute(None, None, "SHOW TABLES", None, ctx_b, False)

        # A finishes first. The after-event argument is the header-prepended string,
        # but the recorded operation must be A's SELECT, not B's SHOW.
        tracker.after_cursor_execute(None, None, f"{OM_HEADER}\nSELECT 1", None, ctx_a, False)
        tracker.after_cursor_execute(None, None, f"{OM_HEADER}\nSHOW TABLES", None, ctx_b, False)

        ops = OperationMetricsState().get_summary().get("source_db_queries", {})
        assert ops.get("SELECT", {}).get("_default", {}).get("count") == 1
        assert ops.get("SHOW", {}).get("_default", {}).get("count") == 1

    def test_unfinished_execution_is_not_clobbered_by_next_start(self):
        tracker = QueryLogger()
        ctx_a = SimpleNamespace()
        ctx_b = SimpleNamespace()

        # A starts and is never finished; B then starts and finishes. A's still-open
        # query must not surface as B's recorded operation, and B must record SHOW.
        tracker.before_cursor_execute(None, None, "SELECT 1", None, ctx_a, False)
        tracker.before_cursor_execute(None, None, "SHOW TABLES", None, ctx_b, False)
        tracker.after_cursor_execute(None, None, f"{OM_HEADER}\nSHOW TABLES", None, ctx_b, False)

        ops = OperationMetricsState().get_summary().get("source_db_queries", {})
        assert "SELECT" not in ops
        assert ops.get("SHOW", {}).get("_default", {}).get("count") == 1


class TestEngineWithPrependQueryHeader:
    """End-to-end: ``create_generic_db_connection`` attaches the tracker first,
    then the default (prepend) header listener second. Executed statements must be
    recorded under their real SQL keyword, never the header's ``/*`` token.

    This is the regression for the reported bug: connectors using the default
    prepend header (postgres, mysql, snowflake, redshift, bigquery, trino, oracle,
    databricks, clickhouse, ...) recorded every query as ``/*``.
    """

    @staticmethod
    def _build_engine(tmp_path):
        connection = MysqlConnection(
            username="u",
            authType=BasicAuth(password="p"),
            hostPort="localhost:3306",
        )
        return create_generic_db_connection(
            connection=connection,
            get_connection_url_fn=lambda _: f"sqlite:///{tmp_path / 'queries.db'}",
            get_connection_args_fn=lambda _: {},
        )

    @staticmethod
    def _header_listeners(engine):
        return [
            listener
            for listener in engine.dispatch.before_cursor_execute
            if isinstance(listener, partial) and listener.func is inject_query_header_by_conn
        ]

    def test_header_listener_is_attached(self, tmp_path):
        engine = self._build_engine(tmp_path)
        taggers = self._header_listeners(engine)
        assert len(taggers) == 1
        # MysqlConnection uses the default dispatch (prepend), not an inline override
        # like Mssql/AzureSQL/Fabric/Vertica which splice the header into the statement.
        assert isinstance(taggers[0].args[0], MysqlConnection)

    def test_operations_are_sql_keywords_not_comment_token(self, tmp_path):
        engine = self._build_engine(tmp_path)
        assert self._header_listeners(engine), "prepend header listener not attached"

        with engine.connect() as conn:
            conn.execute(text("CREATE TABLE t (id integer)"))
            conn.execute(text("INSERT INTO t VALUES (1), (2)"))
            conn.execute(text("SELECT id FROM t"))
            conn.execute(text("DROP TABLE t"))

        ops = OperationMetricsState().get_summary().get("source_db_queries", {})

        # The bug: every operation was recorded under "/*".
        assert "/*" not in ops, f"operations mislabeled with comment token: {ops}"
        assert set(ops) == {"CREATE", "INSERT", "SELECT", "DROP"}

    def test_count_per_operation_is_one_per_statement(self, tmp_path):
        engine = self._build_engine(tmp_path)

        with engine.connect() as conn:
            conn.execute(text("CREATE TABLE t (id integer)"))
            conn.execute(text("SELECT id FROM t"))
            conn.execute(text("SELECT id FROM t"))
            conn.execute(text("INSERT INTO t VALUES (1)"))

        ops = OperationMetricsState().get_summary()["source_db_queries"]
        assert ops["SELECT"]["_default"]["count"] == 2
        assert ops["INSERT"]["_default"]["count"] == 1
        assert ops["CREATE"]["_default"]["count"] == 1

    def test_no_space_after_keyword_collapses_into_one_bucket(self, tmp_path):
        engine = self._build_engine(tmp_path)
        assert self._header_listeners(engine), "prepend header listener not attached"

        with engine.connect() as conn:
            conn.execute(text("SELECT(1)"))
            conn.execute(text("SELECT(2)"))

        ops = OperationMetricsState().get_summary().get("source_db_queries", {})
        assert "/*" not in ops
        assert "SELECT(1)" not in ops
        assert "SELECT(2)" not in ops
        assert set(ops) == {"SELECT"}
        assert ops["SELECT"]["_default"]["count"] == 2

    def test_duration_is_recorded(self, tmp_path):
        engine = self._build_engine(tmp_path)

        with engine.connect() as conn:
            conn.execute(text("SELECT 1"))

        select_stats = OperationMetricsState().get_summary()["source_db_queries"]["SELECT"]["_default"]
        assert select_stats["count"] == 1
        assert select_stats["totalTimeMs"] >= 0.0


class TestAttachQueryTracker:
    """``attach_query_tracker`` registers the before/after listeners on the engine."""

    def test_returns_tracker_and_records_operations(self, tmp_path):
        from sqlalchemy import create_engine

        engine = create_engine(f"sqlite:///{tmp_path / 'tracker.db'}")
        tracker = attach_query_tracker(engine)
        assert isinstance(tracker, QueryLogger)

        with engine.connect() as conn:
            conn.execute(text("SELECT 1"))

        ops = OperationMetricsState().get_summary().get("source_db_queries", {})
        assert "SELECT" in ops
        assert ops["SELECT"]["_default"]["count"] == 1
