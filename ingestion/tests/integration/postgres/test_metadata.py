from copy import deepcopy

import pytest
from sqlalchemy import create_engine, text

from metadata.generated.schema.entity.data.table import ConstraintType, DataType, Table, TableType
from metadata.ingestion.ometa.utils import model_str
from metadata.workflow.metadata import MetadataWorkflow

MATVIEW_SCHEMA = "mv_repro"


@pytest.fixture(scope="module")
def matview_schema(postgres_container):
    """A plain view and a materialized view, so the ingestion below covers both (#31515)."""
    engine = create_engine(postgres_container.get_connection_url())
    with engine.begin() as conn:
        conn.execute(text(f"CREATE SCHEMA {MATVIEW_SCHEMA}"))
        conn.execute(text(f"CREATE TABLE {MATVIEW_SCHEMA}.base_table (id int, amount numeric)"))
        conn.execute(
            text(f"CREATE VIEW {MATVIEW_SCHEMA}.plain_view AS SELECT id, amount FROM {MATVIEW_SCHEMA}.base_table")
        )
        conn.execute(
            text(
                f"CREATE MATERIALIZED VIEW {MATVIEW_SCHEMA}.mat_view AS "
                f"SELECT id, sum(amount) AS total FROM {MATVIEW_SCHEMA}.base_table GROUP BY 1"
            )
        )


@pytest.fixture(scope="module")
def ingested_metadata(patch_passwords_for_db_services, matview_schema, run_workflow, ingestion_config):
    """One metadata ingestion, shared by every assertion in this module."""
    run_workflow(MetadataWorkflow, ingestion_config)


def test_ingest_metadata(ingested_metadata):
    """The workflow runs clean — run_workflow raises from status otherwise."""


def test_materialized_view_ingested_as_materialized_view(ingested_metadata, metadata, db_service):
    """
    #31515: a materialized view must reach the catalogue typed MaterializedView,
    with its columns, rather than being silently skipped.
    """
    ingested = {
        table.name.root: table
        for table in metadata.list_entities(
            Table,
            params={"databaseSchema": f"{db_service.fullyQualifiedName.root}.dvdrental.{MATVIEW_SCHEMA}"},
            fields=["columns"],
        ).entities
    }

    assert "mat_view" in ingested, f"materialized view was not ingested; got {sorted(ingested)}"
    assert ingested["mat_view"].tableType == TableType.MaterializedView
    assert [column.name.root for column in ingested["mat_view"].columns] == ["id", "total"]
    assert ingested["plain_view"].tableType == TableType.View


@pytest.mark.usefixtures("patch_passwords_for_db_services")
def test_cross_schema_foreign_key_persists_encoded_columns(
    postgres_container, metadata, db_service, run_workflow, ingestion_config
):
    children = ("fk_deferred_child", "fk_inline_child")
    engine = create_engine(postgres_container.get_connection_url())
    with engine.begin() as connection:
        connection.execute(text("CREATE SCHEMA fk_other"))
        for schema in ("public", "fk_other"):
            connection.execute(
                text(f'CREATE TABLE {schema}."fk.parent" ("part.id" int, "a""b" int, PRIMARY KEY ("part.id", "a""b"))')
            )
        for child_name in children:
            connection.execute(
                text(
                    f"CREATE TABLE fk_other.{child_name} (id int, ref_a int, ref_b int, PRIMARY KEY (id, ref_a), "
                    'FOREIGN KEY (ref_a, ref_b) REFERENCES public."fk.parent"("part.id", "a""b"))'
                )
            )

    config = deepcopy(ingestion_config)
    config["sink"]["config"]["bulk_sink_batch_size"] = 1
    source_config = config["source"]["sourceConfig"]["config"]
    source_config.update(
        threads=1,
        markDeletedTables=False,
        schemaFilterPattern={"includes": ["^fk_other$", "^public$"]},
    )
    database_fqn = f"{model_str(db_service.fullyQualifiedName)}.dvdrental"
    parent_fqn = f'{database_fqn}.public."fk.parent"'
    expected_referred_columns = [
        f'{parent_fqn}."part.id"',
        f"{parent_fqn}.a__reserved__quote__b",
    ]
    assert metadata.get_by_name(Table, parent_fqn) is None

    def child_constraints(child_name):
        child = metadata.get_by_name(Table, f"{database_fqn}.fk_other.{child_name}", fields=["tableConstraints"])
        assert child is not None
        constraints = {constraint.constraintType: constraint for constraint in child.tableConstraints or []}
        assert constraints[ConstraintType.PRIMARY_KEY].columns == ["id", "ref_a"]
        return constraints

    # PostgreSQL lists schemas in name order, so the first run defers the FK until public is ingested.
    for child_name in children:
        source_config["tableFilterPattern"] = {"includes": [r"^fk\.parent$", f"^{child_name}$"]}
        run_workflow(MetadataWorkflow, config)
        foreign_key = child_constraints(child_name)[ConstraintType.FOREIGN_KEY]
        assert [model_str(column) for column in foreign_key.referredColumns] == expected_referred_columns

    source_config["schemaFilterPattern"] = {"includes": ["^public$"]}
    source_config["tableFilterPattern"] = {"includes": [r"^fk\.parent$"]}
    with engine.begin() as connection:
        connection.execute(text('ALTER TABLE public."fk.parent" ALTER COLUMN "part.id" TYPE bigint'))
    run_workflow(MetadataWorkflow, config)
    parent = metadata.get_by_name(Table, parent_fqn, fields=["columns"])
    assert parent is not None
    assert next(column.dataType for column in parent.columns if model_str(column.name) == "part.id") == DataType.BIGINT
    for child_name in children:
        foreign_key = child_constraints(child_name)[ConstraintType.FOREIGN_KEY]
        assert [model_str(column) for column in foreign_key.referredColumns] == expected_referred_columns

    with engine.begin() as connection:
        connection.execute(text('ALTER TABLE public."fk.parent" DROP COLUMN "part.id" CASCADE'))
    run_workflow(MetadataWorkflow, config)
    for child_name in children:
        assert ConstraintType.FOREIGN_KEY not in child_constraints(child_name)
