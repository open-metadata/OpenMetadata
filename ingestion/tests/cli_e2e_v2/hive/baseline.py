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
"""Hive source declarations: the common tables, v1's persons table and its view.

Hive enforces no keys and its SQLAlchemy dialect cannot render constraint DDL, so
the tables are declared as SQLAlchemy MetaData (the expectations derive from it)
and created with the Hive statements rendered here.
"""

from __future__ import annotations

from datetime import date, datetime
from decimal import Decimal
from typing import TYPE_CHECKING, Any

from sqlalchemy import CHAR, BigInteger, Boolean, Column, Date, DateTime, Float, Integer, Numeric, String, Table, Text

from ..features.database.common_baseline import (
    COMMON_CUSTOMER_ROWS,
    COMMON_TRANSACTION_ROWS,
    build_common_metadata,
)
from ..features.database.source import SqlSourceBaseline, TableSeed

if TYPE_CHECKING:
    from sqlalchemy import MetaData

# v1's fixture names, kept so the mapping to cli_e2e/test_cli_hive.py stays obvious.
NATIVE_TABLE = "persons"
NATIVE_VIEW = "view_persons"
NATIVE_TABLE_DESCRIPTION = "OpenMetadata Hive CLI table comment"
NATIVE_TABLE_UPDATED_DESCRIPTION = "Updated Hive persons fixture."
NATIVE_NAME_DESCRIPTION = "OpenMetadata Hive CLI column comment"
NATIVE_UPDATED_NAME = "Peter B. Parker"
PARTITION_COLUMN = "birthdate"
PARTITION_INTERVAL_YEARS = 30
# Birthdates this many years before the run date: three inside the window, three outside.
PARTITION_YEARS_INSIDE = (1, 10, 29)
PARTITION_YEARS_OUTSIDE = (31, 40, 60)
_NAMES = ("Peter Parker", "Bruce Banner", "Steve Rogers", "Natasha Romanoff", "Wanda Maximoff", "Diana Prince")


def _years_before(reference: date, years: int) -> date:
    """The same calendar day `years` earlier, stepping off 29 February."""
    day = 28 if (reference.month, reference.day) == (2, 29) else reference.day
    return date(reference.year - years, reference.month, day)


def native_rows(reference: date) -> list[dict[str, Any]]:
    """v1's six persons, with birthdates anchored to `reference` so the partition window stays stable."""
    birthdates = [_years_before(reference, years) for years in (*PARTITION_YEARS_INSIDE, *PARTITION_YEARS_OUTSIDE)]
    return [
        {"person_id": index, "full_name": name, PARTITION_COLUMN: birthdate}
        for index, (name, birthdate) in enumerate(zip(_NAMES, birthdates, strict=True), start=1)
    ]


NATIVE_COLUMN_NAMES: tuple[str, ...] = ("person_id", "full_name", PARTITION_COLUMN)


def _declare_persons(metadata: MetaData) -> None:
    Table(
        NATIVE_TABLE,
        metadata,
        Column("person_id", Integer),
        Column("full_name", String(255), comment=NATIVE_NAME_DESCRIPTION),
        Column(PARTITION_COLUMN, Date),
        comment=NATIVE_TABLE_DESCRIPTION,
    )


def _hive_type(column: Column) -> str:
    kind = column.type
    # Order matters: BigInteger is an Integer, CHAR and Text are Strings.
    if isinstance(kind, BigInteger):
        return "BIGINT"
    if isinstance(kind, Integer):
        return "INT"
    if isinstance(kind, CHAR):
        return f"CHAR({kind.length})"
    if isinstance(kind, Text):
        return "STRING"
    if isinstance(kind, String):
        return f"VARCHAR({kind.length})"
    if isinstance(kind, Boolean):
        return "BOOLEAN"
    if isinstance(kind, DateTime):
        return "TIMESTAMP"
    if isinstance(kind, Date):
        return "DATE"
    if isinstance(kind, Float):
        return "DOUBLE"
    if isinstance(kind, Numeric):
        return f"DECIMAL({kind.precision},{kind.scale})"
    raise ValueError(f"{column.table.name}.{column.name}: no Hive type for {kind!r}")


def _quote_text(value: str) -> str:
    return "'" + value.replace("\\", "\\\\").replace("'", "\\'") + "'"


def hive_literal(value: Any) -> str:
    """Render one seed value as a Hive literal; seeds are fixed test data, not input."""
    if value is None:
        return "NULL"
    if isinstance(value, bool):
        return "TRUE" if value else "FALSE"
    if isinstance(value, (int, float, Decimal)):
        return str(value)
    if isinstance(value, datetime):
        return f"TIMESTAMP '{value.isoformat(sep=' ')}'"
    if isinstance(value, date):
        return f"DATE '{value.isoformat()}'"
    if isinstance(value, str):
        return _quote_text(value)
    raise ValueError(f"No Hive literal for {value!r}")


def create_table_statement(table: Table) -> str:
    columns = ",\n  ".join(
        f"`{column.name}` {_hive_type(column)}" + (f" COMMENT {_quote_text(column.comment)}" if column.comment else "")
        for column in table.columns
    )
    comment = f"\nCOMMENT {_quote_text(table.comment)}" if table.comment else ""
    return f"CREATE TABLE {table.schema}.`{table.name}` (\n  {columns}\n){comment}"


def insert_statement(table: Table, rows: list[dict[str, Any]]) -> str:
    """One multi-row INSERT: each Hive INSERT is a job, so a table is seeded in one."""
    names = [column.name for column in table.columns]
    values = ",\n  ".join("(" + ", ".join(hive_literal(row[name]) for name in names) + ")" for row in rows)
    return f"INSERT INTO {table.schema}.`{table.name}` ({', '.join(f'`{name}`' for name in names)}) VALUES\n  {values}"


def build_hive_baseline(schema: str, *, reference: date | None = None) -> SqlSourceBaseline:
    """Declare one owned Hive database (an OM schema)."""
    metadata = build_common_metadata(schema)
    _declare_persons(metadata)
    columns = ", ".join(NATIVE_COLUMN_NAMES)
    return SqlSourceBaseline(
        metadata=metadata,
        seeds=[
            TableSeed("customers", COMMON_CUSTOMER_ROWS),
            TableSeed("transactions", COMMON_TRANSACTION_ROWS),
            TableSeed(NATIVE_TABLE, native_rows(reference or date.today())),
        ],
        ddl=[
            # Columns are projected by name, so the stored view text carries every column edge.
            f"CREATE VIEW {schema}.{NATIVE_VIEW} AS SELECT {columns} FROM {schema}.{NATIVE_TABLE}",
        ],
    )
