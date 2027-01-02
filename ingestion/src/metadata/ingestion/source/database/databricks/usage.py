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
Databricks usage module
"""

import traceback
from collections.abc import Iterable
from datetime import date, timedelta

from sqlalchemy import text

from metadata.generated.schema.entity.data.table import Table
from metadata.generated.schema.entity.services.ingestionPipelines.status import (
    StackTraceError,
)
from metadata.generated.schema.type.usageRequest import UsageRequest
from metadata.ingestion.api.models import Either
from metadata.ingestion.ometa.utils import model_str
from metadata.ingestion.source.database.databricks.queries import (
    DATABRICKS_TABLE_USAGE,
)
from metadata.ingestion.source.database.databricks.query_parser import (
    DatabricksQueryParserSource,
)
from metadata.ingestion.source.database.usage_source import UsageSource
from metadata.utils import fqn
from metadata.utils.logger import ingestion_logger

logger = ingestion_logger()


class DatabricksUsageSource(DatabricksQueryParserSource, UsageSource):
    """
    Databricks Usage Source

    Usage is counted from the read and write events in system.access.table_lineage,
    inside the workspace, and published as counts per table and day. No query text is
    read, so the Queries tab, joins and query cost are not populated.
    """

    def _iter(self, *_, **__) -> Iterable[Either]:
        day = self.start.date()
        while day < self.end.date():
            yield from self._publish_day(day)
            day += timedelta(days=1)

    def _publish_day(self, day: date) -> Iterable[Either]:
        try:
            rows = self._read_table_usage(day)
        except Exception as exc:
            logger.debug(traceback.format_exc())
            yield self._failure(
                f"Table usage {day}", f"Failed to read table usage for {day} from system.access.table_lineage: {exc}"
            )
            return
        for row in rows:
            yield from self._publish_table_usage(row)

    def _read_table_usage(self, day: date) -> list:
        """
        Read one day's counts and close the result before any is published. Databricks
        drops a result held open for hours, which looking up and publishing every table
        can take on a large metastore, and a day at a time keeps no more than one row per
        table used that day in memory, however long the lookback.
        """
        query = DATABRICKS_TABLE_USAGE.format(start_date=day, end_date=day + timedelta(days=1))
        rows = []
        for engine in self.get_engine():
            with engine.connect() as connection:  # pyright: ignore[reportOptionalMemberAccess]
                rows.extend(connection.execute(text(query)).fetchall())
        return rows

    def _publish_table_usage(self, row) -> Iterable[Either]:
        try:
            table = self._get_table(row.table_full_name)
            if table is None:
                logger.debug("Skipping usage of %s: not ingested in this service", row.table_full_name)
                return
            self.metadata.publish_table_usage(table, UsageRequest(date=str(row.usage_date), count=row.usage_count))
            self.status.scanned(f"Table: {model_str(table.fullyQualifiedName)}")
        except Exception as exc:
            logger.debug(traceback.format_exc())
            yield self._failure(
                row.table_full_name, f"Failed to publish usage of {row.table_full_name} for {row.usage_date}: {exc}"
            )

    @staticmethod
    def _failure(name: str, error: str) -> Either:
        return Either(  # pyright: ignore[reportCallIssue]
            left=StackTraceError(name=name, error=error, stackTrace=traceback.format_exc())
        )

    def _get_table(self, table_full_name: str) -> Table | None:
        parts = table_full_name.split(".")
        if len(parts) != 3:
            return None
        return self.metadata.get_by_name(entity=Table, fqn=fqn._build(model_str(self.config.serviceName), *parts))
