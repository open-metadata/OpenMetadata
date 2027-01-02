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
"""SQL sent to the history views with and without an explicit lookback."""

from collections import Counter
from datetime import datetime, timedelta, timezone
from typing import Any
from unittest.mock import Mock, create_autospec

import pytest
from sqlalchemy import create_engine, text
from sqlalchemy.orm import Session
from sqlalchemy.sql.elements import TextClause

from metadata.generated.schema.metadataIngestion.databaseServiceProfilerPipeline import DatabaseServiceProfilerPipeline
from metadata.ingestion.source.database.redshift.models import RedshiftInstanceType
from metadata.profiler.interface.profiler_interface import ProfilerInterface
from metadata.profiler.metrics.system.databricks.system import DatabricksSystemMetricsComputer
from metadata.profiler.metrics.system.exasol.system import ExasolSystemMetricsComputer
from metadata.profiler.metrics.system.redshift.system import RedshiftSystemMetricsComputer
from metadata.profiler.metrics.system.system import SystemMetricsWindow
from metadata.profiler.processor.runner import QueryRunner
from metadata.profiler.source.database.base.profiler_source import ProfilerSource

STARTED = datetime(2026, 1, 1, 21, tzinfo=timezone(timedelta(hours=-5)))
WINDOWS = [SystemMetricsWindow.for_run(STARTED, days) for days in (2, 7)]


@pytest.fixture
def runner() -> QueryRunner:
    session = Mock(spec=Session)
    session.execute.return_value = []
    session.get_bind.return_value.url.database = "warehouse"
    return create_autospec(QueryRunner, instance=True, session=session, schema_name="sales", table_name="orders")


def executed_commands(runner: QueryRunner):
    assert isinstance(runner.session, Mock)
    return runner.session.execute.call_args_list


@pytest.mark.parametrize("settings", [{}, {"systemMetricsLookbackDays": None}])
def test_default_window_is_today_and_yesterday_in_utc(settings: dict):
    source = ProfilerSource.__new__(ProfilerSource)
    source.run_started_at = STARTED
    pipeline = DatabaseServiceProfilerPipeline.model_validate(settings)
    assert source._system_metrics_window(pipeline) == SystemMetricsWindow(
        datetime(2026, 1, 1, tzinfo=timezone.utc), datetime(2026, 1, 3, tzinfo=timezone.utc)
    )


@pytest.mark.parametrize("days", [1, 7, 30])
def test_window_includes_the_run_date_in_utc(days: int):
    window = SystemMetricsWindow.for_run(STARTED, days)
    assert window.end == datetime(2026, 1, 3, tzinfo=timezone.utc)
    assert window.start == window.end - timedelta(days=days)


@pytest.mark.parametrize(("settings", "expected_days"), [({}, 2), ({"systemMetricsLookbackDays": 7}, 7)])
def test_profiler_interface_initializes_system_metrics_window(
    settings: dict, expected_days: int, monkeypatch: pytest.MonkeyPatch
):
    monkeypatch.setattr(
        "metadata.profiler.interface.profiler_interface.get_ssl_connection",
        lambda config: config,
    )

    class _DummyProfilerInterface(ProfilerInterface):
        @property
        def table(self) -> Any:
            return None

        def _compute_table_metrics(self, *args: Any, **kwargs: Any) -> Any:
            return None

        def _compute_static_metrics(self, *args: Any, **kwargs: Any) -> dict[str, Any]:
            return {}

        def _compute_query_metrics(self, *args: Any, **kwargs: Any) -> Any:
            return None

        def _compute_window_metrics(self, *args: Any, **kwargs: Any) -> Any:
            return None

        def _compute_system_metrics(self, *args: Any, **kwargs: Any) -> list[Any]:
            return []

        def _compute_custom_metrics(self, *args: Any, **kwargs: Any) -> Any:
            return None

        def get_all_metrics(self, metric_funcs: Any) -> dict[str, Any]:
            return {}

        def get_composed_metrics(self, column: Any, metric: Any, column_results: Any) -> dict[str, Any]:
            return {}

        def get_hybrid_metrics(self, column: Any, metric: Any, column_results: Any) -> dict[str, Any]:
            return {}

        def close(self) -> None:
            return None

        def get_columns(self) -> list[Any]:
            return []

    pipeline = DatabaseServiceProfilerPipeline.model_validate(settings)
    interface = _DummyProfilerInterface(
        service_connection_config=Mock(),
        ometa_client=Mock(),
        entity=Mock(fullyQualifiedName=None),
        source_config=pipeline,
        sampler=Mock(),
    )
    assert interface.system_metrics_window.end - interface.system_metrics_window.start == timedelta(days=expected_days)
    assert interface.system_metrics_window.end.tzinfo == timezone.utc
    assert interface.system_metrics_window.end.hour == 0


@pytest.mark.parametrize("window", WINDOWS)
def test_databricks_history_bounds(runner: QueryRunner, window: SystemMetricsWindow):
    DatabricksSystemMetricsComputer(runner.session, runner, "warehouse", window).get_system_metrics()
    statements = [str(call.args[0]) for call in executed_commands(runner)]
    assert len(statements) == 3
    for sql in statements:
        assert f"timestamp >= timestamp_seconds({int(window.start.timestamp())})" in sql
        assert f"timestamp < timestamp_seconds({int(window.end.timestamp())})" in sql


def test_databricks_inserts_count_only_inserted_rows(runner: QueryRunner):
    history = """
        (VALUES
            (TIMESTAMPTZ '2026-01-01 01:00:00+00', 'WRITE', '7', NULL),
            (TIMESTAMPTZ '2026-01-01 02:00:00+00', 'MERGE', '10', '2'),
            (TIMESTAMPTZ '2026-01-01 03:00:00+00', 'MERGE', '8', '0'),
            (TIMESTAMPTZ '2026-01-01 04:00:00+00', 'MERGE', '5', NULL)
        ) AS operationMetrics(timestamp, operation, numOutputRows, numTargetRowsInserted)
    """
    with Session(create_engine("duckdb:///:memory:", connect_args={"config": {"threads": 1}})) as session:

        def execute_history(statement: TextClause, params: dict[str, object] | None):
            sql = statement.text.replace("(DESCRIBE HISTORY `warehouse`.`sales`.`orders`)", history)
            return session.execute(text(sql.replace("timestamp_seconds", "to_timestamp")), params)

        assert isinstance(runner.session, Mock)
        runner.session.execute.side_effect = execute_history
        profiles = DatabricksSystemMetricsComputer(runner.session, runner, "warehouse", WINDOWS[0]).get_inserts()

    assert Counter(profile.rowsAffected for profile in profiles) == Counter([2, 7])


@pytest.mark.parametrize(
    ("catalog", "schema", "table", "expected_identifier", "expected_literals"),
    [
        (
            "warehouse",
            "sales",
            "orders",
            "`warehouse`.`sales`.`orders`",
            ("'warehouse'", "'sales'", "'orders'"),
        ),
        (
            "warehouse`':catalog--",
            "sales`'--",
            "orders\\'`--",
            "`warehouse``':catalog--`.`sales``'--`.`orders\\'``--`",
            (r"'warehouse`\':catalog--'", r"'sales`\'--'", r"'orders\\\'`--'"),
        ),
    ],
    ids=["ordinary-names", "special-characters"],
)
def test_databricks_history_quotes_names(
    runner: QueryRunner,
    catalog: str,
    schema: str,
    table: str,
    expected_identifier: str,
    expected_literals: tuple[str, str, str],
):
    named_runner = create_autospec(
        QueryRunner, instance=True, session=runner.session, schema_name=schema, table_name=table
    )
    DatabricksSystemMetricsComputer(runner.session, named_runner, catalog, WINDOWS[0]).get_system_metrics()
    statements = [call.args[0].compile() for call in executed_commands(runner)]
    assert len(statements) == 3
    for statement in statements:
        assert not statement.params
        sql = str(statement)
        assert f"FROM (DESCRIBE HISTORY {expected_identifier})" in sql
        for literal, alias in zip(expected_literals, ("database", "schema", "table"), strict=True):
            assert f"{literal} AS {alias}" in sql


@pytest.mark.parametrize("window", WINDOWS)
def test_exasol_audit_bounds(runner: QueryRunner, window: SystemMetricsWindow):
    ExasolSystemMetricsComputer(runner.session, runner, window).get_system_metrics()
    statements = [call.args for call in executed_commands(runner)]
    assert len(statements) == 3
    for sql, params in statements:
        assert "s.start_time >= CONVERT_TZ" in str(sql)
        assert "s.start_time < CONVERT_TZ" in str(sql)
        assert params["window_start"] == window.start.replace(tzinfo=None)
        assert params["window_end"] == datetime(2026, 1, 3)


@pytest.mark.parametrize("window", WINDOWS)
@pytest.mark.parametrize("instance", list(RedshiftInstanceType))
def test_redshift_history_bounds(
    runner: QueryRunner,
    window: SystemMetricsWindow,
    instance: RedshiftInstanceType,
    monkeypatch: pytest.MonkeyPatch,
):
    monkeypatch.setattr(
        "metadata.profiler.metrics.system.redshift.system.get_redshift_instance_type", lambda _: instance
    )
    RedshiftSystemMetricsComputer(runner.session, runner, window).get_system_metrics()
    statements = [str(call.args[0]) for call in executed_commands(runner)]
    assert len(statements) == 3
    for sql in statements:
        count = 2 if instance == RedshiftInstanceType.PROVISIONED else 1
        assert sql.count(f">= TIMESTAMP '{window.start:%Y-%m-%d} 00:00:00'") == count
        assert sql.count("< TIMESTAMP '2026-01-03 00:00:00'") == count


@pytest.mark.parametrize("instance", list(RedshiftInstanceType))
@pytest.mark.parametrize(
    ("database", "schema"),
    [("warehouse", "sales"), ("warehouse' OR 1=1 --", "sales' OR 1=1 --")],
)
def test_redshift_history_binds_database_and_schema(
    runner: QueryRunner,
    instance: RedshiftInstanceType,
    database: str,
    schema: str,
    monkeypatch: pytest.MonkeyPatch,
):
    monkeypatch.setattr(
        "metadata.profiler.metrics.system.redshift.system.get_redshift_instance_type", lambda _: instance
    )
    runner.session.get_bind().url.database = database
    runner.schema_name = schema

    RedshiftSystemMetricsComputer(runner.session, runner, WINDOWS[0]).get_system_metrics()

    commands = executed_commands(runner)
    assert len(commands) == 3
    for call in commands:
        sql = str(call.args[0])
        assert database not in sql
        assert schema not in sql
        if instance == RedshiftInstanceType.PROVISIONED:
            assert 'sti."database" = :database' in sql
            assert 'sti."schema" = :schema' in sql
        else:
            assert "lower(data.database) = lower(:database)" in sql
            assert "lower(data.schema) = lower(:schema)" in sql
        assert call.args[1] == {"database": database, "schema": schema}
