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

"""Check the Airflow API lock and summarize a candidate refresh."""

import argparse
import html
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import tomllib
from pathlib import Path

PROJECT = "openmetadata-airflow-apis"
LOCK = "uv.lock"
MAX_CHANGES = 30
MAX_LINE_LENGTH = 300
REFRESH = '"$(python3 scripts/python_tools.py uv-path)" lock --project openmetadata-airflow-apis'


def requirement(entry):
    extras = entry.get("extras", [])
    details = f"[{','.join(extras)}]" if extras else ""
    details += entry.get("specifier", "")
    if "marker" in entry:
        details += f" ; {entry['marker']}"
    return entry["name"] + details


def metadata_entries(lock):
    entries = set()
    for package in lock.get("package", []):
        prefix = package["name"]
        metadata = package.get("metadata", {})
        entries.update(
            f"{prefix} extra {extra}" for extra in metadata.get("provides-extras", [])
        )
        entries.update(
            f"{prefix} requirement {requirement(row)}"
            for row in metadata.get("requires-dist", [])
        )
        for group, rows in metadata.get("requires-dev", {}).items():
            entries.update(
                f"{prefix} group {group} requirement {requirement(row)}" for row in rows
            )
    return entries


def package_entries(lock):
    return {
        (
            package["name"],
            package.get("version", "(local)"),
            tuple(package.get("resolution-markers", [])),
        ): package
        for package in lock.get("package", [])
    }


def describe_changes(before, after):
    old_meta, new_meta = metadata_entries(before), metadata_entries(after)
    changes = [f"Add {entry}" for entry in sorted(new_meta - old_meta)]
    changes.extend(f"Remove {entry}" for entry in sorted(old_meta - new_meta))

    old_packages, new_packages = package_entries(before), package_entries(after)
    for verb, entries in (
        ("Select", new_packages.keys() - old_packages.keys()),
        ("Drop", old_packages.keys() - new_packages.keys()),
    ):
        for name, version, markers in sorted(entries):
            scope = " ; " + " or ".join(markers) if markers else ""
            changes.append(f"{verb} {name}=={version}{scope}")

    for key in sorted(old_packages.keys() & new_packages.keys()):
        old_row, new_row = old_packages[key], new_packages[key]
        fields = sorted(
            field
            for field in old_row.keys() | new_row.keys()
            if field != "metadata" and old_row.get(field) != new_row.get(field)
        )
        if fields:
            name, version, _ = key
            changes.append(f"Update {name}=={version} fields: {', '.join(fields)}")

    for field in sorted((before.keys() | after.keys()) - {"package"}):
        if before.get(field) != after.get(field):
            changes.append(f"Update lock field {field}")
    return changes


def check(root, uv):
    project = root / PROJECT
    lock = project / LOCK
    command = [uv, "lock", "--python", sys.executable]
    if (
        subprocess.run(
            [*command, "--check", "--project", project], check=False
        ).returncode
        == 0
    ):
        return "current", []

    with tempfile.TemporaryDirectory() as directory:
        scratch = Path(directory)
        ignore = shutil.ignore_patterns(
            ".git", ".venv", ".nox", "__pycache__", "build", "dist", "*.egg-info"
        )
        for name in (PROJECT, "ingestion"):
            shutil.copytree(root / name, scratch / name, ignore=ignore)
        refreshed = scratch / PROJECT / LOCK
        result = subprocess.run([*command, "--project", refreshed.parent], check=False)
        if result.returncode or not refreshed.is_file():
            return "error", []

        before_text = lock.read_text(encoding="utf-8") if lock.is_file() else ""
        after_text = refreshed.read_text(encoding="utf-8")
        if before_text == after_text:
            return "error", []
        if not lock.is_file():
            return "stale", [f"Create {PROJECT}/{LOCK}"]
        try:
            changes = describe_changes(
                tomllib.loads(before_text), tomllib.loads(after_text)
            )
        except tomllib.TOMLDecodeError:
            changes = [f"Replace invalid TOML in {PROJECT}/{LOCK}"]
        return "stale", changes or [
            "Refresh the dependency metadata recorded in the lock"
        ]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path.cwd())
    parser.add_argument("--uv", default=os.environ.get("OM_UV_EXECUTABLE") or "uv")
    parser.add_argument("--report", type=Path, required=True)
    args = parser.parse_args()
    status, changes = check(args.root.resolve(), args.uv)
    # Keep package names and requirements in the report, with URLs and source values in uv's log.
    lines = [
        re.sub(r"[^ -~]", " ", line)[:MAX_LINE_LENGTH] for line in changes[:MAX_CHANGES]
    ]
    report = {"status": status, "changes": lines, "omitted": len(changes) - len(lines)}
    args.report.write_text(json.dumps(report), encoding="utf-8")

    summary = {
        "current": "The Airflow API dependency lock is current.",
        "error": "Airflow API lock validation failed. See the uv diagnostic in the job log.",
        "stale": "The Airflow API dependency lock is stale.",
    }[status]
    if status == "stale":
        details = html.escape("\n".join(lines)).replace("@", "&#64;")
        summary += f"\n\n<pre>{details}</pre>\n\n"
        if report["omitted"]:
            summary += f"{report['omitted']} additional changes. Refresh locally to see the full diff.\n\n"
        summary += f"Refresh and commit `{PROJECT}/{LOCK}`.\n\n```bash\n{REFRESH}\n```"
    print(summary)
    if summary_path := os.environ.get("GITHUB_STEP_SUMMARY"):
        with Path(summary_path).open("a", encoding="utf-8") as output:
            output.write(summary + "\n")
    return int(status != "current")


if __name__ == "__main__":
    sys.exit(main())
