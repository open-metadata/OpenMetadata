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
"""A Redshift service ingested from an owned schema, then enriched from owned dbt Cloud jobs."""

from __future__ import annotations

from dataclasses import dataclass
from typing import TYPE_CHECKING

from ..dbt_redshift.connector import indexed_table_query
from ..dbt_redshift.expected import DESCRIPTIONS
from ..features.database.pipelines import MetadataPipeline
from ..features.dbt.config import dbt_invocation
from ..runtime import expect
from ..server import Env
from .cloud import (
    ACCOUNT_ENV,
    FALLBACK_OWNER_VARIABLE,
    MODEL_OWNER_VARIABLE,
    SCHEMA_VARIABLE,
    TOKEN_ENV,
    URL_ENV,
    create_job,
    run_job,
)

if TYPE_CHECKING:
    from contextlib import ExitStack

    from ..redshift.connector import RedshiftContext
    from ..runtime.cli import WorkflowInvocation
    from .cloud import DbtCloudProject

# The default job: models, then tests, then dbt Cloud's docs generation. dbt Cloud runs the
# docs step even after the failing test, so the last manifest compiles every model.
STEPS = ("dbt run", "dbt test")


def cloud_config_source(project_id: int, job_ids: tuple[int, ...]) -> dict[str, str]:
    """The dbtConfigSource of the owned jobs: never the account's latest run, which is someone else's."""
    if not job_ids:
        raise ValueError("name the owned jobs: without them the workflow reads other jobs of the account")
    return {
        "dbtConfigType": "cloud",
        "dbtCloudAuthToken": Env(TOKEN_ENV).ref(),
        # A value, not a reference: the CLI would expand the reference to a number, which the field refuses.
        "dbtCloudAccountId": Env(ACCOUNT_ENV).get(),
        "dbtCloudUrl": Env(URL_ENV).ref(),
        "dbtCloudProjectId": str(project_id),
        "dbtCloudJobId": ",".join(str(job_id) for job_id in job_ids),
    }


@dataclass(frozen=True)
class DbtCloudContext:
    """The owned schema's Redshift context plus the session's dbt Cloud project.

    `model_owner` is the user the marts name in `meta.openmetadata.owner`; `catalog_owner`
    is the user every other model and source names there. A real run's catalog names the
    shared Redshift login as every relation's owner, which no test can own, so the fallback
    comes from project-level meta instead (the dbt_redshift suite covers the catalog owner).
    """

    redshift: RedshiftContext
    project: DbtCloudProject
    cleanup: ExitStack
    model_owner: str
    catalog_owner: str
    classification: str

    @property
    def relation_names(self) -> tuple[str, ...]:
        return tuple(DESCRIPTIONS)

    def build(self, steps: tuple[str, ...] = STEPS, *, generate_docs: bool = True) -> int:
        """Create an owned job for this schema and owners, run it once, and return its id."""
        job_id = create_job(
            self.cleanup,
            self.project,
            variables={
                SCHEMA_VARIABLE: self.redshift.source.schema,
                MODEL_OWNER_VARIABLE: self.model_owner,
                FALLBACK_OWNER_VARIABLE: self.catalog_owner,
            },
            steps=steps,
            generate_docs=generate_docs,
        )
        run_job(self.project, job_id)
        return job_id

    def metadata_invocation(self) -> WorkflowInvocation:
        return self.redshift.invocation(MetadataPipeline())

    def dbt_invocation(self, job_ids: tuple[int, ...], **options) -> WorkflowInvocation:
        return dbt_invocation(
            service_name=self.redshift.service_name,
            config_source=cloud_config_source(self.project.project_id, job_ids),
            server=self.redshift.server,
            options={"dbtClassificationName": self.classification, **options},
            # The CLI expands the URL reference; the model validates a URL in its place.
            stand_ins={"dbtCloudUrl": "https://cloud.getdbt.com"},
        )

    def wait_until_indexed(self) -> None:
        """dbt resolves every model and upstream through search; a miss only drops it with a warning."""
        for name in self.relation_names:
            expect.poll(indexed_table_query(self.redshift.om, self.redshift.table_fqn(name)), timeout=60).satisfies(
                _indexed
            )


def _indexed(document) -> None:
    assert document is not None, "table not indexed yet"
