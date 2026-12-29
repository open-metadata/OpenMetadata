"""
Interfaces with Exasol database for profiler support.
"""

from collections.abc import Iterable
from typing import TYPE_CHECKING, cast

from metadata.generated.schema.entity.data.table import SystemProfile, TableType
from metadata.profiler.interface.sqlalchemy.profiler_interface import SQAProfilerInterface
from metadata.profiler.metrics.system.system import System
from metadata.profiler.processor.runner import QueryRunner
from metadata.utils.logger import profiler_interface_registry_logger

if TYPE_CHECKING:
    from metadata.profiler.metrics.system.exasol.system import ExasolSystemMetricsComputer

logger = profiler_interface_registry_logger()


class ExasolProfilerInterface(SQAProfilerInterface):
    """Exasol profiler interface."""

    def _compute_system_metrics(
        self,
        metrics: type[System],
        runner: QueryRunner,
        *args,
        **kwargs,
    ) -> Iterable[SystemProfile]:
        if self.table_entity.tableType in (TableType.View, TableType.MaterializedView):
            logger.debug(f"Skipping {metrics.name()} metric for view {runner.table_name}")
            return []

        logger.debug(f"Computing {metrics.name()} metric for {runner.table_name}")
        computer = cast("type[ExasolSystemMetricsComputer]", self.system_metrics_class)
        instance = computer(runner.session, runner, self.system_metrics_window)
        return instance.get_system_metrics()
