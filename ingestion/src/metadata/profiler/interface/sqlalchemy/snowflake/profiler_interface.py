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
Interfaces with database for all database engine
supporting sqlalchemy abstraction layer
"""

from collections.abc import Iterable
from typing import TYPE_CHECKING, Any, cast

from metadata.generated.schema.entity.data.table import SystemProfile, TableType
from metadata.ingestion.ometa.utils import model_str
from metadata.profiler.constants import COLUMN_COUNT, ROW_COUNT
from metadata.profiler.interface.sqlalchemy.profiler_interface import (
    OVERFLOW_ERROR_CODES,
    SQAProfilerInterface,
)
from metadata.profiler.metrics.system.system import System
from metadata.profiler.processor.runner import QueryRunner
from metadata.utils.logger import profiler_interface_registry_logger

if TYPE_CHECKING:
    from metadata.generated.schema.entity.services.connections.database.snowflakeConnection import SnowflakeConnection
    from metadata.profiler.metrics.system.snowflake.system import (
        SnowflakeSystemMetricsComputer,
    )

logger = profiler_interface_registry_logger()


class SnowflakeProfilerInterface(SQAProfilerInterface):
    """
    Interface to interact with registry supporting
    sqlalchemy.
    """

    def __init__(self, *args, **kwargs):
        super().__init__(*args, **kwargs)

    def _compute_table_metrics(
        self,
        metrics: list[Any],
        runner: QueryRunner,
        session,
        *args,
        **kwargs,
    ) -> dict[str, Any] | None:
        """Use ingested semantic columns without assuming a semantic row grain."""
        if self.table_entity.tableType != TableType.SemanticView:
            return super()._compute_table_metrics(metrics, runner, session, *args, **kwargs)

        requested = {metric.name() for metric in metrics}
        if ROW_COUNT in requested:
            logger.info(
                "Built-in rowCount is unavailable for semantic view %s: "
                "a semantic query must define the row population and grain.",
                model_str(self.table_entity.fullyQualifiedName),
            )

        results = {}
        if COLUMN_COUNT in requested and self.table_entity.columns:
            results[COLUMN_COUNT] = len(self.table_entity.columns)
        return results

    def _compute_system_metrics(
        self,
        metrics: type[System],
        runner: QueryRunner,
        *args,
        **kwargs,
    ) -> Iterable[SystemProfile]:
        computer = cast("type[SnowflakeSystemMetricsComputer]", self.system_metrics_class)
        instance = computer(
            session=runner.session,
            runner=runner,
            window=self.system_metrics_window,
            service_connection_config=cast("SnowflakeConnection", self.service_connection_config),
            table_entity=self.table_entity,
        )
        return instance.get_system_metrics()

    def _programming_error_static_metric(self, runner, column, exc, session, metrics):
        if getattr(exc.orig, "errno", None) in OVERFLOW_ERROR_CODES.get(session.get_bind().dialect.name, ()):
            logger.info(f"Computing metrics without sum for {runner.table_name}.{column.name}")
            return self._compute_static_metrics_wo_sum(metrics, runner, session, column)
        raise exc
