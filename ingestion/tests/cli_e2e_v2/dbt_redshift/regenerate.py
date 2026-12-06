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
"""Regenerate the committed artifact templates by running dbt once against an owned schema.

Run from the repository root with the suite's E2E_REDSHIFT_* variables set and a dbt
that has the Redshift adapter, installed apart from the ingestion environment:

    python -m ingestion.tests.cli_e2e_v2.dbt_redshift.regenerate --dbt /path/to/dbt

dbt builds the project in a fresh e2e_rs_<uuid> schema, which is dropped afterwards.
The orders.status test fails on purpose, so `dbt build` exits 1 and that is expected.
"""

from __future__ import annotations

import argparse
import json
import os
import shutil
import subprocess
import tempfile
from pathlib import Path

import yaml

from ..features.dbt.artifacts import (
    CATALOG,
    CATALOG_OWNER,
    MANIFEST,
    MODEL_OWNER,
    RUN_RESULTS,
    SCHEMA,
    leftover_values,
    templatize,
)
from ..redshift.source import HOST_PORT_ENV, PASSWORD_ENV, USERNAME_ENV, fresh_redshift_source, redshift_cluster
from ..server import Env
from .baseline import RAW_TABLES, build_dbt_baseline
from .connector import PROJECT, TEMPLATES

_PROFILE = "e2e_redshift"
# `dbt build` exits 1 for the test that fails on purpose and 2 for anything else.
_BUILD_EXITS = (0, 1)


def _profile(database: str, schema: str) -> dict:
    return {
        _PROFILE: {
            "target": "e2e",
            "outputs": {
                "e2e": {
                    "type": "redshift",
                    "host": "{{ env_var('DBT_E2E_HOST') }}",
                    "port": "{{ env_var('DBT_E2E_PORT') | as_number }}",
                    "user": f"{{{{ env_var('{USERNAME_ENV}') }}}}",
                    "password": f"{{{{ env_var('{PASSWORD_ENV}') }}}}",
                    "dbname": database,
                    "schema": schema,
                    "threads": 1,
                    "sslmode": "require",
                }
            },
        }
    }


def _dbt(dbt: str, command: list[str], work: Path, environment: dict[str, str]) -> int:
    arguments = [dbt, *command, "--project-dir", str(PROJECT), "--profiles-dir", str(work)]
    arguments += ["--target-path", str(work / "target"), "--log-path", str(work / "logs")]
    return subprocess.run(arguments, env=environment, check=False).returncode


def regenerate(dbt: str) -> None:
    host, _, port = Env(HOST_PORT_ENV).get().rpartition(":")
    user = Env(USERNAME_ENV).get()
    environment = {**os.environ, "DBT_E2E_HOST": host, "DBT_E2E_PORT": port, "DBT_SEND_ANONYMOUS_USAGE_STATS": "false"}
    with (
        redshift_cluster() as instance,
        fresh_redshift_source(instance, build_baseline=build_dbt_baseline, created_tables=RAW_TABLES) as source,
        tempfile.TemporaryDirectory() as directory,
    ):
        work = Path(directory)
        (work / "profiles.yml").write_text(yaml.safe_dump(_profile(source.database, source.schema)), encoding="utf-8")
        if (code := _dbt(dbt, ["build"], work, environment)) not in _BUILD_EXITS:
            raise RuntimeError(f"dbt build exited {code}")
        # docs generate writes its own run_results.json; the tests' results are build's.
        shutil.copy(work / "target" / RUN_RESULTS, work / "build_run_results.json")
        if code := _dbt(dbt, ["docs", "generate"], work, environment):
            raise RuntimeError(f"dbt docs generate exited {code}")
        produced = {
            MANIFEST: work / "target" / MANIFEST,
            CATALOG: work / "target" / CATALOG,
            RUN_RESULTS: work / "build_run_results.json",
        }
        forbidden = (source.schema, host, str(PROJECT.parent), directory, str(Path.home()))
        TEMPLATES.mkdir(exist_ok=True)
        for name, path in produced.items():
            artifact = templatize(
                name,
                json.loads(path.read_text(encoding="utf-8")),
                database=source.database,
                # compiled_path is absolute under the temporary target directory.
                names={source.schema: SCHEMA, f"{work}/": ""},
            )
            # The catalog reports the database user as every relation's owner; the tests own that name.
            if name == CATALOG:
                for node in [*artifact["nodes"].values(), *artifact["sources"].values()]:
                    node["metadata"]["owner"] = CATALOG_OWNER
            if leftovers := sorted(set(leftover_values(artifact, forbidden, exact=(user,)))):
                shown = "\n".join(text[:160] for text in leftovers[:5])
                raise RuntimeError(f"{name} still holds run-specific values in {len(leftovers)} strings:\n{shown}")
            (TEMPLATES / name).write_text(json.dumps(artifact, indent=1) + "\n", encoding="utf-8")
    if MODEL_OWNER not in (TEMPLATES / MANIFEST).read_text(encoding="utf-8"):
        raise RuntimeError(f"the project must name {MODEL_OWNER} as a model owner")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--dbt", default="dbt", help="dbt executable with the Redshift adapter")
    regenerate(parser.parse_args().dbt)


if __name__ == "__main__":
    main()
