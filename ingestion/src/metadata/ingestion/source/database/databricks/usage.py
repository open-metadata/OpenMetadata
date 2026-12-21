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
from itertools import groupby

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
        try:
            rows = self._read_table_usage()
        except Exception as exc:
            logger.debug(traceback.format_exc())
            yield self._failure("Table usage", f"Failed to read table usage from system.access.table_lineage: {exc}")
            return
        for table_full_name, table_rows in groupby(rows, key=lambda row: row.table_full_name):
            yield from self._publish_table_usage(table_full_name, list(table_rows))

    def _read_table_usage(self) -> list:
        """
        Read every count before publishing any. Databricks drops a result held open for
        hours, and holding it while each table is looked up and published could take that
        long on a large metastore. The rows are already one per table and day.
        """
        query = DATABRICKS_TABLE_USAGE.format(start_date=self.start.date(), end_date=self.end.date())
        rows = []
        for engine in self.get_engine():
            with engine.connect() as connection:  # pyright: ignore[reportOptionalMemberAccess]
                rows.extend(connection.execute(text(query)).fetchall())
        return rows

    def _publish_table_usage(self, table_full_name: str, table_rows: list) -> Iterable[Either]:
        try:
            table = self._get_table(table_full_name)
        except Exception as exc:
            logger.debug(traceback.format_exc())
            yield self._failure(table_full_name, f"Failed to look up {table_full_name}: {exc}")
            return
        if table is None:
            logger.debug("Skipping usage of %s: not ingested in this service", table_full_name)
            return
        for row in table_rows:
            try:
                self.metadata.publish_table_usage(table, UsageRequest(date=str(row.usage_date), count=row.usage_count))
            except Exception as exc:
                logger.debug(traceback.format_exc())
                yield self._failure(
                    table_full_name, f"Failed to publish usage of {table_full_name} for {row.usage_date}: {exc}"
                )
        self.status.scanned(f"Table: {model_str(table.fullyQualifiedName)}")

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
