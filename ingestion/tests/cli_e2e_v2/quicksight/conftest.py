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
"""The session's AWS account, per-test owned QuickSight content, and the owned OM service."""

from contextlib import ExitStack

import pytest

from metadata.generated.schema.entity.services.dashboardService import DashboardService

from .connector import QuickSightContext
from .source import fresh_quicksight_source, quicksight_account


@pytest.fixture(scope="session")
def quicksight_aws(ci_output):
    with ci_output():
        return quicksight_account()


@pytest.fixture
def quicksight_source(quicksight_aws, ci_output):
    with ExitStack() as cleanup:
        with ci_output():
            source = cleanup.enter_context(fresh_quicksight_source(quicksight_aws))
        yield source


@pytest.fixture
def service_entity():
    return DashboardService


@pytest.fixture
def quicksight(quicksight_source, service_name, om_server_config, om):
    return QuickSightContext(source=quicksight_source, service_name=service_name, server=om_server_config, om=om)
