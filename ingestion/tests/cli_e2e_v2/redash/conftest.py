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
"""Worker-owned Postgres and Redash, per-test schema and Redash content, and owned OM services and tags."""

from contextlib import ExitStack

import pytest

from metadata.generated.schema.entity.classification.tag import Tag
from metadata.generated.schema.entity.services.dashboardService import DashboardService

from ..postgres.source import fresh_postgres_instance, fresh_postgres_source
from .connector import RedashContext, tag_fqn
from .source import fresh_redash_instance, fresh_redash_source


@pytest.fixture(scope="session")
def redash_postgres(ci_output):
    with ExitStack() as cleanup:
        with ci_output():
            instance = cleanup.enter_context(fresh_postgres_instance())
        yield instance


@pytest.fixture(scope="session")
def redash_instance(redash_postgres, ci_output):
    with ExitStack() as cleanup:
        with ci_output():
            instance = cleanup.enter_context(fresh_redash_instance(redash_postgres))
        yield instance


@pytest.fixture
def postgres_source(redash_postgres):
    with fresh_postgres_source(redash_postgres.admin_engine) as source:
        yield source


def _delete_owned_tags(om, tags) -> None:
    # The service's hard delete leaves tags behind: they live in the global RedashTags classification.
    for tag in sorted(tags):
        entity = om.get_by_name(entity=Tag, fqn=tag_fqn(tag))
        if entity is not None:
            om.delete(entity=Tag, entity_id=str(entity.id.root), hard_delete=True, recursive=True)


@pytest.fixture
def redash_source(redash_instance, postgres_source, om):
    with fresh_redash_source(redash_instance, postgres_source) as source:
        try:
            yield source
        finally:
            _delete_owned_tags(om, source.all_tags)


@pytest.fixture
def service_entity():
    return DashboardService


@pytest.fixture
def redash(redash_source, service_name, om_server_config, om):
    return RedashContext(source=redash_source, service_name=service_name, server=om_server_config, om=om)
