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

"""Pandas validator for rule library SQL expression tests"""

from metadata.data_quality.validations.column.base.columnRuleLibrarySqlExpressionValidator import (
    ColumnRuleLibrarySqlExpressionValidator as BaseValidator,
)
from metadata.data_quality.validations.mixins.failed_row_sampler_mixin import (
    FAILED_ROW_SAMPLE_SIZE,
    PandasFailedRowSamplerMixin,
)
from metadata.data_quality.validations.mixins.failed_sample_validator_mixin import (
    FailedSampleValidatorMixin,
)
from metadata.data_quality.validations.mixins.pandas_validator_mixin import (
    PandasValidatorMixin,
)
from metadata.generated.schema.entity.data.table import ColumnName, TableData
from metadata.utils.helpers import is_safe_pandas_query
from metadata.utils.logger import test_suite_logger

logger = test_suite_logger()


class ColumnRuleLibrarySqlExpressionValidator(
    FailedSampleValidatorMixin, BaseValidator, PandasValidatorMixin, PandasFailedRowSamplerMixin
):
    """Pandas implementation of Column Rule Library SQL Expression validator.

    For Pandas sources, the 'sqlExpression' field contains a pandas query()
    expression (e.g., 'column >= 100'), not actual SQL. Parameters are
    directly substituted via Jinja2.
    """

    # The expression runs on the dataframes the sampler produced, so unlike the SQL variant
    # it is evaluated on the configured sample and partition.
    BYPASSES_SAMPLER = False

    # Rows read while evaluating the expression, so the denominator does not cost a second pass
    # over the dataset.
    _evaluated_rows: int = 0

    def _run_results(self, sql_expression: str) -> int:
        """Execute the pandas query expression and return matching row count.

        Iterates over DataFrame chunks to avoid loading all data into memory.
        Each chunk is queried independently and counts are summed.

        Args:
            expression: Compiled pandas query expression with all params substituted

        Returns:
            Total count of matching rows across all dataframe chunks
        """
        if not is_safe_pandas_query(sql_expression):
            raise RuntimeError(f"Unsafe pandas query expression\n\n{sql_expression}")
        total_count = 0
        evaluated_rows = 0
        for df in self.runner:
            evaluated_rows += len(df)
            try:
                matching_rows = df.query(sql_expression)
                total_count += len(matching_rows)
            except Exception as exc:
                logger.exception(f"Error executing pandas query expression on chunk: {exc}")  # noqa: TRY401
                raise exc  # noqa: TRY201
        self._evaluated_rows = evaluated_rows
        return total_count

    def _run_row_count(self) -> int:
        return self._evaluated_rows

    def filter(self) -> str:
        # The sampler hands this string straight to DataFrame.query, so it gets the same gate as _run_results.
        sql_expression = self.compile_sql_expression(self.get_column_name(), self.get_table_name())
        if not is_safe_pandas_query(sql_expression):
            raise RuntimeError(f"Unsafe pandas query expression\n\n{sql_expression}")
        return sql_expression

    def fetch_failed_rows_sample(self) -> TableData:
        cols, rows = self._get_failed_rows_sample()
        # The mixin takes up to the limit from every chunk before checking the total, so matches split 30/40 give 70
        return TableData(columns=[ColumnName(col) for col in cols], rows=rows[:FAILED_ROW_SAMPLE_SIZE])
