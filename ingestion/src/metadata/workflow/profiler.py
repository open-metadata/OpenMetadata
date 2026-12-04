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
Workflow definition for the profiler
"""

from typing import Any, cast

from metadata.generated.schema.metadataIngestion.workflow import OpenMetadataWorkflowConfig
from metadata.ingestion.api.steps import Processor, Sink, Source
from metadata.ingestion.connections.secrets import copy_connection_settings
from metadata.ingestion.source.connections import test_connection_common
from metadata.profiler.processor.processor import ProfilerProcessor
from metadata.profiler.source.metadata import OpenMetadataSource
from metadata.utils.helpers import with_docker_host, with_service_connection
from metadata.utils.importer import import_sink_class
from metadata.utils.logger import profiler_logger
from metadata.utils.ssl_manager import SSLManager, check_ssl_and_init
from metadata.workflow.ingestion import IngestionWorkflow

logger = profiler_logger()


class ProfilerWorkflow(IngestionWorkflow):
    """
    Profiler ingestion workflow implementation

    We check the source connection test when initializing
    this workflow. No need to do anything here if this does not pass
    """

    def __init__(self, config):
        super().__init__(config)
        self.workflow_config.successThreshold = 80

    def _get_source_class(self):
        self.import_source_class()
        return OpenMetadataSource

    def set_steps(self):
        working_config = self.test_connection()
        source_class = self._get_source_class()
        self.source = cast("Source", source_class.create(working_config.model_dump(exclude_unset=True), self.metadata))
        profiler_processor = self._get_profiler_processor(config=working_config)
        self.steps = (profiler_processor, self._get_sink())

    def test_connection(self) -> OpenMetadataWorkflowConfig:
        """Return effective settings, never temporary test certificate paths."""
        working_config = copy_connection_settings(self.config)
        assert working_config.source.serviceConnection is not None
        configured = working_config.source.serviceConnection.root.config
        assert configured is not None
        source_config_class = type(configured)
        configured = source_config_class.model_validate(configured.model_dump(exclude_unset=True))
        try:
            self._test_connection_settings(configured)
        except Exception:
            host = getattr(configured, "hostPort", None)
            if host is None or "localhost" not in str(host):
                raise
            configured = with_docker_host(configured)
            self._test_connection_settings(configured)
        working_config.source = with_service_connection(working_config.source, configured)
        return working_config

    def _test_connection_settings(self, configured: Any) -> None:
        working = copy_connection_settings(configured)
        manager = check_ssl_and_init(working)
        try:
            if isinstance(manager, SSLManager):
                working = manager.setup_ssl(working)
            test_connection_common(self.metadata, None, working)
        finally:
            if isinstance(manager, SSLManager):
                manager.cleanup_temp_files()

    def _get_sink(self) -> Sink:
        sink_type = self.config.sink.type
        sink_class = import_sink_class(sink_type=sink_type)
        sink_config = self.config.sink.model_dump(exclude_unset=True).get("config", {})
        sink: Sink = sink_class.create(sink_config, self.metadata)
        logger.debug(f"Sink type:{self.config.sink.type}, {sink_class} configured")

        return sink

    def _get_profiler_processor(self, config: OpenMetadataWorkflowConfig | None = None) -> Processor:
        config = config or self.config
        return cast("Processor", ProfilerProcessor.create(config.model_dump(exclude_unset=True), self.metadata))
