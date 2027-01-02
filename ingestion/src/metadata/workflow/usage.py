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
Usage Workflow Definition
"""

import shutil
import uuid
from pathlib import Path

from metadata.config.common import WorkflowExecutionError
from metadata.ingestion.api.steps import BulkSink, Processor, Source, Stage
from metadata.ingestion.bulksink.metadata_usage import MetadataUsageBulkSink
from metadata.utils.importer import (
    DynamicImportException,
    import_bulk_sink_type,
    import_from_module,
    import_processor_class,
    import_stage_class,
)
from metadata.utils.life_cycle_utils import get_read_only_query_type
from metadata.utils.logger import ingestion_logger
from metadata.utils.service_spec.service_spec import BaseSpec
from metadata.workflow.ingestion import IngestionWorkflow

logger = ingestion_logger()


class UsageWorkflow(IngestionWorkflow):
    """
    Usage ingestion workflow implementation.
    """

    def set_steps(self):
        # We keep the source registered in the workflow
        self.source = self._get_source()
        processor = self._get_processor()
        stage = self._get_stage()
        bulk_sink = self._get_bulk_sink()

        self.steps = (processor, stage, bulk_sink)

    def _get_source(self) -> Source:
        # Source that we are ingesting, e.g., mysql, looker or kafka
        source_type = self.config.source.type.lower()
        if not self.config.source.serviceName:
            raise WorkflowExecutionError(
                "ServiceName is required field for executing the Usage Workflow. "
                "You can find more information on how to build the YAML "
                "configuration here: https://docs.open-metadata.org/connectors"
            )

        source_class = self.import_source_class()
        source: Source = source_class.create(self.config.source.model_dump(), self.metadata)
        logger.debug(f"Source type:{source_type},{source_class} configured")
        source.prepare()
        logger.debug(f"Source type:{source_type},{source_class}  prepared")

        return source

    def _get_processor(self) -> Processor:
        """Load the processor class"""
        processor_type = self.config.processor.type
        processor_class = import_processor_class(processor_type=processor_type)
        processor_config = self.config.processor.model_dump().get("config", {})
        processor: Processor = processor_class.create(
            processor_config,
            self.metadata,
            connection_type=str(self.config.source.serviceConnection.root.config.type.value),
        )
        logger.debug(f"Processor Type: {processor_type}, {processor_class} configured")

        return processor

    def _isolate_staging_dir(self, config: dict) -> dict:
        """Point a step at a per-execution staging subdirectory.

        The table-usage stage clears its staging directory on startup and
        the metadata-usage bulk sink removes it on close. When concurrent
        executions share the configured directory, one execution therefore
        deletes the other's staged files (FileNotFoundError / lost usage
        data). Giving each execution its own subdirectory under the
        configured base keeps the stage and its bulk sink together while
        isolating concurrent executions from each other.
        """
        base = config.get("filename")
        if not base:
            return config
        # Equivalent spellings of one directory (e.g. ".../usage" for the
        # stage and ".../usage/." for the bulk sink) must share the same
        # execution subdirectory, so compare resolved paths, not raw text.
        resolved = str(Path(base).expanduser().resolve())
        # Cache per resolved base: if the stage and the bulk sink are
        # configured with different filenames, each keeps its own stable
        # execution subdirectory instead of the later call replacing the
        # earlier one (which would desync writer and reader).
        cache = self.__dict__.setdefault("_staging_dirs", {})
        if resolved not in cache:
            cache[resolved] = str(Path(resolved) / uuid.uuid4().hex)
        return {**config, "filename": cache[resolved]}

    def _discard_staging_dir(self) -> None:
        """Remove this execution's staging subdirectories, if created."""
        for staging_dir in getattr(self, "_staging_dirs", {}).values():
            shutil.rmtree(staging_dir, ignore_errors=True)

    def _get_stage(self) -> Stage:
        """Load the Stage class"""
        stage_type = self.config.stage.type
        stage_class = import_stage_class(stage_type=stage_type)
        stage_config = self._isolate_staging_dir(self.config.stage.model_dump().get("config", {}))
        stage: Stage = stage_class.create(stage_config, self.metadata)
        logger.debug(f"Stage Type: {stage_type}, {stage_class} configured")

        return stage

    def _get_bulk_sink(self) -> BulkSink:
        """Load the BulkSink class"""
        bulk_sink_type = self.config.bulkSink.type
        bulk_sink_class = import_bulk_sink_type(bulk_sink_type=bulk_sink_type)
        bulk_sink_config = self._isolate_staging_dir(self.config.bulkSink.model_dump().get("config", {}))
        bulk_sink = None
        try:
            bulk_sink = bulk_sink_class.create(bulk_sink_config, self.metadata)
            if isinstance(bulk_sink, MetadataUsageBulkSink) and self.config.source.serviceName:
                connection = self.config.source.serviceConnection
                if connection is None or connection.root.config is None or connection.root.config.type is None:
                    raise WorkflowExecutionError("A service connection type is required for usage table resolution")
                bulk_sink.table_service_types = {self.config.source.serviceName: connection.root.config.type.value}
                self._set_life_cycle_query_type(bulk_sink, connection.root.config.type.value)
        except Exception:
            # Workflow cleanup is not registered yet at this point, so a
            # failed bulk-sink setup (create or the validation after it)
            # would otherwise leak the created sink and the stage's
            # per-execution staging subdirectory.
            if bulk_sink is not None:
                try:
                    bulk_sink.close()
                except Exception:
                    logger.debug("Failed to close bulk sink after setup failure", exc_info=True)
            self._discard_staging_dir()
            raise
        logger.info("BulkSink type:%s,%s configured", bulk_sink_type, bulk_sink_class)

        return bulk_sink

    def _set_life_cycle_query_type(self, bulk_sink: MetadataUsageBulkSink, service_type: str) -> None:
        """An unavailable provider policy must not restore unsupported source-change inference."""
        try:
            service_spec = BaseSpec.get_for_source(self.service_type, service_type.lower())
        except DynamicImportException as exc:
            logger.warning(
                "Unable to load usage lifecycle policy for %s; only access observations will be inferred: %s",
                service_type,
                exc,
            )
            bulk_sink.life_cycle_query_type = get_read_only_query_type
        else:
            if service_spec.usage_life_cycle_query_type:
                bulk_sink.life_cycle_query_type = import_from_module(service_spec.usage_life_cycle_query_type)
