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
Unit tests for the shared LifeCycleQueryMixin.

Covers alias parsing of the query model and population of the created/updated
life cycle aspects, including backward-compatibility for sources whose query only
returns a created timestamp.
"""

from collections import Counter
from collections.abc import Iterator
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime
from threading import Condition
from unittest.mock import MagicMock

import pytest
from sqlalchemy import create_engine, event
from sqlalchemy.pool import StaticPool

from metadata.generated.schema.entity.data.table import Table
from metadata.ingestion.api.status import Status
from metadata.ingestion.models.topology import TopologyContextManager
from metadata.ingestion.source.database.database_service import DatabaseServiceTopology
from metadata.ingestion.source.database.life_cycle_query_mixin import (
    LifeCycleQueryByTable,
    LifeCycleQueryMixin,
)
from metadata.utils.time_utils import datetime_to_timestamp

TABLE_NAME = "my_table"
TABLE_FQN = "service.db.schema.my_table"
CREATED_AT = datetime(2023, 1, 1, 10, 0, 0)
UPDATED_AT = datetime(2024, 6, 15, 12, 30, 0)
SCHEMA_QUERIES = {
    "A": "SELECT 'A' AS TABLE_NAME, '2023-01-01 10:00:00' AS CREATED_AT",
    "B": "SELECT 'B' AS TABLE_NAME, '2024-06-15 12:30:00' AS CREATED_AT",
}


@pytest.fixture
def query_source() -> Iterator[tuple[LifeCycleQueryMixin, Counter[str]]]:
    engine = create_engine("sqlite://", poolclass=StaticPool, connect_args={"check_same_thread": False})
    counts = Counter()

    def count_query(_connection, _cursor, statement, _parameters, _context, _executemany):
        counts[statement] += 1

    event.listen(engine, "before_cursor_execute", count_query)
    source = LifeCycleQueryMixin()
    source.engine = engine
    source.status = Status()
    source.context = TopologyContextManager(DatabaseServiceTopology())
    try:
        yield source, counts
    finally:
        engine.dispose()


def test_interleaved_schema_workers_query_each_schema_once(
    query_source: tuple[LifeCycleQueryMixin, Counter[str]],
) -> None:
    source, counts = query_source
    parent = source.context.main_thread
    condition = Condition()
    progress = {"turn": 0}

    def read_schema(schema: str, worker: int) -> None:
        source.context.copy_from(parent)
        source.context.get().upsert("database_schema", schema)
        try:
            for iteration in range(3):
                with condition:
                    assert condition.wait_for(
                        lambda expected=2 * iteration + worker: progress["turn"] == expected, timeout=5
                    )
                    rows = source.life_cycle_query_dict(query=SCHEMA_QUERIES[schema])
                    assert set(rows) == {schema}
                    assert rows[schema].created_at == (CREATED_AT if schema == "A" else UPDATED_AT)
                    progress["turn"] += 1
                    condition.notify_all()
        finally:
            source.context.pop()

    with ThreadPoolExecutor(max_workers=2) as pool:
        workers = [pool.submit(read_schema, schema, worker) for worker, schema in enumerate(SCHEMA_QUERIES)]
        for worker in workers:
            worker.result(timeout=15)

    assert counts == Counter({SCHEMA_QUERIES["A"]: 1, SCHEMA_QUERIES["B"]: 1})
    assert set(source.context.contexts) == {parent}


def test_cache_keeps_only_the_current_schema_per_context(
    query_source: tuple[LifeCycleQueryMixin, Counter[str]],
) -> None:
    source, counts = query_source

    for schema in ("A", "B", "A"):
        rows = source.life_cycle_query_dict(query=SCHEMA_QUERIES[schema])
        assert set(rows) == {schema}

    assert counts == Counter({SCHEMA_QUERIES["A"]: 2, SCHEMA_QUERIES["B"]: 1})


def test_worker_reuse_does_not_reuse_a_finished_context_cache(
    query_source: tuple[LifeCycleQueryMixin, Counter[str]],
) -> None:
    source, counts = query_source
    parent = source.context.main_thread

    def read_in_context() -> datetime | None:
        source.context.copy_from(parent)
        try:
            return source.life_cycle_query_dict(query=SCHEMA_QUERIES["A"])["A"].created_at
        finally:
            source.context.pop()

    with ThreadPoolExecutor(max_workers=1) as pool:
        first = pool.submit(read_in_context).result(timeout=10)
        second = pool.submit(read_in_context).result(timeout=10)

    assert first == second == CREATED_AT
    assert counts[SCHEMA_QUERIES["A"]] == 2
    assert set(source.context.contexts) == {parent}


def test_empty_schema_result_is_cached(query_source: tuple[LifeCycleQueryMixin, Counter[str]]) -> None:
    source, counts = query_source
    query = SCHEMA_QUERIES["A"] + " WHERE 1 = 0"

    assert source.life_cycle_query_dict(query=query) == {}
    assert source.life_cycle_query_dict(query=query) == {}
    assert counts[query] == 1


def _run_get_life_cycle_data(life_cycle_data):
    mixin = LifeCycleQueryMixin()
    mixin.life_cycle_query_dict = MagicMock(return_value={TABLE_NAME: life_cycle_data})
    return list(
        mixin.get_life_cycle_data(
            entity=Table,
            entity_name=TABLE_NAME,
            entity_fqn=TABLE_FQN,
            query="SELECT 1",
        )
    )


class TestLifeCycleQueryByTable:
    def test_parses_created_and_updated_aliases(self):
        model = LifeCycleQueryByTable.model_validate(
            {
                "TABLE_NAME": TABLE_NAME,
                "CREATED_AT": CREATED_AT,
                "UPDATED_AT": UPDATED_AT,
            }
        )

        assert model.table_name == TABLE_NAME
        assert model.created_at == CREATED_AT
        assert model.updated_at == UPDATED_AT

    def test_updated_at_is_optional(self):
        model = LifeCycleQueryByTable.model_validate({"TABLE_NAME": TABLE_NAME, "CREATED_AT": CREATED_AT})

        assert model.updated_at is None


class TestGetLifeCycleData:
    def test_populates_updated_when_present(self):
        life_cycle_data = LifeCycleQueryByTable(table_name=TABLE_NAME, created_at=CREATED_AT, updated_at=UPDATED_AT)

        results = _run_get_life_cycle_data(life_cycle_data)

        assert len(results) == 1
        life_cycle = results[0].right.life_cycle
        assert life_cycle.created.timestamp.root == datetime_to_timestamp(CREATED_AT, milliseconds=True)
        assert life_cycle.updated is not None
        assert life_cycle.updated.timestamp.root == datetime_to_timestamp(UPDATED_AT, milliseconds=True)

    def test_updated_absent_keeps_created_only(self):
        life_cycle_data = LifeCycleQueryByTable(table_name=TABLE_NAME, created_at=CREATED_AT)

        results = _run_get_life_cycle_data(life_cycle_data)

        assert len(results) == 1
        life_cycle = results[0].right.life_cycle
        assert life_cycle.created.timestamp.root == datetime_to_timestamp(CREATED_AT, milliseconds=True)
        assert life_cycle.updated is None

    def test_missing_created_is_not_replaced_by_placeholder(self):
        life_cycle_data = LifeCycleQueryByTable(table_name=TABLE_NAME, created_at=None, updated_at=UPDATED_AT)

        results = _run_get_life_cycle_data(life_cycle_data)

        assert len(results) == 1
        life_cycle = results[0].right.life_cycle
        assert life_cycle.created is None
        assert life_cycle.updated.timestamp.root == datetime_to_timestamp(UPDATED_AT, milliseconds=True)

    def test_row_without_timestamps_yields_nothing(self):
        life_cycle_data = LifeCycleQueryByTable(table_name=TABLE_NAME)

        results = _run_get_life_cycle_data(life_cycle_data)

        assert results == []
