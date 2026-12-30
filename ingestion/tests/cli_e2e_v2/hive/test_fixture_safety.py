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
"""Real Hive isolation and cleanup on setup failures.

HiveServer2 in the fixture image has no authorization layer, so there is no
read-only account to check here; the invocations' exact database filter is the
scope boundary, covered offline in meta/test_hive_cases.py.
"""

from contextlib import ExitStack

import pytest
from sqlalchemy import text

from . import source as source_module
from .baseline import NATIVE_TABLE
from .source import fresh_hive_source


def _rows(engine, statement):
    with engine.connect() as connection:
        return [tuple(row) for row in connection.execute(text(statement)).all()]


def _assert_removed(engine, schema):
    assert (schema,) not in _rows(engine, "SHOW DATABASES")


def test_sources_isolate_mutations_and_cleanup(hive_engine):
    with ExitStack() as cleanup:
        with fresh_hive_source(hive_engine) as first:
            first.set_value(NATIVE_TABLE, 1, "full_name", "changed")
            first.drop_table("transactions")
            second = cleanup.enter_context(fresh_hive_source(hive_engine))
            assert first.schema != second.schema
            with pytest.raises(KeyError):
                first.drop_table(f"{second.schema}.{NATIVE_TABLE}")
            with pytest.raises(ValueError, match="Expected one"):
                first.set_value(NATIVE_TABLE, 999, "full_name", "x")
            with pytest.raises(ValueError, match="no mutable column"):
                first.set_value(NATIVE_TABLE, 1, "person_id", 7)
            assert _rows(hive_engine, f"SELECT full_name FROM {second.schema}.{NATIVE_TABLE} WHERE person_id = 1") == [
                ("Peter Parker",)
            ]
            assert _rows(hive_engine, f"SELECT COUNT(*) FROM {second.schema}.transactions") == [(5,)]
            assert _rows(hive_engine, f"SELECT full_name FROM {first.schema}.{NATIVE_TABLE} WHERE person_id = 1") == [
                ("changed",)
            ]
            assert _rows(hive_engine, f"SELECT COUNT(*) FROM {first.schema}.{NATIVE_TABLE}") == [(6,)]
        _assert_removed(hive_engine, first.schema)
        assert _rows(hive_engine, f"SELECT COUNT(*) FROM {second.schema}.customers") == [(5,)]
    _assert_removed(hive_engine, second.schema)


def test_seed_failure_removes_owned_database(hive_engine, monkeypatch):
    allocated = []
    seed = source_module._seed_source

    def fail_after_seed(source):
        allocated.append(source.schema)
        seed(source)
        raise RuntimeError("injected seed failure")

    monkeypatch.setattr(source_module, "_seed_source", fail_after_seed)
    with pytest.raises(RuntimeError, match="injected seed failure"), fresh_hive_source(hive_engine):
        pytest.fail("Setup should not yield")
    assert len(allocated) == 1
    _assert_removed(hive_engine, allocated[0])
