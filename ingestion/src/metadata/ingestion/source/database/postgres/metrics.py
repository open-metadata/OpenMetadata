from sqlalchemy.ext.compiler import compiles

from metadata.ingestion.source.database.postgres.types.money import PostgresMoney
from metadata.profiler.metrics.static.mean import AvgFn
from metadata.profiler.metrics.static.stddev import StdDevFn
from metadata.profiler.orm.functions.median import MedianFn, format_percentile
from metadata.profiler.orm.registry import Dialects


@compiles(AvgFn, Dialects.Postgres)
def avg(element, compiler, **kw):
    """
    Cast to decimal to get around potential integer overflow error
    """
    proc = compiler.process(element.clauses, **kw)
    if isinstance(list(element.clauses)[0].type, PostgresMoney):  # noqa: RUF015
        return f"{element.name}({PostgresMoney.compile_as_float(proc)})"
    return f"{element.name}({proc})"


@compiles(StdDevFn, Dialects.Postgres)
def stddev(element, compiler, **kw):
    """Returns stdv for clickhouse database and handle empty tables.
    If table is empty, clickhouse returns NaN.
    """
    proc = compiler.process(element.clauses, **kw)
    if isinstance(list(element.clauses)[0].type, PostgresMoney):  # noqa: RUF015
        return f"STDDEV_POP({PostgresMoney.compile_as_float(proc)})"
    return f"STDDEV_POP({proc})"


@compiles(MedianFn, Dialects.Postgres)
def median(elements, compiler, **kwargs):  # pylint: disable=unused-argument
    # Tolerate the optional 4th clause (dimension_col) added by dimensional
    # validations: ``percentile_cont ... WITHIN GROUP`` is an ordered-set
    # aggregate, so it respects the validator's outer GROUP BY and yields one
    # median per dimension without a correlated subquery. Read clauses
    # positionally to avoid the strict 3-value unpack that crashed on 4 clauses.
    clauses = elements.clauses.clauses
    if isinstance(clauses[0].type, PostgresMoney):
        col = compiler.process(clauses[0], **kwargs)
        percentile = format_percentile(clauses[2].value)
        return "percentile_cont(%s) WITHIN GROUP (ORDER BY %s ASC)" % (  # noqa: UP031
            percentile,
            PostgresMoney.compile_as_float(col),
        )
    return MedianFn.default_fn(elements, compiler, **kwargs)
