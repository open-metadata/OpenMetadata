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
"""Owned dbt Cloud objects: one project per pytest session, one job per scenario.

The account is shared, so everything here is created under a unique `cli-e2e-v2-` name and
deleted by id; nothing the suite did not create is read or changed. The project checks out
the test dbt project from a dedicated branch of a GitHub repository the dbt Cloud GitHub app
can reach, and builds into the Redshift cluster the Redshift suites use.
"""

from __future__ import annotations

import logging
import time
import uuid
from contextlib import ExitStack, contextmanager
from dataclasses import dataclass, field
from typing import TYPE_CHECKING, Any

import requests

from ..redshift.source import HOST_PORT_ENV, PASSWORD_ENV, USERNAME_ENV
from ..runtime.ci import mask_secrets
from ..server import Env

if TYPE_CHECKING:
    from collections.abc import Iterator, Mapping, Sequence

    from ..redshift.source import RedshiftInstance

logger = logging.getLogger(__name__)

URL_ENV = "E2E_DBT_CLOUD_URL"
ACCOUNT_ENV = "E2E_DBT_CLOUD_ACCOUNT_ID"
TOKEN_ENV = "E2E_DBT_CLOUD_TOKEN"
GITHUB_INSTALLATION_ENV = "E2E_DBT_CLOUD_GITHUB_INSTALLATION_ID"

# Where the dbt Cloud jobs read the test project from; see README.md "dbt Cloud".
REPOSITORY = "open-metadata/dbt-redshift"
BRANCH = "cli-e2e-v2"
SUBDIRECTORY = "cli-e2e-v2/e2e_shop"
NAME_PREFIX = "cli-e2e-v2-"

# The test project reads these instead of vars, so the job's docs generation sees them too.
SCHEMA_VARIABLE = "DBT_E2E_SCHEMA"
MODEL_OWNER_VARIABLE = "DBT_E2E_MODEL_OWNER"
FALLBACK_OWNER_VARIABLE = "DBT_E2E_FALLBACK_OWNER"
VARIABLES = (SCHEMA_VARIABLE, MODEL_OWNER_VARIABLE, FALLBACK_OWNER_VARIABLE)

# dbt Cloud run status codes.
SUCCESS, ERROR, CANCELLED = 10, 20, 30
_RUN_TIMEOUT = 900


@dataclass(frozen=True)
class DbtCloudApi:
    """The account's administrative API, called with the suite's service token."""

    url: str
    account_id: str
    token: str = field(repr=False)

    @classmethod
    def from_env(cls) -> DbtCloudApi:
        token = Env(TOKEN_ENV).get()
        mask_secrets(token)
        return cls(Env(URL_ENV).get().rstrip("/"), Env(ACCOUNT_ENV).get(), token)

    def call(self, method: str, path: str, *, version: str = "v3", body: Any = None, params: Any = None) -> Any:
        response = requests.request(
            method,
            f"{self.url}/api/{version}/accounts/{self.account_id}/{path}",
            headers={"Authorization": f"Token {self.token}", "Content-Type": "application/json"},
            json=body,
            params=params,
            timeout=60,
        )
        if not response.ok:
            # The body names the failing field; it never echoes the token.
            raise RuntimeError(f"dbt Cloud {method} {path} answered {response.status_code}: {response.text[:300]}")
        return response.json().get("data") if response.content else None

    def delete(self, path: str, *, version: str = "v3") -> None:
        response = requests.delete(
            f"{self.url}/api/{version}/accounts/{self.account_id}/{path}",
            headers={"Authorization": f"Token {self.token}"},
            timeout=60,
        )
        if response.status_code not in (200, 204, 404):
            raise RuntimeError(f"dbt Cloud DELETE {path} answered {response.status_code}: {response.text[:300]}")


@dataclass(frozen=True)
class DbtCloudProject:
    api: DbtCloudApi
    name: str
    project_id: int
    environment_id: int


@contextmanager
def owned_project(api: DbtCloudApi, instance: RedshiftInstance) -> Iterator[DbtCloudProject]:
    """Create the session's project, connection, repository, credentials and environment.

    Each delete is registered as soon as its object exists, so a failed step removes what
    the earlier ones made.
    """
    name = f"{NAME_PREFIX}{uuid.uuid4().hex[:12]}"
    host, _, port = Env(HOST_PORT_ENV).get().rpartition(":")
    account = int(api.account_id)
    with ExitStack() as cleanup:
        connection = api.call(
            "POST",
            "connections/",
            body={
                "account_id": account,
                "name": name,
                "adapter_version": "redshift_v0",
                "config": {"hostname": host, "port": int(port), "dbname": instance.database},
            },
        )
        cleanup.callback(api.delete, f"connections/{connection['id']}/")
        project = api.call(
            "POST", "projects/", body={"account_id": account, "name": name, "dbt_project_subdirectory": SUBDIRECTORY}
        )
        project_id = project["id"]
        cleanup.callback(api.delete, f"projects/{project_id}/")
        repository = api.call(
            "POST",
            f"projects/{project_id}/repositories/",
            body={
                "account_id": account,
                "project_id": project_id,
                "remote_url": f"git://github.com/{REPOSITORY}.git",
                "git_clone_strategy": "github_app",
                "github_installation_id": int(Env(GITHUB_INSTALLATION_ENV).get()),
            },
        )
        cleanup.callback(api.delete, f"projects/{project_id}/repositories/{repository['id']}/")
        api.call(
            "POST",
            f"projects/{project_id}/",
            body={
                "id": project_id,
                "account_id": account,
                "name": name,
                "dbt_project_subdirectory": SUBDIRECTORY,
                "repository_id": repository["id"],
                "connection_id": connection["id"],
            },
        )
        credentials = api.call(
            "POST",
            f"projects/{project_id}/credentials/",
            body={
                "account_id": account,
                "project_id": project_id,
                "type": "redshift",
                "state": 1,
                "threads": 4,
                "username": Env(USERNAME_ENV).get(),
                "password": Env(PASSWORD_ENV).get(),
                # Unused: the project's generate_schema_name puts every relation in DBT_E2E_SCHEMA.
                "default_schema": "cli_e2e_v2_unused",
                "target_name": "default",
            },
        )
        cleanup.callback(api.delete, f"projects/{project_id}/credentials/{credentials['id']}/")
        environment = api.call(
            "POST",
            "environments/",
            body={
                "account_id": account,
                "project_id": project_id,
                "name": name,
                "type": "deployment",
                "deployment_type": "production",
                # The version dbt Cloud runs for its users; see README.md "dbt Cloud".
                "dbt_version": "latest",
                "credentials_id": credentials["id"],
                "connection_id": connection["id"],
                "use_custom_branch": True,
                "custom_branch": BRANCH,
            },
        )
        cleanup.callback(api.delete, f"projects/{project_id}/environments/{environment['id']}/")
        for variable in VARIABLES:
            # A job-level value overrides this; a job that forgets one fails on the marker.
            api.call(
                "POST",
                f"projects/{project_id}/environment-variables/",
                body={
                    "account_id": account,
                    "project_id": project_id,
                    "name": variable,
                    "type": "project",
                    "raw_value": "unset",
                },
            )
        logger.info("Owned dbt Cloud project=%s id=%s", name, project_id)
        yield DbtCloudProject(api, name, project_id, environment["id"])


def create_job(
    cleanup: ExitStack,
    project: DbtCloudProject,
    *,
    variables: Mapping[str, str],
    steps: Sequence[str],
    generate_docs: bool,
) -> int:
    """Create one job of the project with its own variable values; `cleanup` deletes it."""
    if set(variables) != set(VARIABLES):
        raise ValueError(f"a job sets exactly {VARIABLES}")
    account = int(project.api.account_id)
    job = project.api.call(
        "POST",
        "jobs/",
        version="v2",
        body={
            "account_id": account,
            "project_id": project.project_id,
            "environment_id": project.environment_id,
            "name": f"{project.name}-{uuid.uuid4().hex[:8]}",
            "execute_steps": list(steps),
            "generate_docs": generate_docs,
            "state": 1,
            "settings": {"threads": 4, "target_name": "default"},
            "triggers": {"github_webhook": False, "schedule": False, "git_provider_webhook": False},
        },
    )
    cleanup.callback(project.api.delete, f"jobs/{job['id']}/", version="v2")
    for name, value in variables.items():
        project.api.call(
            "POST",
            f"projects/{project.project_id}/environment-variables/",
            body={
                "account_id": account,
                "project_id": project.project_id,
                "name": name,
                "type": "job",
                "raw_value": value,
                "job_definition_id": job["id"],
            },
        )
    return job["id"]


def run_job(project: DbtCloudProject, job_id: int) -> dict[str, Any]:
    """Trigger one run and wait for it; a failed dbt step still completes the run with ERROR."""
    run = project.api.call("POST", f"jobs/{job_id}/run/", version="v2", body={"cause": "cli-e2e-v2"})
    deadline = time.monotonic() + _RUN_TIMEOUT
    while not run["is_complete"]:
        if time.monotonic() > deadline:
            raise TimeoutError(f"dbt Cloud run {run['id']} of job {job_id} did not finish in {_RUN_TIMEOUT}s")
        time.sleep(10)
        run = project.api.call("GET", f"runs/{run['id']}/", version="v2", params={"include_related": '["run_steps"]'})
    steps = [(step["name"], step["status_humanized"]) for step in run.get("run_steps") or []]
    logger.info("dbt Cloud run %s of job %s: %s %s", run["id"], job_id, run["status_humanized"], steps)
    if run["status"] not in (SUCCESS, ERROR):
        raise RuntimeError(f"dbt Cloud run {run['id']} ended {run['status_humanized']}: {steps}")
    return run
