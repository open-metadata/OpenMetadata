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
Profiler Processor Step
"""

import traceback
from collections import deque
from collections.abc import Iterator
from concurrent.futures import FIRST_COMPLETED, Future
from concurrent.futures import wait as wait_for_workers
from tempfile import TemporaryFile
from typing import cast

from metadata.generated.schema.entity.data.table import Table
from metadata.generated.schema.entity.services.ingestionPipelines.status import (
    StackTraceError,
)
from metadata.generated.schema.metadataIngestion.databaseServiceProfilerPipeline import (
    DatabaseServiceProfilerPipeline,  # noqa: TC001
)
from metadata.generated.schema.metadataIngestion.workflow import (
    OpenMetadataWorkflowConfig,
)
from metadata.ingestion.api.models import Either
from metadata.ingestion.api.parser import parse_workflow_config_gracefully
from metadata.ingestion.api.step import Step  # noqa: TC001
from metadata.ingestion.api.steps import Processor
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.profiler.api.models import ProfilerProcessorConfig, ProfilerResponse
from metadata.profiler.constants import MAX_THREADS
from metadata.profiler.processor.core import Profiler
from metadata.profiler.source.model import ProfilerSourceAndEntity
from metadata.utils.dependency_injector.dependency_injector import (
    DependencyNotFoundError,
    Inject,
    inject,
)
from metadata.utils.logger import profiler_logger

logger = profiler_logger()


# Each database source owns a connection configuration and a temporary file.
MAX_DEFERRED_SOURCES = 50


class _DeferredScans:
    """Keep one source per database and spool table snapshots without serializing credentials."""

    def __init__(self, record: ProfilerSourceAndEntity):
        self.source = record.profiler_source
        self.file = TemporaryFile()  # noqa: SIM115 - closed on drain or processor shutdown
        self.offset = 0
        self.count = 0

    def append(self, table: Table) -> None:
        end = self.file.seek(0, 2)
        try:
            self.file.write(table.model_dump_json().encode() + b"\n")
            self.file.flush()
        except OSError:
            self.file.truncate(end)
            raise
        self.count += 1

    def pop(self) -> ProfilerSourceAndEntity:
        self.file.seek(self.offset)
        line = self.file.readline()
        if not line:
            raise OSError("Unexpected end of deferred scan file")
        self.offset = self.file.tell()
        self.count -= 1
        table = Table.model_validate_json(line)
        return ProfilerSourceAndEntity.model_construct(profiler_source=self.source, entity=table)

    def close(self) -> None:
        try:
            self.file.close()
        except OSError as exc:
            logger.warning("Failed to close deferred scan file: %s", exc)


class ProfilerProcessor(Processor):
    """
    This processor is in charge of getting the profiler source and entity coming from
    the OpenMetadataSource and compute the metrics.
    """

    @inject
    def __init__(
        self,
        config: OpenMetadataWorkflowConfig,
        profiler_config_class: Inject[type[ProfilerProcessorConfig]] = None,
    ):
        if profiler_config_class is None:
            raise DependencyNotFoundError(
                "ProfilerProcessorConfig class not found. Please ensure the ProfilerProcessorConfig is properly registered."
            )

        super().__init__()

        self.config = config
        self.profiler_config = profiler_config_class.model_validate(self.config.processor.model_dump().get("config"))
        self.source_config: DatabaseServiceProfilerPipeline = cast(
            "DatabaseServiceProfilerPipeline",
            self.config.source.sourceConfig.config,
        )  # Used to satisfy type checked

        self._staging_limit = max(1, min(self.source_config.threadCount or 1, MAX_THREADS))
        self._pending: set[Future] = set()
        self._deferred: deque[_DeferredScans] = deque()

    def _staging_full(self) -> bool:
        self._pending = {future for future in self._pending if not future.done()}
        return len(self._pending) >= self._staging_limit

    def _wait_for_capacity(self) -> None:
        while self._staging_full():
            done, _ = wait_for_workers(
                self._pending, timeout=max(1, self.source_config.timeoutSeconds or 60), return_when=FIRST_COMPLETED
            )
            if not done:
                logger.warning(
                    "Still waiting for a profiler worker, %d scans queued", sum(scans.count for scans in self._deferred)
                )

    def _defer_system(self, record: ProfilerSourceAndEntity) -> bool:
        if not isinstance(record.entity, Table):
            return False
        try:
            if not self._deferred or self._deferred[-1].source is not record.profiler_source:
                self._deferred.append(_DeferredScans(record))
            self._deferred[-1].append(record.entity)
        except OSError as exc:
            if self._deferred and not self._deferred[-1].count:
                self._deferred.pop().close()
            logger.warning("Cannot queue system scan, waiting for a worker to run it inline: %s", exc)
            self._wait_for_capacity()
            return False
        return True

    def drain_system_profiles(self, *, wait: bool) -> Iterator[ProfilerResponse]:
        """Wait for capacity only at the source limit or when finishing the workflow."""
        while self._deferred:
            if self._staging_full():
                if not wait and len(self._deferred) < MAX_DEFERRED_SOURCES:
                    break
                self._wait_for_capacity()
                continue
            scans = self._deferred[0]
            pending = scans.count
            try:
                record = scans.pop()
            except (OSError, ValueError) as exc:
                if scans.count == pending:
                    error = f"Unreadable deferred scan file with {scans.count} pending scans: {exc}"
                    scans.count = 0
                else:
                    error = "Invalid table snapshot in deferred system scan"
                self.status.failed(
                    StackTraceError(
                        name="System profile", error=error, stackTrace="".join(traceback.format_tb(exc.__traceback__))
                    )
                )
                continue
            finally:
                if not scans.count:
                    self._deferred.popleft().close()
            result = self._process(record, system_only=True)
            if result.right is not None:
                yield result.right

    @property
    def name(self) -> str:
        return "Profiler"

    def _run(self, record: ProfilerSourceAndEntity) -> Either[ProfilerResponse]:
        return self._process(record, system_only=False)

    def _get_runner(self, record: ProfilerSourceAndEntity) -> Profiler:
        runner = record.profiler_source.get_profiler_runner(record.entity, self.profiler_config)
        if runner is None:
            raise ValueError("Source did not provide a profiler runner")
        return runner

    def _process(self, record: ProfilerSourceAndEntity, *, system_only: bool) -> Either[ProfilerResponse]:
        if not record.entity.columns:
            logger.warning(
                "Table '%s' has no columns — continuing to run profiler for table-level metrics",
                record.entity.fullyQualifiedName.root,
            )

        profiler_runner: Profiler | None = None
        try:
            profiler_runner = self._get_runner(record)
            profiler_runner.profiler_interface.stage_system_profiles = (
                self.config.sink is not None and self.config.sink.type.replace("_", "-") == "metadata-rest"
            )
            if system_only:
                profile = profiler_runner.process_deferred_system()
            else:
                if (
                    self._staging_full()
                    and profiler_runner.profiler_interface.stage_system_profiles
                    and profiler_runner.metric_filter.system_metrics
                ):
                    profiler_runner.defer_system = True
                profile = profiler_runner.process()
                if profiler_runner.defer_system and not self._defer_system(record):
                    inline = profiler_runner.process_deferred_system()
                    if inline is not None:
                        profile.system_profile_scan = inline.system_profile_scan
                if profile.profile is None and profile.system_profile_scan is None:
                    profile = None
        except Exception as exc:
            self.status.failed(
                StackTraceError(
                    name=record.entity.fullyQualifiedName.root,
                    error=f"Unexpected exception processing entity {record.entity.fullyQualifiedName.root}: {exc}",
                    stackTrace=traceback.format_exc(),
                )
            )
        else:
            self.status.records.extend(profiler_runner.profiler_interface.status.records)
            return Either(right=profile)
        finally:
            if profiler_runner is not None:
                interface = profiler_runner.profiler_interface
                self.status.failures.extend(interface.status.failures)
                self._pending.update(interface.pending_staging)
                profiler_runner.close()

        return Either()

    @classmethod
    def create(cls, config_dict: dict, _: OpenMetadata, pipeline_name: str | None = None) -> "Step":
        config = parse_workflow_config_gracefully(config_dict)
        return cls(config=config)

    def close(self) -> None:
        while self._deferred:
            self._deferred.popleft().close()
