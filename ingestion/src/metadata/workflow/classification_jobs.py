#  Copyright 2026 Collate
#  Licensed under the Collate Community License, Version 1.0 (the "License");
#  you may not use this file except in compliance with the License.
#  You may obtain a copy of the License at
#  https://github.com/open-metadata/OpenMetadata/blob/main/ingestion/LICENSE
#  Unless required by applicable law or agreed to in writing, software
#  distributed under the License is distributed on an "AS IS" BASIS,
#  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
#  See the License for the specific language governing permissions and
#  limitations under the License.
"""Complete table jobs with reusable, independently owned pipeline resources."""

from collections.abc import Callable, Iterable
from concurrent.futures import FIRST_COMPLETED, Future, ThreadPoolExecutor, wait
from contextlib import ExitStack, suppress
from dataclasses import dataclass
from itertools import count
from queue import SimpleQueue
from threading import Event, get_ident, local
from typing import TYPE_CHECKING

from metadata.ingestion.api.status import Status
from metadata.ingestion.api.step import ReturnStep
from metadata.pii.base_processor import AutoClassificationProcessor
from metadata.pii.model_loading import ClassificationModelLoadError
from metadata.profiler.source.model import ProfilerSourceAndEntity
from metadata.utils.auto_classification_logging import classification_worker, classification_worker_logs
from metadata.utils.logger import StatusWarningHandler, profiler_logger

if TYPE_CHECKING:
    from uuid import UUID

    from metadata.ingestion.api.models import Entity

logger = profiler_logger()


def _close_resource(close: Callable[[], None]) -> None:
    try:
        close()
    except Exception as error:
        logger.warning("Error closing classification worker resource: %s", error)


@dataclass(frozen=True)
class TableClassificationResult:
    statuses: tuple[Status, ...]
    model_load_failure: ClassificationModelLoadError | None = None


class TableClassificationWorker:
    def __init__(self, steps: tuple[ReturnStep, ...], cleanup: ExitStack) -> None:
        self.steps = steps
        self._cleanup = cleanup

    def process(self, record: ProfilerSourceAndEntity, cancel_event: Event) -> TableClassificationResult:
        thread_id = get_ident()
        for step in self.steps:
            step.status = Status.model_validate({})
            step._warning_handler = StatusWarningHandler(step.status)
            step._warning_handler.addFilter(lambda log_record: log_record.thread == thread_id)
        processed: Entity | None = record
        model_failure = None
        for step in self.steps:
            if processed is None or cancel_event.is_set():
                break
            processed = step.run(processed)
            if isinstance(step, AutoClassificationProcessor) and step.model_load_failure is not None:
                failure = step.model_load_failure
                # The original exception retains frames containing sampled rows.
                model_failure = ClassificationModelLoadError(
                    failure.model_name, failure.requested_language, failure.effective_language, failure.phase
                )
                step.model_load_failure = model_failure
                break
        return TableClassificationResult(tuple(step.get_status() for step in self.steps), model_failure)

    def close(self) -> None:
        self._cleanup.close()


def run_table_classification(
    records: Iterable[ProfilerSourceAndEntity],
    worker_factory: Callable[[], TableClassificationWorker],
    on_complete: Callable[[TableClassificationResult], None],
    *,
    max_workers: int,
) -> None:
    cancel_event = Event()
    workers: SimpleQueue[tuple[int, TableClassificationWorker]] = SimpleQueue()
    thread_worker = local()
    worker_ids = count(1)

    def process(record: ProfilerSourceAndEntity) -> TableClassificationResult:
        if not hasattr(thread_worker, "worker"):
            thread_worker.number = next(worker_ids)
            with classification_worker(thread_worker.number):
                thread_worker.worker = worker_factory()
            workers.put((thread_worker.number, thread_worker.worker))
        with classification_worker(thread_worker.number):
            return thread_worker.worker.process(record, cancel_event)

    pending: dict[Future[TableClassificationResult], UUID] = {}

    def collect_completed() -> None:
        completed, _ = wait(pending, return_when=FIRST_COMPLETED)
        for future in completed:
            del pending[future]
            on_complete(future.result())

    with classification_worker_logs():
        try:
            with ThreadPoolExecutor(max_workers=max_workers, thread_name_prefix="classification") as executor:
                try:
                    for record in records:
                        table_id = record.entity.id.root
                        while len(pending) == max_workers or table_id in pending.values():
                            collect_completed()
                        pending[executor.submit(process, record)] = table_id
                    while pending:
                        collect_completed()
                except BaseException:
                    cancel_event.set()
                    for future in pending:
                        future.cancel()
                    raise
        except BaseException:
            # The executor has joined, so completed writes can still enter the
            # workflow summary without replacing the discovery/worker error.
            completed, _ = wait(pending, timeout=0)
            for future in completed:
                with suppress(Exception):
                    on_complete(future.result())
            raise
        finally:
            while not workers.empty():
                number, worker = workers.get()
                with classification_worker(number):
                    _close_resource(worker.close)
