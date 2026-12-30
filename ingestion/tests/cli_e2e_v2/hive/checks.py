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
"""Hive-specific persisted-state checks: native sample values."""

from __future__ import annotations

from datetime import date

from metadata.ingestion.ometa.utils import model_str

from ..features.database.entities import entity_exists
from .baseline import NATIVE_COLUMN_NAMES, native_rows


def native_sample_rows(table) -> list[dict]:
    """Return the persisted sample of the native table as {column: value} rows ordered by id."""
    entity_exists(table)
    fqn = model_str(table.fullyQualifiedName)
    assert table.sampleData is not None, f"{fqn}: sample data missing"
    names = [model_str(name) for name in table.sampleData.columns]
    assert sorted(names) == sorted(NATIVE_COLUMN_NAMES), f"{fqn}: sample columns {names!r}"
    rows = [dict(zip(names, row, strict=True)) for row in table.sampleData.rows]
    return sorted(rows, key=lambda row: int(row["person_id"]))


def native_samples_match(seeded: date, *, first_name: str | None = None):
    """Every seeded row, with the first row's name possibly replaced by a mutation.

    `seeded` is the reference date the source's birthdates were anchored to.
    """
    expected_rows = native_rows(seeded)
    if first_name is not None:
        expected_rows[0] = {**expected_rows[0], "full_name": first_name}

    def check(table) -> None:
        rows = native_sample_rows(table)
        assert len(rows) == len(expected_rows), f"sample rows: expected {len(expected_rows)}, got {len(rows)}"
        for actual, expected in zip(rows, expected_rows, strict=True):
            for name, value in expected.items():
                # Samples persist dates as text; compare their calendar value.
                observed = str(actual[name]) if isinstance(value, date) else actual[name]
                wanted = value.isoformat() if isinstance(value, date) else value
                assert observed == wanted, f"{name} sample: expected {wanted!r}, got {observed!r}"

    return check


def sample_row_count(expected: int):
    def check(table):
        entity_exists(table)
        assert table.sampleData is not None, "sample data missing"
        actual = len(table.sampleData.rows)
        assert actual == expected, f"sample rows: expected {expected}, got {actual}"

    return check
