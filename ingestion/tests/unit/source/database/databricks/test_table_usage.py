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

"""Databricks and Unity Catalog usage: counts from system.access.table_lineage, never query text."""

import re
from collections import namedtuple
from datetime import date, datetime
from unittest.mock import MagicMock

import pytest

from metadata.generated.schema.type.usageRequest import UsageRequest
from metadata.ingestion.api.status import Status
from metadata.ingestion.source.database.databricks.usage import DatabricksUsageSource
from metadata.ingestion.source.database.unitycatalog.usage import UnitycatalogUsageSource

UsageRow = namedtuple("UsageRow", ["table_full_name", "usage_date", "usage_count"])

SERVICE = "svc"


def a_table(name: str) -> MagicMock:
    table = MagicMock()
    table.fullyQualifiedName.root = f"{SERVICE}.{name}"
    return table


def a_source(source_class, rows, tables, failing_days=()):
    """
    A usage source over 2026-12-01 and 2026-12-02, whose warehouse answers each day's
    query with that day's `rows` (and fails for `failing_days`), and whose
    OpenMetadata holds `tables`.
    """

    def execute(statement):
        day = re.search(r"event_date >= DATE'([0-9-]+)'", str(statement)).group(1)
        if day in failing_days:
            raise RuntimeError("permission denied")
        result = MagicMock()
        result.fetchall.return_value = [row for row in rows if str(row.usage_date) == day]
        return result

    connection = MagicMock()
    connection.execute.side_effect = execute
    engine = MagicMock()
    engine.connect.return_value.__enter__.return_value = connection

    source = source_class.__new__(source_class)
    source.config = MagicMock(serviceName=SERVICE)
    source.start, source.end = datetime(2026, 12, 1), datetime(2026, 12, 3)
    source.status = Status()
    source.engine = engine
    source.sql_client = engine
    source.metadata = MagicMock()
    source.metadata.get_by_name.side_effect = lambda entity, fqn: tables.get(fqn)
    return source, connection


def published(source) -> list[tuple[str, UsageRequest]]:
    return [
        (call.args[0].fullyQualifiedName.root, call.args[1])
        for call in source.metadata.publish_table_usage.call_args_list
    ]


@pytest.fixture(params=[DatabricksUsageSource, UnitycatalogUsageSource])
def source_class(request):
    return request.param


def test_counts_are_published_per_table_and_day(source_class):
    orders, users = a_table("cat.sch.orders"), a_table("cat.sch.users")
    rows = [
        UsageRow("cat.sch.orders", date(2026, 12, 1), 3),
        UsageRow("cat.sch.orders", date(2026, 12, 2), 5),
        UsageRow("cat.sch.users", date(2026, 12, 2), 1),
    ]
    source, connection = a_source(source_class, rows, {"svc.cat.sch.orders": orders, "svc.cat.sch.users": users})

    assert list(source._iter()) == []

    assert published(source) == [
        ("svc.cat.sch.orders", UsageRequest(date="2026-12-01", count=3)),
        ("svc.cat.sch.orders", UsageRequest(date="2026-12-02", count=5)),
        ("svc.cat.sch.users", UsageRequest(date="2026-12-02", count=1)),
    ]
    queries = [str(call.args[0]) for call in connection.execute.call_args_list]
    assert all("system.access.table_lineage" in query for query in queries)
    assert not any("query.history" in query or "statement_text" in query for query in queries)
    assert [re.findall(r"DATE'([0-9-]+)'", query)[:2] for query in queries] == [
        ["2026-12-01", "2026-12-02"],
        ["2026-12-02", "2026-12-03"],
    ]


def test_query_counts_each_event_once_on_both_sides_without_the_ingestion_principal(source_class):
    source, connection = a_source(source_class, [], {})

    list(source._iter())

    query = " ".join(str(connection.execute.call_args.args[0]).split())
    # one event spans a row per source of a write, so it is counted once
    assert "COUNT(DISTINCT event_id) AS usage_count" in query
    # reads count for the source table, writes for the target
    assert "SELECT source_table_full_name AS table_full_name" in query
    assert "UNION ALL SELECT target_table_full_name AS table_full_name" in query
    # OpenMetadata's own metadata, profiler and sample reads are not usage
    assert "WHERE created_by IS DISTINCT FROM current_user()" in query


def test_each_day_is_read_and_closed_before_it_is_published(source_class):
    orders = a_table("cat.sch.orders")
    source, _ = a_source(
        source_class, [UsageRow("cat.sch.orders", date(2026, 12, 1), 3)], {"svc.cat.sch.orders": orders}
    )
    events = []
    source.engine.connect.return_value.__exit__.side_effect = lambda *_: events.append("closed")
    source.metadata.publish_table_usage.side_effect = lambda *_: events.append("published")

    list(source._iter())

    assert events == ["closed", "published", "closed"]


def test_tables_not_ingested_or_unnamed_are_skipped(source_class):
    rows = [
        UsageRow("cat.sch.elsewhere", date(2026, 12, 1), 2),
        UsageRow("s3://bucket/path", date(2026, 12, 1), 4),
    ]
    source, _ = a_source(source_class, rows, {})

    assert list(source._iter()) == []
    assert published(source) == []


def test_a_failed_publish_is_reported_and_the_next_table_still_published(source_class):
    orders, users = a_table("cat.sch.orders"), a_table("cat.sch.users")
    rows = [
        UsageRow("cat.sch.orders", date(2026, 12, 1), 3),
        UsageRow("cat.sch.users", date(2026, 12, 1), 1),
    ]
    source, _ = a_source(source_class, rows, {"svc.cat.sch.orders": orders, "svc.cat.sch.users": users})
    source.metadata.publish_table_usage.side_effect = [RuntimeError("boom"), None]

    results = list(source._iter())

    assert [result.left.name for result in results] == ["cat.sch.orders"]
    assert source.metadata.publish_table_usage.call_count == 2


def test_a_failed_day_is_reported_and_the_other_days_of_the_table_still_published(source_class):
    orders = a_table("cat.sch.orders")
    rows = [
        UsageRow("cat.sch.orders", date(2026, 12, 1), 3),
        UsageRow("cat.sch.orders", date(2026, 12, 2), 5),
    ]
    source, _ = a_source(source_class, rows, {"svc.cat.sch.orders": orders})
    source.metadata.publish_table_usage.side_effect = [RuntimeError("boom"), None]

    results = list(source._iter())

    assert len(results) == 1
    assert "2026-12-01" in results[0].left.error
    assert published(source)[1] == ("svc.cat.sch.orders", UsageRequest(date="2026-12-02", count=5))
    assert source.status.records == ["Table: svc.cat.sch.orders"]


def test_a_failed_publish_is_not_counted_as_scanned(source_class):
    orders = a_table("cat.sch.orders")
    source, _ = a_source(
        source_class, [UsageRow("cat.sch.orders", date(2026, 12, 1), 3)], {"svc.cat.sch.orders": orders}
    )
    source.metadata.publish_table_usage.side_effect = RuntimeError("boom")

    results = list(source._iter())

    assert len(results) == 1
    assert source.status.records == []


def test_a_failed_table_lookup_is_reported_and_the_next_table_still_published(source_class):
    users = a_table("cat.sch.users")
    rows = [
        UsageRow("cat.sch.orders", date(2026, 12, 1), 3),
        UsageRow("cat.sch.users", date(2026, 12, 1), 1),
    ]
    source, _ = a_source(source_class, rows, {})
    source.metadata.get_by_name.side_effect = [RuntimeError("server down"), users]

    results = list(source._iter())

    assert [result.left.name for result in results] == ["cat.sch.orders"]
    assert published(source) == [("svc.cat.sch.users", UsageRequest(date="2026-12-01", count=1))]


def test_an_unreadable_day_is_a_failure_and_the_other_days_still_published(source_class):
    orders = a_table("cat.sch.orders")
    rows = [
        UsageRow("cat.sch.orders", date(2026, 12, 1), 3),
        UsageRow("cat.sch.orders", date(2026, 12, 2), 5),
    ]
    source, _ = a_source(source_class, rows, {"svc.cat.sch.orders": orders}, failing_days=("2026-12-01",))

    results = list(source._iter())

    assert len(results) == 1
    assert "2026-12-01" in results[0].left.error
    assert "permission denied" in results[0].left.error
    assert published(source) == [("svc.cat.sch.orders", UsageRequest(date="2026-12-02", count=5))]
