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

from sqlalchemy import text
from sqlalchemy.engine import Engine, reflection
from sqlalchemy.exc import NoReferencedTableError
from sqlalchemy.schema import CreateTable, MetaData, Table

from metadata.utils.logger import ingestion_logger

logger = ingestion_logger()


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


def _rollback(connection) -> None:
    """Roll back an aborted transaction so the connection stays usable.

    Without this, psycopg2 raises InFailedSqlTransaction on every query that
    follows (e.g. get_table_comment).
    """
    try:  # noqa: SIM105
        connection.rollback()
    except Exception:
        pass


def _reflect_schema(inspector, connection, schema_name: str, reflection_options: dict) -> dict[str, Table]:
    """Reflect a schema's tables, keyed by the name the source lists each one by.

    The schema is reflected at once where it can be. One table SQLAlchemy can't
    reflect, such as one with a column type it can't build, fails that call, so
    the tables are then reflected one by one and only that table loses its DDL.
    ADR:2026-12-22-a-table-that-cant-be-reflected-costs-only-its-own-ddl
    """
    if inspector.dialect.name not in UNNORMALIZED_TABLE_NAME_DIALECTS:
        meta = MetaData()
        try:
            meta.reflect(bind=connection, schema=schema_name, **reflection_options)
        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.warning(
                "Failed to reflect schema %s at once, reflecting its tables one by one: %s", schema_name, exc
            )
            _rollback(connection)
        else:
            # Tables of other schemas are only foreign key targets.
            return {table.name: table for table in meta.tables.values() if table.schema == schema_name}
    return _reflect_tables_one_by_one(inspector, connection, schema_name, reflection_options)


def _reflect_tables_one_by_one(inspector, connection, schema_name: str, reflection_options: dict) -> dict[str, Table]:
    """Reflect each table on its own, so one that fails costs no other table its DDL.

    A dialect in UNNORMALIZED_TABLE_NAME_DIALECTS lists names that SQLAlchemy
    can't reflect by, so each table is reflected by its normalized name.
    """
    unnormalized = inspector.dialect.name in UNNORMALIZED_TABLE_NAME_DIALECTS
    meta = MetaData()
    tables: dict[str, Table] = {}
    failed: set[tuple[str | None, str]] = set()
    for listed_name in inspector.get_table_names(schema=schema_name):
        name = inspector.dialect.normalize_name(listed_name) if unnormalized else listed_name
        try:
            tables[listed_name] = _reflect_table(meta, connection, schema_name, name, reflection_options)
        except Exception as exc:
            logger.warning("Failed to get table ddl for %s.%s: %s", schema_name, listed_name, exc)
            failed.add((schema_name, name))
    for table in tables.values():
        _resolve_foreign_keys(table, meta, connection, reflection_options, failed)
    return tables


def _reflect_table(meta: MetaData, connection, schema: str | None, table_name: str, reflection_options: dict) -> Table:
    """Reflect one table into ``meta``, without the tables its foreign keys point at.

    Following a foreign key would reflect the referenced table too, so a table
    pointing at one that can't be reflected would fail with it. Reflecting by
    name, unlike ``MetaData.reflect(only=...)``, doesn't list the whole schema
    for each table. A table that fails is not left in ``meta``.
    """
    try:
        return Table(
            table_name,
            meta,
            schema=schema,
            autoload_with=connection,
            **{**reflection_options, "resolve_fks": False},
        )
    except Exception:
        logger.debug(traceback.format_exc())
        _rollback(connection)
        raise


def _resolve_foreign_keys(table: Table, meta: MetaData, connection, reflection_options: dict, failed: set) -> None:
    """Load the tables ``table``'s foreign keys point at; drop each key whose table won't load.

    Rendering a foreign key needs the referenced table in ``meta``. The per-table
    pass leaves out tables in other schemas, and can't load a table that fails.
    Only the referenced table itself is loaded: its own foreign keys don't matter,
    since only this schema's tables are rendered.
    """
    for constraint in list(table.foreign_key_constraints):
        if _is_resolved(constraint):
            continue
        # No schema means the connection's default one (dialects name the schema of a
        # same-schema target), which is where Table(schema=None) reflects it from.
        schema, table_name, _ = constraint.elements[0]._column_tokens  # pylint: disable=protected-access
        target = (schema, table_name)
        if target not in failed:
            try:
                _reflect_table(meta, connection, schema, table_name, reflection_options)
            except Exception:
                failed.add(target)
        if not _is_resolved(constraint):
            logger.warning(
                "Leaving foreign key %s out of the ddl for %s.%s: %s.%s can't be reflected",
                constraint.name,
                table.schema,
                table.name,
                schema,
                table_name,
            )
            _drop_foreign_key(table, constraint)


def _is_resolved(constraint) -> bool:
    try:
        constraint.referred_table  # noqa: B018
    except NoReferencedTableError:
        return False
    return True


def _drop_foreign_key(table, constraint) -> None:
    table.constraints.discard(constraint)
    for element in constraint.elements:
        element.parent.foreign_keys.discard(element)
        table.foreign_keys.discard(element)


@reflection.cache
def get_all_table_ddls(self, connection, query, schema_name, **kw):  # pylint: disable=unused-argument
    """
    Method to fetch ddl of all available tables
    """
    self.all_table_ddls = {}
    self.current_db = schema_name
    try:
        reflection_options = {name: kw[name] for name in self.dialect.reflection_options if name in kw}
        tables = _reflect_schema(self, connection, schema_name, reflection_options)
    except Exception as exc:
        logger.debug(traceback.format_exc())
        logger.warning("Failed to get table ddls for %s: %s", schema_name, exc)
        _rollback(connection)
        return
    for listed_name, table in tables.items():
        try:
            self.all_table_ddls[(schema_name, listed_name)] = str(CreateTable(table))
        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.warning("Failed to render table ddl for %s.%s: %s", schema_name, listed_name, exc)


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
