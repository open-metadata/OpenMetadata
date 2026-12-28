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

"""Exercise the release commands with a fixture SDK lock."""

import hashlib
import shutil
import subprocess
import sys
from pathlib import Path

import pytest

from ingestion.tests.utils.python_tooling import UV_VERSION

ROOT = Path(__file__).resolve().parents[3]


@pytest.fixture
def release_projects(tmp_path, monkeypatch):
    uv = subprocess.check_output(
        [sys.executable, ROOT / "scripts/python_tools.py", "uv-path"], text=True, timeout=60
    ).strip()
    monkeypatch.setenv("OM_UV_EXECUTABLE", uv)
    scripts = tmp_path / "scripts"
    scripts.mkdir()
    for name in ("python_release.py", "python_tools.py"):
        shutil.copyfile(ROOT / "scripts" / name, scripts / name)
    build_system = '[build-system]\nrequires = ["setuptools==83.0.0"]\nbuild-backend = "setuptools.build_meta"\n'
    sdk = tmp_path / "ingestion"
    sdk.mkdir()
    (sdk / "pyproject.toml").write_text(
        build_system + '[project]\nname = "openmetadata-ingestion"\nversion = "1.0.0"\n'
        'requires-python = ">=3.10"\ndependencies = ["idna==3.11"]\n'
        '[dependency-groups]\nrelease-build = ["setuptools==83.0.0"]\n'
        f'[tool.uv]\nrequired-version = "=={UV_VERSION}"\n'
    )
    subprocess.run([uv, "lock", "--project", sdk], check=True, capture_output=True, timeout=60)
    apis = tmp_path / "openmetadata-airflow-apis"
    apis.mkdir()
    (apis / "pyproject.toml").write_text(
        build_system + '[project]\nname = "openmetadata-managed-apis"\nversion = "1.0.0"\n'
        'requires-python = ">=3.10"\ndependencies = ["idna>=3"]\n'
    )
    (apis / "openmetadata_managed_apis.py").write_text('RELEASE_MARKER = "packaged"\n')
    return tmp_path


def build_managed_apis(root):
    return subprocess.run(
        [sys.executable, "scripts/python_release.py", "build", "openmetadata-airflow-apis", "--out-dir", "dist"],
        cwd=root,
        capture_output=True,
        text=True,
        check=False,
        timeout=120,
    )


def test_release_builds_and_installs_airflow_with_the_sdk_lock(release_projects, monkeypatch):
    root = release_projects
    result = build_managed_apis(root)
    assert result.returncode == 0, result.stdout + result.stderr
    output = root / "dist"
    assert (output / "openmetadata_managed_apis-1.0.0-py3-none-any.whl").is_file()
    sdist = output / "openmetadata_managed_apis-1.0.0.tar.gz"
    assert sdist.is_file()
    assert not (root / "openmetadata-airflow-apis/uv.lock").exists()

    monkeypatch.syspath_prepend(str(ROOT / "scripts"))
    from python_release import ensure_uv, export, install, prepare_build_inputs

    uv = ensure_uv()
    validation = root / "validation"
    validation.mkdir()
    sdk = root / "ingestion"
    constraints = prepare_build_inputs(uv, sdk, validation)
    requirements = validation / "requirements.txt"
    export(uv, sdk, requirements)
    with requirements.open("a", encoding="utf-8") as stream:
        digest = hashlib.sha256(sdist.read_bytes()).hexdigest()
        stream.write(f"openmetadata-managed-apis @ {sdist.as_uri()} --hash=sha256:{digest}\n")
    python = install(uv, validation / "env", requirements, constraints, cwd=validation)
    subprocess.run(
        [
            python,
            "-I",
            "-c",
            "from importlib.metadata import version\n"
            "from openmetadata_managed_apis import RELEASE_MARKER\n"
            "assert RELEASE_MARKER == 'packaged'\n"
            "assert version('idna') == '3.11'\n",
        ],
        cwd=validation,
        check=True,
        timeout=30,
    )


def test_release_rejects_a_stale_sdk_lock(release_projects):
    project = release_projects / "ingestion"
    config = project / "pyproject.toml"
    config.write_text(config.read_text().replace("idna==3.11", "idna==3.10"))
    lock = (project / "uv.lock").read_bytes()

    result = build_managed_apis(release_projects)

    assert result.returncode != 0
    assert "needs to be updated" in result.stderr, result.stderr
    assert not (release_projects / "dist").exists()
    assert (project / "uv.lock").read_bytes() == lock


def test_release_rejects_an_unpinned_backend_requirement(release_projects):
    project = release_projects / "openmetadata-airflow-apis"
    config = project / "pyproject.toml"
    config.write_text(
        config.read_text().replace(
            'build-backend = "setuptools.build_meta"', 'build-backend = "_backend"\nbackend-path = ["."]'
        )
    )
    (project / "_backend.py").write_text(
        "from setuptools.build_meta import build_sdist\n"
        "def get_requires_for_build_sdist(config_settings=None):\n"
        "    return ['wheel']\n"
    )

    result = build_managed_apis(release_projects)

    assert result.returncode != 0
    # uv wraps long error lines, so the message can span two of them.
    assert "no trusted hash was provided for: `wheel`" in " ".join(result.stderr.split()), result.stderr
    assert not list((release_projects / "dist").glob("*.tar.gz"))
    assert not list((release_projects / "dist").glob("*.whl"))
