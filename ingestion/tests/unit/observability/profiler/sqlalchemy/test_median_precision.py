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

"""Regression tests for percentile rank precision."""

import pytest
from sqlalchemy import column
from sqlalchemy.engine.default import DefaultDialect

import metadata.ingestion.source.database.postgres.metrics  # noqa: F401
from metadata.ingestion.source.database.postgres.types.money import PostgresMoney
from metadata.profiler.orm.functions.median import MedianFn
from metadata.profiler.orm.registry import Dialects
from metadata.profiler.source.database.mariadb.functions.median import MariaDBMedianFn
from metadata.profiler.source.database.single_store.functions.median import SingleStoreMedianFn


@pytest.mark.parametrize(
    ("dialect_name", "function"),
    [
        ("default", MedianFn),
        (Dialects.Cockroach, MedianFn),
        (Dialects.Athena, MedianFn),
        (Dialects.Presto, MedianFn),
        (Dialects.Trino, MedianFn),
        (Dialects.Vertica, MedianFn),
        (Dialects.MSSQL, MedianFn),
        (Dialects.Doris, MedianFn),
        (Dialects.Postgres, MedianFn),
        (Dialects.MariaDB, MariaDBMedianFn),
        (Dialects.SingleStore, SingleStoreMedianFn),
    ],
)
def test_percentile_preserves_requested_rank(dialect_name, function):
    dialect = DefaultDialect()
    dialect.name = dialect_name
    value = column("value", PostgresMoney() if dialect_name == Dialects.Postgres else None)
    sql = str(function(value, "samples", 0.999).compile(dialect=dialect))

    assert "0.999)" in sql


@pytest.mark.parametrize("percentile", [0.29, 0.299])
def test_pinot_truncates_only_fractional_percentile_ranks(percentile):
    dialect = DefaultDialect()
    dialect.name = Dialects.PinotDB
    sql = str(MedianFn(column("value"), "samples", percentile).compile(dialect=dialect))

    assert sql == "PERCENTILE(value, 29)"
