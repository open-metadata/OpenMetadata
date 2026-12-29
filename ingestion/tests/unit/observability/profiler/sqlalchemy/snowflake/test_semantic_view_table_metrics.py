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

"""Native Snowflake table profiles when semantic views have no TABLES row."""

import logging
from collections import namedtuple
from types import SimpleNamespace
from unittest.mock import MagicMock
from uuid import uuid4

import pytest
from sqlalchemy import Column, Integer
from sqlalchemy.orm import DeclarativeBase

from metadata.generated.schema.entity.data.table import Column as EntityColumn
from metadata.generated.schema.entity.data.table import DataType, Table, TableType
from metadata.generated.schema.entity.services.connections.database.snowflakeConnection import SnowflakeConnection
from metadata.generated.schema.metadataIngestion.databaseServiceProfilerPipeline import DatabaseServiceProfilerPipeline
from metadata.profiler.constants import COLUMN_COUNT, ROW_COUNT
from metadata.profiler.interface.sqlalchemy.snowflake.profiler_interface import SnowflakeProfilerInterface
from metadata.profiler.metrics.core import MetricTypes, add_props
from metadata.profiler.metrics.static.column_count import ColumnCount
from metadata.profiler.metrics.static.column_names import ColumnNames
from metadata.profiler.metrics.static.count import Count
from metadata.profiler.metrics.static.row_count import RowCount
from metadata.profiler.processor.core import Profiler
from metadata.profiler.processor.runner import QueryRunner


class Base(DeclarativeBase):
    pass


class ViewRows(Base):
    __tablename__ = "view_rows"
    __table_args__ = {"schema": "test_schema"}  # noqa: RUF012
    id = Column(Integer, primary_key=True)
    dimension = Column(Integer)
    fact = Column(Integer)


@pytest.fixture
def interface():
    entity = Table(
        id=uuid4(),
        name="view_rows",
        fullyQualifiedName="snowflake.test_db.test_schema.view_rows",
        tableType=TableType.SemanticView,
        columns=[EntityColumn(name=name, dataType=DataType.INT) for name in ("id", "dimension", "fact")],
    )
    sampler = SimpleNamespace(
        raw_dataset=ViewRows,
        _sample_config=None,
        sample_query=None,
        partition_details=None,
        get_dataset=MagicMock(return_value=ViewRows),
    )
    native = SnowflakeProfilerInterface(
        SnowflakeConnection(username="fixture", account="fixture", warehouse="fixture"),
        None,
        entity,
        DatabaseServiceProfilerPipeline(),
        sampler,
        1,
    )
    yield native
    native.session.close()
    native.connection.dispose()


@pytest.fixture
def session():
    boundary = MagicMock()
    boundary.__enter__.return_value = boundary
    boundary.get_bind.return_value.dialect.name = "snowflake"
    boundary.get_bind.return_value.url.database = "test_db"
    boundary.execute.return_value.first.return_value = None
    return boundary


def compute(interface, session, metrics):
    runner = QueryRunner(session=session, dataset=ViewRows, raw_dataset=ViewRows)
    return interface._get_metric_fn[MetricTypes.Table.value](metrics, runner, session)


@pytest.mark.parametrize("profile_query", [None, "SELECT id FROM view_rows WHERE id = 1"])
def test_semantic_view_publishes_ingested_column_count(interface, session, caplog, profile_query, monkeypatch):
    monkeypatch.setattr(interface, "session_factory", MagicMock(return_value=session))
    interface.sampler.sample_query = profile_query
    profiler = Profiler(RowCount, ColumnCount, profiler_interface=interface, exclude_columns=["dimension", "fact"])
    assert [column.name for column in profiler.columns] == ["id"]

    with caplog.at_level(logging.INFO):
        payload = profiler.process().profile.tableProfile.model_dump(exclude_none=True)

    queries = [str(call.args[0]).upper() for call in session.execute.call_args_list]
    assert not any("INFORMATION_SCHEMA.TABLES" in query or "COUNT(" in query for query in queries)
    session.query.assert_not_called()
    assert payload[COLUMN_COUNT] == 3
    assert ROW_COUNT not in payload
    diagnostics = [record for record in caplog.records if "rowCount" in record.message]
    assert len(diagnostics) == 1
    assert diagnostics[0].levelno == logging.INFO
    assert "snowflake.test_db.test_schema.view_rows" in diagnostics[0].message
    assert "population" in diagnostics[0].message
    assert "grain" in diagnostics[0].message


@pytest.mark.parametrize(
    ("metrics", "expected"),
    [([ColumnCount], {COLUMN_COUNT: 3}), ([RowCount], {}), ([ColumnNames], {}), ([], {})],
)
def test_semantic_view_respects_metric_selection(interface, session, caplog, metrics, expected):
    with caplog.at_level(logging.INFO):
        assert compute(interface, session, metrics) == expected
    assert sum("rowCount" in record.message for record in caplog.records) == int(RowCount in metrics)
    session.execute.assert_not_called()


def test_semantic_view_with_unknown_columns_does_not_publish_zero(interface, session):
    interface.table_entity.columns = []
    assert compute(interface, session, [ColumnCount]) == {}
    session.execute.assert_not_called()


def test_disabled_table_metrics_keeps_column_jobs(interface):
    interface.source_config.computeTableMetrics = False
    profiler = Profiler(RowCount, ColumnCount, Count, profiler_interface=interface)
    assert profiler._prepare_table_metrics() == []
    assert profiler._prepare_column_metrics()


def test_regular_view_retains_null_catalog_count_fallback(interface, session):
    interface.table_entity.tableType = TableType.View
    session.execute.return_value.first.return_value = namedtuple("CatalogRow", [ROW_COUNT])(None)
    session.query.return_value.select_from.return_value.first.return_value = namedtuple(
        "TableRow", [ROW_COUNT, COLUMN_COUNT]
    )(3, 3)
    metrics = [RowCount, add_props(table=ViewRows)(ColumnCount)]
    assert compute(interface, session, metrics) == {ROW_COUNT: 3, COLUMN_COUNT: 3}
    assert "TABLES" in str(session.execute.call_args.args[0])


def test_regular_view_catalog_miss_preserves_no_result(interface, session):
    interface.table_entity.tableType = TableType.View
    assert compute(interface, session, [RowCount, ColumnCount]) is None
    assert "TABLES" in str(session.execute.call_args.args[0])
    session.query.assert_not_called()
