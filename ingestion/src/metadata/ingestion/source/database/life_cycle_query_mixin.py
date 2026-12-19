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
Mixin class with common Life Cycle logic.
"""

import traceback
from collections.abc import Iterable
from datetime import datetime
from typing import TYPE_CHECKING

from pydantic import BaseModel, ConfigDict, Field
from sqlalchemy import text
from sqlalchemy.engine import Engine

from metadata.generated.schema.entity.data.table import Table
from metadata.generated.schema.entity.services.ingestionPipelines.status import (
    StackTraceError,
)
from metadata.generated.schema.metadataIngestion.databaseServiceMetadataPipeline import (
    DatabaseServiceMetadataPipeline,
)
from metadata.generated.schema.type.basic import Timestamp
from metadata.generated.schema.type.lifeCycle import AccessDetails, LifeCycle
from metadata.ingestion.api.models import Either, Entity
from metadata.ingestion.api.status import Status
from metadata.ingestion.models.life_cycle import OMetaLifeCycleData
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.utils import fqn
from metadata.utils.logger import ingestion_logger
from metadata.utils.time_utils import datetime_to_timestamp

if TYPE_CHECKING:
    from functools import cached_property

    from metadata.ingestion.models.topology import TopologyContextManager

logger = ingestion_logger()


class LifeCycleQueryByTable(BaseModel):
    """
    Query executed get life cycle
    """

    model_config = ConfigDict(populate_by_name=True)

    table_name: str = Field(..., alias="TABLE_NAME")
    created_at: datetime | None = Field(None, alias="CREATED_AT")
    updated_at: datetime | None = Field(None, alias="UPDATED_AT")


class LifeCycleQueryMixin:
    """
    Module stores the methods to query the sources and get life cycle information
    """

    if TYPE_CHECKING:
        # The source's per-instance context from TopologyRunnerMixin. Declared for type checking only:
        # a runtime attribute here would shadow it, since this mixin comes first in the MRO.
        @cached_property
        def context(self) -> TopologyContextManager: ...

    status: Status
    source_config: DatabaseServiceMetadataPipeline
    engine: Engine
    metadata: OpenMetadata

    def life_cycle_query_dict(self, query: str) -> dict[str, LifeCycleQueryByTable]:
        """Keep one schema result per worker context, released when the context ends.

        A source-wide single-entry cache lets concurrent schemas evict each other
        and re-query the entire schema for subsequent tables.
        """
        context = self.context.get()
        cached = context.__dict__.get("life_cycle_query_cache")
        if cached is None or cached[0] != query:
            cached = (query, self._read_life_cycle_query(query))
            context.upsert("life_cycle_query_cache", cached)
        return cached[1]

    def _read_life_cycle_query(self, query: str) -> dict[str, LifeCycleQueryByTable]:
        with self.engine.connect() as conn:
            results = conn.execute(text(query)).all()
        queries_dict: dict[str, LifeCycleQueryByTable] = {}

        for row in results:
            try:
                life_cycle_by_table = LifeCycleQueryByTable.model_validate(row._asdict())
                queries_dict[life_cycle_by_table.table_name] = life_cycle_by_table
            except Exception as exc:
                self.status.failed(
                    StackTraceError(
                        name="Life Cycle Queries",
                        error=f"Error trying to get life cycle information due to [{exc}]",
                        stackTrace=traceback.format_exc(),
                    )
                )

        return queries_dict

    @staticmethod
    def _build_access_details(value: datetime | None) -> AccessDetails | None:
        """
        Convert a source timestamp into an AccessDetails, or None when the source reported none.

        A missing timestamp must stay missing: substituting a placeholder date stores a fabricated
        value that clients cannot tell apart from a real one.
        """
        if value is None:
            return None
        timestamp_value = datetime_to_timestamp(value, milliseconds=True)
        return AccessDetails(timestamp=Timestamp(timestamp_value))  # pyright: ignore[reportCallIssue]

    def get_life_cycle_data(self, entity: type[Entity], entity_name: str, entity_fqn: str, query: str):
        """
        Get the life cycle data
        """
        try:
            life_cycle_data = self.life_cycle_query_dict(query=query).get(entity_name)
            if life_cycle_data:
                created = self._build_access_details(life_cycle_data.created_at)
                updated = self._build_access_details(life_cycle_data.updated_at)
                # The server preserves missing aspects and merges minimum creation / maximum activity, so a
                # record with neither would be a no-op patch. Placeholder `created` values written by
                # earlier runs are removed by the 2.1.0 data migration, not by ingestion.
                if created is not None or updated is not None:
                    life_cycle = LifeCycle(created=created, updated=updated)  # pyright: ignore[reportCallIssue]
                    yield Either(
                        left=None,
                        right=OMetaLifeCycleData(entity=entity, entity_fqn=entity_fqn, life_cycle=life_cycle),
                    )
        except Exception as exc:
            yield Either(
                left=StackTraceError(
                    name=entity_name,
                    error=f"Unable to get the table life cycle data for table {entity_name}: {exc}",
                    stackTrace=traceback.format_exc(),
                )
            )

    def get_life_cycle_query(self):
        """
        Get the life cycle query
        """
        return self.life_cycle_query.format(
            database_name=self.context.get().database,
            schema_name=self.context.get().database_schema,
        )

    def yield_life_cycle_data(self, _) -> Iterable[Either[OMetaLifeCycleData]]:
        """
        Get the life cycle data of the table
        """
        try:
            table_fqn = fqn.build(
                self.metadata,
                entity_type=Table,
                service_name=self.context.get().database_service,
                database_name=self.context.get().database,
                schema_name=self.context.get().database_schema,
                table_name=self.context.get().table,
                skip_es_search=True,
            )
            # table = self.metadata.get_by_name(entity=Table, fqn=table_fqn)
            # if table:
            yield from self.get_life_cycle_data(
                entity=Table,
                entity_name=self.context.get().table,
                entity_fqn=table_fqn,
                query=self.get_life_cycle_query(),
            )
        except Exception as exc:
            yield Either(
                left=StackTraceError(
                    name="lifeCycle",
                    error=f"Error Processing life cycle data: {exc}",
                    stackTrace=traceback.format_exc(),
                )
            )
