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

"""Histogram regressions shared by the SQL and pandas profilers."""

import pytest
from pandas import DataFrame
from sqlalchemy import BigInteger, Column, create_engine, literal, select
from sqlalchemy.orm import Session

from metadata.profiler.metrics.hybrid.histogram import Histogram
from metadata.profiler.metrics.static.max import Max
from metadata.profiler.metrics.static.min import Min
from metadata.profiler.processor.runner import PandasRunner


@pytest.mark.parametrize(
    "minimum,iqr,dtype,expected",
    [
        (2**53, 1, "int64", [2]),
        (2**53, 0.5, "uint64", [1, 1]),
        (-(2**53) - 1, 0.5, "int64", [1, 1]),
    ],
)
def test_histogram_preserves_adjacent_large_integers(minimum, iqr, dtype, expected):
    maximum = minimum + 1
    column = Column("id", BigInteger)
    histogram = Histogram(column)
    results = {"valuesCount": 2, "interQuartileRange": iqr, "min": minimum, "max": maximum}

    sample = select(literal(minimum).label("id")).union_all(select(literal(maximum))).subquery()
    with Session(create_engine("sqlite://")) as session:
        sql_result = histogram.fn(sample, results, session)

    runner = PandasRunner.from_dataframe(DataFrame({"id": [minimum, maximum]}, dtype=dtype))
    pandas_result = histogram.df_fn(
        {**results, "min": Min(column).df_fn(runner), "max": Max(column).df_fn(runner)}, runner
    )

    assert sql_result is not None
    assert sql_result["frequencies"] == expected
    assert pandas_result == sql_result
