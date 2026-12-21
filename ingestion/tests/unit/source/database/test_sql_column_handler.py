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
Unit tests for the shared SQL column handler.
"""

from contextlib import contextmanager
from types import SimpleNamespace

import pytest
from sqlalchemy import create_engine

from metadata.ingestion.source.database.sql_column_handler import SqlColumnHandlerMixin


class _Source(SqlColumnHandlerMixin):
    """Bare host for the mixin: the sampler only needs `self.engine`."""


def _sampling_source(engine_url: str, rows: list | None = None):
    """
    Source whose engine records every statement instead of sending it.

    Only the connection is stubbed, so the statements are the ones the real
    sampler builds and compiles through the real dialect. With `rows=None`
    each attempt fails, which is what makes the sampler fall through to its
    text() fallback and lets us capture both statements.
    """
    engine = create_engine(engine_url)
    recorded: list[str] = []

    class _RecordingConnection:
        def execute(self, statement, params=None):
            recorded.append(str(statement.compile(dialect=engine.dialect)))
            if rows is None:
                raise RuntimeError("statement recorded, not sent")
            return _Result()

    class _Result:
        @staticmethod
        def fetchall():
            return rows

    @contextmanager
    def _connect():
        yield _RecordingConnection()

    engine.connect = _connect
    source = _Source()
    source.engine = engine
    return source, recorded


CLICKHOUSE_URL = "clickhouse+http://user:pass@localhost:8123/default"
MYSQL_URL = "mysql+pymysql://user:pass@localhost:3306/default"


@pytest.mark.parametrize("engine_url", [CLICKHOUSE_URL, MYSQL_URL])
def test_sampling_does_not_prefix_the_openmetadata_database(engine_url):
    """
    Connectors with no database layer of their own report the synthetic OM
    database ("default"), which is not a name the source can be queried with.
    Prefixing it produced `FROM "default.bi".events` and `FROM "default".bi.events`,
    both of which the source rejects. The engine is already bound to the database
    being ingested, so the table is addressed as schema.table.
    """
    source, recorded = _sampling_source(engine_url)

    source._sample_json_column_data(
        schema_name="bi",
        table_name="events",
        column_names=["payload"],
        sample_size=10,
    )

    assert len(recorded) == 2, "expected the select attempt and the text() fallback"
    for statement in recorded:
        assert "default" not in statement, f"OM database leaked into the statement: {statement}"
        assert "bi.events" in statement.replace("`", "").replace('"', "")


def test_sampling_returns_rows_keyed_by_column():
    source, recorded = _sampling_source(CLICKHOUSE_URL, rows=[("{}",), (None,), ('{"a": 1}',)])

    sampled = source._sample_json_column_data(
        schema_name="bi",
        table_name="events",
        column_names=["payload"],
        sample_size=10,
    )

    assert len(recorded) == 1, "the first attempt succeeded, so no fallback should run"
    assert sampled == {"payload": ["{}", '{"a": 1}']}


NO_KEYS = SimpleNamespace(
    get_unique_constraints=lambda table_name, schema_name: [],
    get_foreign_keys=lambda table_name, schema_name: [],
    get_pk_constraint=lambda table_name, schema_name: {"constrained_columns": []},
)


class _ColumnSource(SqlColumnHandlerMixin):
    """Host that reflects one column whose type is a raw source type string."""

    def __init__(self, raw_type: str):
        self.raw_type = raw_type

    def _get_columns_internal(self, schema_name, table_name, db_name, inspector, table_type=None):
        return [{"name": "value", "type": self.raw_type, "nullable": True}]

    def get_column_tag_labels(self, table_name, column):
        return None


@pytest.mark.parametrize(
    "raw_type, precision, scale",
    [
        pytest.param("NUMERIC(19)", 19, 0, id="numeric"),
        pytest.param("DECIMAL(10)", 10, 0, id="decimal"),
        pytest.param("NUMBER(10)", 10, 0, id="number"),
        pytest.param("FLOAT(24)", 24, None, id="float-has-no-scale"),
        pytest.param("DOUBLE(10)", 10, None, id="double-has-no-scale"),
    ],
)
def test_precision_only_types_are_ingested_with_scale_only_for_exact_numerics(raw_type, precision, scale):
    """
    A type declared with a precision but no scale used to raise IndexError on
    precision[1], and the column was dropped. Exact numerics default to scale 0
    (NUMERIC(p) means NUMERIC(p, 0)); floating-point types have no scale.
    """
    columns, _, _ = _ColumnSource(raw_type).get_columns_and_constraints("schema", "t", "db", NO_KEYS)

    (column,) = columns
    assert (column.precision, column.scale) == (precision, scale)
    assert column.dataTypeDisplay == raw_type
