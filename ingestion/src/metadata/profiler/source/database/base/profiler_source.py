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
Base source for the profiler used to instantiate a profiler runner with
its interface
"""

from copy import deepcopy
from datetime import datetime, timezone
from typing import cast

from metadata.generated.schema.configuration.profilerConfiguration import (
    ProfilerConfiguration,
)
from metadata.generated.schema.entity.data.database import Database
from metadata.generated.schema.entity.data.databaseSchema import DatabaseSchema
from metadata.generated.schema.entity.data.table import Table
from metadata.generated.schema.entity.services.databaseService import DatabaseConnection
from metadata.generated.schema.entity.services.serviceType import ServiceType
from metadata.generated.schema.metadataIngestion.databaseServiceProfilerPipeline import (
    DatabaseServiceProfilerPipeline,
)
from metadata.generated.schema.metadataIngestion.workflow import (
    OpenMetadataWorkflowConfig,
)
from metadata.generated.schema.type.samplingConfig import ProfileSampleConfig
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.profiler.api.models import (
    ProfilerProcessorConfig,
    TableConfig,
    processor_config_payload,
)
from metadata.profiler.interface.profiler_interface import ProfilerInterface
from metadata.profiler.metrics.core import add_props
from metadata.profiler.metrics.system.system import (
    DEFAULT_SYSTEM_METRICS_LOOKBACK_DAYS,
    SystemMetricsWindow,
)
from metadata.profiler.processor.core import Profiler
from metadata.profiler.processor.default import DefaultProfiler, get_default_metrics
from metadata.profiler.registry import MetricRegistry
from metadata.profiler.source.database.base.profiler_resolver import ProfilerResolver
from metadata.profiler.source.profiler_source_interface import ProfilerSourceInterface
from metadata.sampler.config import (
    get_config_for_table,
    get_exclude_columns,
    get_include_columns,
    get_profile_sample_config,
    get_sample_data_count_config,
    get_sample_query,
)
from metadata.sampler.models import SampleConfig
from metadata.sampler.partition import get_partition_details
from metadata.sampler.sampler_config import DatabaseSamplerConfig
from metadata.sampler.sampler_interface import SamplerInterface  # noqa: TC001
from metadata.utils.constants import SAMPLE_DATA_DEFAULT_COUNT
from metadata.utils.dependency_injector.dependency_injector import (
    DependencyNotFoundError,
    Inject,
    inject,
)
from metadata.utils.logger import profiler_logger
from metadata.utils.profiler_utils import get_context_entities

logger = profiler_logger()

TABLE_PROPS_METRICS = {"columnCount", "columnNames"}
SYSTEM_PROPS_METRICS = {"system"}
# These are metrics that require properties to be passed at runtime
# and should be skipped if added as profiler metrics
RUNTIME_PROPS_METRICS = {
    "countInSet",
    "likeCount",
    "iLikeCount",
    "notLikeCount",
    "regexCount",
    "notRegexCount",
}


class ProfilerSource(ProfilerSourceInterface):
    """
    Base class for the profiler source
    """

    default_system_metrics_lookback_days = DEFAULT_SYSTEM_METRICS_LOOKBACK_DAYS

    @inject
    def __init__(
        self,
        config: OpenMetadataWorkflowConfig,
        database: Database,
        ometa_client: OpenMetadata,
        global_profiler_configuration: ProfilerConfiguration,
        profiler_config_class: Inject[type[ProfilerProcessorConfig]] = None,
    ):
        if profiler_config_class is None:
            raise DependencyNotFoundError(
                "ProfilerProcessorConfig class not found. Please ensure the ProfilerProcessorConfig is properly registered."
            )

        self.config = config
        self.service_conn_config = self._copy_service_config(config, database)
        self.profiler_config = profiler_config_class.model_validate(processor_config_payload(config.processor))
        self.ometa_client = ometa_client
        self._interface_type: str = config.source.type.lower()
        self._interface = None
        self.run_started_at = datetime.now(timezone.utc)

        self.source_config = None
        self.global_profiler_configuration = global_profiler_configuration

    @property
    def interface(
        self,
    ) -> ProfilerInterface | None:
        """Get the interface"""
        return self._interface

    @interface.setter
    def interface(self, interface):
        """Set the interface"""
        self._interface = interface

    def _copy_service_config(self, config: OpenMetadataWorkflowConfig, database: Database) -> DatabaseConnection:
        """Make a copy of the service config and update the database name

        Args:
            config (OpenMetadataWorkflowConfig): the workflow config
            database (Database): a database entity

        Returns:
            DatabaseConnection
        """
        config_copy = deepcopy(
            config.source.serviceConnection.root.config  # type: ignore
        )
        if hasattr(
            config_copy,  # type: ignore
            "supportsDatabase",
        ):
            if hasattr(config_copy, "database"):
                config_copy.database = database.name.root  # type: ignore
            if hasattr(config_copy, "catalog"):
                config_copy.catalog = database.name.root  # type: ignore

        # we know we'll only be working with DatabaseConnection, we cast the type to satisfy type checker
        config_copy = cast(DatabaseConnection, config_copy)  # noqa: TC006

        return config_copy  # noqa: RET504

    def _build_default_sample_config(self) -> SampleConfig:
        """Build a SampleConfig from the pipeline's profileSampleConfig."""
        profile_sample_config = None
        raw = self.source_config.profileSampleConfig if self.source_config else None
        if raw:
            profile_sample_config = ProfileSampleConfig.model_validate(raw.model_dump())
        return SampleConfig(
            profileSampleConfig=profile_sample_config,
            randomizedSample=self.source_config.randomizedSample if self.source_config else False,
        )

    def _auto_detect_partition(self) -> bool:
        supported = getattr(self.service_conn_config, "supportsAutoPartitionDetection", None)
        return bool(
            self.source_config and self.source_config.enableAutoPartitionDetection and supported and supported.root
        )

    def _system_metrics_window(self, config: DatabaseServiceProfilerPipeline) -> SystemMetricsWindow:
        days = config.systemMetricsLookbackDays or self.default_system_metrics_lookback_days
        return SystemMetricsWindow.for_run(self.run_started_at or datetime.now(timezone.utc), days)

    @inject
    def is_skippable_sampling_error(
        self, exc: Exception, profiler_resolver: Inject[type[ProfilerResolver]] = None
    ) -> bool:
        """Ask the sampler class that `create_profiler_interface` would use whether `exc` is a skip of the table."""
        if profiler_resolver is None:
            raise DependencyNotFoundError(
                "ProfilerResolver dependency not found. Please ensure the ProfilerResolver is properly registered."
            )
        source_config = DatabaseServiceProfilerPipeline.model_validate(self.config.source.sourceConfig.config)
        sampler_class, _ = profiler_resolver.resolve(
            processing_engine=self.get_processing_engine(source_config),
            service_type=ServiceType.Database,
            source_type=self._interface_type,
        )
        return sampler_class.is_skippable_sampling_error(exc)

    @inject
    def create_profiler_interface(
        self,
        entity: Table,
        config: TableConfig | None,
        schema_entity: DatabaseSchema,
        database_entity: Database,
        profiler_resolver: Inject[type[ProfilerResolver]] = None,
    ) -> ProfilerInterface:
        """Create the appropriate profiler interface based on processing engine."""
        if profiler_resolver is None:
            raise DependencyNotFoundError(
                "ProfilerResolver dependency not found. Please ensure the ProfilerResolver is properly registered."
            )

        # NOTE: For some reason I do not understand, if we instantiate this on the __init__ method, we break the
        # autoclassification workflow. This should be fixed. There should not be an impact on AutoClassification.
        # We have an issue to track this here: https://github.com/open-metadata/OpenMetadata/issues/21790
        self.source_config = DatabaseServiceProfilerPipeline.model_validate(self.config.source.sourceConfig.config)

        sampler_class, profiler_class = profiler_resolver.resolve(
            processing_engine=self.get_processing_engine(self.source_config),
            service_type=ServiceType.Database,
            source_type=self._interface_type,
        )

        default_sample_config = self._build_default_sample_config()
        sampler_interface: SamplerInterface = sampler_class.create(
            service_connection_config=self.service_conn_config,
            ometa_client=self.ometa_client,
            entity=entity,
            config=DatabaseSamplerConfig(
                sample_config=get_profile_sample_config(
                    entity=entity,
                    schema_entity=schema_entity,
                    database_entity=database_entity,
                    entity_config=config,
                    default_sample_config=default_sample_config,
                ),
                sample_data_count=get_sample_data_count_config(
                    entity=entity,
                    schema_entity=schema_entity,
                    database_entity=database_entity,
                    entity_config=config,
                    default_sample_data_count=SAMPLE_DATA_DEFAULT_COUNT,
                ),
                include_columns=get_include_columns(entity, entity_config=config) or [],
                exclude_columns=get_exclude_columns(entity, entity_config=config) or [],
                partition_details=get_partition_details(
                    entity=entity,
                    entity_config=config,
                    auto_detect_partition=self._auto_detect_partition(),
                ),
                sample_query=get_sample_query(entity=entity, entity_config=config),
                # TODO: Change this when we have the processing engine configuration implemented.
                processing_engine=self.get_processing_engine(self.source_config),
            ),
        )

        profiler_interface: ProfilerInterface = profiler_class.create(
            entity=entity,
            source_config=self.source_config,
            service_connection_config=self.service_conn_config,
            sampler=sampler_interface,
            ometa_client=self.ometa_client,
        )  # type: ignore

        profiler_interface.system_metrics_window = self._system_metrics_window(self.source_config)
        self.interface = profiler_interface
        return self.interface

    @inject
    def get_profiler_runner(
        self,
        entity: Table,
        profiler_config: ProfilerProcessorConfig,
        metrics_registry: Inject[type[MetricRegistry]] = None,
    ) -> Profiler:
        """
        Returns the runner for the profiler
        """
        source_metrics = None
        if metrics_registry is None:
            raise DependencyNotFoundError(
                "MetricRegistry dependency not found. Please ensure the MetricRegistry is properly registered."
            )

        table_config = get_config_for_table(entity, profiler_config)
        schema_entity, database_entity, db_service = get_context_entities(entity=entity, metadata=self.ometa_client)
        profiler_interface = self.create_profiler_interface(entity, table_config, schema_entity, database_entity)

        if self.source_config and self.source_config.metrics:
            source_metrics = [m.value for m in self.source_config.metrics]

        if not profiler_config.profiler and not source_metrics:
            return DefaultProfiler(
                profiler_interface=profiler_interface,
                metrics_registry=metrics_registry,
                include_columns=get_include_columns(entity, table_config),
                exclude_columns=get_exclude_columns(entity, table_config),
                global_profiler_configuration=self.global_profiler_configuration,
                db_service=db_service,
            )

        reference_metrics = profiler_config.profiler.metrics if profiler_config.profiler else source_metrics

        if not reference_metrics:
            metrics = get_default_metrics(
                metrics_registry=metrics_registry,
                table=profiler_interface.table,
                ometa_client=self.ometa_client,
                db_service=db_service,
            )
        else:
            metrics = []
            for name in reference_metrics:
                metric = metrics_registry.get(name)
                if metric is None:
                    logger.warning(f"Metric {name} not found in registry. Skipping this metric.")
                    continue
                if metric.name() in RUNTIME_PROPS_METRICS:
                    logger.warning(
                        f"Metric {name} requires runtime properties and cannot be "
                        f"added as a profiler metric. Skipping this metric."
                    )
                    continue
                if metric.name() in TABLE_PROPS_METRICS:
                    metric = add_props(table=profiler_interface.table)(metric)
                if metric.name() in SYSTEM_PROPS_METRICS:
                    metric = add_props(
                        table=profiler_interface.table,
                        ometa_client=self.ometa_client,
                        db_service=db_service,
                    )(metric)
                metrics.append(metric)

        return Profiler(
            *metrics,  # type: ignore
            profiler_interface=profiler_interface,
            include_columns=get_include_columns(entity, table_config),
            exclude_columns=get_exclude_columns(entity, table_config),
            global_profiler_configuration=self.global_profiler_configuration,
        )
