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
"""Dialect overrides keep the signatures SQLAlchemy 2 calls them with while reflecting table DDL."""

import importlib
from unittest.mock import MagicMock, patch

from sqlalchemy import create_engine, inspect
from sqlalchemy.dialects.oracle.base import OracleDialect
from sqlalchemy.engine.reflection import ObjectKind, ObjectScope
from sqlalchemy_redshift.dialect import RedshiftDialect

from metadata.utils.sqlalchemy_utils import get_all_table_ddls

# Importing the sources installs their dialect overrides.
for _source in ("oracle", "redshift"):
    importlib.import_module(f"metadata.ingestion.source.database.{_source}.metadata")


def test_redshift_multi_columns_passes_the_reflection_scope_through():
    """MetaData.reflect calls get_multi_columns with kind, schema, filter_names and scope."""
    dialect = RedshiftDialect()
    columns = [{"name": "id"}]
    with patch.object(RedshiftDialect, "get_columns", return_value=columns) as get_columns:
        reflected = dict(
            dialect.get_multi_columns(
                MagicMock(),
                schema="owned",
                filter_names=["customers"],
                # ANY/ANY takes filter_names as given, so no name query reaches the mock connection.
                kind=ObjectKind.ANY,
                scope=ObjectScope.ANY,
            )
        )
    assert reflected == {("owned", "customers"): columns}
    assert get_columns.call_args.args[1:] == ("customers",)
    assert get_columns.call_args.kwargs["schema"] == "owned"


def test_oracle_view_names_accept_a_positional_dblink():
    """OracleDialect passes dblink positionally: get_view_names(connection, schema, dblink, **kw)."""
    dialect = OracleDialect()
    connection = MagicMock()
    connection.execute.return_value = [("CUSTOMER_VIEW",)]
    assert dialect.get_view_names(connection, "owned", None, info_cache={}) == ["customer_view"]
    assert dialect.get_mview_names(connection, "owned", None, info_cache={}) == ["customer_view"]


def test_table_ddl_survives_a_dialect_that_lists_unnormalized_names():
    """Oracle lists CUSTOMERS while SQLAlchemy reflects customers; the DDL stays under CUSTOMERS."""
    engine = create_engine("sqlite://")
    with engine.begin() as connection:
        connection.exec_driver_sql("CREATE TABLE customers (id INTEGER PRIMARY KEY, name VARCHAR(20))")
    dialect = engine.dialect
    dialect.get_table_names = lambda connection, schema=None, **kw: ["CUSTOMERS"]
    dialect.normalize_name = str.lower
    with (
        patch("metadata.utils.sqlalchemy_utils.UNNORMALIZED_TABLE_NAME_DIALECTS", {dialect.name}),
        engine.connect() as connection,
    ):
        inspector = inspect(connection)
        get_all_table_ddls(inspector, connection, None, "main")
    assert "CREATE TABLE main.customers" in inspector.all_table_ddls[("main", "CUSTOMERS")]


def test_table_ddl_renders_a_foreign_key_to_a_table_listed_later():
    """ORDERS is reflected first; its foreign key loads CUSTOMERS, so both keep their DDL."""
    engine = create_engine("sqlite://")
    with engine.begin() as connection:
        connection.exec_driver_sql("CREATE TABLE customers (id INTEGER PRIMARY KEY)")
        connection.exec_driver_sql(
            "CREATE TABLE orders (id INTEGER PRIMARY KEY, customer_id INTEGER REFERENCES customers (id))"
        )
    dialect = engine.dialect
    dialect.get_table_names = lambda connection, schema=None, **kw: ["ORDERS", "CUSTOMERS"]
    dialect.normalize_name = str.lower
    with (
        patch("metadata.utils.sqlalchemy_utils.UNNORMALIZED_TABLE_NAME_DIALECTS", {dialect.name}),
        engine.connect() as connection,
    ):
        inspector = inspect(connection)
        get_all_table_ddls(inspector, connection, None, "main")
    assert "REFERENCES main.customers (id)" in inspector.all_table_ddls[("main", "ORDERS")]
    assert "CREATE TABLE main.customers" in inspector.all_table_ddls[("main", "CUSTOMERS")]
