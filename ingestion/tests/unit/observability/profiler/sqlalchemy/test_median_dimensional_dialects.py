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
from metadata.generated.schema.entity.data.table import Column as OMColumn
from metadata.generated.schema.entity.data.table import DataType
from metadata.generated.schema.entity.services.databaseService import DatabaseServiceType
from metadata.ingestion.source.database.informix.dialect import InformixDialect
from metadata.ingestion.source.database.postgres.types.money import PostgresMoney
from metadata.profiler.metrics.core import add_props
from metadata.profiler.metrics.registry import Metrics
from metadata.profiler.orm.converter.base import build_orm_col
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
    # Scale-zero ``DECIMAL`` columns whose declared precision fits in ``BIGINT``
    # (<= 18) or overflows it (> 18). Hive's ``percentile`` UDAF coerces its
    # argument to BIGINT, so the fitting case can use it exactly while the
    # oversized case must fall back to ``percentile_approx`` (casts to BIGINT
    # would nullify values past ``9223372036854775807``).
    decimal_integral = Column(DECIMAL(8, 0), nullable=False)
    decimal_oversized = Column(DECIMAL(38, 0), nullable=False)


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


@pytest.mark.parametrize(
    "col",
    [Customers.value, Customers.decimal_integral],
    ids=["integer", "decimal-scale-zero"],
)
def test_hive_integral_column_keeps_percentile_with_cast(col):
    """An integral Hive column keeps the ``percentile(cast(col as BIGINT), p)``
    form: the BIGINT cast is harmless on integral input (no fractional part to
    truncate) and ``percentile`` is exact (unlike ``percentile_approx``, which
    returns a sampled value). This covers both ``INTEGER`` columns and
    ``DECIMAL(p, 0)`` columns whose declared precision fits in ``BIGINT``
    (<= 18): casting either to BIGINT preserves the value so Hive's exact
    ``percentile`` UDAF can be used.

    The ``DECIMAL(8, 0)`` case is a regression for a prior fix that routed
    *every* ``Numeric`` column through ``percentile_approx`` and lost the exact
    median on scale-zero decimals: a group with values ``[1, 3]`` had a true
    median of ``2.0`` but ``percentile_approx`` returned ``1.0``.
    """
    sql = _compile("hive", col, "customers", 0.5)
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


# ---------------------------------------------------------------------------
# 10. Hive: keep exact medians for scale-zero decimals
#
# A prior fix for the fractional-value case (section 9) routed *every*
# ``Numeric`` column through ``percentile_approx``. That broke scale-zero
# ``DECIMAL(p, 0)`` columns: Hive's ``percentile_approx`` returns a *sample*
# value (e.g. ``1.0`` for ``[1, 3]``) instead of the true median (``2.0``),
# so a group whose exact median ``2.0`` is in ``[1.5, 2.5]`` was wrongly
# marked Failed. Scale-zero ``DECIMAL(p, 0)`` with ``p <= 18`` fits in BIGINT,
# so it must keep ``percentile(cast(... as BIGINT), p)`` (exact). For
# ``p > 18`` the BIGINT cast would overflow, so it must fall back to
# ``percentile_approx``.
# ---------------------------------------------------------------------------


@pytest.mark.parametrize(
    "with_dimension",
    [pytest.param(False, id="non-dimensional"), pytest.param(True, id="dimensional")],
)
def test_hive_oversized_scale_zero_decimal_uses_percentile_approx(with_dimension):
    """A scale-zero ``DECIMAL`` whose precision overflows ``BIGINT`` (e.g.
    ``DECIMAL(38, 0)``) cannot be safely routed through ``percentile``: the
    ``cast(... as BIGINT)`` would silently nullify values larger than
    ``9223372036854775807``. Fall back to ``percentile_approx`` so the value
    is preserved rather than lost to overflow. Both the profiler (3-clause) and
    the dimensional validator (4-clause) paths need this fallback.
    """
    clauses = [Customers.decimal_oversized, "customers", 0.5]
    if with_dimension:
        clauses.append("normalized_dim")
    sql = _compile("hive", *clauses)
    assert "percentile_approx" in sql
    assert "as BIGINT" not in sql
    if with_dimension:
        # Still an aggregate, so GROUP BY can scope it per dimension.
        assert "OVER()" not in sql
        assert "median_inner" not in sql


def test_hive_scale_zero_decimal_grouped_regression_asserts_median_and_verdict():
    """Grouped regression: a scale-zero ``DECIMAL`` dimension group with values
    ``[1, 3]`` and bounds ``[1.5, 2.5]``.

    A prior fix (for the fractional-value case in section 9) routed *every*
    ``Numeric`` column through ``percentile_approx``. On a scale-zero
    ``DECIMAL(8, 0)`` column Hive's ``percentile_approx`` returns a *sample* of
    the values (``1.0``) rather than the true median (``2.0``) -- so the group
    *failed* the ``[1.5, 2.5]`` lower bound even though ``2.0`` is in range.
    With ``percentile(cast(col_value as BIGINT), 0.5)`` Hive computes the exact
    median ``2.0`` and the group correctly *passes*.

    This is a compilation test (no live Hive): we assert the SQL form that would
    compute the exact median (``percentile(cast(... as BIGINT))``, never
    ``percentile_approx``) and that the 4-clause form is an aggregate (no
    ``OVER()``) that respects the validator's outer ``GROUP BY``.
    """
    # Build the dimensional median the validator issues for the bounded group.
    sql = _compile("hive", Customers.decimal_integral, "customers", 0.5, "normalized_dim")
    # ``percentile(cast(... as BIGINT))`` computes the exact median (2.0 for
    # [1, 3], not the approx 1.0 ``percentile_approx`` would return).
    assert "percentile(cast(" in sql
    assert "as BIGINT)" in sql
    assert "percentile_approx" not in sql
    # The median is an aggregate so GROUP BY scopes it per dimension.
    assert "OVER()" not in sql
    assert "median_inner" not in sql
    # Verdict: with the exact median 2.0 in [1.5, 2.5] the group would PASS
    # rather than fail. The column value is referenced through the BIGINT cast
    # Hive uses for exact integral medians.
    assert Customers.decimal_integral.name in sql


# ---------------------------------------------------------------------------
# 11. Hive: preserve precision/scale from the catalog column entity
#
# ``build_orm_col`` builds the profiler's SQA column from the OpenMetadata
# ``Column`` entity (whose ``precision``/``scale`` come straight from the Hive
# catalog). ``CommonMapTypes.return_custom_type`` returned the bare ``DECIMAL``
# class, so SQLAlchemy instantiated it with ``precision=None``/``scale=None``
# regardless of the declared scale. That made ``exact_integral_decimal`` false
# for every real Hive ``DECIMAL`` column -- so a ``DECIMAL(8, 0)`` column whose
# true median ``2.0`` is in ``[1.5, 2.5]`` was routed through
# ``percentile_approx`` (which samples and can return ``1.0``) and wrongly
# marked the group Failed. The Hive converter now propagates the catalog's
# ``precision``/``scale`` so the compiler branch above fires for real columns.
# ---------------------------------------------------------------------------


def _hive_orm_col(precision: int | None, scale: int | None) -> Column:
    """Build a profiler SQA column the way the real Hive profiler does -- from
    the OpenMetadata ``Column`` entity through ``build_orm_col`` -- rather than
    hand-authoring ``Column(DECIMAL(p, s))``. This is the path that previously
    lost ``precision``/``scale`` and is the one greptile flagged."""
    col = OMColumn(
        name="amount",
        dataType=DataType.DECIMAL,
        precision=precision,
        scale=scale,
        dataTypeDisplay=f"decimal({precision},{scale})",
    )
    return build_orm_col(0, col, DatabaseServiceType.Hive)


def test_hive_converter_preserves_decimal_precision_and_scale():
    """A Hive ``DECIMAL`` column built from catalog metadata must carry its
    declared ``precision``/``scale`` so the median compiler can branch on them.
    Before this fix ``CommonMapTypes`` returned bare ``DECIMAL`` (both
    ``None``), which silently routed scale-zero decimals to
    ``percentile_approx``.
    """
    from sqlalchemy.sql.sqltypes import DECIMAL as SQA_DECIMAL

    integral = _hive_orm_col(8, 0).type
    assert isinstance(integral, SQA_DECIMAL)
    assert integral.precision == 8
    assert integral.scale == 0

    fractional = _hive_orm_col(10, 2).type
    assert isinstance(fractional, SQA_DECIMAL)
    assert fractional.precision == 10
    assert fractional.scale == 2

    oversized = _hive_orm_col(38, 0).type
    assert isinstance(oversized, SQA_DECIMAL)
    assert oversized.precision == 38
    assert oversized.scale == 0


@pytest.mark.parametrize(
    "precision, scale, expected_form",
    [
        # Scale-zero DECIMAL(p, 0) with p <= 18 fits BIGINT: exact ``percentile``.
        (8, 0, "percentile(cast("),
        # Fractional DECIMAL(p, s>0): ``percentile_approx`` preserves the value.
        (10, 2, "percentile_approx("),
        # Scale-zero DECIMAL(p, 0) with p > 18 overflows BIGINT: fall back to
        # ``percentile_approx`` so values past 9223372036854775807 are not nullified.
        (38, 0, "percentile_approx("),
    ],
    ids=["scale-zero-fits-bigint", "fractional", "scale-zero-overflows-bigint"],
)
def test_hive_decimal_from_catalog_uses_correct_percentile(precision, scale, expected_form):
    """A real Hive ``DECIMAL`` column (built through ``build_orm_col`` from the
    catalog entity) must pick ``percentile`` or ``percentile_approx`` based on
    its declared precision/scale. Before the converter preserved them, every
    Hive ``DECIMAL`` column fell through to ``percentile_approx``.

    This is a compilation test (no live Hive): it asserts the SQL form that
    would compute the right median and verdict for the bounded group.
    """
    orm_col = _hive_orm_col(precision, scale)
    sql = _compile("hive", orm_col, "customers", 0.5)
    assert sql.startswith(expected_form)
    if expected_form == "percentile(cast(":
        assert "as BIGINT), 0.5)" in sql
        assert "percentile_approx" not in sql
    else:
        assert "as BIGINT" not in sql


def test_hive_scale_zero_decimal_from_catalog_grouped_regression():
    """Grouped regression on a real Hive ``DECIMAL(8, 0)`` column built through
    ``build_orm_col`` (the path the catalog-driven profiler uses). Asserts the
    exact ``percentile(cast(... as BIGINT))`` form and a passing verdict: with
    the catalog's precision/scale preserved, the median of ``[1, 3]`` is ``2.0``
    (in ``[1.5, 2.5]``) rather than the ``1.0`` sample ``percentile_approx``
    would return.

    Before the converter preserved ``precision``/``scale``, this column had
    ``scale=None`` and routed to ``percentile_approx``, breaking the verdict.
    """
    orm_col = _hive_orm_col(8, 0)
    sql = _compile("hive", orm_col, "customers", 0.5, "normalized_dim")
    assert "percentile(cast(" in sql
    assert "as BIGINT)" in sql
    assert "percentile_approx" not in sql
    # Aggregate form respects the validator's outer GROUP BY (no window /
    # correlated subquery), so each dimension group gets its own median.
    assert "OVER()" not in sql
    assert "median_inner" not in sql
    assert orm_col.name in sql
