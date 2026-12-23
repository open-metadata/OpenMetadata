"""
Test Exasol profiler interface overrides.
"""

from datetime import datetime, timezone
from types import SimpleNamespace
from unittest.mock import Mock

import pytest

from metadata.generated.schema.entity.data.table import Table, TableType
from metadata.profiler.interface.sqlalchemy.exasol.profiler_interface import ExasolProfilerInterface
from metadata.profiler.metrics.system.exasol.system import ExasolSystemMetricsComputer
from metadata.profiler.metrics.system.system import SystemMetricsWindow


class TestExasolProfilerInterface:
    """Test Exasol-specific profiler interface behavior."""

    @pytest.fixture
    def profiler_interface(self):
        interface = ExasolProfilerInterface.__new__(ExasolProfilerInterface)
        interface.system_metrics_window = SystemMetricsWindow.for_run(datetime(2026, 1, 1, tzinfo=timezone.utc), 2)
        interface.session = Mock(name="session")
        interface.system_metrics_class = Mock(name="system_metrics_class")
        interface.table_entity = Table.model_construct(tableType=TableType.Regular)
        return interface

    @pytest.fixture
    def runner(self):
        return Mock(table_name="users")

    @pytest.fixture
    def metrics(self):
        metrics = Mock()
        metrics.name.return_value = "system metrics"
        return metrics

    @pytest.mark.parametrize("table_type", [TableType.View, TableType.MaterializedView])
    def test_compute_system_metrics_skips_views(self, profiler_interface, runner, metrics, table_type):
        profiler_interface.table_entity = Table.model_construct(tableType=table_type)

        result = profiler_interface._compute_system_metrics(metrics, runner)

        assert result == []
        profiler_interface.system_metrics_class.assert_not_called()

    def test_compute_system_metrics_for_regular_tables(self, profiler_interface, runner, metrics):
        runner.schema_name = "sales"
        profiler_interface.system_metrics_class = ExasolSystemMetricsComputer
        row = SimpleNamespace(database="DEFAULT", schema="SALES", table="USERS", starttime=datetime(2026, 1, 1), rows=3)
        profiler_interface.session.execute.side_effect = lambda _, params: (
            [row] if params["operation"] == "INSERT" else []
        )

        result = profiler_interface._compute_system_metrics(metrics, runner)

        assert [(event.operation.value, event.rowsAffected) for event in result] == [("INSERT", 3)]
