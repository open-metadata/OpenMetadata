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
Pinecone profiler interface.

Columns are profiled over the records the sampler read. The table-level counts
describe the whole namespace instead: Pinecone reports its record count and
size, and the vector column counts although its values are never read. A
partition or sample query narrows the table, so its row count is then the read's.
"""

from __future__ import annotations

from typing import TYPE_CHECKING, Any

from metadata.generated.schema.entity.data.table import DataType
from metadata.ingestion.source.database.pinecone.utils import is_vector_column
from metadata.profiler.constants import SIZE_IN_BYTES
from metadata.profiler.interface.pandas.profiler_interface import (
    PandasProfilerInterface,
)
from metadata.profiler.metrics.static.row_count import RowCount

if TYPE_CHECKING:
    from metadata.sampler.pandas.pinecone.sampler import PineconeSampler
    from metadata.utils.sqa_like_column import SQALikeColumn

ROW_COUNT = RowCount.name()
NUMERIC_TYPES = frozenset({DataType.INT, DataType.FLOAT})


class PineconeProfilerInterface(PandasProfilerInterface):
    """Profiles a Pinecone namespace."""

    sampler: PineconeSampler

    def _get_column_type_mapping(self) -> list[str]:
        """Pandas types for the table's columns, in order; the empty vector column stays ``object``.

        Metadata values arrive typed from JSON, and records often leave fields out. Casting such
        a column to ``str`` or ``bool`` turns the gaps into ``"nan"`` or ``True`` and hides them
        from the null count, so only numbers are cast, to floats as Pinecone stores them.
        """
        return [
            "float64" if column.dataType in NUMERIC_TYPES and not is_vector_column(column) else "object"
            for column in self.table.columns
        ]

    def get_columns(self) -> list[SQALikeColumn | None]:
        """The columns to profile: every column of the read but the vector, whose values are never read."""
        vector = {column.name.root for column in self.table.columns if is_vector_column(column)}
        return [column for column in super().get_columns() if column and column.name not in vector]

    def _compute_table_metrics(self, metrics, runner, *args, **kwargs) -> dict[str, Any]:
        row = super()._compute_table_metrics(metrics, runner, *args, **kwargs)
        stats = self.sampler.namespace_stats()
        if stats is not None and ROW_COUNT in row and self.sampler.counts_whole_namespace:
            row[ROW_COUNT] = stats.record_count
        return row

    def _get_object_stats(self) -> dict[str, Any]:
        stats = self.sampler.namespace_stats()
        # Pinecone has been seen to report 0 bytes for namespaces holding records; that size is unknown, not empty.
        if stats is None or stats.size_bytes is None or (stats.size_bytes == 0 and stats.record_count > 0):
            return {}
        return {SIZE_IN_BYTES: stats.size_bytes}
