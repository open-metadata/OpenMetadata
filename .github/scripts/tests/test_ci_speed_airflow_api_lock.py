#  Copyright 2026 Collate
#  Licensed under the Apache License, Version 2.0 (the "License");
#  you may not use this file except in compliance with the License.
#  You may obtain a copy of the License at
#  http://www.apache.org/licenses/LICENSE-2.0
#  Unless required by applicable law or agreed to in writing, software
#  distributed under the License is distributed on an "AS IS" BASIS,
#  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
#  See the License for the specific language governing permissions and
#  limitations under the License.

"""Exercise lock validation and publication from a completed CI run."""

import json
import os
import shutil
import subprocess
import sys
from pathlib import Path

import pytest

SCRIPTS = Path(__file__).resolve().parents[1]
SHA = "a" * 40


def test_stale_lock_reports_only_the_missing_extra_and_keeps_the_lock(tmp_path):
    uv = os.environ.get("OM_UV_EXECUTABLE") or shutil.which("uv")
    assert uv, "The CI tooling tests require uv."
    project = tmp_path / "openmetadata-airflow-apis"
    project.mkdir()
    (project / "pyproject.toml").write_text(
        """[project]
name = "openmetadata-managed-apis"
version = "1.0"
requires-python = ">=3.12"
dependencies = ["openmetadata-ingestion[airflow]"]

[tool.uv.sources]
openmetadata-ingestion = { path = "../ingestion", package = false }
"""
    )
    ingestion = tmp_path / "ingestion"
    ingestion.mkdir()
    sdk = ingestion / "pyproject.toml"
    sdk.write_text(
        """[project]
name = "openmetadata-ingestion"
version = "1.0"
requires-python = ">=3.12"

[project.optional-dependencies]
airflow = []
"""
    )
    report = tmp_path / "report.json"
    env = {
        **os.environ,
        "UV_OFFLINE": "1",
        "GITHUB_STEP_SUMMARY": str(tmp_path / "summary"),
    }
    command = [
        sys.executable,
        str(SCRIPTS / "check_airflow_api_lock.py"),
        "--root",
        str(tmp_path),
        "--uv",
        uv,
        "--report",
        str(report),
    ]

    def refresh():
        subprocess.run(
            [uv, "lock", "--python", sys.executable, "--project", project],
            env=env,
            check=True,
        )

    refresh()
    lock = project / "uv.lock"
    original = lock.read_bytes()
    sdk.write_text(sdk.read_text() + "solr = []\n")
    result = subprocess.run(command, env=env, capture_output=True, text=True)
    assert result.returncode == 1, result.stdout + result.stderr
    assert json.loads(report.read_text()) == {
        "status": "stale",
        "changes": ["Add openmetadata-ingestion extra solr"],
        "omitted": 0,
    }
    assert "Add openmetadata-ingestion extra solr" in (tmp_path / "summary").read_text()
    assert lock.read_bytes() == original

    refresh()
    result = subprocess.run(command, env=env, capture_output=True, text=True)
    assert result.returncode == 0, result.stdout + result.stderr
    assert json.loads(report.read_text())["status"] == "current"

    manifest = project / "pyproject.toml"
    manifest.write_text(
        manifest.read_text().replace(
            '"openmetadata-ingestion[airflow]"',
            '"openmetadata-ingestion[airflow]", "click==8.1.0", "click==8.2.0"',
        )
    )
    result = subprocess.run(command, env=env, capture_output=True, text=True)
    assert result.returncode == 1, result.stdout + result.stderr
    assert json.loads(report.read_text()) == {
        "status": "error",
        "changes": [],
        "omitted": 0,
    }
    assert "No solution found" in result.stderr


@pytest.mark.parametrize(
    ("status", "existing_run", "head_sha", "expected"),
    [
        ("stale", None, SHA, "create"),
        ("stale", 8, SHA, "update"),
        ("stale", 10, SHA, None),
        ("stale", None, "b" * 40, None),
        ("current", 8, SHA, "update"),
        ("current", None, SHA, None),
        ("error", 8, SHA, None),
    ],
)
def test_publisher_changes_only_the_matching_pr_comment(
    tmp_path, status, existing_run, head_sha, expected
):
    report = tmp_path / "report.json"
    report.write_text(
        json.dumps(
            {
                "status": status,
                "changes": ["Add example extra <test> @team"]
                if status == "stale"
                else [],
                "omitted": 0,
            }
        )
    )
    fixture = {
        "source": SHA,
        "head": head_sha,
        "existing": existing_run,
        "helper": str(SCRIPTS / "publish_airflow_api_lock_comment.cjs"),
    }
    harness = r"""
const fixture = JSON.parse(process.argv[1]);
const publish = require(fixture.helper);
const comments = fixture.existing ? [{
  id: 2, user: { login: 'github-actions[bot]' },
  body: '<!-- airflow-api-lock -->\n<!-- airflow-api-lock-run:' + fixture.existing + ':1 -->',
}] : [];
const calls = [];
const pull = {
  number: 42, state: 'open', base: { repo: { id: 1 } },
  head: { sha: fixture.source, repo: { id: 2 } },
};
const github = {
  rest: {
    repos: { listPullRequestsAssociatedWithCommit: async () => ({ data: [pull] }) },
    pulls: { get: async () => ({ data: { ...pull, head: { ...pull.head, sha: fixture.head } } }) },
    issues: {
      listComments: () => {},
      createComment: async (request) => calls.push(['create', request]),
      updateComment: async (request) => calls.push(['update', request]),
    },
  },
  paginate: { iterator: async function* () { yield { data: comments }; } },
};
const context = {
  repo: { owner: 'example', repo: 'project' },
  payload: { workflow_run: {
    id: 9, run_attempt: 1, event: 'pull_request', repository: { id: 1 }, head_repository: { id: 2 },
    head_sha: fixture.source, pull_requests: [],
  } },
};
publish({ github, context, core: { notice: () => {} } })
  .then(() => process.stdout.write(JSON.stringify(calls)))
  .catch((error) => { console.error(error); process.exitCode = 1; });
"""
    result = subprocess.run(
        ["node", "-e", harness, json.dumps(fixture)],
        env={**os.environ, "LOCK_REPORT_PATH": str(report)},
        capture_output=True,
        text=True,
    )
    assert result.returncode == 0, result.stdout + result.stderr
    calls = json.loads(result.stdout)
    if expected is None:
        assert calls == []
        return
    [(operation, request)] = calls
    assert operation == expected
    identity = {"create": ("issue_number", 42), "update": ("comment_id", 2)}
    key, value = identity[expected]
    assert request[key] == value
    assert f"dependency lock is {status}" in request["body"]
    if status == "stale":
        assert "Add example extra &lt;test&gt; &#64;team" in request["body"]
        assert "lock --project openmetadata-airflow-apis" in request["body"]
