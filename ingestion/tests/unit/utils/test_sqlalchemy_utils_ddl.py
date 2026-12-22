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
"""One table that can't be reflected or rendered must not cost its schema every other DDL."""

import logging

import pytest
from sqlalchemy import create_engine, inspect, text
from sqlalchemy.types import TypeEngine

from metadata.utils import sqlalchemy_utils
from metadata.utils.sqlalchemy_utils import get_all_table_ddls


class UnbuildableType(TypeEngine):
    """A column type whose construction fails during reflection."""

    def __init__(self, *args, **kwargs):
        raise ValueError("cannot build this type")


@pytest.fixture
def connection(monkeypatch):
    """A SQLite schema with tables my_table_a and my_table_c around an unreflectable my_table_b."""
    engine = create_engine("sqlite://")
    monkeypatch.setattr(
        engine.dialect, "ischema_names", {**engine.dialect.ischema_names, "UNBUILDABLE": UnbuildableType}
    )
    with engine.connect() as connection:
        connection.execute(text("CREATE TABLE my_table_a (my_column INTEGER)"))
        connection.execute(text("CREATE TABLE my_table_b (my_column UNBUILDABLE)"))
        connection.execute(text("CREATE TABLE my_table_c (my_column INTEGER)"))
        connection.commit()
        yield connection
    engine.dispose()


@pytest.fixture
def warnings_logged(caplog):
    caplog.set_level(logging.WARNING, logger=sqlalchemy_utils.logger.name)
    return caplog


def table_ddls(connection) -> dict[str, str]:
    inspector = inspect(connection)
    get_all_table_ddls(inspector, connection, None, "main")
    return {name: ddl for (_, name), ddl in inspector.all_table_ddls.items()}


def test_an_unreflectable_table_does_not_cost_the_others_their_ddl(connection, warnings_logged):
    ddls = table_ddls(connection)

    assert sorted(ddls) == ["my_table_a", "my_table_c"]
    assert "CREATE TABLE main.my_table_a" in ddls["my_table_a"]
    assert any("main.my_table_b" in record.getMessage() for record in warnings_logged.records)


def test_a_table_referencing_an_unreflectable_table_keeps_its_ddl(connection):
    connection.execute(text("CREATE TABLE my_table_a_ref (my_column INTEGER PRIMARY KEY)"))
    connection.execute(text("CREATE TABLE my_table_b_ref (my_column INTEGER PRIMARY KEY, my_shape UNBUILDABLE)"))
    connection.execute(
        text(
            "CREATE TABLE my_table_d (my_a INTEGER REFERENCES my_table_a_ref (my_column),"
            " my_b INTEGER REFERENCES my_table_b_ref (my_column))"
        )
    )

    ddl = table_ddls(connection)["my_table_d"]

    assert "REFERENCES main.my_table_a_ref (my_column)" in ddl
    assert "my_table_b_ref" not in ddl


def test_the_connection_stays_usable_after_a_reflection_failure(connection):
    table_ddls(connection)

    assert connection.execute(text("SELECT count(*) FROM my_table_a")).scalar() == 0


def test_a_table_that_fails_to_render_does_not_block_the_rest(connection, monkeypatch, warnings_logged):
    connection.execute(text("DROP TABLE my_table_b"))
    render = sqlalchemy_utils.CreateTable

    def failing_render(table):
        if table.name == "my_table_a":
            raise ValueError("cannot render this table")
        return render(table)

    monkeypatch.setattr(sqlalchemy_utils, "CreateTable", failing_render)

    assert sorted(table_ddls(connection)) == ["my_table_c"]
    assert any("main.my_table_a" in record.getMessage() for record in warnings_logged.records)


def test_a_clean_schema_reflects_at_once_without_warnings(connection, warnings_logged):
    connection.execute(text("DROP TABLE my_table_b"))

    assert sorted(table_ddls(connection)) == ["my_table_a", "my_table_c"]
    assert not warnings_logged.records


def test_reflecting_table_by_table_does_not_list_the_schema_per_table(connection, monkeypatch):
    """Listing the schema for each table would cost a large schema a quadratic number of queries."""
    list_tables = connection.dialect.get_table_names
    calls = []

    def counting_list_tables(*args, **kwargs):
        calls.append(args)
        return list_tables(*args, **kwargs)

    monkeypatch.setattr(connection.dialect, "get_table_names", counting_list_tables)
    table_ddls(connection)
    calls_for_three_tables = len(calls)
    for number in range(5):
        connection.execute(text(f"CREATE TABLE my_table_extra_{number} (my_column INTEGER)"))
    calls.clear()

    assert len(table_ddls(connection)) == 7
    assert len(calls) == calls_for_three_tables
