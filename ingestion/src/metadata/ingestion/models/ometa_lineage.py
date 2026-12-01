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
Custom wrapper for Lineage Request
"""

from typing import Literal, TypeVar

from pydantic import BaseModel

from metadata.generated.schema.api.lineage.addLineage import AddLineageRequest
from metadata.generated.schema.type.basic import Uuid
from metadata.generated.schema.type.entityLineage import EntitiesEdge, LineageDetails
from metadata.generated.schema.type.entityLineage import Source as LineageSource
from metadata.generated.schema.type.entityReference import EntityReference

T = TypeVar("T", bound=BaseModel)


class OMetaFQNLineageRequest(BaseModel):
    from_entity_fqn: str
    from_entity_type: str
    to_entity_fqn: str
    to_entity_type: str
    lineage_details: LineageDetails | None = None
    # The sink writes the edge by FQN; producers that already resolved the entities pass
    # their ids too, so consumers can reference both ends without looking them up again
    from_entity_id: Uuid | None = None
    to_entity_id: Uuid | None = None


LineageRequest = AddLineageRequest | OMetaFQNLineageRequest


class OMetaDeleteLineageRequest(BaseModel):
    operation: Literal["delete"] = "delete"
    edge: EntitiesEdge


class OMetaLineageRequest(BaseModel):
    override_lineage: bool | None = False
    lineage_request: LineageRequest
    entity_fqn: str | None = None
    entity: type[T] | None = None


class OMetaDashboardChartLineageRequest(BaseModel):
    dashboard_fqn: str


class OMetaDashboardChartLineageDrain(BaseModel):
    """Drain pending structural lineage at the end of dashboard processing."""


class OMetaDeleteLineageBySource(BaseModel):
    """
    Drops the upstream lineage one source drew into an entity. An override otherwise only clears old
    edges while writing a new one, so an entity whose source now declares no upstream keeps them all.
    """

    entity: EntityReference
    source: LineageSource
