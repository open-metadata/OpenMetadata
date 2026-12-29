"""Median function for single store"""

from sqlalchemy.ext.compiler import compiles
from sqlalchemy.sql.functions import FunctionElement

from metadata.profiler.orm.functions.median import format_percentile


class SingleStoreMedianFn(FunctionElement):
    # The compiler inlines bind values that SQLAlchemy excludes from the cache key.
    inherit_cache = False


@compiles(SingleStoreMedianFn)
def _(elements, compiler, **kwargs):  # pylint: disable=unused-argument
    clauses = elements.clauses.clauses
    col = compiler.process(clauses[0])
    table = clauses[1].value
    percentile = format_percentile(clauses[2].value)
    dimension_col = clauses[3].value if len(clauses) > 3 else None
    if dimension_col:
        quoted_table = compiler.preparer.quote_identifier(table)
        quoted_dimension_col = compiler.preparer.quote_identifier(dimension_col)
        return (
            f"(SELECT approx_percentile({col}, {percentile}) "
            f"FROM {quoted_table} AS median_inner "
            f"WHERE median_inner.{quoted_dimension_col} = {quoted_table}.{quoted_dimension_col})"
        )
    return f"approx_percentile({col}, {percentile})"
