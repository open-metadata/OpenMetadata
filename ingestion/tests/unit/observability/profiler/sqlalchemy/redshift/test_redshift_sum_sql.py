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

import pytest
from sqlalchemy import BigInteger, Float, Numeric, column
from sqlalchemy_redshift.dialect import RedshiftDialect

from metadata.profiler.orm.functions.sum import SumFn


@pytest.mark.parametrize(
    "column_type, expected",
    [
        pytest.param(Numeric(10, 2), "SUM(amount)", id="decimal"),
        pytest.param(Float(), "SUM(amount)", id="float"),
        pytest.param(BigInteger(), "SUM(CAST(amount AS Decimal(38,0)))", id="bigint"),
    ],
)
def test_redshift_sum_widens_only_integer_inputs(column_type, expected):
    expression = SumFn(column("amount", column_type))

    assert str(expression.compile(dialect=RedshiftDialect())) == expected
