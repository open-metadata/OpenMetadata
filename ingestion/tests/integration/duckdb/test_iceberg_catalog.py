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
"""The DuckDB connector against an attached Iceberg REST catalog."""

from unittest.mock import MagicMock

import pytest
from sqlalchemy import inspect, text
from sqlalchemy.exc import DBAPIError

from ingestion.tests.integration.duckdb.conftest import DUCKDB_2
from metadata.generated.schema.entity.data.table import Constraint, DataType
from metadata.generated.schema.entity.services.connections.database.duckDBConnection import (
    DuckDBConnection as DuckDBConnectionConfig,
)
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.ometa.utils import model_str
from metadata.ingestion.source.database.duckdb.connection import DuckDBConnection
from metadata.ingestion.source.database.duckdb.metadata import DuckDBSource

needs_duckdb_2 = pytest.mark.skipif(
    not DUCKDB_2, reason="On Iceberg, DuckDB 1.x has no views, no column comments and no NOT NULL"
)


def lake_connection(endpoint: str, database: str | None = "lake", **catalog) -> dict:
    return {
        "type": "DuckDB",
        "databaseFilePath": ":memory:",
        "database": database,
        "attachedCatalogs": [{"alias": "lake", "catalogType": "Iceberg", "path": "", "endpoint": endpoint, **catalog}],
    }


def lake_inspector(endpoint: str, **catalog):
    config = DuckDBConnectionConfig.model_validate(lake_connection(endpoint, **catalog))
    return inspect(DuckDBConnection(config).client)


@pytest.fixture
def source(iceberg_endpoint) -> DuckDBSource:
    config = {
        "type": "duckdb",
        "serviceName": "lake_duckdb",
        "serviceConnection": {"config": lake_connection(iceberg_endpoint, database=None)},
        "sourceConfig": {"config": {"type": "DatabaseMetadata"}},
    }
    source = DuckDBSource.create(config, MagicMock(spec=OpenMetadata))
    for key, value in (("database_service", "lake_duckdb"), ("database", "lake"), ("database_schema", "sales")):
        source.context.get().upsert(key, value)
    return source


def test_schemas_and_tables_of_the_catalog_are_listed(iceberg_endpoint):
    inspector = lake_inspector(iceberg_endpoint)

    assert inspector.get_schema_names() == ["empty", "sales"]
    assert inspector.get_table_names("sales") == ["orders"]
    assert inspector.get_table_names("empty") == []


def test_columns_are_read_once_the_table_is_loaded(iceberg_endpoint):
    """A freshly attached catalog reports one placeholder column per table until the table is loaded."""
    columns = lake_inspector(iceberg_endpoint).get_columns("orders", "sales")

    assert [column["name"] for column in columns] == ["order_id", "amount", "placed_at", "customer", "note"]


def test_the_catalog_is_one_database_named_after_its_alias(source):
    assert list(source.get_database_names()) == ["lake"]
    assert list(source.get_raw_database_schema_names()) == ["empty", "sales"]
    assert [table.name for table in source.query_table_names_and_types("sales")] == ["orders"]


def test_iceberg_columns_keep_their_types_and_nested_fields(source):
    list(source.get_database_names())
    columns, _, _ = source.get_columns_and_constraints("sales", "orders", "lake", source.inspector)
    by_name = {model_str(column.name): column for column in columns}

    assert by_name["order_id"].dataType == DataType.BIGINT
    assert (by_name["amount"].dataType, by_name["amount"].precision, by_name["amount"].scale) == (
        DataType.DECIMAL,
        15,
        2,
    )
    assert by_name["placed_at"].dataType == DataType.TIMESTAMPZ
    assert by_name["customer"].dataType == DataType.STRUCT
    assert [model_str(child.name) for child in by_name["customer"].children] == ["id", "name", "tags"]


@needs_duckdb_2
def test_not_null_and_column_comments_are_ingested(source):
    list(source.get_database_names())
    columns, _, _ = source.get_columns_and_constraints("sales", "orders", "lake", source.inspector)
    by_name = {model_str(column.name): column for column in columns}

    assert by_name["order_id"].constraint == Constraint.NOT_NULL
    assert model_str(by_name["note"].description) == "Free text"


@needs_duckdb_2
def test_iceberg_views_are_listed_with_their_definition(iceberg_endpoint):
    inspector = lake_inspector(iceberg_endpoint)

    assert inspector.get_view_names("sales") == ["big_orders"]
    assert "amount > 5" in inspector.get_view_definition("big_orders", "sales")
    assert [column["name"] for column in inspector.get_columns("big_orders", "sales")] == ["order_id", "amount"]


def test_tables_can_be_queried_by_schema_and_name(iceberg_endpoint):
    """What the profiler and the sampler rely on: the catalog is the connection's current database."""
    config = DuckDBConnectionConfig.model_validate(lake_connection(iceberg_endpoint))

    with DuckDBConnection(config).client.connect() as conn:
        assert conn.execute(text("SELECT count(*), sum(amount)::VARCHAR FROM sales.orders")).one() == (2, "14.99")


def test_the_catalog_is_attached_read_only(iceberg_endpoint):
    config = DuckDBConnectionConfig.model_validate(lake_connection(iceberg_endpoint))

    with DuckDBConnection(config).client.connect() as conn, pytest.raises(DBAPIError, match="read-only"):
        conn.execute(text("CREATE TABLE sales.should_fail (x INTEGER)"))


def test_oauth2_client_credentials_open_the_catalog(iceberg_endpoint):
    inspector = lake_inspector(
        iceberg_endpoint,
        oauth2ClientId="openmetadata",
        oauth2ClientSecret="not-checked-by-the-fixture",
        oauth2ServerUri=f"{iceberg_endpoint}/v1/oauth/tokens",
    )

    assert inspector.get_table_names("sales") == ["orders"]


def test_a_refused_token_request_does_not_put_the_client_secret_in_the_error(iceberg_endpoint):
    config = DuckDBConnectionConfig.model_validate(
        lake_connection(
            iceberg_endpoint,
            oauth2ClientId="openmetadata",
            oauth2ClientSecret="s3cr3t-value",
            oauth2ServerUri=f"{iceberg_endpoint}/no-such-token-endpoint",
        )
    )

    with pytest.raises(DBAPIError) as error:
        DuckDBConnection(config).client.connect()

    assert "no-such-token-endpoint" in str(error.value)
    assert "s3cr3t-value" not in str(error.value)
