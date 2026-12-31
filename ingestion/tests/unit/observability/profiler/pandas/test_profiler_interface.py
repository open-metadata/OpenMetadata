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
Test SQA Interface
"""

import os
import sys
from datetime import datetime, timezone
from unittest import TestCase, mock
from unittest.mock import Mock, patch
from uuid import uuid4

import pytest
from sqlalchemy import TEXT, Column, Integer, String, inspect
from sqlalchemy.orm import DeclarativeBase

from metadata.generated.schema.api.data.createTableProfile import (
    CreateTableProfileRequest,
)
from metadata.generated.schema.entity.data.table import Column as EntityColumn
from metadata.generated.schema.entity.data.table import (
    ColumnName,
    ColumnProfile,
    DataType,
    Table,
    TableProfile,
)
from metadata.generated.schema.entity.services.connections.database.datalakeConnection import (
    DatalakeConnection,
)
from metadata.generated.schema.type.basic import Timestamp
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.profiler.api.models import ThreadPoolMetrics
from metadata.profiler.interface.pandas.profiler_interface import (
    PandasProfilerInterface,
)
from metadata.profiler.metrics.core import (
    ComposedMetric,
    MetricTypes,
    QueryMetric,
    StaticMetric,
)
from metadata.profiler.metrics.registry import Metrics
from metadata.profiler.metrics.static.row_count import RowCount
from metadata.profiler.processor.default import get_default_metrics
from metadata.readers.dataframe.models import DatalakeColumnWrapper
from metadata.sampler.pandas.sampler import DatalakeSampler
from metadata.utils.datalake.object_stats import ObjectStats

if sys.version_info < (3, 9):  # noqa: UP036
    pytest.skip(
        "requires python 3.9+ due to incompatibility with object patch",
        allow_module_level=True,
    )


class _Base(DeclarativeBase):
    pass


class User(_Base):
    __tablename__ = "users"
    id = Column(Integer, primary_key=True)
    name = Column(String(256))
    fullname = Column(String(256))
    nickname = Column(String(256))
    comments = Column(TEXT)
    age = Column(Integer)


class FakeClient:
    def __init__(self):
        self._client = None


class FakeConnection:
    def __init__(self):
        self.client = FakeClient()


class PandasInterfaceTest(TestCase):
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
        fullyQualifiedName="datalake.db.name.user",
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

    @classmethod
    def setUpClass(cls) -> None:
        """
        Prepare Ingredients
        """

        cls.table = User
        cls.metrics = get_default_metrics(Metrics, cls.table)
        cls.static_metrics = [metric for metric in cls.metrics if issubclass(metric, StaticMetric)]
        cls.composed_metrics = [metric for metric in cls.metrics if issubclass(metric, ComposedMetric)]
        cls.window_metrics = [
            metric for metric in cls.metrics if issubclass(metric, StaticMetric) and metric.is_window_metric()
        ]
        cls.query_metrics = [
            metric for metric in cls.metrics if issubclass(metric, QueryMetric) and metric.is_col_metric()
        ]

    def test_get_all_metrics(self):
        table_metrics = [
            ThreadPoolMetrics(
                metrics=[
                    metric for metric in self.metrics if (not metric.is_col_metric() and not metric.is_system_metrics())
                ],
                metric_type=MetricTypes.Table,
                column=None,
                table=self.table_entity,
            )
        ]
        column_metrics = []
        query_metrics = []
        window_metrics = []
        for col in inspect(User).c:
            if col.name == "id":
                continue
            column_metrics.append(
                ThreadPoolMetrics(
                    metrics=[
                        metric
                        for metric in self.static_metrics
                        if metric.is_col_metric() and not metric.is_window_metric()
                    ],
                    metric_type=MetricTypes.Static,
                    column=col,
                    table=self.table_entity,
                )
            )
            for query_metric in self.query_metrics:
                query_metrics.append(  # noqa: PERF401
                    ThreadPoolMetrics(
                        metrics=query_metric,
                        metric_type=MetricTypes.Query,
                        column=col,
                        table=self.table_entity,
                    )
                )
            window_metrics.append(
                ThreadPoolMetrics(
                    metrics=[metric for metric in self.window_metrics if metric.is_window_metric()],
                    metric_type=MetricTypes.Window,
                    column=col,
                    table=self.table_entity,
                )
            )

        all_metrics = [*table_metrics, *column_metrics, *query_metrics, *window_metrics]

        profile_results = self.datalake_profiler_interface.get_all_metrics(
            all_metrics,
        )

        assert None not in profile_results["columns"]

        column_profile = [
            ColumnProfile(**profile_results["columns"].get(col.name))
            for col in inspect(User).c
            if profile_results["columns"].get(col.name)
        ]

        table_profile = TableProfile(
            columnCount=profile_results["table"].get("columnCount"),
            rowCount=profile_results["table"].get(RowCount.name()),
            timestamp=Timestamp(int(datetime.now().timestamp())),
        )

        profile_request = CreateTableProfileRequest(tableProfile=table_profile, columnProfile=column_profile)

        assert profile_request.tableProfile.columnCount == 10
        assert profile_request.tableProfile.rowCount == 6
        name_column_profile = [profile for profile in profile_request.columnProfile if profile.name == "name"][0]  # noqa: RUF015
        age_column_profile = [profile for profile in profile_request.columnProfile if profile.name == "age"][0]  # noqa: RUF015
        assert name_column_profile.nullCount == 2.0
        assert age_column_profile.median == 31.0

    def test_compute_metrics_reports_status_for_table_metrics(self):
        """Verify table metric execution reports status with metric type."""
        self.datalake_profiler_interface.status.records = []

        table_metric = ThreadPoolMetrics(
            metrics=[
                metric for metric in self.metrics if (not metric.is_col_metric() and not metric.is_system_metrics())
            ],
            metric_type=MetricTypes.Table,
            column=None,
            table=self.table_entity,
        )

        self.datalake_profiler_interface.compute_metrics(table_metric)

        assert len(self.datalake_profiler_interface.status.records) == 1
        assert self.datalake_profiler_interface.status.records[0] == "user__Table"

    def test_compute_metrics_reports_status_for_column_metrics(self):
        """Verify column metric execution reports status with column name and metric type."""
        self.datalake_profiler_interface.status.records = []

        col = list(inspect(User).c)[1]  # name column
        column_metric = ThreadPoolMetrics(
            metrics=[
                metric for metric in self.static_metrics if metric.is_col_metric() and not metric.is_window_metric()
            ],
            metric_type=MetricTypes.Static,
            column=col,
            table=self.table_entity,
        )

        self.datalake_profiler_interface.compute_metrics(column_metric)

        assert len(self.datalake_profiler_interface.status.records) == 1
        assert self.datalake_profiler_interface.status.records[0] == "user.name__Static"

    def test_compute_metrics_reports_multiple_statuses(self):
        """Verify each metric group reports a separate status entry."""
        self.datalake_profiler_interface.status.records = []

        table_metric = ThreadPoolMetrics(
            metrics=[
                metric for metric in self.metrics if (not metric.is_col_metric() and not metric.is_system_metrics())
            ],
            metric_type=MetricTypes.Table,
            column=None,
            table=self.table_entity,
        )

        col_name = list(inspect(User).c)[1]  # name column
        col_age = list(inspect(User).c)[5]  # age column

        static_metric_name = ThreadPoolMetrics(
            metrics=[
                metric for metric in self.static_metrics if metric.is_col_metric() and not metric.is_window_metric()
            ],
            metric_type=MetricTypes.Static,
            column=col_name,
            table=self.table_entity,
        )

        static_metric_age = ThreadPoolMetrics(
            metrics=[
                metric for metric in self.static_metrics if metric.is_col_metric() and not metric.is_window_metric()
            ],
            metric_type=MetricTypes.Static,
            column=col_age,
            table=self.table_entity,
        )

        self.datalake_profiler_interface.compute_metrics(table_metric)
        self.datalake_profiler_interface.compute_metrics(static_metric_name)
        self.datalake_profiler_interface.compute_metrics(static_metric_age)

        assert len(self.datalake_profiler_interface.status.records) == 3
        assert "user__Table" in self.datalake_profiler_interface.status.records
        assert "user.name__Static" in self.datalake_profiler_interface.status.records
        assert "user.age__Static" in self.datalake_profiler_interface.status.records

    def test_compute_metrics_failure_reports_failure_status(self):
        """Verify failed metric execution reports a failure and not a success."""
        self.datalake_profiler_interface.status.records = []
        self.datalake_profiler_interface.status.failures = []

        table_metric = ThreadPoolMetrics(
            metrics=[
                metric for metric in self.metrics if (not metric.is_col_metric() and not metric.is_system_metrics())
            ],
            metric_type=MetricTypes.Table,
            column=None,
            table=self.table_entity,
        )

        original_get_metric_fn = self.datalake_profiler_interface._get_metric_fn.copy()
        self.datalake_profiler_interface._get_metric_fn = {
            MetricTypes.Table.value: Mock(side_effect=Exception("Simulated error"))
        }

        try:
            (
                result,
                column,
                metric_type,
            ) = self.datalake_profiler_interface.compute_metrics(table_metric)

            assert result is None
            assert column is None
            assert metric_type is None
            assert len(self.datalake_profiler_interface.status.records) == 0
            assert len(self.datalake_profiler_interface.status.failures) == 1
            assert self.datalake_profiler_interface.status.failures[0].name == "datalake.db.name.user"
        finally:
            self.datalake_profiler_interface._get_metric_fn = original_get_metric_fn


@pytest.fixture
def datalake_profiler_interface():
    """A PandasProfilerInterface over the same fixture data, with the object store client mocked"""
    import pandas as pd

    with (
        patch(
            "metadata.profiler.interface.profiler_interface.get_ssl_connection",
            return_value=FakeConnection(),
        ),
        patch("metadata.sampler.pandas.sampler.get_ssl_connection", return_value=FakeConnection()),
        patch.object(
            DatalakeSampler,
            "get_dataframes",
            return_value=DatalakeColumnWrapper(
                dataframes=lambda: iter(
                    [
                        PandasInterfaceTest.df1,
                        pd.concat([PandasInterfaceTest.df2, pd.DataFrame(index=PandasInterfaceTest.df1.index)]),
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
            entity=PandasInterfaceTest.table_entity,
        )
        yield PandasProfilerInterface(
            service_connection_config=DatalakeConnection(configSource={}),
            ometa_client=None,
            entity=PandasInterfaceTest.table_entity,
            source_config=None,
            sampler=sampler,
        )


def test_casts_each_frame_by_column_name(datalake_profiler_interface: PandasProfilerInterface):
    import pandas as pd

    frames = [
        pd.DataFrame({"user_##age": ["42"]}),
        pd.DataFrame({"age": ["23"], "extra": [7], "fullname": ["Ada"], "nickname": ["A"], "name": ["0012"]}),
    ]
    dataset = datalake_profiler_interface._type_casted_dataset(lambda: iter(frames))

    first, second = dataset()

    assert first["age"].tolist() == [42]
    assert second["name"].tolist() == ["0012"]
    assert second["age"].tolist() == [23]
    assert second["extra"].tolist() == [7]


def test_normalizes_new_complex_columns_in_later_frames(datalake_profiler_interface: PandasProfilerInterface):
    import pandas as pd

    frames = [
        pd.DataFrame({"user_##name": ["Ada"]}),
        pd.DataFrame({"user_##name": ["Grace"], "user_##address_##city": ["New York"], "id": [2]}),
    ]
    dataset = datalake_profiler_interface._type_casted_dataset(lambda: iter(frames))

    first, second = dataset()

    assert first["name"].tolist() == ["Ada"]
    assert second.columns.tolist() == ["name", "address.city", "id"]
    assert second["address.city"].tolist() == ["New York"]


class TestPandasObjectStats:
    """Storage level stats are merged into the table metrics"""

    table_metrics = [  # noqa: RUF012
        metric
        for metric in get_default_metrics(Metrics, User)
        if not metric.is_col_metric() and not metric.is_system_metrics()
    ]

    def _compute(self, interface):
        return interface._compute_table_metrics(self.table_metrics, interface.dataset)

    def test_stats_merged_with_table_metrics(self, datalake_profiler_interface):
        created = datetime(2026, 8, 20, 10, 30, tzinfo=timezone.utc)
        with patch(
            "metadata.profiler.interface.pandas.profiler_interface.get_object_stats",
            return_value=ObjectStats(size_in_bytes=1024, create_date_time=created),
        ):
            row = self._compute(datalake_profiler_interface)

        assert row["sizeInBytes"] == 1024
        assert row["createDateTime"] == created
        # The stats must be merged next to the metrics, not on top of them
        assert row[RowCount.name()] == 6
        assert row["columnCount"] == 10

    def test_stats_failure_does_not_fail_the_profile(self, datalake_profiler_interface):
        with patch(
            "metadata.profiler.interface.pandas.profiler_interface.get_object_stats",
            side_effect=Exception("AccessDenied"),
        ):
            row = self._compute(datalake_profiler_interface)

        assert row[RowCount.name()] == 6
        assert "sizeInBytes" not in row
        assert "createDateTime" not in row

    def test_empty_stats_are_omitted(self, datalake_profiler_interface):
        with patch(
            "metadata.profiler.interface.pandas.profiler_interface.get_object_stats",
            return_value=ObjectStats(),
        ):
            row = self._compute(datalake_profiler_interface)

        assert "sizeInBytes" not in row
        assert "createDateTime" not in row
