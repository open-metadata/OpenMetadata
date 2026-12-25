#  Copyright 2026 Collate
#  Licensed under the Collate Community License, Version 1.0 (the "License");
#  you may not use this file except in compliance with the License.
#  You may obtain a copy of the License at
#  https://github.com/open-metadata/OpenMetadata/blob/main/ingestion/LICENSE
#  Unless required by applicable law or agreed to in writing, software
#  distributed under the License is distributed on an "AS IS" BASIS,
#  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
#  See the License for the specific language governing permissions and
#  limitations under the License.
"""BigQuery jobs are grouped by the storage key after a complete scan."""

from datetime import datetime, timedelta, timezone
from unittest.mock import Mock

import pytest
from google.cloud.bigquery import Client, SchemaField
from google.cloud.bigquery.dataset import DatasetReference
from google.cloud.bigquery.table import RowIterator, TableReference
from pydantic import ValidationError
from sqlalchemy import create_engine, event, text
from sqlalchemy.orm import Session

from metadata.generated.schema.entity.data.table import DmlOperationType
from metadata.generated.schema.entity.services.connections.database.bigQueryConnection import BigQueryConnection
from metadata.generated.schema.metadataIngestion.databaseServiceProfilerPipeline import DatabaseServiceProfilerPipeline
from metadata.ingestion.source.database.bigquery import queries
from metadata.profiler.metrics.system.bigquery import system
from metadata.profiler.metrics.system.bigquery.system import BigQuerySystemMetricsComputer
from metadata.profiler.metrics.system.system import TABLE_BATCH_WINDOW, SystemMetricsWindow
from metadata.utils.time_utils import datetime_to_timestamp

START = datetime(2026, 1, 2, 12, 0, tzinfo=timezone.utc)
WINDOW = SystemMetricsWindow.for_run(START, 2)
DESTINATION = TableReference(DatasetReference("table-project", "orders_dataset"), "orders")
CREDENTIALS = {"gcpConfig": {"type": "gcp_adc"}}


def _job(job_id, *, project="billing-project", time=START, inserted=0, updated=0, deleted=0):
    return {
        "project": project,
        "job": job_id,
        "time": time,
        "inserted": inserted,
        "updated": updated,
        "deleted": deleted,
    }


def _computer(session, destination=DESTINATION, batch=None):
    config = BigQueryConnection.model_validate(
        {
            "credentials": CREDENTIALS,
            "billingProjectId": "billing-project",
            "usageLocation": "EU",
        }
    )
    return BigQuerySystemMetricsComputer(session, destination, config, WINDOW, ["extra-project"], batch=batch)


@pytest.fixture
def session(monkeypatch):
    """Run the profiler SQL locally with a JOBS view per project and BigQuery's timestamp function."""
    engine = create_engine("duckdb:///:memory:", connect_args={"config": {"threads": 1}})
    monkeypatch.setattr(
        queries, "_jobs_view", lambda project, location: f"(SELECT * FROM job_history WHERE project_id = '{project}')"
    )
    with Session(engine) as session:
        session.connection().exec_driver_sql("""
            CREATE MACRO unix_millis(t) AS epoch_ms(date_trunc('milliseconds', t));
            CREATE TABLE jobs (
                project_id VARCHAR, job_id VARCHAR, start_time TIMESTAMPTZ,
                inserted BIGINT, updated BIGINT, deleted BIGINT
            );
            CREATE TABLE destinations AS SELECT *, 'orders_dataset' AS dataset, 'orders' AS target FROM jobs;
            CREATE VIEW job_history AS SELECT *,
                start_time AS creation_time, 'QUERY' AS job_type, 'DONE' AS state,
                NULL AS error_result, 'MERGE' AS statement_type,
                {'project_id': 'table-project', 'dataset_id': dataset, 'table_id': target} AS destination_table,
                {'inserted_row_count': inserted, 'updated_row_count': updated, 'deleted_row_count': deleted} AS dml_statistics
            FROM (SELECT *, 'orders_dataset' AS dataset, 'orders' AS target FROM jobs UNION ALL SELECT * FROM destinations)
        """)
        yield session
    engine.dispose()


def _profiles(session, jobs):
    if jobs:
        session.execute(text("INSERT INTO jobs VALUES (:project, :job, :time, :inserted, :updated, :deleted)"), jobs)
    return _computer(session).get_system_metrics()


def test_dml_jobs_in_the_same_millisecond_share_one_profile_per_operation(session):
    merge = _job("shared-id", inserted=7, deleted=1, updated=5)
    jobs = [
        merge,
        _job("shared-id", project="extra-project", time=START + timedelta(microseconds=900), updated=3),
        merge.copy(),
        _job("next-update", time=START + timedelta(milliseconds=1), updated=2),
    ]

    profiles = _profiles(session, jobs)

    timestamp = datetime_to_timestamp(START, milliseconds=True)
    assert [(profile.timestamp.root, profile.operation, profile.rowsAffected) for profile in profiles] == [
        (timestamp, DmlOperationType.DELETE, 1),
        (timestamp, DmlOperationType.INSERT, 7),
        (timestamp, DmlOperationType.UPDATE, 8),
        (timestamp + 1, DmlOperationType.UPDATE, 2),
    ]


def test_window_includes_only_start_through_last_microsecond(session):
    tick = timedelta(microseconds=1)
    profiles = _profiles(
        session,
        [
            _job("before", time=WINDOW.start - tick, updated=1),
            _job("first", time=WINDOW.start, updated=2),
            _job("last", time=WINDOW.end - tick, updated=3),
            _job("after", time=WINDOW.end, updated=4),
        ],
    )
    assert [(p.timestamp.root, p.rowsAffected) for p in profiles] == [
        (datetime_to_timestamp(WINDOW.start, milliseconds=True), 2),
        (datetime_to_timestamp(WINDOW.end, milliseconds=True) - 1, 3),
    ]


def test_jobs_without_affected_rows_are_skipped(session):
    assert _profiles(session, [_job("quiet", inserted=None, updated=0, deleted=-(2**31))]) == []


def test_only_positive_effects_contribute_at_the_integer_limit(session):
    jobs = [_job("max", updated=2**31 - 1), _job("negative", updated=-1)]
    assert [profile.rowsAffected for profile in _profiles(session, jobs)] == [2**31 - 1]


def test_empty_job_history_is_a_successful_scan(session):
    assert _profiles(session, []) == []


@pytest.mark.parametrize(
    "difference", [{"inserted": 1}, {"updated": None}, {"time": START + timedelta(microseconds=1)}]
)
def test_conflicting_repeated_job_invalidates_the_scan(session, difference):
    with pytest.raises(RuntimeError, match="Conflicting records for BigQuery job billing-project:duplicate"):
        _profiles(session, [_job("duplicate"), _job("duplicate", **difference)])


@pytest.mark.parametrize(
    "counts",
    [(-(2**31) - 1,), (-(2**31) - 1, 2**31 - 1, 3), (2**31,), (2**31 - 1, 1)],
    ids=["single-job-underflow", "underflow-with-offsetting-counts", "single-job-overflow", "operation-total-overflow"],
)
def test_counts_outside_the_backend_integer_range_invalidate_the_scan(session, counts):
    jobs = [_job(str(index), deleted=count) for index, count in enumerate(counts)]

    with pytest.raises(RuntimeError, match="rowsAffected range"):
        _profiles(session, jobs)


def test_more_than_50000_jobs_collapse_to_one_result(session):
    session.execute(
        text("INSERT INTO jobs SELECT 'billing-project', i, :time, 1, 0, 0 FROM range(60000) t(i)"), {"time": START}
    )

    rows = queries.BigQueryQueryResult.get_for_tables(
        session,
        DESTINATION.project,
        ((DESTINATION.dataset_id, DESTINATION.table_id),),
        ("billing-project",),
        "EU",
        WINDOW.start,
        WINDOW.end,
    )
    assert [(row.timestamp_ms, row.operation, row.rows_affected) for row in rows] == [
        (datetime_to_timestamp(START, milliseconds=True), "INSERT", 60_000)
    ]


def test_bin_bound_omits_all_operations(session, monkeypatch):
    monkeypatch.setattr(system, "MAX_SYSTEM_PROFILE_BINS", 1)
    with pytest.raises(RuntimeError, match="More than 1 BigQuery system profile bins"):
        _profiles(session, [_job("merge", inserted=1, updated=1)])


@pytest.fixture
def paged_session():
    client = Mock(spec=Client)
    next_page = Mock()
    client.query_and_wait.return_value = RowIterator(
        client=client,
        api_request=next_page,
        path="/offline/query",
        schema=[
            SchemaField("dataset_id", "STRING"),
            SchemaField("table_id", "STRING"),
            SchemaField("timestamp_ms", "INTEGER"),
            SchemaField("operation", "STRING"),
            SchemaField("rows_affected", "INTEGER"),
        ],
        total_rows=2,
        first_page_response={
            "rows": [{"f": [{"v": "orders_dataset"}, {"v": "orders"}, {"v": "1000"}, {"v": "INSERT"}, {"v": "5"}]}],
            "pageToken": "next",
        },
    )
    engine = create_engine(
        "bigquery://?user_supplied_client=true", connect_args={"client": client, "prefer_bqstorage_client": False}
    )
    with Session(engine) as session:
        yield session, client, next_page
    engine.dispose()


def test_aggregates_are_read_lazily_from_one_query(paged_session):
    session, client, next_page = paged_session
    next_page.return_value = {
        "rows": [{"f": [{"v": "orders_dataset"}, {"v": "orders"}, {"v": "2000"}, {"v": "UPDATE"}, {"v": "7"}]}]
    }
    rows = queries.BigQueryQueryResult.get_for_tables(
        session,
        DESTINATION.project,
        ((DESTINATION.dataset_id, DESTINATION.table_id),),
        ("billing-project", "extra-project"),
        "EU",
        WINDOW.start,
        WINDOW.end,
    )
    assert next(rows).rows_affected == 5
    next_page.assert_not_called()
    assert [row.rows_affected for row in rows] == [7]
    assert client.query_and_wait.call_count == 1
    assert next_page.call_count == 1


def test_failed_job_page_reports_scope_after_an_earlier_row(paged_session, batch):
    session, client, next_page = paged_session
    next_page.side_effect = TimeoutError("job history read timed out")
    with pytest.raises(
        RuntimeError,
        match=r"table-project\.orders_dataset\.orders in EU across billing-project, extra-project.*timed out",
    ):
        _computer(session, DESTINATION, batch).get_system_metrics()
    with pytest.raises(RuntimeError, match="timed out"):
        _computer(session, OTHER, batch).get_system_metrics()
    assert client.query_and_wait.call_count == 1


def test_pipeline_accepts_bounded_history_without_enabling_system_by_default():
    config = DatabaseServiceProfilerPipeline.model_validate(
        {"systemMetricsLookbackDays": 30, "systemMetricsJobProjectIds": ["extra-project"]}
    )
    assert config.systemMetricsLookbackDays == 30
    assert config.systemMetricsJobProjectIds == ["extra-project"]
    assert config.metrics and "system" not in [m.value for m in config.metrics]
    assert DatabaseServiceProfilerPipeline().systemMetricsLookbackDays == 2


@pytest.mark.parametrize(
    "setting",
    [
        {"systemMetricsLookbackDays": 0},
        {"systemMetricsLookbackDays": 31},
    ],
)
def test_pipeline_config_rejects_invalid_lookback_days(setting):
    with pytest.raises(ValidationError):
        DatabaseServiceProfilerPipeline.model_validate(setting)


@pytest.fixture
def batch():
    tables = ["svc.table-project.orders_dataset.orders", "svc.table-project.other.orders"]
    registered = TABLE_BATCH_WINDOW.register(tables)
    try:
        yield registered
    finally:
        TABLE_BATCH_WINDOW.discard(registered)


OTHER = TableReference(DatasetReference("table-project", "other"), "orders")


def test_one_scan_keeps_destinations_separate_and_excludes_unrequested_tables(session, batch):
    session.execute(
        text("""
        INSERT INTO destinations VALUES
        ('billing-project','a',:time,2,NULL,0,'orders_dataset','orders'),
        ('billing-project','b',:time,7,NULL,0,'other','orders'),
        ('billing-project','c',:time,99,NULL,0,'other','ignored')
    """),
        {"time": START},
    )
    statements = []
    event.listen(
        session.connection(),
        "before_cursor_execute",
        lambda conn, cursor, statement, *args: statements.append(statement),
    )
    assert [p.rowsAffected for p in _computer(session, OTHER, batch).get_system_metrics()] == [7]
    assert [p.rowsAffected for p in _computer(session, DESTINATION, batch).get_system_metrics()] == [2]
    assert len(statements) == 1


def test_merge_underflow_rejects_only_its_table_and_preserves_the_signed_minimum(session, batch):
    session.execute(
        text("""
        INSERT INTO destinations VALUES
        ('billing-project','invalid',:time,5,NULL,-2147483649,'orders_dataset','orders'),
        ('billing-project','boundary',:time,7,NULL,-2147483648,'other','orders')
        """),
        {"time": START},
    )
    with pytest.raises(RuntimeError, match="rowsAffected range"):
        _computer(session, DESTINATION, batch).get_system_metrics()
    profiles = _computer(session, OTHER, batch).get_system_metrics()
    assert [(p.operation, p.rowsAffected) for p in profiles] == [(DmlOperationType.INSERT, 7)]


def test_conflict_with_all_null_effects_does_not_poison_another_table(session, batch):
    session.execute(
        text("""
        INSERT INTO destinations VALUES
        ('billing-project','dup',:time,NULL,NULL,NULL,'orders_dataset','orders'),
        ('billing-project','dup',:later,NULL,NULL,NULL,'orders_dataset','orders'),
        ('billing-project','ok',:time,4,NULL,NULL,'other','orders')
    """),
        {"time": START, "later": START + timedelta(microseconds=1)},
    )
    with pytest.raises(RuntimeError, match="Conflicting records for BigQuery job billing-project:dup"):
        _computer(session, DESTINATION, batch).get_system_metrics()
    assert [p.rowsAffected for p in _computer(session, OTHER, batch).get_system_metrics()] == [4]


def test_batch_discards_only_over_limit_table_and_expires_between_runs(session, batch):
    session.execute(
        text("""
        INSERT INTO destinations
        SELECT 'billing-project', i, :time + i * INTERVAL 1 MILLISECOND, 1, NULL, NULL, 'other', 'orders'
        FROM range(10001) AS jobs(i)
    """),
        {"time": START},
    )
    assert _computer(session, DESTINATION, batch).get_system_metrics() == []
    with pytest.raises(RuntimeError, match="More than 10,000"):
        _computer(session, OTHER, batch).get_system_metrics()

    session.execute(text("INSERT INTO jobs VALUES ('billing-project', 'new', :time, 2, NULL, NULL)"), {"time": START})
    next_batch = TABLE_BATCH_WINDOW.register(batch.table_fqns)
    try:
        assert [p.rowsAffected for p in _computer(session, DESTINATION, next_batch).get_system_metrics()] == [2]
    finally:
        TABLE_BATCH_WINDOW.discard(next_batch)
