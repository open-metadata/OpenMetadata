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
"""Offline checks of the committed dbt templates, their rendering and the dbt invocation."""

import json

import pytest
from collate_dbt_artifacts_parser.parser import parse_catalog, parse_manifest, parse_run_results

from metadata.generated.schema.metadataIngestion.dbtconfig.dbtLocalConfig import DbtLocalConfig
from metadata.ingestion.source.database.dbt.dbt_config import get_dbt_details

from ..dbt_redshift.baseline import RAW_TABLES
from ..dbt_redshift.connector import TEMPLATES
from ..dbt_redshift.expected import raw_sql
from ..features.dbt.artifacts import (
    ARTIFACTS,
    CATALOG_OWNER,
    DATABASE,
    GENERATED_AT,
    MODEL_OWNER,
    SCHEMA,
    leftover_values,
    model_relations,
    render_artifacts,
    templatize,
)
from ..features.dbt.config import dbt_invocation
from ..server import ServerConfig

_VALUES = {
    DATABASE: "dev",
    SCHEMA: "e2e_rs_0123456789abcdef0123456789abcdef",
    MODEL_OWNER: "e2e_dbt_model",
    CATALOG_OWNER: "e2e_dbt_catalog",
    GENERATED_AT: "2026-12-02T10:00:00.000000Z",
}


def _kind(value) -> str:
    """The parser types enums for some schema versions and leaves plain strings in others."""
    return getattr(value, "value", value)


@pytest.fixture
def artifacts(tmp_path):
    return render_artifacts(TEMPLATES, tmp_path, _VALUES)


def test_templates_render_to_artifacts_the_product_reads(artifacts):
    files = next(get_dbt_details(DbtLocalConfig(**artifacts.local_config())))
    manifest = parse_manifest(files.dbt_manifest)
    parse_catalog(files.dbt_catalog)
    (results,) = [parse_run_results(results) for results in files.dbt_run_results]
    models = {node.name: node for node in manifest.nodes.values() if _kind(node.resource_type) == "model"}
    assert {name: (node.database, node.schema_) for name, node in models.items()} == dict.fromkeys(
        ("stg_customers", "stg_orders", "customers", "orders"), ("dev", _VALUES[SCHEMA])
    )
    assert models["customers"].meta == {"openmetadata": {"owner": "e2e_dbt_model"}}
    assert {_kind(result.status) for result in results.results} == {"success", "pass", "fail"}


def test_templates_hold_only_placeholders_for_run_specific_values():
    for name in ARTIFACTS:
        text = (TEMPLATES / name).read_text(encoding="utf-8")
        assert "e2e_rs_" not in text, name
        assert "/Users/" not in text and "/home/" not in text and "/var/folders/" not in text, name
        assert '"dev"' not in text, name


def test_rendering_refuses_a_missing_or_unsafe_value(tmp_path):
    with pytest.raises(ValueError, match="no value for"):
        render_artifacts(TEMPLATES, tmp_path, {key: value for key, value in _VALUES.items() if key != MODEL_OWNER})
    with pytest.raises(ValueError, match="plain identifiers"):
        render_artifacts(TEMPLATES, tmp_path, {**_VALUES, SCHEMA: 'x"; DROP TABLE y; --'})


def test_model_relations_are_created_parents_first_from_compiled_sql(artifacts):
    relations = model_relations(artifacts.manifest)
    names = [relation.name for relation in relations]
    assert sorted(names) == ["customers", "orders", "stg_customers", "stg_orders"]
    assert names.index("stg_customers") < names.index("customers")
    assert names.index("stg_orders") < min(names.index("customers"), names.index("orders"))
    statements = {relation.name: relation.create_statement() for relation in relations}
    qualified = f'"dev"."{_VALUES[SCHEMA]}"'
    assert statements["stg_customers"].startswith(f'CREATE VIEW {qualified}."stg_customers" AS select')
    assert statements["customers"].startswith(f'CREATE TABLE {qualified}."customers" AS with customers as')
    assert f'{qualified}."{RAW_TABLES[0]}"' in statements["stg_customers"]
    assert "{{" not in "".join(statements.values())


def test_manifest_raw_code_is_the_committed_project():
    """A project edit without regenerating the templates leaves them stale."""
    manifest = parse_manifest(json.loads((TEMPLATES / "manifest.json").read_text(encoding="utf-8")))
    for node in manifest.nodes.values():
        if _kind(node.resource_type) == "model":
            assert node.raw_code.strip() == raw_sql(node.name), node.name


def test_templatize_replaces_owned_names_and_drops_machine_details():
    artifact = {
        "metadata": {"generated_at": "2026-01-01T00:00:00Z", "env": {"HOME": "/home/x"}, "user_id": "u"},
        "nodes": {"n": {"database": "dev", "schema": "e2e_rs_x", "relation_name": '"dev"."e2e_rs_x"."t"'}},
        "macros": {"m": {"root_path": "/home/x"}},
        "docs": {},
        "disabled": {},
    }
    template = templatize("manifest.json", artifact, database="dev", names={"e2e_rs_x": SCHEMA})
    assert template["metadata"] == {
        "generated_at": GENERATED_AT,
        "invocation_id": template["metadata"]["invocation_id"],
    }
    assert template["nodes"]["n"] == {
        "database": DATABASE,
        "schema": SCHEMA,
        "relation_name": f'"{DATABASE}"."{SCHEMA}"."t"',
    }
    assert template["macros"] == {}
    assert not list(leftover_values(template, ("e2e_rs_x", "/home/x"), exact=("dev",)))


def test_dbt_invocation_reads_local_files_under_the_ingested_service(artifacts, monkeypatch):
    monkeypatch.setenv("OM_SERVER_URL", "http://127.0.0.1:1/api")
    monkeypatch.setenv("OM_JWT_TOKEN", "synthetic-token")
    invocation = dbt_invocation(
        service_name="e2e_service",
        config_source=artifacts.local_config(),
        server=ServerConfig("http://127.0.0.1:1/api", "synthetic-token", "env"),
        options={"dbtUpdateDescriptions": True},
    )
    source = invocation.config["source"]
    assert invocation.subcommand == "ingest"
    assert (source["type"], source["serviceName"]) == ("dbt", "e2e_service")
    assert "serviceConnection" not in source
    config = source["sourceConfig"]["config"]
    assert config["dbtConfigSource"] == artifacts.local_config()
    assert config["dbtUpdateDescriptions"] is True
    with pytest.raises(ValueError, match="dbtConfigSource"):
        dbt_invocation(
            service_name="e2e_service",
            config_source=artifacts.local_config(),
            server=ServerConfig("http://127.0.0.1:1/api", "synthetic-token", "env"),
            options={"dbtConfigSource": {}},
        )
