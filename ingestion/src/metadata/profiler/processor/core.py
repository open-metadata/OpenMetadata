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
Main Profile definition and queries to execute
"""

from __future__ import annotations

import traceback
from datetime import datetime, timezone
from typing import Any, Generic, cast

from pydantic import ValidationError
from sqlalchemy import Column  # noqa: TC002

from metadata.generated.schema.api.data.createTableProfile import (
    CreateTableProfileRequest,
)
from metadata.generated.schema.configuration.profilerConfiguration import (
    ProfilerConfiguration,
)
from metadata.generated.schema.entity.data.table import (
    ColumnName,
    ColumnProfile,
    ColumnProfilerConfig,
    SystemProfile,
    TableProfile,
)
from metadata.generated.schema.entity.data.table import (
    ProfileSampleType as TableProfileSampleType,
)
from metadata.generated.schema.settings.settings import Settings  # noqa: TC001
from metadata.generated.schema.tests.customMetric import (
    CustomMetric as CustomMetricEntity,  # noqa: TC001
)
from metadata.generated.schema.type.basic import ProfileSampleType, Timestamp
from metadata.ingestion.models.profile_data import SystemProfileScan
from metadata.profiler.api.models import ProfilerResponse, ThreadPoolMetrics
from metadata.profiler.constants import COLUMN_COUNT, CREATE_DATETIME, SIZE_IN_BYTES
from metadata.profiler.interface.profiler_interface import ProfilerInterface  # noqa: TC001
from metadata.profiler.metrics.core import (
    ComposedMetric,
    HybridMetric,
    MetricTypes,
    QueryMetric,
    StaticMetric,
    TMetric,
)
from metadata.profiler.metrics.static.row_count import RowCount
from metadata.profiler.orm.registry import NOT_COMPUTE
from metadata.profiler.processor.metric_filter import MetricFilter
from metadata.utils.logger import profiler_logger

logger = profiler_logger()


class MissingMetricException(Exception):  # noqa: N818
    """
    Raise when building the profiler with Composed Metrics
    and not all the required metrics are present
    """


class Profiler(Generic[TMetric]):
    """
    Core Profiler.

    A profiler is composed of:
    - A profiler_interface, used to run the profiler against a source.
    - An ORM Table. One profiler attacks one table at a time.
    - A tuple of metrics, from which we will construct queries.
    """

    # pylint: disable=too-many-instance-attributes

    def __init__(
        self,
        *metrics: type[TMetric],
        profiler_interface: ProfilerInterface,
        include_columns: list[ColumnProfilerConfig] | None = None,
        exclude_columns: list[str] | None = None,
        global_profiler_configuration: Settings | None = None,
    ):
        """
        :param metrics: Metrics to run. We are receiving the uninitialized classes
        :param profiler_interface: Where to run the queries
        :param include_columns: Column profiler configs restricting which columns to profile
        and which metrics to compute for them
        :param exclude_columns: Names of columns to skip when computing the profile
        :param global_profiler_configuration: Global profiler settings used to filter metrics
        """
        self.global_profiler_configuration: ProfilerConfiguration | None = (
            cast(ProfilerConfiguration, global_profiler_configuration.config_value)  # noqa: TC006
            if global_profiler_configuration
            else None
        )
        self.profiler_interface = profiler_interface
        self.source_config = self.profiler_interface.source_config
        self.include_columns = include_columns
        self.exclude_columns = exclude_columns
        self._metrics = metrics
        self._profile_ts = Timestamp(int(datetime.now().timestamp() * 1000))

        self.metric_filter = MetricFilter(
            metrics=self.metrics,
            global_profiler_config=self.global_profiler_configuration,
            table_profiler_config=self.profiler_interface.table_entity.tableProfilerConfig,
            column_profiler_config=self.include_columns,
        )

        self.validate_composed_metric()

        # Initialize profiler results
        self._table_results: dict[str, Any] = {}
        self._column_results: dict[str, Any] = {}
        self.defer_system = False
        self._empty_system_scan = False
        self._system_results: SystemProfileScan | list[SystemProfile] | None = None

        # We will get columns from the property
        self._columns: list[Column] | None = None
        self.data_frame_list = None

    @property
    def table(self) -> type:
        return self.profiler_interface.table

    @property
    def metrics(self) -> tuple[type[TMetric], ...]:
        return self._metrics

    @property
    def ignore_cols(self) -> list[str]:
        return self._get_excluded_columns()

    @property
    def use_cols(self) -> list[Column]:
        """
        Columns to use.

        If it is informed, we'll use them as columns
        instead of picking up all table's columns
        and ignoring the specified ones.
        """
        return self._get_included_columns()

    @property
    def profile_ts(self) -> Timestamp:
        return self._profile_ts

    @property
    def columns(self) -> list[Column]:
        """
        Return the list of columns to profile
        by skipping the columns to ignore.
        """

        if self._columns:
            return self._columns

        if self._get_included_columns():
            self._columns = [
                column
                for column in self.profiler_interface.get_columns()
                if column.name in self._get_included_columns() or self._get_included_columns() == {"all"}
            ]

        if not self._get_included_columns():
            self._columns = [
                column
                for column in self._columns or self.profiler_interface.get_columns()
                if column.name not in self._get_excluded_columns()
            ]

        return self._columns

    def _get_excluded_columns(self) -> set[str] | None:
        """Get excluded  columns for table being profiled"""
        if self.exclude_columns:
            return set(self.exclude_columns)
        return {}

    def _get_included_columns(self) -> set[str] | None:
        """Get include columns for table being profiled"""
        if self.include_columns:
            return {include_col.columnName for include_col in self.include_columns}
        return {}

    def _check_profile_and_handle(self, profile: CreateTableProfileRequest) -> CreateTableProfileRequest | None:
        """Omit an empty ordinary profile when a completed system scan can be published independently.

        Args:
            profile (CreateTableProfileRequest): profile data

        Raises:
            Exception: that will be caught in the workflow and add the entity to failure source and processor status

        Returns:
            CreateTableProfileRequest: the validated profile data
        """
        for attrs, val in profile.tableProfile:
            if attrs not in {"timestamp", "profileSample", "profileSampleType", "executionSource"} and val is not None:
                return profile

        for col_element in profile.columnProfile:
            for attrs, val in col_element:
                if attrs not in {"timestamp", "name", "executionSource"} and val is not None:
                    return profile

        if self.defer_system or self._empty_system_scan or isinstance(self._system_results, SystemProfileScan):
            return None

        raise RuntimeError(
            f"No profile data computed for {self.profiler_interface.table_entity.fullyQualifiedName.root}"
        )

    def get_custom_metrics(self, column_name: str | None = None) -> list[CustomMetricEntity] | None:
        """Get custom metrics for a table or column

        Args:
            column (Optional[str]): optional column name. If None will fetch table level custom metrics

        Returns:
            List[str]
        """
        if column_name is None:
            return self.profiler_interface.table_entity.customMetrics or None

        # if we have a column we'll get the custom metrics for this column
        column = next(
            (clmn for clmn in self.profiler_interface.table_entity.columns if clmn.name.root == column_name),
            None,
        )
        if column:
            return column.customMetrics or None
        return None

    def validate_composed_metric(self) -> None:
        """
        Make sure that all composed metrics have
        the necessary ingredients defined in
        `required_metrics` attr
        """
        names = {metric.name() for metric in self.metrics}
        for metric in self.metric_filter.composed_metrics:
            if not set(metric.required_metrics()).issubset(names):
                raise MissingMetricException(
                    f"We need {metric.required_metrics()} for {metric.name}, but only got {names} in the profiler"
                )

    def run_composed_metrics(self, col: Column):
        """
        Run this after the metrics have been computed

        Data should be saved under self.results
        """
        current_col_results: dict[str, Any] = self._column_results.get(col.name)
        if not current_col_results:
            logger.debug("We do not have any results to base our Composed Metrics. Stopping!")
            return

        for metric in self.metric_filter.get_column_metrics(
            ComposedMetric, col, self.profiler_interface.table_entity.serviceType
        ):
            # Composed metrics require the results as an argument
            logger.debug(f"Running composed metric {metric.name()} for {col.name}")

            self._column_results[col.name][metric.name()] = self.profiler_interface.get_composed_metrics(
                col,
                metric,
                current_col_results,
            )

    def run_hybrid_metrics(self, col: Column):
        """Run hybrid metrics

        Args:
            col (Column): column to run distribution metrics on
        """
        logger.debug("Running distribution metrics...")
        current_col_results: dict[str, Any] = self._column_results.get(col.name)
        if not current_col_results:
            logger.debug("We do not have any results to base our Hybrid Metrics. Stopping!")
            return
        for metric in self.metric_filter.get_column_metrics(
            HybridMetric, col, self.profiler_interface.table_entity.serviceType
        ):
            logger.debug(f"Running hybrid metric {metric.name()} for {col.name}")
            self._column_results[col.name][metric.name()] = self.profiler_interface.get_hybrid_metrics(
                col,
                metric,
                current_col_results,
            )

    def _prepare_table_metrics(self) -> list:
        """prepare table metrics"""
        metrics = []

        if self.source_config and not self.source_config.computeTableMetrics:
            return metrics

        table_metrics = [
            metric
            for metric in self.metric_filter.static_metrics
            if (not metric.is_col_metric() and not metric.is_system_metrics())
        ]

        custom_table_metrics = self.get_custom_metrics()

        if table_metrics:
            metrics.extend(
                [
                    ThreadPoolMetrics(
                        metrics=table_metrics,
                        metric_type=MetricTypes.Table,
                        column=None,
                        table=self.table,
                    )
                ]
            )

        if custom_table_metrics:
            metrics.extend(
                [
                    ThreadPoolMetrics(
                        metrics=custom_table_metrics,
                        metric_type=MetricTypes.Custom,
                        column=None,
                        table=self.table,
                    )
                ]
            )

        return metrics

    def _prepare_system_metrics(self) -> list:
        """prepare system metrics"""
        system_metrics = self.metric_filter.system_metrics

        if system_metrics:
            return [
                ThreadPoolMetrics(
                    metrics=system_metric,  # metric functions
                    metric_type=MetricTypes.System,  # metric type for function mapping
                    column=None,  # column name
                    table=self.table,  # table name
                )
                for system_metric in {metric.name(): metric for metric in system_metrics}.values()
            ]

        return []

    def _prepare_column_metrics(self) -> list:
        """prepare column metrics"""
        column_metrics_for_thread_pool = []
        if self.source_config and not self.source_config.computeColumnMetrics:
            return column_metrics_for_thread_pool

        columns = [column for column in self.columns if column.type.__class__.__name__ not in NOT_COMPUTE]
        static_metrics = [
            ThreadPoolMetrics(
                metrics=[
                    metric
                    for metric in self.metric_filter.get_column_metrics(
                        StaticMetric,
                        column,
                        self.profiler_interface.table_entity.serviceType,
                    )
                    if not metric.is_window_metric()
                ],
                metric_type=MetricTypes.Static,
                column=column,
                table=self.table,
            )
            for column in columns
        ]
        query_metrics = [
            ThreadPoolMetrics(
                metrics=metric,
                metric_type=MetricTypes.Query,
                column=column,
                table=self.table,
            )
            for column in columns
            for metric in self.metric_filter.get_column_metrics(
                QueryMetric, column, self.profiler_interface.table_entity.serviceType
            )
        ]
        window_metrics = [
            ThreadPoolMetrics(
                metrics=[
                    metric
                    for metric in self.metric_filter.get_column_metrics(
                        StaticMetric,
                        column,
                        self.profiler_interface.table_entity.serviceType,
                    )
                    if metric.is_window_metric()
                ],
                metric_type=MetricTypes.Window,
                column=column,
                table=self.table,
            )
            for column in columns
        ]

        # we'll add the system metrics to the thread pool computation
        for metric_type in [static_metrics, query_metrics, window_metrics]:
            column_metrics_for_thread_pool.extend(metric_type)

        # we'll add the custom metrics to the thread pool computation
        for column in columns:
            custom_metrics = self.get_custom_metrics(column.name)
            if custom_metrics:
                column_metrics_for_thread_pool.append(
                    ThreadPoolMetrics(
                        metrics=custom_metrics,
                        metric_type=MetricTypes.Custom,
                        column=column,
                        table=self.table,
                    )
                )

        return column_metrics_for_thread_pool

    def profile_entity(self) -> None:
        """Get all the metrics for a given table"""
        table_metrics = self._prepare_table_metrics()
        system_metrics = [] if self.defer_system else self._prepare_system_metrics()
        column_metrics = MetricFilter.filter_empty_metrics(self._prepare_column_metrics())

        all_metrics = [
            *system_metrics,
            *table_metrics,
            *column_metrics,
        ]
        if not all_metrics and self.defer_system:
            return
        profile_results = self.profiler_interface.get_all_metrics(all_metrics)
        self._table_results = profile_results["table"]
        self._column_results = profile_results["columns"]
        system = profile_results.get("system")
        if (
            system is not None
            and not isinstance(system, SystemProfileScan)
            and self.profiler_interface.stage_system_profiles
        ):
            system = self.profiler_interface.ometa_client.stage_system_profiles(
                self.profiler_interface.table_entity, system
            )
        self._empty_system_scan = (
            bool(system_metrics)
            and not table_metrics
            and not column_metrics
            and "system" in profile_results
            and system is None
        )
        self._system_results = system

    def process_deferred_system(self) -> ProfilerResponse | None:
        """Collect only the pending scan. Ordinary metrics already went to the sink."""
        metrics = self._prepare_system_metrics()
        if not metrics:
            raise RuntimeError("No system metric available for deferred scan")
        self.profiler_interface.system_failure_recorded = False
        results = self.profiler_interface.get_all_metrics(metrics)
        if "system" not in results:
            if not self.profiler_interface.system_failure_recorded:
                raise RuntimeError("Deferred system scan did not complete")
            return None
        scan = results["system"]
        if scan is None:
            logger.info("No system events for %s", self.profiler_interface.table_entity.fullyQualifiedName)
            return None
        if not isinstance(scan, SystemProfileScan):
            raise TypeError("Deferred system scan did not return a staged scan")
        return ProfilerResponse(table=self.profiler_interface.table_entity, profile=None, system_profile_scan=scan)

    def compute_metrics(self) -> Profiler:
        """Run the whole profiling using multithreading"""
        self.profile_entity()
        for column in self.columns:
            self.run_composed_metrics(column)
            self.run_hybrid_metrics(column)

        return self

    def process(self) -> ProfilerResponse:
        """
        Given a table, we will prepare the profiler for
        all its columns and return all the run profilers
        in a Dict in the shape {col_name: Profiler}
        """

        logger.debug(f"Computing profile metrics for {self.profiler_interface.table_entity.fullyQualifiedName.root}...")
        self.compute_metrics()

        profile = self._check_profile_and_handle(self.get_profile())

        table_profile = ProfilerResponse(
            table=self.profiler_interface.table_entity,
            profile=profile,
            system_profile_scan=self._system_results if isinstance(self._system_results, SystemProfileScan) else None,
        )

        return table_profile  # noqa: RET504

    def get_profile(self) -> CreateTableProfileRequest:
        """
        After executing the profiler, get all results
        and convert them to TableProfile.

        We store the results in the shape:

        _table_results
        {
            "columnCount": ...,
            "rowCount": ...,
        }

        _column_results
        {
            "column_name_A": {
                "metric1": ...,
                "metric2": ...,
            }
        }

        We need to transform it to TableProfile
        """
        try:
            # There are columns that we might have skipped from
            # computing metrics, if the type is not supported.
            # Let's filter those out.
            column_profile = [
                ColumnProfile(
                    **self.column_results.get(col.name if not isinstance(col.name, ColumnName) else col.name.root)
                )
                for col in self.columns
                if self.column_results.get(col.name if not isinstance(col.name, ColumnName) else col.name.root)
            ]

            raw_create_date: datetime | None = self._table_results.get(CREATE_DATETIME)
            if raw_create_date is not None:
                raw_create_date = (
                    raw_create_date.replace(tzinfo=timezone.utc)
                    if raw_create_date.utcoffset() is None
                    else raw_create_date.astimezone(timezone.utc)
                )

            sampler = self.profiler_interface.sampler
            sample_config = sampler._sample_config
            execution_source = (
                getattr(sampler, "execution_source", None) if not getattr(sampler, "sample_query", None) else None
            )
            for profile in column_profile:
                profile.executionSource = execution_source

            table_profile = TableProfile(
                timestamp=self.profile_ts,
                executionSource=execution_source,
                columnCount=self._table_results.get(COLUMN_COUNT),
                rowCount=self._table_results.get(RowCount.name()),
                createDateTime=raw_create_date,
                sizeInByte=self._table_results.get(SIZE_IN_BYTES),
                profileSample=(sample_config.profileSample if sample_config else None),
                profileSampleType=TableProfileSampleType(
                    sample_config.profileSampleType
                    if sample_config and sample_config.profileSampleType
                    else ProfileSampleType.PERCENTAGE
                ),
                customMetrics=self._table_results.get("customMetrics"),
            )

            return CreateTableProfileRequest(
                tableProfile=table_profile,
                columnProfile=column_profile,
                systemProfile=None
                if isinstance(self._system_results, SystemProfileScan)
                else self._system_results or None,
            )

        except ValidationError as err:
            logger.debug(traceback.format_exc())
            logger.error(f"Cannot transform profiler results to TableProfile: {err}")
            raise err  # noqa: TRY201

    @property
    def column_results(self):
        return self._column_results

    def close(self):
        """clean up profiler after processing"""
        self.profiler_interface.close()
