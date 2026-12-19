#  Copyright 2025 Collate
#  Licensed under the Collate Community License, Version 1.0 (the "License");
#  you may not use this file except in compliance with the License.
#  You may obtain a copy of the License at
#  https://github.com/open-metadata/OpenMetadata/blob/main/ingestion/LICENSE
#  Unless required by applicable law or agreed to in writing, software
#  distributed under the License is distributed on an "AS IS" BASIS,
#  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
#  See the License for the specific language governing permissions and
#  limitations under the License.
"""Run against a Cloudberry instance initialized with cloudberry_catalog.sql."""

from contextlib import suppress
from copy import deepcopy
from pathlib import Path
from unittest.mock import Mock
from uuid import uuid4

import pytest
from sqlalchemy import event
from sqlalchemy.exc import SQLAlchemyError

from metadata.generated.schema.api.services.createDatabaseService import CreateDatabaseServiceRequest
from metadata.generated.schema.entity.data.table import CompressionStrategy, ConstraintType, Table, TableType
from metadata.generated.schema.entity.services.connections.testConnectionDefinition import (
    TestConnectionDefinition,
)
from metadata.generated.schema.entity.services.connections.testConnectionResult import StatusType
from metadata.generated.schema.entity.services.databaseService import (
    DatabaseConnection,
    DatabaseService,
    DatabaseServiceType,
)
from metadata.generated.schema.entity.services.serviceType import ServiceType
from metadata.generated.schema.type.filterPattern import FilterPattern
from metadata.ingestion.models.delete_entity import DeleteEntity
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.source.connections import create_connection
from metadata.ingestion.source.database.cloudberry.lineage import CloudberryLineageSource
from metadata.ingestion.source.database.cloudberry.metadata import (
    GET_COMPRESSION,
    GET_DISTRIBUTION_KEYS,
    GET_PARTITION_KEYS,
    GET_TABLES,
    CloudberrySource,
)
from metadata.ingestion.source.models import TableView
from metadata.utils import fqn
from metadata.utils.filters import InvalidPatternException
from metadata.utils.service_spec.service_spec import import_source_class
from metadata.workflow.metadata import MetadataWorkflow


@pytest.fixture(scope="module")
def create_service_request(cloudberry_connection):
    return CreateDatabaseServiceRequest(
        name=f"cloudberry_catalog_{uuid4().hex[:8]}",
        serviceType=DatabaseServiceType.Cloudberry,
        connection=cloudberry_connection,
    )


@pytest.fixture
def metadata_client():
    root = Path(__file__).resolve().parents[4]
    definition = TestConnectionDefinition.model_validate_json(
        (
            root / "openmetadata-service/src/main/resources/json/data/testConnections/database/cloudberry.json"
        ).read_text()
    )
    client = Mock(spec=OpenMetadata)
    client.es_search_from_fqn.return_value = []
    client.get_by_name.side_effect = lambda entity, fqn: (
        definition if entity is TestConnectionDefinition and fqn == "Cloudberry.testConnectionDefinition" else None
    )
    return client


@pytest.fixture
def cloudberry_source(source_config, metadata_client):
    source = CloudberrySource.create(source_config, metadata_client)
    source.context.get().upsert("database_service", "cloudberry_test")
    source.context.get().upsert("database", "om_cloudberry")
    source.context.get().upsert("database_schema", "warehouse")
    try:
        yield source
    finally:
        source.close()


@pytest.mark.parametrize("failed_query", [GET_DISTRIBUTION_KEYS, GET_PARTITION_KEYS])
def test_catalog_failure_preserves_discovered_table(cloudberry_source, monkeypatch, failed_query):
    source = cloudberry_source
    execute = source.connection.execute

    def fail_catalog_read(statement, *args, **kwargs):
        if statement is failed_query:
            raise SQLAlchemyError("catalog unavailable")
        return execute(statement, *args, **kwargs)

    monkeypatch.setattr(source.connection, "execute", fail_catalog_read)
    [result] = list(source.yield_table(("base", TableType.Regular)))
    assert result.left is not None
    assert "cloudberry_test.om_cloudberry.warehouse.base" in source.database_source_state
    source.schema_entity_source_state.add("cloudberry_test.om_cloudberry.warehouse")
    assert not [result.left for result in source.yield_table_compression() if result.left]


@pytest.mark.parametrize(
    ("failure", "protected_name"), [("tables", "base"), ("views", "plain_view"), ("matviews", "mat_view")]
)
@pytest.mark.parametrize("schemas", [("physical.metadata", "warehouse"), ("warehouse", "physical.metadata")])
def test_incomplete_schema_inventory_does_not_delete_live_tables(
    cloudberry_source, metadata_client, monkeypatch, failure, protected_name, schemas
):
    source = cloudberry_source
    source.source_config.markDeletedTables = True
    failed_schema = "cloudberry_test.om_cloudberry.warehouse"
    healthy_schema = 'cloudberry_test.om_cloudberry."physical.metadata"'
    protected = Table(
        id=uuid4(), name=protected_name, fullyQualifiedName=f"{failed_schema}.{protected_name}", columns=[]
    )
    stale = Table(id=uuid4(), name="removed", fullyQualifiedName=f"{healthy_schema}.removed", columns=[])
    metadata_client.delete_stale_entities.return_value = None
    metadata_client.list_all_entities.side_effect = lambda *, entity, params: {
        failed_schema: [protected],
        healthy_schema: [stale],
    }.get(params["databaseSchema"], [])

    def fail_tables(connection, cursor, statement, parameters, context, executemany):
        if (
            context.compiled is not None
            and context.compiled.statement is GET_TABLES
            and context.compiled_parameters[0]["schema"] == "warehouse"
        ):
            return "SELECT 1 / 0", ()
        return statement, parameters

    if failure != "tables":
        method = "get_view_names" if failure == "views" else "get_materialized_view_names"
        original = getattr(source.inspector, method)

        def fail_views(schema):
            if schema == "warehouse":
                raise SQLAlchemyError("view catalog unavailable")
            return original(schema)

        monkeypatch.setattr(source.inspector, method, fail_views)

    if failure == "tables":
        event.listen(source.engine, "before_cursor_execute", fail_tables, retval=True)
    try:
        for schema in schemas:
            source.context.get().upsert("database_schema", schema)
            with suppress(SQLAlchemyError):
                for name, _ in source.get_tables_name_and_type():
                    source.database_source_state.add(
                        fqn.build(
                            source.metadata,
                            entity_type=Table,
                            service_name="cloudberry_test",
                            database_name="om_cloudberry",
                            schema_name=schema,
                            table_name=name,
                            skip_es_search=True,
                        )
                    )
        results = list(source.mark_tables_as_deleted())
    finally:
        if failure == "tables":
            event.remove(source.engine, "before_cursor_execute", fail_tables)
    assert not [result.left for result in results if result.left]
    assert [result.right.entity for result in results if isinstance(result.right, DeleteEntity)] == [stale]


@pytest.mark.parametrize(("include_tables", "include_views"), [(True, False), (False, True), (False, False)])
def test_partial_table_type_inventory_does_not_delete_other_types(
    cloudberry_source, metadata_client, include_tables, include_views
):
    source = cloudberry_source
    source.source_config.markDeletedTables = True
    source.source_config.includeTables = include_tables
    source.source_config.includeViews = include_views
    source.database_source_state.add("cloudberry_test.om_cloudberry.other_schema.seen")
    metadata_client.delete_stale_entities.return_value = None
    metadata_client.list_all_entities.return_value = [
        Table(
            id=uuid4(),
            name="unlisted",
            fullyQualifiedName="cloudberry_test.om_cloudberry.warehouse.unlisted",
            columns=[],
        )
    ]
    list(source.get_tables_name_and_type())
    assert list(source.mark_tables_as_deleted()) == []


def test_table_cleanup_ignores_inventory_from_another_database(cloudberry_source, metadata_client):
    source = cloudberry_source
    source.source_config.markDeletedTables = True
    list(source.get_tables_name_and_type())
    source.context.get().upsert("database", "om_cloudberry_second")
    source.database_source_state.add("cloudberry_test.om_cloudberry_second.data_quality.checks")
    metadata_client.delete_stale_entities.return_value = None
    metadata_client.list_all_entities.return_value = [
        Table(id=uuid4(), name="base", fullyQualifiedName="cloudberry_test.om_cloudberry.warehouse.base", columns=[])
    ]
    assert list(source.mark_tables_as_deleted()) == []


def test_invalid_table_filter_does_not_authorize_cleanup(cloudberry_source, metadata_client):
    source = cloudberry_source
    source.source_config.markDeletedTables = True
    source.source_config.tableFilterPattern = FilterPattern(includes=["["])
    source.database_source_state.add("cloudberry_test.om_cloudberry.other_schema.seen")
    metadata_client.delete_stale_entities.return_value = None
    metadata_client.list_all_entities.return_value = [
        Table(id=uuid4(), name="base", fullyQualifiedName="cloudberry_test.om_cloudberry.warehouse.base", columns=[])
    ]
    with pytest.raises(InvalidPatternException):
        list(source.get_tables_name_and_type())
    assert list(source.mark_tables_as_deleted()) == []


def test_catalog_includes_database_without_connect_permission(cloudberry_source):
    cloudberry_source.service_connection.ingestAllDatabases = True
    assert "om_cloudberry_no_connect" in cloudberry_source.get_database_names_raw()
    assert "om_cloudberry_no_connect" not in cloudberry_source.get_database_names()


@pytest.mark.parametrize("database", ["om_cloudberry", "om_cloudberry_second"])
def test_driver_options_cannot_change_selected_database(cloudberry_connection, database):
    config = DatabaseConnection.model_validate(
        {
            "config": {
                **cloudberry_connection.config.model_dump(),
                "database": database,
                "connectionOptions": {"dbname": "postgres"},
                "connectionArguments": {"database": "postgres"},
            }
        }
    ).config
    with create_connection(config) as owner, owner.client.connect() as connection:
        assert connection.exec_driver_sql("SELECT current_database()").scalar_one() == database


@pytest.mark.parametrize("table", ["expression_partition", "mixed_partition"])
def test_expression_partition_does_not_publish_partial_keys(cloudberry_source, table):
    assert cloudberry_source.get_table_partition_details(table, "physical_metadata", cloudberry_source.inspector) == (
        True,
        None,
    )


@pytest.fixture
def compression_source(cloudberry_source, metadata_client):
    source = cloudberry_source
    source.schema_entity_source_state.add("cloudberry_test.om_cloudberry.physical_metadata")
    tables = {
        f"cloudberry_test.om_cloudberry.physical_metadata.{name}": Table(
            id=uuid4(),
            name=name,
            fullyQualifiedName=f"cloudberry_test.om_cloudberry.physical_metadata.{name}",
            columns=[],
        )
        for name, _, _ in source.connection.execute(GET_COMPRESSION, {"schema": "physical_metadata"})
    }
    source.database_source_state.update(tables)
    metadata_client.get_by_name.side_effect = lambda *, entity, fqn: tables[fqn]
    metadata_client.patch.side_effect = lambda **kwargs: tables.update(
        {kwargs["destination"].fullyQualifiedName.root: kwargs["destination"]}
    )
    return source, tables


@pytest.mark.parametrize("operation", ["get_by_name", "patch", "missing"])
def test_compression_table_failure_does_not_stop_remaining_tables(compression_source, metadata_client, operation):
    source, tables = compression_source
    first, *remaining = tables
    method = getattr(metadata_client, "get_by_name" if operation == "missing" else operation)
    original = method.side_effect

    def fail_first(**kwargs):
        table_fqn = kwargs["source"].fullyQualifiedName.root if operation == "patch" else kwargs["fqn"]
        if table_fqn == first:
            if operation == "missing":
                return None
            raise RuntimeError("table unavailable")
        return original(**kwargs)

    method.side_effect = fail_first
    errors = [result.left for result in source.yield_table_compression() if result.left]
    assert [error.name for error in errors] == [first]
    assert all(tables[name].compressionEnabled is not None for name in remaining)


@pytest.mark.parametrize("isolation_level", ["AUTOCOMMIT", "READ COMMITTED"])
def test_compression_schema_failure_does_not_stop_other_schemas(compression_source, isolation_level):
    source, tables = compression_source
    source.schema_entity_source_state.add("cloudberry_test.om_cloudberry.unreadable_schema")
    source.connection.rollback()
    source.connection.execution_options(isolation_level=isolation_level)
    source.engine.update_execution_options(isolation_level=isolation_level)

    def fail_schema(connection, cursor, statement, parameters, context, executemany):
        if (
            context.compiled is not None
            and context.compiled.statement is GET_COMPRESSION
            and context.compiled_parameters[0]["schema"] == "unreadable_schema"
        ):
            return "SELECT 1 / 0", ()
        return statement, parameters

    event.listen(source.engine, "before_cursor_execute", fail_schema, retval=True)
    try:
        errors = [result.left for result in source.yield_table_compression() if result.left]
    finally:
        event.remove(source.engine, "before_cursor_execute", fail_schema)
    assert len(errors) == 1 and "unreadable_schema" in errors[0].name
    assert "division by zero" in errors[0].error
    assert all(table.compressionEnabled is not None for table in tables.values())
    assert source.connection.exec_driver_sql("SELECT 1").scalar_one() == 1


def test_cloudberry_reflects_the_catalog(source_config, metadata_client):
    source_type = import_source_class(ServiceType.Database, "cloudberry")
    assert source_type is CloudberrySource
    source = source_type.create(source_config, metadata_client)
    try:
        result = source._connection.test_connection(metadata_client)
        assert result.status is StatusType.Successful
        assert len(result.steps) == 5
        assert all(step.passed for step in result.steps)
        assert list(source.get_database_names()) == ["om_cloudberry"]
        assert "warehouse" in source.get_raw_database_schema_names()
        assert "gp_toolkit" not in source.get_raw_database_schema_names()
        source.context.get().upsert("database_service", "cloudberry_test")
        source.context.get().upsert("database", "om_cloudberry")
        source.context.get().upsert("database_schema", "warehouse")

        tables = list(source.get_tables_name_and_type())
        assert dict(tables) == {
            "base": TableType.Regular,
            "events": TableType.Partitioned,
            "ext_events": TableType.External,
            "foreign_events": TableType.Foreign,
            "plain_view": TableType.View,
            "mat_view": TableType.MaterializedView,
        }

        emitted = {}
        for table in tables:
            [result] = list(source.yield_table(table))
            assert result.left is None, result.left
            emitted[table[0]] = result.right
        assert [column.name.root for column in emitted["events"].columns] == ["id", "event_date", "payload"]
        assert emitted["events"].tablePartition.columns[0].columnName == "event_date"
        assert emitted["base"].description.root == "Cloudberry source table"
        assert "warehouse.base" in emitted["plain_view"].schemaDefinition.root
        assert "warehouse.base" in emitted["mat_view"].schemaDefinition.root
    finally:
        source.close()

    source_config["type"] = "cloudberry-lineage"
    source_config["sourceConfig"]["config"] = {"type": "DatabaseLineage", "processQueryLineage": False}
    catalog = {
        name: Table(
            id=uuid4(),
            name=name,
            fullyQualifiedName=f"cloudberry_test.om_cloudberry.warehouse.{name}",
            serviceType=DatabaseServiceType.Cloudberry,
            columns=table.columns,
        )
        for name, table in emitted.items()
    }
    by_fqn = {table.fullyQualifiedName.root: table for table in catalog.values()}
    metadata_client.get_by_name.side_effect = lambda entity, fqn, **_: by_fqn.get(fqn)
    metadata_client.es_search_from_fqn.side_effect = lambda entity_type, fqn_search_string, **_: (
        [table] if entity_type is Table and (table := by_fqn.get(fqn_search_string)) else []
    )
    metadata_client.yield_es_view_def.return_value = [
        TableView(
            table_name=name,
            schema_name="warehouse",
            db_name="om_cloudberry",
            view_definition=emitted[name].schemaDefinition.root,
        )
        for name in ("plain_view", "mat_view")
    ]
    lineage_type = import_source_class(ServiceType.Database, "cloudberry-lineage")
    assert lineage_type is CloudberryLineageSource
    lineage = lineage_type.create(source_config, metadata_client)
    try:
        edges = set()
        for result in lineage.yield_view_lineage():
            assert result.left is None, result.left
            edge = result.right.lineage_request
            edges.add((edge.from_entity_fqn, edge.to_entity_fqn))
        assert edges == {
            (catalog["base"].fullyQualifiedName.root, catalog[name].fullyQualifiedName.root)
            for name in ("plain_view", "mat_view")
        }
    finally:
        lineage.close()


def test_cloudberry_discovers_and_switches_databases(source_config, metadata_client):
    source_config["serviceConnection"]["config"]["ingestAllDatabases"] = True
    source_config["sourceConfig"]["config"]["databaseFilterPattern"] = {"includes": ["^om_cloudberry"]}
    source = CloudberrySource.create(source_config, metadata_client)
    try:
        source.context.get().upsert("database_service", "cloudberry_test")
        assert [
            (database, source.connection.exec_driver_sql("SELECT current_database()").scalar_one())
            for database in source.get_database_names()
        ] == [
            ("om_cloudberry", "om_cloudberry"),
            ("om_cloudberry_second", "om_cloudberry_second"),
        ]
    finally:
        source.close()


@pytest.mark.parametrize(
    ("table_name", "expected_keys"),
    [
        ("composite_distribution", ["region", "id"]),
        ("compressed_row", ["id"]),
        ("random_distribution", []),
        ("replicated_distribution", []),
    ],
)
def test_cloudberry_ingests_distribution_keys(source_config, metadata_client, table_name, expected_keys):
    source = CloudberrySource.create(source_config, metadata_client)
    try:
        source.context.get().upsert("database_service", "cloudberry_test")
        source.context.get().upsert("database", "om_cloudberry")
        source.context.get().upsert("database_schema", "physical_metadata")
        [result] = list(source.yield_table((table_name, TableType.Regular)))
        assert result.left is None, result.left
        constraints = result.right.tableConstraints or []
        assert [
            constraint.columns for constraint in constraints if constraint.constraintType is ConstraintType.DIST_KEY
        ] == ([expected_keys] if expected_keys else [])
        if table_name == "composite_distribution":
            assert any(constraint.constraintType is ConstraintType.PRIMARY_KEY for constraint in constraints)
    finally:
        source.close()


@pytest.mark.parametrize("threads", [1, 2])
def test_cloudberry_persists_native_compression(ingestion_config, metadata, run_workflow, cleanup_fqns, threads):
    config = deepcopy(ingestion_config)
    service_name = f"cloudberry_compression_{uuid4().hex[:8]}"
    config["source"]["serviceName"] = service_name
    cleanup_fqns(DatabaseService, service_name)
    config["source"]["serviceConnection"]["config"]["ingestAllDatabases"] = True
    config["source"]["sourceConfig"]["config"].update(
        threads=threads,
        databaseFilterPattern={"includes": ["^om_cloudberry(_second)?$"]},
        schemaFilterPattern={"includes": [r"^physical[._]metadata$"]},
        tableFilterPattern={"excludes": ["^replicated_distribution$"]},
        markDeletedTables=False,
    )
    run_workflow(MetadataWorkflow, config)
    prefix = f"{service_name}.om_cloudberry.physical_metadata"
    expected = {
        "composite_distribution": (False, None, None),
        "compressed_row": (True, "zlib", 5),
        "compressed_column": (True, "zstd", None),
        "uncompressed": (False, None, None),
    }
    versions = {}
    for name, (enabled, codec, level) in expected.items():
        table = metadata.get_by_name(Table, f"{prefix}.{name}", fields=["tableConstraints"])
        assert table is not None
        assert table.compressionEnabled is enabled
        assert table.compressionCodec == codec
        if enabled:
            assert table.compressionStrategy.compressionType.value == "MANUAL"
            assert table.compressionStrategy.compressionLevel == level
        else:
            assert table.compressionStrategy is None
        assert table.extension is None
        versions[f"{prefix}.{name}"] = table.version
        if name == "composite_distribution":
            assert {constraint.constraintType for constraint in table.tableConstraints} == {
                ConstraintType.PRIMARY_KEY,
                ConstraintType.DIST_KEY,
            }
    assert metadata.get_by_name(Table, f"{prefix}.replicated_distribution") is None
    assert metadata.get_by_name(Table, f"{service_name}.om_cloudberry.warehouse.base") is None
    for suffix in (
        'om_cloudberry."physical.metadata".compressed_row',
        "om_cloudberry_second.physical_metadata.compressed_row",
    ):
        table_fqn = f"{service_name}.{suffix}"
        table = metadata.get_by_name(Table, table_fqn)
        assert table is not None
        assert table.compressionEnabled is True
        assert table.compressionCodec == "zstd"
        assert table.compressionStrategy.compressionLevel == 3
        versions[table_fqn] = table.version

    run_workflow(MetadataWorkflow, config)
    for table_fqn, version in versions.items():
        assert metadata.get_by_name(Table, table_fqn).version == version

    uncompressed = metadata.get_by_name(Table, f"{prefix}.uncompressed")
    stale = uncompressed.model_copy(deep=True)
    stale.compressionEnabled = True
    stale.compressionCodec = "zlib"
    stale.compressionStrategy = CompressionStrategy(compressionType="MANUAL", compressionLevel=5)
    metadata.patch(entity=Table, source=uncompressed, destination=stale, skip_on_failure=False)
    config["source"]["sourceConfig"]["config"]["tableFilterPattern"] = {"includes": ["^uncompressed$"]}
    run_workflow(MetadataWorkflow, config)
    refreshed = metadata.get_by_name(Table, f"{prefix}.uncompressed")
    assert refreshed.compressionEnabled is False
    assert refreshed.compressionCodec is None
    assert refreshed.compressionStrategy is None
    assert metadata.get_by_name(Table, f"{prefix}.compressed_row").version == versions[f"{prefix}.compressed_row"]
