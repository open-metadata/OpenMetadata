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

"""Regression tests for bounded pandas regex evaluation."""

import pytest
from pandas import DataFrame, Series

from metadata.data_quality.validations.column.pandas.columnValuesToMatchRegex import (
    ColumnValuesToMatchRegexValidator,
)
from metadata.data_quality.validations.column.pandas.columnValuesToNotMatchRegex import (
    ColumnValuesToNotMatchRegexValidator,
)
from metadata.generated.schema.tests.basic import TestCaseStatus
from metadata.profiler.processor.runner import PandasRunner
from metadata.utils.regex_utils import regex_match_mask


@pytest.fixture(
    params=[
        (ColumnValuesToMatchRegexValidator, "test_case_column_values_to_match_regex"),
        (ColumnValuesToNotMatchRegexValidator, "test_case_column_values_to_not_match_regex"),
    ],
    ids=["match", "not_match"],
)
def regex_validator(request):
    validator_class, fixture_name = request.param

    def build(expression, *chunks):
        test_case = request.getfixturevalue(fixture_name)
        test_case.parameterValues[0].value = expression

        def frames():
            return iter(DataFrame({"name": values}) for values in chunks)

        return validator_class(PandasRunner(frames, frames), test_case, 0)

    return build


@pytest.mark.timeout(10)
def test_regex_validation_and_sampling_complete_for_nested_quantifiers(regex_validator):
    non_matching_value = "a" * 10_000 + "!"
    validator = regex_validator(r"(a+)+$", ["a"], [non_matching_value])

    result = validator.run_validation()
    sample = validator.fetch_failed_rows_sample()

    assert result.testCaseStatus == TestCaseStatus.Failed
    assert result.failedRows == 1
    assert result.passedRows == 1
    assert sample.rows == (
        [[non_matching_value]] if isinstance(validator, ColumnValuesToMatchRegexValidator) else [["a"]]
    )


def test_regex_search_and_failed_row_sample(regex_validator):
    validator = regex_validator(r"'[A-Z]+", ["prefix'ABC trailing"], ["unmatched"])

    result = validator.run_validation()
    sample = validator.fetch_failed_rows_sample()

    assert result.testCaseStatus == TestCaseStatus.Failed
    assert result.failedRows == 1
    assert result.passedRows == 1
    assert sample.rows == (
        [["unmatched"]] if isinstance(validator, ColumnValuesToMatchRegexValidator) else [["prefix'ABC trailing"]]
    )


@pytest.mark.parametrize("expression", [r"(?<=prefix)a", r"(a)\1", r"a{100000000}", "["])
def test_regex_validation_aborts_for_invalid_or_unsupported_patterns(regex_validator, expression):
    validator = regex_validator(expression, ["a"])

    result = validator.run_validation()

    assert result.testCaseStatus == TestCaseStatus.Aborted
    assert "Invalid or unsupported RE2 regex pattern" in result.result


def test_regex_validation_accepts_patterns_at_length_limit(regex_validator):
    validator = regex_validator("a" * 4096, ["a", "a" * 4096])

    result = validator.run_validation()

    assert result.testCaseStatus == TestCaseStatus.Failed
    assert result.failedRows == 1
    assert result.passedRows == 1


def test_regex_validation_aborts_for_oversized_patterns(regex_validator):
    validator = regex_validator("a" * 4097, ["a"])

    result = validator.run_validation()

    assert result.testCaseStatus == TestCaseStatus.Aborted
    assert "Regex pattern exceeds 4096 characters" in result.result


@pytest.mark.parametrize("expression, matches", [(r"\d", False), (r"\p{Nd}", True)])
def test_regex_unicode_digit_status_and_sample(regex_validator, expression, matches):
    arabic_indic_digit = "\u0661"
    validator = regex_validator(expression, [arabic_indic_digit])
    fails = matches != isinstance(validator, ColumnValuesToMatchRegexValidator)

    result = validator.run_validation()
    sample = validator.fetch_failed_rows_sample()

    assert result.testCaseStatus == (TestCaseStatus.Failed if fails else TestCaseStatus.Success)
    assert result.failedRows == int(fails)
    assert sample.rows == ([[arabic_indic_digit]] if fails else [])


@pytest.mark.parametrize(
    "expression, match_failed, forbidden_failed",
    [(r"^[A-Za-z]+$", "123", "abc"), (r"^\d+$", "abc", "123")],
)
def test_regex_excludes_nulls_from_failures_and_samples(regex_validator, expression, match_failed, forbidden_failed):
    validator = regex_validator(expression, [None, "123"], ["abc", None])
    match_validator = isinstance(validator, ColumnValuesToMatchRegexValidator)
    failed_value = match_failed if match_validator else forbidden_failed

    result = validator.run_validation()
    sample = validator.fetch_failed_rows_sample()

    assert result.testCaseStatus == TestCaseStatus.Failed
    assert result.failedRows == 1
    assert result.passedRows == (1 if match_validator else 3)
    assert sample.rows == [[failed_value]]


def test_regex_mask_preserves_duplicate_index_with_nulls():
    values = Series([None, "123", "abc", None], index=[2, 2, 1, 1])

    mask = regex_match_mask(values, r"^[A-Za-z]+$")

    assert mask.index.equals(values.index)
    assert mask.tolist() == [False, False, True, False]
