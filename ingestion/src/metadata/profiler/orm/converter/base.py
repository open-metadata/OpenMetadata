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

"""
Converter logic to transform an OpenMetadata Table Entity
to an SQLAlchemy ORM class.
"""

import re
from collections import Counter
from typing import NamedTuple, cast

import sqlalchemy
from sqlalchemy import MetaData
from sqlalchemy.orm import DeclarativeBase

from metadata.generated.schema.entity.data.database import Database, databaseService
from metadata.generated.schema.entity.data.databaseSchema import DatabaseSchema
from metadata.generated.schema.entity.data.table import Column, DataType, Table
from metadata.ingestion.models.custom_basemodel_validation import revert_separators
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.ometa.utils import model_str
from metadata.profiler.constants import BINARY_DATA_TYPES, PROFILER_DATA_TYPE_KEY
from metadata.profiler.orm.converter.converter_registry import converter_registry
from metadata.utils.entity_reference import require_entity_reference_id
from metadata.utils.fqn import quote_name, split_raw_name, unquote_name
from metadata.utils.logger import profiler_logger

logger = profiler_logger()


class Base(DeclarativeBase):
    pass


SQA_RESERVED_ATTRIBUTES = ["metadata"]

# SQLAlchemy 2.x's declarative scan filters out any class attribute whose name matches
# this pattern (see sqlalchemy.orm.decl_base._match_exclude_dunders).  A column keyed
# under such a name is silently dropped from the mapped Table, which removes the primary
# key when that column happens to be first and raises a hard mapper error.
_SQA_DUNDER_RE = re.compile(r"^(?:__|_sa_)")
_OM_SAFE_PREFIX = "om_col_"


def _safe_orm_attr(name: str, existing: set) -> str:
    """Return a class-attribute key safe for SQLAlchemy's declarative base.

    Renames attributes that SQLAlchemy would silently discard:
    - reserved names (e.g. "metadata") get a trailing underscore (existing behaviour)
    - dunder/``_sa_``-prefixed names get the ``om_col_`` prefix so they pass the
      declarative scan filter; ``Column.name`` and ``Column.key`` are unchanged, so
      the profiler still addresses columns by their original name.

    Collisions introduced by the renaming are resolved by appending underscores.
    """
    if name in SQA_RESERVED_ATTRIBUTES:
        candidate = name + "_"
    elif _SQA_DUNDER_RE.match(name):
        candidate = _OM_SAFE_PREFIX + name
    else:
        candidate = name
    while candidate in existing:
        candidate += "_"
    return candidate


def check_snowflake_case_sensitive(table_service_type, table_or_col) -> bool | None:
    """Check whether column or table name are not uppercase for snowflake table.
    If so, then force quoting, If not return None to let engine backend handle the logic.

    Args:
        table_or_col: a table or a column name
    Return:
        None or True
    """
    if table_service_type == databaseService.DatabaseServiceType.Snowflake:
        return True if not str(table_or_col).isupper() else None

    return None


def check_if_should_quote_column_name(table_service_type) -> bool | None:
    """Check whether column name should be quoted when passed into the sql command build up.
    This is important when a column name is the same as a reserve word and causes a sql error.

    Args:
        table_service_type: the main sql engine to determine if we should always quote.
    Return: True or False
    """

    if table_service_type in {
        databaseService.DatabaseServiceType.Hive,
        databaseService.DatabaseServiceType.Impala,
    }:
        return True

    return None


def build_column_info(data_type: DataType | None) -> dict[str, DataType]:
    """Retain catalog identity for binary types sharing a SQL representation."""
    return {PROFILER_DATA_TYPE_KEY: data_type} if data_type is not None and data_type in BINARY_DATA_TYPES else {}


def _find_column(columns: list[Column], name: str) -> Column | None:
    """Exact-case name match first, then case-insensitive, mirroring the server's resolution."""
    fallback = None
    folded_name = name.casefold()
    for column in columns or []:
        column_name = column.name.root
        if column_name == name:
            return column
        if fallback is None and column_name.casefold() == folded_name:
            fallback = column
    return fallback


class ResolvedColumnPath(NamedTuple):
    column: Column
    depth: int
    nested_projection: str | None = None


def resolve_om_column(table: Table, column_path: str | None) -> ResolvedColumnPath | None:
    """Resolve the catalog column and determine whether its path can be projected."""
    if not column_path:
        return None
    segments = [revert_separators(unquote_name(segment)) for segment in split_raw_name(column_path)]
    columns = table.columns or []
    walked = _find_column(columns, segments[0])
    path = []
    struct_ancestors = True
    for segment in segments[1:]:
        if walked is None:
            break
        struct_ancestors &= walked.dataType == DataType.STRUCT
        path.append(model_str(walked.name))
        walked = _find_column(walked.children or [], segment)
    if walked is not None:
        projection = None
        if path and struct_ancestors and walked.dataType != DataType.STRUCT:
            names = [*path, model_str(walked.name)]
            # Literal quotes or newlines cannot be represented by quote_name in a SQL projection path.
            if not any('"' in name for name in names):
                try:
                    projection = ".".join(quote_name(name) for name in names)
                except ValueError:
                    projection = None
        return ResolvedColumnPath(walked, len(path), projection)

    # Legacy links can carry whole dotted column names without quoting.
    fallback = _find_column(columns, revert_separators(unquote_name(column_path)))
    return ResolvedColumnPath(fallback, 0) if fallback is not None else None


def resolve_column_path(table: Table, column_path: str) -> tuple[Column | None, int]:
    """Return the catalog column and the number of child hops in its path."""
    resolved = resolve_om_column(table, column_path)
    return (resolved.column, resolved.depth) if resolved is not None else (None, 0)


def find_om_column(table: Table, dotted_path: str) -> Column | None:
    """Resolve a leaf without losing literal dots or case-sensitive names."""
    return resolve_column_path(table, dotted_path)[0]


def flatten_om_columns(children: list[Column] | None, parent_path: str) -> list[Column]:
    """Copy STRUCT leaves with full paths; arrays require row expansion and are not traversed."""
    result = []
    for child in children or []:
        name = f"{parent_path}.{quote_name(model_str(child.name))}"
        if child.dataType == DataType.STRUCT:
            result.extend(flatten_om_columns(child.children, name))
        else:
            result.append(child.model_copy(update={"name": type(child.name)(root=name)}, deep=True))
    return result


def build_orm_col(
    idx: int, col: Column, table_service_type, *, _quote=None, key: str | None = None
) -> sqlalchemy.Column:
    """
    Cook the ORM column from our metadata instance
    information.

    The first parsed column will be used arbitrarily
    as the PK, as SQLAlchemy forces us to specify
    at least one PK.

    As this is only used for INSERT/UPDATE/DELETE,
    there is no impact for our read-only purposes.
    """
    if _quote is not None:
        quote = _quote
    else:
        quote = check_if_should_quote_column_name(table_service_type) or check_snowflake_case_sensitive(
            table_service_type, col.name.root
        )

    return sqlalchemy.Column(
        name=str(col.name.root),
        type_=converter_registry[table_service_type]().map_types(col, table_service_type),
        info=build_column_info(col.dataType),
        primary_key=not bool(idx),  # The first col seen is used as PK
        quote=quote,
        # Add lowercase column name as key for snowflake case sensitive columns
        key=key or str(col.name.root).lower(),
    )


def build_orm_col_keys(columns: list[Column]) -> list[str]:
    """Compute the SQLAlchemy `key` of each column, keeping them unique.

    SQLAlchemy indexes the column collection of a table by `key`, which we lowercase
    to handle case sensitive columns. Sources such as Snowflake allow columns that
    only differ in their casing (e.g. `"Hotel_region"` and `HOTEL_REGION`), whose
    lowercase keys would collide: only one of them would end up in the ORM table and
    the mapper would fail with `column ... is not represented in the mapper's table`.

    For those columns we keep the original name as the key so that all of them are
    mapped and can be profiled or tested.
    """
    lowercase_count = Counter(str(col.name.root).lower() for col in columns)

    return [
        str(col.name.root).lower() if lowercase_count[str(col.name.root).lower()] == 1 else str(col.name.root)
        for col in columns
    ]


def ometa_to_sqa_orm(
    table: Table,
    metadata: OpenMetadata,
    sqa_metadata_obj: MetaData | None = None,
) -> type | None:
    """
    Given an OpenMetadata instance, prepare
    the SQLAlchemy ORM class
    to run queries on top of it.

    We are building the class dynamically using
    `type` and passing SQLAlchemy `Base` class
    as the bases tuple for inheritance.

    Args:
        table (Table): OpenMetadata Table instance
        metadata (OpenMetadata): OpenMetadata connection
        sqa_metadata_obj (MetaData): Optional registry for the mapping. A table with the same schema and
            name is replaced. By default each mapping gets its own MetaData.
    """
    table.serviceType = cast(databaseService.DatabaseServiceType, table.serviceType)  # satisfy mypy  # noqa: TC006

    # SQA 2.x raises a hard error if no primary key columns are found (was just a warning in 1.x).
    # Since build_orm_col assigns PK to the first column, we need at least one column.
    if not table.columns:
        logger.warning(
            "Table '%s' has no columns. Skipping ORM class creation.",
            table.name.root,
        )
        return None

    orm_database_name = get_orm_database(table, metadata)
    # SQLite does not support schemas
    orm_schema_name = (
        get_orm_schema(table, metadata) if table.serviceType != databaseService.DatabaseServiceType.SQLite else None
    )
    table_name = model_str(table.name)
    orm_name = f"{orm_database_name}_{orm_schema_name}_{table_name}".replace(".", "_")

    col_keys = build_orm_col_keys(table.columns)
    attr_names: set = set()
    cols: dict = {}
    for idx, col in enumerate(table.columns):
        attr = _safe_orm_attr(col.name.root, attr_names)
        attr_names.add(attr)
        cols[attr] = build_orm_col(idx, col, table.serviceType, key=col_keys[idx])

    # SQLAlchemy keys tables by schema and name, without the database. Extending an
    # existing table would also retain columns dropped since the previous conversion.
    orm_metadata = sqa_metadata_obj if sqa_metadata_obj is not None else MetaData()
    schema = orm_schema_name if orm_schema_name is not None else orm_metadata.schema
    table_key = f"{schema}.{table_name}" if schema is not None else table_name
    existing = orm_metadata.tables.get(table_key)
    if existing is not None:
        orm_metadata.remove(existing)

    # Type takes positional arguments in the form of (name, bases, dict)
    orm = type(
        orm_name,  # Output class name
        (Base,),  # SQLAlchemy declarative base
        {
            "__tablename__": table_name,
            "__table_args__": {
                "schema": orm_schema_name,
                "quote": check_snowflake_case_sensitive(table.serviceType, table.name.root) or None,
                "quote_schema": converter_registry[table.serviceType].quote_schema
                or check_snowflake_case_sensitive(table.serviceType, orm_schema_name),
            },
            **cols,
            "metadata": orm_metadata,
        },
    )

    if not issubclass(orm, Base):
        raise ValueError("OMeta to ORM did not create a valid ORM class")  # noqa: TRY004
    return orm


def get_orm_schema(table: Table, metadata: OpenMetadata) -> str:
    """
    Build a fully qualified schema name depending on the
    service type. For example:
    - MySQL -> schema.table
    - Trino -> catalog.schema.table
    - Snowflake -> database.schema.table

    The logic depends on if the service supports databases
    or not.
    :param table: Table being profiled
    :param metadata: OMeta client
    :return: qualified schema name
    """

    if table.databaseSchema is None:
        raise ValueError("Table databaseSchema must be set")
    schema_id = require_entity_reference_id(table.databaseSchema, "Table databaseSchema")
    schema = cast(
        "DatabaseSchema",
        metadata.get_by_id(entity=DatabaseSchema, entity_id=schema_id, nullable=False),
    )

    return str(schema.name.root)


def get_orm_database(table: Table, metadata: OpenMetadata) -> str:
    """get database name from database service

    Args:
        table (Table): table entity
        metadata (OpenMetadata): metadata connection to OM server instance

    Returns:
        str
    """

    if table.database is None:
        raise ValueError("Table database must be set")
    database_id = require_entity_reference_id(table.database, "Table database")
    database = cast(
        "Database",
        metadata.get_by_id(entity=Database, entity_id=database_id, nullable=False),
    )

    return str(database.name.root)
