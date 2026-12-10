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

"""Profiler utils class and functions"""

import re
from collections import defaultdict
from collections.abc import Hashable
from contextlib import suppress
from datetime import datetime
from functools import reduce
from weakref import ref

import sqlparse
from pydantic import BaseModel

from metadata.generated.schema.entity.data.database import Database
from metadata.generated.schema.entity.data.databaseSchema import DatabaseSchema
from metadata.generated.schema.entity.data.table import Table
from metadata.generated.schema.entity.services.databaseService import DatabaseService
from metadata.generated.schema.type.basic import Uuid
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.utils.logger import profiler_logger
from metadata.utils.lru_cache import SkipNoneLRUCache

logger = profiler_logger()
database_entities_cache = SkipNoneLRUCache(capacity=4096)

PARSING_TIMEOUT = 10


class QueryResult(BaseModel):
    """System metric query result shared by Redshift and Snowflake"""

    database_name: str
    schema_name: str
    table_name: str
    query_type: str
    start_time: datetime
    query_id: str | None = None
    query_text: str | None = None
    rows: int | None = None


def clean_up_query(query: str) -> str:
    """remove comments and newlines from query"""
    return sqlparse.format(query, strip_comments=True).replace("\\n", "")


def get_identifiers_from_string(
    identifier: str,
) -> tuple[str | None, str | None, str | None]:
    """given a string identifier try to fetch the database, schema and table names.
    part of the identifier name as `"DATABASE.DOT"` will be returned on the left side of the tuple
    and the rest of the identifier name as `"SCHEMA.DOT.TABLE"` will be returned on the right side of the tuple

    Args:
        identifier (str): table identifier

    Returns:
        Tuple[str, str, str]: database, schema and table names
    """
    pattern = r"\"([^\"]+)\"|(\w+(?:\.\w+)*(?:\.\w+)*)"
    matches = re.findall(pattern, identifier)

    values = []
    for match in matches:
        if match[0] != "":
            values.append(match[0])
        if match[1] != "":
            split_match = match[1].split(".")
            values.extend(split_match)

    database_name, schema_name, table_name = ([None] * (3 - len(values))) + values
    return database_name, schema_name, table_name


def get_value_from_cache(cache: dict, key: str):
    """given a dict of cache and a key, return the value if exists

    Args:
        cache (dict): dict of cache
        key (str): key to look for in the cache
    """
    try:
        return reduce(dict.get, key.split("."), cache)
    except TypeError:
        return None


def set_cache(cache: defaultdict, key: str, value):
    """given a dict of cache, a key and a value, set the value in the cache

    Args:
        cache (dict): dict of cache
        key (str): key to set for in the cache
        value: value to set in the cache
    """
    split_key = key.split(".")
    for indx, key_ in enumerate(split_key):
        if indx == len(split_key) - 1:
            cache[key_] = value
            break
        cache = cache[key_]


@database_entities_cache.wrap(lambda id_, metadata: f"DatabaseSchema(id={id_.root!r})")
def _get_schema_cached(entity_id: Uuid, metadata: OpenMetadata) -> DatabaseSchema | None:
    """Cache schema lookups by id"""
    return metadata.get_by_id(
        entity=DatabaseSchema,
        entity_id=entity_id,
        fields=["databaseSchemaProfilerConfig"],
    )


def _database_cache_key(entity_id: Uuid, metadata: OpenMetadata) -> Hashable:
    """Distinguish equal clients and recycled ids without retaining the client."""
    return id(metadata), ref(metadata), entity_id.root


def get_cached_database(entity_id: Uuid, metadata: OpenMetadata) -> Database | None:
    """Reuse a resolved database only for the same live client and parent id."""
    try:
        database = database_entities_cache.get(_database_cache_key(entity_id, metadata))
    except (KeyError, TypeError):
        return None
    if isinstance(database, Database) and database.id == entity_id and database.name.root:
        return database
    return None


def _get_database_cached(entity_id: Uuid, metadata: OpenMetadata) -> Database | None:
    """Cache database lookups by client and id without retaining the client."""
    database = get_cached_database(entity_id, metadata)
    if database is None:
        database = metadata.get_by_id(
            entity=Database,
            entity_id=entity_id,
            fields=["databaseProfilerConfig"],
        )
        if database is not None:
            # Lightweight clients may not support weak references or hashing.
            with suppress(TypeError):
                database_entities_cache.put(_database_cache_key(entity_id, metadata), database)
    return database


@database_entities_cache.wrap(lambda id_, metadata: f"DatabaseService(id={id_.root!r})")
def _get_service_cached(entity_id: Uuid, metadata: OpenMetadata) -> DatabaseService | None:
    """Cache database service lookups by id"""
    return metadata.get_by_id(
        entity=DatabaseService,
        entity_id=entity_id,
    )


def get_context_entities(
    entity: Table, metadata: OpenMetadata
) -> tuple[DatabaseSchema | None, Database | None, DatabaseService | None]:
    """Based on the table, get all the parent entities"""
    schema_entity = None
    database_entity = None
    db_service = None

    if entity.databaseSchema:
        schema_entity = _get_schema_cached(entity.databaseSchema.id, metadata)

    if entity.database:
        database_entity = _get_database_cached(entity.database.id, metadata)

    if entity.service:
        db_service = _get_service_cached(entity.service.id, metadata)

    return schema_entity, database_entity, db_service
