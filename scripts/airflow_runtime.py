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


"""Compose the OSS Airflow API runtime from SDK and Airflow-owned pins."""

import argparse
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
from collections import defaultdict
from dataclasses import dataclass
from pathlib import Path

from packaging.markers import Marker
from packaging.requirements import Requirement
from packaging.utils import canonicalize_name, parse_sdist_filename, parse_wheel_filename

try:
    import tomllib
except ImportError:
    import tomli as tomllib

ROOT = Path(__file__).resolve().parents[1]
SDK = ROOT / "ingestion"
APIS = ROOT / "openmetadata-airflow-apis"
PINS = APIS / "runtime-constraints.txt"
SDK_NAME = "openmetadata-ingestion"
APIS_NAME = "openmetadata-managed-apis"
HASHED_BUILDS = ("--require-build-hashes", "--preview-features", "build-dependency-hashes")
PLATFORMS = {
    "aarch64-apple-darwin": ("darwin", "Darwin", "arm64"),
    "x86_64-manylinux_2_28": ("linux", "Linux", "x86_64"),
    "aarch64-manylinux_2_28": ("linux", "Linux", "aarch64"),
}


@dataclass(frozen=True)
class Pin:
    version: str
    hashes: set[str]


def read_toml(path):
    return tomllib.loads(path.read_text(encoding="utf-8"))


def hashes(package):
    archives = [*package.get("wheels", []), package.get("sdist"), package.get("archive")]
    return {
        (archive.get("hash") or archive.get("hashes", {}).get("sha256", "")).removeprefix("sha256:")
        for archive in archives
        if archive is not None
    }


def sdk_pins(environment):
    lock = SDK / "uv.lock"
    pins = {}
    for package in read_toml(lock)["package"]:
        source = package["source"]
        if not ({"registry", "url"} & source.keys()):
            continue
        markers = package.get("resolution-markers", [])
        if markers and not any(Marker(marker).evaluate(environment) for marker in markers):
            continue
        name = canonicalize_name(package["name"])
        if name in pins:
            raise ValueError(f"{name}: multiple applicable pins in {lock}")
        pins[name] = Pin(package["version"], hashes(package))
    return pins


def airflow_pins(path, environment):
    pins = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        if not line.strip() or line.lstrip().startswith("#"):
            continue
        requirement, *digests = line.split(" --hash=sha256:")
        requirement = Requirement(requirement)
        specs = list(requirement.specifier)
        if (
            len(specs) != 1
            or specs[0].operator != "=="
            or "*" in specs[0].version
            or requirement.extras
            or not digests
            or not all(re.fullmatch(r"[a-f0-9]{64}", digest) for digest in digests)
        ):
            raise ValueError(f"{path}: invalid version or SHA-256 pin for {requirement.name}")
        if requirement.marker and not requirement.marker.evaluate(environment):
            continue
        name = canonicalize_name(requirement.name)
        if name in pins:
            raise ValueError(f"{path}: multiple applicable pins for {name}")
        pins[name] = Pin(specs[0].version, set(digests))
    return pins


def check_resolution(packages, sdk, airflow, *, refresh=False):
    """Check selected packages and return the Airflow-owned pins."""
    owned = {}
    for package in packages:
        name = canonicalize_name(package["name"])
        version = package["version"]
        actual = hashes(package)
        approved = sdk.get(name) if refresh else sdk.get(name, airflow.get(name))
        if approved is None and not refresh:
            raise ValueError(f"{name}: missing pin. Review the output of make refresh_apis_pins.")
        if approved and version != approved.version:
            raise ValueError(f"{name}: pinned to {approved.version}, resolved {version}")
        if not actual or "" in actual or (approved and actual - approved.hashes):
            raise ValueError(f"{name}=={version}: unapproved archive hash")
        if name not in sdk:
            owned[name] = Pin(version, actual)
    return owned


def requirement_line(name, pin, marker=""):
    checksums = " ".join(f"--hash=sha256:{digest}" for digest in sorted(pin.hashes))
    return f"{name}=={pin.version}{marker} {checksums}\n"


def build_constraints(path, environment):
    backend = sdk_pins(environment).get("setuptools")
    if not backend or not backend.hashes or "" in backend.hashes:
        raise ValueError(f"{SDK / 'uv.lock'}: missing hashed setuptools build pin")
    path.write_text(requirement_line("setuptools", backend), encoding="utf-8")
    return path


def build_wheels(uv, directory, python, constraints):
    wheels = []
    for project, name in ((SDK, SDK_NAME), (APIS, APIS_NAME)):
        subprocess.run(
            [
                uv,
                "build",
                "--no-cache",
                "--python",
                python,
                "--build-constraints",
                constraints,
                *HASHED_BUILDS,
                "--out-dir",
                directory,
                project,
            ],
            check=True,
        )
        matches = list(directory.glob(f"{name.replace('-', '_')}-*.whl"))
        if len(matches) != 1:
            raise ValueError(f"Expected exactly one {name} wheel in {directory}, found {len(matches)}")
        wheels.append(matches[0])
    return wheels


def resolve(uv, directory, artifacts, config, environment, sdk_build, *, python_options, refresh=False, test=False):
    sdk = sdk_pins(environment)
    airflow = {} if refresh else airflow_pins(PINS, environment)
    constraints = directory / "versions.txt"
    constraints.write_text(
        "".join(f"{name}=={pin.version}\n" for name, pin in sorted((airflow | sdk).items())),
        encoding="utf-8",
    )
    inputs = directory / "runtime.in"
    sdk_requirement = SDK_NAME if test else f"{SDK_NAME}[all]"
    requirements = [
        f"{sdk_requirement} @ {artifacts[0].as_uri()}",
        f"{APIS_NAME} @ {artifacts[1].as_uri()}",
        *config["dependency-groups"]["bootstrap"],
    ]
    if test or refresh:
        requirements.extend(read_toml(APIS / "pyproject.toml")["dependency-groups"]["test"])
    inputs.write_text("\n".join(requirements) + "\n", encoding="utf-8")
    exclusions = directory / "exclusions.txt"
    exclusions.write_text("\n".join(config["tool"]["uv"].get("exclude-dependencies", [])), encoding="utf-8")
    lock = directory / "pylock.toml"
    lock.unlink(missing_ok=True)
    subprocess.run(
        [
            uv,
            "pip",
            "compile",
            inputs,
            "--no-config",
            *python_options,
            "--constraints",
            constraints,
            "--excludes",
            exclusions,
            "--build-constraints",
            sdk_build,
            *HASHED_BUILDS,
            "--generate-hashes",
            "--format",
            "pylock.toml",
            "--no-emit-package",
            SDK_NAME,
            "--no-emit-package",
            APIS_NAME,
            "--quiet",
            "--output-file",
            lock,
        ],
        check=True,
    )
    packages = read_toml(lock)["packages"]
    owned = check_resolution(packages, sdk, airflow, refresh=refresh)
    sys.stderr.write(
        f"{environment['python_full_version']} {environment['sys_platform']}/{environment['platform_machine']}: "
        f"{len(packages) + len(artifacts)} packages, {len(owned)} Airflow-owned\n"
    )
    return lock, owned


def python_environment(python):
    return json.loads(
        subprocess.check_output(
            [
                python,
                "-I",
                "-c",
                "import json, platform, sys; print(json.dumps([platform.python_version(), "
                "platform.machine(), platform.system(), sys.platform, sys.implementation.name]))",
            ],
            text=True,
        )
    )


def markers(version, machine, system, platform, implementation="cpython"):
    return {
        "python_full_version": version,
        "python_version": ".".join(version.split(".")[:2]),
        "platform_machine": machine,
        "platform_system": system,
        "sys_platform": platform,
        "implementation_name": implementation,
        "platform_python_implementation": "CPython",
        "implementation_version": version,
        "os_name": "posix",
    }


def resolve_matrix(uv, directory, artifacts, config, sdk_build, *, refresh):
    pins = defaultdict(dict)
    targets = set()
    for version in config["tool"]["openmetadata"]["python-environments"]["supported-python"]:
        for target, (platform, system, machine) in PLATFORMS.items():
            environment = markers(f"{version}.0", machine, system, platform)
            scope = (version, platform, machine)
            targets.add(scope)
            _, owned = resolve(
                uv,
                directory,
                artifacts,
                config,
                environment,
                sdk_build,
                python_options=("--python-version", version, "--python-platform", target),
                refresh=refresh,
            )
            for name, pin in owned.items():
                pins[name, pin.version][scope] = pin.hashes
    return render_pins(pins, targets)


def render_pins(pins, targets):
    lines = ["# Airflow-owned runtime pins. Refresh with make refresh_apis_pins and review the diff.\n"]
    for (name, version), selections in sorted(pins.items()):
        scope = []
        for python in sorted({target[0] for target in selections}):
            target_platforms = {target for target in targets if target[0] == python}
            selected = selections.keys() & target_platforms
            marker = f"python_version == '{python}'"
            if selected == target_platforms:
                scope.append(marker)
            else:
                scope.extend(
                    f"({marker} and sys_platform == '{platform}' and platform_machine == '{machine}')"
                    for _, platform, machine in sorted(selected)
                )
        marker = "" if selections.keys() == targets else "; " + " or ".join(scope)
        lines.append(requirement_line(name, Pin(version, set().union(*selections.values())), marker))
    return "".join(lines)


def replace_pins(path, content):
    with tempfile.NamedTemporaryFile(mode="w", encoding="utf-8", dir=path.parent, delete=False) as stream:
        candidate = Path(stream.name)
    try:
        candidate.write_text(content, encoding="utf-8")
        candidate.chmod(0o644)
        candidate.replace(path)
    finally:
        candidate.unlink(missing_ok=True)


def distribution_identity(path):
    if path.suffix == ".whl":
        name, version, _, _ = parse_wheel_filename(path.name)
        return name, version
    return parse_sdist_filename(path.name)


def install(uv, python, destination, lock, constraints, artifacts):
    with lock.open("a", encoding="utf-8") as stream:
        # Record local distributions by name and version for pip freeze.
        for artifact in artifacts:
            name, version = distribution_identity(artifact)
            digest = hashlib.sha256(artifact.read_bytes()).hexdigest()
            source = f'{{ path = {json.dumps(str(artifact))}, hashes = {{ sha256 = "{digest}" }} }}'
            entry = f"wheels = [{source}]" if artifact.suffix == ".whl" else f"sdist = {source}"
            stream.write(f'\n[[packages]]\nname = "{name}"\nversion = "{version}"\n{entry}\n')
    if not destination.exists():
        subprocess.run([uv, "venv", "--python", python, destination], check=True)
    subprocess.run(
        [
            uv,
            "pip",
            "install",
            "--no-config",
            "--no-cache",
            "--python",
            destination / "bin/python",
            "--no-deps",
            "--reinstall",
            "--require-hashes",
            "--build-constraints",
            constraints,
            *HASHED_BUILDS,
            "--requirements",
            lock,
        ],
        check=True,
    )


def smoke(uv, directory, destination):
    python = destination / "bin/python"
    subprocess.run([uv, "pip", "check", "--python", python], cwd=directory, check=True)
    subprocess.run([destination / "bin/metadata", "--help"], cwd=directory, check=True)
    subprocess.run(
        [
            python,
            "-I",
            "-c",
            "from importlib.metadata import version\n"
            "from importlib.resources import files\n"
            "from airflow.plugins_manager import get_plugin_info\n"
            "from metadata.generated.schema.entity.services.ingestionPipelines.ingestionPipeline import IngestionPipeline\n"
            "from openmetadata_managed_apis.plugin import RestApiPlugin\n"
            "from presidio_analyzer import AnalyzerEngine\n"
            "assert version('openmetadata-ingestion') == version('openmetadata-managed-apis'), "
            "'SDK and managed API versions differ'\n"
            "resources = files('openmetadata_managed_apis')\n"
            "assert resources.joinpath('resources/dag_runner.j2').is_file(), 'Missing dag_runner.j2'\n"
            "assert resources.joinpath('views/templates/rest_api/index.html').is_file(), 'Missing REST API index.html'\n"
            "assert any(p['name'] == RestApiPlugin.name and p['flask_blueprints'] for p in get_plugin_info())\n"
            "print(IngestionPipeline.__name__, RestApiPlugin.name)\n",
        ],
        env={**os.environ, "AIRFLOW_HOME": str(directory / "airflow")},
        cwd=directory,
        check=True,
    )


def install_destination():
    destination = (
        Path(
            os.environ.get("OM_PYTHON_ENVIRONMENT")
            or os.environ.get("VIRTUAL_ENV")
            or ROOT / (os.environ.get("OM_VENV_DIR") or "env")
        )
        .expanduser()
        .resolve()
    )
    if destination.exists() and not (destination / "pyvenv.cfg").is_file():
        raise ValueError(f"{destination}: expected a Python virtual environment")
    return destination


def stage_artifacts(directory, sdk, apis):
    if sdk.suffix != ".whl":
        raise ValueError(f"Expected an {SDK_NAME} wheel: {sdk}")
    artifacts_dir = directory / "artifacts"
    artifacts_dir.mkdir()
    artifacts = []
    for name, source in ((SDK_NAME, sdk), (APIS_NAME, apis)):
        if distribution_identity(source)[0] != name:
            raise ValueError(f"Expected a {name} distribution: {source}")
        artifact = artifacts_dir / source.name
        shutil.copyfile(source, artifact)
        sys.stderr.write(f"{artifact.name} sha256:{hashlib.sha256(artifact.read_bytes()).hexdigest()}\n")
        artifacts.append(artifact)
    return artifacts


def main():
    from python_tools import ensure_uv

    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--python", default=sys.executable)
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("install")
    test = commands.add_parser("test")
    test.add_argument("args", nargs=argparse.REMAINDER)
    refresh = commands.add_parser("refresh")
    refresh.add_argument("--output", type=Path, default=PINS)
    validate = commands.add_parser("validate")
    validate.add_argument("--sdk-wheel", type=Path, required=True)
    validate.add_argument("--apis-artifact", "--apis-wheel", type=Path, required=True)
    validate.add_argument("--matrix", action="store_true", help="Resolve all supported targets")
    args = parser.parse_args()
    try:
        uv = ensure_uv()
        config = read_toml(SDK / "pyproject.toml")
        with tempfile.TemporaryDirectory(prefix="om-airflow-") as temporary:
            directory = Path(temporary)
            destination = directory / "env"
            python = args.python
            if args.command == "install":
                destination = install_destination()
                if destination.exists():
                    python = str(destination / "bin/python")
            environment = markers(*python_environment(python))
            sdk_build = build_constraints(directory / "sdk-build.txt", environment)
            if args.command == "validate":
                artifacts = stage_artifacts(directory, args.sdk_wheel, args.apis_artifact)
            else:
                artifacts = build_wheels(uv, directory, python, sdk_build)

            if args.command == "refresh" or getattr(args, "matrix", False):
                content = resolve_matrix(uv, directory, artifacts, config, sdk_build, refresh=args.command == "refresh")
                if args.command == "refresh":
                    replace_pins(args.output, content)
            else:
                lock, _ = resolve(
                    uv,
                    directory,
                    artifacts,
                    config,
                    environment,
                    sdk_build,
                    python_options=("--python", python),
                    test=args.command == "test",
                )
                install(uv, python, destination, lock, sdk_build, artifacts)
                if args.command == "validate":
                    smoke(uv, directory, destination)
                elif args.command == "test":
                    test_args = args.args[1:] if args.args[:1] == ["--"] else args.args
                    subprocess.run(
                        [destination / "bin/nox", "-s", "tests", "--", *test_args],
                        cwd=APIS,
                        env={
                            **os.environ,
                            "VIRTUAL_ENV": str(destination),
                            "PATH": str(destination / "bin") + os.pathsep + os.environ["PATH"],
                        },
                        check=True,
                    )
    except (OSError, RuntimeError, ValueError, subprocess.CalledProcessError) as error:
        parser.exit(1, f"{error}\n")


if __name__ == "__main__":
    main()
