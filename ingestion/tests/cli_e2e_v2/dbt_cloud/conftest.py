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
"""An owned dbt Cloud project per session; per test an owned schema, users, classification and jobs."""

from __future__ import annotations

from contextlib import ExitStack

import pytest

# The owned schema, users and classification are the dbt_redshift suite's, unchanged.
from ..dbt_redshift.conftest import (  # noqa: F401
    dbt_classification,
    dbt_source,
    owned_user,
    redshift_instance,
    service_entity,
)
from ..redshift.connector import RedshiftContext
from .cloud import DbtCloudApi, owned_project
from .connector import DbtCloudContext


@pytest.fixture(scope="session")
def dbt_cloud_project(redshift_instance, ci_output):  # noqa: F811
    api = DbtCloudApi.from_env()
    with ExitStack() as cleanup:
        with ci_output():
            project = cleanup.enter_context(owned_project(api, redshift_instance))
        yield project


@pytest.fixture
def dbt_cloud(
    dbt_source,  # noqa: F811
    redshift_instance,  # noqa: F811
    dbt_cloud_project,
    service_name,
    om_server_config,
    om,
    owned_user,  # noqa: F811
    dbt_classification,  # noqa: F811
):
    redshift = RedshiftContext(
        source=dbt_source, instance=redshift_instance, service_name=service_name, server=om_server_config, om=om
    )
    with ExitStack() as jobs:
        yield DbtCloudContext(redshift, dbt_cloud_project, jobs, owned_user(), owned_user(), dbt_classification)
