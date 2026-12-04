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
Data Sampler for the PII Workflow
"""

from __future__ import annotations

import traceback
from collections import OrderedDict
from typing import TYPE_CHECKING, Any, cast

from pydantic import BaseModel

from metadata.generated.schema.configuration.profilerConfiguration import (
    ProfilerConfiguration,
)
from metadata.generated.schema.entity.services.ingestionPipelines.status import (
    StackTraceError,
)
from metadata.generated.schema.metadataIngestion.workflow import (
    OpenMetadataWorkflowConfig,  # noqa: TC001
)
from metadata.ingestion.api.models import Either
from metadata.ingestion.api.parser import parse_workflow_config_gracefully
from metadata.ingestion.api.step import Step  # noqa: TC001
from metadata.ingestion.api.steps import Processor
from metadata.ingestion.ometa.ometa_api import OpenMetadata  # noqa: TC001
from metadata.pii.types import ClassifiableEntityType  # noqa: TC001
from metadata.profiler.api.models import (
    ProfilerProcessorConfig,
    processor_config_payload,
)
from metadata.profiler.source.metadata import ProfilerSourceAndEntity  # noqa: TC001
from metadata.sampler.entity_adapters import (
    EntityAdapter,
    adapter_for,
    adapter_for_pipeline,
)
from metadata.sampler.models import SampleData, SamplerResponse
from metadata.utils.auto_classification_logging import AutoClassificationStage, stage
from metadata.utils.dependency_injector.dependency_injector import (
    DependencyNotFoundError,
    Inject,
    inject,
)
from metadata.utils.logger import profiler_logger
from metadata.utils.service_spec.service_spec import import_sampler_class

if TYPE_CHECKING:
    from metadata.sampler.sampler_interface import SamplerInterface

logger = profiler_logger()

# One shared connection per database the run touches; see ADR:2026-12-02-auto-classification-shares-one-sampler-engine-per-database.
MAX_SHARED_CONNECTIONS = 32


class SamplerProcessor(Processor):
    """Use the profiler interface to fetch the sample data"""

    @inject
    def __init__(
        self,
        config: OpenMetadataWorkflowConfig,
        metadata: OpenMetadata,
        profiler_config_class: Inject[type[ProfilerProcessorConfig]] = None,
    ):
        if profiler_config_class is None:
            raise DependencyNotFoundError(
                "ProfilerProcessorConfig class not found. Please ensure the ProfilerProcessorConfig is properly registered."
            )

        super().__init__()

        self.config = config
        self.metadata = metadata

        self.source_config = self.config.source.sourceConfig.config

        self.profiler_config = profiler_config_class.model_validate(processor_config_payload(self.config.processor))

        self._interface_type: str = config.source.type.lower()

        _adapter = adapter_for_pipeline(self.source_config)
        if _adapter is None:
            raise ValueError(
                f"Could not determine service type from config. "
                f"Config type: {type(self.source_config).__name__}, "
                f"Interface type: {self._interface_type}. "
                f"This indicates a configuration parsing issue."
            )
        self.service_type = _adapter.service_type

        self.sampler_class = import_sampler_class(self.service_type, source_type=self._interface_type)
        self._connections: OrderedDict[str, Any] = OrderedDict()

        self._sample_data_config = None
        settings = self.metadata.get_profiler_config_settings()
        if settings:
            profiler_cfg = cast(ProfilerConfiguration, settings.config_value)  # noqa: TC006
            self._sample_data_config = profiler_cfg.sampleDataConfig

    @property
    def name(self) -> str:
        return "Sampler"

    def _run(self, record: ProfilerSourceAndEntity) -> Either[SamplerResponse]:
        """Fetch the sample data and pass it down the pipeline"""
        entity = record.entity
        entity_fqn = entity.fullyQualifiedName.root if entity.fullyQualifiedName else type(entity).__name__
        adapter = adapter_for(entity)
        if adapter is None:
            return Either(
                left=StackTraceError(
                    name=entity_fqn,
                    error=f"Unsupported entity type {type(entity).__name__} for sampling",
                    stackTrace="".join(traceback.format_list(traceback.extract_stack())),
                ),
                right=None,
            )
        if not adapter.get_columns(entity):
            logger.warning(
                "Skipping sampler for %s '%s': no columns found",
                type(entity).__name__,
                entity_fqn,
            )
            return Either(left=None, right=None)
        return self._run_for_entity(entity, entity_fqn, record, adapter)

    def _run_for_entity(
        self, entity: object, entity_fqn: str, record: ProfilerSourceAndEntity, adapter: EntityAdapter
    ) -> Either[SamplerResponse]:
        shared_key = None
        try:
            sampler_kwargs = adapter.build_sampler_kwargs(
                self.config,
                self.metadata,
                entity,
                self.profiler_config,
                self.source_config,
            )
            if sampler_kwargs is None:
                return Either(
                    left=StackTraceError(
                        name=entity_fqn,
                        error=(
                            f"Could not build sampler context for [{entity_fqn}]. "
                            f"The search index may not be available or the entity has not been indexed yet. "
                            f"Please ensure the Elasticsearch index is properly configured and try reindexing."
                        ),
                        stackTrace="".join(traceback.format_list(traceback.extract_stack())),
                    ),
                    right=None,
                )
            shared_key = self._shared_connection_key(sampler_kwargs)
            sampler_interface: SamplerInterface = self.sampler_class.create(
                **self._with_shared_connection(sampler_kwargs, shared_key)
            )
            sampling_failed = True
            try:
                with stage(AutoClassificationStage.SAMPLE_FETCH):
                    data = sampler_interface.generate_sample_data(self._sample_data_config)
                sample_data = SampleData(
                    data=data,
                    store=bool(
                        self.source_config is not None
                        and self.source_config.storeSampleData  # pyright: ignore[reportAttributeAccessIssue]
                        and (self._sample_data_config is None or self._sample_data_config.storeSampleData)
                    ),
                )
                sampling_failed = False
            finally:
                try:
                    sampler_interface.close()
                except Exception:
                    if not sampling_failed:
                        raise
                    logger.warning("Failed to close sampler for [%s] after sampling failed", entity_fqn, exc_info=True)
            return Either(
                right=SamplerResponse(
                    entity=cast("ClassifiableEntityType", entity),
                    sample_data=sample_data,
                )
            )
        except Exception as exc:
            if self.sampler_class.is_skippable_sampling_error(exc):
                self.status.warning(
                    entity_fqn,
                    f"Skipping sample collection for [{entity_fqn}]: {exc}",
                )
                return Either(left=None, right=None)
            self._drop_shared_connection(shared_key)
            return Either(
                left=StackTraceError(
                    name=entity_fqn,
                    error=f"Unexpected exception processing entity {entity_fqn}: {exc}",
                    stackTrace=traceback.format_exc(),
                ),
                right=None,
            )

    @classmethod
    def create(
        cls,
        config_dict: dict,
        metadata: OpenMetadata,
        pipeline_name: str | None = None,
    ) -> Step:
        config = parse_workflow_config_gracefully(config_dict)
        return cls(config=config, metadata=metadata)

    @staticmethod
    def _shared_connection_key(sampler_kwargs: dict) -> str | None:
        """None when the entity must not share a connection: a custom sample query can
        leave session state (USE CATALOG, USE DATABASE) that would redirect the next table."""
        config = sampler_kwargs.get("service_connection_config")
        if not isinstance(config, BaseModel) or getattr(sampler_kwargs.get("config"), "sample_query", None):
            return None
        return config.model_dump_json()

    def _with_shared_connection(self, sampler_kwargs: dict, key: str | None) -> dict:
        """Reuse one connection per database across entities: building one per entity
        costs an engine, a credential lookup and a new warehouse session every time."""
        if key is None:
            return sampler_kwargs
        connection = self._connections.pop(key, None) or self.sampler_class.build_connection(
            sampler_kwargs["service_connection_config"]
        )
        if connection is None:
            return sampler_kwargs
        self._connections[key] = connection
        if len(self._connections) > MAX_SHARED_CONNECTIONS:
            self._connections.popitem(last=False)[1].dispose()
        return {**sampler_kwargs, "connection": connection}

    def _drop_shared_connection(self, key: str | None) -> None:
        """After a failure the next entity builds a new engine: some dialects (Databricks)
        never invalidate a dropped session, and engines built with a short-lived token
        (RDS IAM, Azure AD) cannot open a replacement connection once it expires."""
        connection = self._connections.pop(key, None) if key else None
        if connection is not None:
            connection.dispose()

    def close(self) -> None:
        for connection in self._connections.values():
            connection.dispose()
        self._connections.clear()
