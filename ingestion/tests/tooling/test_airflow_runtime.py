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


"""Test pin ownership and the Airflow artifact validation command."""

import hashlib
import shutil
import subprocess
import sys
import zipfile
from pathlib import Path

import pytest
from scripts.airflow_runtime import (
    Pin,
    airflow_pins,
    build_wheels,
    check_resolution,
    markers,
    render_pins,
)

from ingestion.tests.utils.python_tooling import UV_VERSION

APPROVED = "a" * 64
UNAPPROVED = "b" * 64
ROOT = Path(__file__).resolve().parents[3]


def selection(version="1.0", digest=APPROVED):
    return [{"name": "library", "version": version, "wheels": [{"hashes": {"sha256": digest}}]}]


def test_sdk_pin_wins_over_airflow_pin():
    sdk = {"library": Pin("1.0", {APPROVED})}
    airflow = {"library": Pin("2.0", {UNAPPROVED})}

    assert check_resolution(selection(), sdk, airflow) == {}


@pytest.mark.parametrize(
    ("approved", "resolved", "error"),
    [
        ({}, selection(), "missing pin"),
        ({"library": Pin("2.0", {APPROVED})}, selection(), "pinned to 2.0"),
        ({"library": Pin("1.0", {APPROVED})}, selection(digest=UNAPPROVED), "unapproved archive hash"),
        ({"library": Pin("1.0", {APPROVED})}, [{"name": "library", "version": "1.0"}], "unapproved archive hash"),
        (
            {"library": Pin("1.0", {APPROVED})},
            [{**selection()[0], "sdist": {"url": "https://example.com/library-1.0.tar.gz"}}],
            "unapproved archive hash",
        ),
    ],
)
def test_invalid_resolution_fails(approved, resolved, error):
    with pytest.raises(ValueError, match=error):
        check_resolution(resolved, {}, approved)


@pytest.mark.parametrize("count", [0, 2])
def test_build_rejects_missing_or_ambiguous_sdk_wheel(tmp_path, count):
    for version in range(count):
        (tmp_path / f"openmetadata_ingestion-{version}.0-py3-none-any.whl").touch()
    successful_builder = shutil.which("true")
    assert successful_builder

    with pytest.raises(ValueError, match=f"Expected exactly one openmetadata-ingestion wheel.*found {count}"):
        build_wheels(successful_builder, tmp_path, sys.executable, tmp_path / "build-constraints.txt")


def test_platform_pins_round_trip_with_their_approved_hashes(tmp_path):
    linux_arm = ("3.12", "linux", "aarch64")
    linux_amd = ("3.12", "linux", "x86_64")
    mac_arm = ("3.12", "darwin", "arm64")
    candidate = tmp_path / "runtime-constraints.txt"
    candidate.write_text(
        render_pins(
            {
                ("library", "1.0"): {linux_arm: {APPROVED}, mac_arm: {UNAPPROVED}},
                ("library", "2.0"): {linux_amd: {UNAPPROVED}},
            },
            {linux_arm, linux_amd, mac_arm},
        ),
        encoding="utf-8",
    )

    assert airflow_pins(candidate, markers("3.12.1", "aarch64", "Linux", "linux")) == {
        "library": Pin("1.0", {APPROVED, UNAPPROVED})
    }
    assert airflow_pins(candidate, markers("3.12.1", "arm64", "Darwin", "darwin")) == {
        "library": Pin("1.0", {APPROVED, UNAPPROVED})
    }
    assert airflow_pins(candidate, markers("3.12.1", "x86_64", "Linux", "linux")) == {
        "library": Pin("2.0", {UNAPPROVED})
    }
    assert airflow_pins(candidate, markers("3.12.1", "x86_64", "Darwin", "darwin")) == {}
    assert airflow_pins(candidate, markers("3.11.1", "aarch64", "Linux", "linux")) == {}


def write_wheel(directory, name, files, metadata="", *, version="1.0.0"):
    wheel = directory / f"{name}-{version}-py3-none-any.whl"
    info = f"{name}-{version}.dist-info"
    with zipfile.ZipFile(wheel, "w") as archive:
        archive.writestr(
            f"{info}/METADATA",
            f"Metadata-Version: 2.3\nName: {name}\nVersion: {version}\n{metadata}",
        )
        archive.writestr(f"{info}/WHEEL", "Wheel-Version: 1.0\nRoot-Is-Purelib: true\nTag: py3-none-any\n")
        archive.writestr(f"{info}/RECORD", "")
        for path, content in files.items():
            archive.writestr(path, content)
    return wheel


@pytest.mark.parametrize(
    ("apis_version", "has_template", "error"),
    [
        ("1.0.0", True, None),
        ("1.1.0", True, "SDK and managed API versions differ"),
        ("1.0.0", False, "Missing REST API index.html"),
    ],
    ids=["valid", "version-mismatch", "missing-template"],
)
def test_validate_installs_wheels_and_runs_smoke_checks(tmp_path, monkeypatch, apis_version, has_template, error):
    uv = subprocess.check_output([sys.executable, ROOT / "scripts/python_tools.py", "uv-path"], text=True).strip()
    monkeypatch.setenv("OM_UV_EXECUTABLE", uv)
    monkeypatch.setenv("UV_OFFLINE", "true")
    monkeypatch.setenv("PYTHONPATH", "")
    monkeypatch.setenv("TMPDIR", str(tmp_path))
    for path in ("scripts/airflow_runtime.py", "scripts/python_tools.py", "ingestion/uv.lock"):
        destination = tmp_path / path
        destination.parent.mkdir(exist_ok=True)
        shutil.copyfile(ROOT / path, destination)
    (tmp_path / "ingestion/pyproject.toml").write_text(
        f'[tool.uv]\nrequired-version = "=={UV_VERSION}"\n[dependency-groups]\nbootstrap = []\n',
        encoding="utf-8",
    )
    (tmp_path / "openmetadata-airflow-apis").mkdir()

    dependency = write_wheel(
        tmp_path,
        "fixture_dependency",
        {
            "fixture_dependency.py": "VALUE = 'extra loaded'\n",
            "presidio_analyzer/__init__.py": "class AnalyzerEngine: pass\n",
        },
    )
    digest = hashlib.sha256(dependency.read_bytes()).hexdigest()
    (tmp_path / "openmetadata-airflow-apis/runtime-constraints.txt").write_text(
        f"fixture-dependency==1.0.0 --hash=sha256:{digest}\n", encoding="utf-8"
    )
    sdk = write_wheel(
        tmp_path,
        "openmetadata_ingestion",
        {
            "metadata/cli.py": "from fixture_dependency import VALUE\ndef main():\n    print(VALUE)\n",
            "metadata/generated/schema/entity/services/ingestionPipelines/ingestionPipeline.py": (
                "class IngestionPipeline:\n    pass\n"
            ),
            "openmetadata_ingestion-1.0.0.dist-info/entry_points.txt": (
                "[console_scripts]\nmetadata = metadata.cli:main\n"
            ),
        },
        f"Provides-Extra: all\nRequires-Dist: fixture-dependency @ {dependency.as_uri()} ; extra == 'all'\n",
    )
    api_files = {
        "airflow/plugins_manager.py": (
            "from importlib.metadata import entry_points\n"
            "def get_plugin_info():\n"
            "    plugins = (entry.load() for entry in entry_points(group='airflow.plugins'))\n"
            "    return [dict(name=plugin.name, flask_blueprints=plugin.flask_blueprints) for plugin in plugins]\n"
        ),
        "openmetadata_managed_apis/plugin.py": (
            "class RestApiPlugin:\n    name = 'fixture-plugin'\n    flask_blueprints = ['fixture-blueprint']\n"
        ),
        "openmetadata_managed_apis/resources/dag_runner.j2": "fixture DAG template",
        f"openmetadata_managed_apis-{apis_version}.dist-info/entry_points.txt": (
            "[airflow.plugins]\nfixture-plugin = openmetadata_managed_apis.plugin:RestApiPlugin\n"
        ),
    }
    if has_template:
        api_files["openmetadata_managed_apis/views/templates/rest_api/index.html"] = "fixture API template"
    apis = write_wheel(
        tmp_path,
        "openmetadata_managed_apis",
        api_files,
        "Requires-Dist: openmetadata-ingestion==1.0.0\n",
        version=apis_version,
    )

    result = subprocess.run(
        [
            sys.executable,
            tmp_path / "scripts/airflow_runtime.py",
            "--python",
            sys.executable,
            "validate",
            "--sdk-wheel",
            sdk,
            "--apis-wheel",
            apis,
        ],
        cwd=tmp_path,
        capture_output=True,
        text=True,
        check=False,
        timeout=60,
    )
    assert "All installed packages are compatible" in result.stderr
    assert "extra loaded" in result.stdout
    if error:
        assert result.returncode != 0
        assert error in result.stderr
    else:
        assert result.returncode == 0, result.stdout + result.stderr
        assert "IngestionPipeline fixture-plugin" in result.stdout
