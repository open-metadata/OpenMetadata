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
"""Hive workflow invocations scoped to fixture-owned databases."""

from __future__ import annotations

import re
from dataclasses import dataclass
from typing import TYPE_CHECKING, Any

from metadata.utils.fqn import quote_name

from ..features.database.catalog.snapshot import CatalogSnapshot, read_catalog
from ..features.database.config import database_invocation
from ..features.database.entities import table_query
from ..features.database.profiles import profile_query
from ..runtime.expect import Query
from ..server import Env
from .source import HIVE_USER

if TYPE_CHECKING:
    from metadata.generated.schema.entity.data.table import Table
    from metadata.ingestion.ometa.ometa_api import OpenMetadata

    from ..features.database.pipelines import PipelineOptions
    from ..runtime.cli import WorkflowInvocation
    from ..server import ServerConfig
    from .source import HiveSource

# Hive has no catalog level; OM files every Hive database as a schema under this one.
HIVE_DATABASE = "default"


def _connection() -> dict[str, Any]:
    return {
        "type": "Hive",
        "username": HIVE_USER,
        "hostPort": Env("E2E_HIVE_HOST_PORT").ref(),
        # The disposable HiveServer2 authenticates nobody.
        "auth": "NONE",
    }


def _require_fixture_sources(sources: tuple[HiveSource, ...]) -> None:
    if not isinstance(sources, tuple) or not sources:
        raise ValueError("sources must be a nonempty tuple of owned Hive sources")
    engine = sources[0].engine
    for source in sources:
        source.require_active()
        if source.engine is not engine:
            raise ValueError("All Hive sources must belong to the same fixture instance")
    if Env("E2E_HIVE_HOST_PORT").get() != f"{engine.url.host}:{engine.url.port}":
        raise ValueError("Hive environment does not identify the sources' fixture instance")


def hive_invocation(
    *,
    service_name: str,
    sources: tuple[HiveSource, ...],
    options: PipelineOptions,
    filters: dict[str, Any],
    server: ServerConfig,
) -> WorkflowInvocation:
    _require_fixture_sources(sources)
    allowed_filters = {"schemaFilterPattern", "tableFilterPattern"}
    if filters.keys() - allowed_filters:
        raise ValueError(f"Unsupported filter fields: {sorted(filters.keys() - allowed_filters)}")

    owned = {source.schema for source in sources}
    requested = filters.get("schemaFilterPattern", {})
    if requested.keys() - {"includes", "excludes"}:
        raise ValueError("Unsupported schema filter fields")
    includes = requested.get("includes", sorted(owned))
    excludes = requested.get("excludes", [])
    if not includes or not set(includes) <= owned or not set(excludes) <= owned:
        raise ValueError("Schema filters must name fixture-owned Hive databases")
    # SHOW DATABASES lists every database in the instance, so an unscoped run
    # would reach the other tests' databases.
    scoped = {
        "includes": [f"^{re.escape(schema)}$" for schema in includes],
        "excludes": [f"^{re.escape(schema)}$" for schema in excludes],
    }
    filtered_options = type(options).model_validate({**options.model_dump(), **filters, "schemaFilterPattern": scoped})
    return database_invocation(
        source_type="hive",
        service_name=service_name,
        service_connection=_connection(),
        server=server,
        options=filtered_options,
    )


@dataclass(frozen=True)
class HiveContext:
    source: HiveSource
    service_name: str
    server: ServerConfig
    om: OpenMetadata

    def invocation(
        self,
        options: PipelineOptions,
        *,
        filters: dict[str, Any] | None = None,
        sources: tuple[HiveSource, ...] | None = None,
    ) -> WorkflowInvocation:
        return hive_invocation(
            service_name=self.service_name,
            sources=(self.source,) if sources is None else sources,
            options=options,
            filters={} if filters is None else filters,
            server=self.server,
        )

    def table_fqn(self, name: str) -> str:
        return ".".join(quote_name(part) for part in (self.service_name, HIVE_DATABASE, self.source.schema, name))

    def column_fqn(self, table: str, column: str) -> str:
        return f"{self.table_fqn(table)}.{quote_name(column)}"

    def table_query(self, name: str) -> Query[Table | None]:
        return table_query(self.om, self.table_fqn(name))

    def profile_query(self, name: str) -> Query[Table | None]:
        return profile_query(self.om, self.table_fqn(name))

    def catalog_query(self) -> Query[CatalogSnapshot]:
        return Query(f"catalog for {self.service_name}", lambda: read_catalog(self.om, self.service_name))
