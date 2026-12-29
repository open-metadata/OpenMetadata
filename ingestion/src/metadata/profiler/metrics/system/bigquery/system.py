"""BigQuery system metric source"""

from __future__ import annotations

from contextlib import closing
from functools import lru_cache
from struct import Struct
from threading import Lock
from typing import TYPE_CHECKING

from metadata.generated.schema.entity.data.table import DmlOperationType, SystemProfile
from metadata.generated.schema.type.basic import Timestamp
from metadata.ingestion.source.database.bigquery.queries import MAX_ROWS_AFFECTED, BigQueryQueryResult
from metadata.profiler.metrics.system.system import (
    DEFAULT_SYSTEM_METRICS_BATCH_SIZE,
    SystemMetricsComputer,
    SystemMetricsWindow,
    TableBatch,
    register_system_metrics,
)
from metadata.profiler.orm.registry import PythonDialects
from metadata.utils import fqn

if TYPE_CHECKING:
    from google.cloud.bigquery.table import TableReference
    from sqlalchemy.orm import Session

    from metadata.generated.schema.entity.services.connections.database.bigQueryConnection import BigQueryConnection

MAX_SYSTEM_PROFILE_BINS = 10_000

# Signed epoch milliseconds, operation index, positive count. Pack only validated rows.
_ROW = Struct(">qBI")
_OPERATIONS = (DmlOperationType.DELETE, DmlOperationType.INSERT, DmlOperationType.UPDATE)
_BATCH_LOOKUP = Lock()
Target = tuple[str, str]


class _TableHistory:
    """Store at most 130,000 payload bytes per table until its turn to publish."""

    def __init__(self):
        self.data = bytearray()
        self.error: str | None = None

    def append(self, row: BigQueryQueryResult) -> None:
        if self.error:
            return
        if row.conflict_job:
            self.error = f"Conflicting records for BigQuery job {row.conflict_job}"
        elif row.rows_affected > MAX_ROWS_AFFECTED:
            self.error = f"BigQuery {row.operation} row count or total is outside the rowsAffected range"
        elif len(self.data) >= MAX_SYSTEM_PROFILE_BINS * _ROW.size:
            self.error = f"More than {MAX_SYSTEM_PROFILE_BINS:,} BigQuery system profile bins match this table"
        else:
            self.data.extend(
                _ROW.pack(row.timestamp_ms, _OPERATIONS.index(DmlOperationType(row.operation)), row.rows_affected)
            )
        if self.error:
            self.data.clear()

    def profiles(self) -> list[SystemProfile]:
        if self.error:
            raise ValueError(self.error)
        return [
            SystemProfile(timestamp=Timestamp(timestamp), operation=_OPERATIONS[operation], rowsAffected=count)
            for timestamp, operation, count in sorted(_ROW.iter_unpack(self.data))
        ]


class _BatchHistory:
    def __init__(self, targets: tuple[Target, ...]):
        self.targets = targets
        self.lock = Lock()
        self.histories: dict[Target, _TableHistory] = {}
        self.failure: str | None = None

    def read(self, computer: BigQuerySystemMetricsComputer, target: Target) -> _TableHistory:
        with self.lock:
            if self.failure is not None:
                raise RuntimeError(self.failure)
            if not self.histories:
                try:
                    self.histories = computer.scan(self.targets)
                except Exception as exc:
                    # A failed page invalidates the batch. Don't bill a retry for each sibling.
                    self.failure = str(exc)
                    raise
            return self.histories[target]


@lru_cache(maxsize=2)
def _batch_history(
    batch: TableBatch, project: str, location: str, projects: tuple[str, ...], window: SystemMetricsWindow
) -> _BatchHistory:
    """Match the fetcher's two-batch window without retaining sessions or clients."""
    targets = []
    for name in batch.table_fqns:
        parts = fqn.split(name)
        if len(parts) == 4 and fqn.unquote_name(parts[1]) == project:
            targets.append((fqn.unquote_name(parts[2]), fqn.unquote_name(parts[3])))
    return _BatchHistory(tuple(dict.fromkeys(targets)))


@register_system_metrics(PythonDialects.BigQuery)
class BigQuerySystemMetricsComputer(SystemMetricsComputer):
    """Collect DML row effects for a physical BigQuery table."""

    def __init__(
        self,
        session: Session,
        destination: TableReference,
        connection: BigQueryConnection,
        window: SystemMetricsWindow,
        job_project_ids: list[str] | None,
        batch: TableBatch | None = None,
    ):
        self.session = session
        self.destination = destination
        self.location = connection.usageLocation or "us"
        self.job_projects = tuple(
            dict.fromkeys((connection.billingProjectId or destination.project, *(job_project_ids or ())))
        )
        self.window = window
        self.batch = batch

    def get_system_metrics(self) -> list[SystemProfile]:
        """Publish profiles only after the complete scan succeeds."""
        try:
            target = (self.destination.dataset_id, self.destination.table_id)
            if self.batch and len(self.batch.table_fqns) <= DEFAULT_SYSTEM_METRICS_BATCH_SIZE:
                # lru_cache permits concurrent misses to construct different locks for the same batch.
                with _BATCH_LOOKUP:
                    history = _batch_history(
                        self.batch, self.destination.project, self.location, self.job_projects, self.window
                    )
                if target in history.targets:
                    return history.read(self, target).profiles()
            return self.scan((target,))[target].profiles()
        except Exception as exc:
            projects = ", ".join(self.job_projects)
            raise RuntimeError(
                f"BigQuery system metrics for {self.destination} in {self.location} across {projects} failed: {exc}"
            ) from exc

    def scan(self, targets: tuple[Target, ...]) -> dict[Target, _TableHistory]:
        if len(targets) > DEFAULT_SYSTEM_METRICS_BATCH_SIZE:
            raise ValueError("BigQuery system metrics batch exceeds the table limit")
        histories = {target: _TableHistory() for target in targets}
        with closing(
            BigQueryQueryResult.get_for_tables(
                self.session,
                self.destination.project,
                targets,
                self.job_projects,
                self.location,
                self.window.start,
                self.window.end,
            )
        ) as rows:
            for row in rows:
                histories[(row.dataset_id, row.table_id)].append(row)
        return histories
