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
from sqlalchemy import REAL, Column, MetaData, Numeric, Table, create_engine, select

from metadata.profiler.orm.functions.sum import SumFn


@pytest.mark.parametrize("value_type", [REAL(), Numeric(5, 2)], ids=["real", "numeric"])
def test_default_sum_preserves_fractional_values(value_type: Numeric):
    table = Table("samples", MetaData(), Column("value", value_type))
    with create_engine("sqlite://").begin() as connection:
        table.create(connection)
        connection.execute(table.insert(), [{"value": 0.75}, {"value": 0.75}])

        assert connection.scalar(select(SumFn(table.c.value))) == 1.5
