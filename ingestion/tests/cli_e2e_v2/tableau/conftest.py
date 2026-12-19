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
"""The verified template, per-test projects of owned copies, and the owned OM services."""

from contextlib import ExitStack

import pytest

from metadata.generated.schema.entity.services.dashboardService import DashboardService

from ..runtime.ci import mask_secrets
from ..runtime.cli import CliRunner
from ..server import Env
from . import baseline
from .connector import TableauContext
from .source import owned_project, verify_template

CONTROL_WORKBOOK = f"{baseline.WORKBOOK_NAME} control"


class _WarningTolerantCli(CliRunner):
    """The site is shared, so other content can make the connector warn (a Metadata API backfill,
    a workbook not yet indexed). Status only counts warnings, so none can be singled out; this
    suite leaves them unchecked (ADR:2026-12-19-cli-e2e-v2-runs-fail-on-any-warning)."""

    def run(self, invocation, *, expected_warnings=None, **expectations):
        return super().run(invocation, expected_warnings=expected_warnings, **expectations)


@pytest.fixture
def cli(tmp_path) -> CliRunner:
    return _WarningTolerantCli(tmp_path / "cli")


@pytest.fixture(scope="session")
def tableau_template(ci_output):
    """The pre-provisioned template, checked once per session; drift is an error, never a skip."""
    with ci_output():
        return verify_template()


@pytest.fixture(scope="session")
def redshift_credentials(ci_output) -> None:
    """Register the Redshift password lineage ingests with, before any CLI run can print it."""
    with ci_output():
        for key in ("E2E_REDSHIFT_HOST_PORT", "E2E_REDSHIFT_USERNAME", "E2E_REDSHIFT_DB"):
            Env(key)
        mask_secrets(Env("E2E_REDSHIFT_PASSWORD").get())


@pytest.fixture
def service_entity():
    return DashboardService


@pytest.fixture
def template(tableau_template, service_name, om_server_config, om):
    """Read-only: the template project, narrowed to the template workbook."""
    return TableauContext(
        service_name=service_name,
        project=baseline.TEMPLATE_PROJECT,
        server=om_server_config,
        om=om,
        workbook=baseline.WORKBOOK_NAME,
    )


@pytest.fixture
def owned_content(ci_output):
    """A project of the test's own: one datasource copy and two workbook copies, removed afterwards."""
    with ExitStack() as cleanup:
        with ci_output():
            project = cleanup.enter_context(
                owned_project({"primary": baseline.WORKBOOK_NAME, "control": CONTROL_WORKBOOK})
            )
        yield project


@pytest.fixture
def owned(owned_content, service_name, om_server_config, om):
    return TableauContext(service_name=service_name, project=owned_content.name, server=om_server_config, om=om)
