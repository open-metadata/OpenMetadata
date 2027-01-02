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

from sqlalchemy import Integer, Numeric
from sqlalchemy.ext.compiler import compiles
from sqlalchemy.sql.functions import GenericFunction

from metadata.profiler.metrics.core import CACHE
from metadata.profiler.orm.registry import Dialects


class SumFn(GenericFunction):
    name = "SumFn"
    inherit_cache = CACHE


def _is_fractional(element) -> bool:
    """True when the summed values can carry a fractional part.

    The widening casts below exist so integer sums do not overflow; applying
    them to float/decimal values would truncate every value before adding.
    The summed expression carries the column type; SumFn itself stays untyped
    (except LARGEINT) so result conversion is unchanged. Count expressions
    (CASE ... 1 ELSE 0) are Integer-typed and keep the casts.

    Fractional values get a plain SUM rather than a per-dialect scale-preserving
    decimal cast: the right precision and scale differ per dialect, and each
    engine's own SUM already returns the column type's sum.
    """
    clauses = element.clauses.clauses
    type_ = clauses[0].type if clauses else None
    return isinstance(type_, Numeric) and not isinstance(type_, Integer)


@compiles(SumFn)
def _(element, compiler, **kw):
    """Cast to BIGINT to address overflow error from summing 32-bit int in most database dialects, #8430"""
    proc = compiler.process(element.clauses, **kw)
    if _is_fractional(element):
        return f"SUM({proc})"
    return f"SUM(CAST({proc} AS BIGINT))"


@compiles(SumFn, Dialects.Redshift)
def _(element, compiler, **kw):
    """Cast to Decimal to address overflow error from summing 32-bit int in most database dialects"""
    proc = compiler.process(element.clauses, **kw)
    if _is_fractional(element):
        return f"SUM({proc})"
    return f"SUM(CAST({proc} AS Decimal(38,0)))"


@compiles(SumFn, Dialects.Athena)
@compiles(SumFn, Dialects.Trino)
@compiles(SumFn, Dialects.Presto)
def _(element, compiler, **kw):
    """Cast to DECIMAL to address cannot cast nan to bigint.

    Fractional values skip the cast, so a float column holding NaN sums to NaN;
    the profiler's null filter reports that as no value instead of a total.
    """
    proc = compiler.process(element.clauses, **kw)
    if _is_fractional(element):
        return f"COALESCE(SUM({proc}),0)"
    return f"COALESCE(SUM(CAST({proc} AS DECIMAL)),0)"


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
    if _is_fractional(element):
        return f"SUM({proc})"
    return f"SUM(CAST({proc} AS decimal))"


@compiles(SumFn, Dialects.Oracle)
def _(element, compiler, **kw):
    """Oracle casting"""
    proc = compiler.process(element.clauses, **kw)
    return f"SUM(CAST({proc} AS NUMBER))"


@compiles(SumFn, Dialects.Impala)
def _(element, compiler, **kw):
    """Impala casting.  Default BIGINT isn't big enough for some sums"""
    proc = compiler.process(element.clauses, **kw)
    if _is_fractional(element):
        return f"SUM({proc})"
    return f"SUM(CAST({proc} AS DOUBLE))"


@compiles(SumFn, Dialects.IbmDbSa)
@compiles(SumFn, Dialects.Db2)
def _(element, compiler, **kw):
    """Handle the case for DB2 where it requires to type cast the variables"""
    proc = compiler.process(element.clauses, **kw)
    if _is_fractional(element):
        return f"SUM({proc})"
    proc = proc.replace("?", "CAST(? AS INT)")
    return f"SUM(CAST({proc} AS BIGINT))"


@compiles(SumFn, Dialects.Informix)
def _(element, compiler, **kw):
    """Informix"""
    proc = compiler.process(element.clauses, **kw)
    if _is_fractional(element):
        return f"SUM({proc})"
    return f"SUM(CAST({proc} AS DECIMAL(32,4)))"


@compiles(SumFn, Dialects.ClickHouse)
def _(element, compiler, **kw):
    """Handle case where column type is INTEGER but SUM returns a NUMBER"""
    proc = compiler.process(element.clauses, **kw)
    if _is_fractional(element):
        return f"SUM({proc})"
    return f"SUM(accurateCastOrNull({proc},'BIGINT'))"
