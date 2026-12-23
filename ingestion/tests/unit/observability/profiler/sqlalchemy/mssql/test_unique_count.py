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

import pytest
from sqlalchemy import NVARCHAR, TEXT, column, func
from sqlalchemy.dialects.mssql import NTEXT, dialect

from metadata.generated.schema.entity.data.table import Column, DataType
from metadata.generated.schema.entity.services.databaseService import DatabaseServiceType
from metadata.profiler.metrics.static.distinct_count import DistinctCount
from metadata.profiler.orm.converter.base import build_orm_col
from metadata.profiler.orm.functions.length import LenFn
from metadata.profiler.orm.functions.unique_count import _get_unique_count_expressions
from metadata.profiler.orm.registry import Dialects
from metadata.profiler.orm.types.custom_image import CustomImage


@pytest.mark.parametrize(
    ("column_type", "expected_group", "expected_count"),
    [
        (NTEXT(), "convert(NVARCHAR(max), value)", "count(cast(value as NVARCHAR(max)))"),
        (NVARCHAR(256), "value", "count(value)"),
        (TEXT(), "convert(VARCHAR(max), value)", "count(cast(value as [nvarchar]))"),
        (CustomImage(), "convert(VARBINARY(max), value)", "count(cast(value as [varbinary]))"),
    ],
)
def test_mssql_unique_count_expressions(column_type, expected_group, expected_count):
    group_expr, count_expr = _get_unique_count_expressions(column("value", column_type), Dialects.MSSQL)

    assert str(group_expr.compile(dialect=dialect())) == expected_group
    assert str(func.count(count_expr).compile(dialect=dialect())) == expected_count


@pytest.mark.parametrize("service_type", [DatabaseServiceType.Mssql, DatabaseServiceType.AzureSQL])
def test_catalog_ntext_is_converted_for_mssql_metrics(service_type):
    col = build_orm_col(0, Column(name="value", dataType=DataType.NTEXT), service_type)
    group_expr, count_expr = _get_unique_count_expressions(col, Dialects.MSSQL)

    assert isinstance(col.type, NTEXT)
    assert str(group_expr.compile(dialect=dialect())) == "convert(NVARCHAR(max), value)"
    assert str(func.count(count_expr).compile(dialect=dialect())) == "count(cast(value as NVARCHAR(max)))"
    assert str(LenFn(col).compile(dialect=dialect())) == "LEN(CAST(value as NVARCHAR(max)))"
    assert str(DistinctCount(col).fn().compile(dialect=dialect())) == "count(DISTINCT cast(value as NVARCHAR(max)))"
