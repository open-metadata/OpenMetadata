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
from sqlalchemy import BigInteger, ColumnElement, Float, Numeric, String, case, column, literal
from sqlalchemy.dialects import mssql

from metadata.profiler.orm.functions.length import LenFn
from metadata.profiler.orm.functions.random_num import RandomNumFn
from metadata.profiler.orm.functions.sum import SumFn


def test_random_num_widens_checksum_before_abs():
    sql = str(RandomNumFn().compile(dialect=mssql.dialect()))

    assert sql.upper() == "ABS(CAST(CHECKSUM(NEWID()) AS BIGINT))"


@pytest.mark.parametrize(
    ("expression", "expected"),
    [
        (column("amount", Numeric(38, 12)), "SUM(amount)"),
        (column("ratio", Float), "SUM(ratio)"),
        (literal(10**18, BigInteger), "SUM(CAST(1000000000000000000 AS DECIMAL(38,0)))"),
        (LenFn(column("name", String)), "SUM(CAST(LEN(name) AS DECIMAL(38,0)))"),
        (
            case((column("amount").is_(None), 1), else_=0),
            "SUM(CAST(CASE WHEN (amount IS NULL) THEN 1 ELSE 0 END AS DECIMAL(38,0)))",
        ),
    ],
)
def test_sum_preserves_fractions_and_widens_integers(expression: ColumnElement[object], expected: str):
    sql = SumFn(expression).compile(dialect=mssql.dialect(), compile_kwargs={"literal_binds": True})

    assert str(sql) == expected
