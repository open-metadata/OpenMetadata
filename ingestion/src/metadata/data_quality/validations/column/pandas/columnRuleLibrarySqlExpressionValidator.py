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

from keyword import iskeyword
from typing import TYPE_CHECKING, cast

from metadata.data_quality.validations.column.base.columnRuleLibrarySqlExpressionValidator import (
    ColumnRuleLibrarySqlExpressionValidator as BaseValidator,
)
from metadata.data_quality.validations.column.base.columnRuleLibrarySqlExpressionValidator import (
    unwrap_quoted_column_placeholder,
)
from metadata.data_quality.validations.mixins.pandas_validator_mixin import (
    PandasValidatorMixin,
)
from metadata.ingestion.ometa.utils import model_str
from metadata.profiler.orm.converter.base import resolve_om_column
from metadata.utils.fqn import split_raw_name, unquote_name
from metadata.utils.helpers import is_safe_pandas_query
from metadata.utils.logger import test_suite_logger

if TYPE_CHECKING:
    from metadata.profiler.processor.runner import PandasRunner

logger = test_suite_logger()


class ColumnRuleLibrarySqlExpressionValidator(BaseValidator, PandasValidatorMixin):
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

    def _prepare_column_expression(self, template: str, column_name: str) -> tuple[str, str]:
        table = cast("PandasRunner", self.runner).table_entity
        resolved = resolve_om_column(table, column_name) if table is not None else None
        if resolved is not None:
            if resolved.depth:
                raise ValueError("Nested column tests not supported for pandas")
            column_name = model_str(resolved.column.name)
        else:
            parts = split_raw_name(column_name)
            if len(parts) == 1:
                column_name = unquote_name(parts[0])

        if column_name.isidentifier() and not iskeyword(column_name):
            return template, column_name
        if "`" in column_name:
            raise ValueError("Pandas query cannot reference a column name containing a backtick")
        return unwrap_quoted_column_placeholder(template, "`", "`"), f"`{column_name}`"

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
