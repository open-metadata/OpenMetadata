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
"""Databricks legacy source module"""

import json
import re
import traceback
from collections.abc import Iterable
from copy import deepcopy
from typing import TYPE_CHECKING, Any, NamedTuple, cast

from sqlalchemy import exc, text, types, util
from sqlalchemy.engine import Connection, reflection
from sqlalchemy.engine.reflection import Inspector
from sqlalchemy.exc import DatabaseError
from sqlalchemy.sql.sqltypes import String

from databricks.sqlalchemy.base import DatabricksDialect
from metadata.generated.schema.entity.data.database import Database
from metadata.generated.schema.entity.data.databaseSchema import DatabaseSchema
from metadata.generated.schema.entity.data.table import Column, Table, TableType
from metadata.generated.schema.entity.services.connections.database.databricksConnection import (
    DatabricksConnection,
)
from metadata.generated.schema.entity.services.ingestionPipelines.status import (
    StackTraceError,
)
from metadata.generated.schema.metadataIngestion.workflow import (
    Source as WorkflowSource,
)
from metadata.generated.schema.type.basic import Markdown
from metadata.generated.schema.type.entityReferenceList import EntityReferenceList
from metadata.ingestion.api.models import Either
from metadata.ingestion.api.steps import InvalidSourceException
from metadata.ingestion.connections.session import create_and_bind_thread_safe_session
from metadata.ingestion.models.ometa_classification import OMetaTagAndClassification
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.progress.modes import TotalsDeclarer
from metadata.ingestion.source.connections import get_connection
from metadata.ingestion.source.database.column_type_parser import create_sqlalchemy_type
from metadata.ingestion.source.database.common_db_source import (
    CommonDbSourceService,
    TableNameAndType,
)
from metadata.ingestion.source.database.databricks.models import (
    ColumnDescriptions,
    DescribeJsonPayload,
    DescribeJsonType,
    NestedDescriptions,
    NestedFieldPath,
)
from metadata.ingestion.source.database.databricks.ownership import (
    DatabricksOwnerResolver,
)
from metadata.ingestion.source.database.databricks.queries import (
    DATABRICKS_DDL,
    DATABRICKS_GET_ALL_SCHEMAS,
    DATABRICKS_GET_CATALOGS,
    DATABRICKS_GET_CATALOGS_TAGS,
    DATABRICKS_GET_COLUMN_TAGS,
    DATABRICKS_GET_COLUMN_TYPE,
    DATABRICKS_GET_SCHEMA_COMMENTS,
    DATABRICKS_GET_SCHEMA_TAGS,
    DATABRICKS_GET_TABLE_COMMENTS,
    DATABRICKS_GET_TABLE_DESCRIBE_JSON,
    DATABRICKS_GET_TABLE_TAGS,
    DATABRICKS_GET_TABLE_TYPES,
    DATABRICKS_VIEW_DEFINITIONS,
)
from metadata.ingestion.source.database.databricks.tags import TagMappingConfig, map_databricks_tag
from metadata.ingestion.source.database.external_table_lineage_mixin import (
    ExternalTableLineageMixin,
)
from metadata.ingestion.source.database.multi_db_source import MultiDBSource
from metadata.profiler.orm.types.databricks import databricks_variant_type
from metadata.utils import fqn
from metadata.utils.constants import DEFAULT_DATABASE
from metadata.utils.filters import filter_by_database
from metadata.utils.logger import ingestion_logger
from metadata.utils.sqlalchemy_utils import (
    get_all_view_definitions,
    get_schema_comment_result_wrapper,
    get_schema_comment_results,
    get_table_comment_result_wrapper,
    get_table_comment_results,
    get_view_definition_wrapper,
)

if TYPE_CHECKING:
    from metadata.ingestion.source.database.databricks.connection import (
        DatabricksConnection as DatabricksConnectionHandler,
    )


logger = ingestion_logger()

DATABRICKS_TAG = "DATABRICKS TAG"
DATABRICKS_TAG_CLASSIFICATION = "DATABRICKS TAG CLASSIFICATION"
DATABRICKS_VALUELESS_CLASSIFICATION = "DATABRICKS_TAGS"
DATABRICKS_VALUELESS_CLASSIFICATION_DESCRIPTION = "Databricks tags ingested as key-only (no associated value)."
DATABRICKS_TAG_MAPPING = TagMappingConfig(
    classification_description=DATABRICKS_TAG_CLASSIFICATION,
    tag_description=DATABRICKS_TAG,
    valueless_classification=DATABRICKS_VALUELESS_CLASSIFICATION,
    valueless_description=DATABRICKS_VALUELESS_CLASSIFICATION_DESCRIPTION,
)

# Keys for the bounded, per-connection caches stored on ``connection.info``.
# Scoping to the connection (one per thread, see CommonDbSourceService.connection)
# keeps the size-1 caches thread-safe instead of sharing them on the engine-wide
# dialect object.
_DESCRIBE_JSON_CACHE_KEY = "databricks_describe_json"
_DESCRIBE_JSON_SUPPORTED_KEY = "databricks_describe_json_supported"
_TABLE_INFO_CACHE_KEY = "databricks_table_info"


def _quote_identifier(identifier: str) -> str:
    """Quote one Databricks identifier without interpreting dots as separators."""
    escaped_identifier = identifier.replace("`", "``")
    return f"`{escaped_identifier}`"


def _qualified_identifier(*identifiers: str | None) -> str:
    """Build a safely quoted Databricks identifier from individual name parts."""
    return ".".join(_quote_identifier(identifier) for identifier in identifiers if identifier is not None)


def _format_identifier_query(query: str, **identifiers: str) -> str:
    """Format a query using only dialect-quoted identifier substitutions."""
    return query.format(**{name: _quote_identifier(value) for name, value in identifiers.items()})


class STRUCT(String):
    #  This class is added to support STRUCT datatype
    """The SQL STRUCT type."""

    __visit_name__ = "STRUCT"


class ARRAY(String):
    #  This class is added to support ARRAY datatype
    """The SQL ARRAY type."""

    __visit_name__ = "ARRAY"


class MAP(String):
    #  This class is added to support MAP datatype
    """The SQL MAP type."""

    __visit_name__ = "MAP"


_type_map = {
    "boolean": types.Boolean,
    "tinyint": types.SmallInteger,
    "smallint": types.SmallInteger,
    "int": types.Integer,
    "bigint": types.BigInteger,
    "float": types.Float,
    "double": types.Float,
    "string": types.String,
    "varchar": types.String,
    "char": types.String,
    "date": types.Date,
    "timestamp": types.DateTime,
    "decimal": types.Numeric,
    "binary": create_sqlalchemy_type("BINARY"),
    "struct": STRUCT,
    "array": ARRAY,
    "map": MAP,
    "void": create_sqlalchemy_type("VOID"),
    "interval": create_sqlalchemy_type("INTERVAL"),
    "uniontype": types.String,
    "variant": databricks_variant_type,
}


def _resolve_column_type(type_name: str):
    column_type = _type_map[type_name]
    return column_type if isinstance(column_type, type) else column_type()


def _fetch_nested_descriptions_via_describe_json(
    connection: Connection,
    db_name: str | None,
    schema: str | None,
    table_name: str,
) -> ColumnDescriptions:
    """Run ``DESCRIBE TABLE EXTENDED <fqn> AS JSON`` and return a per-column
    map of ``{field_path_tuple: comment}``.

    ``DESCRIBE ... AS JSON`` is supported on Databricks Runtime 16.2+ and
    returns a structured payload with ``columns[].type.fields[].comment`` on
    nested struct fields — the only SQL path that exposes nested COMMENTs
    (Spark's regular ``simpleString`` output strips them).

    Returns an empty dict on any failure (older runtime, JSON parse error,
    schema variation, or missing db/schema) so the caller cleanly degrades
    to top-level-only descriptions.
    """
    if not db_name or not schema:
        return {}
    query = _format_identifier_query(
        DATABRICKS_GET_TABLE_DESCRIBE_JSON,
        database_name=db_name,
        schema_name=schema,
        table_name=table_name,
    )
    try:
        result = connection.execute(text(query)).fetchone()
        if not result or not result[0]:
            return {}
        payload = json.loads(result[0])
    except Exception as err:  # pylint: disable=broad-except
        logger.debug(f"DESCRIBE AS JSON unavailable or unparseable for {db_name}.{schema}.{table_name}: {err}")
        return {}

    return _build_column_descriptions_map(payload)


def _collect_descriptions_from_payload(
    payload: DescribeJsonPayload,
) -> ColumnDescriptions:
    """From a parsed AS JSON payload, return ``{column_name: {path: comment}}``
    for every top-level column whose type contains commented nested fields."""
    result: ColumnDescriptions = {}
    for col in payload.columns:
        if not col.name:
            continue
        descriptions: NestedDescriptions = {}
        _collect_nested_descriptions(col.type, [], descriptions)
        if descriptions:
            result[col.name] = descriptions
    return result


def _build_column_descriptions_map(
    payload: object,
) -> ColumnDescriptions:
    """Validate a raw JSON-decoded AS JSON payload and extract nested-field
    descriptions. On any validation failure (older runtime, schema variation,
    malformed JSON) returns an empty dict so the caller cleanly degrades to
    top-level-only descriptions."""
    try:
        validated = DescribeJsonPayload.model_validate(payload)
    except Exception:  # pylint: disable=broad-except
        return {}
    return _collect_descriptions_from_payload(validated)


def _collect_nested_descriptions(
    type_node: DescribeJsonType | None,
    path: list[str],
    descriptions: NestedDescriptions,
) -> None:
    """Walk a JSON ``type`` node, collecting comments from struct fields.

    OM does not surface map values as named children, so map types are not
    descended. Array wrappers do not add a path level — children of an
    ``array<struct<...>>`` column are the struct's fields directly."""
    if type_node is None or not type_node.name:
        return
    type_name = type_node.name.lower()
    if type_name == "struct":
        for field in type_node.fields or []:
            if not field.name:
                continue
            field_path = path + [field.name]
            if field.comment:
                descriptions[tuple(field_path)] = field.comment
            _collect_nested_descriptions(field.type, field_path, descriptions)
    elif type_name == "array":
        _collect_nested_descriptions(type_node.element_type, path, descriptions)


def _apply_nested_descriptions(
    column: "Column",
    descriptions: NestedDescriptions,
    path: NestedFieldPath,
) -> None:
    """Walk a parsed Column tree and assign descriptions from a path-keyed
    map. Path matches struct-field-name nesting; arrays do not add a level
    (children of an array column are the struct's fields)."""
    if not column.children:
        return
    for child in column.children:
        child_name = child.name.root if hasattr(child.name, "root") else str(child.name)
        child_path = path + (child_name,)
        if not child.description and child_path in descriptions:
            child.description = Markdown(root=descriptions[child_path])
        _apply_nested_descriptions(child, descriptions, child_path)


# AS JSON renders timestamps as timestamp_ltz/ntz; the legacy text DESCRIBE
# (and _type_map) only know "timestamp", so normalise to keep both paths equal.
_JSON_TYPE_NORMALIZATION = {
    "timestamp_ltz": "timestamp",
    "timestamp_ntz": "timestamp",
}


def _json_type_to_sql_string(type_node: DescribeJsonType | None) -> str:
    """Render a ``DESCRIBE ... AS JSON`` type node as the SQL type string the
    legacy column parser already consumes (``decimal(10,2)``, ``struct<a:int>``,
    ``array<...>``, ``map<k,v>``) so the AS JSON path reuses the existing, tested
    type handling. Returns ``""`` for an unusable node so the caller skips the
    column — matching the legacy path's behaviour for unparseable types."""
    if type_node is None or not type_node.name:
        return ""
    name = type_node.name.lower()
    name = _JSON_TYPE_NORMALIZATION.get(name, name)
    if name == "struct":
        fields = []
        for field in type_node.fields or []:
            field_type = _json_type_to_sql_string(field.type)
            if field.name and field_type:
                fields.append(f"{field.name}:{field_type}")
        return f"struct<{','.join(fields)}>"
    if name == "array":
        element = _json_type_to_sql_string(type_node.element_type)
        # An array whose element type is missing/unusable can't be rendered as a
        # valid type — return "" so the caller skips the column (same as the
        # legacy path for unparseable types) instead of emitting "array<>".
        return f"array<{element}>" if element else ""
    if name == "map":
        key = _json_type_to_sql_string(type_node.key_type)
        value = _json_type_to_sql_string(type_node.value_type)
        return f"map<{key},{value}>" if key and value else ""
    if name == "decimal" and type_node.precision is not None:
        if type_node.scale is not None:
            return f"decimal({type_node.precision},{type_node.scale})"
        return f"decimal({type_node.precision})"
    if name in {"varchar", "char"} and type_node.length is not None:
        return f"{name}({type_node.length})"
    return name


def _fetch_table_describe_json(
    self,
    connection: Connection,
    db_name: str | None,
    schema: str | None,
    table_name: str,
) -> DescribeJsonPayload | None:
    """Run ``DESCRIBE TABLE EXTENDED <fqn> AS JSON`` once per table — one
    round-trip that yields columns, comment, owner, location and view
    definition. The parsed payload is held in a size-1 cache: ``get_columns``,
    ``get_view_definition``, ``get_table_description`` and ``get_owner_ref`` all
    run consecutively within one ``yield_table``, so the current table's payload
    is reused by all four, then evicted when the next table is fetched — it is
    never accumulated across the run.

    Returns ``None`` on any failure (older runtime without ``AS JSON``, JSON or
    validation error, missing db/schema) so callers fall back to the legacy
    per-statement ``DESCRIBE`` path. State lives on ``connection.info`` so it is
    scoped to the current thread's connection (the source hands each thread its
    own connection) rather than the engine-shared dialect. After the first
    ``AS JSON`` query errors, the ``supported`` flag short-circuits every later
    table on that connection so a Databricks Runtime < 16.2 pays no repeated
    failed-query cost."""
    info = connection.info
    if info.get(_DESCRIBE_JSON_SUPPORTED_KEY) is False:
        return None
    if not db_name or not schema:
        return None
    cache_key = (db_name, schema, table_name)
    cached = info.get(_DESCRIBE_JSON_CACHE_KEY)
    if isinstance(cached, dict) and cache_key in cached:
        return cached[cache_key]
    query = _format_identifier_query(
        DATABRICKS_GET_TABLE_DESCRIBE_JSON,
        database_name=db_name,
        schema_name=schema,
        table_name=table_name,
    )
    try:
        result = connection.execute(text(query)).fetchone()
    except Exception as err:  # pylint: disable=broad-except
        # The query itself erroring is the "older runtime / unsupported" signal.
        logger.debug(f"DESCRIBE AS JSON unsupported for {db_name}.{schema}.{table_name}: {err}")
        info[_DESCRIBE_JSON_SUPPORTED_KEY] = False
        return None
    info[_DESCRIBE_JSON_SUPPORTED_KEY] = True
    payload = None
    try:
        if result and result[0]:
            payload = DescribeJsonPayload.model_validate(json.loads(result[0]))
    except Exception as err:  # pylint: disable=broad-except
        # Supported runtime, but this table's payload is unusable — fall back
        # for this table only without disabling AS JSON for the whole run.
        logger.debug(f"DESCRIBE AS JSON unparseable for {db_name}.{schema}.{table_name}: {err}")
    # Size-1: replace, don't accumulate — the previous table's payload is dead.
    info[_DESCRIBE_JSON_CACHE_KEY] = {cache_key: payload}
    return payload


# This method is from hive dialect originally but
# is overridden to optimize DESCRIBE query execution
def _get_table_columns(self, connection, table_name, schema, db_name):
    full_table = table_name
    if schema:
        full_table = schema + "." + table_name
    # TODO using TGetColumnsReq hangs after sending TFetchResultsReq.
    # Using DESCRIBE works but is uglier.
    try:
        # This needs the table name to be unescaped (no backticks).
        query = _format_identifier_query(
            DATABRICKS_GET_TABLE_COMMENTS,
            database_name=db_name,
            schema_name=schema,
            table_name=table_name,
        )
        rows = get_table_comment_result(
            self,
            connection=connection,
            query=query,
            database=db_name,
            table_name=table_name,
            schema=schema,
        )

    except exc.OperationalError as e:
        # Does the table exist?
        regex_fmt = r"TExecuteStatementResp.*SemanticException.*Table not found {}"
        regex = regex_fmt.format(re.escape(full_table))
        if re.search(regex, e.args[0]):
            raise exc.NoSuchTableError(full_table)  # noqa: B904
        else:  # noqa: RET506
            raise
    else:
        # Hive is stupid: this is what I get from DESCRIBE some_schema.does_not_exist
        regex = r"Table .* does not exist"
        if len(rows) == 1 and re.match(regex, rows[0].col_name):
            raise exc.NoSuchTableError(full_table)
        return rows


def _get_column_rows(self, connection, table_name, schema, db_name):
    # get columns and strip whitespace
    table_columns = _get_table_columns(  # pylint: disable=protected-access
        self, connection, table_name, schema, db_name
    )
    column_rows = [[col.strip() if col else None for col in row] for row in table_columns]
    # Filter out empty rows and comment
    return [row for row in column_rows if row[0] and row[0] != "# col_name"]


def _columns_from_describe_json(payload: DescribeJsonPayload):
    """Build SQLAlchemy column dicts from an AS JSON payload — the same shape the
    legacy text-DESCRIBE path produces, so all downstream column processing is
    shared between the two paths."""
    nested_by_column = _collect_descriptions_from_payload(payload)
    result = []
    for col in payload.columns:
        if not col.name:
            continue
        raw_col_type = _json_type_to_sql_string(col.type)
        type_match = re.search(r"^\w+", raw_col_type)
        if type_match is None:
            logger.warning(f"Skipping column '{col.name}': unparseable type '{raw_col_type}'")
            continue
        col_type = type_match.group(0)
        try:
            coltype = _resolve_column_type(col_type)
        except KeyError:
            util.warn(f"Did not recognize type '{col_type}' of column '{col.name}'")
            coltype = types.NullType
        col_info = {
            "name": col.name,
            "type": coltype,
            "nullable": True,
            "default": None,
            "comment": col.comment,
            "system_data_type": raw_col_type,
            "ordinal_position": len(result),
        }
        if col_type in {"array", "struct", "map"}:
            col_info["is_complex"] = True
            nested_descriptions = nested_by_column.get(col.name)
            if nested_descriptions:
                col_info["nested_descriptions"] = nested_descriptions
        result.append(col_info)
    return result


@reflection.cache
def get_columns(self, connection, table_name, schema=None, **kw):
    """
    This function overrides the DatabricksDialect.get_columns
    to add support for struct, array & map datatype

    Extract the Database Name from the keyword arguments parameter if it is present. This
    value should match what is provided in the 'source.config.database' field in the
    Databricks ingest config file.
    """
    db_name = kw.get("db_name")
    payload = _fetch_table_describe_json(self, connection, db_name, schema, table_name)
    if payload is not None and payload.columns:
        return _columns_from_describe_json(payload)

    # Legacy path (Databricks Runtime < 16.2): parse the text DESCRIBE output.
    rows = _get_column_rows(self, connection, table_name, schema, db_name)
    # Lazily populated on the first struct / array<struct> column — most tables
    # are primitives-only and shouldn't pay the AS JSON round-trip, and map
    # values aren't surfaced as named children so they don't need it either.
    nested_descriptions_by_column: ColumnDescriptions | None = None
    result = []
    for col_name, col_type, _comment in rows:
        # DESCRIBE TABLE EXTENDED emits real columns first, then '#'-prefixed
        # section markers (e.g. '# Partition Information', '# Metadata Columns',
        # '# Detailed Table Information', '# Constraints'). Spark's v2
        # DescribeTableExec can emit markers not in any hardcoded whitelist, so
        # treat any '#'-prefixed row or row with empty col_type as end-of-columns.
        # ('# col_name' sub-header is filtered upstream in _get_column_rows.)
        if not isinstance(col_name, str) or col_name.startswith("#") or not col_type:
            logger.debug(
                f"End of columns for {schema}.{table_name}. Found end-of-columns marker: {col_name}. Stopping column extraction."
            )
            break
        try:
            # Take out the more detailed type information
            # e.g. 'map<int,int>' -> 'map', 'decimal(10,1)' -> 'decimal'
            raw_col_type = col_type
            type_match = re.search(r"^\w+", col_type)
            if type_match is None:
                logger.warning(
                    f"Skipping column '{col_name}' in {schema}.{table_name}: unparseable col_type '{col_type}'"
                )
                continue
            col_type = type_match.group(0)  # noqa: PLW2901

            try:
                coltype = _resolve_column_type(col_type)
            except KeyError:
                util.warn(f"Did not recognize type '{col_type}' of column '{col_name}'")
                coltype = types.NullType

            col_info = {
                "name": col_name,
                "type": coltype,
                "nullable": True,
                "default": None,
                "comment": _comment,
                "system_data_type": raw_col_type,
                "ordinal_position": len(result),
            }
            if col_type in {"array", "struct", "map"}:
                try:
                    if db_name and schema:
                        column_type_query = _format_identifier_query(
                            DATABRICKS_GET_COLUMN_TYPE,
                            database_name=db_name,
                            schema_name=schema,
                            table_name=table_name,
                            column_name=col_name,
                        )
                    else:
                        # No catalog (older Hive-metastore path), or no schema:
                        # compose the table reference the same way get_table_type's
                        # fallback does, and quote the column on its own.
                        column_type_query = (
                            f"DESCRIBE TABLE {_qualified_identifier(schema, table_name)} {_quote_identifier(col_name)}"
                        )
                    sub_rows = {r[0]: r[1] for r in connection.execute(text(column_type_query)).fetchall()}
                    col_info["system_data_type"] = sub_rows["data_type"]
                    col_info["is_complex"] = True
                    # Map values aren't surfaced as named children, so map
                    # columns can't carry nested descriptions even if the
                    # AS JSON payload had them — gate the fetch to types
                    # whose children we actually expose.
                    supports_nested_descriptions = col_type == "struct" or (
                        col_type == "array"
                        and re.match(
                            r"^array\s*<\s*struct\b",
                            sub_rows.get("data_type", raw_col_type),
                            re.IGNORECASE,
                        )
                        is not None
                    )
                    if supports_nested_descriptions:
                        if nested_descriptions_by_column is None:
                            nested_descriptions_by_column = _fetch_nested_descriptions_via_describe_json(
                                connection, kw.get("db_name"), schema, table_name
                            )
                        nested_descriptions = nested_descriptions_by_column.get(col_name)
                        if nested_descriptions:
                            col_info["nested_descriptions"] = nested_descriptions
                except (DatabaseError, KeyError) as err:
                    logger.error(
                        f"Failed to fetch complex-type details for column {col_name} in table {table_name}: {err}"
                    )
                    logger.debug(traceback.format_exc())
            result.append(col_info)
        except Exception as err:  # pylint: disable=broad-except
            logger.warning(f"Skipping column '{col_name}' in {schema}.{table_name} due to unexpected error: {err}")
            logger.debug(traceback.format_exc())
    return result


@reflection.cache
def get_schema_names(self, connection, **kw):  # pylint: disable=unused-argument
    # Equivalent to SHOW DATABASES
    database = kw.get("database")
    if database and kw.get("is_old_version") is not True:
        connection.execute(text(f"USE CATALOG {_quote_identifier(database)}"))
    return [row[0] for row in connection.execute(text("SHOW SCHEMAS"))]


def get_schema_names_reflection(self, **kw):
    """Return all schema names."""

    if hasattr(self.dialect, "get_schema_names"):
        with self._operation_context() as conn:  # pylint: disable=protected-access
            return self.dialect.get_schema_names(conn, info_cache=self.info_cache, **kw)
    return []


def get_table_names_reflection(self, schema=None, **kw):
    """Return all table names."""

    if hasattr(self.dialect, "get_table_names"):
        with self._operation_context() as conn:  # pylint: disable=protected-access
            return self.dialect.get_table_names(conn, schema=schema, info_cache=self.info_cache, **kw)
    return []


def get_view_names_reflection(self, schema=None, **kw):
    """Return all view names."""

    if hasattr(self.dialect, "get_view_names"):
        with self._operation_context() as conn:  # pylint: disable=protected-access
            return self.dialect.get_view_names(conn, schema=schema, info_cache=self.info_cache, **kw)
    return []


def get_view_names(  # pylint: disable=unused-argument
    self: Any,
    connection: Any,
    schema: str | None = None,
    only_materialized: bool = False,  # pyright: ignore[reportUnusedParameter]
    only_temp: bool = False,  # pyright: ignore[reportUnusedParameter]
    **kw: Any,
) -> list[str]:
    db_name = kw.get("db_name")
    if db_name:
        connection.execute(text(f"USE CATALOG {_quote_identifier(db_name)}"))
    query = "SHOW VIEWS"
    if schema:
        query += " IN " + _quote_identifier(schema)
    view_in_schema = connection.execute(text(query))
    views = []
    for row in view_in_schema:
        # check number of columns in result
        # if it is > 1, we use spark thrift server with 3 columns in the result (schema, table, is_temporary)
        # else it is hive with 1 column in the result
        if len(row) > 1:
            views.append(row[1])
        else:
            views.append(row[0])
    return views


@reflection.cache
def get_table_comment(  # pylint: disable=unused-argument
    self, connection, table_name, schema_name, **kw
):
    """
    Returns comment of table
    """
    query = _format_identifier_query(
        DATABRICKS_GET_TABLE_COMMENTS,
        database_name=self.context.get().database,
        schema_name=schema_name,
        table_name=table_name,
    )
    cursor = self.get_table_comment_result(
        self,
        connection=connection,
        query=query,
        database=self.context.get().database,
        table_name=table_name,
        schema=schema_name,
    )
    try:
        for result in list(cursor):
            data = tuple(result)
            if data[0] and data[0].strip() == "Comment":
                return {"text": data[1] if data and data[1] else None}
    except Exception:
        return {"text": None}
    return {"text": None}


@reflection.cache
def get_view_definition(
    self,
    connection,
    table_name,
    schema=None,
    **kw,  # pylint: disable=unused-argument
):
    current_catalog = connection.engine.url.database
    payload = _fetch_table_describe_json(self, connection, current_catalog, schema, table_name)
    if payload is not None:
        return payload.view_text or payload.view_original_text or None

    # Legacy path: Databricks Runtime < 16.2 (no AS JSON), or when the catalog
    # name is absent from the engine URL so the AS JSON FQN can't be built.
    # The dialect is recreated per catalog (set_inspector), so caching the
    # SHOW SCHEMAS check on it is effectively per-catalog.
    if not hasattr(self, "_has_information_schema"):
        schema_names = [row[0] for row in connection.execute(text("SHOW SCHEMAS"))]
        self._has_information_schema = "information_schema" in schema_names
    if self._has_information_schema:
        return get_view_definition_wrapper(
            self,
            connection,
            table_name=table_name,
            schema=schema,
            query=DATABRICKS_VIEW_DEFINITIONS,
        )
    return None


@reflection.cache
def get_table_comment_result(
    self,
    connection,
    query,
    database,
    table_name,
    schema=None,
    **kw,  # pylint: disable=unused-argument
):
    return get_table_comment_result_wrapper(
        self,
        connection,
        query=query,
        database=database,
        table_name=table_name,
        schema=schema,
    )


@reflection.cache
def get_schema_comment_result(
    self,
    connection,
    query,
    database,
    schema,
    **kw,  # pylint: disable=unused-argument
):
    return get_schema_comment_result_wrapper(
        self,
        connection,
        query=query,
        database=database,
        schema=schema,
    )


@reflection.cache
def get_table_ddl(self, connection, table_name, schema=None, **kw):  # pylint: disable=unused-argument
    """
    Gets the Table DDL
    """
    schema = schema or self.default_schema_name
    table_name = _qualified_identifier(schema, table_name)
    cursor = connection.execute(text(DATABRICKS_DDL.format(table_name=table_name)))
    try:
        result = cursor.fetchone()
        if result:
            return result[0]
    except Exception:
        pass
    return None


@reflection.cache
def get_table_names(self, connection, schema=None, **kw):  # pylint: disable=unused-argument
    db_name = kw.get("db_name")
    if db_name:
        connection.execute(text(f"USE CATALOG {_quote_identifier(db_name)}"))
    query = "SHOW TABLES"
    if schema:
        query += " IN " + _quote_identifier(schema)
    tables_in_schema = connection.execute(text(query))
    tables = []
    for row in tables_in_schema:
        # check number of columns in result
        # if it is > 1, we use spark thrift server with 3 columns in the result (schema, table, is_temporary)
        # else it is hive with 1 column in the result
        if len(row) > 1:
            table_name = row[1]
        else:
            table_name = row[0]
        if schema:
            database = kw.get("db_name")
            table_type = get_table_type(self, connection, database, schema, table_name)
            if not table_type or table_type == "FOREIGN":
                # skip the table if it's foreign table / error in fetching table_type
                logger.debug(f"Skipping metadata ingestion for unsupported foreign table {table_name}")
                continue
        tables.append(table_name)

    # "SHOW TABLES" command in hive also fetches view names
    # Below code filters out view names from table names
    views = self.get_view_names(connection, schema, **kw)
    return [table for table in tables if table not in views]


class _TableInfo(NamedTuple):
    """The two ``information_schema.tables`` columns the dialect reads: the raw
    Databricks table type (to skip FOREIGN tables) and the storage format (to
    classify Delta/Iceberg)."""

    table_type: str
    data_source_format: str | None


_UNKNOWN_TABLE_INFO = _TableInfo(table_type="", data_source_format=None)


def _get_schema_table_info(
    self,
    connection: Connection,
    database: str | None,
    schema: str,
) -> dict[str, _TableInfo]:
    """The schema's tables mapped to their ``_TableInfo``, from one
    ``information_schema.tables`` query in place of a per-table ``DESCRIBE``.

    Held in a size-1 cache on ``connection.info`` so it is scoped to the current
    thread's connection (the source hands each thread its own connection) and
    bounded: every ``get_table_type`` call for a schema's tables runs inside one
    ``get_table_names`` pass, so the current schema's map is reused, then evicted
    when the next schema is fetched — never accumulated across the catalog.
    Returns an empty mapping on failure so callers fall back to a per-table
    ``DESCRIBE``."""
    cache_key = (database, schema)
    cached = connection.info.get(_TABLE_INFO_CACHE_KEY)
    if isinstance(cached, dict) and cache_key in cached:
        return cached[cache_key]
    table_info: dict[str, _TableInfo] = {}
    if database:
        try:
            rows = connection.execute(
                text(
                    _format_identifier_query(
                        DATABRICKS_GET_TABLE_TYPES,
                        database_name=database,
                    )
                ).bindparams(schema_name=schema)
            )
            table_info = {row[0]: _TableInfo(table_type=row[1], data_source_format=row[2]) for row in rows}
        except Exception as err:  # pylint: disable=broad-except
            logger.debug(
                "Bulk table-info fetch failed for %s.%s, falling back to per-table DESCRIBE: %s",
                database,
                schema,
                err,
            )
    # Size-1: replace, don't accumulate — the previous schema's map is dead.
    connection.info[_TABLE_INFO_CACHE_KEY] = {cache_key: table_info}
    return table_info


def _table_type_from_data_source_format(data_source_format: str | None) -> TableType | None:
    """Map a Databricks ``information_schema.tables.data_source_format`` to an
    OpenMetadata table type. Unity Catalog reports every Delta table — managed,
    partitioned and UniForm(Iceberg) alike — as ``DELTA``, while native Iceberg
    tables report ``ICEBERG``. Both are matched exactly: DELTASHARING shares the
    prefix but is a Delta Sharing table. Any other/unknown/missing value returns
    ``None`` so the caller keeps its default type."""
    if not data_source_format:
        return None
    normalized = data_source_format.strip().upper()
    if normalized == "DELTA":
        return TableType.DeltaLake
    if normalized == "ICEBERG":
        return TableType.Iceberg
    return None


def get_table_type(self, connection, database, schema, table):
    """The table's raw Databricks type string (MANAGED/EXTERNAL/VIEW/FOREIGN/...),
    read from the schema's bulk map or, failing that, a per-table ``DESCRIBE``.
    ``get_table_names`` uses it to skip FOREIGN tables."""
    try:
        table_info = _get_schema_table_info(self, connection, database, schema)
        if table in table_info:
            return table_info[table].table_type
        if database:
            query = _format_identifier_query(
                DATABRICKS_GET_TABLE_COMMENTS,
                database_name=database,
                schema_name=schema,
                table_name=table,
            )
        else:
            query = f"DESCRIBE TABLE EXTENDED {_qualified_identifier(schema, table)}"
        rows = get_table_comment_result(
            self,
            connection=connection,
            query=query,
            database=database,
            table_name=table,
            schema=schema,
        )
        for row in rows:
            row_dict = row._asdict() if hasattr(row, "_asdict") else row
            if row_dict.get("col_name") == "Type":
                return row_dict.get("data_type")
    except DatabaseError as err:
        logger.error(f"Failed to fetch table type for table {table} due to: {err}")
    return  # noqa: RET502


DatabricksDialect.get_table_comment = get_table_comment
DatabricksDialect.get_view_names = get_view_names
DatabricksDialect.get_columns = get_columns
DatabricksDialect.get_schema_names = get_schema_names
DatabricksDialect.get_view_definition = get_view_definition
DatabricksDialect.get_table_names = get_table_names
DatabricksDialect.get_all_view_definitions = get_all_view_definitions
DatabricksDialect.get_table_comment_results = get_table_comment_results
DatabricksDialect.get_schema_comment_results = get_schema_comment_results
DatabricksDialect.get_schema_comment_result = get_schema_comment_result
DatabricksDialect.get_table_comment_result = get_table_comment_result
reflection.Inspector.get_schema_names = get_schema_names_reflection
reflection.Inspector.get_table_names = get_table_names_reflection
reflection.Inspector.get_view_names = get_view_names_reflection
reflection.Inspector.get_table_ddl = get_table_ddl


class DatabricksSource(ExternalTableLineageMixin, CommonDbSourceService, MultiDBSource):
    """
    Implements the necessary methods to extract
    Database metadata from Databricks Source using
    the legacy hive metastore method
    """

    def __init__(self, config: WorkflowSource, metadata: OpenMetadata):
        super().__init__(config, metadata)
        self.is_older_version = False
        self._init_version()
        self.catalog_tags = {}
        self.schema_tags = {}
        self.table_tags = {}
        self.external_location_map = {}
        self.column_tags = {}
        self.api_client = cast("DatabricksConnectionHandler", self._connection).api.client
        self.owner_resolver = DatabricksOwnerResolver(
            api_client=self.api_client,
            metadata=self.metadata,
            include_owners=self.source_config.includeOwners,
        )

    def _init_version(self):
        try:
            self.connection.execute(text(DATABRICKS_GET_CATALOGS)).fetchone()
            self.is_older_version = False
        except DatabaseError as soe:
            logger.debug(f"Failed to fetch catalogs due to: {soe}")
            self.is_older_version = True

    def _process_complex_col_type(self, parsed_string: dict, column: dict) -> Column:
        om_column = super()._process_complex_col_type(parsed_string, column)
        nested_descriptions = column.get("nested_descriptions")
        if nested_descriptions:
            _apply_nested_descriptions(om_column, nested_descriptions, ())
        return om_column

    @classmethod
    def create(cls, config_dict, metadata: OpenMetadata, pipeline_name: str | None = None):
        config: WorkflowSource = WorkflowSource.model_validate(config_dict)
        connection: DatabricksConnection = config.serviceConnection.root.config
        if not isinstance(connection, DatabricksConnection):
            raise InvalidSourceException(f"Expected DatabricksConnection, but got {connection}")
        return cls(config, metadata)

    def set_inspector(self, database_name: str) -> None:
        """
        When sources override `get_database_names`, they will need
        to setup multiple inspectors. They can use this function.
        :param database_name: new database to set
        """
        self._release_engine()
        logger.info(f"Ingesting from catalog: {database_name}")
        self.external_location_map.clear()

        new_service_connection = deepcopy(self.service_connection)
        new_service_connection.catalog = database_name
        self.engine = get_connection(new_service_connection)
        self.session = create_and_bind_thread_safe_session(self.engine)
        self.connection_obj = self.engine

    def get_configured_database(self) -> str | None:
        return self.service_connection.catalog

    def get_database_names_raw(self) -> Iterable[str]:
        if not self.is_older_version:
            results = self.connection.execute(text(DATABRICKS_GET_CATALOGS)).fetchall()
            for res in results:
                if res:
                    row = list(res)
                    yield row[0]
        else:
            yield DEFAULT_DATABASE

    def get_schema_definition(self, table_type, table_name, schema_name, inspector):
        """
        Adding the CREATE VIEW/ MATERIALIZED VIEW statement in views' schema definition
        """
        schema_definition = super().get_schema_definition(table_type, table_name, schema_name, inspector)

        if schema_definition and table_type in (
            TableType.View,
            TableType.MaterializedView,
        ):
            view_type = table_type == TableType.View and "VIEW" or "MATERIALIZED VIEW"  # noqa: RUF021

            return f"CREATE {view_type} `{self.context.get().database}`.`{schema_name}`.`{table_name}` AS {schema_definition}"

        return schema_definition

    def query_table_names_and_types(self, schema_name: str) -> Iterable[TableNameAndType]:
        """
        Connect to the source database to get the table
        name and type. By default, use the inspector method
        to get the names and pass the Regular type.

        This is useful for sources where we need fine-grained
        logic on how to handle table types, e.g., external, foreign,...

        Delta/Iceberg storage is stamped from the schema's cached
        ``data_source_format`` (populated while listing the tables) so managed,
        partitioned and UniForm Delta tables surface as DeltaLake and native
        Iceberg tables as Iceberg, without a per-table query.
        """
        database = self.context.get().database  # pyright: ignore[reportAttributeAccessIssue]
        table_names = self.inspector.get_table_names(schema=schema_name, db_name=database) or []
        table_info = _get_schema_table_info(self.connection.dialect, self.connection, database, schema_name)
        return [
            TableNameAndType(
                name=table_name,
                type_=_table_type_from_data_source_format(
                    table_info.get(table_name, _UNKNOWN_TABLE_INFO).data_source_format
                )
                or TableType.Regular,
            )
            for table_name in table_names
        ]

    def query_view_names_and_types(self, schema_name: str) -> Iterable[TableNameAndType]:
        """
        Connect to the source database to get the view
        name and type. By default, use the inspector method
        to get the names and pass the View type.

        This is useful for sources where we need fine-grained
        logic on how to handle table types, e.g., material views,...
        """

        return [
            TableNameAndType(name=table_name, type_=TableType.View)
            for table_name in self.inspector.get_view_names(schema=schema_name, db_name=self.context.get().database)
            or []
        ]

    def _clear_tag_cache(self) -> None:
        """
        Method to clean any existing tags available in memory
        """
        self.catalog_tags.clear()
        self.table_tags.clear()
        self.schema_tags.clear()
        self.column_tags.clear()

    def _add_to_tag_cache(self, tag_dict: dict, key: str | tuple, value: tuple[str, str | None]):
        if tag_dict.get(key):
            tag_dict.get(key).append(value)
        else:
            tag_dict[key] = [value]

    def populate_tags_cache(self, database_name: str) -> None:
        """
        Method to fetch all the tags and populate the relevant caches
        """
        self._clear_tag_cache()
        if self.source_config.includeTags is False:
            return
        try:
            tags = self.connection.execute(
                text(
                    _format_identifier_query(
                        DATABRICKS_GET_CATALOGS_TAGS,
                        database_name=database_name,
                    )
                )
            )

            for tag in tags:
                self._add_to_tag_cache(
                    self.catalog_tags,
                    tag.catalog_name,
                    (tag.tag_name, tag.tag_value),
                )
        except Exception as exc:
            logger.debug(f"Failed to fetch catalog tags due to - {exc}")

        try:
            tags = self.connection.execute(
                text(
                    _format_identifier_query(
                        DATABRICKS_GET_SCHEMA_TAGS,
                        database_name=database_name,
                    )
                )
            )
            for tag in tags:
                self._add_to_tag_cache(
                    self.schema_tags,
                    (tag.catalog_name, tag.schema_name),
                    (tag.tag_name, tag.tag_value),
                )
        except Exception as exc:
            logger.debug(f"Failed to fetch schema tags due to - {exc}")

        try:
            tags = self.connection.execute(
                text(
                    _format_identifier_query(
                        DATABRICKS_GET_TABLE_TAGS,
                        database_name=database_name,
                    )
                )
            )
            for tag in tags:
                self._add_to_tag_cache(
                    self.table_tags,
                    (tag.catalog_name, tag.schema_name, tag.table_name),
                    (tag.tag_name, tag.tag_value),
                )
        except Exception as exc:
            logger.debug(f"Failed to fetch table tags due to - {exc}")

        try:
            tags = self.connection.execute(
                text(
                    _format_identifier_query(
                        DATABRICKS_GET_COLUMN_TAGS,
                        database_name=database_name,
                    )
                )
            )
            for tag in tags:
                tag_table_id = (tag.catalog_name, tag.schema_name, tag.table_name)
                if self.column_tags.get(tag_table_id):
                    self._add_to_tag_cache(
                        self.column_tags.get(tag_table_id),
                        tag.column_name,
                        (tag.tag_name, tag.tag_value),
                    )
                else:
                    self.column_tags[tag_table_id] = {tag.column_name: [(tag.tag_name, tag.tag_value)]}
        except Exception as exc:
            logger.debug(f"Failed to fetch column tags due to - {exc}")

    def get_database_names(self) -> Iterable[str]:
        configured_catalog = self.service_connection.catalog
        if configured_catalog:
            self.set_inspector(database_name=configured_catalog)
            self.populate_tags_cache(database_name=configured_catalog)
            yield configured_catalog
        else:
            for new_catalog in self.get_database_names_raw():
                database_fqn = fqn.build(
                    self.metadata,
                    entity_type=Database,
                    service_name=self.context.get().database_service,
                    database_name=new_catalog,
                )
                if filter_by_database(
                    self.source_config.databaseFilterPattern,
                    (database_fqn if self.source_config.useFqnForFiltering else new_catalog),
                ):
                    self.status.filter(database_fqn, "Database Filtered Out")
                    continue
                try:
                    self.set_inspector(database_name=new_catalog)
                    self.populate_tags_cache(database_name=new_catalog)
                    yield new_catalog
                except Exception as exc:
                    logger.error(traceback.format_exc())
                    logger.warning(f"Error trying to process database {new_catalog}: {exc}")

    def get_raw_database_schema_names(self) -> Iterable[str]:
        if self.service_connection.__dict__.get("databaseSchema"):
            yield self.service_connection.databaseSchema
        else:
            for schema_name in self.inspector.get_schema_names(  # noqa: UP028
                database=self.context.get().database,
                is_old_version=self.is_older_version,
            ):
                yield schema_name

    def yield_database_tag(self, database_name: str) -> Iterable[Either[OMetaTagAndClassification]]:
        """
        Method to yield database tags
        """
        try:
            catalog_tags = self.catalog_tags.get(database_name, [])
            for tag_name, tag_value in catalog_tags:
                if not tag_name:
                    continue
                yield from self.register_tag(
                    entity_fqn=cast(
                        "str",
                        fqn.build(
                            self.metadata,
                            Database,
                            service_name=self.context.get().database_service,  # pyright: ignore[reportAttributeAccessIssue]
                            database_name=database_name,
                            skip_es_search=True,
                        ),
                    ),
                    definition=map_databricks_tag(tag_name, tag_value, DATABRICKS_TAG_MAPPING),
                )

        except Exception as exc:
            yield Either(
                left=StackTraceError(
                    name="Tags and Classifications",
                    error=f"Failed to fetch database tags due to [{exc}]",
                    stackTrace=traceback.format_exc(),
                )
            )

    def yield_tag(self, schema_name: str) -> Iterable[Either[OMetaTagAndClassification]]:
        """
        Method to yield schema tags
        """
        try:
            schema_tags = self.schema_tags.get((self.context.get().database, schema_name), [])  # pyright: ignore[reportAttributeAccessIssue]
            for tag_name, tag_value in schema_tags:
                if not tag_name:
                    continue
                yield from self.register_tag(
                    entity_fqn=cast(
                        "str",
                        fqn.build(
                            self.metadata,
                            DatabaseSchema,
                            service_name=self.context.get().database_service,  # pyright: ignore[reportAttributeAccessIssue]
                            database_name=self.context.get().database,  # pyright: ignore[reportAttributeAccessIssue]
                            schema_name=schema_name,
                            skip_es_search=True,
                        ),
                    ),
                    definition=map_databricks_tag(tag_name, tag_value, DATABRICKS_TAG_MAPPING),
                )

        except Exception as exc:
            yield Either(
                left=StackTraceError(
                    name="Tags and Classifications",
                    error=f"Failed to fetch schema tags due to [{exc}]",
                    stackTrace=traceback.format_exc(),
                )
            )

    def yield_table_tags(
        self,
        table_name_and_type: tuple[str, TableType],
    ) -> Iterable[Either[OMetaTagAndClassification]]:
        table_name, _ = table_name_and_type
        try:
            table_tags = self.table_tags.get(
                (
                    self.context.get().database,  # pyright: ignore[reportAttributeAccessIssue]
                    self.context.get().database_schema,  # pyright: ignore[reportAttributeAccessIssue]
                    table_name,
                ),
                [],
            )
            for tag_name, tag_value in table_tags:
                if not tag_name:
                    continue
                yield from self.register_tag(
                    entity_fqn=cast(
                        "str",
                        fqn.build(
                            self.metadata,
                            Table,
                            service_name=self.context.get().database_service,  # pyright: ignore[reportAttributeAccessIssue]
                            database_name=self.context.get().database,  # pyright: ignore[reportAttributeAccessIssue]
                            schema_name=self.context.get().database_schema,  # pyright: ignore[reportAttributeAccessIssue]
                            table_name=table_name,
                            skip_es_search=True,
                        ),
                    ),
                    definition=map_databricks_tag(tag_name, tag_value, DATABRICKS_TAG_MAPPING),
                )

            column_tags = self.column_tags.get(
                (
                    self.context.get().database,  # pyright: ignore[reportAttributeAccessIssue]
                    self.context.get().database_schema,  # pyright: ignore[reportAttributeAccessIssue]
                    table_name,
                ),
                {},
            )
            for column_name, tags in column_tags.items():
                for tag_name, tag_value in tags or []:
                    if not tag_name:
                        continue
                    yield from self.register_tag(
                        entity_fqn=cast(
                            "str",
                            fqn.build(
                                self.metadata,
                                Column,
                                service_name=self.context.get().database_service,  # pyright: ignore[reportAttributeAccessIssue]
                                database_name=self.context.get().database,  # pyright: ignore[reportAttributeAccessIssue]
                                schema_name=self.context.get().database_schema,  # pyright: ignore[reportAttributeAccessIssue]
                                table_name=table_name,
                                column_name=column_name,
                            ),
                        ),
                        definition=map_databricks_tag(tag_name, tag_value, DATABRICKS_TAG_MAPPING),
                    )

        except Exception as exc:
            yield Either(
                left=StackTraceError(
                    name="Tags and Classifications",
                    error=f"Failed to fetch table/column tags due to [{exc}]",
                    stackTrace=traceback.format_exc(),
                )
            )

    def get_schema_description(self, schema_name: str) -> str:
        description = None
        try:
            query = _format_identifier_query(
                DATABRICKS_GET_SCHEMA_COMMENTS,
                database_name=self.context.get().database,
                schema_name=schema_name,
            )
            cursor = self.inspector.dialect.get_schema_comment_result(
                connection=self.connection,
                query=query,
                database=self.context.get().database,
                schema=schema_name,
            )
            for result in list(cursor):
                data = tuple(result)
                if data[0] and data[0].strip() == "Comment":
                    description = data[1] if data and data[1] else None
                    return description  # noqa: RET504

        # Catch any exception without breaking the ingestion
        except Exception as exep:  # pylint: disable=broad-except
            logger.debug(traceback.format_exc())
            logger.warning(f"Schema description error for schema [{schema_name}]: {exep}")
        return description

    def get_table_description(self, schema_name: str, table_name: str, inspector: Inspector) -> str | None:
        database = self.context.get().database
        payload = _fetch_table_describe_json(inspector.dialect, self.connection, database, schema_name, table_name)
        if payload is not None:
            location = payload.location
            self.external_location_map[(database, schema_name, table_name)] = (
                location if location and not location.startswith("dbfs") else None
            )
            return payload.comment

        # Legacy path (Databricks Runtime < 16.2): parse the text DESCRIBE output.
        description = None
        try:
            query = _format_identifier_query(
                DATABRICKS_GET_TABLE_COMMENTS,
                database_name=database,
                schema_name=schema_name,
                table_name=table_name,
            )
            cursor = inspector.dialect.get_table_comment_result(
                connection=self.connection,
                query=query,
                database=database,
                table_name=table_name,
                schema=schema_name,
            )
            for result in list(cursor):
                data = tuple(result)
                if data[0] and data[0].strip() == "Comment":
                    description = data[1] if data and data[1] else None
                elif data[0] and data[0].strip() == "Location":
                    self.external_location_map[(database, schema_name, table_name)] = (
                        data[1] if data and data[1] and not data[1].startswith("dbfs") else None
                    )

        # Catch any exception without breaking the ingestion
        except Exception as exc:  # pylint: disable=broad-except
            logger.debug(traceback.format_exc())
            logger.warning(f"Table description error for table [{schema_name}.{table_name}]: {exc}")
        return description

    def get_location_path(self, table_name: str, schema_name: str) -> str | None:
        """
        Method to fetch the location path of the table
        """
        return self.external_location_map.get((self.context.get().database, schema_name, table_name))

    def _filter_owner_name(self, owner_name: str) -> str:
        """remove unnecessary keyword from name"""
        pattern = r"\(Unknown\)"
        filtered_name = re.sub(pattern, "", owner_name).strip()
        return filtered_name  # noqa: RET504

    def get_owner_ref(self, table_name: str) -> EntityReferenceList | None:
        """
        Method to process the table owners
        """
        try:
            database = self.context.get().database
            schema_name = self.context.get().database_schema
            payload = _fetch_table_describe_json(
                self.inspector.dialect, self.connection, database, schema_name, table_name
            )
            if payload is not None:
                owner = payload.owner
            else:
                # Legacy path (Databricks Runtime < 16.2).
                query = _format_identifier_query(
                    DATABRICKS_GET_TABLE_COMMENTS,
                    database_name=database,
                    schema_name=schema_name,
                    table_name=table_name,
                )
                result = self.inspector.dialect.get_table_comment_result(
                    connection=self.connection,
                    query=query,
                    database=database,
                    table_name=table_name,
                    schema=schema_name,
                )
                owner = None
                for row in result:
                    row_dict = row._asdict() if hasattr(row, "_asdict") else row
                    if row_dict.get("col_name") == "Owner":
                        owner = row_dict.get("data_type")
                        break
            if not owner:
                return  # noqa: RET502

            owner = self._filter_owner_name(owner)
            return self.owner_resolver.get_owner_ref(owner)
        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.warning(f"Error processing owner for table {table_name}: {exc}")
        return  # noqa: RET502

    def _filtered_database_names_for_totals(self) -> list[str]:
        """Filtered database names for the progress denominator. Single configured
        catalog when one is set on the connection, else the filtered result of the
        catalog enumeration. Emits no status side effects."""
        configured_db = self.get_configured_database()
        if configured_db:
            result = [configured_db]
        else:
            result = [db for db in self.get_database_names_raw() if not self._is_database_filtered(db)]
        return result

    def _schema_names_by_database(self) -> "dict[str, list[str]] | None":
        """``{database: [schema_names]}`` for every visible catalog from a single
        cross-catalog ``system.information_schema.schemata`` query — one round-trip,
        no per-catalog reconnect. Returns ``None`` when the view is unavailable
        (missing permissions or the system schema not enabled) so the caller falls
        back to reconcile-only."""
        try:
            rows = self.connection.execute(text(DATABRICKS_GET_ALL_SCHEMAS)).fetchall()
        except Exception as exc:  # pylint: disable=broad-except
            logger.warning(
                "system.information_schema.schemata unavailable (%s); progress schema total will reconcile during the walk.",
                exc,
            )
            return None
        by_database: dict[str, list[str]] = {}
        for row in rows:
            database_name = row[0]
            schema_name = row[1]
            if database_name is not None and schema_name is not None:
                by_database.setdefault(str(database_name), []).append(str(schema_name))
        return by_database

    def declare_progress_totals(self, totals: TotalsDeclarer) -> None:
        """Seed the run-level ``Database`` and ``DatabaseSchema`` counters upfront.
        ``Database`` is the filtered DB count; ``DatabaseSchema`` is the post-filter
        schema count per database from the cross-catalog
        ``system.information_schema.schemata``. When that view is unavailable the
        schema counter is marked reconcilable so the walk fills its total instead."""
        database_names = self._filtered_database_names_for_totals()
        totals.set_total(Database.__name__, len(database_names))
        schemas_by_database = self._schema_names_by_database()
        if schemas_by_database is None:
            totals.mark_reconcilable(DatabaseSchema.__name__)
        else:
            # Catalog identifiers are case-insensitive: the walk's scope key keeps the
            # configured/SHOW CATALOGS casing while the view returns catalog_name in its
            # own casing, so match case-insensitively to avoid seeding a spurious 0.
            schemas_by_lower = {db.lower(): schemas for db, schemas in schemas_by_database.items()}
            for database_name in database_names:
                kept = [
                    schema_name
                    for schema_name in schemas_by_lower.get(database_name.lower(), [])
                    if not self._is_schema_filtered(database_name, schema_name)
                ]
                totals.seed_scope_total(DatabaseSchema.__name__, database_name, len(kept))
