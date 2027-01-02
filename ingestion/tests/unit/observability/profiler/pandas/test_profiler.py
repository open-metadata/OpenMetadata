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
Test Profiler behavior
"""

import os
import sys
from datetime import datetime
from unittest import TestCase, mock
from unittest.mock import Mock, patch
from uuid import uuid4

import pytest
import sqlalchemy.types
from sqlalchemy import Column, Integer, String
from sqlalchemy.orm import DeclarativeBase

from metadata.generated.schema.api.data.createTableProfile import (
    CreateTableProfileRequest,
)
from metadata.generated.schema.entity.data.table import Column as EntityColumn
from metadata.generated.schema.entity.data.table import (
    ColumnName,
    ColumnProfile,
    ColumnProfilerConfig,
    DataType,
    Table,
    TableProfile,
    TableProfilerConfig,
)
from metadata.generated.schema.entity.services.connections.database.datalakeConnection import (
    DatalakeConnection,
)
from metadata.generated.schema.type.basic import Timestamp
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.ingestion.source import sqa_types
from metadata.profiler.interface.pandas.profiler_interface import (
    PandasProfilerInterface,
)
from metadata.profiler.metrics.core import MetricTypes, add_props
from metadata.profiler.metrics.registry import Metrics
from metadata.profiler.processor.core import MissingMetricException, Profiler
from metadata.profiler.processor.default import DefaultProfiler
from metadata.readers.dataframe.models import DatalakeColumnWrapper
from metadata.sampler.pandas.sampler import DatalakeSampler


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
    age = Column(Integer)


class FakeClient:
    def __init__(self):
        self._client = None


class FakeConnection:
    def __init__(self):
        self.client = FakeClient()


class ProfilerTest(TestCase):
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
                dataType=DataType.DATE,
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

    @classmethod
    @mock.patch(
        "metadata.profiler.interface.profiler_interface.get_ssl_connection",
        return_value=FakeConnection(),
    )
    @mock.patch(
        "metadata.sampler.pandas.sampler.get_ssl_connection",
        return_value=FakeConnection(),
    )
    def setUp(cls, mock_get_connection, *_) -> None:
        import pandas as pd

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
            cls.sampler = DatalakeSampler(
                service_connection_config=DatalakeConnection(configSource={}),
                ometa_client=None,
                entity=cls.table_entity,
            )
            cls.datalake_profiler_interface = PandasProfilerInterface(
                service_connection_config=DatalakeConnection(configSource={}),
                ometa_client=None,
                entity=cls.table_entity,
                source_config=None,
                sampler=cls.sampler,
            )

    def test_default_profiler(self):
        """
        Check our pre-cooked profiler
        """
        simple = DefaultProfiler(
            profiler_interface=self.datalake_profiler_interface,
            metrics_registry=Metrics,
        )
        simple.compute_metrics()

        profile = simple.get_profile()

        assert profile.tableProfile.rowCount == 6
        assert profile.tableProfile.columnCount == 10

        age_profile = next(
            (col_profile for col_profile in profile.columnProfile if col_profile.name == "age"),
            None,
        )

        assert age_profile == ColumnProfile(
            name="age",
            timestamp=age_profile.timestamp,
            valuesCount=4.0,
            valuesPercentage=None,
            validCount=None,
            duplicateCount=None,
            nullCount=2.0,
            nullProportion=0.3333333333333333,
            missingPercentage=None,
            missingCount=None,
            uniqueCount=2.0,
            uniqueProportion=0.5,
            distinctCount=3.0,
            distinctProportion=0.75,
            min=30.0,
            max=32.0,
            minLength=None,
            maxLength=None,
            mean=31.0,
            sum=124.0,
            stddev=0.7071067811865476,
            variance=None,
            median=31.0,
            firstQuartile=30.75,
            thirdQuartile=31.25,
            interQuartileRange=0.5,
            nonParametricSkew=0.0,
        )

    def test_cardinality_distribution(self):
        """
        Check cardinality distribution computation for pandas
        """
        cardinality_dist = Metrics.cardinalityDistribution.value
        count = Metrics.valuesCount.value
        distinct_count = Metrics.distinctCount.value

        res = (
            Profiler(
                cardinality_dist,
                count,
                distinct_count,
                profiler_interface=self.datalake_profiler_interface,
            )
            .compute_metrics()
            ._column_results
        )

        # Test with string column that has repeated values
        name_cardinality = res.get("name")[Metrics.cardinalityDistribution.name]

        assert name_cardinality
        assert "categories" in name_cardinality
        assert "counts" in name_cardinality
        assert "percentages" in name_cardinality
        assert len(name_cardinality["categories"]) > 0
        assert len(name_cardinality["counts"]) > 0
        assert len(name_cardinality["percentages"]) > 0

        # Check that percentages sum to approximately 100%
        assert abs(sum(name_cardinality["percentages"]) - 100.0) < 0.1

    def test_cardinality_distribution_all_distinct_pandas(self):
        """
        Check cardinality distribution when all values are distinct for pandas
        """
        cardinality_dist = Metrics.cardinalityDistribution.value
        count = Metrics.valuesCount.value
        distinct_count = Metrics.distinctCount.value

        res = (
            Profiler(
                cardinality_dist,
                count,
                distinct_count,
                profiler_interface=self.datalake_profiler_interface,
            )
            .compute_metrics()
            ._column_results
        )

        # Test with fullname column - it has repeated values ("John Doe", "Jone Doe" appear twice each)
        # but since it's a string column, it should return a distribution
        fullname_cardinality = res.get("fullname")[Metrics.cardinalityDistribution.name]

        # Should return a distribution for string columns with repeated values
        assert fullname_cardinality is not None
        assert "categories" in fullname_cardinality
        assert "counts" in fullname_cardinality
        assert "percentages" in fullname_cardinality

    def test_cardinality_distribution_unsupported_type_pandas(self):
        """
        Check cardinality distribution with unsupported data types for pandas
        """
        cardinality_dist = Metrics.cardinalityDistribution.value
        count = Metrics.valuesCount.value
        distinct_count = Metrics.distinctCount.value

        res = (
            Profiler(
                cardinality_dist,
                count,
                distinct_count,
                profiler_interface=self.datalake_profiler_interface,
            )
            .compute_metrics()
            ._column_results
        )

        # Test with integer column (not concatenable)
        age_cardinality = res.get("age")[Metrics.cardinalityDistribution.name]

        # Should return None for unsupported types
        assert age_cardinality is None

    def test_required_metrics(self):
        """
        Check that we raise properly MissingMetricException
        when not building the profiler with all the
        required ingredients
        """
        like = add_props(expression="J%")(Metrics.likeCount.value)
        count = Metrics.valuesCount.value
        like_ratio = Metrics.likeRatio.value

        # This should run properly
        Profiler(
            like,
            count,
            like_ratio,
            profiler_interface=self.datalake_profiler_interface,
        )

        with pytest.raises(MissingMetricException):
            # We are missing ingredients here
            Profiler(
                like,
                like_ratio,
                profiler_interface=self.datalake_profiler_interface,
            )

    def test_skipped_types(self):
        """
        Check that we are properly skipping computations for
        not supported types
        """

        class NotCompute(Base):
            __tablename__ = "not_compute"
            id = Column(Integer, primary_key=True)
            null_col = Column(sqlalchemy.types.NULLTYPE)
            array_col = Column(sqlalchemy.ARRAY(Integer, dimensions=2))
            json_col = Column(sqlalchemy.JSON)
            map_col = Column(sqa_types.SQAMap)
            struct_col = Column(sqa_types.SQAStruct)

        profiler = Profiler(
            Metrics.valuesCount.value,
            profiler_interface=self.datalake_profiler_interface,
        )

        assert not profiler.column_results

    def test__check_profile_and_handle(self):
        """test _check_profile_and_handle returns as expected"""
        profiler = Profiler(
            Metrics.valuesCount.value,
            profiler_interface=self.datalake_profiler_interface,
        )

        profiler._check_profile_and_handle(
            CreateTableProfileRequest(
                tableProfile=TableProfile(timestamp=Timestamp(int(datetime.now().timestamp())), columnCount=10)
            )
        )

        with pytest.raises(Exception):  # noqa: B017
            profiler._check_profile_and_handle(
                CreateTableProfileRequest(
                    tableProfile=TableProfile(
                        timestamp=Timestamp(int(datetime.now().timestamp())),
                        profileSample=100,
                    )
                )
            )

    def test_profiler_get_col_metrics(self):
        """check getc column metrics"""
        metric_filter = ["mean", "min", "max", "firstQuartile"]
        self.datalake_profiler_interface.table_entity.tableProfilerConfig = TableProfilerConfig(
            includeColumns=[ColumnProfilerConfig(columnName="age", metrics=metric_filter)]
        )  # type: ignore

        default_profiler = DefaultProfiler(
            profiler_interface=self.datalake_profiler_interface,
            metrics_registry=Metrics,
        )
        column_metrics = default_profiler._prepare_column_metrics()
        for metric in column_metrics:
            if metric.metric_type is not MetricTypes.Table and metric.column.name == "id":
                assert all(metric_filter.count(m.name()) for m in metric.metrics)


def test_not_regex_count_pandas_does_not_count_nulls():
    """NULLs must not be stringified to "None"/"nan" and counted as forbidden matches"""
    import pandas as pd

    from metadata.profiler.metrics.static.not_regexp_match_count import NotRegexCount

    df = pd.DataFrame({"nickname": [None, float("nan"), "Johnny", "alice"]})
    column = Column("nickname", String)

    assert NotRegexCount.update_accumulator(0, df, column, "^N") == 0
    assert NotRegexCount.update_accumulator(0, df, column, "^nan$") == 0
    assert NotRegexCount.update_accumulator(0, df, column, "^Johnny") == 1
