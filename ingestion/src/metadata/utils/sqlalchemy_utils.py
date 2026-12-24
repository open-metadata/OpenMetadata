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

# pylint: disable=protected-access
"""
Module for sqlalchemy dialect utils
"""

import traceback
from collections.abc import Mapping

from sqlalchemy import text
from sqlalchemy.engine import Dialect, Engine, reflection
from sqlalchemy.exc import ProgrammingError
from sqlalchemy.schema import CreateTable, MetaData, Table
from sqlalchemy.sql import ClauseElement

from metadata.utils.logger import ingestion_logger

logger = ingestion_logger()


def compile_literal_sql(
    statement: ClauseElement, dialect: Dialect, *, schema_translate_map: Mapping[str | None, str | None] | None = None
) -> str:
    """Render source-dialect SQL for inspection or reuse as a SQL fragment."""
    sql = str(
        statement.compile(
            dialect=dialect,
            schema_translate_map=schema_translate_map,
            render_schema_translate=schema_translate_map is not None,
            compile_kwargs={"literal_binds": True},
        )
    )
    # The returned SQL is independent of the DBAPI's percent-based parameter style.
    if dialect.paramstyle in {"format", "pyformat"}:
        sql = sql.replace("%%", "%")
    return sql


@reflection.cache
def get_all_table_comments(self, connection, query):
    """
    Method to fetch comment of all available tables
    """
    self.all_table_comments: dict[tuple[str, str], str] = {}
    self.current_db: str = connection.engine.url.database
    result = connection.execute(text(query) if isinstance(query, str) else query)
    for table in result:
        table_dict = {k.lower(): v for k, v in dict(table._mapping).items()}
        self.all_table_comments[(table_dict["table_name"], table_dict["schema"])] = table_dict["table_comment"]


def get_table_comment_wrapper(self, connection, query, table_name, schema=None):
    if not hasattr(self, "all_table_comments") or self.current_db != connection.engine.url.database:
        self.get_all_table_comments(connection, query)
    return {"text": self.all_table_comments.get((table_name, schema))}


@reflection.cache
def get_all_table_owners(self, connection, query, schema_name, **kw):  # pylint: disable=unused-argument
    """
    Method to fetch owners of all available tables
    """
    self.all_table_owners: dict[tuple[str, str], str] = {}
    result = connection.execute(text(query) if isinstance(query, str) else query)
    for table in result:
        self.all_table_owners[(table[0], table[1])] = table[2]


def get_table_owner_wrapper(self, connection, query, table_name, schema=None, **kw):  # pylint: disable=unused-argument
    if not hasattr(self, "all_table_owners"):
        self.get_all_table_owners(connection, query, schema)
    return self.all_table_owners.get((schema, table_name), "")


@reflection.cache
def get_all_view_definitions(self, connection, query):
    """
    Method to fetch view definition of all available views
    """
    self.all_view_definitions: dict[tuple[str, str], str] = {}
    self.current_db: str = connection.engine.url.database  # type: ignore
    result = connection.execute(text(query) if isinstance(query, str) else query)
    for view in result:
        if hasattr(view, "view_def") and hasattr(view, "schema"):
            self.all_view_definitions[(view.view_name, view.schema)] = view.view_def
        elif hasattr(view, "VIEW_DEF") and hasattr(view, "SCHEMA"):
            self.all_view_definitions[(view.VIEW_NAME, view.SCHEMA)] = view.VIEW_DEF


def get_view_definition_wrapper(self, connection, query, table_name, schema=None):
    if not hasattr(self, "all_view_definitions") or self.current_db != connection.engine.url.database:
        self.get_all_view_definitions(connection, query)
    return self.all_view_definitions.get((table_name, schema), "")


def get_schema_descriptions(engine: Engine, query: str):
    with engine.connect() as conn:
        results = conn.execute(text(query)).all()
    schema_desc_map = {}
    for row in results:
        schema_desc_map[row.schema_name] = row.comment
    return schema_desc_map


def is_complex_type(col_type: str):
    return (
        col_type.lower().startswith("array")
        or col_type.lower().startswith("map")
        or col_type.lower().startswith("struct")
        or col_type.lower().startswith("row")
    )


def get_display_datatype(
    col_type: str,
    char_len: int | None,
    precision: int | None,
    scale: int | None,
):
    if char_len or (precision is not None and scale is None):
        length = char_len or scale
        return f"{col_type}({str(length)})"  # noqa: RUF010
    if scale is not None and precision is not None:
        return f"{col_type}({str(precision)},{str(scale)})"  # noqa: RUF010
    return col_type


def convert_numpy_to_list(data):
    """
    Recursively converts numpy arrays to lists in a nested data structure.
    """
    import numpy as np  # pylint: disable=import-outside-toplevel

    if isinstance(data, np.ndarray):
        return data.tolist()
    if isinstance(data, list):
        return [convert_numpy_to_list(item) for item in data]
    if isinstance(data, dict):
        return {key: convert_numpy_to_list(value) for key, value in data.items()}
    return data


# Dialects whose get_table_names lists names SQLAlchemy has not normalized (Oracle's CUSTOMERS).
# ADR:2026-12-21-table-ddl-is-keyed-by-the-name-the-source-lists
UNNORMALIZED_TABLE_NAME_DIALECTS: set[str] = set()


@reflection.cache
def get_all_table_ddls(self, connection, query, schema_name, **kw):  # pylint: disable=unused-argument
    """
    Method to fetch ddl of all available tables
    """
    try:
        self.all_table_ddls: dict[tuple[str, str], str] = {}
        self.current_db: str = schema_name
        meta = MetaData()
        reflection_options = {name: kw[name] for name in self.dialect.reflection_options if name in kw}
        if self.dialect.name in UNNORMALIZED_TABLE_NAME_DIALECTS:
            # MetaData.reflect needs normalized names from get_table_names. A dialect that lists
            # dictionary names instead (Oracle's CUSTOMERS, not customers) reflects each table by
            # its normalized name, and keeps its DDL under the listed name the source looks it up by.
            for name in self.get_table_names(schema_name):
                table = Table(
                    self.dialect.normalize_name(name),
                    meta,
                    schema=schema_name,
                    autoload_with=connection,
                    # Loads each foreign key's target too, so CreateTable can render the reference.
                    **reflection_options,
                )
                self.all_table_ddls[(schema_name, name)] = str(CreateTable(table))
            return
        meta.reflect(bind=connection, schema=schema_name, **reflection_options)
        for table in meta.sorted_tables or []:
            self.all_table_ddls[(table.schema, table.name)] = str(CreateTable(table))
    except Exception as exc:
        logger.debug(traceback.format_exc())
        logger.warning("Failed to get table ddls for %s: %s", schema_name, exc)
        # Roll back the aborted transaction so the connection remains usable
        # for subsequent queries (e.g. get_table_comment). Without this,
        # psycopg2 raises InFailedSqlTransaction on every query that follows.
        if isinstance(exc, ProgrammingError):
            try:  # noqa: SIM105
                connection.rollback()
            except Exception:
                pass
        try:  # noqa: SIM105
            connection.rollback()
        except Exception:
            pass


def get_table_ddl_wrapper(self, connection, query, table_name, schema=None, **kw):  # pylint: disable=unused-argument
    if not hasattr(self, "all_table_ddls") or self.current_db != schema:
        self.get_all_table_ddls(connection, query, schema)
    return self.all_table_ddls.get((schema, table_name))


def get_table_ddl(self, connection, table_name, schema=None, **kw):  # pylint: disable=unused-argument
    return get_table_ddl_wrapper(
        self,
        connection=connection,
        query=None,
        table_name=table_name,
        schema=schema,
    )


@reflection.cache
def get_schema_comment_results(self, connection, query, database, schema=None):
    """
    Method to fetch comment of all available schemas
    """
    self.schema_comment_result: dict[str, str] = {}
    self.current_db: str = database
    result = connection.execute(text(query) if isinstance(query, str) else query).fetchall()
    self.schema_comment_result[schema] = result


@reflection.cache
def get_table_comment_results(self, connection, query, database, table_name, schema=None):
    """
    Method to fetch comment of all available tables
    """
    self.table_comment_result: dict[tuple[str, str], str] = {}
    self.current_db: str = database
    result = connection.execute(text(query) if isinstance(query, str) else query).fetchall()
    self.table_comment_result[(table_name, schema)] = result


def get_table_comment_result_wrapper(self, connection, query, database, table_name, schema=None):
    if (
        not hasattr(self, "table_comment_result")
        or self.table_comment_result.get((table_name, schema)) is None
        or self.current_db != database
    ):
        self.get_table_comment_results(connection, query, database, table_name, schema)
    return self.table_comment_result.get((table_name, schema))


def get_schema_comment_result_wrapper(self, connection, query, database, schema=None):
    if (
        not hasattr(self, "schema_comment_result")
        or self.schema_comment_result.get((schema)) is None  # noqa: UP034
        or self.current_db != database
    ):
        self.get_schema_comment_results(connection, query, database, schema)
    return self.schema_comment_result.get((schema))  # noqa: UP034
