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
"""Exercise Snowflake's lifecycle stage against an Account Usage metadata fixture."""

from collections.abc import Iterator
from datetime import datetime
from unittest.mock import Mock

import pytest
from sqlalchemy import Column, DateTime, MetaData, String, Table, create_engine, text
from sqlalchemy.engine import Engine

from metadata.generated.schema.entity.data.table import Table as TableEntity
from metadata.generated.schema.entity.services.connections.database.snowflakeConnection import (
    SnowflakeConnection,
)
from metadata.ingestion.api.status import Status
from metadata.ingestion.models.topology import TopologyContextManager
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.source.database.snowflake.metadata import SnowflakeSource
from metadata.ingestion.source.database.snowflake.queries import (
    SNOWFLAKE_LIFE_CYCLE_QUERY,
)

CREATED = datetime(2024, 1, 2, 3, 4, 5, 123000)
CREATED_MILLISECONDS = 1704164645123


@pytest.fixture
def metadata_engine() -> Iterator[Engine]:
    engine = create_engine("sqlite://")
    try:
        yield engine
    finally:
        engine.dispose()


@pytest.fixture(params=["ACCOUNT_USAGE", "custom usage"])
def source_and_tables(request: pytest.FixtureRequest, metadata_engine: Engine) -> tuple[SnowflakeSource, Table]:
    engine = metadata_engine
    schema = request.param
    tables = Table(
        "tables",
        MetaData(),
        Column("table_name", String),
        Column("table_catalog", String),
        Column("table_schema", String),
        Column("created", DateTime),
        Column("deleted", DateTime),
        schema=schema,
    )
    with engine.begin() as connection:
        quoted_schema = engine.dialect.identifier_preparer.quote_identifier(schema)
        connection.exec_driver_sql(f"ATTACH DATABASE ':memory:' AS {quoted_schema}")
        tables.create(bind=connection)
        connection.execute(
            tables.insert(),
            [
                {"table_name": "ORDERS", "table_catalog": "TEST_DB", "table_schema": "PUBLIC", "created": CREATED},
                {
                    "table_name": "ORDERS",
                    "table_catalog": "OTHER_DB",
                    "table_schema": "PUBLIC",
                    "created": datetime(2020, 1, 1),
                },
                {
                    "table_name": "ORDERS",
                    "table_catalog": "TEST_DB",
                    "table_schema": "OTHER_SCHEMA",
                    "created": datetime(2021, 1, 1),
                },
            ],
        )

    # Stage-level tests bypass connection setup; the source, formatter and lifecycle query run unchanged.
    source = object.__new__(SnowflakeSource)
    source.engine = engine
    source.metadata = Mock(spec=OpenMetadata)
    source.status = Status()
    source.service_connection = SnowflakeConnection(
        username="user", account="account", warehouse="warehouse", accountUsageSchema=schema
    )
    source.life_cycle_query = SNOWFLAKE_LIFE_CYCLE_QUERY
    source.context = TopologyContextManager(source.topology)
    for name, value in (
        ("database_service", "service"),
        ("database", "TEST_DB"),
        ("database_schema", "PUBLIC"),
        ("table", "ORDERS"),
    ):
        source.context.get().upsert(name, value)
    return source, tables


def test_metadata_stage_emits_source_creation_without_profiling(source_and_tables):
    source, _ = source_and_tables

    results = list(source.yield_life_cycle_data(None))

    assert len(results) == 1
    assert results[0].left is None
    record = results[0].right
    assert record.entity is TableEntity
    assert record.entity_fqn == "service.TEST_DB.PUBLIC.ORDERS"
    assert record.life_cycle.created.timestamp.root == CREATED_MILLISECONDS
    assert record.life_cycle.updated is None


def test_query_excludes_dropped_incarnations(source_and_tables):
    source, tables = source_and_tables
    with source.engine.begin() as connection:
        connection.execute(
            tables.insert(),
            {
                "table_name": "ORDERS",
                "table_catalog": "TEST_DB",
                "table_schema": "PUBLIC",
                "created": datetime(2019, 1, 1),
                "deleted": datetime(2020, 1, 1),
            },
        )
        rows = connection.execute(text(source.get_life_cycle_query())).all()

    assert len(rows) == 1
    results = list(source.yield_life_cycle_data(None))
    assert results[0].right.life_cycle.created.timestamp.root == CREATED_MILLISECONDS


def test_missing_creation_is_not_replaced_with_ingestion_time(source_and_tables):
    source, tables = source_and_tables
    with source.engine.begin() as connection:
        connection.execute(tables.update().values(created=None))

    assert list(source.yield_life_cycle_data(None)) == []


def test_table_not_yet_visible_in_account_usage_emits_no_timestamp(source_and_tables):
    source, _ = source_and_tables
    source.context.get().upsert("table", "NOT_VISIBLE_YET")

    assert list(source.yield_life_cycle_data(None)) == []


def test_schema_change_reads_its_own_creation_timestamp(source_and_tables):
    source, _ = source_and_tables
    first = list(source.yield_life_cycle_data(None))
    source.context.get().upsert("database_schema", "OTHER_SCHEMA")

    second = list(source.yield_life_cycle_data(None))

    assert first[0].right.life_cycle.created.timestamp.root == CREATED_MILLISECONDS
    assert second[0].right.entity_fqn == "service.TEST_DB.OTHER_SCHEMA.ORDERS"
    assert second[0].right.life_cycle.created.timestamp.root == 1609459200000


def test_database_and_schema_names_with_apostrophes(source_and_tables):
    source, tables = source_and_tables
    database, schema = "TEAM'S_DB", "TEAM'S_SCHEMA"
    with source.engine.begin() as connection:
        connection.execute(
            tables.update()
            .values(table_catalog=database, table_schema=schema)
            .where(tables.c.table_catalog == "TEST_DB", tables.c.table_schema == "PUBLIC")
        )
    source.context.get().upsert("database", database)
    source.context.get().upsert("database_schema", schema)

    results = list(source.yield_life_cycle_data(None))

    assert results[0].left is None
    assert results[0].right.life_cycle.created.timestamp.root == CREATED_MILLISECONDS
