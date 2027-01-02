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
Cardinality Distribution Metric definition
"""

from typing import TYPE_CHECKING, Any, Optional

from sqlalchemy import case, desc, func, or_
from sqlalchemy.orm import Session

if TYPE_CHECKING:
    from metadata.profiler.processor.runner import PandasRunner

from metadata.generated.schema.configuration.profilerConfiguration import MetricType
from metadata.profiler.metrics.core import HybridMetric, resolve_sample_column
from metadata.profiler.metrics.static.count import Count
from metadata.profiler.metrics.static.distinct_count import DistinctCount
from metadata.profiler.metrics.static.sum import Sum
from metadata.profiler.metrics.window.value_rank import ValueRank
from metadata.profiler.orm.functions.value_rank import ValueRankFn
from metadata.profiler.orm.registry import is_concatenable, is_enum
from metadata.utils.logger import profiler_logger

logger = profiler_logger()


class CardinalityDistribution(HybridMetric):
    """
    CARDINALITY_DISTRIBUTION Metric

    Given a column, return every category for a bounded low-cardinality domain.
    Larger domains show top categories with an "Others" bucket. Only works for
    concatenable types (strings, enums).
    """

    schema_metric_type = MetricType.cardinalityDistribution

    threshold_percentage: float = 0.02  # 2% threshold for "Others" bucket
    min_buckets: int = 5  # Minimum number of top categories to show
    max_exact_categories: int = 20  # Keep complete domains bounded in stored profiles

    @classmethod
    def name(cls):
        return MetricType.cardinalityDistribution.value

    @property
    def metric_type(self):
        return dict

    def fn(
        self,
        sample: type | None,
        res: dict[str, Any],
        session: Session | None = None,
    ) -> dict[str, Any] | None:
        """
        Build the Cardinality Distribution metric query
        """
        if not session or self.col is None:
            raise AttributeError(
                f"We are missing the {'session' if not session else 'column'} attribute to compute the CardinalityDistribution."
            )

        if not (is_concatenable(self.col.type) or is_enum(self.col.type)):
            logger.debug(
                f"CardinalityDistribution not applicable for {self.col.name} because type {self.col.type} is not supported."
            )
            return None

        # Get total count from other metrics if available, otherwise compute it
        total_count = res.get(Count.name())
        distinct_count = res.get(DistinctCount.name())

        if not total_count or total_count == 0:
            return None

        if total_count == distinct_count:
            logger.debug(f"CardinalityDistribution not applicable for {self.col.name} because all values are distinct.")
            return {"allValuesUnique": True}

        col = resolve_sample_column(sample, self.col)
        threshold = self._category_threshold(total_count, distinct_count)

        # Build a cross-database compatible query using CTEs
        # Step 1: Get value counts and ranks
        value_counts_cte = (
            session.query(  # type: ignore
                col.label("category"),
                func.count(col).label("category_count"),
                ValueRankFn(col).label(ValueRank.name()),
            )
            .select_from(sample)
            .where(col != None)  # noqa: E711
            .group_by(col)
            .cte("value_counts")
        )

        # step 2: Get categories
        categories = session.query(  # type: ignore
            case(
                (
                    or_(
                        value_counts_cte.c["category_count"] >= threshold,
                        value_counts_cte.c["valueRank"] <= self.min_buckets,
                    ),
                    value_counts_cte.c["category"],
                ),
                else_="Others",
            ).label("category"),
            value_counts_cte.c["category_count"],
        ).cte("categories")

        # Step 3: Final aggregation with simple GROUP BY
        rows = (
            session.query(
                categories.c["category"],
                Sum(categories.c["category_count"]).fn(),
            )
            .select_from(categories)
            .group_by(categories.c["category"])
            .order_by(desc("sum"))
        ).all()

        if rows:
            return {
                "categories": [row[0] for row in rows],
                "counts": [int(row[1]) for row in rows],
                "percentages": [round((row[1] / total_count) * 100, 2) for row in rows],
            }
        return None

    def df_fn(self, res: dict[str, Any], dfs: Optional["PandasRunner"] = None):
        """
        Pandas implementation for dataframes
        """
        # pylint: disable=import-outside-toplevel
        import pandas as pd

        if self.col is None:
            return None

        if not (is_concatenable(self.col.type) or is_enum(self.col.type)):
            logger.debug(
                f"CardinalityDistribution not applicable for {self.col.name} because type {self.col.type} is not supported."
            )
            return None

        # Get total count and distinct count from other metrics
        total_count = res.get(Count.name())
        distinct_count = res.get(DistinctCount.name())

        if not total_count or total_count == 0:
            return None

        if total_count == distinct_count:
            logger.debug(f"CardinalityDistribution not applicable for {self.col.name} because all values are distinct.")
            return {"allValuesUnique": True}

        try:
            if dfs is None:
                return None

            threshold = self._category_threshold(total_count, distinct_count)

            combined_value_counts = pd.Series(dtype="object")

            for df in dfs:
                df_value_counts = df[self.col.name].value_counts()
                combined_value_counts = combined_value_counts.add(df_value_counts, fill_value=0)

            # Adding chunk counts reindexes to the sorted union of category
            # names, so restore count order before picking the top categories.
            combined_value_counts = combined_value_counts.sort_values(ascending=False, kind="mergesort")

            top_categories = {}
            others_count = 0

            top_n_categories = set(combined_value_counts.head(self.min_buckets).index)

            for category, count in combined_value_counts.items():
                if category in top_n_categories or count >= threshold:
                    top_categories[category] = count
                else:
                    others_count += count

            categories = []
            counts = []
            percentages = []

            for category, count in top_categories.items():
                categories.append(str(category))
                counts.append(int(count))
                percentages.append(round((count / total_count) * 100, 2))

            if others_count > 0:
                categories.append("Others")
                counts.append(int(others_count))
                percentages.append(round((others_count / total_count) * 100, 2))

            return {  # noqa: TRY300
                "categories": categories,
                "counts": counts,
                "percentages": percentages,
            }

        except Exception as err:
            logger.debug(f"Error computing CardinalityDistribution for {self.col.name}: {err}")
            return None

    def _category_threshold(self, total_count: int, distinct_count: int | None) -> float:
        if distinct_count is not None and distinct_count <= self.max_exact_categories:
            return 0
        return self.threshold_percentage * total_count
