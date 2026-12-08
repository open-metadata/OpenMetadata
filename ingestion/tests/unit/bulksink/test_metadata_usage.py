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
Unit tests for MetadataUsageBulkSink error handling
"""

import json
import os
import sys
import tempfile
from datetime import date, datetime
from io import StringIO
from types import SimpleNamespace
from unittest import TestCase
from unittest.mock import MagicMock, patch
from uuid import uuid4

import pytest

from metadata.entity_resolution.engine import EntityResolver
from metadata.entity_resolution.table import TableResolver
from metadata.generated.schema.api.data.createQuery import CreateQueryRequest
from metadata.generated.schema.entity.data.table import Table
from metadata.generated.schema.entity.services.serviceType import ServiceType
from metadata.generated.schema.metadataIngestion.workflow import BulkSink
from metadata.generated.schema.type.basic import (
    FullyQualifiedEntityName,
    SqlQuery,
    Timestamp,
)
from metadata.generated.schema.type.tableUsageCount import (
    QueryCostWrapper,
    TableUsageCount,
)
from metadata.ingestion.bulksink.metadata_usage import (
    MetadataUsageBulkSink,
    MetadataUsageSinkConfig,
)
from metadata.ingestion.ometa.client import APIError
from metadata.ingestion.ometa.mixins.es_mixin import FqnSearchResult
from metadata.ingestion.ometa.mixins.query_mixin import OMetaQueryMixin
from metadata.utils.time_utils import datetime_to_timestamp
from metadata.workflow.usage import UsageWorkflow


def create_api_error(status_code: int, message: str) -> APIError:
    """Helper to create APIError with specific status code"""
    http_error = MagicMock()
    http_error.response.status_code = status_code
    return APIError({"code": status_code, "message": message}, http_error=http_error)


def create_mock_table(name: str = "test_table") -> MagicMock:
    """Create a minimal mock Table entity"""
    table = MagicMock()
    table.id.root = uuid4()
    table.name.root = name
    table.fullyQualifiedName.root = f"service.db.schema.{name}"
    return table


def create_table_usage_with_queries() -> TableUsageCount:
    """Create a TableUsageCount with SQL queries for testing"""
    return TableUsageCount(
        table="test_table",
        date="1702000000000",
        databaseName="test_db",
        databaseSchema="test_schema",
        count=1,
        sqlQueries=[
            CreateQueryRequest(
                query=SqlQuery("SELECT * FROM test_table"),
                queryDate=Timestamp(1702000000000),
                service=FullyQualifiedEntityName("test_service"),
            )
        ],
        joins=[],
        serviceName="test_service",
    )


def create_table_usage() -> TableUsageCount:
    """Create a minimal TableUsageCount for testing (no queries)"""
    return TableUsageCount(
        table="test_table",
        date="1702000000000",
        databaseName="test_db",
        databaseSchema="test_schema",
        count=1,
        sqlQueries=None,
        joins=[],
        serviceName="test_service",
    )


class TestMetadataUsageBulkSinkErrorHandling(TestCase):
    """Test APIError handling in MetadataUsageBulkSink"""

    def setUp(self):
        """Set up test fixtures"""
        self.mock_metadata = MagicMock()
        self.config = MetadataUsageSinkConfig(filename="/tmp/test_usage")
        self.sink = MetadataUsageBulkSink(config=self.config, metadata=self.mock_metadata)
        self.sink.service_name = "test_service"

    def test_api_error_409_logs_warning_and_continues(self):
        """Test that 409 (entity conflict) errors are logged as warnings and don't mark as failed"""
        mock_table = create_mock_table()
        table_usage = create_table_usage_with_queries()

        self.mock_metadata.ingest_entity_queries_data.side_effect = create_api_error(409, "Entity already exists")

        initial_failures = len(self.sink.status.failures)
        self.sink.get_table_usage_and_joins([mock_table], table_usage)

        self.assertEqual(
            len(self.sink.status.failures),
            initial_failures,
            "409 error should not add to failures list",
        )

    def test_api_error_400_marks_as_failed(self):
        """Test that 400 (bad request) errors mark the ingestion as failed"""
        mock_table = create_mock_table()
        table_usage = create_table_usage_with_queries()

        self.mock_metadata.ingest_entity_queries_data.side_effect = create_api_error(
            400, "Date range can only include past 30 days starting today"
        )

        initial_failures = len(self.sink.status.failures)
        self.sink.get_table_usage_and_joins([mock_table], table_usage)

        self.assertEqual(
            len(self.sink.status.failures),
            initial_failures + 1,
            "400 error should add to failures list",
        )

    def test_api_error_500_marks_as_failed(self):
        """Test that 500 (server error) errors mark the ingestion as failed"""
        mock_table = create_mock_table()
        table_usage = create_table_usage_with_queries()

        self.mock_metadata.ingest_entity_queries_data.side_effect = create_api_error(500, "Internal server error")

        initial_failures = len(self.sink.status.failures)
        self.sink.get_table_usage_and_joins([mock_table], table_usage)

        self.assertEqual(
            len(self.sink.status.failures),
            initial_failures + 1,
            "500 error should add to failures list",
        )

    def test_api_error_409_allows_processing_to_continue(self):
        """Test that after a 409 error, the sink can continue processing other tables"""
        mock_table1 = create_mock_table("table1")
        mock_table2 = create_mock_table("table2")
        table_usage = create_table_usage_with_queries()

        call_count = [0]

        def side_effect_fn(*args, **kwargs):
            call_count[0] += 1
            if call_count[0] == 1:
                raise create_api_error(409, "Entity already exists")
            return None  # noqa: RET501

        self.mock_metadata.ingest_entity_queries_data.side_effect = side_effect_fn

        initial_failures = len(self.sink.status.failures)
        self.sink.get_table_usage_and_joins([mock_table1, mock_table2], table_usage)

        self.assertEqual(
            len(self.sink.status.failures),
            initial_failures,
            "409 errors should not add to failures list",
        )
        self.assertEqual(
            self.mock_metadata.ingest_entity_queries_data.call_count,
            2,
            "Both tables should be processed",
        )


class TestPublishQueryCostNoneHandling(TestCase):
    """
    Test that publish_query_cost handles mask_query returning None
    without crashing (AttributeError: 'NoneType' has no attribute 'encode').

    This was a customer-facing bug where a 13-hour usage workflow would
    complete successfully but crash at the very end during query cost
    publishing when mask_query failed to parse certain SQL queries.
    """

    def _create_mixin_instance(self):
        """Create a minimal OMetaQueryMixin instance with mocked dependencies"""
        obj = OMetaQueryMixin()
        obj.client = MagicMock()
        obj.get_by_name = MagicMock(return_value=None)
        obj.get_suffix = MagicMock(return_value="/api/v1/queries")
        return obj

    def _create_cost_record(self, query="SELECT * FROM t", dialect="trino"):
        """Create a QueryCostWrapper for testing"""
        return QueryCostWrapper(
            cost=1.5,
            count=3.0,
            date="1702000000000",
            query=query,
            dialect=dialect,
            totalDuration=10.0,
        )

    @patch("metadata.ingestion.ometa.mixins.query_mixin.mask_query")
    def test_publish_query_cost_mask_query_returns_none(self, mock_mask_query):
        """
        When mask_query returns None, publish_query_cost should fall back
        to the original query instead of crashing on None.encode().
        """
        mock_mask_query.return_value = None
        obj = self._create_mixin_instance()
        record = self._create_cost_record()

        # Should NOT raise AttributeError: 'NoneType' has no attribute 'encode'
        result = obj.publish_query_cost(record, "test_service")

        # Returns None because get_by_name returns None (query not found)
        self.assertIsNone(result)
        mock_mask_query.assert_called_once_with(record.query, record.dialect)

    @patch("metadata.ingestion.ometa.mixins.query_mixin.mask_query")
    def test_publish_query_cost_mask_query_returns_none_uses_original_query_hash(self, mock_mask_query):
        """
        When mask_query returns None, the hash should be computed from the
        original query text, not from None.
        """
        mock_mask_query.return_value = None
        obj = self._create_mixin_instance()
        record = self._create_cost_record(query="SELECT col FROM my_table")

        obj.publish_query_cost(record, "test_service")

        # Verify get_by_name was called with a hash of the original query
        expected_hash = obj._get_query_hash("SELECT col FROM my_table")
        obj.get_by_name.assert_called_once()
        call_kwargs = obj.get_by_name.call_args
        self.assertIn(
            expected_hash,
            str(call_kwargs),
            "Should use hash of original query when mask_query returns None",
        )

    @patch("metadata.ingestion.ometa.mixins.query_mixin.mask_query")
    def test_publish_query_cost_mask_query_returns_valid_string(self, mock_mask_query):
        """
        When mask_query returns a valid masked string, it should be used
        for hashing (normal path).
        """
        mock_mask_query.return_value = "SELECT * FROM t WHERE col = ?"
        obj = self._create_mixin_instance()
        record = self._create_cost_record()

        result = obj.publish_query_cost(record, "test_service")

        self.assertIsNone(result)
        expected_hash = obj._get_query_hash("SELECT * FROM t WHERE col = ?")
        obj.get_by_name.assert_called_once()
        call_kwargs = obj.get_by_name.call_args
        self.assertIn(
            expected_hash,
            str(call_kwargs),
            "Should use hash of masked query",
        )


class TestHandleQueryCostErrorHandling(TestCase):
    """
    Test that handle_query_cost in MetadataUsageBulkSink catches exceptions
    from publish_query_cost so one bad record doesn't crash the entire
    post-workflow query cost processing.
    """

    def setUp(self):
        self.mock_metadata = MagicMock()
        self.config = MetadataUsageSinkConfig(filename=tempfile.mkdtemp())
        self.sink = MetadataUsageBulkSink(config=self.config, metadata=self.mock_metadata)
        self.sink.service_name = "test_service"

    def tearDown(self):
        import shutil

        if os.path.exists(self.config.filename):  # noqa: PTH110
            shutil.rmtree(self.config.filename)

    def _write_cost_file(self, records):
        """Write query cost records to a staging file"""
        filepath = os.path.join(self.config.filename, "test_service_1702000000000_query")  # noqa: PTH118
        with open(filepath, "w") as f:  # noqa: PTH123
            for record in records:
                f.write(json.dumps(record) + "\n")

    def test_handle_query_cost_continues_after_exception(self):
        """
        If publish_query_cost raises an exception for one record,
        handle_query_cost should catch it and continue processing
        remaining records.
        """
        records = [
            {
                "queryHash": "hash1",
                "date": "1702000000000",
                "cost": 1.0,
                "count": 1.0,
                "query": "SELECT bad_query",
                "dialect": "trino",
                "totalDuration": 5.0,
            },
            {
                "queryHash": "hash2",
                "date": "1702000000000",
                "cost": 2.0,
                "count": 1.0,
                "query": "SELECT good_query",
                "dialect": "trino",
                "totalDuration": 3.0,
            },
        ]
        self._write_cost_file(records)

        call_count = [0]

        def side_effect(*args, **kwargs):
            call_count[0] += 1
            if call_count[0] == 1:
                raise AttributeError("'NoneType' object has no attribute 'encode'")
            return None  # noqa: RET501

        self.mock_metadata.publish_query_cost.side_effect = side_effect

        # Should NOT raise - exception is caught internally
        self.sink.handle_query_cost()

        # Both records should have been attempted
        self.assertEqual(
            self.mock_metadata.publish_query_cost.call_count,
            2,
            "Both cost records should be attempted even if first one fails",
        )

    def test_handle_query_cost_no_crash_on_empty_dir(self):
        """handle_query_cost should not crash when there are no cost files"""
        # Directory exists but has no _query files
        self.sink.handle_query_cost()
        self.mock_metadata.publish_query_cost.assert_not_called()

    def test_handle_query_cost_processes_all_records_on_success(self):
        """All records should be published when there are no errors"""
        records = [
            {
                "queryHash": f"hash{i}",
                "date": "1702000000000",
                "cost": float(i),
                "count": 1.0,
                "query": f"SELECT col{i} FROM table{i}",
                "dialect": "trino",
                "totalDuration": float(i),
            }
            for i in range(5)
        ]
        self._write_cost_file(records)

        self.sink.handle_query_cost()

        self.assertEqual(
            self.mock_metadata.publish_query_cost.call_count,
            5,
            "All 5 cost records should be published",
        )


def _usage_record_line() -> str:
    return json.dumps(create_table_usage().model_dump_json()) + "\n"


def _metadata_for_usage_resolution(table: Table):
    metadata = MagicMock()
    entities = {table.fullyQualifiedName.root: table}
    published = []
    joins = []

    def get_by_name(*, fqn, **_kwargs):
        return entities.get(fqn)

    metadata.get_by_name.side_effect = get_by_name
    metadata.publish_table_usage.side_effect = lambda entity, request: published.append((entity.id, request.count))
    metadata.publish_frequently_joined_with.side_effect = lambda entity, request: joins.append((entity.id, request))
    return metadata, entities, published, joins


def test_table_usage_run_reuses_resolution_across_files_and_refreshes_next_run():
    table = Table(
        id=uuid4(),
        name="test_table",
        fullyQualifiedName="test_service.test_db.test_schema.test_table",
        columns=[],
    )
    metadata, entities, published, _ = _metadata_for_usage_resolution(table)
    sink = MetadataUsageBulkSink(
        config=MetadataUsageSinkConfig(filename="/tmp/test_usage"),
        metadata=metadata,
    )
    recreated = table.model_copy(update={"id": Table(id=uuid4(), name="test_table", columns=[]).id})

    def staged_files():
        yield StringIO(_usage_record_line() * 2)
        entities[table.fullyQualifiedName.root] = recreated
        yield StringIO(_usage_record_line())

    sink.iterate_files = staged_files

    sink.handle_table_usage()

    assert published == [(table.id, 2), (table.id, 1)]
    assert not sink.status.failures
    sink.handle_table_usage()
    assert published[2:] == [(recreated.id, 2), (recreated.id, 1)]


@pytest.mark.parametrize("fail", [False, True])
def test_table_usage_run_closes_resolver_on_success_and_failure(fail):
    table = Table(
        id=uuid4(),
        name="test_table",
        fullyQualifiedName="test_service.test_db.test_schema.test_table",
        columns=[],
    )
    metadata, _, published, _ = _metadata_for_usage_resolution(table)
    sink = MetadataUsageBulkSink(
        config=MetadataUsageSinkConfig(filename="/tmp/test_usage"),
        metadata=metadata,
    )
    resolver = EntityResolver(metadata)

    def broken_iteration(*_args, **_kwargs):
        yield StringIO(_usage_record_line())
        if fail:
            raise RuntimeError("batch iteration failed")

    sink.iterate_files = broken_iteration
    with patch("metadata.ingestion.bulksink.metadata_usage.EntityResolver", return_value=resolver):
        if fail:
            with pytest.raises(RuntimeError, match="batch iteration failed"):
                sink.handle_table_usage()
        else:
            sink.handle_table_usage()

    assert published == [(table.id, 1)]
    with pytest.raises(RuntimeError, match="closed"):
        TableResolver(resolver).resolve(
            service_names=("test_service",),
            database_name="test_db",
            database_schema="test_schema",
            table_name="test_table",
        )
    metadata.close.assert_not_called()


def test_usage_join_targets_use_the_same_run_resolution():
    table = Table(
        id=uuid4(),
        name="test_table",
        fullyQualifiedName="test_service.test_db.test_schema.test_table",
        columns=[
            {"name": "id", "dataType": "INT", "fullyQualifiedName": "test_service.test_db.test_schema.test_table.id"}
        ],
    )
    metadata, entities, published, joins = _metadata_for_usage_resolution(table)
    record = create_table_usage().model_copy(update={"joins": []})
    joined_record = record.model_dump()
    joined_record["joins"] = [
        {
            "tableColumn": {"table": "test_table", "column": "id"},
            "joinedWith": [{"table": "test_table", "column": "id"}],
        }
    ]

    def staged_files():
        yield StringIO(_usage_record_line())
        entities.pop(table.fullyQualifiedName.root)
        yield StringIO(json.dumps(json.dumps(joined_record)) + "\n")

    sink = MetadataUsageBulkSink(MetadataUsageSinkConfig(filename="/tmp/test_usage"), metadata)
    sink.iterate_files = staged_files
    sink.handle_table_usage()
    assert published == [(table.id, 1), (table.id, 1)]
    assert len(joins) == 1
    assert joins[0][0] == table.id
    assert (
        joins[0][1].columnJoins[0].joinedWith[0].fullyQualifiedName.root
        == "test_service.test_db.test_schema.test_table.id"
    )
    assert not sink.status.failures


@pytest.mark.parametrize(
    "source_type,service_type,expected_count",
    [
        ("clickhouse-usage", "Clickhouse", 1),
        ("postgres-usage", "Postgres", 0),
        ("custom-database", "CustomDatabase", 0),
        ("query-log-usage", "Clickhouse", 1),
    ],
)
def test_usage_preserves_service_specific_database_normalization(source_type, service_type, expected_count):
    table = Table(
        id=uuid4(), name="test_table", fullyQualifiedName="test_service.default.test_schema.test_table", columns=[]
    )
    metadata, _, published, _ = _metadata_for_usage_resolution(table)
    metadata.search_fqn_candidates.return_value = FqnSearchResult((table.fullyQualifiedName.root,), 1, True)
    workflow = UsageWorkflow.__new__(UsageWorkflow)
    workflow.metadata = metadata
    workflow.service_type = ServiceType.Database
    workflow.config = SimpleNamespace(
        source=SimpleNamespace(
            type=source_type,
            serviceName="test_service",
            serviceConnection=SimpleNamespace(
                root=SimpleNamespace(config=SimpleNamespace(type=SimpleNamespace(value=service_type)))
            ),
        ),
        bulkSink=BulkSink(type="metadata-usage", config={"filename": "/tmp/test_usage"}),
    )
    with patch.dict(sys.modules, {"metadata.ingestion.source.database.clickhouse.service_spec": None}):
        sink = workflow._get_bulk_sink()
    sink.iterate_files = lambda: iter([StringIO(_usage_record_line())])
    sink.handle_table_usage()
    assert published == ([(table.id, 1)] if expected_count else [])


@pytest.mark.parametrize("failure", ["api", "overflow", "incomplete"])
def test_failed_join_lookup_preserves_usage_queries_lifecycle_and_other_joins(failure):
    table = Table(
        id=uuid4(),
        name="test_table",
        fullyQualifiedName="test_service.test_db.test_schema.test_table",
        columns=[
            {"name": "id", "dataType": "INT", "fullyQualifiedName": "test_service.test_db.test_schema.test_table.id"}
        ],
    )
    metadata, _, published, joins = _metadata_for_usage_resolution(table)
    queries, lifecycles = [], []
    metadata.ingest_entity_queries_data.side_effect = lambda *, entity, queries: published_queries(entity, queries)

    def published_queries(entity, records):
        queries.append((entity.id, [query.query.root for query in records]))

    metadata.patch_life_cycle.side_effect = lambda *, entity, life_cycle: lifecycles.append((entity.id, life_cycle))
    if failure == "api":
        metadata.search_fqn_candidates.side_effect = create_api_error(503, "temporarily unavailable")
    else:
        metadata.search_fqn_candidates.return_value = FqnSearchResult((), 11 if failure == "overflow" else 1, True)
    record = create_table_usage_with_queries().model_dump()
    record["joins"] = [
        {
            "tableColumn": {"table": "test_table", "column": "id"},
            "joinedWith": [{"table": "missing", "column": "id"}, {"table": "test_table", "column": "id"}],
        }
    ]
    sink = MetadataUsageBulkSink(MetadataUsageSinkConfig(filename="/tmp/test_usage"), metadata)
    sink.iterate_files = lambda: iter([StringIO(json.dumps(json.dumps(record)) + "\n")])
    sink.handle_table_usage()
    assert published == [(table.id, 1)]
    assert queries == [(table.id, ["SELECT * FROM test_table"])]
    assert len(lifecycles) == 1
    assert lifecycles[0][0] == table.id
    assert lifecycles[0][1].accessed.timestamp.root == 1702000000000
    assert len(joins) == 1
    assert [join.fullyQualifiedName.root for join in joins[0][1].columnJoins[0].joinedWith] == [
        "test_service.test_db.test_schema.test_table.id"
    ]
    assert not sink.status.failures


@pytest.mark.parametrize("source_type", ["bigquery-usage", "query-log-usage"])
def test_usage_binding_resolves_physical_shards_and_join_targets(source_type):
    family = Table(
        id=uuid4(),
        name="events_yyyymmdd",
        fullyQualifiedName="test_service.test_db.test_schema.events_yyyymmdd",
        tableType="Sharded",
        tableSharding={
            "prefix": "events_",
            "suffixFormat": "YYYYMMDD",
            "shardCount": 2,
            "firstShardDate": "2026-01-01",
            "lastShardDate": "2026-01-02",
            "representative": {
                "databaseName": "test_db",
                "schemaName": "test_schema",
                "tableName": "events_20260102",
                "shardDate": "2026-01-02",
            },
        },
        columns=[
            {
                "name": "id",
                "dataType": "INT",
                "fullyQualifiedName": "test_service.test_db.test_schema.events_yyyymmdd.id",
            }
        ],
    )
    metadata, _, published, joins = _metadata_for_usage_resolution(family)
    workflow = UsageWorkflow.__new__(UsageWorkflow)
    workflow.metadata = metadata
    workflow.service_type = ServiceType.Database
    workflow.config = SimpleNamespace(
        source=SimpleNamespace(
            type=source_type,
            serviceName="test_service",
            serviceConnection=SimpleNamespace(
                root=SimpleNamespace(config=SimpleNamespace(type=SimpleNamespace(value="BigQuery")))
            ),
        ),
        bulkSink=BulkSink(type="metadata-usage", config={"filename": "/tmp/test_usage"}),
    )
    sink = workflow._get_bulk_sink()
    record = create_table_usage().model_dump()
    record["table"] = "events_20260101"
    record["joins"] = [
        {
            "tableColumn": {"table": "events_20260101", "column": "id"},
            "joinedWith": [{"table": "events_20260102", "column": "id"}],
        }
    ]
    sink.iterate_files = lambda: iter([StringIO(json.dumps(json.dumps(record)) + "\n")])
    sink.handle_table_usage()
    assert published == [(family.id, 1)]
    assert len(joins) == 1
    assert joins[0][1].columnJoins[0].joinedWith[0].fullyQualifiedName.root == (
        "test_service.test_db.test_schema.events_yyyymmdd.id"
    )
    assert not sink.status.failures


# 2025-06-05 00:00:00 UTC expressed as epoch milliseconds. This is exactly the
# value the query parser (query_parser.py) stages for an analysis date of
# 2025-06-05 via ``datetime_to_timestamp(..., milliseconds=True)``, which
# attaches UTC to the naive date.
_USAGE_DATE_UTC_MS = 1749081600000


def test_published_usage_date_is_utc_not_host_local(local_tz):
    """UsageRequest.date must be the UTC calendar day of the staged epoch.

    The staged epoch is produced by the query parser via the UTC-attaching
    ``datetime_to_timestamp`` helper. Under ``America/New_York`` a naive
    ``datetime.fromtimestamp`` would shift 2025-06-05 back to 2025-06-04; the
    sink must instead decode it as UTC and publish 2025-06-05.
    """
    local_tz("America/New_York")
    assert datetime_to_timestamp(datetime.strptime("2025-06-05", "%Y-%m-%d"), milliseconds=True) == _USAGE_DATE_UTC_MS

    table = Table(
        id=uuid4(),
        name="test_table",
        fullyQualifiedName="test_service.test_db.test_schema.test_table",
        columns=[],
    )
    metadata = MagicMock()
    entities = {table.fullyQualifiedName.root: table}
    metadata.get_by_name.side_effect = lambda *, fqn, **_kwargs: entities.get(fqn)
    published_usage = []
    metadata.publish_table_usage.side_effect = lambda entity, request: published_usage.append(request)

    record = create_table_usage().model_copy(update={"date": str(_USAGE_DATE_UTC_MS)})

    sink = MetadataUsageBulkSink(
        MetadataUsageSinkConfig(filename="/tmp/test_usage"),
        metadata,
    )
    sink.iterate_files = lambda: iter([StringIO(json.dumps(record.model_dump_json()) + "\n")])
    sink.handle_table_usage()

    # A naive decode under America/New_York would yield "2025-06-04".
    assert len(published_usage) == 1
    assert published_usage[0].date == "2025-06-05"
    assert published_usage[0].count == 1
    assert not sink.status.failures


def test_published_join_start_date_is_utc_not_host_local(local_tz):
    """TableJoins.startDate must be the UTC calendar day of the staged epoch.

    Under ``America/New_York`` a naive ``datetime.fromtimestamp`` would shift
    the startDate for 2025-06-05 back to 2025-06-04; the sink must instead
    decode it as UTC.
    """
    local_tz("America/New_York")
    table = Table(
        id=uuid4(),
        name="test_table",
        fullyQualifiedName="test_service.test_db.test_schema.test_table",
        columns=[
            {"name": "id", "dataType": "INT", "fullyQualifiedName": "test_service.test_db.test_schema.test_table.id"}
        ],
    )
    metadata = MagicMock()
    entities = {table.fullyQualifiedName.root: table}
    metadata.get_by_name.side_effect = lambda *, fqn, **_kwargs: entities.get(fqn)
    published_joins = []
    metadata.publish_frequently_joined_with.side_effect = lambda entity, request: published_joins.append(request)

    record = create_table_usage().model_dump()
    record["date"] = str(_USAGE_DATE_UTC_MS)
    record["joins"] = [
        {
            "tableColumn": {"table": "test_table", "column": "id"},
            "joinedWith": [{"table": "test_table", "column": "id"}],
        }
    ]

    sink = MetadataUsageBulkSink(
        MetadataUsageSinkConfig(filename="/tmp/test_usage"),
        metadata,
    )
    sink.iterate_files = lambda: iter([StringIO(json.dumps(json.dumps(record)) + "\n")])
    sink.handle_table_usage()

    # A naive decode under America/New_York would yield date(2025, 6, 4).
    assert len(published_joins) == 1
    assert published_joins[0].startDate.root == date(2025, 6, 5)
    assert not sink.status.failures


@pytest.mark.parametrize("source_type", ["snowflake-usage", "query-log-usage"])
@pytest.mark.parametrize(
    "sql,query_type,expected_aspect",
    [
        ("UPDATE test_table SET id = 1", "UPDATE", None),
        ("CREATE TABLE test_table (id INT)", "CREATE", None),
        ("ALTER TABLE test_table ADD COLUMN value INT", None, None),
        ("SELECT * FROM test_table", "SELECT", "accessed"),
    ],
)
def test_snowflake_usage_keeps_unverified_source_changes_out_of_lifecycle(
    source_type: str, sql: str, query_type: str | None, expected_aspect: str | None
) -> None:
    _assert_usage_lifecycle_policy(source_type, "Snowflake", sql, query_type, expected_aspect)


@pytest.mark.parametrize(
    "sql,query_type,expected_aspect",
    [
        ("UPDATE test_table SET id = 1", "UPDATE", "updated"),
        ("CREATE TABLE test_table (id INT)", "CREATE", "created"),
        ("SELECT * FROM test_table", "SELECT", "accessed"),
        ("CALL procedure_name()", None, None),
    ],
)
def test_default_usage_policy_preserves_supported_aspects_and_skips_empty_patch(
    sql: str, query_type: str | None, expected_aspect: str | None
) -> None:
    _assert_usage_lifecycle_policy("query-log-usage", "Postgres", sql, query_type, expected_aspect)


@pytest.mark.parametrize(
    "sql,query_type,expected_aspect",
    [
        ("UPDATE test_table SET id = 1", "UPDATE", None),
        ("SELECT * FROM test_table", "SELECT", "accessed"),
    ],
)
def test_unavailable_usage_policy_keeps_access_and_suppresses_unverified_changes(
    sql: str, query_type: str, expected_aspect: str | None, caplog: pytest.LogCaptureFixture
) -> None:
    _assert_usage_lifecycle_policy("query-log-usage", "CustomDatabase", sql, query_type, expected_aspect)
    assert "only access observations" in caplog.text


def _assert_usage_lifecycle_policy(
    source_type: str,
    service_type: str,
    sql: str,
    query_type: str | None,
    expected_aspect: str | None,
) -> None:
    table = Table(
        id=uuid4(),
        name="test_table",
        fullyQualifiedName="test_service.test_db.test_schema.test_table",
        columns=[],
    )
    metadata, _, published, _ = _metadata_for_usage_resolution(table)
    lifecycles = []
    queries = []
    metadata.patch_life_cycle.side_effect = lambda *, entity, life_cycle: lifecycles.append(life_cycle)
    metadata.ingest_entity_queries_data.side_effect = lambda *, entity, queries: published_queries(queries)

    def published_queries(records) -> None:
        queries.extend(records)

    workflow = UsageWorkflow.__new__(UsageWorkflow)
    workflow.metadata = metadata
    workflow.service_type = ServiceType.Database
    workflow.config = SimpleNamespace(
        source=SimpleNamespace(
            type=source_type,
            serviceName="test_service",
            serviceConnection=SimpleNamespace(
                root=SimpleNamespace(config=SimpleNamespace(type=SimpleNamespace(value=service_type)))
            ),
        ),
        bulkSink=BulkSink(type="metadata-usage", config={"filename": "/tmp/test_usage"}),
    )
    sink = workflow._get_bulk_sink()
    record = create_table_usage_with_queries()
    record.sqlQueries[0].query = SqlQuery(sql)
    record.sqlQueries[0].query_type = query_type
    sink.iterate_files = lambda: iter([StringIO(json.dumps(record.model_dump_json()) + "\n")])

    sink.handle_table_usage()

    assert published == [(table.id, 1)]
    assert [query.query.root for query in queries] == [sql]
    if expected_aspect is None:
        assert not lifecycles
    else:
        assert len(lifecycles) == 1
        assert lifecycles[0].model_dump(exclude_none=True) == {expected_aspect: {"timestamp": 1702000000000}}
    assert not sink.status.failures
