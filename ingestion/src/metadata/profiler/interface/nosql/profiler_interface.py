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
#  pylint: disable=arguments-differ

"""
Interfaces with database for all database engine
supporting sqlalchemy abstraction layer
"""

import traceback
from collections import defaultdict
from datetime import datetime

from sqlalchemy import Column

from metadata.generated.schema.entity.data.table import TableData
from metadata.generated.schema.tests.customMetric import CustomMetric
from metadata.ingestion.ometa.utils import model_str
from metadata.profiler.adaptors.factory import factory
from metadata.profiler.adaptors.nosql_adaptor import NoSQLAdaptor
from metadata.profiler.api.models import ThreadPoolMetrics
from metadata.profiler.interface.profiler_interface import ProfilerInterface
from metadata.profiler.metrics.core import Metric, MetricTypes
from metadata.profiler.metrics.registry import Metrics
from metadata.profiler.processor.metric_filter import MetricFilter
from metadata.utils.logger import profiler_interface_registry_logger
from metadata.utils.sqa_like_column import SQALikeColumn

logger = profiler_interface_registry_logger()


class NoSQLProfilerInterface(ProfilerInterface):
    """
    Interface to interact with registry supporting
    sqlalchemy.
    """

    # pylint: disable=too-many-arguments

    def _compute_table_metrics(
        self,
        metrics: list[type[Metric]],
        runner: NoSQLAdaptor,
        *args,
        **kwargs,
    ):
        result = {}
        for metric in metrics:
            try:
                fn = metric().nosql_fn(runner)
                result[metric.name()] = fn(self.table)
            except Exception as exc:
                logger.debug(
                    f"{traceback.format_exc()}\n"
                    f"Error trying to compute metric {metric} for {self.table.fullyQualifiedName}: {exc}"
                )
                raise RuntimeError(  # noqa: B904
                    f"Error trying to compute metric {metric.name()} for {self.table.fullyQualifiedName}: {exc}"
                )
        return result

    def _compute_static_metrics(
        self,
        metrics: list[Metrics],
        runner: NoSQLAdaptor,
        column: SQALikeColumn,
        *args,
        **kwargs,
    ) -> dict[str, any]:
        try:
            aggs = [metric(column).nosql_fn(runner)(self.table) for metric in metrics]
            filtered = [agg for agg in aggs if agg is not None]
            if not filtered:
                return {}
            row = runner.get_aggregates(self.table, column, filtered)
            return dict(row)
        except Exception as exc:
            logger.debug(
                f"{traceback.format_exc()}\nError trying to compute metrics for {self.table.fullyQualifiedName}: {exc}"
            )
            raise RuntimeError(f"Error trying to compute metris for {self.table.fullyQualifiedName}: {exc}")  # noqa: B904

    def _compute_query_metrics(
        self,
        metric: Metrics,
        runner,
        *args,
        **kwargs,
    ):
        logger.debug("Query metrics are not supported for NoSQL tables")

    def _compute_window_metrics(
        self,
        metrics: list[Metrics],
        runner,
        *args,
        **kwargs,
    ):
        logger.debug("Window metrics are not supported for NoSQL tables")

    def _compute_system_metrics(
        self,
        metrics: Metrics,
        runner: list,
        *args,
        **kwargs,
    ):
        logger.debug("System metrics are not supported for NoSQL tables")

    def _compute_custom_metrics(self, metrics: list[CustomMetric], runner, *args, **kwargs):
        for metric in metrics:
            logger.warning(
                "Custom metric %s is not supported for NoSQL table %s",
                model_str(metric.name),
                model_str(self.table.fullyQualifiedName or self.table.name),
            )

    def compute_metrics(
        self,
        client: NoSQLAdaptor,
        metric_func: ThreadPoolMetrics,
    ):
        """Run metrics in processor worker"""
        logger.debug(f"Running profiler for {metric_func.table}")
        try:
            row = self._get_metric_fn[metric_func.metric_type.value](
                metric_func.metrics,
                client,
                column=metric_func.column,
            )
        except Exception as exc:
            name = f"{metric_func.column if metric_func.column is not None else metric_func.table}"
            error = f"{name} metric_type.value: {exc}"
            logger.error(error)
            self.status.failed_profiler(error, traceback.format_exc())
            return None, None, None
        if metric_func.column is not None:
            column = metric_func.column.name
            self.status.scanned(f"{metric_func.table.name.root}.{column}__{metric_func.metric_type.value}")
        else:
            self.status.scanned(f"{metric_func.table.name.root}__{metric_func.metric_type.value}")
            column = None
        return row, column, metric_func.metric_type.value

    def fetch_sample_data(self, table, columns: list[SQALikeColumn]) -> TableData:
        return self.sampler.fetch_sample_data(columns)

    def get_composed_metrics(self, column: Column, metric: Metrics, column_results: dict):
        return None

    def get_hybrid_metrics(self, column: Column, metric: Metrics, column_results: dict):
        return None

    def get_all_metrics(
        self,
        metric_funcs: list[ThreadPoolMetrics],
    ):
        """get all profiler metrics"""
        profile_results = {"table": {}, "columns": defaultdict(dict)}
        runner = factory.create(
            self.service_connection_config.__class__.__name__,
            client=self.connection,
        )
        metric_list = [
            self.compute_metrics(runner, metric_func) for metric_func in MetricFilter.filter_empty_metrics(metric_funcs)
        ]
        for metric_result in metric_list:
            profile, column, metric_type = metric_result
            if profile:
                if metric_type == MetricTypes.Table.value:
                    profile_results["table"].update(profile)
                elif column is not None:
                    profile_results["columns"][column].update(
                        {
                            "name": column,
                            "timestamp": int(datetime.now().timestamp() * 1000),
                            **profile,
                        }
                    )
        return profile_results

    @property
    def table(self):
        """OM Table entity"""
        return self.table_entity

    def get_columns(self) -> list[SQALikeColumn | None]:
        return [SQALikeColumn(name=c.name.root, type=c.dataType) for c in self.table.columns]

    def close(self):
        if getattr(self.connection, "close", None):
            self.connection.close()
