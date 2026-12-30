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
"""Datalake workflow invocations scoped to one fixture-owned S3 prefix."""

from __future__ import annotations

from dataclasses import dataclass
from typing import TYPE_CHECKING, Any

from metadata.utils.fqn import quote_name

from ..features.database.catalog.snapshot import CatalogSnapshot, read_catalog
from ..features.database.config import database_invocation
from ..features.database.entities import table_query
from ..features.database.profiles import profile_query
from ..runtime.expect import Query
from ..server import Env
from .source import BUCKET_ENV, REGION_ENV

if TYPE_CHECKING:
    from metadata.generated.schema.entity.data.table import Table
    from metadata.ingestion.ometa.ometa_api import OpenMetadata

    from ..features.database.pipelines import PipelineOptions
    from ..runtime.cli import WorkflowInvocation
    from ..server import ServerConfig
    from .source import DatalakeSource

# The S3 client files every bucket under this database when the connection names none.
DATALAKE_DATABASE = "default"
_FILTERS = {"tableFilterPattern"}


def datalake_invocation(
    *,
    service_name: str,
    source: DatalakeSource,
    options: PipelineOptions,
    filters: dict[str, Any],
    server: ServerConfig,
) -> WorkflowInvocation:
    source.require_active()
    if source.bucket.name != Env(BUCKET_ENV).get():
        raise ValueError("Datalake environment does not identify the source's bucket")
    if filters.keys() - _FILTERS:
        # One bucket is one schema; the owned prefix, not a schema filter, scopes the run.
        raise ValueError(f"Unsupported filter fields: {sorted(filters.keys() - _FILTERS)}")
    connection = {
        "type": "Datalake",
        "configSource": {"securityConfig": {"awsRegion": Env(REGION_ENV).ref()}},
        # Naming the bucket keeps the run off ListBuckets and every other bucket.
        "bucketName": Env(BUCKET_ENV).ref(),
        # The S3 listing is limited to this prefix, so the run never reads another test's files.
        "prefix": source.prefix,
    }
    return database_invocation(
        source_type="datalake",
        service_name=service_name,
        service_connection=connection,
        server=server,
        options=type(options).model_validate({**options.model_dump(), **filters}),
    )


@dataclass(frozen=True)
class DatalakeContext:
    source: DatalakeSource
    service_name: str
    server: ServerConfig
    om: OpenMetadata

    def invocation(self, options: PipelineOptions, *, filters: dict[str, Any] | None = None) -> WorkflowInvocation:
        return datalake_invocation(
            service_name=self.service_name,
            source=self.source,
            options=options,
            filters={} if filters is None else filters,
            server=self.server,
        )

    def table_name(self, name: str) -> str:
        """The table name of a relative key: the whole object key, owned prefix included."""
        return self.source.key(name)

    def table_fqn(self, name: str) -> str:
        parts = (self.service_name, DATALAKE_DATABASE, self.source.bucket.name, self.table_name(name))
        return ".".join(quote_name(part) for part in parts)

    def table_query(self, name: str) -> Query[Table | None]:
        return table_query(self.om, self.table_fqn(name))

    def profile_query(self, name: str) -> Query[Table | None]:
        return profile_query(self.om, self.table_fqn(name))

    def catalog_query(self) -> Query[CatalogSnapshot]:
        return Query(f"catalog for {self.service_name}", lambda: read_catalog(self.om, self.service_name))
