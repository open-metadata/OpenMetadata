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
"""The verified PowerBI fixture per worker, one owned workspace per test, and owned OM services."""

import pytest

from metadata.generated.schema.entity.services.dashboardService import DashboardService

from ..runtime.cli import CliRunner
from .connector import PowerBIContext
from .source import fresh_powerbi_workspace, powerbi_tenant


class _NoWarningCli(CliRunner):
    """Each test owns its workspace, so a warning is never expected and always fails the run."""

    def run(self, invocation, *, expected_warnings=0, **expectations):
        return super().run(invocation, expected_warnings=expected_warnings, **expectations)


@pytest.fixture
def cli(tmp_path) -> CliRunner:
    return _NoWarningCli(tmp_path / "cli")


@pytest.fixture(scope="session")
def powerbi_instance(ci_output):
    with ci_output():
        return powerbi_tenant()


@pytest.fixture
def powerbi_workspace(powerbi_instance):
    with fresh_powerbi_workspace(powerbi_instance) as workspace:
        yield workspace


@pytest.fixture
def service_entity():
    return DashboardService


@pytest.fixture
def powerbi(powerbi_workspace, service_name, om_server_config, om):
    return PowerBIContext(workspace=powerbi_workspace, service_name=service_name, server=om_server_config, om=om)
