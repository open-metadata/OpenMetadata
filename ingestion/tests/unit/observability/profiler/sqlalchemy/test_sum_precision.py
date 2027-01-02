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

"""Regression tests for SUM input precision on Trino, Presto and Athena."""

import pytest
from sqlalchemy import BigInteger, Float, Numeric, column
from sqlalchemy.engine.default import DefaultDialect

from metadata.profiler.orm.functions.sum import SumFn
from metadata.profiler.orm.registry import Dialects


@pytest.mark.parametrize("dialect_name", [Dialects.Trino, Dialects.Presto, Dialects.Athena])
@pytest.mark.parametrize(
    ("column_type", "expected_sql"),
    [
        pytest.param(Numeric(10, 2), "COALESCE(SUM(amount),0)", id="decimal"),
        pytest.param(Float(), "COALESCE(SUM(amount),0)", id="float"),
        pytest.param(BigInteger(), "COALESCE(SUM(CAST(amount AS DECIMAL(38,0))),0)", id="bigint"),
    ],
)
def test_sum_preserves_fractions_and_widens_integers(
    dialect_name: str, column_type: Numeric | Float | BigInteger, expected_sql: str
):
    dialect = DefaultDialect()
    dialect.name = dialect_name
    sql = str(SumFn(column("amount", column_type)).compile(dialect=dialect))

    assert sql == expected_sql
