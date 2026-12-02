# Copyright 2026 SmartMetadata authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0

"""Incremental table detection for Redshift.

Behavior spec, clean-room from official (pin a3012259ca)
``ingestion/src/metadata/ingestion/source/database/redshift/
incremental_table_processor.py`` + ``redshift/models.py`` +
``redshift/queries.py``:

- The change feed is ``SYS_QUERY_HISTORY``: successful DDL (plus
  ``COMMENT ON`` utilities and ``CREATE TABLE`` CTAS) for one
  database, at or after the watermark, latest first.
- Each statement is matched against the DDL patterns below; the
  first match wins, and the map keeps the first event seen per
  table — so with the feed ordered latest-first, the latest event
  decides whether the table changed or was dropped.
- A statement without a schema qualifier belongs to the connection's
  default schema.
"""

from __future__ import annotations

import logging
import re
from collections.abc import Callable, Iterable
from dataclasses import dataclass, field
from datetime import datetime

logger = logging.getLogger(__name__)

# Successful DDL (plus COMMENT utilities and CTAS creates) for one
# database since the watermark, latest first. Positional ``%s`` binds
# (database, start_date): the product reads through DB-API cursors.
REDSHIFT_TABLE_CHANGES_QUERY = """
SELECT
    query_text
FROM SYS_QUERY_HISTORY
WHERE status = 'success'
  AND (
    query_type = 'DDL' OR
    (query_type = 'UTILITY' AND query_text ilike '%%COMMENT ON%%') OR
    (query_type = 'CTAS' AND query_text ilike '%%CREATE TABLE%%')
  )
  and database_name = %s
  and end_time >= %s
ORDER BY end_time DESC
"""

# Pre-built translation table for _clean_statement: one C-level pass
# replaces newlines/tabs/vertical tabs with spaces and deletes
# double-quote characters.
_CLEAN_TABLE: dict = str.maketrans({"\n": " ", "\t": " ", "\v": " ", '"': None})

_TABLE_NAME_RE = r"(\w+\.){0,2}\w+"

_CREATE_TABLE = (
    rf"^.*CREATE\s+(LOCAL\s+|EXTERNAL\s+)?(TEMPORARY\s+|TEMP\s+)?TABLE\s+"
    rf"(IF\s+NOT\s+EXISTS\s+)?(?P<table>{_TABLE_NAME_RE}).*$"
)
_ALTER_TABLE = rf"^.*(ALTER\s+TABLE)\s+(?P<table>{_TABLE_NAME_RE}).*$"
_DROP_TABLE = rf"^.*DROP\s+TABLE\s+(IF\s+EXISTS\s+)?(?P<table>{_TABLE_NAME_RE}).*$"
_CREATE_VIEW = (
    rf"^.*CREATE\s+(OR\s+REPLACE\s+)?(EXTERNAL\s+|MATERIALIZED\s+)?VIEW\s+"
    rf"(?P<table>{_TABLE_NAME_RE}).*$"
)
_ALTER_VIEW = rf"^.*ALTER\s+(EXTERNAL\s+)?VIEW\s+(?P<table>{_TABLE_NAME_RE}).*$"
_DROP_VIEW = (
    rf"^.*DROP\s+(EXTERNAL\s+|MATERIALIZED\s+)?VIEW\s+(IF\s+EXISTS\s+)?"
    rf"(?P<table>{_TABLE_NAME_RE}).*$"
)
_COMMENT = rf"^.*COMMENT\s+ON\s+(TABLE|COLUMN|VIEW)\s+(?P<table>{_TABLE_NAME_RE}).*$"


@dataclass(frozen=True, slots=True)
class _ChangePattern:
    regex: re.Pattern
    deleted: bool


_ALTER_TABLE_RE = _ChangePattern(re.compile(_ALTER_TABLE, re.IGNORECASE), False)
_CREATE_TABLE_RE = _ChangePattern(re.compile(_CREATE_TABLE, re.IGNORECASE), False)
_DROP_TABLE_RE = _ChangePattern(re.compile(_DROP_TABLE, re.IGNORECASE), True)
_ALTER_VIEW_RE = _ChangePattern(re.compile(_ALTER_VIEW, re.IGNORECASE), False)
_CREATE_VIEW_RE = _ChangePattern(re.compile(_CREATE_VIEW, re.IGNORECASE), False)
_DROP_VIEW_RE = _ChangePattern(re.compile(_DROP_VIEW, re.IGNORECASE), True)
_COMMENT_RE = _ChangePattern(re.compile(_COMMENT, re.IGNORECASE), False)

REGEX_LIST: tuple[_ChangePattern, ...] = (
    _ALTER_TABLE_RE,
    _CREATE_TABLE_RE,
    _DROP_TABLE_RE,
    _ALTER_VIEW_RE,
    _CREATE_VIEW_RE,
    _DROP_VIEW_RE,
    _COMMENT_RE,
)

# Keyword pre-filter: the first DDL verb dispatches to the 1-2
# candidate patterns for that verb; statements with no keyword fall
# back to the full list.
_FIRST_KW_RE = re.compile(r"\b(ALTER|CREATE|DROP|COMMENT)\b", re.IGNORECASE)

_KW_TO_CANDIDATES: dict[str, tuple[_ChangePattern, ...]] = {
    "ALTER": (_ALTER_TABLE_RE, _ALTER_VIEW_RE),
    "CREATE": (_CREATE_TABLE_RE, _CREATE_VIEW_RE),
    "DROP": (_DROP_TABLE_RE, _DROP_VIEW_RE),
    "COMMENT": (_COMMENT_RE,),
}


@dataclass(slots=True)
class RedshiftTableMap:
    """Changed tables per schema, first event wins.

    The feed arrives latest-first, so the first event recorded for a
    table is its latest change: a drop after a create marks it
    deleted, a create after a drop un-deletes it.
    """

    table_map: dict[str, dict[str, bool]] = field(default_factory=dict)

    def update(self, schema: str, table: str, *, deleted: bool) -> None:
        if table not in self.table_map.setdefault(schema, {}):
            self.table_map[schema][table] = deleted

    def get_deleted(self, schema: str | None = None) -> list[tuple[str, str]]:
        """Deleted tables as ``(schema, table)`` pairs."""
        if schema:
            return [
                (schema, name)
                for name, deleted in self.table_map.get(schema, {}).items()
                if deleted
            ]
        return [
            (schema_name, name)
            for schema_name, tables in self.table_map.items()
            for name, deleted in tables.items()
            if deleted
        ]

    def get_not_deleted(self, schema: str) -> frozenset[str]:
        """Changed, not deleted table names for one schema."""
        return frozenset(
            name
            for name, deleted in self.table_map.get(schema, {}).items()
            if not deleted
        )


class RedshiftIncrementalTableProcessor:
    """Detect changed and deleted tables for one Redshift database."""

    def __init__(
        self,
        query_changes: Callable[[str, datetime], Iterable[str]],
        default_schema: str,
    ) -> None:
        self._query_changes = query_changes
        self._default_schema = default_schema
        self.table_map = RedshiftTableMap()

    def set_table_map(self, database: str, start_date: datetime) -> None:
        """Fill the table map from the change feed for one database."""
        for statement in self._query_changes(database, start_date):
            statement = statement.translate(_CLEAN_TABLE)
            kw_match = _FIRST_KW_RE.search(statement)
            if kw_match:
                candidates = _KW_TO_CANDIDATES.get(
                    kw_match.group(1).upper(), REGEX_LIST
                )
            else:
                candidates = REGEX_LIST
            match_found = False
            for possible_match in candidates:
                match = possible_match.regex.match(statement)
                if not match:
                    continue
                match_found = True
                schema, table_name = self._get_schema_and_table(
                    match.group("table"), statement
                )
                self.table_map.update(
                    schema, table_name, deleted=possible_match.deleted
                )
                break
            if not match_found:
                logger.debug("Match not found for %s", statement)

    def get_deleted(self, schema: str | None = None) -> list[tuple[str, str]]:
        return self.table_map.get_deleted(schema)

    def get_not_deleted(self, schema: str) -> frozenset[str]:
        return self.table_map.get_not_deleted(schema)

    def _get_schema_and_table(
        self, full_table_name: str, statement: str
    ) -> tuple[str, str]:
        """Split a possibly qualified name; unqualified names belong
        to the default schema."""
        parts = full_table_name.split(".")
        if len(parts) >= 2:
            schema = parts[-2]
        else:
            schema = self._default_schema
            logger.debug(
                "Schema not present for statement %s. TableName: %s",
                statement,
                full_table_name,
            )
            logger.debug("Falling back to the Default Schema: %s", schema)
        return schema, parts[-1]
