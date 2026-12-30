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
Test NoSQL Profiler Processor Status Reporting

Validates that status records are reported correctly at the profiler processor level
for NoSQL databases, with one status entry per metric group.
"""

import logging
from unittest import TestCase
from unittest.mock import MagicMock, Mock, patch
from uuid import uuid4

import pytest

from metadata.generated.schema.entity.data.table import Column as EntityColumn
from metadata.generated.schema.entity.data.table import ColumnName, DataType, Table
from metadata.generated.schema.entity.services.connections.database.mongoDBConnection import (
    MongoDBConnection,
)
from metadata.generated.schema.tests.customMetric import CustomMetric
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.profiler.api.models import ThreadPoolMetrics
from metadata.profiler.interface.nosql.profiler_interface import NoSQLProfilerInterface
from metadata.profiler.metrics.core import MetricTypes
from metadata.profiler.metrics.static.max import Max
from metadata.profiler.metrics.static.row_count import RowCount
from metadata.profiler.metrics.static.unique_count import UniqueCount
from metadata.profiler.metrics.system.system import System
from metadata.profiler.metrics.window.median import Median
from metadata.utils.logger import Loggers
from metadata.utils.sqa_like_column import SQALikeColumn


class TestNoSQLProfilerProcessorStatus(TestCase):
    """Test status reporting at the NoSQL profiler processor level."""

    @classmethod
    @patch(
        "metadata.profiler.interface.profiler_interface.get_ssl_connection",
        return_value=Mock(),
    )
    def setUpClass(cls, _ssl_mock):
        cls.table_entity = Table(
            id=uuid4(),
            name="test_collection",
            columns=[
                EntityColumn(name=ColumnName("id"), dataType=DataType.STRING),
                EntityColumn(name=ColumnName("name"), dataType=DataType.STRING),
            ],
        )

        cls.mock_connection = Mock()
        cls.mock_connection.__class__.__name__ = "DynamoDBConnection"

        cls.mock_sampler = Mock()

        cls.nosql_profiler_interface = NoSQLProfilerInterface(
            cls.mock_connection,
            None,
            cls.table_entity,
            None,
            cls.mock_sampler,
            5,
            43200,
        )

    def setUp(self):
        self.nosql_profiler_interface.status.records = []
        self.nosql_profiler_interface.status.failures = []

    def test_table_metric_success_reports_status(self):
        """Verify successful table metric execution reports one status per metric group."""
        mock_metric = ThreadPoolMetrics(
            metrics=[RowCount],
            metric_type=MetricTypes.Table,
            column=None,
            table=self.table_entity,
        )

        self.nosql_profiler_interface._get_metric_fn = {MetricTypes.Table.value: Mock(return_value={"rowCount": 10})}

        mock_client = Mock()
        self.nosql_profiler_interface.compute_metrics(mock_client, mock_metric)

        self.assertEqual(len(self.nosql_profiler_interface.status.records), 1)
        self.assertEqual(self.nosql_profiler_interface.status.records[0], "test_collection__Table")

    def test_column_metric_success_reports_status_with_column_name(self):
        """Verify successful column metric execution reports status with column name."""
        col = SQALikeColumn(name="name", type=DataType.STRING)
        mock_metric = ThreadPoolMetrics(
            metrics=[RowCount],
            metric_type=MetricTypes.Static,
            column=col,
            table=self.table_entity,
        )

        self.nosql_profiler_interface._get_metric_fn = {MetricTypes.Static.value: Mock(return_value={"nullCount": 0})}

        mock_client = Mock()
        self.nosql_profiler_interface.compute_metrics(mock_client, mock_metric)

        self.assertEqual(len(self.nosql_profiler_interface.status.records), 1)
        self.assertEqual(
            self.nosql_profiler_interface.status.records[0],
            "test_collection.name__Static",
        )

    def test_multiple_metric_groups_report_separate_statuses(self):
        """Verify each metric group reports a separate status entry."""
        col_id = SQALikeColumn(name="id", type=DataType.STRING)
        col_name = SQALikeColumn(name="name", type=DataType.STRING)

        table_metric = ThreadPoolMetrics(
            metrics=[RowCount],
            metric_type=MetricTypes.Table,
            column=None,
            table=self.table_entity,
        )
        static_metric_id = ThreadPoolMetrics(
            metrics=[RowCount],
            metric_type=MetricTypes.Static,
            column=col_id,
            table=self.table_entity,
        )
        static_metric_name = ThreadPoolMetrics(
            metrics=[RowCount],
            metric_type=MetricTypes.Static,
            column=col_name,
            table=self.table_entity,
        )

        self.nosql_profiler_interface._get_metric_fn = {
            MetricTypes.Table.value: Mock(return_value={"rowCount": 10}),
            MetricTypes.Static.value: Mock(return_value={"nullCount": 0}),
        }

        mock_client = Mock()
        self.nosql_profiler_interface.compute_metrics(mock_client, table_metric)
        self.nosql_profiler_interface.compute_metrics(mock_client, static_metric_id)
        self.nosql_profiler_interface.compute_metrics(mock_client, static_metric_name)

        self.assertEqual(len(self.nosql_profiler_interface.status.records), 3)
        self.assertIn("test_collection__Table", self.nosql_profiler_interface.status.records)
        self.assertIn("test_collection.id__Static", self.nosql_profiler_interface.status.records)
        self.assertIn("test_collection.name__Static", self.nosql_profiler_interface.status.records)

    def test_metric_failure_reports_failure_status(self):
        """Verify failed metric execution reports a failure status."""
        mock_metric = ThreadPoolMetrics(
            metrics=[RowCount],
            metric_type=MetricTypes.Table,
            column=None,
            table=self.table_entity,
        )

        self.nosql_profiler_interface._get_metric_fn = {
            MetricTypes.Table.value: Mock(side_effect=Exception("Database error"))
        }

        mock_client = Mock()
        self.nosql_profiler_interface.compute_metrics(mock_client, mock_metric)

        assert not self.nosql_profiler_interface.status.records
        self.assertEqual(len(self.nosql_profiler_interface.status.failures), 1)

    def test_column_metric_failure_reports_failure_status(self):
        """Verify failed column metric execution reports a failure status."""
        col = SQALikeColumn(name="name", type=DataType.STRING)
        mock_metric = ThreadPoolMetrics(
            metrics=[RowCount],
            metric_type=MetricTypes.Static,
            column=col,
            table=self.table_entity,
        )

        self.nosql_profiler_interface._get_metric_fn = {
            MetricTypes.Static.value: Mock(side_effect=Exception("Column error"))
        }

        mock_client = Mock()
        self.nosql_profiler_interface.compute_metrics(mock_client, mock_metric)

        assert not self.nosql_profiler_interface.status.records
        self.assertEqual(len(self.nosql_profiler_interface.status.failures), 1)

    def test_mixed_success_and_failure_reports_both(self):
        """Verify mixed success and failure metrics report both statuses."""
        col_id = SQALikeColumn(name="id", type=DataType.STRING)
        col_name = SQALikeColumn(name="name", type=DataType.STRING)

        success_metric = ThreadPoolMetrics(
            metrics=[RowCount],
            metric_type=MetricTypes.Static,
            column=col_id,
            table=self.table_entity,
        )
        failure_metric = ThreadPoolMetrics(
            metrics=[RowCount],
            metric_type=MetricTypes.Static,
            column=col_name,
            table=self.table_entity,
        )

        call_count = 0

        def mock_static_metrics(*args, **kwargs):
            nonlocal call_count
            call_count += 1
            if call_count == 1:
                return {"nullCount": 0}
            raise Exception("Simulated failure")  # noqa: TRY002

        self.nosql_profiler_interface._get_metric_fn = {MetricTypes.Static.value: mock_static_metrics}

        mock_client = Mock()
        self.nosql_profiler_interface.compute_metrics(mock_client, success_metric)
        self.nosql_profiler_interface.compute_metrics(mock_client, failure_metric)

        assert len(self.nosql_profiler_interface.status.records) == 1
        self.assertEqual(len(self.nosql_profiler_interface.status.failures), 1)
        self.assertEqual(
            self.nosql_profiler_interface.status.records[0],
            "test_collection.id__Static",
        )


@pytest.fixture
def nosql_interface(monkeypatch):
    table = Table(
        id=uuid4(),
        name="test_collection",
        fullyQualifiedName="mongo.default.test_db.test_collection",
        databaseSchema=EntityReference(id=uuid4(), type="databaseSchema", name="test_db"),
        columns=[EntityColumn(name="age", dataType=DataType.INT)],
    )
    client = MagicMock()
    collection = client["test_db"]["test_collection"]
    collection.count_documents.return_value = 10
    collection.aggregate.return_value = [{"_id": None, "max": 42}]
    monkeypatch.setattr("metadata.profiler.interface.profiler_interface.get_ssl_connection", lambda _: client)
    return NoSQLProfilerInterface(MongoDBConnection(hostPort="localhost:27017"), None, table, None, Mock())


def test_supported_metrics_are_aggregated_without_a_null_column(nosql_interface, caplog):
    table = nosql_interface.table
    column = nosql_interface.get_columns()[0]
    with caplog.at_level(logging.DEBUG, logger=Loggers.PROFILER_INTERFACE.value):
        results = nosql_interface.get_all_metrics(
            [
                ThreadPoolMetrics(metrics=[RowCount], metric_type=MetricTypes.Table, table=table),
                ThreadPoolMetrics(metrics=[Max], metric_type=MetricTypes.Static, table=table, column=column),
                ThreadPoolMetrics(metrics=System, metric_type=MetricTypes.System, table=table),
                ThreadPoolMetrics(metrics=UniqueCount, metric_type=MetricTypes.Query, table=table, column=column),
                ThreadPoolMetrics(metrics=[Median], metric_type=MetricTypes.Window, table=table, column=column),
            ]
        )

    assert results["table"] == {"rowCount": 10}
    assert set(results["columns"]) == {"age"}
    assert results["columns"]["age"]["max"] == 42
    assert "system" not in results
    assert "Query metrics are not supported" in caplog.text
    assert "Window metrics are not supported" in caplog.text
    assert "System metrics are not supported" in caplog.text
    assert not nosql_interface.status.failures


@pytest.mark.parametrize("column_name", [None, "age"])
def test_unsupported_custom_metric_logs_warning(nosql_interface, caplog, column_name):
    table = nosql_interface.table
    metric = CustomMetric(
        name="custom_count", expression="SELECT COUNT(*) FROM test_collection", columnName=column_name
    )
    column = nosql_interface.get_columns()[0] if column_name else None
    with caplog.at_level(logging.WARNING, logger=Loggers.PROFILER_INTERFACE.value):
        results = nosql_interface.get_all_metrics(
            [
                ThreadPoolMetrics(metrics=[RowCount], metric_type=MetricTypes.Table, table=table),
                ThreadPoolMetrics(metrics=[metric], metric_type=MetricTypes.Custom, table=table, column=column),
            ]
        )

    assert "custom_count" in caplog.text
    assert "mongo.default.test_db.test_collection" in caplog.text
    assert "not supported" in caplog.text
    assert results["table"] == {"rowCount": 10}
    assert not results["columns"]
    assert not nosql_interface.status.failures
