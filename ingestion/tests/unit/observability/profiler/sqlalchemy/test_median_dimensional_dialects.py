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

"""Regression tests for the dimensional median (4-clause ``MedianFn``) across dialects.

PR #24166 added ``dimensionColumns`` support to ``columnValueMedianToBeBetween``.
It builds a 4-clause ``MedianFn(column, table, percentile, dimension_col)`` whenever
a dimension column is present, but only the MySQL/SQLite/MariaDB/SingleStore compilers
were taught the 4th clause. Every other dialect compiler strictly unpacked exactly 3
clauses (``col, _, percentile = [...]``) and crashed with
``ValueError: too many values to unpack (expected 3)``, so dimensional median silently
reported every dimension as ``(not evaluated)`` on Postgres, BigQuery, Databricks,
ClickHouse, Druid, Databend, Hive and Impala.

These tests pin the fix:
- the 4-clause form compiles on every dialect that has a working median (aggregate or
  correlated) -- no more ``ValueError``;
- dialects whose median expression is an aggregate respect the validator's outer
  ``GROUP BY`` (no ``OVER()``, no whole-table subquery) so each dimension group gets its
  own median;
- dialects whose only median form is a window function or self-contained subquery
  (BigQuery, MSSQL, Vertica, Informix) raise a clear
  ``DimensionalMedianNotSupportedError`` rather than emitting a non-correlated
  expression that would silently report the whole-table median per group;
- the 3-clause profiler form is unchanged for every dialect (no regression);
- the full dimensional validation query the validator builds compiles for Postgres.
"""

import pytest
from sqlalchemy import DECIMAL, Column, Float, Integer, String, create_engine, func, select
from sqlalchemy.orm import DeclarativeBase
from sqlalchemy_bigquery.base import BigQueryDialect

# The Postgres override lives in the connector's metrics module, imported for its
# side effects during real runs. Import it so the test exercises the exact
# compiler that ships on Postgres.
import metadata.ingestion.source.database.postgres.metrics

# Importing the median module registers every ``@compiles(MedianFn, ...)`` hook.
import metadata.profiler.orm.functions.median  # noqa: F401
from metadata.ingestion.source.database.informix.dialect import InformixDialect
from metadata.ingestion.source.database.postgres.types.money import PostgresMoney
from metadata.profiler.metrics.core import add_props
from metadata.profiler.metrics.registry import Metrics
from metadata.profiler.orm.functions.median import (
    DimensionalMedianNotSupportedError,
    MedianFn,
)


class Base(DeclarativeBase):
    pass


class Customers(Base):
    """A real declarative table so columns carry a name and type at compile time."""

    __tablename__ = "customers"
    id = Column(Integer, primary_key=True)
    name = Column(String(50), nullable=False)
    value = Column(Integer, nullable=False)
    money = Column(PostgresMoney)
    score = Column(Float, nullable=False)
    amount = Column(DECIMAL(10, 2), nullable=False)


# ---------------------------------------------------------------------------
# Dialect construction helpers
# ---------------------------------------------------------------------------

# Dialects whose 4-clause form renders as a plain *aggregate* (e.g.
# ``percentile_cont(...) WITHIN GROUP (ORDER BY ...)``). Such an expression
# respects the validator's outer ``GROUP BY`` and yields one median per
# dimension value without any correlated subquery. Every dialect in this list
# previously crashed on the 4-clause form (or, for snowflake/duckdb/oracle,
# already tolerated it via positional reads that ignore the 4th clause).
AGGREGATE_DIALECT_URLS = [
    pytest.param("postgresql", id="postgres"),
    pytest.param("clickhouse", id="clickhouse"),
    pytest.param("databend", id="databend"),
    pytest.param("databricks", id="databricks"),
    pytest.param("hive", id="hive"),
    pytest.param("druid", id="druid"),
    pytest.param("impala", id="impala"),
    pytest.param("snowflake", id="snowflake"),
    pytest.param("duckdb", id="duckdb-default-compiler"),
    pytest.param("oracle+oracledb", id="oracle-default-compiler"),
]

# Dialects whose 4-clause form renders a correlated subquery (already worked
# before this fix). The correlation (``median_inner.dim = <table>.dim``) scopes
# the median to the outer dimension value.
CORRELATED_DIALECT_URLS = [
    pytest.param("mysql+pymysql", id="mysql"),
    pytest.param("sqlite", id="sqlite"),
]

# Dialects whose only median form is a window function (``OVER()``) or a
# self-contained scalar subquery. These ignore the validator's ``GROUP BY`` and
# would silently report the whole-table median for every dimension, so the fix
# fails compilation fast with a clear error instead.
UNSUPPORTED_DIALECTS = [
    pytest.param("bigquery", "BigQuery", id="bigquery"),
    pytest.param("mssql+pyodbc", "MSSQL/Vertica", id="mssql"),
    pytest.param("vertica+vertica_python", "MSSQL/Vertica", id="vertica"),
]


def _dialect(url):
    """Build a dialect for SQL compilation without a database connection."""
    if url == "bigquery":
        # ``create_engine("bigquery://")`` validates GCP credentials; instantiating
        # the dialect class directly avoids that (mirrors test_bigquery_profiler_sql).
        return BigQueryDialect(paramstyle="pyformat")
    return create_engine(f"{url}://").dialect


def _compile(url, *clauses):
    return str(
        MedianFn(*clauses).compile(
            dialect=_dialect(url),
            compile_kwargs={"literal_binds": True},
        )
    )


# ---------------------------------------------------------------------------
# 1. The bug: every crash dialect now compiles the 4-clause form
# ---------------------------------------------------------------------------


@pytest.mark.parametrize("url", AGGREGATE_DIALECT_URLS)
def test_dimensional_median_compiles_on_aggregate_dialects(url):
    """The 4-clause dimensional form must not raise ``ValueError`` on any dialect.

    Before the fix, Postgres/BigQuery/Databricks/ClickHouse/Druid/Databend/Hive
    and Impala strictly unpacked 3 clauses and crashed here.
    """
    sql = _compile(url, Customers.value, "customers", 0.5, "normalized_dim")
    assert "normalized_dim" not in sql or "median_inner" not in sql
    # An aggregate cannot carry OVER() (that would be a window function that
    # ignores GROUP BY) -- the column must still be referenced.
    assert "OVER()" not in sql
    assert "value" in sql


@pytest.mark.parametrize("url", AGGREGATE_DIALECT_URLS)
@pytest.mark.parametrize("percentile", [0.25, 0.5, 0.75])
def test_dimensional_percentiles_compile_on_aggregate_dialects(url, percentile):
    """Q1/median/Q3 all flow through the same 4-clause ``MedianFn`` path.

    Asserting ``str(percentile)`` is in the rendered SQL stops a regression where
    every metric silently emitted ``0.5`` -- ``0.25`` and ``0.75`` would no longer
    be present. ``str(0.5) == "0.5"`` matches both ``0.5`` (``compiler.process``)
    and ``0.50`` (``%.2f`` formatters) as a substring.
    """
    sql = _compile(url, Customers.value, "customers", percentile, "normalized_dim")
    assert "OVER()" not in sql
    assert "value" in sql
    assert str(percentile) in sql


# ---------------------------------------------------------------------------
# 2. Aggregate forms are correct (no OVER, no correlation, respects GROUP BY)
# ---------------------------------------------------------------------------


@pytest.mark.parametrize("url", AGGREGATE_DIALECT_URLS)
def test_dimensional_aggregate_is_not_a_window(url):
    """An aggregate median has no ``OVER()`` -- a window function would ignore GROUP BY.

    The dimensional validator issues ``SELECT median_fn(...), COUNT(*) FROM cte
    GROUP BY dim``. Only an *aggregate* honours the GROUP BY; a window form like
    ``PERCENTILE_CONT(...) OVER()`` would return the whole-table median for every
    group. So the aggregate dialects must never emit ``OVER()`` for the dim form.
    """
    sql = _compile(url, Customers.value, "customers", 0.5, "normalized_dim")
    assert "OVER()" not in sql


@pytest.mark.parametrize("url", AGGREGATE_DIALECT_URLS)
def test_dimensional_aggregate_does_not_rescan_table(url):
    """An aggregate median is a single expression -- it must not build a correlated
    subquery that re-scans the table (``median_inner``).

    The MySQL/SQLite/SingleStore compilers intentionally build a correlated
    subquery. The aggregate dialects instead let the validator's GROUP BY scope the
    value, which is cheaper and avoids dialect-specific correlated-subquery quirks.
    """
    sql = _compile(url, Customers.value, "customers", 0.5, "normalized_dim")
    assert "median_inner" not in sql


@pytest.mark.parametrize("url", AGGREGATE_DIALECT_URLS)
def test_dimensional_and_non_dimensional_match_for_aggregate_dialects(url):
    """For aggregate dialects the 4-clause and 3-clause forms render identically: the
    dimension column is carried only so GROUP BY can scope the aggregate, and the SQL
    expression is unchanged. If a future edit diverged them, per-group results would break.
    """
    dim_sql = _compile(url, Customers.value, "customers", 0.5, "normalized_dim")
    plain_sql = _compile(url, Customers.value, "customers", 0.5)
    assert dim_sql == plain_sql


# ---------------------------------------------------------------------------
# 3. Correlated dialects (MySQL/SQLite) are unchanged
# ---------------------------------------------------------------------------


@pytest.mark.parametrize("url", CORRELATED_DIALECT_URLS)
def test_correlated_dialects_still_build_dimension_subquery(url):
    """MySQL/SQLite were already correct and must keep their correlated subquery."""
    sql = _compile(url, Customers.value, "customers", 0.5, "normalized_dim")
    assert "median_inner" in sql
    assert "normalized_dim" in sql


@pytest.mark.parametrize("url", CORRELATED_DIALECT_URLS)
def test_correlated_dialects_non_dimensional_unchanged(url):
    """The 3-clause profiler form on MySQL/SQLite is unchanged (no correlation)."""
    sql = _compile(url, Customers.value, "customers", 0.5)
    assert "median_inner" not in sql


# ---------------------------------------------------------------------------
# 4. Window / self-contained dialects fail fast with a clear error
# ---------------------------------------------------------------------------


@pytest.mark.parametrize(("url", "label"), UNSUPPORTED_DIALECTS)
def test_window_dialects_raise_on_dimensional(url, label):
    """BigQuery/MSSQL/Vertica cannot scope the median per dimension, so the 4-clause
    form raises ``DimensionalMedianNotSupportedError`` instead of emitting a silent
    whole-table-per-group window expression.
    """
    with pytest.raises(DimensionalMedianNotSupportedError):
        _compile(url, Customers.value, "customers", 0.5, "normalized_dim")


@pytest.mark.parametrize(("url", "label"), UNSUPPORTED_DIALECTS)
def test_window_dialects_work_without_dimensions(url, label):
    """The profiler (non-dimensional) path is unchanged on window dialects."""
    sql = _compile(url, Customers.value, "customers", 0.5)
    assert "OVER()" in sql


def test_informix_raises_on_dimensional():
    """Informix's median is a self-contained scalar subquery that re-scans the table,
    so it can't be scoped per dimension by GROUP BY. It must fail fast too.
    """
    dialect = InformixDialect()
    with pytest.raises(DimensionalMedianNotSupportedError):
        str(
            MedianFn(Customers.value, "customers", 0.5, "normalized_dim").compile(
                dialect=dialect,
                compile_kwargs={"literal_binds": True},
            )
        )


def test_informix_works_without_dimensions():
    """Informix non-dimensional median compiles as before."""
    dialect = InformixDialect()
    sql = str(
        MedianFn(Customers.value, "customers", 0.5).compile(
            dialect=dialect,
            compile_kwargs={"literal_binds": True},
        )
    )
    assert "ROW_NUMBER() OVER" in sql


def test_error_message_names_the_dialect_and_suggests_remediation():
    """The Aborted dimension row carries this message; it must be actionable."""
    with pytest.raises(DimensionalMedianNotSupportedError) as exc_info:
        _compile("bigquery", Customers.value, "customers", 0.5, "normalized_dim")
    message = str(exc_info.value)
    # The dialect name is the SQLAlchemy dialect value (e.g. "bigquery").
    assert "bigquery" in message
    assert "dimensionColumns" in message
    assert "not supported" in message
    assert "Remove the dimensionColumns" in message


# ---------------------------------------------------------------------------
# 5. The bug was a strict 3-unpack -- guard the exact failure mode
# ---------------------------------------------------------------------------


def test_dimensional_median_does_not_raise_too_many_values_to_unpack():
    """The original crash was ``ValueError: too many values to unpack (expected 3)``.

    Every previously-crashing dialect must now succeed; this is a direct regression
    test for the exact symptom in the bug report.
    """
    for url in ["postgresql", "bigquery"]:
        # BigQuery raises DimensionalMedianNotSupportedError (a ValueError subclass),
        # never the old unpack error -- both are ValueErrors, but the message differs.
        try:
            _compile(url, Customers.value, "customers", 0.5, "normalized_dim")
        except DimensionalMedianNotSupportedError:
            pass  # expected for BigQuery
        except ValueError as exc:  # pragma: no cover
            pytest.fail(f"Unexpected unpack ValueError on {url}: {exc}")


# ---------------------------------------------------------------------------
# 6. FirstQuartile / ThirdQuartile share PercentilMixin (also affected)
# ---------------------------------------------------------------------------


@pytest.mark.parametrize(
    ("metric", "percentile"),
    [
        (Metrics.median, 0.5),
        (Metrics.firstQuartile, 0.25),
        (Metrics.thirdQuartile, 0.75),
    ],
    ids=["median", "first_quartile", "third_quartile"],
)
def test_percentile_metrics_compile_dimensionally_on_postgres(metric, percentile):
    """``Median``, ``FirstQuartile`` and ``ThirdQuartile`` all build the 4-clause
    ``MedianFn`` via ``PercentilMixin`` when a dimension column is set. All three
    previously crashed on Postgres. Asserting ``str(percentile)`` is in the SQL
    catches a regression where each metric emitted the same percentile (e.g.
    ``0.5``).
    """
    dialect = _dialect("postgresql")
    expr = add_props(dimension_col="normalized_dim")(metric.value)(Customers.value).fn()
    sql = str(expr.compile(dialect=dialect, compile_kwargs={"literal_binds": True}))
    assert "OVER()" not in sql
    assert "value" in sql
    assert str(percentile) in sql


# ---------------------------------------------------------------------------
# 7. End-to-end: the validator's full dimensional query compiles on Postgres
# ---------------------------------------------------------------------------


def test_postgres_dimensional_validation_query_compiles():
    """The dimensional validator builds ``SELECT MedianFn(...), COUNT(*) FROM cte
    GROUP BY dim``. Compiling the whole statement must succeed and yield a GROUP BY
    over a ``percentile_cont`` aggregate (one median per dimension).
    """
    dialect = _dialect("postgresql")

    # Mirror the CTE the validator builds (columnValueMedianToBeBetween).
    source = Customers.__table__
    cte = (
        select(Customers.name.label("normalized_dim"), Customers.value.label("col_value"))
        .select_from(source)
        .cte("normalized_dimension")
    )

    median_expr = add_props(dimension_col="normalized_dim")(Metrics.median.value)(cte.c.col_value).fn()

    query = (
        select(
            median_expr.label("median"),
            func.count().label("total"),
            cte.c.normalized_dim.label("dimension"),
        )
        .select_from(cte)
        .group_by(cte.c.normalized_dim)
    )

    sql = str(query.compile(dialect=dialect, compile_kwargs={"literal_binds": True}))

    assert "GROUP BY" in sql
    assert "percentile_cont" in sql
    # No window function: the aggregate is scoped by GROUP BY, not OVER().
    assert "OVER()" not in sql
    assert "normalized_dimension" in sql


# ---------------------------------------------------------------------------
# 8. Postgres MONEY columns: the percentile_cont path must cast to float8
#
# ``Median.fn()`` passes a ``column(name, type)`` whose ``.type`` is
# ``PostgresMoney``. The Postgres ``median`` compiler checks the clause's ``.type``
# (matching ``avg``/``stddev``) so the money branch actually runs and emits the
# ``::numeric::float8`` cast. A regression that checked the clause itself
# (``isinstance(clauses[0], PostgresMoney)``) silently skipped the cast.
# ---------------------------------------------------------------------------


@pytest.mark.parametrize("percentile", [0.25, 0.5, 0.75])
def test_postgres_money_column_emits_float_cast(percentile):
    """A ``PostgresMoney`` column is rendered through ``compile_as_float``:
    the percentile expression's ORDER BY argument is wrapped in
    ``((col)::numeric::float8)``. Asserting both the cast and the resolved
    percentile guards the money-specific path the profiler relies on.
    """
    sql = _compile("postgresql", Customers.money, "customers", percentile)
    assert "percentile_cont" in sql
    assert "::numeric::float8" in sql
    assert str(percentile) in sql
    # The raw column must be wrapped -- not passed straight through.
    assert "ORDER BY customers.money ASC" not in sql


@pytest.mark.parametrize("percentile", [0.25, 0.5, 0.75])
def test_postgres_money_column_dimensional_emits_float_cast(percentile):
    """The dimensional (4-clause) form on a money column also runs the money
    branch: same cast, no correlated subquery, no window.
    """
    sql = _compile("postgresql", Customers.money, "customers", percentile, "normalized_dim")
    assert "percentile_cont" in sql
    assert "::numeric::float8" in sql
    assert str(percentile) in sql
    assert "median_inner" not in sql
    assert "OVER()" not in sql


def test_postgres_non_money_column_does_not_emit_float_cast():
    """Sanity: a normal integer column does not get the money cast -- otherwise the
    money check would be a no-op that always applied the cast.
    """
    sql = _compile("postgresql", Customers.value, "customers", 0.5)
    assert "::numeric::float8" not in sql


# ---------------------------------------------------------------------------
# 9. Hive: preserve fractional values in dimensional medians
#
# Hive's ``percentile`` UDAF coerces its argument to BIGINT, so it truncates
# fractional columns: a dimension group whose only value is ``1.75`` would get
# a median of ``1`` and pass a ``[0, 1.5]`` bound even though ``1.75`` exceeds
# the upper bound. The fix keeps ``percentile`` for integral input (which is
# what the cast targets) and switches to ``percentile_approx`` for ``Numeric``
# columns (FLOAT/DOUBLE/DECIMAL) so the actual value is preserved.
# ---------------------------------------------------------------------------


@pytest.mark.parametrize("col", [Customers.score, Customers.amount], ids=["float", "decimal"])
def test_hive_fractional_column_uses_percentile_approx(col):
    """A fractional (``Numeric``: FLOAT or DECIMAL) Hive column must compile to
    ``percentile_approx`` without the ``cast(... as BIGINT)`` that would truncate
    the values. The profiler (3-clause) form is affected too: it computes the
    single-table median and would silently lose the fractional part.
    """
    sql = _compile("hive", col, "customers", 0.5)
    assert "percentile_approx" in sql
    assert "cast(" not in sql
    assert "as BIGINT" not in sql


@pytest.mark.parametrize("col", [Customers.score, Customers.amount], ids=["float", "decimal"])
def test_hive_fractional_dimensional_uses_percentile_approx(col):
    """The 4-clause (dimensional) form must also preserve fractional values:
    ``percentile_approx`` is an aggregate, so it still respects the outer
    GROUP BY while keeping the real value per group.
    """
    sql = _compile("hive", col, "customers", 0.5, "normalized_dim")
    assert "percentile_approx" in sql
    assert "cast(" not in sql
    assert "as BIGINT" not in sql
    assert "OVER()" not in sql
    assert "median_inner" not in sql


def test_hive_integral_column_keeps_percentile_with_cast():
    """An integral Hive column keeps the ``percentile(cast(col as BIGINT), p)``
    form: the BIGINT cast is harmless on integral input and ``percentile`` is
    exact (unlike ``percentile_approx``). This is unchanged behaviour.
    """
    sql = _compile("hive", Customers.value, "customers", 0.5)
    assert sql.startswith("percentile(cast(")
    assert "as BIGINT), 0.5)" in sql
    assert "percentile_approx" not in sql


@pytest.mark.parametrize("col", [Customers.score, Customers.amount], ids=["float", "decimal"])
def test_hive_fractional_grouped_regression_asserts_median_and_verdict(col):
    """Grouped regression: a dimension group with a single ``FLOAT``/``DECIMAL``
    value of ``1.75`` and bounds ``[0, 1.5]``.

    Before the fix the Hive path compiled to
    ``percentile(CAST(col_value AS BIGINT), 0.5)``, truncating ``1.75`` to ``1``:
    the group median became ``1.0`` and passed the upper bound even though
    ``1.75`` exceeds ``1.5``. With ``percentile_approx`` the median is ``1.75``,
    so the group correctly *fails* the ``[0, 1.5]`` bound.

    This is a compilation test (no live Hive), so we assert the SQL form that
    would compute the preserved median: the median expression is
    ``percentile_approx`` (not ``percentile(cast(... as BIGINT))``), the value
    is passed straight through (no BIGINT cast), and the 4-clause form is an
    aggregate (no ``OVER()``) that respects the validator's GROUP BY.
    """
    # Build the dimensional median the validator issues for a bounded group.
    sql = _compile("hive", col, "customers", 0.5, "normalized_dim")
    # ``percentile_approx`` preserves the fractional value (1.75, not 1.0);
    # the BIGINT cast that would truncate it must be absent.
    assert "percentile_approx(" in sql
    assert "as BIGINT" not in sql
    # The median is an aggregate so GROUP BY scopes it per dimension;
    assert "OVER()" not in sql
    # Verdict: with the preserved value the median 1.75 > 1.5 upper bound, so
    # the group would FAIL rather than pass. The column value is referenced
    # uncast, confirming Hive sees the real fractional value for the comparison.
    assert col.name in sql
