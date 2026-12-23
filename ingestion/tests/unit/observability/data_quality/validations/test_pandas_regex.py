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

"""Regression tests for bounded regex matching in pandas validators."""

import pytest
from pandas import DataFrame

from metadata.data_quality.validations.column.pandas.columnValuesToMatchRegex import (
    ColumnValuesToMatchRegexValidator,
)
from metadata.data_quality.validations.column.pandas.columnValuesToNotMatchRegex import (
    ColumnValuesToNotMatchRegexValidator,
)
from metadata.generated.schema.tests.basic import TestCaseStatus
from metadata.profiler.processor.runner import PandasRunner


@pytest.fixture(
    params=[
        (ColumnValuesToMatchRegexValidator, "test_case_column_values_to_match_regex", ["other"]),
        (ColumnValuesToNotMatchRegexValidator, "test_case_column_values_to_not_match_regex", ["prefix ABab suffix"]),
    ],
    ids=["match", "not_match"],
)
def regex_validator(request):
    validator_class, test_case_fixture, failed_values = request.param
    return validator_class, request.getfixturevalue(test_case_fixture), failed_values


def test_regex_validation_aborts_on_timeout(regex_validator):
    validator_class, test_case, _ = regex_validator
    # This pattern backtracks exponentially even with a relatively short input,
    # so the unprotected implementation can fail this test without hanging the suite.
    test_case.parameterValues[0].value = r"(a|aa)+$"
    df = DataFrame({"name": ["a", "a" * 30 + "!"]})
    validator = validator_class(PandasRunner.from_dataframe(df), test_case, 1767225600000)

    result = validator.run_validation()

    assert result.testCaseStatus == TestCaseStatus.Aborted
    assert "timed out" in result.result
    assert result.testResultValue[0].value is None

    with pytest.raises(TimeoutError):
        validator.fetch_failed_rows_sample()


def test_regex_validation_preserves_search_and_backreferences(regex_validator):
    validator_class, test_case, failed_values = regex_validator
    test_case.parameterValues[0].value = r"(?i)(ab)\1"
    df = DataFrame({"name": ["prefix ABab suffix", "other"]})
    runner = PandasRunner(dataset=lambda: iter((df.iloc[:1], df.iloc[1:])), raw_dataset=lambda: iter((df,)))
    validator = validator_class(runner, test_case, 1767225600000)

    result = validator.run_validation()

    assert result.testCaseStatus == TestCaseStatus.Failed
    assert result.testResultValue[0].value == "1"
    assert result.passedRows == 1
    assert result.failedRows == 1
    assert validator.fetch_failed_rows_sample().rows == [[value] for value in failed_values]
