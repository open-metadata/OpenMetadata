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

"""SQLAlchemy validator for rule library SQL expression tests"""

from typing import TYPE_CHECKING, Any, cast

from jinja2.sandbox import SandboxedEnvironment
from sqlalchemy import func, literal_column, select, text
from sqlalchemy.sql.selectable import Subquery

from metadata.data_quality.validations.column.base.columnRuleLibrarySqlExpressionValidator import (
    ColumnRuleLibrarySqlExpressionValidator as BaseValidator,
)
from metadata.data_quality.validations.mixins.failed_row_sampler_mixin import (
    FAILED_ROW_SAMPLE_SIZE,
)
from metadata.data_quality.validations.mixins.failed_sample_validator_mixin import (
    FailedSampleValidatorMixin,
)
from metadata.data_quality.validations.mixins.sqa_validator_mixin import (
    SQAValidatorMixin,
)
from metadata.data_quality.validations.utils import (
    build_typed_text_clause,
    coerce_test_case_param_value,
)
from metadata.generated.schema.entity.data.table import TableData
from metadata.utils.helpers import is_safe_sql_query
from metadata.utils.logger import test_suite_logger
from metadata.utils.sqa_utils import escape_identifier_for_text_clause

if TYPE_CHECKING:
    from metadata.profiler.processor.runner import QueryRunner

logger = test_suite_logger()


class ColumnRuleLibrarySqlExpressionValidator(FailedSampleValidatorMixin, BaseValidator, SQAValidatorMixin):
    """SQLAlchemy implementation of Column Rule Library SQL Expression validator."""

    def get_table_name(self) -> str:
        """Use the same physical table and bind as the rule's row-count query."""
        return cast("QueryRunner", self.runner).get_table_reference()

    def compile_sql_expression(self, column_name: str, table_name: str) -> tuple[str, dict[str, Any]]:
        """Compile SQL expression with SQLAlchemy bind parameters using Jinja2.

        For SQLAlchemy, user parameters are converted to bind parameters (:paramName)
        while reserved parameters (column_name, table_name) are directly substituted.

        Args:
            column_name: Column name from entity link
            table_name: Table path for SQL execution

        Returns:
            Tuple of (compiled SQL with bind params, dict of bind param values)
        """
        sql_template = self.runtime_params.test_definition.sqlExpression
        if not sql_template:
            raise ValueError("Test definition does not have sqlExpression defined")

        raw_params = self._get_raw_user_params()

        bind_params_template = {
            "column_name": column_name,
            "table_name": escape_identifier_for_text_clause(table_name),
        }
        for param_name in raw_params:
            bind_params_template[param_name] = f":{param_name}"

        # User-authored template: sandboxed so it cannot reach Python internals.
        template = SandboxedEnvironment().from_string(sql_template.root)
        compiled_sql = template.render(**bind_params_template)

        bound_names = set(text(compiled_sql)._bindparams)
        param_types = self._get_parameter_types()
        bind_params = {
            name: coerce_test_case_param_value(raw_value, param_types.get(name), param_name=name)
            for name, raw_value in raw_params.items()
            if name in bound_names
        }

        return compiled_sql, bind_params

    def _rule_rows(self, compiled_sql: str, bind_params: dict[str, Any]) -> Subquery:
        """The rows the rule's SQL returns, as a subquery the database can count or limit"""
        if not is_safe_sql_query(compiled_sql):
            raise RuntimeError(f"SQL expression is not safe\n\n{compiled_sql}")

        # Inside a subquery a trailing semicolon is a syntax error, and a trailing line comment would hide the
        # closing parenthesis.
        stmt = build_typed_text_clause(compiled_sql.rstrip("; \t\r\n") + "\n", bind_params, self._get_parameter_types())
        return stmt.columns().subquery("rule_rows")

    def _run_results(self, sql_expression: tuple[str, dict[str, Any]]) -> int:
        """Count the rows the compiled SQL returns, in the database.

        Args:
            sql_expression: Tuple of (SQL string, bind params dict)

        Returns:
            Number of rows returned by the query
        """
        compiled_sql, bind_params = sql_expression
        stmt = select(func.count()).select_from(self._rule_rows(compiled_sql, bind_params))
        runner = cast("QueryRunner", self.runner)
        try:
            # Some dialects (e.g. Snowflake) return COUNT(*) as a Decimal
            return int(runner.session.execute(stmt, bind_params).scalar() or 0)
        except Exception as exc:
            runner.session.rollback()
            logger.exception(f"Error executing SQL expression: {exc}")  # noqa: TRY401
            raise exc  # noqa: TRY201

    def _run_row_count(self) -> int:
        """Count the rows of the unsampled, unpartitioned table, the rows the rule's SQL reads"""
        runner = cast("QueryRunner", self.runner)
        try:
            return runner.session.execute(select(func.count()).select_from(runner.table)).scalar() or 0
        except Exception:
            runner.session.rollback()
            raise

    def fetch_failed_rows_sample(self) -> TableData:
        """Read the first rows the rule's SQL returns, limited in the database"""
        compiled_sql, bind_params = self.compile_sql_expression(self.get_column_name(), self.get_table_name())
        rule_rows = self._rule_rows(compiled_sql, bind_params)
        stmt = select(literal_column("*")).select_from(rule_rows).limit(FAILED_ROW_SAMPLE_SIZE)
        runner = cast("QueryRunner", self.runner)
        try:
            result = runner.session.execute(stmt, bind_params)
            return TableData(columns=list(result.keys()), rows=[list(row) for row in result])
        except Exception:
            runner.session.rollback()
            raise
