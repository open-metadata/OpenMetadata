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
"""The session's test bucket and per-test owned prefixes."""

import pytest

from metadata.generated.schema.entity.services.databaseService import DatabaseService

from .connector import DatalakeContext
from .source import datalake_bucket, fresh_datalake_source


@pytest.fixture(scope="session")
def datalake_test_bucket():
    with datalake_bucket() as bucket:
        yield bucket


@pytest.fixture
def datalake_source(datalake_test_bucket):
    with fresh_datalake_source(datalake_test_bucket) as source:
        yield source


@pytest.fixture
def service_entity():
    return DatabaseService


@pytest.fixture
def datalake(datalake_source, service_name, om_server_config, om):
    return DatalakeContext(source=datalake_source, service_name=service_name, server=om_server_config, om=om)
