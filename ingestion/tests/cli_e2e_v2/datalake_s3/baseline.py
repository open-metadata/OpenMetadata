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
"""The files every test uploads under its owned prefix, and the tables OpenMetadata files them as.

One small dataset is written in each format the S3 reader infers columns from, so a regression in
one reader shows up as one wrong table instead of a count that is off by one.
"""

from __future__ import annotations

import io
import json
from datetime import datetime

import pandas as pd

from metadata.generated.schema.entity.data.table import DataType

# (id, region, amount, paid)
SALES = (
    (1, "north", 10.5, True),
    (2, "south", 20.25, False),
    (3, "east", 30.0, True),
    (4, "west", 40.75, False),
    (5, "north", 50.5, True),
)
SALES_COLUMNS = ("id", "region", "amount", "paid")
SALES_TYPES = {"id": DataType.INT, "region": DataType.STRING, "amount": DataType.FLOAT, "paid": DataType.BOOLEAN}

# (id, kind, user)
EVENTS = ((1, "login", "ada"), (2, "click", "ada"), (3, "logout", "grace"))
EVENTS_TYPES = {"id": DataType.INT, "kind": DataType.STRING, "user": DataType.STRING}

# The CSV rewritten with one more column, for the re-ingest scenario.
SALES_WITH_CHANNEL = tuple((*row, "web" if row[0] % 2 else "store") for row in SALES)
SALES_WITH_CHANNEL_COLUMNS = (*SALES_COLUMNS, "channel")
SALES_WITH_CHANNEL_TYPES = {**SALES_TYPES, "channel": DataType.STRING}

ORDERS_TYPES = {
    "id": DataType.INT,
    "total": DataType.FLOAT,
    "note": DataType.STRING,
    "shipped": DataType.BOOLEAN,
    "placed_at": DataType.DATETIME,
}
ORDERS_ROWS = 4

CSV_TABLE = "sales/sales.csv"
TSV_TABLE = "sales/sales.tsv"
JSON_TABLE = "events/events.json"
JSONL_TABLE = "events/events.jsonl"
PARQUET_TABLE = "orders/orders.parquet"
# A file with no supported extension: listed by S3, never filed as a table.
UNSUPPORTED_FILE = "notes/readme.txt"

# Relative key → expected column types, for every file that becomes a table.
TABLES: dict[str, dict[str, DataType]] = {
    CSV_TABLE: SALES_TYPES,
    TSV_TABLE: SALES_TYPES,
    JSON_TABLE: EVENTS_TYPES,
    JSONL_TABLE: EVENTS_TYPES,
    PARQUET_TABLE: ORDERS_TYPES,
}


def _delimited(separator: str) -> bytes:
    lines = [separator.join(SALES_COLUMNS)]
    lines += [separator.join(str(value) for value in row) for row in SALES]
    return ("\n".join(lines) + "\n").encode()


def _events() -> list[dict]:
    return [dict(zip(("id", "kind", "user"), row, strict=True)) for row in EVENTS]


def _parquet() -> bytes:
    frame = pd.DataFrame(
        {
            "id": pd.Series(range(1, ORDERS_ROWS + 1), dtype="int64"),
            "total": pd.Series([9.5, 19.0, 28.5, 38.0], dtype="float64"),
            "note": ["first", "second", "third", "fourth"],
            "shipped": pd.Series([True, False, True, True], dtype="bool"),
            "placed_at": pd.to_datetime([datetime(2026, 1, day) for day in range(1, ORDERS_ROWS + 1)]),
        }
    )
    buffer = io.BytesIO()
    frame.to_parquet(buffer, index=False)
    return buffer.getvalue()


def sales_csv(rows: tuple[tuple, ...] = SALES, columns: tuple[str, ...] = SALES_COLUMNS) -> bytes:
    lines = [",".join(columns)] + [",".join(str(value) for value in row) for row in rows]
    return ("\n".join(lines) + "\n").encode()


def build_files() -> dict[str, bytes]:
    """Relative key → object body."""
    return {
        CSV_TABLE: sales_csv(),
        TSV_TABLE: _delimited("\t"),
        JSON_TABLE: json.dumps(_events()).encode(),
        JSONL_TABLE: "\n".join(json.dumps(event) for event in _events()).encode(),
        PARQUET_TABLE: _parquet(),
        UNSUPPORTED_FILE: b"not a table\n",
    }
