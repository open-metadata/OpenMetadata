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

"""
Test Metrics behavior
"""

import logging
import os
import sys
from datetime import datetime
from unittest import TestCase, mock
from unittest.mock import Mock, patch
from uuid import uuid4

import pytest
from pandas import NA, DataFrame
from pandas.errors import ParserError
from sqlalchemy import TEXT, Column, Date, DateTime, Float, Integer, String, Time
from sqlalchemy.orm import DeclarativeBase

from metadata.generated.schema.entity.data.table import Column as EntityColumn
from metadata.generated.schema.entity.data.table import ColumnName, DataType, Table
from metadata.generated.schema.entity.services.connections.database.datalakeConnection import (
    DatalakeConnection,
)
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.profiler.interface.pandas.profiler_interface import (
    PandasProfilerInterface,
)
from metadata.profiler.metrics.core import add_props
from metadata.profiler.metrics.registry import Metrics
from metadata.profiler.processor.core import Profiler
from metadata.profiler.processor.runner import PandasRunner
from metadata.readers.dataframe.models import DatalakeColumnWrapper
from metadata.sampler.pandas.sampler import DatalakeSampler
from metadata.utils.logger import Loggers
from metadata.utils.sqa_like_column import SQALikeColumn


@pytest.mark.parametrize("error_type", [ParserError, OSError])
@pytest.mark.parametrize("partial", [False, True])
def test_row_count_propagates_read_errors(error_type, partial):
    error = error_type("read failed")

    def frames():
        if partial:
            yield DataFrame({"id": [1, 2]})
        raise error

    with pytest.raises(type(error)) as raised:
        Metrics.rowCount().df_fn(PandasRunner(frames, frames))
    assert raised.value is error


@pytest.mark.parametrize("chunks,expected", [(None, None), ((), 0), ((0,), 0), ((2, 3), 5)])
def test_row_count_counts_completed_reads(chunks, expected):
    def frames():
        return (DataFrame({"id": range(size)}) for size in chunks)

    runner = None if chunks is None else PandasRunner(frames, frames)
    assert Metrics.rowCount().df_fn(runner) == expected


@pytest.mark.parametrize("partial", [False, True])
def test_values_count_returns_none_on_chunk_failure(partial):
    def frames():
        if partial:
            yield DataFrame({"id": [1, 2]})
        yield DataFrame({"other": [3]})

    assert Metrics.valuesCount(Column("id", Integer)).df_fn(PandasRunner(frames, frames)) is None


@pytest.mark.parametrize("values,expected", [([None, None], 0), ([1, None, 2], 2)])
def test_values_count_counts_non_null_values(values, expected):
    runner = PandasRunner.from_dataframe(DataFrame({"id": values}))
    assert Metrics.valuesCount(Column("id", Integer)).df_fn(runner) == expected


@pytest.mark.parametrize("chunks", [[[2, 2, 0, 3]], [[2, 2], [0], [3]]])
def test_histogram_counts_in_bin_order(chunks: list[list[int]]):
    def frames():
        return (DataFrame({"id": values}) for values in chunks)

    results = {"valuesCount": 4, "min": 0, "max": 3}
    histogram = Metrics.histogram(Column("id", Integer)).df_fn(results, PandasRunner(frames, frames))

    assert histogram == {
        "boundaries": ["0 to 1.000", "1.000 to 2.000", "2.000 and up"],
        "frequencies": [1, 0, 3],
    }


def test_histogram_distinguishes_narrow_bins():
    runner = PandasRunner.from_dataframe(DataFrame({"value": [10.0, 10.00015, 10.00025, 10.0003]}))
    results = {"valuesCount": 4, "min": 10.0, "max": 10.0003}

    histogram = Metrics.histogram(Column("value", Float)).df_fn(results, runner)

    assert histogram == {
        "boundaries": ["10.0 to 10.0001", "10.0001 to 10.0002", "10.0002 and up"],
        "frequencies": [1, 1, 2],
    }


@pytest.mark.parametrize("expression,expected", [("^None$", 1), (".+", 2)])
def test_regex_count_ignores_missing_values(expression, expected):
    runner = PandasRunner.from_dataframe(DataFrame({"value": [None, NA, float("nan"), "None", "text"]}))
    metric = add_props(expression=expression)(Metrics.regexCount.value)(Column("value", String))
    assert metric.df_fn(runner) == expected


@pytest.mark.parametrize(
    "results,expected",
    [
        ({"valuesCount": None, "nullCount": 2}, None),
        ({"valuesCount": 2, "nullCount": None}, None),
        ({"nullCount": 2}, None),
        ({"valuesCount": 2}, None),
        ({"valuesCount": 0, "nullCount": 2}, 1.0),
        ({"valuesCount": 2, "nullCount": 0}, 0.0),
        ({"valuesCount": 0, "nullCount": 0}, None),
    ],
)
def test_null_ratio_requires_both_counts(results, expected):
    assert Metrics.nullProportion().fn(results) == expected


def test_first_quartile_returns_none_without_chunks():
    runner = PandasRunner(dataset=lambda: iter(()), raw_dataset=lambda: iter(()))
    assert Metrics.firstQuartile(Column("id", Integer)).df_fn(runner) is None


def test_sum_returns_none_on_invalid_middle_chunk():
    def frames():
        yield DataFrame({"id": [10]})
        yield DataFrame({"id": [1, "bad"]})
        yield DataFrame({"id": [5]})

    assert Metrics.sum(Column("id", Integer)).df_fn(PandasRunner(frames, frames)) is None


def test_sum_logs_unknown_column_when_unset(caplog):
    def frames():
        yield DataFrame({"id": [1, 2]})

    with caplog.at_level(logging.DEBUG, logger=Loggers.PROFILER.value):
        assert Metrics.sum().df_fn(PandasRunner(frames, frames)) is None

    assert any(
        level == logging.DEBUG and message.startswith("Error while computing sum for column <unknown>:")
        for _, level, message in caplog.record_tuples
    )


@pytest.mark.parametrize(
    "chunks,expected",
    [
        ([["first", [1], {"id": 2}, "last", None]], 4),
        ([["shared"], [[1], "shared", [1], {"id": 2}], [{"id": 2}, "once"]], 1),
        ([["[1]", [1]]], 2),
        ([[{"a": 1, "b": 2}], [{"b": 2, "a": 1}, {"a": 1, "b": 3}]], 1),
    ],
)
def test_unique_count_mixed_values(chunks, expected):
    frames = [DataFrame({"value": values}) for values in chunks]
    runner = PandasRunner(dataset=lambda: iter(frames), raw_dataset=lambda: iter(frames))
    column = SQALikeColumn(name="value", type=DataType.JSON)

    assert Metrics.uniqueCount.value(column).df_fn(runner) == expected


@pytest.mark.parametrize(
    "chunks",
    [
        [[1, [2]]],
        [[[2], 1]],
        [[1], [[2], 1, [2]]],
        [["[2]"], [[2]]],
    ],
)
def test_distinct_count_mixed_values(chunks):
    def frames():
        return (DataFrame({"value": values}) for values in chunks)

    column = SQALikeColumn(name="value", type=DataType.JSON)
    assert Metrics.distinctCount.value(column).df_fn(PandasRunner(frames, frames)) == 2


class Base(DeclarativeBase):
    pass


if sys.version_info < (3, 9):  # noqa: UP036
    pytest.skip(
        "requires python 3.9+ due to incompatibility with object patch",
        allow_module_level=True,
    )


class User(Base):
    __tablename__ = "users"
    id = Column(Integer, primary_key=True)
    name = Column(String(256))
    fullname = Column(String(256))
    nickname = Column(String(256))
    comments = Column(TEXT)
    age = Column(Integer)
    dob = Column(DateTime)  # date of birth
    tob = Column(Time)  # time of birth
    doe = Column(Date)  # date of employment


class FakeClient:
    def __init__(self):
        self._client = None


class FakeConnection:
    def __init__(self):
        self.client = FakeClient()


class DatalakeMetricsTest(TestCase):
    """
    Run checks on different metrics
    """

    import pandas as pd

    col_names = [  # noqa: RUF012
        "name",
        "fullname",
        "nickname",
        "comments",
        "age",
        "dob",
        "tob",
        "doe",
        "json",
        "array",
    ]
    root_dir = os.path.dirname(os.path.abspath(__file__))  # noqa: PTH100, PTH120
    csv_dir = "../custom_csv"
    df1 = pd.read_csv(os.path.join(root_dir, csv_dir, "test_datalake_metrics_1.csv"), names=col_names)  # noqa: PTH118
    df2 = pd.read_csv(os.path.join(root_dir, csv_dir, "test_datalake_metrics_2.csv"), names=col_names)  # noqa: PTH118

    @classmethod
    @mock.patch(
        "metadata.profiler.interface.profiler_interface.get_ssl_connection",
        return_value=FakeConnection(),
    )
    @mock.patch(
        "metadata.sampler.pandas.sampler.get_ssl_connection",
        return_value=FakeConnection(),
    )
    def setUpClass(cls, mock_get_connection, mock_sample_get_connection):
        """
        Setup the test class. We won't mock S3 with moto as we want to test that metrics are computed
        correctly on a list of dataframes.
        """
        import pandas as pd

        table_entity = Table(
            id=uuid4(),
            name="user",
            databaseSchema=EntityReference(id=uuid4(), type="databaseSchema", name="name"),
            fileFormat="csv",
            columns=[
                EntityColumn(
                    name=ColumnName("name"),
                    dataType=DataType.STRING,
                ),
                EntityColumn(
                    name=ColumnName("fullname"),
                    dataType=DataType.STRING,
                ),
                EntityColumn(
                    name=ColumnName("nickname"),
                    dataType=DataType.STRING,
                ),
                EntityColumn(
                    name=ColumnName("comments"),
                    dataType=DataType.STRING,
                ),
                EntityColumn(
                    name=ColumnName("age"),
                    dataType=DataType.INT,
                ),
                EntityColumn(
                    name=ColumnName("dob"),
                    dataType=DataType.DATETIME,
                ),
                EntityColumn(
                    name=ColumnName("tob"),
                    dataType=DataType.TIME,
                ),
                EntityColumn(
                    name=ColumnName("doe"),
                    dataType=DataType.DATE,
                ),
                EntityColumn(
                    name=ColumnName("json"),
                    dataType=DataType.JSON,
                ),
                EntityColumn(
                    name=ColumnName("array"),
                    dataType=DataType.ARRAY,
                ),
            ],
        )

        with (
            patch.object(
                DatalakeSampler,
                "get_dataframes",
                return_value=DatalakeColumnWrapper(
                    dataframes=lambda: iter(
                        [
                            cls.df1,
                            pd.concat([cls.df2, pd.DataFrame(index=cls.df1.index)]),
                        ]
                    ),
                    columns=None,
                    raw_data=None,
                ),
            ),
            patch.object(DatalakeSampler, "get_client", return_value=Mock()),
        ):
            sampler = DatalakeSampler(
                service_connection_config=DatalakeConnection(configSource={}),
                ometa_client=None,
                entity=table_entity,
            )
            cls.datalake_profiler_interface = PandasProfilerInterface(
                service_connection_config=DatalakeConnection(configSource={}),
                ometa_client=None,
                entity=table_entity,
                source_config=None,
                sampler=sampler,
                thread_count=None,
            )

    def test_count(self):
        """
        Check the Count metric
        """
        count = Metrics.valuesCount.value
        profiler = Profiler(
            count,
            profiler_interface=self.datalake_profiler_interface,
        )
        res = profiler.compute_metrics()._column_results

        # Note how we can get the result value by passing the metrics name
        assert res.get(User.name.name).get(Metrics.valuesCount.name) == 4

    def test_min(self):
        """
        Check the Min metric
        """
        min_age = Metrics.min.value
        profiler = Profiler(
            min_age,
            profiler_interface=self.datalake_profiler_interface,
        )
        res = profiler.compute_metrics()._column_results

        # Note how we can get the result value by passing the metrics name
        assert res.get(User.age.name).get(Metrics.min.name) == 30

    def test_std(self):
        """
        Check STD metric
        """
        std_age = Metrics.stddev.value
        profiler = Profiler(
            std_age,
            profiler_interface=self.datalake_profiler_interface,
        )
        res = profiler.compute_metrics()._column_results

        assert round(res.get(User.age.name).get(Metrics.stddev.name), 2) == 0.71

    def test_time(self):
        """
        Check Earliest Time Metric
        """
        earliest_time = Metrics.min.value
        profiler = Profiler(
            earliest_time,
            profiler_interface=self.datalake_profiler_interface,
        )
        res = profiler.compute_metrics()._column_results
        # string as min returns 0
        assert res.get(User.dob.name).get(Metrics.min.name) == 642902400000
        assert res.get(User.tob.name).get(Metrics.min.name) == 36091
        assert res.get(User.doe.name).get(Metrics.min.name) == 1257897600000

    def test_null_count(self):
        """
        Check null count
        """
        null_count = Metrics.nullCount.value
        profiler = Profiler(
            null_count,
            profiler_interface=self.datalake_profiler_interface,
        )
        res = profiler.compute_metrics()._column_results

        assert res.get(User.nickname.name).get(Metrics.nullCount.name) == 2

    def test_null_ratio(self):
        """
        Check composed metric run
        """
        count = Metrics.valuesCount.value
        null_count = Metrics.nullCount.value

        # Build the ratio based on the other two metrics
        null_ratio = Metrics.nullProportion.value

        profiler = Profiler(
            count,
            null_count,
            null_ratio,
            profiler_interface=self.datalake_profiler_interface,
        )
        res = profiler.compute_metrics()._column_results
        assert str(round(res.get(User.nickname.name).get(Metrics.nullProportion.name), 2)) == "0.33"

    def test_table_row_count(self):
        """
        Check Table Metric run
        """
        table_count = Metrics.rowCount.value
        profiler = Profiler(
            table_count,
            profiler_interface=self.datalake_profiler_interface,
        )
        res = profiler.compute_metrics()._table_results
        assert res.get(Metrics.rowCount.name) == 6

    def test_table_column_count(self):
        """
        Check Column Count metric
        """
        col_count = add_props(table=User)(Metrics.columnCount.value)
        profiler = Profiler(
            col_count,
            profiler_interface=self.datalake_profiler_interface,
        )
        res = profiler.compute_metrics()._table_results
        # Not counting id here
        assert res.get(Metrics.columnCount.name) == 10

    def test_avg(self):
        """
        Check avg for distinct types
        """

        # Integer
        avg = Metrics.mean.value
        res = (
            Profiler(
                avg,
                profiler_interface=self.datalake_profiler_interface,
            )
            .compute_metrics()
            ._column_results
        )

        assert round(res.get(User.age.name)[Metrics.mean.name], 2) == 31.0

        # String
        avg = Metrics.mean.value
        res = (
            Profiler(
                avg,
                profiler_interface=self.datalake_profiler_interface,
            )
            .compute_metrics()
            ._column_results
        )

        assert res.get(User.name.name)[Metrics.mean.name] == 4.0

        # Text
        avg = Metrics.mean.value
        res = (
            Profiler(
                avg,
                profiler_interface=self.datalake_profiler_interface,
            )
            .compute_metrics()
            ._column_results
        )

        assert round(res.get(User.comments.name)[Metrics.mean.name], 2) == 15.0

    def test_duplicate_count(self):
        """
        Check composed duplicate count
        """
        count = Metrics.valuesCount.value
        unique = Metrics.distinctCount.value
        dup_count = Metrics.duplicateCount.value
        res = (
            Profiler(
                count,
                unique,
                dup_count,
                profiler_interface=self.datalake_profiler_interface,
            )
            .compute_metrics()
            ._column_results
        )

        assert res.get(User.age.name)[Metrics.duplicateCount.name] == 1

    def test_histogram(self):
        """
        Check histogram computation
        """

        hist = Metrics.histogram.value
        count = Metrics.valuesCount.value
        min = Metrics.min.value
        max = Metrics.max.value
        first_quartile = Metrics.firstQuartile.value
        third_quartile = Metrics.thirdQuartile.value
        iqr = Metrics.interQuartileRange.value

        res = (
            Profiler(
                hist,
                count,
                min,
                max,
                first_quartile,
                third_quartile,
                iqr,
                profiler_interface=self.datalake_profiler_interface,
            )
            .compute_metrics()
            ._column_results
        )

        age_histogram = res.get(User.age.name)[Metrics.histogram.name]

        assert age_histogram
        assert len(age_histogram["frequencies"]) == 4

    def test_max(self):
        """
        Check MAX metric
        """
        _max = Metrics.max.value

        res = (
            Profiler(
                _max,
                profiler_interface=self.datalake_profiler_interface,
            )
            .compute_metrics()
            ._column_results
        )

        assert res.get(User.age.name)[Metrics.max.name] == 32

    def test_min_length(self):
        """
        Check MIN_LENGTH metric
        """

        min_length = Metrics.minLength.value

        # Integer
        res = (
            Profiler(
                min_length,
                profiler_interface=self.datalake_profiler_interface,
            )
            .compute_metrics()
            ._column_results
        )

        assert res.get(User.age.name).get(Metrics.minLength.name) is None

        # String
        res = (
            Profiler(
                min_length,
                profiler_interface=self.datalake_profiler_interface,
            )
            .compute_metrics()
            ._column_results
        )

        assert res.get(User.name.name)[Metrics.minLength.name] == 4

        # Text
        res = (
            Profiler(
                min_length,
                profiler_interface=self.datalake_profiler_interface,
            )
            .compute_metrics()
            ._column_results
        )

        assert res.get(User.comments.name)[Metrics.minLength.name] == 11

    def test_max_length(self):
        """
        Check MAX_LENGTH metric
        """
        max_length = Metrics.maxLength.value

        # Integer
        res = (
            Profiler(
                max_length,
                profiler_interface=self.datalake_profiler_interface,
            )
            .compute_metrics()
            ._column_results
        )

        assert res.get(User.age.name).get(Metrics.maxLength.name) is None

        # String
        res = (
            Profiler(
                max_length,
                profiler_interface=self.datalake_profiler_interface,
            )
            .compute_metrics()
            ._column_results
        )

        assert res.get(User.name.name)[Metrics.maxLength.name] == 4

        # Text
        res = (
            Profiler(
                max_length,
                profiler_interface=self.datalake_profiler_interface,
            )
            .compute_metrics()
            ._column_results
        )

        assert res.get(User.comments.name)[Metrics.maxLength.name] == 19

    def test_sum(self):
        """
        Check SUM Metric
        """
        _sum = Metrics.sum.value

        res = (
            Profiler(
                _sum,
                profiler_interface=self.datalake_profiler_interface,
            )
            .compute_metrics()
            ._column_results
        )

        assert res.get(User.age.name)[Metrics.sum.name] == 124

        res = (
            Profiler(
                _sum,
                profiler_interface=self.datalake_profiler_interface,
            )
            .compute_metrics()
            ._column_results
        )

        assert res.get(User.name.name).get(Metrics.sum.name) is None

    def test_unique_count(self):
        """
        Check Unique Count metric
        """
        unique_count = Metrics.uniqueCount.value
        res = (
            Profiler(
                unique_count,
                profiler_interface=self.datalake_profiler_interface,
            )
            .compute_metrics()
            ._column_results
        )

        assert res.get(User.name.name)[Metrics.uniqueCount.name] == 2

    def test_unique_ratio(self):
        """
        Check Unique Count metric
        """
        count = Metrics.valuesCount.value
        unique_count = Metrics.uniqueCount.value
        unique_ratio = Metrics.uniqueProportion.value
        res = (
            Profiler(
                count,
                unique_count,
                unique_ratio,
                profiler_interface=self.datalake_profiler_interface,
            )
            .compute_metrics()
            ._column_results
        )

        assert str(round(res.get(User.name.name)[Metrics.uniqueProportion.name], 2)) == "0.5"

    def test_distinct_count(self):
        """
        Check Distinct Count Metric
        """
        count = Metrics.distinctCount.value
        res = (
            Profiler(
                count,
                profiler_interface=self.datalake_profiler_interface,
            )
            .compute_metrics()
            ._column_results
        )

        assert res.get(User.name.name)[Metrics.distinctCount.name] == 3

    def test_distinct_ratio(self):
        """
        Check Distinct Ratio Metric
        """
        count = Metrics.valuesCount.value
        distinct_count = Metrics.distinctCount.value
        distinct_ratio = Metrics.distinctProportion.value
        res = (
            Profiler(
                count,
                distinct_count,
                distinct_ratio,
                profiler_interface=self.datalake_profiler_interface,
            )
            .compute_metrics()
            ._column_results
        )

        assert str(round(res.get(User.name.name)[Metrics.distinctProportion.name], 2)) == "0.75"

    def test_count_in_set(self):
        """
        Check Count In Set metric
        """

        set_count = add_props(values=["John"])(Metrics.countInSet.value)
        res = (
            Profiler(
                set_count,
                profiler_interface=self.datalake_profiler_interface,
            )
            .compute_metrics()
            ._column_results
        )

        assert res.get(User.name.name)[Metrics.countInSet.name] == 2.0

        set_count = add_props(values=["John", "Jane"])(Metrics.countInSet.value)
        res = (
            Profiler(
                set_count,
                profiler_interface=self.datalake_profiler_interface,
            )
            .compute_metrics()
            ._column_results
        )

        assert res.get(User.name.name)[Metrics.countInSet.name] == 3

    def test_median(self):
        """
        Check MEDIAN
        """

        median = Metrics.median.value
        res = (
            Profiler(
                median,
                profiler_interface=self.datalake_profiler_interface,
            )
            .compute_metrics()
            ._column_results
        )

        assert res.get(User.age.name)[Metrics.median.name] == 31.0

    def test_first_quartile(self):
        """
        Check first quartile
        """

        first_quartile = Metrics.firstQuartile.value
        res = (
            Profiler(
                first_quartile,
                profiler_interface=self.datalake_profiler_interface,
            )
            .compute_metrics()
            ._column_results
        )
        assert res.get(User.age.name)[Metrics.firstQuartile.name] == 30.75

    def test_third_quartile(self):
        """
        Check third quartile
        """

        third_quartile = Metrics.thirdQuartile.value
        res = (
            Profiler(
                third_quartile,
                profiler_interface=self.datalake_profiler_interface,
            )
            .compute_metrics()
            ._column_results
        )

        assert res.get(User.age.name)[Metrics.thirdQuartile.name] == 31.25

    def test_iqr(self):
        """Check IQR metric"""
        iqr = Metrics.interQuartileRange.value
        first_quartile = Metrics.firstQuartile.value
        third_quartile = Metrics.thirdQuartile.value
        res = (
            Profiler(
                first_quartile,
                third_quartile,
                iqr,
                profiler_interface=self.datalake_profiler_interface,
            )
            .compute_metrics()
            ._column_results
        )

        assert res.get(User.age.name)[Metrics.interQuartileRange.name] == 0.5

    def test_sum_function(self):
        """Check overwritten sum function"""
        sum_metric = Metrics.sum.value
        res = (
            Profiler(
                sum_metric,
                profiler_interface=self.datalake_profiler_interface,
            )
            .compute_metrics()
            ._column_results
        )

        assert res.get(User.age.name)[Metrics.sum.name] == 124


@pytest.mark.parametrize("metric", [Metrics.min, Metrics.max])
@pytest.mark.parametrize("preserve_datetime", [False, True])
@pytest.mark.parametrize("data_type", [DataType.DATE, DataType.DATETIME])
def test_datetime_extrema_output_preserves_precision_when_requested(metric, preserve_datetime, data_type):
    frames = [
        DataFrame({"value": ["2023-02-01T11:30:00.500456+05:30", None]}),
        DataFrame({"value": [None]}),
        DataFrame({"value": ["2023-02-01T01:30:00.125123-03:30"]}),
    ]
    runner = PandasRunner(dataset=lambda: iter(frames), raw_dataset=lambda: iter(frames))
    column = SQALikeColumn(name="value", type=data_type)
    configured_metric = add_props(preserve_datetime=preserve_datetime)(metric.value)(column)
    result = configured_metric.df_fn(runner)
    if preserve_datetime:
        expected = (
            datetime(2023, 2, 1, 5, 0, 0, 125123) if metric == Metrics.min else datetime(2023, 2, 1, 6, 0, 0, 500456)
        )
        assert result == expected
        assert result.tzinfo is None
    else:
        assert result == (1675227600125 if metric == Metrics.min else 1675231200500)
    assert metric.value(column).df_fn(runner) == (1675227600125 if metric == Metrics.min else 1675231200500)


@pytest.mark.parametrize("metric,expected", [(Metrics.min, 1.25), (Metrics.max, 3.5)])
def test_preserve_datetime_keeps_numeric_extrema_numeric(metric, expected):
    runner = PandasRunner.from_dataframe(DataFrame({"value": [3.5, None, 1.25]}))
    column = SQALikeColumn(name="value", type=DataType.FLOAT)
    configured_metric = add_props(preserve_datetime=True)(metric.value)(column)
    assert configured_metric.df_fn(runner) == expected
