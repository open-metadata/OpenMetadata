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
"""Table DDL on PostgreSQL: typed PostGIS columns, and the per-table fallback when a table can't be reflected."""

import logging
from typing import NamedTuple

import pytest
from sqlalchemy import create_engine, inspect, text
from sqlalchemy.types import TypeEngine
from testcontainers.postgres import PostgresContainer

import metadata.ingestion.source.database.postgres.metadata  # noqa: F401  # pylint: disable=unused-import
from metadata.utils import sqlalchemy_utils

POSTGIS_IMAGE = "postgis/postgis:16-3.4@sha256:44126d872ac91993766c341e369c539e8196614321765d36a6f1bab0419a5fa5"


@pytest.fixture(scope="module")
def postgis_engine():
    with PostgresContainer(POSTGIS_IMAGE, dbname="geo") as container:
        engine = create_engine(container.get_connection_url())
        with engine.begin() as connection:
            connection.execute(text("CREATE EXTENSION IF NOT EXISTS postgis"))
            connection.execute(text("CREATE TABLE public.plain_table (id INTEGER)"))
            connection.execute(text("CREATE TABLE public.typed_geometry (id INTEGER, location geometry(Point,4326))"))
            connection.execute(text("CREATE TABLE public.bare_geometry (id INTEGER, shape geometry)"))
            connection.execute(text("CREATE SCHEMA other"))
            connection.execute(text("CREATE TABLE other.unreflectable (id INTEGER PRIMARY KEY, price money)"))
            connection.execute(
                text(
                    "CREATE TABLE other.referenced ("
                    " id INTEGER PRIMARY KEY, unreflectable_id INTEGER REFERENCES other.unreflectable (id))"
                )
            )
            connection.execute(text("CREATE SCHEMA fallback"))
            connection.execute(text("CREATE TABLE fallback.unreflectable (id INTEGER PRIMARY KEY, price money)"))
            connection.execute(
                text(
                    "CREATE TABLE fallback.referencing ("
                    " other_id INTEGER REFERENCES other.referenced (id),"
                    " unreflectable_id INTEGER REFERENCES fallback.unreflectable (id))"
                )
            )
        yield engine
        engine.dispose()


def test_every_table_in_a_schema_with_typed_geometry_gets_ddl(postgis_engine):
    with postgis_engine.connect() as connection:
        inspector = inspect(connection)
        ddls = {
            name: inspector.get_table_ddl(connection, name, "public") for name in inspector.get_table_names("public")
        }

    assert {name for name, ddl in ddls.items() if ddl} >= {"plain_table", "typed_geometry", "bare_geometry"}
    # Any library that registers its own geometry type renders the modifiers in its own case.
    assert "location geometry(point,4326)" in ddls["typed_geometry"].lower()
    assert "shape geometry" in ddls["bare_geometry"].lower()


class UnbuildableType(TypeEngine):
    """A column type whose construction fails during reflection."""

    def __init__(self, *args, **kwargs):
        raise ValueError("cannot build this type")


class FallbackResult(NamedTuple):
    ddls: dict[tuple[str, str], str]
    warnings: list[str]


@pytest.fixture
def fallback_ddls(postgis_engine, monkeypatch, caplog) -> FallbackResult:
    """Table DDL for the fallback schema, where fallback.unreflectable fails to reflect.

    other.referenced is reached only as a foreign key target, and its own key
    points at a table that also fails.
    """
    caplog.set_level(logging.WARNING, logger=sqlalchemy_utils.logger.name)
    with postgis_engine.connect() as connection:
        monkeypatch.setattr(
            connection.dialect, "ischema_names", {**connection.dialect.ischema_names, "money": UnbuildableType}
        )
        inspector = inspect(connection)
        inspector.get_table_ddl(connection, "referencing", "fallback")
    # Read here: in a test, caplog.records holds only what the test body logged.
    return FallbackResult(inspector.all_table_ddls, [record.getMessage() for record in caplog.records])


def test_the_fallback_keeps_a_foreign_key_to_another_schema(fallback_ddls):
    assert "REFERENCES other.referenced (id)" in fallback_ddls.ddls[("fallback", "referencing")]


def test_the_fallback_leaves_out_only_the_key_to_the_unreflectable_table(fallback_ddls):
    ddl = fallback_ddls.ddls[("fallback", "referencing")]

    assert "REFERENCES fallback.unreflectable" not in ddl
    assert "unreflectable_id INTEGER" in ddl


def test_the_fallback_keeps_ddl_for_the_requested_schema_only(fallback_ddls):
    assert {schema for schema, _ in fallback_ddls.ddls} == {"fallback"}


def test_the_fallback_does_not_report_a_healthy_target_as_unreflectable(fallback_ddls):
    assert not [message for message in fallback_ddls.warnings if "other.referenced" in message]
