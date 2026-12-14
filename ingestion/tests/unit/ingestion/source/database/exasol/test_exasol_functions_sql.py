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
"""SQL the profiler's SUM compiles to for Exasol, where a BIGINT cast would round decimals."""

import pytest
from sqlalchemy import Column, MetaData, Numeric, String, Table, select
from sqlalchemy.dialects import registry

from metadata.profiler.orm.functions.length import LenFn
from metadata.profiler.orm.functions.sum import SumFn
from metadata.profiler.orm.registry import Dialects


@pytest.fixture
def exasol_dialect():
    pytest.importorskip("sqlalchemy_exasol")
    dialect = registry.load("exa.websocket")()
    assert dialect.name == Dialects.Exasol
    return dialect


@pytest.fixture
def table():
    return Table("t", MetaData(), Column("amount", Numeric(10, 2)), Column("name", String(50)))


@pytest.mark.parametrize(
    "expression",
    [
        pytest.param(lambda t: t.c.amount, id="decimal"),
        pytest.param(lambda t: LenFn(t.c.name), id="string-length"),
    ],
)
def test_sum_is_not_cast_to_bigint(exasol_dialect, table, expression):
    sql = " ".join(str(select(SumFn(expression(table))).compile(dialect=exasol_dialect)).split())

    assert sql.startswith("SELECT SUM(")
    assert "CAST" not in sql
