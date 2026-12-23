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
BurstIQ Sampler.

Fetches records from a BurstIQ chain via TQL, converts them to a
pandas DataFrame, and exposes the standard SamplerInterface contract
so that PandasProfilerInterface can be used without any BurstIQ-specific
profiler code.
"""

from collections.abc import Callable
from typing import TYPE_CHECKING, cast

import pandas as pd

from metadata.generated.schema.entity.data.table import DataType
from metadata.generated.schema.type.basic import ProfileSampleType
from metadata.generated.schema.type.staticSamplingConfig import StaticSamplingConfig
from metadata.sampler.config import resolve_static_sampling_config
from metadata.sampler.pandas.sampler import DatalakeSampler
from metadata.utils.datalake.datalake_utils import DatalakeColumnWrapper
from metadata.utils.helpers import is_safe_pandas_query
from metadata.utils.logger import profiler_logger
from metadata.utils.sqa_like_column import SQALikeColumn

if TYPE_CHECKING:
    from metadata.ingestion.source.database.burstiq.client import BurstIQClient

logger = profiler_logger()

_PAGE_SIZE = 5_000

# Bound rows cached when there is no sample or sampling needs a complete partition scan.
_MAX_PROFILE_ROWS = 1_000_000

_NUMERIC_TYPES = {
    DataType.INT,
    DataType.BIGINT,
    DataType.SMALLINT,
    DataType.TINYINT,
    DataType.LONG,
    DataType.FLOAT,
    DataType.DOUBLE,
    DataType.DECIMAL,
    DataType.NUMERIC,
    DataType.NUMBER,
}

_DATETIME_TYPES = {
    DataType.TIMESTAMP,
    DataType.DATETIME,
    DataType.DATE,
    DataType.TIME,
}


class BurstIQSampler(DatalakeSampler):
    """
    Sampler for BurstIQ LifeGraph.

    Fetches records via paginated TQL queries and caches them as DataFrame
    chunks so that PandasProfilerInterface can compute all metrics without
    repeated API calls.
    """

    def __init__(self, *args, **kwargs):
        super().__init__(*args, **kwargs)
        self.client: BurstIQClient = cast("BurstIQClient", self.get_client())  # type: ignore[assignment]

    def get_sampled_dataframe(self, raw_dataset: Callable, static: StaticSamplingConfig) -> Callable:
        """Reuse the TQL sample for unpartitioned static percentages below 100%."""
        configured = self.sample_config.profileSampleConfig
        if (
            configured
            and isinstance(configured.config, StaticSamplingConfig)
            and static.profileSampleType == ProfileSampleType.PERCENTAGE
            and 0 < (static.profileSample or 0) < 100
            and not self.partition_details
        ):
            return raw_dataset
        return super().get_sampled_dataframe(raw_dataset, static)

    def get_dataframes(self, service_connection_config, client, table) -> DatalakeColumnWrapper:
        """Get the dataframes for burstIQ sampler.

        The pandas profiler re-iterates the dataset once per metric. For file
        sources each pass is a cheap streamed read; for BurstIQ each pass is a
        paginated TQL API call, so we fetch all pages once and replay the cached
        frames — matching the pandas assumption that re-iteration is cheap.

        Args:
            service_connection_config: Service connection config
            client: BurstIQ client
            table: Table entity
        Returns:
            DatalakeColumnWrapper: Wrapper containing the columns and dataframes
        """
        chain = self.entity.name.root
        configured = self.sample_config.profileSampleConfig
        scan_partition = (
            self.partition_details is not None
            and not self.sample_query
            and configured is not None
            and isinstance(configured.config, StaticSamplingConfig)
            and configured.config.profileSampleType == ProfileSampleType.PERCENTAGE
            and bool(configured.config.profileSample)
        )
        # A TQL percentage limit can cut off the partition before pandas sees it.
        # ADR:2026-12-23-burstiq-filters-partitions-before-percentage-sampling
        total_limit = _MAX_PROFILE_ROWS if scan_partition else self._compute_total_limit(chain)
        frames: list[pd.DataFrame] = []
        skip = 0
        while True:
            page_size = min(_PAGE_SIZE, total_limit - skip) if total_limit else _PAGE_SIZE
            records = self.client.get_records_by_tql(chain, limit=page_size, skip=skip)
            if not records:
                break
            frames.append(self._cast_dataframe(pd.DataFrame(records)))
            skip += len(records)
            if len(records) < page_size or (total_limit and skip >= total_limit):
                break
        if scan_partition and skip >= _MAX_PROFILE_ROWS and self.client.get_records_by_tql(chain, limit=1, skip=skip):
            raise RuntimeError(
                f"BurstIQ partition scan exceeds the {_MAX_PROFILE_ROWS:,}-row limit for chain '{chain}'. "
                "The full partition could not be sampled."
            )
        if not frames:
            frames.append(pd.DataFrame())

        # BurstIQ omits absent fields per record, so pages carry different columns.
        # Align every page to the union so per-chunk profiler metrics don't KeyError on a
        # column missing from a page and abort to 0/None. Missing cells become NaN, which
        # the metrics count as nulls — matching the fact that those rows have no value.
        all_columns = sorted({col for frame in frames for col in frame.columns})
        frames = [frame.reindex(columns=all_columns) for frame in frames]

        return DatalakeColumnWrapper(
            dataframes=lambda: iter(frames),
            columns=None,
            raw_data=None,
        )

    def get_col_row(
        self,
        df_iterator: Callable,
        columns: list[SQALikeColumn] | None = None,
        sample_query: str | None = None,
    ):
        """Override to filter columns to those present in the DataFrame.
        BurstIQ TQL responses can omit columns that exist in entity metadata."""
        cols = [col.name for col in columns] if columns else None
        if sample_query is not None and not is_safe_pandas_query(sample_query):
            raise RuntimeError(f"Unsafe sample query expression\n\n{sample_query}")
        available: list[str] = []
        rows = []
        for chunk in df_iterator():
            if cols is None:
                cols = chunk.columns.tolist()
            available = [c for c in cols if c in chunk.columns]
            if sample_query is not None:
                chunk = chunk.query(sample_query)  # noqa: PLW2901
            rows.extend(self._fetch_rows(chunk[available])[: self.sample_limit])
            if len(rows) >= (self.sample_limit or 100):
                break
        return available, rows

    def _compute_total_limit(self, chain: str) -> int | None:
        """Compute the total record limit based on the sampling config.

        Uses ``resolve_static_sampling_config`` with ``row_count=None``
        instead of the ``_resolve_sample_config`` cached property to avoid a
        circular dependency: _resolve_sample_config may call
        _get_asset_row_count → raw_dataset() → _compute_total_limit.
        """
        static = resolve_static_sampling_config(self.sample_config.profileSampleConfig)
        if not static or not static.profileSample:
            logger.warning(
                "No profileSample set for chain '%s'; capping profile at %d rows "
                "to bound memory. Set profileSample on the table to profile more.",
                chain,
                _MAX_PROFILE_ROWS,
            )
            return _MAX_PROFILE_ROWS
        if static.profileSampleType == ProfileSampleType.ROWS:
            return int(static.profileSample)
        if static.profileSampleType == ProfileSampleType.PERCENTAGE:
            total = self.client.get_chain_metrics().get(chain, 0)
            return max(1, int(total * static.profileSample / 100))
        return None

    def _cast_dataframe(self, df: pd.DataFrame) -> pd.DataFrame:
        """Cast DataFrame columns to their declared types from OM entity metadata.

        BurstIQ TQL returns all values as raw JSON types — large integers may arrive
        as scientific-notation strings (e.g. "9.87E+08") and mismatched columns may
        contain strings where metadata declares INT. Using errors='coerce' converts
        unparseable values to NaN instead of raising, so the profiler degrades
        gracefully rather than hard-failing.
        """
        if df.empty or not self.entity.columns:  # pyright: ignore[reportAttributeAccessIssue]
            return df
        for col in self.entity.columns:  # pyright: ignore[reportAttributeAccessIssue]
            col_name = col.name.root
            if col_name not in df.columns:
                continue
            if col.dataType in _NUMERIC_TYPES:
                df[col_name] = pd.to_numeric(df[col_name], errors="coerce")
            elif col.dataType in _DATETIME_TYPES:
                df[col_name] = pd.to_datetime(df[col_name], errors="coerce", utc=True)
        return df
