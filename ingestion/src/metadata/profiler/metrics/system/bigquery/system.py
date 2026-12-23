"""BigQuery system metric source"""

from __future__ import annotations

from contextlib import closing
from typing import TYPE_CHECKING

from metadata.generated.schema.entity.data.table import DmlOperationType, SystemProfile
from metadata.generated.schema.type.basic import Timestamp
from metadata.ingestion.source.database.bigquery.queries import BigQueryQueryResult
from metadata.profiler.metrics.system.system import (
    SystemMetricsComputer,
    SystemMetricsWindow,
    register_system_metrics,
)
from metadata.profiler.orm.registry import PythonDialects

if TYPE_CHECKING:
    from google.cloud.bigquery.table import TableReference
    from sqlalchemy.orm import Session

    from metadata.generated.schema.entity.services.connections.database.bigQueryConnection import BigQueryConnection

MAX_SYSTEM_PROFILE_BINS = 10_000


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
    ):
        self.session = session
        self.destination = destination
        self.location = connection.usageLocation or "us"
        self.job_projects = tuple(
            dict.fromkeys((connection.billingProjectId or destination.project, *(job_project_ids or ())))
        )
        self.window = window

    def get_system_metrics(self) -> list[SystemProfile]:
        """Publish profiles only after the complete scan succeeds."""
        try:
            return self._collect_profiles()
        except Exception as exc:
            projects = ", ".join(self.job_projects)
            raise RuntimeError(
                f"BigQuery system metrics for {self.destination} in {self.location} across {projects} failed: {exc}"
            ) from exc

    def _collect_profiles(self) -> list[SystemProfile]:
        profiles = []
        with closing(
            BigQueryQueryResult.get_for_table(
                self.session, self.destination, self.job_projects, self.location, self.window.start, self.window.end
            )
        ) as rows:
            for row in rows:
                if len(profiles) >= MAX_SYSTEM_PROFILE_BINS:
                    raise ValueError(
                        f"More than {MAX_SYSTEM_PROFILE_BINS:,} BigQuery system profile bins match this table"
                    )
                profiles.append(
                    SystemProfile(
                        timestamp=Timestamp(row.timestamp_ms),
                        operation=DmlOperationType(row.operation),
                        rowsAffected=row.rows_affected,
                    )
                )
        return profiles
