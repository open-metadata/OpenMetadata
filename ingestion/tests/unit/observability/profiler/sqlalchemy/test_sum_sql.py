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

"""SUM must not truncate fractional values before adding them."""

from decimal import Decimal
from unittest.mock import patch
from uuid import UUID

import pytest
import sqlalchemy
from sqlalchemy import Column, Float, Integer, MetaData, Numeric, Table, bindparam, case, create_engine, select
from sqlalchemy.dialects import mssql, mysql
from sqlalchemy.engine.default import DefaultDialect
from sqlalchemy.types import NullType

from metadata.generated.schema.entity.data.table import Column as OMColumn
from metadata.generated.schema.entity.data.table import DataType
from metadata.generated.schema.entity.data.table import Table as OMTable
from metadata.profiler.interface.sqlalchemy.profiler_interface import SQAProfilerInterface
from metadata.profiler.metrics.static.sum import Sum
from metadata.profiler.orm.converter.base import ometa_to_sqa_orm
from metadata.profiler.orm.functions.sum import SumFn
from metadata.profiler.orm.registry import is_value_non_numeric


@pytest.fixture
def table():
    return Table(
        "sum_values",
        MetaData(),
        Column("price", Float),
        Column("amount", Numeric(10, 2)),
        Column("age", Integer),
    )


def _dialect(name):
    return type("NamedDialect", (DefaultDialect,), {"name": name})()


@pytest.mark.parametrize("column", ["price", "amount"])
def test_fractional_sum_is_not_cast_to_integer(table, column):
    col = table.c[column]
    sql = str(select(SumFn(col)).compile())
    assert f"SUM(sum_values.{column})" in sql
    assert "CAST" not in sql


@pytest.mark.parametrize(
    "dialect",
    [
        mysql.dialect(),
        mssql.dialect(),
        _dialect("redshift"),
        _dialect("trino"),
        _dialect("awsathena"),
        _dialect("presto"),
        _dialect("impala"),
        _dialect("db2"),
        _dialect("ibm_db_sa"),
        _dialect("informix"),
        _dialect("clickhouse"),
    ],
)
def test_fractional_sum_is_not_cast_on_dialects(table, dialect):
    col = table.c.price
    sql = str(select(SumFn(col)).compile(dialect=dialect))
    assert "CAST" not in sql.upper()


def test_trino_fractional_sum_keeps_coalesce(table):
    col = table.c.price
    sql = str(select(SumFn(col)).compile(dialect=_dialect("trino")))
    assert "COALESCE(SUM(sum_values.price),0)" in sql


def test_integer_sum_keeps_widening_cast(table):
    col = table.c.age
    sql = str(select(SumFn(col)).compile())
    assert "CAST(sum_values.age AS BIGINT)" in sql


def test_count_expression_keeps_widening_cast(table):
    sql = str(select(SumFn(case((table.c.age.is_(None), 1), else_=0))).compile())
    assert "AS BIGINT" in sql


def test_fractional_sum_executes_without_truncation(table):
    engine = create_engine("sqlite:///:memory:")
    table.create(engine)
    with engine.begin() as connection:
        connection.execute(
            table.insert(),
            [
                {"price": 1.9, "amount": Decimal("1.90"), "age": 1},
                {"price": 1.9, "amount": Decimal("1.90"), "age": 2},
                {"price": -0.5, "amount": Decimal("-0.50"), "age": 3},
            ],
        )
        price_result = connection.execute(select(SumFn(table.c.price))).scalar_one()
        amount_result = connection.execute(select(SumFn(table.c.amount))).scalar_one()
    engine.dispose()
    assert price_result == pytest.approx(3.3)
    assert float(amount_result) == pytest.approx(3.3)


@patch("metadata.profiler.orm.converter.base.get_orm_schema", return_value="schema")
@patch("metadata.profiler.orm.converter.base.get_orm_database", return_value="database")
@pytest.mark.parametrize(
    "data_type", [DataType.DOUBLE, DataType.DECIMAL, DataType.FLOAT, DataType.NUMBER, DataType.NUMERIC]
)
def test_sum_metric_routes_column_type_through_om_mapping(mock_schema, mock_database, data_type):
    """The production path: OM column -> ORM type -> Sum.fn() must not truncate."""
    om_table = OMTable(
        id=UUID("1f8c1222-09a0-11ed-871b-ca4e864bb16a"),
        # Unique per case: ometa_to_sqa_orm names the declarative class after the
        # table, and a repeated name triggers SQLAlchemy's duplicate-class warning.
        name=f"sum_metric_table_{data_type.value.lower()}",
        columns=[OMColumn(name="price", dataType=data_type, dataTypeDisplay=data_type.value.lower())],
    )
    orm_table = ometa_to_sqa_orm(om_table, None, sqlalchemy.MetaData())
    col = orm_table.__table__.columns["price"]

    expr = Sum(col).fn()
    # Untyped so result conversion stays as the driver returns it (no Decimal scale rounding).
    assert isinstance(expr.type, NullType)
    sql = str(select(expr).compile())
    assert "SUM(price)" in sql
    assert "CAST" not in sql


def test_decimal_nan_is_treated_as_missing():
    assert SQAProfilerInterface._validate_nulls({"sum": Decimal("NaN")}) == {"sum": None}
    assert SQAProfilerInterface._validate_nulls({"sum": Decimal("sNaN")}) == {"sum": None}
    assert SQAProfilerInterface._validate_nulls({"sum": Decimal("Infinity")}) == {"sum": None}
    assert SQAProfilerInterface._validate_nulls({"sum": Decimal("-Infinity")}) == {"sum": None}
    assert SQAProfilerInterface._validate_nulls({"sum": Decimal("1.5")}) == {"sum": Decimal("1.5")}
    assert is_value_non_numeric(Decimal("NaN"))
    assert is_value_non_numeric(Decimal("Infinity"))


def test_db2_fractional_bind_param_is_not_cast_to_int():
    # DB2 uses qmark bind params; a fake compiler renders the clause as "?"
    # so the handler's placeholder handling is exercised directly.
    class _QmarkCompiler:
        def process(self, clauses, **kw):
            return "?"

    fractional = SumFn(bindparam("value", type_=Float()))
    handler = fractional._compiler_dispatcher.specs["db2"]
    assert handler(fractional, _QmarkCompiler()) == "SUM(?)"
    integer = SumFn(bindparam("value", type_=Integer()))
    assert handler(integer, _QmarkCompiler()) == "SUM(CAST(CAST(? AS INT) AS BIGINT))"


@pytest.mark.parametrize(
    "dialect,cast",
    [
        (_dialect("postgresql"), "CAST(sum_values.price AS NUMERIC)"),
        (_dialect("oracle"), "CAST(sum_values.price AS NUMBER)"),
    ],
)
def test_exact_numeric_cast_kept_on_postgres_and_oracle(table, dialect, cast):
    sql = str(select(SumFn(table.c.price)).compile(dialect=dialect))
    assert cast in sql


def test_tiny_fractional_sum_is_not_rounded_by_result_conversion(table):
    engine = create_engine("sqlite:///:memory:")
    table.create(engine)
    with engine.begin() as connection:
        connection.execute(table.insert(), [{"price": 3.2e-12, "amount": Decimal("0"), "age": 1}])
        result = connection.execute(select(SumFn(table.c.price))).scalar_one()
    engine.dispose()
    assert result == pytest.approx(3.2e-12)
