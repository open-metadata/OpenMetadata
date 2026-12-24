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
"""
Which targets a test-connection check may read: the ones the ingestion run would read.

A check picks the first candidate ``ProbeScope`` keeps instead of the first one the
server lists, so it cannot fail on a target ingestion never touches.

ADR:2026-12-10-test-connection-probes-what-ingestion-reads
"""

from __future__ import annotations

from dataclasses import dataclass
from typing import TYPE_CHECKING, Any

from metadata.generated.schema.entity.data.database import Database
from metadata.generated.schema.entity.data.databaseSchema import DatabaseSchema
from metadata.generated.schema.entity.data.table import Table
from metadata.utils import fqn
from metadata.utils.filters import filter_by_database, filter_by_project, filter_by_schema, filter_by_table

if TYPE_CHECKING:
    from metadata.generated.schema.type.filterPattern import FilterPattern


@dataclass(frozen=True)
class ProbeScope:
    """The filter patterns a probe honours, matched as ingestion matches them: against the
    plain name, or against the fully qualified name when ``service_name`` is set
    (``useFqnForFiltering``)."""

    database: FilterPattern | None = None
    schema: FilterPattern | None = None
    table: FilterPattern | None = None
    project: FilterPattern | None = None
    service_name: str | None = None

    @classmethod
    def of_connection(cls, connection: Any) -> ProbeScope:
        """The connection's own patterns, for a test run outside an ingestion pipeline."""
        return cls._of(connection, service_name=None)

    @classmethod
    def of_pipeline(cls, pipeline: Any, service_name: str | None) -> ProbeScope:
        """The patterns an ingestion run filters by, which can differ from the connection's."""
        use_fqn = bool(getattr(pipeline, "useFqnForFiltering", False))
        return cls._of(pipeline, service_name=service_name if use_fqn else None)

    @classmethod
    def _of(cls, config: Any, service_name: str | None) -> ProbeScope:
        return cls(
            database=getattr(config, "databaseFilterPattern", None),
            schema=getattr(config, "schemaFilterPattern", None),
            table=getattr(config, "tableFilterPattern", None),
            project=getattr(config, "projectFilterPattern", None),
            service_name=service_name,
        )

    def keeps_database(self, database: str) -> bool:
        return not filter_by_database(self.database, self._qualify(Database, database, database_name=database))

    def keeps_schema(self, schema: str, database: str | None = None) -> bool:
        name = self._qualify(DatabaseSchema, schema, database_name=database, schema_name=schema)
        return not filter_by_schema(self.schema, name)

    def keeps_table(self, table: str, schema: str | None = None, database: str | None = None) -> bool:
        parts = {"database_name": database, "schema_name": schema, "table_name": table, "skip_es_search": True}
        return not filter_by_table(self.table, self._qualify(Table, table, **parts))

    def keeps_project(self, project: str) -> bool:
        return not filter_by_project(self.project, project)

    def _qualify(self, entity_type: type, name: str, **parts: Any) -> str:
        """The name a pattern is matched against: plain, or fully qualified as ingestion builds it."""
        if self.service_name is None or parts.get("database_name") is None:
            return name
        return fqn.build(None, entity_type=entity_type, service_name=self.service_name, **parts) or name
