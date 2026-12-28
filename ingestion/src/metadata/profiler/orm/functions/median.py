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
Define Median function
"""

# Keep SQA docs style defining custom constructs
# pylint: disable=consider-using-f-string,duplicate-code
from decimal import Decimal

from sqlalchemy.ext.compiler import compiles
from sqlalchemy.sql.functions import FunctionElement
from sqlalchemy.sql.sqltypes import DECIMAL, Numeric

from metadata.profiler.metrics.core import CACHE
from metadata.profiler.orm.registry import Dialects


class DimensionalMedianNotSupportedError(ValueError):
    """Raised when a dialect's median SQL form cannot be scoped per dimension.

    The dimensional median validator groups by the dimension column and relies on
    the median expression behaving as an *aggregate* (e.g.
    ``percentile_cont(...) WITHIN GROUP (ORDER BY ...)``) so each group gets its
    own value. Dialects whose median form is a *window* function
    (``PERCENTILE_CONT(...) OVER()`` for BigQuery/MSSQL/Vertica) or a
    self-contained scalar subquery (Informix) ignore that outer ``GROUP BY`` and
    would silently return the whole-table median for every dimension.

    Rather than emit such an expression we fail fast with an actionable message;
    the per-dimension runner catches it and reports the run as ``Aborted``.
    """


def raise_dimensional_median_not_supported(dialect_name: str) -> None:
    """Fail compilation of a dimensional median on a dialect that cannot scope it.

    Subclassing ``ValueError`` keeps backwards compatibility with callers that
    already catch ``ValueError`` from the old strict 3-clause unpack.
    """
    raise DimensionalMedianNotSupportedError(
        f"Dimensional median (columnValueMedianToBeBetween with dimensionColumns) is "
        f"not supported on {dialect_name}: its median expression is window-based and "
        f"cannot be computed per dimension via GROUP BY. "
        f"Remove the dimensionColumns to evaluate the median over the whole table."
    )


def format_percentile(percentile: float | Decimal) -> str:
    """Keep at least two decimal places without rounding finer ranks or emitting exponents."""
    value = Decimal(str(percentile))
    return f"{value:.2f}" if value == round(value, 2) else f"{value:f}"


class MedianFn(FunctionElement):
    inherit_cache = CACHE

    @staticmethod
    def default_fn(elements, compiler, **kwargs):  # pylint: disable=unused-argument
        col = compiler.process(elements.clauses.clauses[0])
        percentile = format_percentile(elements.clauses.clauses[2].value)
        return "percentile_cont(%s) WITHIN GROUP (ORDER BY %s ASC)" % (  # noqa: UP031
            percentile,
            col,
        )


@compiles(MedianFn)
def _(elements, compiler, **kwargs):
    return MedianFn.default_fn(elements, compiler, **kwargs)


@compiles(MedianFn, Dialects.Snowflake)
def _(elements, compiler, **kwargs):
    col = compiler.process(elements.clauses.clauses[0])
    percentile = elements.clauses.clauses[2].value
    return "approx_percentile(%s, %s)" % (col, percentile)  # noqa: UP031


@compiles(MedianFn, Dialects.BigQuery)
def _(elements, compiler, **kwargs):
    # BigQuery's PERCENTILE_CONT is window-only (``OVER()``), so it ignores the
    # outer GROUP BY and would silently report the whole-table median for every
    # dimension. Fail fast instead of emitting a non-correlated expression.
    if len(elements.clauses.clauses) > 3:
        raise_dimensional_median_not_supported(Dialects.BigQuery)
    col = compiler.process(elements.clauses.clauses[0], **kwargs)
    percentile = compiler.process(elements.clauses.clauses[2], **kwargs)
    return "percentile_cont(%s , %s) OVER()" % (col, percentile)  # noqa: UP031


@compiles(MedianFn, Dialects.Databricks)
def _(elements, compiler, **kwargs):
    # ``percentile_approx`` is an aggregate, so it respects the outer GROUP BY
    # and yields one median per dimension column without correlation.
    col = compiler.process(elements.clauses.clauses[0], **kwargs)
    percentile = compiler.process(elements.clauses.clauses[2], **kwargs)
    return "percentile_approx(%s , %s)" % (col, percentile)  # noqa: UP031


# pylint: disable=unused-argument
@compiles(MedianFn, Dialects.Cockroach)
def _(elements, compiler, **kwargs):
    col = compiler.process(elements.clauses.clauses[0])
    percentile = format_percentile(elements.clauses.clauses[2].value)
    return "percentile_cont(%s) WITHIN GROUP (ORDER BY %s ASC)" % (  # noqa: UP031
        percentile,
        f"(({col})::float8)",
    )


@compiles(MedianFn, Dialects.ClickHouse)
def _(elements, compiler, **kwargs):
    # ``quantile`` is an aggregate and respects the outer GROUP BY, producing a
    # per-dimension median without a correlated subquery.
    col = compiler.process(elements.clauses.clauses[0], **kwargs)
    percentile = compiler.process(elements.clauses.clauses[2], **kwargs)
    quantile_str = f"quantile({percentile})({col})"
    null_check = "isNull" if isinstance(elements.clauses.clauses[0].type, DECIMAL) else "isNaN"
    return f"if({null_check}({quantile_str}), null, {quantile_str})"


@compiles(MedianFn, Dialects.Druid)
def _(elements, compiler, **kwargs):
    # ``APPROX_QUANTILE`` is an aggregate and respects the outer GROUP BY.
    col = compiler.process(elements.clauses.clauses[0], **kwargs)
    percentile = compiler.process(elements.clauses.clauses[2], **kwargs)
    return f"APPROX_QUANTILE({col}, {percentile})"


@compiles(MedianFn, Dialects.Databend)
def _(elements, compiler, **kwargs):
    """
    Databend does not register `percentile_cont`; its continuous percentile is a
    ClickHouse-style parametric aggregate: `quantile_cont(<p>)(<col>)`.
    """
    col = compiler.process(elements.clauses.clauses[0], **kwargs)
    percentile = compiler.process(elements.clauses.clauses[2], **kwargs)
    return f"quantile_cont({percentile})({col})"


# pylint: disable=unused-argument
@compiles(MedianFn, Dialects.Athena)
@compiles(MedianFn, Dialects.Presto)
def _(elements, compiler, **kwargs):
    col = compiler.process(elements.clauses.clauses[0])
    percentile = format_percentile(elements.clauses.clauses[2].value)
    return "approx_percentile(%s, %s)" % (col, percentile)  # noqa: UP031


@compiles(MedianFn, Dialects.Trino)
def _(elements, compiler, **kwargs):
    col = compiler.process(elements.clauses.clauses[0])
    percentile = format_percentile(elements.clauses.clauses[2].value)
    return "IF(count(%s) = 0, NULL, approx_percentile(%s, %s))" % (  # noqa: UP031
        col,
        col,
        percentile,
    )


@compiles(MedianFn, Dialects.Vertica)
@compiles(MedianFn, Dialects.MSSQL)
def _(elements, compiler, **kwargs):
    """Median computation for MSSQL & Vertica"""
    # ``PERCENTILE_CONT ... OVER()`` is a window function: it ignores the outer
    # GROUP BY and would silently report the whole-table median per dimension.
    if len(elements.clauses.clauses) > 3:
        raise_dimensional_median_not_supported("MSSQL/Vertica")
    col = compiler.process(elements.clauses.clauses[0], **kwargs)
    percentile = format_percentile(elements.clauses.clauses[2].value)
    return "percentile_cont(%s) WITHIN GROUP (ORDER BY %s ASC) OVER()" % (  # noqa: UP031
        percentile,
        col,
    )


@compiles(MedianFn, Dialects.Hive)
def _(elements, compiler, **kwargs):
    """Median computation for Hive

    ``percentile`` is an exact aggregate (respects the outer GROUP BY), but it
    only accepts integral ``BIGINT`` input: its argument is coerced to BIGINT,
    so a fractional column (FLOAT/DOUBLE/DECIMAL with scale > 0) would be
    truncated (a group whose only value is ``1.75`` would get a median of
    ``1``). Keep ``percentile`` with the BIGINT cast for integral input --
    INTEGER/BIGINT, and scale-zero ``DECIMAL`` whose declared precision fits in
    ``BIGINT`` (<= 18 digits) so the exact median is preserved instead of
    approximated. For fractional ``Numeric`` columns (FLOAT/DOUBLE/DECIMAL with
    scale > 0) and for scale-zero ``DECIMAL`` whose precision overflows
    ``BIGINT`` (which would nullify values past ``9223372036854775807``), fall
    back to ``percentile_approx`` so the value is preserved rather than
    truncated or lost.
    """
    # ``percentile`` / ``percentile_approx`` are aggregates and respect the
    # outer GROUP BY, yielding one median per dimension column without
    # correlation.
    col = compiler.process(elements.clauses.clauses[0], **kwargs)
    percentile = compiler.process(elements.clauses.clauses[2], **kwargs)
    col_type = elements.clauses.clauses[0].type
    # Scale-zero DECIMAL(p, 0) with p <= 18 is integral and fits in BIGINT, so
    # Hive's exact ``percentile`` UDAF can be used. Other ``Numeric`` types
    # carry fractional values (FLOAT/DOUBLE/DECIMAL with scale > 0) or would
    # overflow BIGINT (scale-zero DECIMAL with p > 18), so they must use
    # ``percentile_approx`` to preserve the actual value.
    exact_integral_decimal = (
        isinstance(col_type, DECIMAL)
        and col_type.scale == 0
        and col_type.precision is not None
        and col_type.precision <= 18
    )
    if isinstance(col_type, Numeric) and not exact_integral_decimal:
        return "percentile_approx(%s, %s)" % (col, percentile)  # noqa: UP031
    return "percentile(cast(%s as BIGINT), %s)" % (col, percentile)  # noqa: UP031


@compiles(MedianFn, Dialects.Impala)
@compiles(MedianFn, Dialects.Impala4)
def _(elements, compiler, **kwargs):
    """Median computation for Impala
    Median compution for Impala uses the appx_median function.
    OM uses this median function to also compute first and third quartiles.
    These calculations are not supported with a simple function inside Impala.
    The if statement returns null when we are not looking for the .5 precentile
    In Impala to get the first quartile a full SQL statement like this is necessary:
        with ntiles as
        (
        select filesize, ntile(4) over (order by filesize) as quarter
        from hdfs_files
        )
        , quarters as
        (
        select 1 as grp, max(filesize) as quartile_value, quarter
            from ntiles
        group by quarter
        )
        select max(case when quarter = 1 then quartile_value end) as first_q
        , max(case when quarter = 2 then quartile_value end) as second_q
        , max(case when quarter = 3 then quartile_value end) as third_q
        , max(case when quarter = 4 then quartile_value end) as fourth_q
        from quarters
        group by grp
        ;
    """
    # ``appx_median`` is an aggregate and respects the outer GROUP BY; unlike the
    # profiler, only the 0.5 percentile is computed here (Q1/Q3 remain null).
    col = compiler.process(elements.clauses.clauses[0], **kwargs)
    percentile = compiler.process(elements.clauses.clauses[2], **kwargs)
    return f"if({percentile} = .5, appx_median({col}), null)"


@compiles(MedianFn, Dialects.MySQL)
def _(elements, compiler, **kwargs):  # pylint: disable=unused-argument
    """
    MySQL median implementation with optional GROUP BY correlation.

    Supports two modes:
    1. Non-correlated (default): MedianFn(col, table, percentile)
       - Computes median across entire table
       - Used by profiler

    2. Correlated: MedianFn(col, table, percentile, dimension_col_name)
       - Computes median per-group when used with GROUP BY
       - Used by dimensionality validation
       - Correlation: WHERE inner.dimension = outer.dimension
       - dimension_col_name should be a string column name
    """
    # Render the column without its table: the profiler's column is bound to the
    # schema-qualified table, and `s.t.col` inside the derived table below does not
    # name that table, so MySQL resolved it to the outer query's current row and every
    # percentile came back as the first row's value. Unqualified, it binds to the
    # innermost FROM; the outer select then reads the value through `temp`.
    col = compiler.process(elements.clauses.clauses[0], **{**kwargs, "include_table": False})
    table = compiler.preparer.quote_identifier(elements.clauses.clauses[1].value)
    percentile = elements.clauses.clauses[2].value

    # Check for optional 4th parameter (dimension column name string for correlation)
    dimension_col = None
    if len(elements.clauses.clauses) > 3:
        dimension_col = elements.clauses.clauses[3].value

    if dimension_col:
        dimension_col = compiler.preparer.quote_identifier(dimension_col)
        # CORRELATED MODE: Respect GROUP BY context
        # Filter subquery by dimension: WHERE inner.dim = outer.dim
        return """
        (SELECT
            temp.percentile_value
        FROM (
            SELECT
                {col} AS percentile_value,
                ROW_NUMBER() OVER (ORDER BY {col}) AS row_num,
                COUNT(*) OVER () AS total_count
            FROM {table} AS median_inner
            WHERE median_inner.{dimension_col} = {table}.{dimension_col}
              AND {col} IS NOT NULL
            ) temp
        WHERE temp.row_num = ROUND({percentile} * temp.total_count)
        )
        """.format(col=col, table=table, percentile=percentile, dimension_col=dimension_col)  # noqa: UP032
    else:  # noqa: RET505
        # NON-CORRELATED MODE: window-function-based count to avoid
        # user-variable side-effect ordering (MySQL doesn't guarantee
        # when `SELECT @v := COUNT(*)` inside a derived table is
        # evaluated relative to the outer WHERE).
        return """
        (SELECT
            temp.percentile_value
        FROM (
            SELECT
                {col} AS percentile_value,
                ROW_NUMBER() OVER (ORDER BY {col}) AS row_num,
                COUNT(*) OVER () AS total_count
            FROM {table}
            WHERE {col} IS NOT NULL
            ) temp
        WHERE temp.row_num = ROUND({percentile} * temp.total_count)
        )
        """.format(col=col, table=table, percentile=percentile)  # noqa: UP032


@compiles(MedianFn, Dialects.SQLite)
def _(elements, compiler, **kwargs):  # pylint: disable=unused-argument
    """
    SQLite median implementation with optional GROUP BY correlation.

    Supports two modes:
    1. Non-correlated (default): MedianFn(col, table, percentile)
       - Computes median across entire table
       - Used by profiler

    2. Correlated: MedianFn(col, table, percentile, dimension_col_name)
       - Computes median per-group when used with GROUP BY
       - Used by dimensionality validation
       - Correlation: WHERE inner.dimension = outer.dimension
       - dimension_col_name should be a string column name
    """
    col = compiler.process(elements.clauses.clauses[0])
    table = compiler.preparer.quote_identifier(elements.clauses.clauses[1].value)
    percentile = elements.clauses.clauses[2].value

    # Check for optional 4th parameter (dimension column name string for correlation)
    dimension_col = None
    if len(elements.clauses.clauses) > 3:
        dimension_col = elements.clauses.clauses[3].value

    if dimension_col or percentile == 0.5:
        source = table
        predicate = f"{col} IS NOT NULL"
        if dimension_col:
            dimension_col = compiler.preparer.quote_identifier(dimension_col)
            source = f"{table} AS median_inner"
            predicate = f"median_inner.{dimension_col} = {table}.{dimension_col} AND {predicate}"

        # The two ranks coincide for an odd count and straddle the midpoint for an even count.
        return f"""
        (SELECT AVG(percentile_value)
         FROM (
           SELECT {col} AS percentile_value,
                  ROW_NUMBER() OVER (ORDER BY {col}) as rn,
                  COUNT(*) OVER () as cnt
           FROM {source}
           WHERE {predicate}
         )
         WHERE rn IN (
           CAST((cnt + 1) * {percentile} AS INTEGER),
           CAST(cnt * {percentile} + 1 AS INTEGER)
         )
        )
        """
    else:  # noqa: RET505
        # Preserve the profiler's single-row selection for quartiles.
        return """
        (SELECT
            {col}
        FROM {table}
        WHERE {col} IS NOT NULL
        ORDER BY {col}
        LIMIT 1
        OFFSET (
                SELECT ROUND(COUNT(*) * {percentile} -1)
                FROM {table}
                WHERE {col} IS NOT NULL
            )
        )
        """.format(col=col, table=table, percentile=percentile)  # noqa: UP032


@compiles(MedianFn, Dialects.Doris)
def _(elements, compiler, **kwargs):
    col = compiler.process(elements.clauses.clauses[0])
    percentile = format_percentile(elements.clauses.clauses[2].value)
    return "percentile_approx(%s, %s)" % (col, percentile)  # noqa: UP031


@compiles(MedianFn, Dialects.PinotDB)
def _(elements, compiler, **kw):  # pylint: disable=unused-argument
    """Median/percentile computation for PinotDB.

    PinotDB uses PERCENTILE(column, percentile_value) syntax instead of
    the standard SQL PERCENTILE_CONT(...) WITHIN GROUP (ORDER BY ...) syntax.
    """
    col = compiler.process(elements.clauses.clauses[0])
    percentile = elements.clauses.clauses[2].value
    percentile_int = int(percentile * 100)
    return "PERCENTILE(%s, %d)" % (col, percentile_int)  # noqa: UP031


@compiles(MedianFn, Dialects.Informix)
def _(elements, compiler, **kwargs):  # pylint: disable=unused-argument
    """Median/percentile computation for Informix.

    Informix does not support PERCENTILE_CONT ... WITHIN GROUP (ORDER BY ...).
    Uses ROW_NUMBER() OVER (ORDER BY col) + COUNT(*) OVER () in a subquery.

    COUNT(*) OVER () returns DECIMAL in Informix, so row positions are wrapped
    in CAST(... AS INTEGER) to truncate before comparison with integer rn.

    For string columns, fn() wraps the column with LenFn before calling
    _compute_sqa_fn, so compiler.process() already produces LENGTH("col")
    here — no special-casing needed.

    The value is computed one level below the window: ordering the window by an
    expression over a view column that is itself an expression fails with
    "768: Internal error in routine find_replace_column: unexpected cd_expr".

    Dimensional median is not supported here: the expression below is a
    self-contained scalar subquery that re-scans the whole table, so it would
    ignore the outer GROUP BY and report the whole-table median per dimension.
    """
    if len(elements.clauses.clauses) > 3:
        raise_dimensional_median_not_supported(Dialects.Informix)
    col_clause = elements.clauses.clauses[0]
    col = compiler.process(col_clause)
    table = elements.clauses.clauses[1].value
    percentile = elements.clauses.clauses[2].value

    if abs(percentile - 0.5) < 0.01:  # Median
        pos1 = "CAST((cnt + 1) / 2 AS INTEGER)"
        pos2 = "CAST((cnt + 2) / 2 AS INTEGER)"
    elif abs(percentile - 0.25) < 0.01:  # Q1
        pos1 = "CAST((cnt + 3) / 4 AS INTEGER)"
        pos2 = "CAST((cnt + 4) / 4 AS INTEGER)"
    elif abs(percentile - 0.75) < 0.01:  # Q3
        pos1 = "CAST((3 * cnt + 3) / 4 AS INTEGER)"
        pos2 = "CAST((3 * cnt + 4) / 4 AS INTEGER)"
    else:
        raise ValueError(f"Unsupported percentile {percentile} for Informix — expected 0.25, 0.5, or 0.75")

    return (  # noqa: UP032
        "(SELECT AVG(CASE WHEN rn = {pos1} OR rn = {pos2} "
        "THEN CAST(_col_val_ AS DECIMAL(32,4)) END) "
        "FROM (SELECT _col_val_, "
        "ROW_NUMBER() OVER (ORDER BY _col_val_) AS rn, "
        "COUNT(*) OVER () AS cnt "
        "FROM (SELECT {col} AS _col_val_ FROM {table} WHERE {col} IS NOT NULL) vals) sub)"
    ).format(pos1=pos1, pos2=pos2, col=col, table=table)
