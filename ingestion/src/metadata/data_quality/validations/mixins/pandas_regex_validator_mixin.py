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

"""Shared budget lifecycle for pandas regex validations."""

from metadata.data_quality.validations.base_test_handler import BaseTestValidator
from metadata.data_quality.validations.mixins.failed_row_sampler_mixin import PandasFailedRowSamplerMixin
from metadata.generated.schema.entity.data.table import ColumnName, TableData
from metadata.generated.schema.tests.basic import (
    TestCaseResult,
    TestCaseStatus,
    TestResultValue,
)
from metadata.generated.schema.tests.dimensionResult import DimensionResult
from metadata.utils.pandas_regex import get_regex_budget, regex_budget_scope


class PandasRegexValidatorMixin(BaseTestValidator, PandasFailedRowSamplerMixin):
    """Bound regex work across the overall result and all dimensions."""

    def run_validation(self) -> TestCaseResult:
        with regex_budget_scope() as budget:
            result = super().run_validation()
            if budget.exhausted:
                exc = TimeoutError("regex search budget timed out")
                return self.get_test_case_result_object(
                    self.execution_date,
                    TestCaseStatus.Aborted,
                    str(exc),
                    [TestResultValue(name=value.name, value=None) for value in (result.testResultValue or [])],
                    exc=exc,
                )
            return result

    def _run_dimensional_validation(self) -> list[DimensionResult]:
        if get_regex_budget().exhausted:
            return []
        return super()._run_dimensional_validation()

    def fetch_failed_rows_sample(self) -> TableData:
        with regex_budget_scope():
            cols, rows = self._get_failed_rows_sample()
            return TableData(columns=[ColumnName(root=col) for col in cols], rows=rows)
