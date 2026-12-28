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

import pytest
from sqlalchemy import create_engine, literal, select
from sqlalchemy.dialects import mssql
from sqlalchemy.engine.default import DefaultDialect

from metadata.profiler.orm.functions.modulo import ModuloFn


def test_sqlite_modulo_precedence():
    with create_engine("sqlite://").connect() as connection:
        assert connection.scalar(select(4 * ModuloFn(5, 3))) == 8
        assert connection.scalar(select(12 / ModuloFn(5, 3))) == 6
        assert connection.scalar(select(ModuloFn(literal(2) + literal(3), 2))) == 1
        assert connection.scalar(select(ModuloFn(5, literal(2) * literal(2)))) == 1


@pytest.mark.parametrize(
    ("driver", "operator"),
    [(None, "%%"), ("pyodbc", "%"), ("pytds", "%%")],
)
def test_infix_modulo_grouping(driver, operator):
    dialect = DefaultDialect()
    if driver:
        dialect = mssql.dialect()
        dialect.driver = driver

    expression = 4 * ModuloFn(5, 3)
    compiled = expression.compile(dialect=dialect, compile_kwargs={"literal_binds": True})
    assert str(compiled) == f"4 * ((5) {operator} (3))"

    compound_value = ModuloFn(literal(2) + literal(3), 2)
    compiled_value = compound_value.compile(dialect=dialect, compile_kwargs={"literal_binds": True})
    assert str(compiled_value) == f"((2 + 3) {operator} (2))"

    compound_base = ModuloFn(5, literal(2) * literal(2))
    compiled_base = compound_base.compile(dialect=dialect, compile_kwargs={"literal_binds": True})
    assert str(compiled_base) == f"((5) {operator} (2 * 2))"
