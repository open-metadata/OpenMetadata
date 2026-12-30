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
"""Worker-owned Postgres and Metabase, per-test schema and Metabase content, and owned OM services."""

from contextlib import ExitStack

import pytest

from metadata.generated.schema.entity.services.dashboardService import DashboardService

from ..postgres.source import fresh_postgres_instance, fresh_postgres_source
from .connector import MetabaseContext
from .source import fresh_metabase_instance, fresh_metabase_source


@pytest.fixture(scope="session")
def metabase_postgres(ci_output):
    with ExitStack() as cleanup:
        with ci_output():
            instance = cleanup.enter_context(fresh_postgres_instance())
        yield instance


@pytest.fixture(scope="session")
def metabase_instance(metabase_postgres, ci_output):
    with ExitStack() as cleanup:
        with ci_output():
            instance = cleanup.enter_context(fresh_metabase_instance(metabase_postgres))
        yield instance


@pytest.fixture
def postgres_source(metabase_postgres):
    with fresh_postgres_source(metabase_postgres.admin_engine) as source:
        yield source


@pytest.fixture
def metabase_source(metabase_instance, postgres_source):
    with fresh_metabase_source(metabase_instance, postgres_source) as source:
        yield source


@pytest.fixture
def service_entity():
    return DashboardService


@pytest.fixture
def metabase(metabase_source, service_name, om_server_config, om):
    return MetabaseContext(source=metabase_source, service_name=service_name, server=om_server_config, om=om)
