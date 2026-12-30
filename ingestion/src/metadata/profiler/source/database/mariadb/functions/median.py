"""Percentile function for MariaDB, used to compute the median as well as quartile metrics"""

from sqlalchemy.ext.compiler import compiles
from sqlalchemy.sql.functions import FunctionElement

from metadata.profiler.orm.functions.median import format_percentile


class MariaDBMedianFn(FunctionElement):
    # The compiler inlines percentile and dimension values that the cache key omits.
    inherit_cache = False


@compiles(MariaDBMedianFn)
def _(elements, compiler, **kwargs):  # pylint: disable=unused-argument
    clauses = elements.clauses.clauses
    col = compiler.process(clauses[0])
    percentile = format_percentile(clauses[2].value)
    dimension_col = clauses[3].value if len(clauses) > 3 else None
    over = f"OVER(PARTITION BY {compiler.preparer.quote_identifier(dimension_col)})" if dimension_col else "OVER()"
    # According to the documentation available at https://mariadb.com/kb/en/median/#description,
    # the PERCENTILE_CONT function can be utilized to calculate the median. The same function
    # also computes arbitrary percentiles, so this is reused for the first and third quartiles
    # (percentile 0.25 and 0.75 respectively) in addition to the median (percentile 0.5).
    return f"PERCENTILE_CONT({percentile}) WITHIN GROUP (ORDER BY {col}) {over}"
