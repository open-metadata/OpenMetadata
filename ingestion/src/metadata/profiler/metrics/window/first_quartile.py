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
First Quartile definition
"""
# pylint: disable=duplicate-code

from typing import TYPE_CHECKING, Optional

from sqlalchemy import column

if TYPE_CHECKING:
    from metadata.profiler.processor.runner import PandasRunner

from metadata.generated.schema.configuration.profilerConfiguration import MetricType
from metadata.profiler.metrics.core import StaticMetric, _label
from metadata.profiler.metrics.window.percentille_mixin import PercentilMixin
from metadata.profiler.orm.functions.length import LenFn
from metadata.profiler.orm.registry import is_concatenable, is_quantifiable
from metadata.utils.logger import profiler_logger

logger = profiler_logger()


class FirstQuartile(StaticMetric, PercentilMixin):
    """
    First Quartile Metric

    Given a column, return the first quartile value.

    - For a quantifiable value, return first quartile value
    """

    schema_metric_type = MetricType.firstQuartile

    @classmethod
    def name(cls):
        return MetricType.firstQuartile.value

    @classmethod
    def is_window_metric(cls):
        return True

    @property
    def metric_type(self):
        return float

    @_label
    def fn(self):
        """sqlalchemy function

        Supports optional dimension_col property for GROUP BY correlation.
        Set via: add_props(dimension_col=col.name)(Metrics.firstQuartile.value)
        """
        # Get optional dimension_col property (for dimensionality validation)
        # Expected to be a string column name, not a Column object
        dimension_col = getattr(self, "dimension_col", None)

        if is_quantifiable(self.col.type):
            # col fullname is only needed for MySQL and SQLite
            return self._compute_sqa_fn(
                column(self.col.name, self.col.type),
                self.col.table.name if self.col.table is not None else None,
                0.25,
                dimension_col,
            )

        if is_concatenable(self.col.type):
            return self._compute_sqa_fn(
                LenFn(column(self.col.name, self.col.type)),
                self.col.table.name if self.col.table is not None else None,
                0.25,
                dimension_col,
            )

        logger.debug(f"Don't know how to process type {self.col.type} when computing First Quartile")
        return None

    def df_fn(self, dfs: Optional["PandasRunner"] = None):
        """Dataframe function"""
        if dfs is None:
            return None
        # pylint: disable=import-outside-toplevel
        import pandas as pd

        if is_quantifiable(self.col.type):
            # we can't compute the first quartile unless we have
            # the entire set. Median of Medians could be used
            # though it would required set to be sorted before hand
            try:
                chunks = [chunk_df[self.col.name] for chunk_df in dfs]
                if not chunks:
                    return None
                df = pd.concat(chunks)
            except MemoryError:
                logger.error(
                    "Unable to compute First Quartile for %s due to memory constraints."
                    "We recommend using a smaller sample size or partitioning.",
                    self.col.name,
                )
                return None
            # check if nan
            first_quartile = df.quantile(0.25, interpolation="midpoint")
            return None if pd.isnull(first_quartile) else first_quartile
        logger.debug(f"Don't know how to process type {self.col.type} when computing First Quartile")
        return None
