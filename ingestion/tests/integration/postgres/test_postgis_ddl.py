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
"""A PostGIS column with type modifiers must not cost its schema its table DDL."""

import pytest
from sqlalchemy import create_engine, inspect, text
from sqlalchemy.types import TypeEngine
from testcontainers.postgres import PostgresContainer

import metadata.ingestion.source.database.postgres.metadata  # noqa: F401  # pylint: disable=unused-import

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
            connection.execute(text("CREATE TABLE other.referenced (id INTEGER PRIMARY KEY)"))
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


def test_the_per_table_fallback_keeps_foreign_keys_to_other_schemas(postgis_engine, monkeypatch):
    with postgis_engine.connect() as connection:
        monkeypatch.setattr(
            connection.dialect, "ischema_names", {**connection.dialect.ischema_names, "money": UnbuildableType}
        )
        inspector = inspect(connection)
        ddl = inspector.get_table_ddl(connection, "referencing", "fallback")

    assert "REFERENCES other.referenced (id)" in ddl
    assert "REFERENCES fallback.unreflectable" not in ddl
    assert "unreflectable_id INTEGER" in ddl
