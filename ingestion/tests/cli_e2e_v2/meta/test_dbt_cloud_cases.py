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
"""Offline dbt Cloud scoping, cleanup on a failed setup step, and run outcomes."""

from contextlib import ExitStack
from types import SimpleNamespace

import pytest

from ..dbt_cloud import cloud
from ..dbt_cloud.cloud import VARIABLES, DbtCloudProject, create_job, owned_project, run_job
from ..dbt_cloud.connector import cloud_config_source
from ..features.dbt.config import dbt_invocation
from ..server import ServerConfig

_SERVER = ServerConfig("http://127.0.0.1:1/api", "synthetic-token", "env")


@pytest.fixture
def dbt_cloud_env(monkeypatch):
    for key, value in {
        "E2E_DBT_CLOUD_URL": "https://dbt.example.com",
        "E2E_DBT_CLOUD_ACCOUNT_ID": "7",
        "E2E_DBT_CLOUD_TOKEN": "synthetic-token",
        "E2E_DBT_CLOUD_GITHUB_INSTALLATION_ID": "11",
        "E2E_REDSHIFT_HOST_PORT": "redshift.example.com:5439",
        "E2E_REDSHIFT_USERNAME": "e2e",
        "E2E_REDSHIFT_PASSWORD": "synthetic-password",
        "OM_SERVER_URL": "http://127.0.0.1:1/api",
        "OM_JWT_TOKEN": "synthetic-token",
    }.items():
        monkeypatch.setenv(key, value)


class _Api:
    """Records every call; fails the first POST whose path contains `fail_on`."""

    account_id = "7"

    def __init__(self, fail_on=None, runs=()):
        self.fail_on, self.runs, self.calls, self.deleted, self._ids = (
            fail_on,
            list(runs),
            [],
            [],
            iter(range(100, 200)),
        )

    def call(self, method, path, *, version="v3", body=None, params=None):
        self.calls.append((method, path, body))
        if self.fail_on and method == "POST" and self.fail_on in path:
            raise RuntimeError(f"injected failure on {path}")
        if self.runs and "run" in path:
            return self.runs.pop(0)
        return {"id": next(self._ids)}

    def delete(self, path, *, version="v3"):
        self.deleted.append(path)


def test_config_source_reads_only_the_owned_jobs_and_keeps_secrets_as_references(dbt_cloud_env):
    source = cloud_config_source(5, (8, 9))
    assert source["dbtCloudProjectId"] == "5"
    assert source["dbtCloudJobId"] == "8,9"
    assert source["dbtCloudAuthToken"] == "${E2E_DBT_CLOUD_TOKEN}"
    assert source["dbtCloudUrl"] == "${E2E_DBT_CLOUD_URL}"
    assert source["dbtCloudAccountId"] == "7"
    with pytest.raises(ValueError, match="owned jobs"):
        cloud_config_source(5, ())


def test_dbt_invocation_validates_stand_ins_but_writes_the_references(dbt_cloud_env):
    source = cloud_config_source(5, (8,))
    invocation = dbt_invocation(
        service_name="e2e_service",
        config_source=source,
        server=_SERVER,
        options={"dbtUpdateDescriptions": True},
        stand_ins={"dbtCloudUrl": "https://cloud.getdbt.com"},
    )
    config = invocation.config["source"]["sourceConfig"]["config"]
    assert config["dbtConfigSource"] == source
    assert config["dbtUpdateDescriptions"] is True
    with pytest.raises(ValueError, match="does not set"):
        dbt_invocation(
            service_name="e2e_service",
            config_source=source,
            server=_SERVER,
            options={},
            stand_ins={"dbtManifestFilePath": "/m.json"},
        )


@pytest.mark.parametrize("fail_on", ["repositories", "credentials", "environments/", "environment-variables"])
def test_failed_setup_step_deletes_what_the_earlier_ones_made(dbt_cloud_env, fail_on):
    api = _Api(fail_on=fail_on)
    with pytest.raises(RuntimeError, match="injected"), owned_project(api, SimpleNamespace(database="dev")):
        pytest.fail("setup should not yield")
    created = [path for method, path, _ in api.calls if method == "POST"]
    assert created[:2] == ["connections/", "projects/"]
    assert api.deleted, "nothing was cleaned up"
    assert api.deleted[-2:] == ["projects/101/", "connections/100/"]


def test_project_builds_from_the_test_branch_into_the_configured_database(dbt_cloud_env):
    api = _Api()
    with owned_project(api, SimpleNamespace(database="dev")) as project:
        assert project.name.startswith("cli-e2e-v2-")
    bodies = {path: body for method, path, body in api.calls if method == "POST"}
    assert bodies["connections/"]["config"] == {"hostname": "redshift.example.com", "port": 5439, "dbname": "dev"}
    environment = bodies["environments/"]
    assert (environment["custom_branch"], environment["use_custom_branch"]) == (cloud.BRANCH, True)
    repository = next(body for path, body in bodies.items() if path.endswith("repositories/"))
    assert repository["github_installation_id"] == 11
    assert len(api.deleted) == 5


def test_job_sets_every_variable_and_is_deleted_with_its_scenario():
    api = _Api()
    project = DbtCloudProject(api, "cli-e2e-v2-x", 5, 6)
    with pytest.raises(ValueError, match="exactly"):
        create_job(ExitStack(), project, variables={}, steps=("dbt run",), generate_docs=True)
    with ExitStack() as cleanup:
        job_id = create_job(
            cleanup,
            project,
            variables=dict.fromkeys(VARIABLES, "v"),
            steps=("dbt run",),
            generate_docs=True,
        )
    overrides = [body for method, path, body in api.calls if path.endswith("environment-variables/")]
    assert {(body["name"], body["type"], body["job_definition_id"]) for body in overrides} == {
        (name, "job", job_id) for name in VARIABLES
    }
    assert api.deleted == [f"jobs/{job_id}/"]


@pytest.mark.parametrize("status", [cloud.SUCCESS, cloud.ERROR])
def test_completed_runs_are_returned(status):
    api = _Api(runs=[{"id": 1, "is_complete": True, "status": status, "status_humanized": "x", "run_steps": []}])
    assert run_job(DbtCloudProject(api, "n", 5, 6), 9)["status"] == status


def test_cancelled_run_fails_the_scenario():
    cancelled = {"id": 1, "is_complete": True, "status": cloud.CANCELLED, "status_humanized": "Cancelled"}
    with pytest.raises(RuntimeError, match="Cancelled"):
        run_job(DbtCloudProject(_Api(runs=[cancelled]), "n", 5, 6), 9)
