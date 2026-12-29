#  Copyright 2025 OpenMetadata
#  Licensed under the Collate Community License, Version 1.0 (the "License");
#  you may not use this file except in compliance with the License.
#  You may obtain a copy of the License at
#  https://github.com/open-metadata/OpenMetadata/blob/main/ingestion/LICENSE
#  Unless required by applicable law or agreed to in writing, software
#  distributed under the License is distributed on an "AS IS" BASIS,
#  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
#  See the License for the specific language governing permissions and
#  limitations under the License.
"""
dbt lineage. Part A runs in every matrix cell with no server: the committed dbt artifacts must match
the IRIS catalog the cell's login sees. Regenerate the artifacts with `make dbt-artifacts` after any change to
the dbt project or to the Analytics fixtures.
"""

import json
import os
from pathlib import Path

import pytest
from sqlalchemy import text
from tests.integration.iris.test_metadata_core import (
    _run,  # shortcut: cross-module test helper, move it if a third file needs it
)

pytestmark = pytest.mark.iris

DATA = Path(__file__).parent / "data" / "dbt"
MODELS = {"patient_balance": "Analytics", "stg_active_patient": "Analytics"}
EDGES = {
    ("patient_balance", "source.iris_fixture.clinic.Patient"),
    ("patient_balance", "source.iris_fixture.billing.Patient"),
    ("stg_active_patient", "source.iris_fixture.clinic.Patient"),
    ("stg_active_patient", "source.iris_fixture.clinic.Encounter"),
}


def _load(name):
    return json.loads((DATA / name).read_text())


@pytest.fixture(scope="module")
def artifacts():
    # pylint: disable=import-outside-toplevel
    from collate_dbt_artifacts_parser.parser import parse_catalog, parse_manifest, parse_run_results

    return (
        parse_manifest(_load("manifest.json")),
        parse_catalog(_load("catalog.json")),
        parse_run_results(_load("run_results.json")),
    )


def _models(manifest):
    return {n.alias: n for n in manifest.nodes.values() if n.unique_id.startswith("model.")}


def _iris_columns(engine, schema, table):
    with engine.connect() as conn:
        rows = conn.execute(
            text(
                "SELECT COLUMN_NAME, ORDINAL_POSITION, DATA_TYPE FROM INFORMATION_SCHEMA.COLUMNS "
                "WHERE TABLE_SCHEMA = :s AND TABLE_NAME = :t ORDER BY ORDINAL_POSITION"
            ),
            {"s": schema, "t": table},
        ).fetchall()
    return [(r[0], r[1], r[2].lower()) for r in rows]


def test_models_and_sources_exist_in_iris(artifacts, iris_engine):
    manifest, _, _ = artifacts
    relations = [(n.database, n.schema_, n.alias) for n in _models(manifest).values()]
    relations += [(n.database, n.schema_, n.identifier) for n in manifest.sources.values()]
    assert len(relations) == 5
    with iris_engine.connect() as conn:
        for database, schema, name in relations:
            assert database == "USER"
            found = conn.execute(
                text("SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA = :s AND TABLE_NAME = :t"),
                {"s": schema, "t": name},
            ).scalar()
            assert found == 1, f"{schema}.{name} is not in INFORMATION_SCHEMA.TABLES for this login"


def test_catalog_columns_match_iris(artifacts, iris_engine):
    """Also the drift check across IRIS tracks: the committed catalog against what this cell reports."""
    manifest, catalog, _ = artifacts
    for name, node in _models(manifest).items():
        expected = [(c.name, c.index, c.type.lower()) for c in catalog.nodes[node.unique_id].columns.values()]
        assert expected == _iris_columns(iris_engine, MODELS[name], name)


def test_catalog_relation_types_match_iris(artifacts, iris_engine):
    """Each model's relation type in the catalog artifact is what IRIS reports for it (a view model is a view)."""
    manifest, catalog, _ = artifacts
    kinds = {"table": "BASE TABLE", "view": "VIEW"}
    with iris_engine.connect() as conn:
        for name, node in _models(manifest).items():
            found = conn.execute(
                text("SELECT TABLE_TYPE FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA = :s AND TABLE_NAME = :t"),
                {"s": MODELS[name], "t": name},
            ).scalar()
            assert kinds[catalog.nodes[node.unique_id].metadata.type.lower()] == found, name


def test_model_dependencies_are_the_four_edges(artifacts):
    manifest, _, _ = artifacts
    edges = {(n.alias, up) for n in _models(manifest).values() for up in n.depends_on.nodes}
    assert edges == EDGES


def test_descriptions_are_present(artifacts):
    manifest, _, _ = artifacts
    for name, node in _models(manifest).items():
        assert node.description, name
        assert node.columns["PatientId"].description
    assert _models(manifest)["patient_balance"].columns["Balance"].description


def test_build_results_pass(artifacts):
    _, _, results = artifacts
    assert results.args["which"] == "build"
    tests = [r for r in results.results if r.unique_id.startswith("test.")]
    assert len(tests) == 3 and all(r.status.value == "pass" for r in tests)


def test_artifacts_are_portable(artifacts):
    manifest, _, _ = artifacts
    for name in ("manifest.json", "catalog.json", "run_results.json"):
        body = (DATA / name).read_text()
        assert "/Users/" not in body and "/home/" not in body, name
    assert manifest.metadata.user_id is None


# --- Part B: the real metadata and dbt ingestion against an OpenMetadata server built from the overlay ---

OM_HOST_PORT, OM_JWT = os.environ.get("OM_HOST_PORT"), os.environ.get("OM_JWT")
needs_server = pytest.mark.skipif(
    not (OM_HOST_PORT and OM_JWT), reason="OM_HOST_PORT and OM_JWT are not set: needs a server built from the overlay"
)
SERVICE = "iris_test_dbt"
NAMESPACE = os.environ.get("IRIS_NAMESPACE", "USER")


def _server_config(source):
    return {
        "source": source,
        "sink": {"type": "metadata-rest", "config": {}},
        "workflowConfig": {
            "openMetadataServerConfig": {
                "hostPort": OM_HOST_PORT,
                "authProvider": "openmetadata",
                "securityConfig": {"jwtToken": OM_JWT},
            }
        },
    }


def _metadata_config(iris, includes):
    return _server_config(
        {
            "type": "iris",
            "serviceName": SERVICE,
            "serviceConnection": {
                "config": {
                    "type": "Iris",
                    "hostPort": iris.hostPort,
                    "username": iris.username,
                    "authType": {"password": iris.authType.password.get_secret_value()},
                    "namespace": iris.namespace,
                }
            },
            "sourceConfig": {"config": {"type": "DatabaseMetadata", "schemaFilterPattern": {"includes": includes}}},
        }
    )


def _dbt_config():
    return _server_config(
        {
            "type": "dbt",
            "serviceName": SERVICE,
            "sourceConfig": {
                "config": {
                    "type": "DBT",
                    "dbtConfigSource": {
                        "dbtConfigType": "local",
                        "dbtCatalogFilePath": str(DATA / "catalog.json"),
                        "dbtManifestFilePath": str(DATA / "manifest.json"),
                        "dbtRunResultsFilePath": str(DATA / "run_results.json"),
                    },
                    "dbtUpdateDescriptions": True,
                }
            },
        }
    )


@pytest.fixture
def om_dbt():
    # pylint: disable=import-outside-toplevel
    from metadata.generated.schema.entity.services.connections.metadata.openMetadataConnection import (
        AuthProvider,
        OpenMetadataConnection,
    )
    from metadata.generated.schema.entity.services.databaseService import DatabaseService
    from metadata.generated.schema.security.client.openMetadataJWTClientConfig import OpenMetadataJWTClientConfig
    from metadata.ingestion.ometa.ometa_api import OpenMetadata

    client = OpenMetadata(
        OpenMetadataConnection(
            hostPort=OM_HOST_PORT,
            authProvider=AuthProvider.openmetadata,
            securityConfig=OpenMetadataJWTClientConfig(jwtToken=OM_JWT),
        )
    )

    def clean():
        service = client.get_by_name(DatabaseService, SERVICE)
        if service:
            client.delete(DatabaseService, service.id.root, recursive=True, hard_delete=True)

    clean()
    yield client
    clean()


def _table(om, name, fields=("columns", "dataModel")):
    from metadata.generated.schema.entity.data.table import Table  # pylint: disable=import-outside-toplevel

    return om.get_by_name(Table, f"{SERVICE}.{NAMESPACE}.{name}", fields=list(fields))


def _upstream(om, table):
    lineage = om.get_lineage_by_id(type(table), str(table.id.root), up_depth=1, down_depth=0)
    names = {n["id"]: n["fullyQualifiedName"] for n in lineage["nodes"]}
    sources = {e["fromEntity"]: e["lineageDetails"]["source"] for e in lineage["upstreamEdges"]}
    return {names[i].split(".", 1)[1]: sources[i] for i in sources}


def _test_cases(om, table):
    from metadata.generated.schema.tests.testCase import TestCase  # pylint: disable=import-outside-toplevel

    link = f"<#E::table::{table.fullyQualifiedName.root}>"
    return list(
        om.list_all_entities(
            TestCase,
            fields=["testCaseResult", "testDefinition", "testSuite"],
            params={"entityLink": link, "includeAllTests": "true"},  # dbt tests are column-level
        )
    )


@needs_server
class TestDbtIngestion:
    def test_dbt_matches_lineage_descriptions_tests(self, om_dbt, iris_service_connection):
        iris = iris_service_connection
        _run(_metadata_config(iris, ["^(Clinic|Billing|Analytics)$"]))
        before = {t: _table(om_dbt, t) for t in ("Analytics.patient_balance", "Analytics.stg_active_patient")}
        assert all(before.values())
        patient_before = _table(om_dbt, "Clinic.Patient").description
        _run(_dbt_config())
        balance, staged = _table(om_dbt, "Analytics.patient_balance"), _table(om_dbt, "Analytics.stg_active_patient")
        up_balance, up_staged = _upstream(om_dbt, balance), _upstream(om_dbt, staged)
        assert set(up_balance) == {f"{NAMESPACE}.Clinic.Patient", f"{NAMESPACE}.Billing.Patient"}
        assert set(up_staged) == {f"{NAMESPACE}.Clinic.Patient", f"{NAMESPACE}.Clinic.Encounter"}
        assert set(up_balance.values()) | set(up_staged.values()) == {"DbtLineage"}
        assert balance.description.root == "Each clinic patient with the billing balance, when there is one."
        assert {c.name.root: c.description.root for c in balance.columns if c.description}["Balance"]
        assert str(balance.dataModel.modelType.value) == "DBT"
        assert _table(om_dbt, "Clinic.Patient").description == patient_before
        assert staged.tableType.value == "View"  # dbt-iris 2.x builds the view model as a view
        assert balance.tableType.value == "Regular"
        cases = _test_cases(om_dbt, balance) + _test_cases(om_dbt, staged)
        assert len(cases) == 3 and all(c.testCaseResult.testCaseStatus.value == "Success" for c in cases)
        _run(_dbt_config())
        assert len(_upstream(om_dbt, _table(om_dbt, "Analytics.patient_balance"))) == 2
        assert len(_test_cases(om_dbt, _table(om_dbt, "Analytics.stg_active_patient"))) == 2

    def test_dbt_unmatched_model_is_a_warning(self, om_dbt, iris_service_connection):
        _run(_metadata_config(iris_service_connection, ["^(Clinic|Billing)$"]))
        workflow = _run(_dbt_config())
        warnings = " ".join(str(w) for w in workflow.source.status.warnings)
        for name in ("patient_balance", "stg_active_patient"):
            assert f"{SERVICE}.{NAMESPACE}.Analytics.{name}" in warnings
