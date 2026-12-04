# Copyright 2026 SmartMetadata authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0

"""MSSQL synonym discovery, identifier parsing, and target mapping.

Clean-room port of the official synonym *behavior* at pin ``a3012259ca``
(``ingestion/source/database/mssql/synonyms.py`` + the ``prepare()`` /
``get_table_aliases()`` integration in ``mssql/metadata.py``): sweep
``sys.synonyms`` across the in-scope databases, resolve each synonym's
``base_object_name`` to a three-part target, and attach the synonym's
fully qualified name as an alias of the table it points at.

Discovery is optional metadata: a database that cannot be read is
logged and skipped, and a failure of the whole sweep never aborts the
run — the source continues with whatever map it built.
"""

from __future__ import annotations

import logging
from collections.abc import Callable, Iterable
from dataclasses import dataclass
from enum import Enum

logger = logging.getLogger(__name__)

DEFAULT_MSSQL_SCHEMA = "dbo"

MAX_SYNONYM_ENTRIES = 5000


class SynonymUnresolvedReason(str, Enum):
    """Why a discovered synonym could not be attached to a table."""

    UNRESOLVED = "Unresolved"
    UNSUPPORTED_TARGET_TYPE = "UnsupportedTargetType"
    REMOTE_TARGET_UNMAPPED = "RemoteTargetUnmapped"


@dataclass(frozen=True)
class SynonymRow:
    """One row of the ``sys.synonyms`` sweep."""

    synonym_schema: str
    synonym_name: str
    base_object_name: str
    # The database the synonym lives in; set by the reader that swept it.
    database_name: str = ""


@dataclass(frozen=True)
class SynonymTarget:
    """The parsed three-part target a synonym resolves to."""

    database: str
    schema_name: str
    table: str


def split_sql_server_identifier(raw: str) -> list[str]:
    """Split a possibly bracket-quoted T-SQL identifier on unquoted dots.

    A naive split on ``.`` would tear apart a quoted component that
    legitimately contains a dot (``[my.db].[dbo].[order.items]`` is three
    parts, not five). Inside brackets, ``]]`` is an escaped literal ``]``.
    """
    parts: list[str] = []
    current: list[str] = []
    in_bracket = False
    index = 0
    while index < len(raw):
        char = raw[index]
        if in_bracket:
            if char == "]":
                if index + 1 < len(raw) and raw[index + 1] == "]":
                    current.append("]")
                    index += 2
                    continue
                in_bracket = False
            else:
                current.append(char)
        elif char == "[":
            in_bracket = True
        elif char == ".":
            parts.append("".join(current))
            current = []
        else:
            current.append(char)
        index += 1
    parts.append("".join(current))
    return parts


def parse_base_object_name(
    base_object_name: str,
    synonym_database: str,
) -> tuple[SynonymTarget | None, SynonymUnresolvedReason | None]:
    """Normalize ``sys.synonyms.base_object_name`` into a three-part target.

    Returns exactly one of ``(target, None)`` or ``(None, reason)``. An
    omitted schema resolves at runtime to the calling user's default
    schema, which is not knowable at ingestion time; ``dbo`` is assumed
    because it is the default for the overwhelming majority of SQL
    Server principals.
    """
    if not base_object_name or not base_object_name.strip():
        return None, SynonymUnresolvedReason.UNRESOLVED
    parts = split_sql_server_identifier(base_object_name.strip())
    if len(parts) == 4:
        if parts[0] == "":
            parts = parts[1:]
        else:
            return None, SynonymUnresolvedReason.REMOTE_TARGET_UNMAPPED
    if len(parts) == 3:
        database, schema_name, table = parts
    elif len(parts) == 2:
        database, (schema_name, table) = synonym_database, parts
    elif len(parts) == 1:
        database, schema_name, table = synonym_database, DEFAULT_MSSQL_SCHEMA, parts[0]
    else:
        return None, SynonymUnresolvedReason.UNRESOLVED
    if not table:
        return None, SynonymUnresolvedReason.UNRESOLVED
    return (
        SynonymTarget(
            database=database or synonym_database,
            schema_name=schema_name or DEFAULT_MSSQL_SCHEMA,
            table=table,
        ),
        None,
    )


class SynonymMap:
    """Target FQN -> alias FQNs, with consumption tracking.

    Bounded by an explicit target cap: the map is built from a
    whole-service ``sys.synonyms`` snapshot, so on a pathological catalog
    it would otherwise grow without limit and exhaust memory mid-run.
    """

    def __init__(self, max_entries: int = MAX_SYNONYM_ENTRIES) -> None:
        self._max_entries = max_entries
        # Keyed on the case-folded target FQN: SQL Server's default
        # collation is case-insensitive, so ``base_object_name`` casing
        # routinely disagrees with the target table's stored casing.
        # Folding only the key — never the alias values — keeps lookups
        # collation-correct without mangling what lands in aliases[].
        self._targets: dict[str, set[str]] = {}
        self._consumed: set[str] = set()
        self._explicit_unresolved: list[tuple[str, str]] = []
        self._cap_warned = False
        self._unresolved_cap_warned = False

    def add(self, target_fqn: str, alias_fqn: str) -> bool:
        key = target_fqn.casefold()
        if key not in self._targets and len(self._targets) >= self._max_entries:
            if not self._cap_warned:
                logger.warning(
                    "Synonym map reached its cap of %d targets; "
                    "further synonyms are ignored for this run",
                    self._max_entries,
                )
                self._cap_warned = True
            return False
        self._targets.setdefault(key, set()).add(alias_fqn)
        return True

    def aliases_for(self, target_fqn: str) -> list[str] | None:
        """Return sorted aliases for a target; marks the target consumed.

        Calling this signals that the target was ingested and excludes
        it from ``unresolved()`` reporting. It is meant to be called
        once per target, when the table is produced.
        """
        key = target_fqn.casefold()
        aliases = self._targets.get(key)
        if not aliases:
            return None
        self._consumed.add(key)
        return sorted(aliases)

    def record_unresolved(self, alias_fqn: str, reason: SynonymUnresolvedReason) -> None:
        if len(self._explicit_unresolved) >= self._max_entries:
            if not self._unresolved_cap_warned:
                logger.warning(
                    "Unresolved synonym list reached its cap of %d; "
                    "further unresolved entries are ignored for this run",
                    self._max_entries,
                )
                self._unresolved_cap_warned = True
            return
        self._explicit_unresolved.append((alias_fqn, reason.value))

    def unresolved(self) -> list[tuple[str, str]]:
        never_consumed = [
            (alias_fqn, SynonymUnresolvedReason.UNRESOLVED.value)
            for target_fqn, aliases in self._targets.items()
            if target_fqn not in self._consumed
            for alias_fqn in sorted(aliases)
        ]
        return self._explicit_unresolved + never_consumed

    def is_empty(self) -> bool:
        return not self._targets


def build_synonym_map(
    list_synonyms: Callable[[str], Iterable[SynonymRow]],
    database_names: list[str],
    fqn_builder: Callable[[str, str, str], str],
    max_entries: int = MAX_SYNONYM_ENTRIES,
) -> SynonymMap:
    """Sweep synonyms across every in-scope database, indexed by target FQN.

    Runs before any table is produced, because a synonym's target
    commonly lives in a different database than the synonym itself and
    the alias has to be attached to the target's create request. A
    database that cannot be read (dropped mid-run, offline, or no VIEW
    DEFINITION grant) is logged and skipped: partial synonym coverage
    is better than no metadata at all.
    """
    synonym_map = SynonymMap(max_entries=max_entries)
    for database_name in database_names:
        try:
            rows = list_synonyms(database_name)
        except Exception as exc:
            logger.warning(
                "Could not read synonyms from database [%s]: %s", database_name, exc
            )
            continue
        for row in rows:
            alias_fqn = fqn_builder(database_name, row.synonym_schema, row.synonym_name)
            target, reason = parse_base_object_name(row.base_object_name, database_name)
            if reason is not None or target is None:
                synonym_map.record_unresolved(
                    alias_fqn, reason or SynonymUnresolvedReason.UNRESOLVED
                )
                continue
            synonym_map.add(
                target_fqn=fqn_builder(target.database, target.schema_name, target.table),
                alias_fqn=alias_fqn,
            )
    return synonym_map
