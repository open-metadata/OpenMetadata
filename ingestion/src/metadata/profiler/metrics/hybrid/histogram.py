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
from typing import TYPE_CHECKING, Any, Optional, cast

from sqlalchemy import and_, case, column, func
from sqlalchemy.orm import Session

if TYPE_CHECKING:
    from metadata.profiler.processor.runner import PandasRunner

from metadata.generated.schema.configuration.profilerConfiguration import MetricType
from metadata.profiler.metrics.composed.iqr import InterQuartileRange
from metadata.profiler.metrics.core import HybridMetric
from metadata.profiler.metrics.static.count import Count
from metadata.profiler.metrics.static.max import Max
from metadata.profiler.metrics.static.max_length import MaxLength
from metadata.profiler.metrics.static.min import Min
from metadata.profiler.metrics.static.min_length import MinLength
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

    Return a histogram of numeric values or string lengths as a dict
    of bin boundaries and frequencies.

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

    def _get_res(self, res: dict[str, Any]):
        # get the metric need for the freedman-diaconis rule
        res_iqr = res.get(InterQuartileRange.name())
        res_row_count = res.get(Count.name())
        res_min = res.get(Min.name())
        res_max = res.get(Max.name())

        if self.col is not None and is_concatenable(self.col.type):
            if res_min is None or res_max is None:
                res_min = res.get(MinLength.name())
                res_max = res.get(MaxLength.name())
            if res_min == res_max:
                return None

        if any(var is None for var in [res_row_count, res_min, res_max]):
            return None
        if is_value_non_numeric(res_min) or is_value_non_numeric(res_max):
            return None

        return (
            float(res_iqr) if res_iqr is not None else res_iqr,
            float(res_row_count),
            float(res_min),
            float(res_max),
        )  # Decimal to float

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

    def _get_bins(self, res_iqr: float, res_row_count: float, res_min: float, res_max: float):
        """Get the number of bins and the width of each bin.
        We'll first use the Freedman-Diaconis rule to compute the number of bins.
        If the number of bins is greater than 100, we'll fall back to Sturge's rule. If the number of bins
        is still greater than 100, we'll default to 100 bins.

        Args:
            res_iqr (float): IQR (first quartile - third quartile)
            res_row_count (float): number of rows
            res_min (float): minimum value
            res_max (float): maximum value
        """
        # preinint num_bins over 100.  On the normal path freedman-diaconis will readjust according to the algorithm
        # when we must fallback to sturges rule due to res_iqr being None, then num_bins will be readjusted.
        max_bin_count = 100
        if res_iqr is not None:
            # freedman-diaconis rule
            bin_width = self._get_bin_width(float(res_iqr), res_row_count)  # type: ignore
            num_bins = math.ceil((res_max - res_min) / bin_width)  # type: ignore
        # sturge's rule
        if res_iqr is None or num_bins > max_bin_count:
            num_bins = int(math.ceil(math.log2(res_row_count) + 1))  # noqa: RUF046
            bin_width = (res_max - res_min) / num_bins

        # fallback to max_bin_count bins
        if num_bins > max_bin_count:
            num_bins = max_bin_count
            bin_width = (res_max - res_min) / num_bins

        return num_bins, bin_width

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

        if self.col is None or not (is_quantifiable(self.col.type) or is_concatenable(self.col.type)):
            return None

        # get the metric need for the freedman-diaconis rule
        results = self._get_res(res)
        if not results:
            return None
        res_iqr, res_row_count, res_min, res_max = results

        num_bins, bin_width = self._get_bins(res_iqr, res_row_count, res_min, res_max)

        if num_bins == 0:
            return None

        # set starting and ending bin bounds for the first bin
        starting_bin_bound = res_min
        res_min = cast(float | int, res_min)  # satisfy mypy  # noqa: TC006
        ending_bin_bound = res_min + bin_width

        if is_concatenable(self.col.type):
            col = LenFn(column(self.col.name, self.col.type))
        else:
            col = column(self.col.name, self.col.type)  # type: ignore

        case_stmts = []
        for bin_num in range(num_bins):
            if bin_num < num_bins - 1:
                condition = and_(col >= starting_bin_bound, col < ending_bin_bound)
            else:
                # for the last bin we won't add the upper bound
                condition = and_(col >= starting_bin_bound)
                case_stmts.append(func.count(case((condition, col))).label(self._format_bin_labels(starting_bin_bound)))
                continue

            case_stmts.append(
                func.count(case((condition, col))).label(
                    self._format_bin_labels(
                        starting_bin_bound,
                        ending_bin_bound,
                    )
                )
            )
            starting_bin_bound = ending_bin_bound
            ending_bin_bound += bin_width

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
        import pandas as pd

        if self.col is None or not (is_quantifiable(self.col.type) or is_concatenable(self.col.type)):
            return None

        # get the metric need for the freedman-diaconis rule
        results = self._get_res(res)
        if not results:
            return None
        res_iqr, res_row_count, res_min, res_max = results

        num_bins, bin_width = self._get_bins(res_iqr, res_row_count, res_min, res_max)

        if num_bins == 0:
            return None

        bins = list(np.arange(num_bins) * bin_width + res_min)
        bins_label = [
            self._format_bin_labels(bins[i], bins[i + 1]) if i < len(bins) - 1 else self._format_bin_labels(bins[i])
            for i in range(len(bins))
        ]

        bins.append(np.inf)  # add the last bin

        frequencies = np.zeros(num_bins, dtype=int)

        if dfs is None:
            return None

        for df in dfs:
            values = df[self.col.name]
            if is_concatenable(self.col.type):
                values = values.dropna().astype(str).str.len()
            frequencies += (
                pd.cut(values, bins, right=False).value_counts(sort=False).to_numpy()
            )  # right boundary is exclusive

        if frequencies.size > 0:  # pyright: ignore[reportAttributeAccessIssue]
            return {"boundaries": bins_label, "frequencies": frequencies.tolist()}
        return None
