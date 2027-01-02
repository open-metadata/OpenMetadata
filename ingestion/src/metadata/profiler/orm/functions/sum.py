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
Define Sum function
"""

from sqlalchemy import Integer, cast
from sqlalchemy.ext.compiler import compiles
from sqlalchemy.sql.elements import BindParameter, ClauseElement
from sqlalchemy.sql.functions import GenericFunction
from sqlalchemy.sql.visitors import replacement_traverse

from metadata.profiler.metrics.core import CACHE
from metadata.profiler.orm.registry import Dialects, is_integer


class SumFn(GenericFunction):
    name = "SumFn"
    inherit_cache = CACHE


@compiles(SumFn)
def _(element, compiler, **kw):
    """Cast to BIGINT to address overflow error from summing 32-bit int in most database dialects, #8430"""
    proc = compiler.process(element.clauses, **kw)
    return f"SUM(CAST({proc} AS BIGINT))"


@compiles(SumFn, Dialects.Redshift)
def _(element, compiler, **kw):
    """Widen integer sums beyond BIGINT while preserving fractional inputs at their native scale."""
    proc = compiler.process(element.clauses, **kw)
    if is_integer(element.clauses.clauses[0].type):
        proc = f"CAST({proc} AS Decimal(38,0))"
    return f"SUM({proc})"


@compiles(SumFn, Dialects.Athena)
@compiles(SumFn, Dialects.Trino)
@compiles(SumFn, Dialects.Presto)
def _(element, compiler, **kw):
    """Widen integers to avoid overflow without rounding fractional inputs to scale zero."""
    proc = compiler.process(element.clauses, **kw)
    if is_integer(element.clauses.clauses[0].type):
        proc = f"CAST({proc} AS DECIMAL(38,0))"
    return f"COALESCE(SUM({proc}),0)"


@compiles(SumFn, Dialects.BigQuery)
@compiles(SumFn, Dialects.Postgres)
@compiles(SumFn, Dialects.Cockroach)
def _(element, compiler, **kw):
    """Handle case where column type is INTEGER but SUM returns a NUMBER"""
    proc = compiler.process(element.clauses, **kw)
    return f"SUM(CAST({proc} AS NUMERIC))"


@compiles(SumFn, Dialects.Exasol)
def _(element, compiler, **kw):
    """Exasol has no 32-bit integers to overflow, and a BIGINT cast would round DECIMAL and DOUBLE values"""
    proc = compiler.process(element.clauses, **kw)
    return f"SUM({proc})"


@compiles(SumFn, Dialects.MySQL)
def _(element, compiler, **kw):
    """MySQL widens integer sums to DECIMAL natively, preserving signed and unsigned values."""
    proc = compiler.process(element.clauses, **kw)
    return f"SUM({proc})"


@compiles(SumFn, Dialects.Snowflake)
@compiles(SumFn, Dialects.Vertica)
def _(element, compiler, **kw):
    """These database types have all int types as alias for int64 so don't need a cast"""
    proc = compiler.process(element.clauses, **kw)
    return f"SUM({proc})"


@compiles(SumFn, Dialects.Doris)
def _(element, compiler, **kw):
    """Doris widens integer sums natively; casting to BIGINT overflows 128-bit LARGEINT values."""
    proc = compiler.process(element.clauses, **kw)
    return f"SUM({proc})"


@compiles(SumFn, Dialects.MSSQL)
def _(element, compiler, **kw):
    """MSSQL SUM on an int column overflows past int range, so cast to decimal"""
    proc = compiler.process(element.clauses, **kw)
    return f"SUM(CAST({proc} AS decimal))"


@compiles(SumFn, Dialects.Oracle)
def _(element, compiler, **kw):
    """Oracle casting"""
    proc = compiler.process(element.clauses, **kw)
    return f"SUM(CAST({proc} AS NUMBER))"


@compiles(SumFn, Dialects.Impala)
def _(element, compiler, **kw):
    """Widen integer sums beyond BIGINT without rounding inputs above 2**53."""
    proc = compiler.process(element.clauses, **kw)
    cast_type = "DECIMAL(38,0)" if is_integer(element.clauses.clauses[0].type) else "DOUBLE"
    return f"SUM(CAST({proc} AS {cast_type}))"


def _cast_db2_integer_bind(element: ClauseElement, **kw: object) -> ClauseElement | None:
    if isinstance(element, BindParameter) and isinstance(element.type, Integer) and not element.expanding:
        return cast(element, element.type)
    return None


@compiles(SumFn, Dialects.IbmDbSa)
@compiles(SumFn, Dialects.Db2)
def _(element, compiler, **kw):
    """DB2 needs explicit types for parameter markers in CASE results."""
    clauses = element.clauses
    if not kw.get("literal_binds"):
        clauses = replacement_traverse(clauses, {}, _cast_db2_integer_bind)
    proc = compiler.process(clauses, **kw)
    return f"SUM(CAST({proc} AS BIGINT))"


@compiles(SumFn, Dialects.Informix)
def _(element, compiler, **kw):
    """Let Informix sum the original values so a fixed scale doesn't round each input."""
    proc = compiler.process(element.clauses, **kw)
    return f"SUM({proc})"


@compiles(SumFn, Dialects.ClickHouse)
def _(element, compiler, **kw):
    """Handle case where column type is INTEGER but SUM returns a NUMBER"""
    proc = compiler.process(element.clauses, **kw)
    return f"SUM(accurateCastOrNull({proc},'BIGINT'))"
