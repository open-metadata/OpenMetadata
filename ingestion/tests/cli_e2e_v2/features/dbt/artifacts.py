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
"""Committed dbt artifact templates, rendered for one test's owned source.

A suite commits a small dbt project and the manifest, catalog and run results that one
real dbt run produced from it, with its owned names replaced by placeholders. Each test
renders them for its own schema, database and owners, and creates the model relations
from the rendered compiled SQL, so the warehouse holds exactly what the artifacts describe
without dbt installed at test time.
"""

from __future__ import annotations

import json
import re
from dataclasses import dataclass
from graphlib import TopologicalSorter
from typing import TYPE_CHECKING, Any

if TYPE_CHECKING:
    from collections.abc import Iterator, Mapping
    from pathlib import Path

MANIFEST = "manifest.json"
CATALOG = "catalog.json"
RUN_RESULTS = "run_results.json"
ARTIFACTS = (MANIFEST, CATALOG, RUN_RESULTS)

# Placeholders a template may hold. Each test supplies a value for every one it uses.
DATABASE = "__E2E_DATABASE__"
SCHEMA = "__E2E_SCHEMA__"
MODEL_OWNER = "__E2E_MODEL_OWNER__"
CATALOG_OWNER = "__E2E_CATALOG_OWNER__"
GENERATED_AT = "__E2E_GENERATED_AT__"
PLACEHOLDERS = (DATABASE, SCHEMA, MODEL_OWNER, CATALOG_OWNER, GENERATED_AT)
_PLACEHOLDER = re.compile(r"__E2E_[A-Z_]+__")
# Values land inside JSON strings and SQL identifiers unescaped, so they stay plain.
_PLAIN_VALUE = re.compile(r"^[A-Za-z0-9_.:+-]+$")

# Fields that describe the machine dbt ran on rather than the project: absolute paths,
# the invoking user and environment. Macros and docs blocks are dbt's own package
# contents; nothing the ingestion reads depends on them.
_DROPPED = {
    MANIFEST: {"macros": {}, "docs": {}, "disabled": {}},
    RUN_RESULTS: {"args": {}},
}
_DROPPED_METADATA = ("env", "user_id", "invocation_started_at")
_FIXED_INVOCATION_ID = "00000000-0000-0000-0000-000000000000"
_TIMESTAMP_KEYS = ("generated_at", "run_started_at", "started_at", "completed_at")


@dataclass(frozen=True)
class DbtArtifacts:
    manifest: Path
    catalog: Path
    run_results: Path

    def local_config(self) -> dict[str, str]:
        """The dbtConfigSource that reads these files from disk."""
        return {
            "dbtConfigType": "local",
            "dbtManifestFilePath": str(self.manifest),
            "dbtCatalogFilePath": str(self.catalog),
            "dbtRunResultsFilePath": str(self.run_results),
        }


def render_artifacts(templates: Path, out_dir: Path, values: Mapping[str, str]) -> DbtArtifacts:
    """Substitute every placeholder and refuse a template that would keep one."""
    if unknown := set(values) - set(PLACEHOLDERS):
        raise ValueError(f"unknown placeholders: {sorted(unknown)}")
    if bad := sorted(key for key, value in values.items() if not _PLAIN_VALUE.match(value)):
        raise ValueError(f"placeholder values must be plain identifiers or timestamps: {bad}")
    out_dir.mkdir(parents=True, exist_ok=True)
    for name in ARTIFACTS:
        text = (templates / name).read_text(encoding="utf-8")
        for placeholder, value in values.items():
            text = text.replace(placeholder, value)
        if left := sorted(set(_PLACEHOLDER.findall(text))):
            raise ValueError(f"{name}: no value for {left}")
        json.loads(text)
        (out_dir / name).write_text(text, encoding="utf-8")
    return DbtArtifacts(out_dir / MANIFEST, out_dir / CATALOG, out_dir / RUN_RESULTS)


@dataclass(frozen=True)
class ModelRelation:
    unique_id: str
    name: str
    materialized: str
    relation_name: str
    compiled_code: str

    def create_statement(self) -> str:
        """Create the relation the way dbt materialized it, from the same compiled SQL."""
        kind = {"view": "VIEW", "table": "TABLE"}.get(self.materialized)
        if kind is None:
            raise ValueError(f"{self.unique_id}: unsupported materialization {self.materialized!r}")
        return f"CREATE {kind} {self.relation_name} AS {self.compiled_code}"


def model_relations(manifest_path: Path) -> list[ModelRelation]:
    """Every model in a rendered manifest, parents before children."""
    nodes = json.loads(manifest_path.read_text(encoding="utf-8"))["nodes"]
    models = {key: node for key, node in nodes.items() if node["resource_type"] == "model"}
    graph = TopologicalSorter(
        {key: [parent for parent in node["depends_on"]["nodes"] if parent in models] for key, node in models.items()}
    )
    return [
        ModelRelation(
            unique_id=key,
            name=models[key]["name"],
            materialized=models[key]["config"]["materialized"],
            relation_name=models[key]["relation_name"],
            compiled_code=models[key]["compiled_code"],
        )
        for key in graph.static_order()
    ]


def templatize(name: str, artifact: dict[str, Any], *, database: str, names: Mapping[str, str]) -> dict[str, Any]:
    """Turn one artifact of a real dbt run into a committed template.

    `names` maps each owned name that is unique to the run (schema, owners) to its
    placeholder and is replaced wherever it appears. The database name is ordinary text,
    so it is replaced only as a `database` field and as a quoted relation prefix. Every
    timestamp becomes the generated-at placeholder so a rendered run is current.
    """
    artifact = {**artifact, **_DROPPED.get(name, {})}
    metadata = {key: value for key, value in artifact["metadata"].items() if key not in _DROPPED_METADATA}
    artifact["metadata"] = {**metadata, "invocation_id": _FIXED_INVOCATION_ID}
    return _replace(artifact, {**names, f'"{database}".': f'"{DATABASE}".'}, database)


def _replace(value: Any, replacements: Mapping[str, str], database: str, key: str | None = None) -> Any:
    if isinstance(value, dict):
        return {_replace(k, replacements, database): _replace(v, replacements, database, k) for k, v in value.items()}
    if isinstance(value, list):
        return [_replace(item, replacements, database) for item in value]
    if not isinstance(value, str):
        return value
    if key in _TIMESTAMP_KEYS:
        return GENERATED_AT
    if key == "database" and value == database:
        return DATABASE
    for original, placeholder in replacements.items():
        value = value.replace(original, placeholder)
    return value


def leftover_values(artifact: Any, forbidden: tuple[str, ...], *, exact: tuple[str, ...] = ()) -> Iterator[str]:
    """Strings in a template that contain a run-specific value, or values that equal one.

    `exact` names values unsafe only whole, such as a database user that is also an
    ordinary word: the manifest keeps the `openmetadata` meta key, for one.
    """
    if isinstance(artifact, dict):
        for key, value in artifact.items():
            yield from leftover_values(key, forbidden)
            yield from leftover_values(value, forbidden, exact=exact)
    elif isinstance(artifact, list):
        for item in artifact:
            yield from leftover_values(item, forbidden, exact=exact)
    elif isinstance(artifact, str) and (artifact in exact or any(word in artifact for word in forbidden)):
        yield artifact
