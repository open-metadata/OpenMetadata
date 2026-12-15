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

"""Tests for sampler processor execution and status handling."""

import logging
import sqlite3
import uuid
from unittest.mock import MagicMock, Mock, patch

import pytest
from sqlalchemy import Column as SqaColumn
from sqlalchemy import Integer, create_engine, event, text
from sqlalchemy.orm import declarative_base
from sqlalchemy.pool import Pool, QueuePool

from metadata.generated.schema.entity.data.container import Container, ContainerDataModel
from metadata.generated.schema.entity.data.table import Column, ColumnName, DataType, Table, TableData
from metadata.generated.schema.entity.services.connections.database.databricksConnection import (
    DatabricksConnection,
)
from metadata.generated.schema.entity.services.connections.database.sqliteConnection import (
    SQLiteConnection,
    SQLiteScheme,
)
from metadata.generated.schema.entity.services.connections.metadata.openMetadataConnection import (
    OpenMetadataConnection,
)
from metadata.generated.schema.metadataIngestion.storageServiceAutoClassificationPipeline import (
    StorageServiceAutoClassificationPipeline,
)
from metadata.generated.schema.metadataIngestion.workflow import (
    OpenMetadataWorkflowConfig,
    Processor,
    Sink,
    Source,
    SourceConfig,
    WorkflowConfig,
)
from metadata.generated.schema.type.basic import FullyQualifiedEntityName, Uuid
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.profiler.api.models import ProfilerProcessorConfig
from metadata.profiler.source.model import ProfilerSourceAndEntity
from metadata.profiler.source.profiler_source_interface import ProfilerSourceInterface
from metadata.sampler.processor import SamplerProcessor
from metadata.sampler.sampler_config import DatabaseSamplerConfig
from metadata.sampler.sqlalchemy.databricks.sampler import DatabricksSamplerInterface
from metadata.sampler.sqlalchemy.sampler import SQASampler
from metadata.utils.auto_classification_logging import auto_classification_logging


@pytest.fixture
def container_entity():
    """Create a test Container entity"""
    return Container(
        id=uuid.uuid4(),
        name="test_container",
        fullyQualifiedName=FullyQualifiedEntityName(root="s3_service.test_container"),
        service=EntityReference(
            id=Uuid(root=uuid.uuid4()),
            type="storageService",
            name="s3_service",
            fullyQualifiedName="s3_service",
        ),
        dataModel=ContainerDataModel(
            columns=[
                Column(name="id", dataType=DataType.INT),
                Column(name="name", dataType=DataType.STRING),
                Column(name="email", dataType=DataType.STRING),
            ]
        ),
    )


@pytest.fixture
def table_entity():
    """Create a test Table entity for comparison"""
    return Table(
        id=uuid.uuid4(),
        name="test_table",
        fullyQualifiedName=FullyQualifiedEntityName("mysql.db.test_table"),
        columns=[
            Column(name="id", dataType=DataType.INT),
            Column(name="name", dataType=DataType.STRING),
        ],
    )


@pytest.fixture
def workflow_config():
    """Create test workflow configuration"""
    config = OpenMetadataWorkflowConfig(
        source=Source(
            type="s3",
            serviceName="s3_service",
            sourceConfig=SourceConfig(
                config=StorageServiceAutoClassificationPipeline(storeSampleData=True, sampleDataCount=50),
            ),
        ),
        processor=Processor(type="orm-profiler", config={}),
        sink=Sink(type="metadata-rest", config={}),
        workflowConfig=WorkflowConfig(
            openMetadataServerConfig=OpenMetadataConnection(
                hostPort="localhost:8585/api",
            )
        ),
    )
    # Mock the serviceConnection structure
    config.source.serviceConnection = Mock()
    config.source.serviceConnection.root = Mock()
    config.source.serviceConnection.root.config = {}
    return config


@pytest.fixture
def profiler_record(table_entity):
    return ProfilerSourceAndEntity(
        profiler_source=MagicMock(spec=ProfilerSourceInterface),
        entity=table_entity,
    )


@pytest.fixture
def sampler_processor_factory(monkeypatch, workflow_config, profiler_record):
    def create(
        error: RuntimeError | None = None,
        is_skippable: bool = False,
        *,
        has_columns: bool = True,
        has_sampler_context: bool = True,
        sample_data: TableData | None = None,
    ):
        adapter = MagicMock()
        adapter.get_columns.return_value = profiler_record.entity.columns if has_columns else []
        adapter.build_sampler_kwargs.return_value = {} if has_sampler_context else None
        sampler = MagicMock()
        if error is not None:
            sampler.generate_sample_data.side_effect = error
        else:
            sampler.generate_sample_data.return_value = sample_data or TableData(
                columns=[ColumnName(root="id")], rows=[["1"]]
            )
        sampler_class = MagicMock()
        sampler_class.create.return_value = sampler
        sampler_class.is_skippable_sampling_error.return_value = is_skippable
        monkeypatch.setattr("metadata.sampler.processor.adapter_for", lambda entity: adapter)
        monkeypatch.setattr("metadata.sampler.processor.import_sampler_class", lambda *args, **kwargs: sampler_class)

        metadata = MagicMock()
        metadata.get_profiler_config_settings.return_value = None
        processor = SamplerProcessor(
            config=workflow_config,
            metadata=metadata,
            profiler_config_class=ProfilerProcessorConfig,
        )
        return processor, profiler_record, profiler_record.entity, sampler_class

    return create


def test_skippable_sampling_error_adds_one_warning_without_a_failure(sampler_processor_factory):
    processor, record, table, _ = sampler_processor_factory(
        RuntimeError("[UC_DEPENDENCY_DOES_NOT_EXIST] missing view dependency"),
        is_skippable=True,
    )
    entity_fqn = table.fullyQualifiedName.root

    response = processor.run(record)

    assert response is None
    assert processor.status.failures == []
    assert processor.status.records == []
    assert len(processor.status.warnings) == 1
    warning = processor.status.warnings[0]
    assert list(warning) == [entity_fqn]
    assert warning[entity_fqn].startswith("Skipping sample collection")
    assert "UC_DEPENDENCY_DOES_NOT_EXIST" in warning[entity_fqn]


def test_unrecognized_sampling_error_remains_a_failure(sampler_processor_factory):
    processor, record, table, _ = sampler_processor_factory(
        RuntimeError("boom"),
        is_skippable=False,
    )
    entity_fqn = table.fullyQualifiedName.root

    response = processor.run(record)

    assert response is None
    assert not any(
        warning.get(entity_fqn, "").startswith("Skipping sample collection") for warning in processor.status.warnings
    )
    assert len(processor.status.failures) == 1
    failure = processor.status.failures[0]
    assert failure.name == entity_fqn
    assert "boom" in failure.error
    assert "RuntimeError" in failure.stackTrace


def test_sampler_processor_skips_entities_without_columns(sampler_processor_factory):
    processor, record, _, sampler_class = sampler_processor_factory(has_columns=False)

    response = processor.run(record)

    assert response is None
    assert processor.status.failures == []
    assert processor.status.records == []
    sampler_class.create.assert_not_called()


def test_sampler_processor_reports_missing_sampler_context(sampler_processor_factory):
    processor, record, table, sampler_class = sampler_processor_factory(has_sampler_context=False)

    response = processor.run(record)

    assert response is None
    assert processor.status.records == []
    assert len(processor.status.failures) == 1
    failure = processor.status.failures[0]
    assert failure.name == table.fullyQualifiedName.root
    assert "Could not build sampler context" in failure.error
    sampler_class.create.assert_not_called()


def test_sampler_processor_public_run_returns_and_scans_sample_data(sampler_processor_factory):
    expected_data = TableData(columns=[ColumnName(root="id")], rows=[["sample"]])
    processor, record, table, _ = sampler_processor_factory(sample_data=expected_data)

    response = processor.run(record)

    assert response is not None
    assert response.entity == table
    assert response.sample_data.data == expected_data
    assert processor.status.warnings == []
    assert processor.status.failures == []
    assert processor.status.records == ["SamplerResponse [test_table]"]


@pytest.mark.parametrize("error", [None, RuntimeError("synthetic source failure")])
def test_sampling_stage_preserves_results_and_failure_handling(sampler_processor_factory, caplog, error):
    processor, record, _, _ = sampler_processor_factory(error=error)
    with caplog.at_level(logging.DEBUG, logger="metadata.Diagnostics"), auto_classification_logging():
        response = processor.run(record)
    emitted = [r.getMessage() for r in caplog.records if r.getMessage().startswith("auto_classification.stage")]
    assert len(emitted) == 2
    assert all("stage=sample_fetch" in message for message in emitted)
    assert (response is None) == (error is not None)
    assert len(processor.status.failures) == int(error is not None)


@patch("metadata.sampler.processor.import_sampler_class")
def test_sampler_processor_handles_container(mock_import_sampler, container_entity, workflow_config):
    """Test that SamplerProcessor can handle Container entities"""

    mock_sampler_class = MagicMock()
    mock_sampler_instance = MagicMock()
    mock_sampler_instance.generate_sample_data.return_value = TableData(
        columns=[
            ColumnName(root="id"),
            ColumnName(root="name"),
            ColumnName(root="email"),
        ],
        rows=[
            ["1", "Alice", "alice@example.com"],
            ["2", "Bob", "bob@example.com"],
        ],
    )
    mock_sampler_class.create.return_value = mock_sampler_instance
    mock_import_sampler.return_value = mock_sampler_class

    metadata_mock = MagicMock()
    metadata_mock.get_profiler_config_settings.return_value = None

    processor = SamplerProcessor(
        config=workflow_config,
        metadata=metadata_mock,
    )

    profiler_source = MagicMock()
    record = ProfilerSourceAndEntity.model_construct(profiler_source=profiler_source, entity=container_entity)

    result = processor._run(record)

    assert result.right is not None
    assert result.left is None
    assert result.right.entity == container_entity
    assert result.right.sample_data is not None
    assert result.right.sample_data.store is True


@patch("metadata.sampler.processor.import_sampler_class")
def test_sampler_processor_handles_table(mock_import_sampler, table_entity, workflow_config):
    """Test that SamplerProcessor still handles Table entities correctly"""

    mock_sampler_class = MagicMock()
    mock_sampler_instance = MagicMock()
    mock_sampler_instance.generate_sample_data.return_value = TableData(
        columns=[
            ColumnName(root="id"),
            ColumnName(root="name"),
        ],
        rows=[
            ["1", "Alice"],
            ["2", "Bob"],
        ],
    )
    mock_sampler_class.create.return_value = mock_sampler_instance
    mock_import_sampler.return_value = mock_sampler_class

    metadata_mock = MagicMock()
    metadata_mock.get_profiler_config_settings.return_value = None

    with patch("metadata.utils.profiler_utils.get_context_entities") as mock_get_context:
        mock_database_entity = MagicMock()
        mock_get_context.return_value = (None, mock_database_entity, None)

        with patch("metadata.sampler.entity_adapters.build_database_service_conn_config") as mock_build_conn:
            mock_build_conn.return_value = {}

            with patch("metadata.sampler.entity_adapters.get_profile_sample_config") as mock_sample_cfg:
                from metadata.sampler.models import SampleConfig

                mock_sample_cfg.return_value = SampleConfig()

                with patch("metadata.sampler.entity_adapters.get_sample_data_count_config") as mock_count:
                    mock_count.return_value = 50

                    processor = SamplerProcessor(
                        config=workflow_config,
                        metadata=metadata_mock,
                    )

                    profiler_source = MagicMock()
                    record = ProfilerSourceAndEntity.model_construct(
                        profiler_source=profiler_source, entity=table_entity
                    )

                    result = processor._run(record)

                    assert result.right is not None
                    assert result.left is None
                    assert result.right.entity == table_entity


def test_sampler_processor_container_no_context_entities_needed(container_entity, workflow_config):
    """Test that container sampling doesn't require database/schema context"""

    with patch("metadata.sampler.processor.import_sampler_class") as mock_import:
        mock_sampler_class = MagicMock()
        mock_sampler_instance = MagicMock()
        mock_sampler_instance.generate_sample_data.return_value = TableData(columns=[], rows=[])
        mock_sampler_class.create.return_value = mock_sampler_instance
        mock_import.return_value = mock_sampler_class

        metadata_mock = MagicMock()
        metadata_mock.get_profiler_config_settings.return_value = None

        processor = SamplerProcessor(
            config=workflow_config,
            metadata=metadata_mock,
        )

        profiler_source = MagicMock()
        record = ProfilerSourceAndEntity.model_construct(profiler_source=profiler_source, entity=container_entity)

        processor._run(record)

        call_args = mock_sampler_class.create.call_args
        assert "schema_entity" not in call_args.kwargs
        assert "database_entity" not in call_args.kwargs
        assert call_args.kwargs["entity"] == container_entity


def test_sampler_processor_unsupported_entity_type(workflow_config):
    """Test that processor rejects unsupported entity types"""

    unsupported_entity = MagicMock()
    unsupported_entity.fullyQualifiedName.root = "unsupported.entity"

    with patch("metadata.sampler.processor.import_sampler_class"):
        metadata_mock = MagicMock()
        metadata_mock.get_profiler_config_settings.return_value = None

        processor = SamplerProcessor(
            config=workflow_config,
            metadata=metadata_mock,
        )

        profiler_source = MagicMock()
        record = ProfilerSourceAndEntity.model_construct(profiler_source=profiler_source, entity=unsupported_entity)

        result = processor._run(record)

        assert result.left is not None
        assert result.right is None
        assert "Unsupported entity type" in result.left.error


def test_sample_data_store_flag_respected(container_entity, workflow_config):
    """Test that storeSampleData flag is properly passed to SampleData"""

    workflow_config.source.sourceConfig.config.storeSampleData = False

    with patch("metadata.sampler.processor.import_sampler_class") as mock_import:
        mock_sampler_class = MagicMock()
        mock_sampler_instance = MagicMock()
        mock_sampler_instance.generate_sample_data.return_value = TableData(columns=[], rows=[])
        mock_sampler_class.create.return_value = mock_sampler_instance
        mock_import.return_value = mock_sampler_class

        metadata_mock = MagicMock()
        metadata_mock.get_profiler_config_settings.return_value = None

        processor = SamplerProcessor(
            config=workflow_config,
            metadata=metadata_mock,
        )

        profiler_source = MagicMock()
        record = ProfilerSourceAndEntity.model_construct(profiler_source=profiler_source, entity=container_entity)

        result = processor._run(record)

        assert result.right.sample_data.store is False


TWO_TABLES = ("first_table", "second_table")


def _seed_sqlite(path, orm_tables, ids) -> SQLiteConnection:
    engine = create_engine(f"sqlite:///{path}")
    next(iter(orm_tables)).metadata.create_all(engine)
    with engine.begin() as conn:
        for orm in orm_tables:
            conn.execute(orm.__table__.insert(), [{"id": row_id} for row_id in ids])
    engine.dispose()
    return SQLiteConnection(scheme=SQLiteScheme.sqlite_pysqlite, databaseMode=f"{path}?check_same_thread=False")


@pytest.fixture
def two_table_db(tmp_path):
    """A SQLite file holding two tables of two rows each, and their ORM classes."""
    base = declarative_base()
    orm_tables = {
        name: type(name, (base,), {"__tablename__": name, "id": SqaColumn(Integer, primary_key=True)})
        for name in TWO_TABLES
    }
    path = tmp_path / "shared.db"
    _seed_sqlite(path, list(orm_tables.values()), [1, 2])
    return path, orm_tables


@pytest.fixture
def pool_events():
    """DBAPI connections opened and closed by any pool while the test runs."""
    opened, closed = [], []
    on_connect = lambda dbapi_conn, record: opened.append(dbapi_conn)  # noqa: E731
    on_close = lambda dbapi_conn, record: closed.append(dbapi_conn)  # noqa: E731
    event.listen(Pool, "connect", on_connect)
    event.listen(Pool, "close", on_close)
    yield opened, closed
    event.remove(Pool, "connect", on_connect)
    event.remove(Pool, "close", on_close)


@pytest.fixture
def make_processor(monkeypatch, workflow_config):
    """A processor sampling with `sampler_class`. Each table gets a fresh copy of the config
    `config_for(table_name)` returns, as `build_database_service_conn_config` does, and
    `orm_for(table_name)` as its ORM class and `sample_query_for(table_name)` as its custom
    sample query. Returns the processor and `sample(table_name)`, which runs it on that table
    and returns the sampled ids, or None when sampling failed."""

    def make(sampler_class, config_for, orm_for, sample_query_for=lambda _: None, *, max_shared_connections=None):
        adapter = MagicMock()
        adapter.build_sampler_kwargs.side_effect = lambda _config, metadata, entity, *_: {
            "service_connection_config": config_for(entity.name.root).model_copy(deep=True),
            "ometa_client": metadata,
            "entity": entity,
            "config": DatabaseSamplerConfig(sample_data_count=10, sample_query=sample_query_for(entity.name.root)),
        }
        monkeypatch.setattr("metadata.sampler.processor.adapter_for", lambda entity: adapter)
        monkeypatch.setattr("metadata.sampler.processor.import_sampler_class", lambda *args, **kwargs: sampler_class)
        monkeypatch.setattr(SQASampler, "build_table_orm", lambda self, entity, *_: orm_for(entity.name.root))
        metadata = MagicMock()
        metadata.get_profiler_config_settings.return_value = None
        processor = SamplerProcessor(
            config=workflow_config,
            metadata=metadata,
            profiler_config_class=ProfilerProcessorConfig,
            max_shared_connections=max_shared_connections,
        )

        def sample(table_name: str) -> list[int] | None:
            response = processor.run(
                ProfilerSourceAndEntity(
                    profiler_source=MagicMock(spec=ProfilerSourceInterface),
                    entity=Table(
                        id=uuid.uuid4(),
                        name=table_name,
                        fullyQualifiedName=FullyQualifiedEntityName(f"service.db.schema.{table_name}"),
                        columns=[Column(name="id", dataType=DataType.INT)],
                    ),
                )
            )
            return None if response is None else sorted(row[0] for row in response.sample_data.data.rows)

        return processor, sample

    return make


def test_sampler_processor_opens_one_connection_per_database_across_tables(two_table_db, pool_events, make_processor):
    """Every table used to get its own engine and a disposed pool, i.e. a new warehouse
    session per table."""
    path, orm_tables = two_table_db
    opened, closed = pool_events
    config = SQLiteConnection(scheme=SQLiteScheme.sqlite_pysqlite, databaseMode=f"{path}?check_same_thread=False")
    processor, sample = make_processor(SQASampler, lambda _: config, orm_tables.__getitem__)

    sampled = [sample(name) for name in TWO_TABLES]
    opened_while_sampling, closed_while_sampling = len(opened), len(closed)
    processor.close()

    assert sampled == [[1, 2], [1, 2]]
    assert (opened_while_sampling, closed_while_sampling) == (1, 0)
    assert closed == opened


def test_sampler_processor_evicts_the_least_recently_used_connection(
    monkeypatch, tmp_path, pool_events, make_processor
):
    """Each database keeps its own connection; past the cap, the least recently used one
    is closed, and a database whose connection was evicted gets a new one."""
    monkeypatch.setattr("metadata.sampler.processor.MAX_SHARED_CONNECTIONS", 2)
    orm = type(
        "sampled", (declarative_base(),), {"__tablename__": "sampled", "id": SqaColumn(Integer, primary_key=True)}
    )
    configs = {name: _seed_sqlite(tmp_path / f"{name}.db", [orm], [row_id]) for row_id, name in enumerate("abc", 1)}
    opened, closed = pool_events
    opened.clear()
    closed.clear()
    processor, sample = make_processor(SQASampler, configs.__getitem__, lambda _: orm)

    assert [sample(name) for name in "aba"] == [[1], [2], [1]]
    conn_a, conn_b = opened
    assert closed == []

    assert sample("c") == [3]
    conn_c = opened[2]
    assert closed == [conn_b]

    assert sample("b") == [2]
    conn_b_again = opened[3]
    assert closed == [conn_b, conn_a]

    processor.close()
    assert closed == [conn_b, conn_a, conn_c, conn_b_again]


def test_sampler_processor_gives_a_custom_sample_query_its_own_connection(two_table_db, pool_events, make_processor):
    """A custom sample query can change session state (USE CATALOG, USE DATABASE); on a
    shared connection that state would redirect the next table's sample."""
    path, orm_tables = two_table_db
    opened, closed = pool_events
    config = SQLiteConnection(scheme=SQLiteScheme.sqlite_pysqlite, databaseMode=f"{path}?check_same_thread=False")
    custom_query = {"first_table": "SELECT id FROM first_table WHERE id = 1"}
    processor, sample = make_processor(SQASampler, lambda _: config, orm_tables.__getitem__, custom_query.get)

    assert sample("first_table") == [1]
    assert closed == opened, "the custom query's connection is closed with its sampler, not kept for the next table"

    assert [sample("second_table"), sample("second_table")] == [[1, 2], [1, 2]]
    shared = opened[1:]
    assert len(shared) == 1 and shared[0] not in closed

    processor.close()
    assert closed == opened


def test_sampler_processor_replaces_the_shared_connection_after_a_failure(two_table_db, pool_events, make_processor):
    """A dropped session (never invalidated by the Databricks dialect) or a connection built
    with an expired token would otherwise fail every remaining table of that database."""
    path, orm_tables = two_table_db
    opened, closed = pool_events
    config = SQLiteConnection(scheme=SQLiteScheme.sqlite_pysqlite, databaseMode=f"{path}?check_same_thread=False")
    missing = type(
        "missing", (declarative_base(),), {"__tablename__": "missing", "id": SqaColumn(Integer, primary_key=True)}
    )
    processor, sample = make_processor(SQASampler, lambda _: config, {**orm_tables, "missing": missing}.__getitem__)

    assert sample("first_table") == [1, 2]
    first_connection = opened[0]

    assert sample("missing") is None
    assert closed == [first_connection]

    assert sample("second_table") == [1, 2]
    assert len(opened) == 2 and opened[1] not in closed

    processor.close()
    assert closed == opened


def test_databricks_sampler_sets_the_catalog_once_per_connection(monkeypatch, two_table_db, make_processor):
    """USE CATALOG ran on every session begin, i.e. one warehouse round trip per table."""
    path, orm_tables = two_table_db
    use_catalog_statements = []

    class RecordingCursor(sqlite3.Cursor):
        def execute(self, sql, *args):
            if sql.startswith("USE CATALOG"):
                use_catalog_statements.append(sql)
                return self
            return super().execute(sql, *args)

    class RecordingConnection(sqlite3.Connection):
        def cursor(self, factory=RecordingCursor):
            return super().cursor(factory)

    monkeypatch.setattr(
        "metadata.sampler.sqlalchemy.databricks.sampler.databricks_get_connection",
        lambda _config: create_engine(
            "sqlite://",
            creator=lambda: sqlite3.connect(path, factory=RecordingConnection, check_same_thread=False),
            poolclass=QueuePool,
        ),
    )
    config = DatabricksConnection(hostPort="host:443", httpPath="/sql/1", catalog="sales", authType={"token": "t"})
    processor, sample = make_processor(DatabricksSamplerInterface, lambda _: config, orm_tables.__getitem__)

    sampled = [sample(name) for name in TWO_TABLES]
    processor.close()

    assert sampled == [[1, 2], [1, 2]]
    assert use_catalog_statements == ["USE CATALOG sales"]


def test_two_processor_pools_remain_independent_after_a_failure(two_table_db, pool_events, make_processor):
    path, orm_tables = two_table_db
    opened, closed = pool_events
    config = SQLiteConnection(scheme=SQLiteScheme.sqlite_pysqlite, databaseMode=f"{path}?check_same_thread=False")
    missing = type(
        "missing", (declarative_base(),), {"__tablename__": "missing", "id": SqaColumn(Integer, primary_key=True)}
    )
    lookup = {**orm_tables, "missing": missing}.__getitem__
    first, sample_first = make_processor(SQASampler, lambda _: config, lookup, max_shared_connections=1)
    second, sample_second = make_processor(SQASampler, lambda _: config, lookup, max_shared_connections=1)
    try:
        assert sample_first("first_table") == [1, 2]
        assert sample_second("first_table") == [1, 2]
        first_connection, second_connection = opened
        with next(iter(second._connections.values())).connect() as checked_out:
            assert sample_first("missing") is None
            assert closed == [first_connection]
            assert checked_out.execute(text("SELECT 1")).scalar() == 1
            assert sample_second("second_table") == [1, 2]
            assert len(opened) == 3
            assert second_connection not in closed
        assert sample_first("second_table") == [1, 2]
        assert second_connection not in closed
    finally:
        first.close()
        second.close()
    assert sorted(map(id, opened)) == sorted(map(id, closed))


def test_eviction_in_one_processor_keeps_another_checked_out_pool_alive(tmp_path, pool_events, make_processor):
    orm = type(
        "sampled", (declarative_base(),), {"__tablename__": "sampled", "id": SqaColumn(Integer, primary_key=True)}
    )
    configs = {name: _seed_sqlite(tmp_path / f"{name}.db", [orm], [number]) for number, name in enumerate("ab", 1)}
    opened, closed = pool_events
    opened.clear()
    closed.clear()
    first, sample_first = make_processor(SQASampler, configs.__getitem__, lambda _: orm, max_shared_connections=1)
    second, sample_second = make_processor(SQASampler, configs.__getitem__, lambda _: orm, max_shared_connections=1)
    try:
        assert sample_first("a") == [1]
        assert sample_second("a") == [1]
        first_connection, second_connection = opened
        with next(iter(second._connections.values())).connect() as checked_out:
            assert sample_first("b") == [2]
            assert closed == [first_connection]
            assert checked_out.execute(text("SELECT id FROM sampled")).scalar() == 1
        assert sample_second("a") == [1]
        assert second_connection not in closed
    finally:
        first.close()
        second.close()
    assert sorted(map(id, opened)) == sorted(map(id, closed))
