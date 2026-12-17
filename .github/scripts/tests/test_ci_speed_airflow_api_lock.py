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

"""Exercise lock validation and its CI summary."""

import os
import shutil
import subprocess
import sys
from pathlib import Path

SCRIPTS = Path(__file__).resolve().parents[1]


def test_stale_lock_reports_only_the_missing_extra_and_keeps_the_lock(tmp_path):
    uv = os.environ.get("OM_UV_EXECUTABLE") or shutil.which("uv")
    assert uv, "The CI tooling tests require uv."
    project = tmp_path / "openmetadata-airflow-apis"
    project.mkdir()
    (project / "pyproject.toml").write_text(
        """[project]
name = "openmetadata-managed-apis"
version = "1.0"
requires-python = ">=3.10"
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
requires-python = ">=3.10"

[project.optional-dependencies]
airflow = []
"""
    )
    summary = tmp_path / "summary"
    env = {
        **os.environ,
        "UV_OFFLINE": "1",
        "GITHUB_STEP_SUMMARY": str(summary),
    }
    command = [
        sys.executable,
        str(SCRIPTS / "check_airflow_api_lock.py"),
        "--root",
        str(tmp_path),
        "--uv",
        uv,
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
    stale_summary = summary.read_text()
    assert "The Airflow API dependency lock is stale." in stale_summary
    assert "<pre>Add openmetadata-ingestion extra solr</pre>" in stale_summary
    assert "lock --project openmetadata-airflow-apis" in stale_summary
    assert lock.read_bytes() == original

    refresh()
    summary.unlink()
    result = subprocess.run(command, env=env, capture_output=True, text=True)
    assert result.returncode == 0, result.stdout + result.stderr
    assert summary.read_text() == "The Airflow API dependency lock is current.\n"

    manifest = project / "pyproject.toml"
    manifest.write_text(
        manifest.read_text().replace(
            '"openmetadata-ingestion[airflow]"',
            '"openmetadata-ingestion[airflow]", "click==8.1.0", "click==8.2.0"',
        )
    )
    summary.unlink()
    result = subprocess.run(command, env=env, capture_output=True, text=True)
    assert result.returncode == 1, result.stdout + result.stderr
    assert summary.read_text() == (
        "Airflow API lock validation failed. See the uv diagnostic in the job log.\n"
    )
    assert "No solution found" in result.stderr
