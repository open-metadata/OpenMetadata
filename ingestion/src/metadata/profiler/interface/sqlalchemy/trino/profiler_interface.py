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

from typing import Any

from sqlalchemy import func, inspect
from sqlalchemy.exc import ProgrammingError

from metadata.ingestion.source.database.trino.profiler.system_tables_profiler import (
    TrinoStoredStatisticsSource,
)
from metadata.profiler.interface.sqlalchemy.profiler_interface import (
    handle_query_exception,
)
from metadata.profiler.interface.sqlalchemy.stored_statistics_profiler import (
    ProfilerWithStatistics,
)
from metadata.profiler.metrics.registry import Metrics
from metadata.profiler.orm.registry import FLOAT_SET
from metadata.profiler.processor.runner import QueryRunner
from metadata.utils.logger import profiler_interface_registry_logger

logger = profiler_interface_registry_logger()


class TrinoProfilerInterface(ProfilerWithStatistics, TrinoStoredStatisticsSource):
    """
    Interface to interact with registry supporting
    sqlalchemy.
    """

    @staticmethod
    def _resolve_filter_column(runner: QueryRunner, column: Any) -> Any:
        """Bind a physical column to runner.dataset so filters target the sampled/partitioned CTE."""
        inspected = inspect(runner.dataset, raiseerr=False)
        dataset_columns = getattr(inspected, "c", None)
        if dataset_columns is None:
            return column
        columns_by_key = {col.key: col for col in dataset_columns}
        if (resolved := columns_by_key.get(column.key)) is not None:
            return resolved
        columns_by_name = {col.name: col for col in dataset_columns}
        if (resolved := columns_by_name.get(column.name)) is not None:
            return resolved
        return column

    def _compute_window_metrics(
        self,
        metrics: list[Metrics],
        runner: QueryRunner,
        *args,
        **kwargs,
    ):
        """Given a list of metrics, compute the given results
        and returns the values

        Args:
            metrics: list of metrics to compute
            runner: the query runner to run the metrics against
            kwargs: expects "column" (the column to compute the metrics
                against) and optionally "session"
        Returns:
            dictionnary of results
        """
        session = kwargs.get("session")
        column = kwargs.get("column")

        if not metrics or column is None:
            return None
        try:
            runner_kwargs = {}
            if type(column.type) in FLOAT_SET:
                filter_column = self._resolve_filter_column(runner, column)
                runner_kwargs = {"query_filter_": {"filters": [(func.is_nan(filter_column), "eq", False)]}}
            row = runner.select_first_from_sample(*[metric(column).fn() for metric in metrics], **runner_kwargs)
            if row:
                return row._asdict()
        except ProgrammingError as err:
            logger.info(f"Skipping window metrics for {runner.table_name}.{column.name} due to {err}")
            return None

        except Exception as exc:
            msg = f"Error trying to compute profile for {runner.table_name}.{column.name}: {exc}"
            handle_query_exception(msg, exc, session)
        return None
