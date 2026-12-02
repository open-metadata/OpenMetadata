# Copyright 2026 SmartMetadata authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0

"""L5: the Metadata switches the pin actually executes.

- ``includeTags``: pin ``database_service.py:401,409,417`` three-level
  gating + ``_drain_tag_definitions`` — only Postgres, Snowflake,
  Databricks and Unity Catalog have a native tag source in the pin
  (``common_db_source.py:505`` leaves ``yield_tag`` empty otherwise),
  so the switch is a no-op for the other engines here as well.
- ``threads``: pin ``topology_runner.py:224`` / ``common_db_source
  .py:153`` — per-table extraction in a thread pool.
- ``includeOwners``: pin ``database_service.py:775-785`` — ownerConfig
  resolves without the gate; only a source-system owner is gated.
- ``includeCustomProperties``: pin's ``CustomPropertyExtensionMixin``
  is used only by Athena (Iceberg table properties) and Glue
  (Parameters); the product has neither connector, so for its engines
  the switch stays defined-but-unread, same as the pin.
- ``queryParsingTimeoutLimit``: unread in the pin too (schema + two
  parser-test fixtures only) — no test, no code.
"""

from __future__ import annotations

import threading

import pytest

from smartmetadata_ingestion.config import OwnerConfig, SourceConfig
from smartmetadata_ingestion.connectors import databricks_common as dbx
from smartmetadata_ingestion.connectors.constraints import (
    ConstraintRow as MysqlConstraintRow,
)
from smartmetadata_ingestion.connectors.databricks import DatabricksSource
from smartmetadata_ingestion.connectors.mysql import (
    ColumnRow as MysqlColumnRow,
)
from smartmetadata_ingestion.connectors.mysql import (
    MysqlSource,
)
from smartmetadata_ingestion.connectors.mysql import (
    SchemaRow as MysqlSchemaRow,
)
from smartmetadata_ingestion.connectors.mysql import (
    SequenceCatalogReader as MysqlReader,
)
from smartmetadata_ingestion.connectors.mysql import (
    TableRow as MysqlTableRow,
)
from smartmetadata_ingestion.connectors.postgres import (
    ColumnRow as PostgresColumnRow,
)
from smartmetadata_ingestion.connectors.postgres import (
    PolicyTagRow,
    PostgresSource,
)
from smartmetadata_ingestion.connectors.postgres import (
    SchemaRow as PostgresSchemaRow,
)
from smartmetadata_ingestion.connectors.postgres import (
    SequenceCatalogReader as PostgresReader,
)
from smartmetadata_ingestion.connectors.postgres import (
    TableRow as PostgresTableRow,
)
from smartmetadata_ingestion.connectors.snowflake import (
    ColumnRow as SnowflakeColumnRow,
)
from smartmetadata_ingestion.connectors.snowflake import (
    DatabaseRow as SnowflakeDatabaseRow,
)
from smartmetadata_ingestion.connectors.snowflake import (
    SchemaRow as SnowflakeSchemaRow,
)
from smartmetadata_ingestion.connectors.snowflake import (
    SequenceCatalogReader as SnowflakeReader,
)
from smartmetadata_ingestion.connectors.snowflake import (
    SnowflakeSource,
)
from smartmetadata_ingestion.connectors.snowflake import (
    TableRow as SnowflakeTableRow,
)
from smartmetadata_ingestion.connectors.snowflake import (
    TagRow as SnowflakeTagRow,
)
from smartmetadata_ingestion.connectors.unitycatalog import UnityCatalogSource
from smartmetadata_ingestion.records import (
    ClassificationRecord,
    DatabaseRecord,
    SchemaRecord,
    TableRecord,
    TagRecord,
)


def _kinds(records) -> list[str]:
    return [record.kind for record in records]


# ---------------------------------------------------------------------------
# includeTags: Postgres
# ---------------------------------------------------------------------------


def _postgres_reader() -> PostgresReader:
    return PostgresReader(
        schemas=[PostgresSchemaRow("public")],
        tables=[PostgresTableRow("public", "orders", "BASE TABLE")],
        columns=[
            PostgresColumnRow("public", "orders", "id", "integer", 1),
            PostgresColumnRow("public", "orders", "email", "character varying", 2, 128),
        ],
        policy_tags=[
            PolicyTagRow(
                policy_name="pii",
                table_catalog="analytics",
                table_schema="public",
                table_name="orders",
            ),
        ],
    )


def _postgres_source(
    *,
    include_tags: bool,
    classification_name: str | None = None,
    include_custom_properties: bool = False,
    reader=None,
):
    connection: dict = {
        "hostPort": "localhost:5432",
        "username": "u",
        "database": "analytics",
    }
    if classification_name is not None:
        connection["classificationName"] = classification_name
    return PostgresSource(
        SourceConfig(
            type="postgres",
            service_name="warehouse",
            connection=connection,
            include_schemas=["public"],
            include_tags=include_tags,
            include_custom_properties=include_custom_properties,
        ),
        reader=reader or _postgres_reader(),
    )


def test_postgres_include_tags_on_defines_before_table_and_labels_it() -> None:
    records = list(_postgres_source(include_tags=True).produce())
    assert _kinds(records) == [
        "databaseService",
        "classification",
        "tag",
        "database",
        "schema",
        "table",
    ]
    classification = records[1]
    assert isinstance(classification, ClassificationRecord)
    assert classification.name == "PostgresPolicyTags"
    tag = records[2]
    assert isinstance(tag, TagRecord)
    assert tag.name == "pii"
    assert tag.classification == "PostgresPolicyTags"
    table = records[5]
    assert isinstance(table, TableRecord)
    assert [label.tag_fqn for label in table.tags] == ["PostgresPolicyTags.pii"]
    assert table.tags[0].source == "Classification"
    assert table.tags[0].label_type == "Automated"
    assert table.tags[0].state == "Suggested"


def test_postgres_include_tags_off_yields_no_tag_records() -> None:
    records = list(_postgres_source(include_tags=False).produce())
    assert _kinds(records) == ["databaseService", "database", "schema", "table"]
    table = records[3]
    assert isinstance(table, TableRecord)
    assert table.tags == []


def test_postgres_include_tags_uses_connection_classification_name() -> None:
    records = list(
        _postgres_source(include_tags=True, classification_name="CustomTags").produce()
    )
    assert isinstance(records[1], ClassificationRecord)
    assert records[1].name == "CustomTags"
    assert isinstance(records[2], TagRecord)
    assert records[2].classification == "CustomTags"
    table = records[5]
    assert isinstance(table, TableRecord)
    assert [label.tag_fqn for label in table.tags] == ["CustomTags.pii"]


class _FailingTagReader:
    """A tag method raises (e.g. no access to the tag source): pin
    yield_tag logs and continues, so the scan must still land untagged."""

    def __init__(self, inner) -> None:
        self._inner = inner

    def __getattr__(self, name):
        return getattr(self._inner, name)

    def list_policy_tags(self, *args, **kwargs):
        raise RuntimeError("tag source unavailable")

    def list_database_tags(self, *args, **kwargs):
        raise RuntimeError("tag source unavailable")

    def list_catalog_tags(self, *args, **kwargs):
        raise RuntimeError("tag source unavailable")


def test_tag_fetch_failure_keeps_scan_running_untagged(caplog) -> None:
    import logging

    with caplog.at_level(logging.WARNING):
        pg_records = list(
            _postgres_source(
                include_tags=True,
                reader=_FailingTagReader(_postgres_reader()),
            ).produce()
        )
        assert _kinds(pg_records) == ["databaseService", "database", "schema", "table"]
        sf_records = list(
            _snowflake_source(
                include_tags=True,
                reader=_FailingTagReader(_snowflake_reader()),
            ).produce()
        )
        assert "classification" not in _kinds(sf_records)
        assert "tag" not in _kinds(sf_records)
        assert next(
            r for r in sf_records if isinstance(r, TableRecord)
        ).name == "ORDERS"
        dbx_records = list(
            _dbx_source(
                DatabricksSource,
                source_type="databricks",
                include_tags=True,
                reader=_FailingTagReader(_dbx_reader()),
            ).produce()
        )
        assert "classification" not in _kinds(dbx_records)
        assert "tag" not in _kinds(dbx_records)
    assert any("skipping" in message for message in caplog.messages)


# ---------------------------------------------------------------------------
# includeTags: Snowflake
# ---------------------------------------------------------------------------


def _snowflake_reader() -> SnowflakeReader:
    return SnowflakeReader(
        databases=[SnowflakeDatabaseRow("ANALYTICS")],
        schemas=[SnowflakeSchemaRow("ANALYTICS", "PUBLIC")],
        tables=[
            SnowflakeTableRow("ANALYTICS", "PUBLIC", "ORDERS", "BASE TABLE", "fact")
        ],
        columns=[
            SnowflakeColumnRow("ANALYTICS", "PUBLIC", "ORDERS", "ID", "NUMBER", 1),
            SnowflakeColumnRow("ANALYTICS", "PUBLIC", "ORDERS", "EMAIL", "VARCHAR", 2, 256),
        ],
        views=[],
        database_tags=[
            SnowflakeTagRow(
                tag_name="COST", tag_value="high", object_database="ANALYTICS"
            ),
        ],
        schema_tags=[
            SnowflakeTagRow(
                tag_name="DOMAIN",
                tag_value="sales",
                object_database="ANALYTICS",
                object_name="PUBLIC",
            ),
        ],
        table_tags=[
            SnowflakeTagRow(
                tag_name="PII",
                tag_value="true",
                object_database="ANALYTICS",
                object_schema="PUBLIC",
                object_name="ORDERS",
            ),
            SnowflakeTagRow(
                tag_name="PII",
                tag_value="true",
                object_database="ANALYTICS",
                object_schema="PUBLIC",
                object_name="ORDERS",
                column_name="EMAIL",
            ),
            # Valueless tags carry no meaning and are skipped (pin
            # has_tag_value).
            SnowflakeTagRow(
                tag_name="EMPTY",
                tag_value=None,
                object_database="ANALYTICS",
                object_schema="PUBLIC",
                object_name="ORDERS",
            ),
        ],
    )


def _snowflake_source(*, include_tags: bool, reader=None):
    return SnowflakeSource(
        SourceConfig(
            type="snowflake",
            service_name="warehouse",
            connection={"account": "xy12345", "username": "u", "warehouse": "COMPUTE_WH"},
            include_databases=["ANALYTICS"],
            include_schemas=["PUBLIC"],
            include_tags=include_tags,
        ),
        reader=reader or _snowflake_reader(),
    )


def test_snowflake_include_tags_on_labels_database_schema_table_column() -> None:
    records = list(_snowflake_source(include_tags=True).produce())
    kinds = _kinds(records)
    assert kinds.count("classification") == 3
    assert kinds.count("tag") == 3
    assert "EMPTY" not in [r.name for r in records if isinstance(r, TagRecord)]
    database = next(r for r in records if isinstance(r, DatabaseRecord))
    assert [label.tag_fqn for label in database.tags] == ["COST.high"]
    schema = next(r for r in records if isinstance(r, SchemaRecord))
    assert [label.tag_fqn for label in schema.tags] == ["DOMAIN.sales"]
    table = next(r for r in records if isinstance(r, TableRecord))
    assert [label.tag_fqn for label in table.tags] == ["PII.true"]
    email = next(c for c in table.columns if c.name == "EMAIL")
    assert [label.tag_fqn for label in email.tags] == ["PII.true"]
    ident = next(c for c in table.columns if c.name == "ID")
    assert ident.tags == []


def test_snowflake_include_tags_off_yields_no_tag_records() -> None:
    records = list(_snowflake_source(include_tags=False).produce())
    assert "classification" not in _kinds(records)
    assert "tag" not in _kinds(records)
    table = next(r for r in records if isinstance(r, TableRecord))
    assert table.tags == []
    assert all(column.tags == [] for column in table.columns)


# ---------------------------------------------------------------------------
# includeTags: Databricks / Unity Catalog
# ---------------------------------------------------------------------------


def _dbx_reader() -> dbx.SequenceCatalogReader:
    return dbx.SequenceCatalogReader(
        databases=[dbx.DatabaseRow("main")],
        schemas=[dbx.SchemaRow("main", "default")],
        tables=[dbx.TableRow("main", "default", "orders", "BASE TABLE")],
        columns=[
            dbx.ColumnRow("main", "default", "orders", "id", "STRING", 1),
            dbx.ColumnRow("main", "default", "orders", "email", "STRING", 2),
        ],
        catalog_tags=[
            dbx.TagRow(catalog_name="main", tag_name="env", tag_value="prod"),
        ],
        schema_tags=[
            dbx.TagRow(
                catalog_name="main",
                tag_name="team",
                tag_value="core",
                schema_name="default",
            ),
        ],
        table_tags=[
            dbx.TagRow(
                catalog_name="main",
                tag_name="pii",
                tag_value="true",
                schema_name="default",
                table_name="orders",
            ),
            # Valueless: falls back to the shared valueless classification.
            dbx.TagRow(
                catalog_name="main",
                tag_name="owner",
                tag_value=None,
                schema_name="default",
                table_name="orders",
            ),
        ],
        column_tags=[
            dbx.TagRow(
                catalog_name="main",
                tag_name="sensitive",
                tag_value="yes",
                schema_name="default",
                table_name="orders",
                column_name="email",
            ),
        ],
    )


def _dbx_source(source_class, *, source_type: str, include_tags: bool, reader=None):
    return source_class(
        SourceConfig(
            type=source_type,
            service_name="lakehouse",
            connection={"catalog": "main"},
            include_databases=["main"],
            include_schemas=["default"],
            include_tags=include_tags,
        ),
        reader=reader or _dbx_reader(),
    )


@pytest.mark.parametrize(
    ("source_class", "source_type", "valueless_classification"),
    [
        (DatabricksSource, "databricks", "DATABRICKS_TAGS"),
        (UnityCatalogSource, "unitycatalog", "UNITY_CATALOG_TAGS"),
    ],
)
def test_dbx_include_tags_on_maps_valued_and_valueless(
    source_class, source_type, valueless_classification
) -> None:
    records = list(
        _dbx_source(source_class, source_type=source_type, include_tags=True).produce()
    )
    tags = {r.name: r for r in records if isinstance(r, TagRecord)}
    assert tags["prod"].classification == "env"
    assert tags["core"].classification == "team"
    assert tags["true"].classification == "pii"
    assert tags["owner"].classification == valueless_classification
    assert tags["yes"].classification == "sensitive"
    database = next(r for r in records if isinstance(r, DatabaseRecord))
    assert [label.tag_fqn for label in database.tags] == ["env.prod"]
    schema = next(r for r in records if isinstance(r, SchemaRecord))
    assert [label.tag_fqn for label in schema.tags] == ["team.core"]
    table = next(r for r in records if isinstance(r, TableRecord))
    assert [label.tag_fqn for label in table.tags] == [
        "pii.true",
        f"{valueless_classification}.owner",
    ]
    email = next(c for c in table.columns if c.name == "email")
    assert [label.tag_fqn for label in email.tags] == ["sensitive.yes"]


@pytest.mark.parametrize(
    ("source_class", "source_type"),
    [(DatabricksSource, "databricks"), (UnityCatalogSource, "unitycatalog")],
)
def test_dbx_include_tags_off_yields_no_tag_records(source_class, source_type) -> None:
    records = list(
        _dbx_source(source_class, source_type=source_type, include_tags=False).produce()
    )
    assert "classification" not in _kinds(records)
    assert "tag" not in _kinds(records)


# ---------------------------------------------------------------------------
# includeTags: engines with no tag source in the pin
# ---------------------------------------------------------------------------


def test_mysql_include_tags_on_is_a_no_op_like_the_pin() -> None:
    # Pin common_db_source.py:505 leaves yield_tag empty for MySQL:
    # includeTags changes nothing.
    source = MysqlSource(
        SourceConfig(
            type="mysql",
            service_name="oltp",
            connection={"hostPort": "localhost:3306", "username": "u", "databaseName": "shop"},
            include_schemas=["app"],
            include_tags=True,
        ),
        reader=MysqlReader(
            schemas=[MysqlSchemaRow("app")],
            tables=[MysqlTableRow("app", "orders", "BASE TABLE")],
            columns=[MysqlColumnRow("app", "orders", "id", "int", 1)],
        ),
    )
    records = list(source.produce())
    assert "classification" not in _kinds(records)
    assert "tag" not in _kinds(records)


# ---------------------------------------------------------------------------
# threads: parallel table extraction
# ---------------------------------------------------------------------------


def _mysql_two_table_reader() -> MysqlReader:
    return MysqlReader(
        schemas=[MysqlSchemaRow("app")],
        tables=[
            MysqlTableRow("app", "a_orders", "BASE TABLE"),
            MysqlTableRow("app", "z_customers", "BASE TABLE"),
        ],
        columns=[
            MysqlColumnRow("app", "a_orders", "customer_id", "int", 1),
            MysqlColumnRow("app", "z_customers", "id", "int", 1, is_nullable=False),
        ],
        constraints=[
            MysqlConstraintRow(
                schema_name="app",
                table_name="a_orders",
                constraint_name="a_orders_customer_fk",
                constraint_type="FOREIGN KEY",
                column_name="customer_id",
                ordinal_position=1,
                referred_schema="app",
                referred_table="z_customers",
                referred_column="id",
            ),
        ],
    )


class _BarrierReader:
    """Delegates to a reader but blocks in list_columns until two
    workers arrive — proving the table loop really runs in parallel."""

    def __init__(self, inner, barrier: threading.Barrier) -> None:
        self._inner = inner
        self._barrier = barrier

    def __getattr__(self, name):
        return getattr(self._inner, name)

    def list_columns(self, schema, table):
        self._barrier.wait(timeout=10)
        return self._inner.list_columns(schema, table)


def _mysql_source(*, threads: int, reader=None):
    return MysqlSource(
        SourceConfig(
            type="mysql",
            service_name="oltp",
            connection={"hostPort": "localhost:3306", "username": "u", "databaseName": "shop"},
            include_schemas=["app"],
            include_tags=False,
            threads=threads,
        ),
        reader=reader or _mysql_two_table_reader(),
    )


def test_threads_two_workers_really_run_in_parallel() -> None:
    barrier = threading.Barrier(2)
    source = _mysql_source(threads=2, reader=_BarrierReader(_mysql_two_table_reader(), barrier))
    records = list(source.produce())
    assert [r.name for r in records if isinstance(r, TableRecord)] == [
        "a_orders",
        "z_customers",
    ]


def test_threads_parallel_output_is_byte_identical_to_sequential() -> None:
    sequential = [r.model_dump_json() for r in _mysql_source(threads=1).produce()]
    parallel = [r.model_dump_json() for r in _mysql_source(threads=2).produce()]
    assert parallel == sequential


def test_threads_deferred_keys_cover_the_child_table_either_way() -> None:
    # The held-back foreign key lands in the post-scan patch
    # whichever worker ran the child table, and the child's create
    # request carries no foreign key in either mode.
    for threads in (1, 2):
        source = _mysql_source(threads=threads)
        tables = [r for r in source.produce() if isinstance(r, TableRecord)]
        assert tables[0].table_constraints == []
        deferred = source.deferred_table_constraints()
        assert [entry.table_fqn for entry in deferred] == ["oltp.shop.app.a_orders"]
        assert [item.constraint_type for item in deferred[0].constraints] == [
            "FOREIGN_KEY"
        ]


# ---------------------------------------------------------------------------
# includeOwners: ownerConfig resolves without the gate
# ---------------------------------------------------------------------------


def test_include_owners_false_still_resolves_owner_config() -> None:
    for include_owners in (False, True):
        source = MysqlSource(
            SourceConfig(
                type="mysql",
                service_name="oltp",
                connection={
                    "hostPort": "localhost:3306",
                    "username": "u",
                    "databaseName": "shop",
                },
                include_schemas=["app"],
                include_tags=False,
                include_owners=include_owners,
                owner_config=OwnerConfig(default="alice"),
            ),
            reader=MysqlReader(
                schemas=[MysqlSchemaRow("app")],
                tables=[MysqlTableRow("app", "orders", "BASE TABLE")],
                columns=[MysqlColumnRow("app", "orders", "id", "int", 1)],
            ),
        )
        records = list(source.produce())
        table = next(r for r in records if isinstance(r, TableRecord))
        assert table.owner_names == ["alice"]


# ---------------------------------------------------------------------------
# includeCustomProperties: pin no-op for the product's engines
# ---------------------------------------------------------------------------


def test_include_custom_properties_changes_nothing_for_mysql_and_postgres() -> None:
    # Pin CustomPropertyExtensionMixin is used only by Athena (Iceberg
    # table properties) and Glue (Parameters); neither connector exists
    # here, so the switch has no input on these engines either.
    mysql = MysqlSource(
        SourceConfig(
            type="mysql",
            service_name="oltp",
            connection={"hostPort": "localhost:3306", "username": "u", "databaseName": "shop"},
            include_schemas=["app"],
            include_tags=False,
            include_custom_properties=True,
        ),
        reader=MysqlReader(
            schemas=[MysqlSchemaRow("app")],
            tables=[MysqlTableRow("app", "orders", "BASE TABLE")],
            columns=[MysqlColumnRow("app", "orders", "id", "int", 1)],
        ),
    )
    tables = [r for r in mysql.produce() if isinstance(r, TableRecord)]
    assert tables and all(table.extension is None for table in tables)
    postgres = _postgres_source(include_tags=False, include_custom_properties=True)
    tables = [r for r in postgres.produce() if isinstance(r, TableRecord)]
    assert tables and all(table.extension is None for table in tables)
