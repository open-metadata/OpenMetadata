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
"""Datalake checks: exact tables, file formats, inferred columns and persisted samples."""

from __future__ import annotations

from typing import TYPE_CHECKING

from metadata.ingestion.ometa.utils import model_str

from ..features.database.entities import entity_exists
from .connector import DATALAKE_DATABASE

if TYPE_CHECKING:
    from metadata.generated.schema.entity.data.table import DataType

    from .connector import DatalakeContext


def _format(key: str) -> str:
    return key.rsplit(".", 1)[-1]


def catalog_has_tables(datalake: DatalakeContext, tables: dict[str, dict[str, DataType]]):
    """The owned service holds exactly these tables, each with its format and inferred columns."""
    expected = {datalake.table_name(key): (_format(key), types) for key, types in tables.items()}

    def check(snapshot):
        assert snapshot.service is not None, "service missing"
        assert [model_str(item.name) for item in snapshot.databases] == [DATALAKE_DATABASE]
        assert [model_str(item.name) for item in snapshot.schemas] == [datalake.source.bucket.name]
        actual = {model_str(table.name): table for table in snapshot.tables if not table.deleted}
        assert set(actual) == set(expected), f"tables: expected {sorted(expected)}, got {sorted(actual)}"
        for name, (file_format, types) in expected.items():
            table = actual[name]
            assert table.fileFormat is not None and table.fileFormat.value == file_format, (
                f"{name} file format: {table.fileFormat}"
            )
            columns = {model_str(item.name): item.dataType for item in table.columns}
            assert columns == types, f"{name} columns: expected {types}, got {columns}"

    return check


def sample_rows(table, columns: tuple[str, ...]) -> list[dict]:
    """The persisted sample as {column: value} rows ordered by the first column."""
    entity_exists(table)
    fqn = model_str(table.fullyQualifiedName)
    assert table.sampleData is not None, f"{fqn}: sample data missing"
    names = [model_str(name) for name in table.sampleData.columns]
    assert sorted(names) == sorted(columns), f"{fqn}: sample columns {names!r}"
    rows = [dict(zip(names, row, strict=True)) for row in table.sampleData.rows]
    return sorted(rows, key=lambda row: int(row[columns[0]]))


def samples_match(columns: tuple[str, ...], expected: tuple[tuple, ...]):
    """Every expected row's values, in order; numbers compare by value, whatever JSON type they came back as."""

    def check(table):
        rows = sample_rows(table, columns)
        assert len(rows) == len(expected), f"sample rows: expected {len(expected)}, got {len(rows)}"
        for actual, wanted in zip(rows, expected, strict=True):
            assert [actual[name] for name in columns] == list(wanted), f"sample row: expected {wanted}, got {actual}"

    return check


def sample_row_count(expected: int):
    def check(table):
        entity_exists(table)
        assert table.sampleData is not None, "sample data missing"
        actual = len(table.sampleData.rows)
        assert actual == expected, f"sample rows: expected {expected}, got {actual}"

    return check
