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
"""Owned schema, users and classification for one dbt run against the shared Redshift cluster."""

from __future__ import annotations

import uuid
from contextlib import ExitStack
from datetime import datetime, timezone

import pytest

from metadata.generated.schema.api.teams.createUser import CreateUserRequest
from metadata.generated.schema.entity.classification.classification import Classification
from metadata.generated.schema.entity.services.databaseService import DatabaseService
from metadata.generated.schema.entity.teams.user import User

from ..features.dbt.artifacts import (
    CATALOG_OWNER,
    DATABASE,
    GENERATED_AT,
    MODEL_OWNER,
    SCHEMA,
    model_relations,
    render_artifacts,
)
from ..redshift.connector import RedshiftContext
from ..redshift.source import fresh_redshift_source, redshift_cluster
from .baseline import RAW_TABLES, build_dbt_baseline
from .connector import TEMPLATES, DbtRedshiftContext


@pytest.fixture(scope="session")
def redshift_instance(ci_output):
    with ExitStack() as cleanup:
        with ci_output():
            instance = cleanup.enter_context(redshift_cluster())
        yield instance


@pytest.fixture
def dbt_source(redshift_instance):
    with fresh_redshift_source(
        redshift_instance, build_baseline=build_dbt_baseline, created_tables=RAW_TABLES
    ) as source:
        yield source


@pytest.fixture
def service_entity():
    return DatabaseService


def _hard_delete(om, entity, name: str) -> None:
    found = om.get_by_name(entity=entity, fqn=name, include="all")
    if found is not None:
        om.delete(entity=entity, entity_id=str(found.id.root), hard_delete=True, recursive=True)


@pytest.fixture
def owned_user(request, om):
    """Create users the artifacts can name as owners, and remove them after the test."""

    def create() -> str:
        name = f"e2e_dbt_{uuid.uuid4().hex[:12]}"
        request.addfinalizer(lambda: _hard_delete(om, User, name))
        om.create_or_update(CreateUserRequest(name=name, email=f"{name}@e2e.example.com"))
        return name

    return create


@pytest.fixture
def dbt_classification(request, om) -> str:
    """The dbt workflow creates this classification for the project's tags; the test owns it."""
    name = f"e2e_dbt_{uuid.uuid4().hex[:12]}"
    request.addfinalizer(lambda: _hard_delete(om, Classification, name))
    return name


@pytest.fixture
def dbt_redshift(
    dbt_source, redshift_instance, service_name, om_server_config, om, tmp_path, owned_user, dbt_classification
):
    model_owner, catalog_owner = owned_user(), owned_user()
    artifacts = render_artifacts(
        TEMPLATES,
        tmp_path / "dbt",
        {
            DATABASE: dbt_source.database,
            SCHEMA: dbt_source.schema,
            MODEL_OWNER: model_owner,
            CATALOG_OWNER: catalog_owner,
            GENERATED_AT: datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%S.%fZ"),
        },
    )
    relations = tuple(model_relations(artifacts.manifest))
    for relation in relations:
        dbt_source.run(relation.create_statement())
    redshift = RedshiftContext(
        source=dbt_source, instance=redshift_instance, service_name=service_name, server=om_server_config, om=om
    )
    return DbtRedshiftContext(redshift, artifacts, relations, model_owner, catalog_owner, dbt_classification)
