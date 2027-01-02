#  Copyright 2024 Collate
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
Define constraints helper methods useful for the metadata ingestion
"""

from collections.abc import Iterable

from metadata.generated.schema.entity.data.table import (
    Column,
    Constraint,
    ConstraintType,
    RelationshipType,
    TableConstraint,
)
from metadata.ingestion.ometa.utils import model_str


def resolve_name(name: str, candidates: Iterable[str]) -> str | None:
    """
    Map a source identifier to the name stored in OpenMetadata.

    Sources with case-insensitive identifiers can report a table or column name in a different
    case than it was created with (for example, SQLite keeps `REFERENCES country(id)` as written
    even when the parent table is `Country`, and MySQL keeps FK column names as written), while
    the server matches names case-sensitively. An exact match wins, then a single
    case-insensitive match. Returns None if no candidate matches or several do.
    """
    stored_names = list(candidates)
    if name in stored_names:
        return name
    case_insensitive_matches = [stored for stored in stored_names if stored.lower() == name.lower()]
    if len(case_insensitive_matches) == 1:
        return case_insensitive_matches[0]
    return None


def resolve_column_names(column_names: list[str], columns: list[Column]) -> list[str] | None:
    """
    Map column names reported by the source to the names stored for the table.
    """
    stored_names = [model_str(col.name) for col in columns or []]
    resolved = []
    for name in column_names:
        matched = resolve_name(name, stored_names)
        if matched is None:
            return None
        resolved.append(matched)
    return resolved


def _unique_keys(columns: list[Column], table_constraints: list[TableConstraint] | None) -> list[set[str]]:
    """
    Unique keys of a table as sets of stored column names.

    Composite keys live only in table-level constraints (their member columns carry no
    column constraint), while several column-level PRIMARY_KEY markers state one composite
    key when no table-level PRIMARY_KEY is declared
    (ADR:2026-11-13-column-uniqueness-means-the-column-alone-is-unique).
    """
    stored_names = [model_str(col.name) for col in columns or []]
    keys: list[set[str]] = []
    has_table_primary_key = False
    for table_constraint in table_constraints or []:
        if table_constraint.constraintType not in {ConstraintType.PRIMARY_KEY, ConstraintType.UNIQUE}:
            continue
        if not table_constraint.columns:
            continue
        resolved = [resolve_name(name, stored_names) for name in table_constraint.columns]
        if table_constraint.constraintType == ConstraintType.PRIMARY_KEY and any(resolved):
            has_table_primary_key = True
        if all(resolved):
            keys.append({name for name in resolved if name is not None})
    primary_key_markers = set()
    for col in columns or []:
        if col.constraint in {Constraint.UNIQUE, Constraint.NOT_NULL_UNIQUE}:
            keys.append({model_str(col.name)})
        elif col.constraint == Constraint.PRIMARY_KEY:
            primary_key_markers.add(model_str(col.name))
    if primary_key_markers and not has_table_primary_key:
        keys.append(primary_key_markers)
    return keys


def _covers_unique_key(
    column_names: list[str] | None,
    columns: list[Column],
    table_constraints: list[TableConstraint] | None,
) -> bool:
    """
    Whether the named columns cover a unique key of the table, so their tuple is unique.
    A proper subset of a composite key does not cover it.
    """
    if not column_names:
        return False
    stored_names = [model_str(col.name) for col in columns or []]
    resolved = {resolve_name(name, stored_names) for name in column_names}
    resolved.discard(None)
    return any(key and key <= resolved for key in _unique_keys(columns, table_constraints))


def get_relationship_type(
    column: dict,
    referred_table_columns: list[Column],
    columns: list[Column],
    referred_table_constraints: list[TableConstraint] | None = None,
    table_constraints: list[TableConstraint] | None = None,
) -> str:
    """
    Determine the type of relationship (one-to-one, one-to-many, etc.)
    """
    is_unique_in_current_table = _covers_unique_key(column.get("constrained_columns"), columns, table_constraints)

    is_unique_in_referred_table = _covers_unique_key(
        column.get("referred_columns"), referred_table_columns, referred_table_constraints
    )

    if is_unique_in_current_table and is_unique_in_referred_table:
        return RelationshipType.ONE_TO_ONE
    if is_unique_in_current_table:
        return RelationshipType.ONE_TO_MANY
    if is_unique_in_referred_table:
        return RelationshipType.MANY_TO_ONE
    return RelationshipType.MANY_TO_MANY
