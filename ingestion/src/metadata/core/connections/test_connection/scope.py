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
What a test-connection probe may touch: the targets an ingestion run would read.

A probe that reads a target the filters exclude can fail on a target ingestion never
touches, so probes pick their targets through ``ProbeScope`` and ``probe_first``.

ADR:2026-12-10-test-connection-probes-what-ingestion-reads
"""

from __future__ import annotations

from dataclasses import dataclass, field
from typing import TYPE_CHECKING, Any, Generic, TypeVar

from metadata.generated.schema.entity.data.database import Database
from metadata.generated.schema.entity.data.databaseSchema import DatabaseSchema
from metadata.generated.schema.entity.data.table import Table
from metadata.utils import fqn
from metadata.utils.filters import filter_by_database, filter_by_project, filter_by_schema, filter_by_table

if TYPE_CHECKING:
    from collections.abc import Callable, Iterable

    from metadata.generated.schema.type.filterPattern import FilterPattern

T = TypeVar("T")
R = TypeVar("R")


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


@dataclass
class ProbeRun(Generic[T, R]):
    """How a ``probe_first`` run ended.

    ``found`` holds the first candidate whose probe returned a result. ``cut_short`` is
    set when ``scan_limit`` ran out before the candidates did. ``skipped`` lists the kept
    candidates whose probe raised one of the ``skip_on`` exceptions."""

    found: tuple[T, R] | None = None
    probed: int = 0
    scanned: int = 0
    cut_short: bool = False
    skipped: list[tuple[T, BaseException]] = field(default_factory=list)


def probe_first(
    candidates: Iterable[T],
    *,
    keep: Callable[[T], bool],
    probe: Callable[[T], R | None],
    scan_limit: int,
    probe_limit: int,
    skip_on: tuple[type[BaseException], ...] = (),
) -> ProbeRun[T, R]:
    """Probe the kept candidates lazily, in source order, until one returns a result.

    Reads at most ``scan_limit`` candidates and probes at most ``probe_limit`` kept ones,
    so a filter that keeps nothing cannot walk a whole catalog. A probe returning
    ``None`` moves on. A probe raising one of ``skip_on`` is recorded and moves on;
    any other exception propagates, so by default a kept but unreadable target fails."""
    run: ProbeRun[T, R] = ProbeRun()
    for candidate in candidates:
        if run.scanned >= scan_limit:
            run.cut_short = True
            break
        run.scanned += 1
        if not keep(candidate):
            continue
        run.probed += 1
        try:
            result = probe(candidate)
        except skip_on as refusal:
            run.skipped.append((candidate, refusal))
            result = None
        if result is not None:
            run.found = (candidate, result)
            break
        if run.probed >= probe_limit:
            break
    return run
