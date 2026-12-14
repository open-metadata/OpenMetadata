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
Pinecone sampler.

Reads a bounded number of a namespace's records, metadata only, into a pandas
DataFrame so that PandasProfilerInterface can profile its columns. Reading
records consumes Pinecone read units, so the read is capped and sized by the
profiler's sampling settings; the namespace's own record count comes from
Pinecone rather than from the records read.
"""

from __future__ import annotations

import math
from functools import cached_property
from typing import TYPE_CHECKING, cast

import pandas as pd

from metadata.generated.schema.entity.data.table import ColumnName, Table, TableData
from metadata.generated.schema.type.basic import ProfileSampleType
from metadata.generated.schema.type.staticSamplingConfig import StaticSamplingConfig
from metadata.ingestion.source.database.pinecone.utils import index_and_namespace, is_vector_column
from metadata.sampler.config import resolve_static_sampling_config
from metadata.sampler.pandas.sampler import DatalakeSampler
from metadata.utils.constants import SAMPLE_DATA_DEFAULT_COUNT
from metadata.utils.datalake.datalake_utils import DatalakeColumnWrapper
from metadata.utils.logger import profiler_logger
from metadata.utils.sqa_like_column import SQALikeColumn

if TYPE_CHECKING:
    from collections.abc import Callable

    from metadata.ingestion.source.database.pinecone.client import PineconeClient
    from metadata.ingestion.source.database.pinecone.models import (
        IndexDescription,
        NamespaceStats,
        PineconeRecord,
    )

logger = profiler_logger()

# ADR:2026-12-08-pinecone-profiles-a-bounded-read-and-counts-from-namespace-statistics
DEFAULT_PROFILE_RECORDS = 10_000
MAX_PROFILE_RECORDS = 100_000


class PineconeSampler(DatalakeSampler):
    """Profiles a Pinecone namespace from a bounded read of its records' metadata."""

    def __init__(self, *args, **kwargs):
        super().__init__(*args, **kwargs)
        self.client: PineconeClient = self.get_client()  # type: ignore[assignment]
        self._namespace_stats: NamespaceStats | None = None
        # Set once Pinecone was asked, so a namespace it no longer has is not asked about again.
        self._namespace_described = False

    @property
    def namespace_table(self) -> Table:
        """Pinecone samplers are only ever handed namespace tables."""
        return cast("Table", self.entity)

    def locate(self) -> tuple[IndexDescription, str]:
        index_name, namespace = index_and_namespace(self.namespace_table)
        return self.client.describe_index(index_name), namespace

    def namespace_stats(self) -> NamespaceStats | None:
        """The namespace's record count and size, as Pinecone reports them."""
        if not self._namespace_described:
            index, namespace = self.locate()
            self._namespace_stats = self.client.describe_namespace(index, namespace)
            self._namespace_described = True
        return self._namespace_stats

    def _get_asset_row_count(self) -> int:
        stats = self.namespace_stats()
        self._row_count = stats.record_count if stats else 0
        return self._row_count

    def profile_limit(self) -> int:
        """Records to read for profiling: the configured sample (static or dynamic), else a default.

        Never more than the cap, nor than one sample of the index can hold.
        """
        static = resolve_static_sampling_config(
            self.sample_config.profileSampleConfig, row_count=self._get_asset_row_count()
        )
        if not static or not static.profileSample:
            limit = DEFAULT_PROFILE_RECORDS
        elif static.profileSampleType == ProfileSampleType.PERCENTAGE:
            limit = math.ceil(self._get_asset_row_count() * static.profileSample / 100)
        else:
            limit = int(static.profileSample)
        limit = max(1, min(limit, MAX_PROFILE_RECORDS))
        index, _ = self.locate()
        most = self.client.max_sample_size(index)
        return limit if most is None else min(limit, most)

    @cached_property
    def _resolve_sample_config(self) -> StaticSamplingConfig | None:
        """The sample actually read, in rows, or None when the read covers the whole namespace.

        The read is sized from the configured sample, a default and caps, so the configured amount
        does not describe it. Table profiles and data quality results report this.
        """
        read = self.profile_limit()
        self._sample_config = (
            StaticSamplingConfig(profileSample=read, profileSampleType=ProfileSampleType.ROWS)
            if read < self._get_asset_row_count()
            else None
        )
        return self._sample_config

    def frame(self, records: list[PineconeRecord]) -> pd.DataFrame:
        """The records as rows over every column of the table, in its order.

        The profiler pairs columns with their types by position, and table-shape data quality
        tests count the frame's columns, so the vector column is there too, empty: its values are
        never read. ``get_columns`` leaves it out of column metrics and sample data.
        """
        return pd.DataFrame.from_records([record.as_row() for record in records]).reindex(
            columns=[column.name.root for column in self.namespace_table.columns]
        )

    def get_dataframes(self, service_connection_config, client, table) -> DatalakeColumnWrapper:
        # Resolved here so the table profile records the sample this read is.
        self._sample_config = self._resolve_sample_config
        return DatalakeColumnWrapper(dataframes=lambda: iter([self._records_frame]), columns=None, raw_data=None)

    @cached_property
    def _records_frame(self) -> pd.DataFrame:
        """The records, read once and only when first iterated: a suite of row-count tests never needs them."""
        index, namespace = self.locate()
        limit = self.profile_limit()
        frame = self.frame(self.client.sample_records(index, namespace, limit))
        logger.info("Read %d of up to %d records of namespace [%s] to profile it", len(frame), limit, namespace)
        return frame

    @property
    def counts_whole_namespace(self) -> bool:
        """Whether the table is the whole namespace, so Pinecone's record count is its row count.

        A partition or sample query keeps only some of the records, which only the read can count.
        """
        return not (self.sample_query or self.partition_details)

    @property
    def applies_sampling(self) -> bool:
        """A read smaller than the namespace is a sample, whatever the settings say.

        The data quality evaluation scope reads this to report what a verdict was measured on.
        """
        return bool(self.sample_query) or self._resolve_sample_config is not None

    def get_dataset(self, **__) -> Callable:
        """The read is already sized by the sampling settings, so it is only filtered: by a sample query, else a partition."""
        if self.sample_query:
            return self._rdn_sample_from_user_query()
        if self.partition_details:
            return self._partitioned_table()
        return self.raw_dataset

    def get_columns(self) -> list[SQALikeColumn | None]:
        return [
            SQALikeColumn(name=column.name.root, type=column.dataType)
            for column in self.namespace_table.columns
            if not is_vector_column(column)
        ]

    def fetch_sample_data(self, columns: list[SQALikeColumn] | None = None) -> TableData:
        """Sample data needs only a few records, not the whole profiling read, unless a sample query filters it."""
        if self.sample_query:
            return self._fetch_sample_data_from_user_query()
        index, namespace = self.locate()
        records = self.client.sample_records(index, namespace, self.sample_limit or SAMPLE_DATA_DEFAULT_COUNT)
        frame = self.frame(records)
        wanted = [column for column in columns or self.get_columns() if column and column.name in frame.columns]
        cols, rows = self.get_col_row(df_iterator=lambda: iter([frame]), columns=wanted or None)
        return TableData(columns=[ColumnName(col) for col in cols or []], rows=rows)
