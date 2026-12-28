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
Table Column Names Metric definition
"""
# pylint: disable=duplicate-code

import csv
from collections.abc import Iterable
from io import StringIO
from typing import TYPE_CHECKING, Optional

import sqlalchemy
from sqlalchemy import inspect, literal
from sqlalchemy.ext.compiler import compiles
from sqlalchemy.sql.functions import FunctionElement

if TYPE_CHECKING:
    from metadata.profiler.processor.runner import PandasRunner

from metadata.generated.schema.configuration.profilerConfiguration import MetricType
from metadata.profiler.metrics.core import CACHE, StaticMetric, _label
from metadata.profiler.orm.registry import Dialects


def serialize_column_names(names: Iterable[str]) -> str:
    """Encode one CSV record, preserving the existing format for simple names."""
    output = StringIO(newline="")
    csv.writer(output).writerow(names)
    return output.getvalue().removesuffix("\r\n")


class ColunNameFn(FunctionElement):
    name = __qualname__
    inherit_cache = CACHE


@compiles(ColunNameFn)
def _(element, compiler, **kw):
    return compiler.process(element.clauses, **kw)


@compiles(ColunNameFn, Dialects.IbmDbSa)
@compiles(ColunNameFn, Dialects.Db2)
def _(element, compiler, **kw):
    """Returns column names for db2 database and handles casting variables.
    If casting is not provided for variables, db2 throws error.
    """
    proc = compiler.process(element.clauses, **kw)
    return f"CAST({proc} AS VARCHAR)"


@compiles(ColunNameFn, Dialects.Informix)
def _(element, compiler, **kw):
    """Informix JDBC accepts typed parameters in SELECT projections.

    Bypass the compiler's projection inlining with an explicit cast so column
    names remain bound data. Use the maximum LVARCHAR length for wide tables.
    """
    kw["within_columns_clause"] = False
    proc = compiler.process(element.clauses, **kw)
    return f"CAST({proc} AS LVARCHAR(32739))"


class ColumnNames(StaticMetric):
    """
    COLUMN_NAMES Metric

    Returns all column names in the table

    This Metric needs to be initialised passing the Table
    information:
    add_props(table=table)(Metrics.columnNames.value)
    """

    schema_metric_type = MetricType.columnNames

    table: type

    @classmethod
    def name(cls):
        return MetricType.columnNames.value

    @classmethod
    def is_col_metric(cls) -> bool:
        """
        Mark the class as a Table Metric
        """
        return False

    @property
    def metric_type(self):
        return list

    @_label
    def fn(self):
        if not hasattr(self, "table"):
            raise AttributeError("Column Names requires a table to be set: add_props(table=...)(Metrics.columnNames)")

        col_names = serialize_column_names(col.name for col in inspect(self.table).c)
        return ColunNameFn(literal(col_names, type_=sqlalchemy.types.String))

    def df_fn(self, dfs: Optional["PandasRunner"] = None):
        if dfs is None:
            return None

        frame = next(dfs(), None)
        return frame.columns.values.tolist() if frame is not None else None
