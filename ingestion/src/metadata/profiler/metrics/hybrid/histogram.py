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
Histogram Metric definition
"""

import math
from typing import TYPE_CHECKING, Any, Optional

from sqlalchemy import and_, case, func
from sqlalchemy.orm import Session

if TYPE_CHECKING:
    from metadata.profiler.processor.runner import PandasRunner

from metadata.generated.schema.configuration.profilerConfiguration import MetricType
from metadata.profiler.metrics.composed.iqr import InterQuartileRange
from metadata.profiler.metrics.core import HybridMetric, metric_number, resolve_sample_column
from metadata.profiler.metrics.static.count import Count
from metadata.profiler.metrics.static.max import Max
from metadata.profiler.metrics.static.min import Min
from metadata.profiler.orm.functions.length import LenFn
from metadata.profiler.orm.registry import (
    is_concatenable,
    is_quantifiable,
    is_value_non_numeric,
)
from metadata.utils.helpers import format_large_string_numbers
from metadata.utils.logger import profiler_logger

logger = profiler_logger()


# pylint: disable=too-many-locals
class Histogram(HybridMetric):
    """
    Histogram Metric

    Given a quantifiable column, return its histogram as a dict of
    bin boundaries and frequencies.

    The bins are computed with the Freedman-Diaconis rule, falling back
    to Sturges' rule (and capped at 100 bins) when needed.
    """

    schema_metric_type = MetricType.histogram

    @classmethod
    def name(cls):
        return MetricType.histogram.value

    @property
    def metric_type(self):
        return dict

    @staticmethod
    def _get_bin_width(iqr: float, row_count: float) -> float | int:
        """
        Compute the bin width for the histogram using Freedman-Diaconis rule
        """
        if iqr == 0:
            return 1
        return 2 * iqr * row_count ** (-1 / 3)

    @staticmethod
    def _get_res(res: dict[str, Any]):
        # get the metric need for the freedman-diaconis rule
        res_iqr = res.get(InterQuartileRange.name())
        res_row_count = res.get(Count.name())
        res_min = res.get(Min.name())
        res_max = res.get(Max.name())

        if any(var is None for var in [res_row_count, res_min, res_max]):
            return None

        return (
            float(res_iqr) if res_iqr is not None else res_iqr,
            float(res_row_count),
            metric_number(res_min),
            metric_number(res_max),
        )

    @staticmethod
    def _format_bin_labels(lower_bin: float | int, upper_bin: float | int | None = None) -> str:
        """format bin labels

        Args:
            lower_bin: lower bin
            upper_bin: upper bin. Defaults to None.

        Returns:
            str: formatted bin labels
        """
        if lower_bin is None:
            formatted_lower_bin = "null"
        else:
            formatted_lower_bin = format_large_string_numbers(lower_bin)
        if upper_bin is None:
            return f"{formatted_lower_bin} and up"
        return f"{formatted_lower_bin} to {format_large_string_numbers(upper_bin)}"

    def _get_bins(self, res_iqr: float | None, res_row_count: float, res_min: int | float, res_max: int | float):
        """Get the number of bins and the width of each bin.
        We'll first use the Freedman-Diaconis rule to compute the number of bins.
        If the number of bins is greater than 100, we'll fall back to Sturge's rule. If the number of bins
        is still greater than 100, we'll default to 100 bins.

        Args:
            res_iqr (float): IQR (first quartile - third quartile)
            res_row_count (float): number of rows
            res_min (int | float): minimum value
            res_max (int | float): maximum value
        """
        max_bin_count = 100
        span = res_max - res_min
        if res_iqr is not None:
            bin_width = self._get_bin_width(res_iqr, res_row_count)
            num_bins = math.ceil(span / bin_width)
            if num_bins <= max_bin_count:
                return num_bins, bin_width

        num_bins = min(math.ceil(math.log2(res_row_count) + 1), max_bin_count)
        return num_bins, span / num_bins

    def _bin_bounds(self, res: dict[str, Any]) -> list[int | float]:
        results = self._get_res(res)
        if not results:
            return []
        res_iqr, res_row_count, res_min, res_max = results
        num_bins, bin_width = self._get_bins(res_iqr, res_row_count, res_min, res_max)
        if isinstance(res_min, int) and isinstance(res_max, int) and max(abs(res_min), abs(res_max)) >= 2**53:
            # For integer data a left-inclusive edge starts at the next integer.
            # Round the offset before adding it to a minimum outside float precision.
            return [res_min + math.ceil(i * bin_width) for i in range(num_bins)]
        return [res_min + i * bin_width for i in range(num_bins)]

    def fn(
        self,
        sample: type | None,
        res: dict[str, Any],
        session: Session | None = None,
    ):
        """
        Build the histogram query
        """

        if not session:
            raise AttributeError("We are missing the session attribute to compute the Histogram.")
        if self.col is None:
            raise AttributeError("We are missing the column attribute to compute the Histogram.")

        if not is_quantifiable(self.col.type) or (
            is_value_non_numeric(res.get(Min.name())) or is_value_non_numeric(res.get(Max.name()))
        ):
            return None

        bins = self._bin_bounds(res)
        if not bins:
            return None

        resolved_col = resolve_sample_column(sample, self.col)
        if is_concatenable(self.col.type):
            col = LenFn(resolved_col)
        else:
            col = resolved_col  # type: ignore

        case_stmts = []
        for i, lower in enumerate(bins):
            upper = bins[i + 1] if i + 1 < len(bins) else None
            condition = and_(col >= lower, col < upper) if upper is not None else col >= lower
            case_stmts.append(func.count(case((condition, col))).label(self._format_bin_labels(lower, upper)))

        rows = session.query(*case_stmts).select_from(sample).first()

        if rows:
            return {"boundaries": list(rows._mapping.keys()), "frequencies": list(rows)}
        return None

    def df_fn(
        self,
        res: dict[str, Any],
        dfs: Optional["PandasRunner"] = None,
    ):
        """_summary_

        Args:
            res (Dict[str, Any]): dictionnary of columns values
            dfs (Optional[PandasRunner]): list of dataframes

        Returns:
            Dict
        """
        # pylint: disable=import-outside-toplevel
        import numpy as np

        if self.col is None or not is_quantifiable(self.col.type):
            return None

        bins = self._bin_bounds(res)
        if not bins or dfs is None:
            return None

        bins_label = [
            self._format_bin_labels(lower, bins[i + 1] if i + 1 < len(bins) else None) for i, lower in enumerate(bins)
        ]
        frequencies = np.zeros(len(bins), dtype=np.int64)
        edges = np.asarray(bins)
        for df in dfs:
            values = df[self.col.name].dropna().to_numpy()
            # NumPy promotes mixed int64 and uint64 comparisons to float64.
            use_unsigned = values.dtype == np.uint64 and edges.dtype == np.int64 and bins[0] >= 0
            chunk_edges = edges.astype(np.uint64) if use_unsigned else edges
            # Searching lower bounds avoids appending infinity, which would
            # coerce integer edges to floats. Index zero is below the minimum.
            indices = np.searchsorted(chunk_edges, values, side="right")
            frequencies += np.bincount(indices, minlength=len(bins) + 1)[1:]

        return {"boundaries": bins_label, "frequencies": frequencies.tolist()}
