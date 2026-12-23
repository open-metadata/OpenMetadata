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
Validator for column values to match regex test case
"""

from collections import defaultdict
from typing import cast

import pandas as pd

from metadata.data_quality.validations.base_test_handler import (
    DIMENSION_FAILED_COUNT_KEY,
    DIMENSION_TOTAL_COUNT_KEY,
    DIMENSION_VALUE_KEY,
)
from metadata.data_quality.validations.column.base.columnValuesToMatchRegex import (
    BaseColumnValuesToMatchRegexValidator,
)
from metadata.data_quality.validations.impact_score import calculate_impact_score_pandas
from metadata.data_quality.validations.mixins.failed_sample_validator_mixin import (
    FailedSampleValidatorMixin,
)
from metadata.data_quality.validations.mixins.pandas_regex_validator_mixin import PandasRegexValidatorMixin
from metadata.data_quality.validations.mixins.pandas_validator_mixin import (
    PandasValidatorMixin,
    aggregate_others_pandas,
)
from metadata.generated.schema.tests.dimensionResult import DimensionResult
from metadata.profiler.metrics.registry import Metrics
from metadata.profiler.orm.registry import is_concatenable
from metadata.utils.logger import test_suite_logger
from metadata.utils.pandas_regex import get_regex_budget, regex_contains
from metadata.utils.sqa_like_column import SQALikeColumn

logger = test_suite_logger()


class ColumnValuesToMatchRegexValidator(
    PandasRegexValidatorMixin,
    FailedSampleValidatorMixin,
    BaseColumnValuesToMatchRegexValidator,
    PandasValidatorMixin,
):
    """Validator for column values to match regex test case"""

    def _run_results(
        self,
        metric: tuple[Metrics],
        column: SQALikeColumn,
        **kwargs,
    ) -> tuple[int | None, int | None]:
        """compute result of the test case

        Args:
            metric: metric
            column: column
        """
        res = {}
        for mtr in metric:
            res[mtr.name] = self.run_dataframe_results(self.runner, mtr, column, **kwargs)

        return res.get(Metrics.valuesCount.name), res.get(Metrics.regexCount.name)

    def _execute_dimensional_validation(
        self,
        column: SQALikeColumn,
        dimension_col: SQALikeColumn,
        metrics_to_compute: dict,
        test_params: dict,
        top_n: int,
    ) -> list[DimensionResult]:
        """Execute dimensional query with impact scoring and Others aggregation for pandas

        Follows the iterate pattern from the Mean metric's df_fn method to handle
        multiple dataframes efficiently without concatenating them in memory.

        Memory-efficient approach: Instead of concatenating all dataframes (which creates
        a full copy in memory), we iterate over them and accumulate aggregates. This is
        especially important for large parquet files split across many chunks.

        For in-set validation, we accumulate counts across dataframes to accurately
        track how many values are in the allowed set per dimension.

        Args:
            column: The column being validated
            dimension_col: Single SQALikeColumn object corresponding to the dimension column
            metrics_to_compute: Dictionary mapping Metrics enum names to Metrics objects
            test_params: Dictionary with test-specific parameters (allowed_values, match_enum)

        Returns:
            List[DimensionResult]: Top N dimensions by impact score plus "Others"
        """
        dimension_results = []

        regex = test_params[BaseColumnValuesToMatchRegexValidator.REGEX]

        budget = get_regex_budget()
        budget.check()
        if not is_concatenable(column.type):
            raise TypeError(f"Don't know how to process type {column.type} when computing RegExp Match Count")

        dfs = self.runner
        count_impl = Metrics.valuesCount(column).get_pandas_computation()
        row_count_impl = Metrics.rowCount().get_pandas_computation()

        dimension_aggregates = defaultdict(
            lambda: {
                Metrics.valuesCount.name: count_impl.create_accumulator(),
                Metrics.regexCount.name: 0,
                Metrics.rowCount.name: row_count_impl.create_accumulator(),
            }
        )

        for df in dfs:
            df_typed = cast(pd.DataFrame, df)  # noqa: TC006
            matches = regex_contains(df_typed[column.name], regex, budget)
            grouped = df_typed.groupby(dimension_col.name, dropna=False)

            for dimension_value, positions in grouped.indices.items():
                group_df = df_typed.iloc[positions]
                dimension_value = self.format_dimension_value(dimension_value)  # noqa: PLW2901

                dimension_aggregates[dimension_value][Metrics.valuesCount.name] = count_impl.update_accumulator(
                    dimension_aggregates[dimension_value][Metrics.valuesCount.name],
                    group_df,
                )
                dimension_aggregates[dimension_value][Metrics.regexCount.name] += matches.iloc[positions].sum()
                dimension_aggregates[dimension_value][Metrics.rowCount.name] = row_count_impl.update_accumulator(
                    dimension_aggregates[dimension_value][Metrics.rowCount.name],
                    group_df,
                )

        results_data = []
        for dimension_value, agg in dimension_aggregates.items():
            regex_count = agg[Metrics.regexCount.name]
            count_value = count_impl.aggregate_accumulator(agg[Metrics.valuesCount.name])
            row_count = row_count_impl.aggregate_accumulator(agg[Metrics.rowCount.name])

            failed_count = count_value - regex_count

            results_data.append(
                {
                    DIMENSION_VALUE_KEY: dimension_value,
                    Metrics.valuesCount.name: count_value,
                    Metrics.regexCount.name: regex_count,
                    Metrics.rowCount.name: row_count,
                    DIMENSION_TOTAL_COUNT_KEY: row_count,
                    DIMENSION_FAILED_COUNT_KEY: failed_count,
                }
            )

        results_df = pd.DataFrame(results_data)

        if not results_df.empty:
            results_df = calculate_impact_score_pandas(
                results_df,
                failed_column=DIMENSION_FAILED_COUNT_KEY,
                total_column=DIMENSION_TOTAL_COUNT_KEY,
            )

            results_df = aggregate_others_pandas(
                results_df,
                dimension_column=DIMENSION_VALUE_KEY,
                top_n=top_n,
            )

            dimension_results = self._process_dimension_rows(
                results_df.to_dict("records"),
                dimension_col.name,
                metrics_to_compute,
                test_params,
            )

        return dimension_results

    def compute_row_count(self, column: SQALikeColumn):
        """Compute row count for the given column

        Args:
            column (Union[SQALikeColumn, Column]): column to compute row count for

        Raises:
            NotImplementedError:
        """
        return self._compute_row_count(self.runner, column)

    def filter(self):
        expression = self._get_test_parameters()[self.REGEX]
        column_name = self.get_column().name
        return lambda df: ~regex_contains(df[column_name], expression)
