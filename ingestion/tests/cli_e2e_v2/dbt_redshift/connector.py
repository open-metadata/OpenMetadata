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
"""A Redshift service ingested from an owned schema, then enriched from rendered dbt artifacts."""

from __future__ import annotations

import json
from dataclasses import dataclass
from pathlib import Path
from typing import TYPE_CHECKING

from ..features.database.pipelines import MetadataPipeline
from ..features.dbt.config import dbt_invocation
from ..runtime import expect
from ..runtime.expect import Query
from .baseline import RAW_TABLES

# The dbt project the artifact templates were produced from, and the templates themselves.
PROJECT = Path(__file__).parent / "project"
TEMPLATES = Path(__file__).parent / "artifacts"

if TYPE_CHECKING:
    from ..features.dbt.artifacts import DbtArtifacts, ModelRelation
    from ..redshift.connector import RedshiftContext
    from ..runtime.cli import WorkflowInvocation


@dataclass(frozen=True)
class DbtRedshiftContext:
    """The owned schema's Redshift context plus the artifacts rendered for it.

    `model_owner` is the user the project's models name in `meta.openmetadata.owner`;
    `catalog_owner` is the user the catalog reports as every relation's owner.
    """

    redshift: RedshiftContext
    artifacts: DbtArtifacts
    relations: tuple[ModelRelation, ...]
    model_owner: str
    catalog_owner: str
    classification: str

    @property
    def relation_names(self) -> tuple[str, ...]:
        return (*RAW_TABLES, *(relation.name for relation in self.relations))

    def metadata_invocation(self) -> WorkflowInvocation:
        return self.redshift.invocation(MetadataPipeline())

    def dbt_invocation(self, **options) -> WorkflowInvocation:
        return dbt_invocation(
            service_name=self.redshift.service_name,
            config_source=self.artifacts.local_config(),
            server=self.redshift.server,
            options={"dbtClassificationName": self.classification, **options},
        )

    def wait_until_indexed(self) -> None:
        """dbt resolves every model and upstream through search; a miss only drops it with a warning."""
        for name in self.relation_names:
            expect.poll(indexed_table_query(self.redshift.om, self.redshift.table_fqn(name)), timeout=60).satisfies(
                _indexed
            )


def indexed_table_query(om, fqn: str) -> Query[dict | None]:
    query_filter = json.dumps({"query": {"term": {"fullyQualifiedName": fqn}}})

    def read():
        response = om.client.get(
            "/search/query", data={"q": "", "index": "table_search_index", "size": 2, "query_filter": query_filter}
        )
        hits = response["hits"]["hits"]
        assert len(hits) <= 1, f"{len(hits)} search documents share FQN {fqn}"
        return hits[0]["_source"] if hits else None

    return Query(f"indexed table {fqn}", read)


def _indexed(document) -> None:
    assert document is not None, "table not indexed yet"
