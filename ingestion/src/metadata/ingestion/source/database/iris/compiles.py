#  Copyright 2025 OpenMetadata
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
SQL compilation the IRIS connector needs for OpenMetadata's profiler and data-quality expressions.

IRIS 2026.3 refuses COALESCE(<expr>, ?) when the second argument is an untyped bound parameter
(SQLCODE -378, "Datatype mismatch, explicit CAST is required"); 2026.1 accepts it. OpenMetadata's null count
(`coalesce(SUM(...), 0)`) and between-bounds checker (`coalesce(sum(...), literal(0))`) generate exactly that, and
the profiler computes all of a column's static metrics in one query, so the column lost all of them.

For the IRIS dialect only, COALESCE is compiled with its bound values written as literals: the same SQL, a constant
in place of `?`. Removable when IRIS accepts the parameter again.
The profiler's median has no IRIS form in OpenMetadata, so it is compiled here too, for the IRIS dialect only.
Imported by service_spec.py so that it is registered whenever the connector is used.
"""

from sqlalchemy.exc import CompileError
from sqlalchemy.ext.compiler import compiles
from sqlalchemy.sql.elements import BindParameter
from sqlalchemy.sql.functions import coalesce

from metadata.profiler.orm.functions.median import MedianFn

IRIS_DIALECT = "iris"


@compiles(coalesce, IRIS_DIALECT)
def compile_coalesce(element, compiler, **kw):
    """COALESCE with literal constants instead of bound parameters (IRIS 2026.3, SQLCODE -378)."""
    literal_kw = {**kw, "literal_binds": True}
    arguments = [
        compiler.process(clause, **(literal_kw if isinstance(clause, BindParameter) else kw))
        for clause in element.clauses
    ]
    return f"COALESCE({', '.join(arguments)})"


@compiles(MedianFn, IRIS_DIALECT)
def compile_median(elements, compiler, **kwargs):
    """
    IRIS median: the MySQL window form, adapted. IRIS has no percentile function (SQLCODE -359), ROUND needs two
    arguments, an unqualified table name resolves in SQLUser, and a bare column name inside the scalar subquery
    binds to the outer row. So the subquery reads the FROM element of the enclosing query (the schema-qualified
    table, or the sample when the profile is sampled), aliases the inner value and leaves NULLs out. The target row
    is ROUND(percentile * count) counted from 1, and not below 1, so a single value is its own median and quartiles.
    No upper clamp is needed: for a percentile of 1 or less the target never exceeds the count.
    """
    if len(elements.clauses.clauses) > 3:
        raise CompileError("The dimensional (GROUP BY) median is not supported on IRIS")
    col = compiler.process(elements.clauses.clauses[0], **kwargs)
    table = elements.clauses.clauses[1].value
    percentile = elements.clauses.clauses[2].value

    froms = list(compiler.stack[-1].get("correlate_froms", ())) if compiler.stack else []
    source = next((f for f in froms if getattr(f, "name", None) == table), froms[0] if len(froms) == 1 else None)
    if source is None:
        raise CompileError(f"IRIS median: cannot tell which table to read for {table}")
    if getattr(source, "schema", None):
        from_clause = compiler.preparer.format_table(source)
    else:
        from_clause = compiler.preparer.quote(source.name)
    return (
        f"(SELECT temp.median_value FROM (SELECT {col} AS median_value, "
        f"ROW_NUMBER() OVER (ORDER BY {col}) AS row_num, COUNT(*) OVER () AS total_count "
        f"FROM {from_clause} WHERE {col} IS NOT NULL) temp "
        f"WHERE temp.row_num = CASE WHEN ROUND({percentile} * temp.total_count, 0) < 1 THEN 1 "
        f"ELSE ROUND({percentile} * temp.total_count, 0) END)"
    )
