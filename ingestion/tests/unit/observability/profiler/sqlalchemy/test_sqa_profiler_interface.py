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

import concurrent.futures
import gc
import os
import threading
from datetime import datetime
from pathlib import Path
from unittest.mock import Mock, call, patch
from uuid import uuid4

import pytest
from sqlalchemy import TEXT, Column, Integer, String, func, inspect
from sqlalchemy.exc import DBAPIError
from sqlalchemy.orm import DeclarativeBase
from sqlalchemy.orm.session import Session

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
from metadata.generated.schema.entity.services.connections.database.sqliteConnection import (
    SQLiteConnection,
    SQLiteScheme,
)
from metadata.generated.schema.type.basic import Timestamp
from metadata.profiler.api.models import ThreadPoolMetrics
from metadata.profiler.interface.sqlalchemy import profiler_interface
from metadata.profiler.interface.sqlalchemy.profiler_interface import (
    SQAProfilerInterface,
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
from metadata.profiler.processor.runner import QueryRunner
from metadata.sampler.sqlalchemy.sampler import SQASampler

from ..conftest import GC_STUBBED_MODULES  # noqa: TID252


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


class _MixedCaseBase(DeclarativeBase):
    pass


class MixedCaseTable(_MixedCaseBase):
    """Mimics ometa_to_sqa_orm output: name keeps original case, key is lowercased."""

    __tablename__ = "mixed_case_test"
    reservationid = Column("reservationId", Integer, primary_key=True, key="reservationid")
    username = Column("userName", String(256), key="username")


@pytest.fixture
def table_entity():
    return Table(
        id=uuid4(),
        name="user",
        columns=[
            EntityColumn(
                name=ColumnName("id"),
                dataType=DataType.INT,
            )
        ],
    )


@pytest.fixture
def sqlite_conn():
    return SQLiteConnection(
        scheme=SQLiteScheme.sqlite_pysqlite,
    )


@pytest.fixture
def sqa_profiler_interface(table_entity, sqlite_conn):
    with patch.object(SQASampler, "build_table_orm", return_value=User):
        sampler = SQASampler(
            service_connection_config=sqlite_conn,
            ometa_client=None,
            entity=None,
        )

    with patch.object(SQASampler, "build_table_orm", return_value=User):
        interface = SQAProfilerInterface(sqlite_conn, None, table_entity, None, sampler, 5, 43200)
    yield interface
    interface.close()


def test_init_interface(sqa_profiler_interface):
    """Test we can instantiate our interface object correctly"""
    assert isinstance(sqa_profiler_interface.session, Session)


@pytest.fixture(scope="class")
def db_path():
    return os.path.join(os.path.dirname(__file__), "test.db")  # noqa: PTH118, PTH120


@pytest.fixture(scope="class")
def class_sqlite_conn(db_path):
    return SQLiteConnection(
        scheme=SQLiteScheme.sqlite_pysqlite,
        databaseMode=db_path + "?check_same_thread=False",
    )


@pytest.fixture(scope="class")
def class_table_entity():
    return Table(
        id=uuid4(),
        name="user",
        columns=[
            EntityColumn(
                name=ColumnName("id"),
                dataType=DataType.INT,
            )
        ],
    )


@pytest.fixture(scope="class")
def class_sqa_profiler_interface(class_sqlite_conn, class_table_entity):
    with patch.object(SQASampler, "build_table_orm", return_value=User):
        sampler = SQASampler(
            service_connection_config=class_sqlite_conn,
            ometa_client=None,
            entity=None,
        )

    interface = SQAProfilerInterface(
        class_sqlite_conn,
        None,
        class_table_entity,
        None,
        sampler,
        5,
        43200,
    )
    return interface  # noqa: RET504


@pytest.fixture(scope="class", autouse=True)
def setup_database(class_sqa_profiler_interface):
    """Setup test database and tables"""
    try:
        # Drop the table if it exists
        User.__table__.drop(bind=class_sqa_profiler_interface.session.get_bind(), checkfirst=True)
        # Create the table
        User.__table__.create(bind=class_sqa_profiler_interface.session.get_bind())
    except Exception as e:
        print(f"Error during table setup: {str(e)}")  # noqa: RUF010, T201
        raise e  # noqa: TRY201

    data = [
        User(name="John", fullname="John Doe", nickname="johnny b goode", age=30),
        User(name="Jane", fullname="Jone Doe", nickname=None, age=31),
    ]
    class_sqa_profiler_interface.session.add_all(data)
    class_sqa_profiler_interface.session.commit()

    yield

    # Cleanup
    try:
        User.__table__.drop(bind=class_sqa_profiler_interface.session.get_bind(), checkfirst=True)
        class_sqa_profiler_interface.session.close()
    except Exception as e:
        print(f"Error during cleanup: {str(e)}")  # noqa: RUF010, T201
        raise e  # noqa: TRY201


@pytest.fixture(scope="class")
def metrics(class_sqa_profiler_interface):
    metrics = get_default_metrics(Metrics, User)
    return {
        "all": metrics,
        "static": [metric for metric in metrics if issubclass(metric, StaticMetric)],
        "composed": [metric for metric in metrics if issubclass(metric, ComposedMetric)],
        "window": [metric for metric in metrics if issubclass(metric, StaticMetric) and metric.is_window_metric()],
        "query": [metric for metric in metrics if issubclass(metric, QueryMetric) and metric.is_col_metric()],
    }


def test_init_interface_multi_thread(class_sqa_profiler_interface):
    """Test we can instantiate our interface object correctly"""
    assert isinstance(class_sqa_profiler_interface.session, Session)


def test_get_all_metrics(class_sqa_profiler_interface, metrics):
    table_metrics = [
        ThreadPoolMetrics(
            metrics=[
                metric for metric in metrics["all"] if (not metric.is_col_metric() and not metric.is_system_metrics())
            ],
            metric_type=MetricTypes.Table,
            column=None,
            table=User,
        )
    ]
    column_metrics = []
    query_metrics = []
    window_metrics = []
    for col in inspect(User).c:
        column_metrics.append(
            ThreadPoolMetrics(
                metrics=[
                    metric for metric in metrics["static"] if metric.is_col_metric() and not metric.is_window_metric()
                ],
                metric_type=MetricTypes.Static,
                column=col,
                table=User,
            )
        )
        for query_metric in metrics["query"]:
            query_metrics.append(  # noqa: PERF401
                ThreadPoolMetrics(
                    metrics=query_metric,
                    metric_type=MetricTypes.Query,
                    column=col,
                    table=User,
                )
            )
        window_metrics.append(
            ThreadPoolMetrics(
                metrics=[metric for metric in metrics["window"] if metric.is_window_metric()],
                metric_type=MetricTypes.Window,
                column=col,
                table=User,
            )
        )

    all_metrics = [*table_metrics, *column_metrics, *query_metrics, *window_metrics]

    profile_results = class_sqa_profiler_interface.get_all_metrics(
        all_metrics,
    )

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

    assert profile_request.tableProfile.columnCount == 6
    assert profile_request.tableProfile.rowCount == 2
    name_column_profile = [profile for profile in profile_request.columnProfile if profile.name == "name"][0]  # noqa: RUF015
    id_column_profile = [profile for profile in profile_request.columnProfile if profile.name == "id"][0]  # noqa: RUF015
    assert name_column_profile.nullCount == 0
    assert id_column_profile.median == 1.5


def test_get_all_metrics_times_out_while_query_is_running(sqa_profiler_interface):
    interface = sqa_profiler_interface
    interface.timeout_seconds = 1
    blocked = threading.Event()
    release = threading.Event()

    def blocked_query(*args, **kwargs):
        blocked.set()
        release.wait(timeout=5)
        blocked.clear()
        return {"uniqueCount": 1}

    interface._get_metric_fn[MetricTypes.Query.value] = blocked_query
    metric = ThreadPoolMetrics(
        metrics=Metrics.uniqueCount.value, metric_type=MetricTypes.Query, column=User.__table__.c.name, table=User
    )

    try:
        with pytest.raises(concurrent.futures.TimeoutError, match="Query metric timed out"):
            interface.get_all_metrics([metric])
        assert blocked.is_set()
    finally:
        release.set()
        for future in interface.pending_staging:
            future.result(timeout=5)


@pytest.mark.parametrize("is_disconnect", [False, True])
def test_get_all_metrics_skips_failed_metrics(class_sqa_profiler_interface, monkeypatch, is_disconnect):
    interface = class_sqa_profiler_interface
    monkeypatch.setitem(
        interface._get_metric_fn,
        MetricTypes.Query.value,
        Mock(side_effect=DBAPIError("metric failed", None, None)),
    )
    monkeypatch.setattr(interface.session.get_bind().dialect, "is_disconnect", Mock(return_value=is_disconnect))

    class _NoWaitEvent(threading.Event):
        def wait(self, timeout=None):
            return self.is_set()

    compute = interface.compute_metrics_in_thread
    monkeypatch.setattr(
        interface,
        "compute_metrics_in_thread",
        lambda metric, _stop=None: compute(metric, _NoWaitEvent()),
    )
    all_metrics = [
        ThreadPoolMetrics(
            metrics=Metrics.uniqueCount.value,
            metric_type=MetricTypes.Query,
            column=User.__table__.c.name,
            table=User,
        ),
        ThreadPoolMetrics(metrics=[RowCount], metric_type=MetricTypes.Table, table=User),
        ThreadPoolMetrics(
            metrics=[Metrics.valuesCount.value],
            metric_type=MetricTypes.Static,
            column=User.__table__.c.id,
            table=User,
        ),
    ]

    profile_results = interface.get_all_metrics(all_metrics)

    assert set(profile_results["columns"]) == {"id"}
    assert profile_results["columns"]["id"]["valuesCount"] == 2
    assert profile_results["table"]["rowCount"] == 2
    assert interface.status.failures


@pytest.fixture
def collect_spy():
    """Count full collections while still running the real gc.collect."""
    with patch.object(gc, "collect", wraps=gc.collect) as spy:
        yield spy


def test_profiler_interface_uses_the_real_gc_module():
    """Fails if the conftest stub leaks into this module."""
    assert profiler_interface.gc is gc


def test_gc_stub_targets_existing_modules_only():
    """A renamed module would silently fall back to the slow path."""
    profiler_tests = Path(__file__).parents[1]
    assert GC_STUBBED_MODULES
    assert all((profiler_tests / module).is_file() for module in GC_STUBBED_MODULES)


def test_compute_metrics_in_thread_success(sqa_profiler_interface, collect_spy):
    """Test successful execution of compute_metrics_in_thread"""
    # Create a mock metric function
    mock_metric = ThreadPoolMetrics(
        metrics=[RowCount],
        metric_type=MetricTypes.Table,
        column=None,
        table=User,
    )

    # Mock the _get_metric_fn to return a known value
    sqa_profiler_interface._get_metric_fn = {MetricTypes.Table.value: Mock(return_value={"rowCount": 2})}

    # Execute the method
    result, column, metric_type = sqa_profiler_interface.compute_metrics_in_thread(mock_metric)

    # Verify results
    assert result == {"rowCount": 2}
    assert column is None
    assert metric_type == MetricTypes.Table.value
    collect_spy.assert_called_once_with()


def test_compute_metrics_in_thread_disconnect_retry_success(sqa_profiler_interface, collect_spy):
    """Test successful retry after disconnection error"""
    # Create a mock metric function
    mock_metric = ThreadPoolMetrics(
        metrics=[RowCount],
        metric_type=MetricTypes.Table,
        column=None,
        table=User,
    )

    # Mock the _get_metric_fn to raise a disconnection error once, then succeed
    mock_fn = Mock(side_effect=[DBAPIError("disconnected", None, None), {"rowCount": 2}])
    sqa_profiler_interface._get_metric_fn = {MetricTypes.Table.value: mock_fn}

    # Mock the dialect's is_disconnect to return True
    with patch.object(
        sqa_profiler_interface.session.get_bind().dialect,
        "is_disconnect",
        return_value=True,
    ):
        result, column, metric_type = sqa_profiler_interface.compute_metrics_in_thread(mock_metric)

    # Verify results
    assert result == {"rowCount": 2}
    assert column is None
    assert metric_type == MetricTypes.Table.value
    assert mock_fn.call_count == 2  # Called twice - once for error, once for success
    assert collect_spy.call_args_list == [call(), call()]


def test_compute_metrics_in_thread_max_retries_exceeded(sqa_profiler_interface):
    """Test behavior when max retries are exceeded"""
    # Create a mock metric function
    mock_metric = ThreadPoolMetrics(
        metrics=[RowCount],
        metric_type=MetricTypes.Table,
        column=None,
        table=User,
    )

    # Mock the _get_metric_fn to always raise a disconnection error
    mock_fn = Mock(side_effect=DBAPIError("disconnected", None, None))
    sqa_profiler_interface._get_metric_fn = {MetricTypes.Table.value: mock_fn}

    # Mock the dialect's is_disconnect to return True
    with patch.object(
        sqa_profiler_interface.session.get_bind().dialect,
        "is_disconnect",
        return_value=True,
    ):
        result, column, metric_type = sqa_profiler_interface.compute_metrics_in_thread(mock_metric)

    # Verify results - should return None values after max retries
    assert result is None
    assert column is None
    assert metric_type is None
    assert mock_fn.call_count == 3  # Called 3 times (max_retries)


def test_compute_metrics_in_thread_other_exception(sqa_profiler_interface, collect_spy):
    """Test behavior with non-disconnection exception"""
    # Create a mock metric function
    mock_metric = ThreadPoolMetrics(
        metrics=[RowCount],
        metric_type=MetricTypes.Table,
        column=None,
        table=User,
    )

    # Mock the _get_metric_fn to raise a regular exception
    mock_fn = Mock(side_effect=Exception("Some other error"))
    sqa_profiler_interface._get_metric_fn = {MetricTypes.Table.value: mock_fn}

    # Mock the dialect's is_disconnect to return False
    with patch.object(
        sqa_profiler_interface.session.get_bind().dialect,
        "is_disconnect",
        return_value=False,
    ):
        result, column, metric_type = sqa_profiler_interface.compute_metrics_in_thread(mock_metric)

    # Verify results - should return None values after exception
    assert result is None
    assert column is None
    assert metric_type is None
    assert mock_fn.call_count == 1  # Called only once before breaking
    assert sqa_profiler_interface.status.failures
    collect_spy.assert_called_once_with()


def test_compute_query_metrics_empty_dict_result(sqa_profiler_interface):
    class AgeCounts(QueryMetric):
        metric_type = dict

        @classmethod
        def name(cls):
            return "ageCounts"

        def query(self, sample, session=None):
            return session.query(self.col, func.count()).select_from(sample).group_by(self.col)

    session = sqa_profiler_interface.session
    User.__table__.create(bind=session.get_bind())
    runner = QueryRunner(session=session, dataset=User, raw_dataset=User)

    result = sqa_profiler_interface._compute_query_metrics(
        metric=AgeCounts, runner=runner, column=User.__table__.c.age, session=session, sample=User
    )

    assert result == {"ageCounts": {}}


def test_compute_query_metrics_mixed_case_column(sqa_profiler_interface):
    """When ORM columns have a lowercase .key differing from their original-case
    .name (as produced by build_orm_col for Snowflake/BigQuery), _compute_query_metrics
    must look up columns via .key — since SQLAlchemy's .c[] is keyed by .key, not .name."""
    column = list(MixedCaseTable.__table__.c)[0]  # noqa: RUF015
    assert column.name != column.key  # precondition: mixed case

    mock_instance = Mock()
    mock_instance.query.return_value = func.count(column).label("testMetric")
    mock_instance.metric_type = int
    mock_metric_class = Mock(return_value=mock_instance)
    mock_metric_class.name.return_value = "testMetric"

    interface = Mock(spec=SQAProfilerInterface)
    interface.session = sqa_profiler_interface.session

    MixedCaseTable.__table__.create(bind=sqa_profiler_interface.session.get_bind(), checkfirst=True)

    runner = QueryRunner(
        session=sqa_profiler_interface.session,
        dataset=MixedCaseTable,
        raw_dataset=MixedCaseTable,
        partition_details=None,
        profile_sample_query=None,
    )

    result = SQAProfilerInterface._compute_query_metrics(
        interface,
        metric=mock_metric_class,
        runner=runner,
        column=column,
        session=sqa_profiler_interface.session,
        sample=MixedCaseTable,
    )
    assert result is not None
