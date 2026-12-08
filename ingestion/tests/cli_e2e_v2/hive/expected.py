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
"""Authored Hive catalog expectations, independent of connector parsers."""

from __future__ import annotations

from dataclasses import replace
from typing import TYPE_CHECKING

from sqlalchemy import DateTime, Float, Text

from metadata.generated.schema.entity.data.table import Constraint, DataType, TableType
from metadata.generated.schema.entity.services.databaseService import DatabaseServiceType

from ..features.database.catalog.derive import derive_expected_service
from ..features.database.catalog.type_map import CORE_TYPE_MAP, TypeMap
from .baseline import NATIVE_TABLE, NATIVE_TABLE_DESCRIPTION, NATIVE_VIEW, build_hive_baseline
from .connector import HIVE_DATABASE

if TYPE_CHECKING:
    from collections.abc import Collection

    from ..features.database.catalog.types import ExpectedService, ExpectedTable

HIVE_TYPE_MAP: TypeMap = {
    **CORE_TYPE_MAP,
    # The baseline renders TEXT as STRING, DATETIME as TIMESTAMP and FLOAT as DOUBLE.
    Text: DataType.STRING,
    DateTime: DataType.TIMESTAMP,
    Float: DataType.DOUBLE,
}


def _unconstrained(table: ExpectedTable) -> ExpectedTable:
    """Hive enforces no keys and reports every column nullable."""
    return replace(table, columns=[replace(column, constraint=Constraint.NULL) for column in table.columns])


def hive_expected(
    service_name: str,
    *,
    schema: str,
    tables: Collection[str] | None = None,
    native_table_description: str = NATIVE_TABLE_DESCRIPTION,
) -> ExpectedService:
    """Return the expected Hive catalog for `service_name`.

    `tables=None` returns the full catalog; `tables=[...]` keeps only the named
    entities, for the complete-inventory filter checks.
    """
    metadata = build_hive_baseline(schema).metadata
    expected = derive_expected_service(
        service_name=service_name,
        service_type=DatabaseServiceType.Hive,
        metadata=metadata,
        type_map=HIVE_TYPE_MAP,
        database=HIVE_DATABASE,
    )
    declared = expected.databases[0].schemas[0]
    native = next(table for table in declared.tables if table.name == NATIVE_TABLE)
    view = replace(
        native,
        name=NATIVE_VIEW,
        table_type=TableType.View,
        description=None,
        columns=[replace(column, description=None) for column in native.columns],
    )
    declared.tables[:] = [
        _unconstrained(replace(table, description=native_table_description) if table.name == NATIVE_TABLE else table)
        for table in [*declared.tables, view]
    ]
    if tables is not None:
        kept = set(tables)
        declared.tables[:] = [table for table in declared.tables if table.name in kept]
    return expected
