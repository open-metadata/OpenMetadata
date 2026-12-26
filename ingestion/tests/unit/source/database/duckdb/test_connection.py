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
"""DuckDB connection, URL and reflection against real database files."""

import subprocess
import sys

import pytest
from sqlalchemy import inspect, text
from sqlalchemy.engine import make_url
from sqlalchemy.exc import DBAPIError

from ingestion.tests.unit.source.database.duckdb._fixtures import connection_config, engine_for
from metadata.generated.schema.entity.services.connections.database.duckDBConnection import (
    AttachedCatalog,
)
from metadata.generated.schema.entity.services.connections.database.duckDBConnection import (
    DuckDBConnection as DuckDBConnectionConfig,
)
from metadata.ingestion.lineage.models import ConnectionTypeDialectMapper, Dialect
from metadata.ingestion.source.database.duckdb.connection import (
    DuckDBConnection,
    _attach_statement,
    get_connection_url,
    get_database_name,
    get_database_names,
)


def test_files_open_read_only_with_connection_options():
    config = DuckDBConnectionConfig(databaseFilePath="/data/my warehouse.duckdb", connectionOptions={"threads": "2"})

    url = make_url(get_connection_url(config))

    assert url.drivername == "duckdb"
    assert url.database == "/data/my warehouse.duckdb"
    assert dict(url.query) == {"access_mode": "read_only", "threads": "2"}


def test_connection_options_cannot_make_the_file_writable():
    config = DuckDBConnectionConfig(
        databaseFilePath="/data/warehouse.duckdb", connectionOptions={"access_mode": "read_write"}
    )

    assert make_url(get_connection_url(config)).query["access_mode"] == "read_only"


def test_in_memory_database_is_not_opened_read_only():
    config = DuckDBConnectionConfig(databaseFilePath=":memory:")

    assert get_connection_url(config) == "duckdb:///:memory:"


def test_connection_options_reach_duckdb(shop_db):
    with engine_for(shop_db).connect() as conn:
        assert conn.execute(text("SELECT current_setting('threads')")).scalar() == 1
        assert conn.execute(text("SELECT current_setting('access_mode')")).scalar() == "read_only"


def test_ingestion_cannot_write_to_the_file(shop_db):
    with engine_for(shop_db).connect() as conn, pytest.raises(DBAPIError, match="read-only"):
        conn.execute(text("CREATE TABLE should_fail (x INTEGER)"))


def test_other_processes_can_read_the_file_during_ingestion(shop_db):
    """Concurrent workflows (metadata, profiler, lineage) each open the file from their own process."""
    reader = "import duckdb, sys; print(duckdb.connect(sys.argv[1], read_only=True).execute('SELECT 42').fetchone()[0])"
    with engine_for(shop_db).connect() as conn:
        conn.execute(text("SELECT 1"))
        result = subprocess.run(
            [sys.executable, "-c", reader, str(shop_db)], capture_output=True, text=True, check=False, timeout=60
        )

    assert result.returncode == 0, result.stderr
    assert result.stdout.strip() == "42"


def test_database_is_named_after_the_catalog_unless_configured(shop_db):
    engine = engine_for(shop_db)

    assert get_database_name(engine, connection_config(shop_db)) == "shop"
    assert get_database_name(engine, connection_config(shop_db, databaseName="sales")) == "sales"


def test_reflection_ignores_attached_catalogs(shop_db, other_db):
    inspector = inspect(engine_for(shop_db, attach=other_db))

    assert inspector.get_schema_names() == ["analytics", "main"]
    assert inspector.get_table_names("main") == ["customers", "orders"]
    assert inspector.get_view_names("main") == ["customer_totals"]
    assert [column["name"] for column in inspector.get_columns("customers", "main")][:3] == [
        "id",
        "email",
        "balance",
    ]
    assert inspector.get_table_comment("customers", "main") == {"text": "People who bought something"}
    assert inspector.get_pk_constraint("customers", "main")["constrained_columns"] == ["id"]


def test_reflection_accepts_catalog_qualified_schema_names(shop_db):
    inspector = inspect(engine_for(shop_db))

    assert inspector.get_table_names("shop.analytics") == ["daily_revenue"]


def test_columns_carry_nullability_defaults_and_comments(shop_db):
    columns = {column["name"]: column for column in inspect(engine_for(shop_db)).get_columns("customers", "main")}

    assert columns["id"]["nullable"] is False
    assert columns["email"]["nullable"] is True
    assert columns["email"]["comment"] == "Primary contact address"


def test_view_definition_is_the_create_statement(shop_db):
    definition = inspect(engine_for(shop_db)).get_view_definition("customer_totals", "main")

    assert definition.startswith("CREATE VIEW customer_totals AS")
    assert "LEFT JOIN orders" in definition


def test_table_comment(shop_db):
    assert inspect(engine_for(shop_db)).get_table_comment("customers", "main") == {
        "text": "People who bought something"
    }


def test_primary_unique_and_foreign_keys(shop_db):
    inspector = inspect(engine_for(shop_db))

    assert inspector.get_pk_constraint("customers", "main")["constrained_columns"] == ["id"]
    assert [c["column_names"] for c in inspector.get_unique_constraints("customers", "main")] == [["email"]]
    assert inspector.get_foreign_keys("orders", "main") == [
        {
            "name": None,
            "constrained_columns": ["customer_id"],
            "referred_schema": "main",
            "referred_table": "customers",
            "referred_columns": ["id"],
            "options": {},
        }
    ]


def test_constraint_reflection_leaves_the_connection_usable(shop_db):
    with engine_for(shop_db).connect() as conn:
        inspector = inspect(conn)
        for table in ("customers", "orders"):
            inspector.get_pk_constraint(table, "main")
            inspector.get_unique_constraints(table, "main")
            inspector.get_foreign_keys(table, "main")
        assert conn.execute(text("SELECT count(*) FROM orders")).scalar() == 0


def test_lineage_parses_queries_with_the_duckdb_dialect():
    assert ConnectionTypeDialectMapper.dialect_of("DuckDB") == Dialect.DUCKDB


def attached(shop_db, other_db, **overrides) -> DuckDBConnectionConfig:
    return connection_config(shop_db, attachedCatalogs=[{"alias": "other", "path": str(other_db)}], **overrides)


def test_attached_catalogs_are_attached_read_only(shop_db, other_db):
    with DuckDBConnection(attached(shop_db, other_db)).client.connect() as conn:
        assert conn.execute(text("SELECT readonly FROM duckdb_databases() WHERE database_name = 'other'")).scalar()
        assert conn.execute(text("SELECT current_database()")).scalar() == "shop"
        with pytest.raises(DBAPIError, match="read-only"):
            conn.execute(text("CREATE TABLE other.main.should_fail (x INTEGER)"))


def test_database_makes_an_attached_catalog_the_one_reflected(shop_db, other_db):
    inspector = inspect(DuckDBConnection(attached(shop_db, other_db, database="other")).client)

    assert inspector.get_schema_names() == ["main"]
    assert inspector.get_table_names("main") == ["customers", "only_in_other"]
    assert [column["name"] for column in inspector.get_columns("customers", "main")] == ["shadow"]
    assert inspector.get_table_comment("customers", "main") == {"text": "Belongs to another catalog"}


def test_database_naming_the_opened_file_leaves_it_current(shop_db, other_db):
    inspector = inspect(DuckDBConnection(attached(shop_db, other_db, database="shop")).client)

    assert inspector.get_table_names("main") == ["customers", "orders"]


def test_every_pooled_connection_gets_the_attached_catalog(shop_db, other_db):
    engine = DuckDBConnection(attached(shop_db, other_db, database="other")).client

    with engine.connect() as first, engine.connect() as second:
        for conn in (first, second):
            assert conn.execute(text("SELECT count(*) FROM main.only_in_other")).scalar() == 0


def test_databases_are_the_opened_file_then_the_aliases(shop_db, other_db):
    config = attached(shop_db, other_db)
    engine = DuckDBConnection(config).client

    assert get_database_names(engine, config) == ["shop", "other"]
    assert get_database_names(engine, attached(shop_db, other_db, databaseName="sales")) == ["sales", "other"]
    assert get_database_names(engine, attached(shop_db, other_db, database="other")) == ["other"]


def test_the_opened_database_keeps_its_name_while_another_is_current(shop_db, other_db):
    config = attached(shop_db, other_db, database="other")

    assert get_database_name(DuckDBConnection(config).client, config) == "shop"


def test_an_in_memory_database_beside_attached_catalogs_is_not_ingested(other_db):
    config = DuckDBConnectionConfig(
        databaseFilePath=":memory:", attachedCatalogs=[{"alias": "other", "path": str(other_db)}]
    )

    assert get_database_names(DuckDBConnection(config).client, config) == ["other"]


def test_an_alias_cannot_take_the_name_of_the_opened_database(shop_db, other_db):
    config = attached(shop_db, other_db, databaseName="other")

    with pytest.raises(ValueError, match="alias"):
        get_database_names(DuckDBConnection(config).client, config)


def test_an_alias_cannot_take_the_catalog_name_of_the_opened_file(shop_db, other_db):
    config = connection_config(shop_db, attachedCatalogs=[{"alias": "shop", "path": str(other_db)}])

    with pytest.raises(ValueError, match="alias"):
        get_database_names(DuckDBConnection(config).client, config)


def test_database_must_be_one_of_the_databases(shop_db, other_db):
    config = attached(shop_db, other_db, database="elsewhere")

    with pytest.raises(ValueError, match="elsewhere"):
        get_database_names(DuckDBConnection(config).client, config)


def test_an_alias_must_be_an_identifier(shop_db, other_db):
    with pytest.raises(ValueError, match="alias"):
        connection_config(shop_db, attachedCatalogs=[{"alias": 'o" (READ_WRITE); --', "path": str(other_db)}])


def test_a_quote_in_an_attached_path_stays_inside_its_literal(shop_db, tmp_path):
    path = tmp_path / "it's.duckdb"
    config = connection_config(shop_db, attachedCatalogs=[{"alias": "quoted", "path": str(path)}])

    with pytest.raises(DBAPIError, match=r"it's\.duckdb"):
        DuckDBConnection(config).client.connect()


class RecordingConnection:
    def __init__(self):
        self.calls = []

    def execute(self, statement, parameters=None):
        self.calls.append((statement, parameters))


def test_iceberg_credentials_are_bound_not_written_into_a_statement():
    catalog = AttachedCatalog.model_validate(
        {
            "alias": "lake",
            "catalogType": "Iceberg",
            "path": "warehouse",
            "endpoint": "http://catalog:8181/catalog",
            "oauth2ClientId": "openmetadata",
            "oauth2ClientSecret": "s3cr3t",
            "oauth2ServerUri": "http://idp/token",
        }
    )
    connection = RecordingConnection()

    attach = _attach_statement(catalog, connection)

    assert connection.calls == [
        (
            "CREATE OR REPLACE TEMPORARY SECRET openmetadata_lake "
            "(TYPE iceberg, CLIENT_ID ?, CLIENT_SECRET ?, OAUTH2_SERVER_URI ?)",
            ["openmetadata", "s3cr3t", "http://idp/token"],
        )
    ]
    assert attach == (
        "ATTACH IF NOT EXISTS 'warehouse' AS \"lake\" "
        "(TYPE iceberg, ENDPOINT 'http://catalog:8181/catalog', SECRET openmetadata_lake, READ_ONLY)"
    )


def test_an_iceberg_catalog_without_credentials_attaches_without_authorization():
    catalog = AttachedCatalog.model_validate(
        {"alias": "lake", "catalogType": "Iceberg", "path": "", "endpoint": "http://catalog:8181"}
    )
    connection = RecordingConnection()

    assert _attach_statement(catalog, connection) == (
        "ATTACH IF NOT EXISTS '' AS \"lake\" "
        "(TYPE iceberg, ENDPOINT 'http://catalog:8181', AUTHORIZATION_TYPE 'none', READ_ONLY)"
    )
    assert connection.calls == []


def test_an_iceberg_catalog_needs_an_endpoint():
    catalog = AttachedCatalog.model_validate({"alias": "lake", "catalogType": "Iceberg", "path": "warehouse"})

    with pytest.raises(ValueError, match="endpoint"):
        _attach_statement(catalog, RecordingConnection())
