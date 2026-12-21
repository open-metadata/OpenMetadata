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

"""Build and validate Python release artifacts with hashed uv lock inputs."""

import argparse
import hashlib
import os
import subprocess
import sys
import tempfile
from pathlib import Path

from python_tools import ROOT, ensure_uv

SDK = ROOT / "ingestion"
AIRFLOW = ROOT / "openmetadata-airflow-apis"
TWINE_ENV = SDK / ".nox/release-publish"
# ADR:2026-12-18-python-release-packages-use-their-own-locks
HASHED_BUILDS = ("--require-build-hashes", "--preview-features", "build-dependency-hashes", "--no-cache")


def export(uv, project, requirements, *selection, interpreter=sys.executable):
    subprocess.run(
        [
            uv,
            "export",
            "--frozen",
            "--project",
            project,
            "--python",
            interpreter,
            "--no-emit-local",
            "--output-file",
            requirements,
            *selection,
        ],
        check=True,
        stdout=subprocess.DEVNULL,
    )


def build(uv, source, project, output):
    with tempfile.TemporaryDirectory() as temporary:
        constraints = prepare_build_inputs(uv, project, Path(temporary))
        subprocess.run(
            [
                uv,
                "build",
                source,
                "--python",
                sys.executable,
                "--out-dir",
                output,
                "--clear",
                "--build-constraints",
                constraints,
                *HASHED_BUILDS,
            ],
            check=True,
        )


def install(uv, environment, requirements, constraints, *, cwd, interpreter=sys.executable):
    subprocess.run([uv, "venv", "--clear", "--python", interpreter, environment], check=True, cwd=cwd)
    python = environment / "bin/python"
    subprocess.run(
        [
            uv,
            "pip",
            "install",
            "--python",
            python,
            "--require-hashes",
            "--build-constraints",
            constraints,
            *HASHED_BUILDS,
            "-r",
            requirements,
        ],
        check=True,
        cwd=cwd,
    )
    subprocess.run([uv, "pip", "check", "--python", python], check=True, cwd=cwd)
    return python


def prepare_build_inputs(uv, project, directory, *, interpreter=sys.executable):
    constraints = directory / "build.txt"
    export(uv, project, constraints, "--only-group", "release-build", interpreter=interpreter)
    # Checking editable SDK metadata can run the backend before uv checks the lock.
    python = install(uv, directory / "build-env", constraints, constraints, cwd=directory, interpreter=interpreter)
    subprocess.run(
        [uv, "lock", "--check", "--no-build-isolation", "--no-cache", "--project", project, "--python", python],
        check=True,
    )
    return constraints


def validate(uv, project, directory, selection, artifacts, smoke, *, interpreter=sys.executable):
    directory.mkdir()
    constraints = prepare_build_inputs(uv, project, directory, interpreter=interpreter)
    requirements = directory / "requirements.txt"
    export(uv, project, requirements, *selection, interpreter=interpreter)
    with requirements.open("a", encoding="utf-8") as stream:
        for name, artifact in artifacts:
            digest = hashlib.sha256(artifact.read_bytes()).hexdigest()
            stream.write(f"{name} @ {artifact.as_uri()} --hash=sha256:{digest}\n")
    python = install(uv, directory / "env", requirements, constraints, cwd=directory, interpreter=interpreter)
    environment = {**os.environ, "AIRFLOW_HOME": str(directory / "airflow")}
    subprocess.run([python, "-I", "-c", smoke], check=True, cwd=directory, env=environment)
    subprocess.run(
        [python, "-I", python.with_name("metadata"), "--version"], check=True, cwd=directory, env=environment
    )


def distribution(project, pattern):
    artifacts = list((project / "dist").glob(pattern))
    if len(artifacts) != 1:
        raise ValueError(f"Expected one {pattern} artifact in {project / 'dist'}, found {len(artifacts)}")
    return artifacts[0]


def check(uv, pattern, sdk_interpreters):
    sdk = distribution(SDK, pattern)
    airflow = distribution(AIRFLOW, pattern)
    for interpreter in sdk_interpreters:
        with tempfile.TemporaryDirectory() as temporary:
            validate(
                uv,
                SDK,
                Path(temporary) / "sdk",
                ["--extra", "all"],
                [("openmetadata-ingestion[all]", sdk)],
                "import pandas, psycopg2\n"
                "from metadata.generated.antlr.FqnLexer import FqnLexer\n"
                "from metadata.generated.schema.entity.data.table import Table\n"
                "from importlib.resources import files\n"
                "assert any(files('metadata.examples').joinpath('workflows').iterdir())",
                interpreter=interpreter,
            )
    if pattern == "*.whl":
        subprocess.run(
            ["make", "validate_apis", f"SDK_WHEEL={sdk}", f"APIS_WHEEL={airflow}", f"PYTHON={sys.executable}", "ARGS="],
            check=True,
            cwd=ROOT,
        )
        return

    sdk_wheel = distribution(SDK, "*.whl")
    with tempfile.TemporaryDirectory() as temporary:
        validate(
            uv,
            AIRFLOW,
            Path(temporary) / "api",
            ["--group", "test"],
            [("openmetadata-ingestion[airflow,pii-processor]", sdk_wheel), ("openmetadata-managed-apis", airflow)],
            "from importlib.metadata import entry_points, version\n"
            "from importlib.resources import files\n"
            "from airflow.plugins_manager import AirflowPlugin\n"
            "from metadata.ingestion.source.pipeline.airflow.metadata import AirflowSource\n"
            "from presidio_analyzer import AnalyzerEngine\n"
            "assert version('openmetadata-ingestion') == version('openmetadata-managed-apis')\n"
            "plugin, = entry_points(group='airflow.plugins', name='openmetadata_managed_apis')\n"
            "assert issubclass(plugin.load(), AirflowPlugin)\n"
            "resources = files('openmetadata_managed_apis')\n"
            "assert resources.joinpath('resources/dag_runner.j2').is_file()\n"
            "assert resources.joinpath('views/templates/rest_api/index.html').is_file()",
        )


def check_metadata(uv):
    with tempfile.TemporaryDirectory() as temporary:
        directory = Path(temporary)
        constraints = prepare_build_inputs(uv, SDK, directory)
        requirements = directory / "publish.txt"
        export(uv, SDK, requirements, "--only-group", "release-publish")
        python = install(uv, TWINE_ENV, requirements, constraints, cwd=directory)
        artifacts = [distribution(project, pattern) for project in (SDK, AIRFLOW) for pattern in ("*.whl", "*.tar.gz")]
        subprocess.run([python, "-I", "-m", "twine", "check", *artifacts], check=True, cwd=directory)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    build_parser = commands.add_parser("build")
    build_parser.add_argument("source", type=Path)
    build_parser.add_argument("--lock-project", type=Path)
    build_parser.add_argument("--out-dir", type=Path, required=True)
    check_parser = commands.add_parser("check")
    check_parser.add_argument(
        "--sdist",
        action="store_true",
        help="Install both sdists. The managed API check uses the SDK wheel to preserve the SDK build pins.",
    )
    check_parser.add_argument("--sdk-versions", help="Comma-separated Python versions for the SDK install checks")
    commands.add_parser("check-metadata")
    args = parser.parse_args()
    try:
        uv = ensure_uv()
        if args.command == "build":
            build(uv, args.source, args.lock_project or args.source, args.out_dir)
        elif args.command == "check":
            sdk_interpreters = args.sdk_versions.split(",") if args.sdk_versions else [sys.executable]
            check(uv, "*.tar.gz" if args.sdist else "*.whl", sdk_interpreters)
        else:
            check_metadata(uv)
    except subprocess.CalledProcessError as error:
        parser.exit(error.returncode)
    except (RuntimeError, ValueError) as error:
        parser.exit(1, f"{error}\n")


if __name__ == "__main__":
    main()
