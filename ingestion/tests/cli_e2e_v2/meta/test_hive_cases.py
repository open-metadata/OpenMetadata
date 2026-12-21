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
"""Offline Hive ownership gates, rendered DDL and the anchored seed dates."""

from datetime import date
from decimal import Decimal

import pytest
from sqlalchemy import create_engine
from sqlalchemy.engine import URL

from metadata.generated.schema.metadataIngestion.workflow import OpenMetadataWorkflowConfig

from ..features.database.pipelines import LineagePipeline, MetadataPipeline
from ..hive.baseline import (
    NATIVE_COLUMN_NAMES,
    NATIVE_TABLE,
    PARTITION_INTERVAL_YEARS,
    PARTITION_YEARS_INSIDE,
    PARTITION_YEARS_OUTSIDE,
    build_hive_baseline,
    create_table_statement,
    hive_literal,
    insert_statement,
    native_rows,
)
from ..hive.connector import hive_invocation
from ..hive.source import HiveSource
from ..server import ServerConfig

_SCHEMA = "e2ehiveowned"
_SERVER = ServerConfig("http://127.0.0.1:1/api", "synthetic-token", "env")


@pytest.fixture
def owned_source(monkeypatch):
    engine = create_engine(URL.create("hive", username="hive", host="127.0.0.1", port=10000, database="default"))
    monkeypatch.setenv("E2E_HIVE_HOST_PORT", "127.0.0.1:10000")
    monkeypatch.setenv("OM_SERVER_URL", "http://127.0.0.1:1/api")
    monkeypatch.setenv("OM_JWT_TOKEN", "synthetic-token")
    yield HiveSource(schema=_SCHEMA, baseline=build_hive_baseline(_SCHEMA), engine=engine)
    engine.dispose()


def _invocation(source, options=None, filters=None, sources=None):
    return hive_invocation(
        service_name="fixture_service",
        sources=(source,) if sources is None else sources,
        options=MetadataPipeline() if options is None else options,
        filters={} if filters is None else filters,
        server=_SERVER,
    )


@pytest.mark.parametrize(
    "options",
    [MetadataPipeline(), LineagePipeline(processQueryLineage=False, processStoredProcedureLineage=False)],
)
def test_every_invocation_scopes_to_exact_owned_database(owned_source, options):
    invocation = _invocation(owned_source, options)
    config = invocation.config["source"]
    assert config["type"].startswith("hive")
    assert config["sourceConfig"]["config"]["schemaFilterPattern"]["includes"] == [f"^{_SCHEMA}$"]
    connection = config["serviceConnection"]["config"]
    assert connection["hostPort"] == "${E2E_HIVE_HOST_PORT}"
    OpenMetadataWorkflowConfig.model_validate(
        {**invocation.config, "source": {**config, "serviceConnection": {"config": {**connection, "hostPort": "h:1"}}}}
    )


@pytest.mark.parametrize(
    "filters",
    [
        {"schemaFilterPattern": {"includes": ["default"]}},
        {"schemaFilterPattern": {"includes": [".*"]}},
        {"schemaFilterPattern": {"includes": []}},
        {"schemaFilterPattern": {"excludes": ["default"]}},
        {"databaseFilterPattern": {"includes": [".*"]}},
    ],
)
def test_invocation_rejects_unowned_scopes(owned_source, filters):
    with pytest.raises(ValueError):
        _invocation(owned_source, filters=filters)


def test_invocation_rejects_closed_and_mismatched_sources(owned_source, monkeypatch):
    with pytest.raises(ValueError, match="nonempty tuple"):
        _invocation(owned_source, sources=())
    with monkeypatch.context() as mismatch:
        mismatch.setenv("E2E_HIVE_HOST_PORT", "127.0.0.1:1")
        with pytest.raises(ValueError, match="fixture instance"):
            _invocation(owned_source)
    owned_source._closed = True
    with pytest.raises(ValueError, match="already been closed"):
        _invocation(owned_source)


def test_native_rows_seed_every_declared_column():
    baseline = build_hive_baseline(_SCHEMA)
    declared = [column.name for column in baseline.metadata.tables[f"{_SCHEMA}.{NATIVE_TABLE}"].columns]
    assert tuple(declared) == NATIVE_COLUMN_NAMES
    assert all(set(row) == set(declared) for row in native_rows(date.today()))


@pytest.mark.parametrize("reference", [date(2026, 12, 4), date(2028, 2, 29)])
def test_partition_window_splits_the_seeded_rows(reference):
    """Half the birthdates fall inside the profiler's YEAR window, whatever the run date."""
    window_start = date(reference.year - PARTITION_INTERVAL_YEARS, reference.month, min(reference.day, 28))
    births = [row["birthdate"] for row in native_rows(reference)]
    assert sum(birth > window_start for birth in births) == len(PARTITION_YEARS_INSIDE)
    assert sum(birth < window_start for birth in births) == len(PARTITION_YEARS_OUTSIDE)


def test_rendered_ddl_carries_comments_and_hive_types():
    baseline = build_hive_baseline(_SCHEMA)
    customers = create_table_statement(baseline.metadata.tables[f"{_SCHEMA}.customers"])
    assert customers.startswith(f"CREATE TABLE {_SCHEMA}.`customers` (")
    assert "`id` INT COMMENT 'Primary key identifying the customer.'" in customers
    assert "`bio` STRING" in customers
    assert "`first_name` VARCHAR(50)" in customers
    assert "PRIMARY KEY" not in customers
    transactions = create_table_statement(baseline.metadata.tables[f"{_SCHEMA}.transactions"])
    assert "`id` BIGINT" in transactions
    assert "`amount` DECIMAL(10,2)" in transactions
    assert "`txn_at` TIMESTAMP" in transactions
    assert "`currency` CHAR(3)" in transactions


def test_seed_literals_escape_text_and_type_temporal_values():
    assert hive_literal("it's") == "'it\\'s'"
    assert hive_literal(None) == "NULL"
    assert hive_literal(True) == "TRUE"
    assert hive_literal(Decimal("1.50")) == "1.50"
    assert hive_literal(date(2026, 1, 2)) == "DATE '2026-01-02'"
    table = build_hive_baseline(_SCHEMA).metadata.tables[f"{_SCHEMA}.{NATIVE_TABLE}"]
    statement = insert_statement(table, native_rows(date(2026, 12, 4)))
    assert statement.count("(") == len(native_rows(date(2026, 12, 4))) + 1
    with pytest.raises(ValueError, match="No Hive literal"):
        hive_literal(object())
