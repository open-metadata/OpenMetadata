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

import json
from subprocess import CompletedProcess, TimeoutExpired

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
from metadata.utils import pandas_regex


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


def test_regex_validation_preserves_python_unicode_word_matching(regex_validator):
    validator_class, test_case, _ = regex_validator
    test_case.parameterValues[0].value = r"^\w+$"
    value = "e\u0301"
    validator = validator_class(PandasRunner.from_dataframe(DataFrame({"name": [value]})), test_case, 1767225600000)

    result = validator.run_validation()

    if validator_class is ColumnValuesToMatchRegexValidator:
        assert result.testCaseStatus == TestCaseStatus.Failed
        assert validator.fetch_failed_rows_sample().rows == [[value]]
    else:
        assert result.testCaseStatus == TestCaseStatus.Success
        assert validator.fetch_failed_rows_sample().rows == []


@pytest.mark.parametrize(
    ("budget", "expected_timeouts"),
    [
        (0.075, [0.075, 0.025]),
        (0.175, [0.175, 0.125, 0.075, 0.025]),
        (0.275, [0.275, 0.225, 0.175, 0.125, 0.075, 0.025]),
    ],
    ids=["overall", "first_dimension", "second_dimension"],
)
def test_regex_validation_aborts_on_cumulative_timeout(regex_validator, monkeypatch, budget, expected_timeouts):
    validator_class, test_case, _ = regex_validator
    test_case.parameterValues[0].value = "a"
    test_case.dimensionColumns = ["age", "city"]
    df = DataFrame({"name": ["a", "a"], "age": [1, 2], "city": ["x", "y"]})
    runner = PandasRunner(dataset=lambda: iter((df.iloc[:1], df.iloc[1:])), raw_dataset=lambda: iter((df,)))
    validator = validator_class(runner, test_case, 1767225600000)
    elapsed = 0.0
    timeouts = []

    def slow_worker(args, *, input, timeout, **kwargs):
        nonlocal elapsed
        _, values, _ = json.loads(input)
        timeouts.append(timeout)
        duration = len(values) * 0.05
        elapsed += min(timeout, duration)
        if timeout < duration:
            raise TimeoutExpired(args, timeout)
        matches = [validator_class is ColumnValuesToNotMatchRegexValidator] * len(values)
        return CompletedProcess(args, 0, stdout=json.dumps({"matches": matches}))

    monkeypatch.setattr(pandas_regex, "monotonic", lambda: elapsed)
    monkeypatch.setattr(pandas_regex, "REGEX_BUDGET_SECONDS", budget)
    monkeypatch.setattr(pandas_regex.subprocess, "run", slow_worker)

    result = validator.run_validation()

    assert result.testCaseStatus == TestCaseStatus.Aborted
    assert "timed out" in result.result
    assert result.testResultValue[0].value is None
    assert result.passedRows is None
    assert result.failedRows is None
    assert not result.dimensionResults
    assert timeouts == pytest.approx(expected_timeouts)

    timeouts.clear()
    monkeypatch.setattr(pandas_regex, "REGEX_BUDGET_SECONDS", 0.075)
    with pytest.raises(TimeoutError):
        validator.fetch_failed_rows_sample()
    assert timeouts == pytest.approx([0.075, 0.025])


def test_regex_dimensional_validation_searches_once_per_chunk(regex_validator, monkeypatch):
    validator_class, test_case, _ = regex_validator
    test_case.parameterValues[0].value = "^a$"
    test_case.dimensionColumns = ["city"]
    test_case.topDimensions = 5
    group_count = 50
    df = DataFrame(
        {
            "name": ["a"] * group_count + ["b"] * group_count + ["a", "b"] * (group_count // 2),
            "city": list(range(group_count)) * 3,
        },
        index=list(range(group_count)) * 3,
    )
    validator = validator_class(PandasRunner.from_dataframe(df), test_case, 1767225600000)
    worker = pandas_regex.subprocess.run
    launches = []

    def counted_worker(*args, **kwargs):
        launches.append(1)
        return worker(*args, **kwargs)

    monkeypatch.setattr(pandas_regex.subprocess, "run", counted_worker)

    result = validator.run_validation()

    assert result.testCaseStatus == TestCaseStatus.Failed
    assert result.passedRows == result.failedRows == 75
    assert len(result.dimensionResults) == 6
    assert sum(dimension.failedRows for dimension in result.dimensionResults) == 75
    assert sum(dimension.passedRows for dimension in result.dimensionResults) == 75
    for dimension in result.dimensionResults:
        value = dimension.dimensionValues[0].value
        if value == "Others":
            assert dimension.passedRows + dimension.failedRows == 135
        else:
            matches = 2 if int(value) % 2 == 0 else 1
            expected_failures = 3 - matches if validator_class is ColumnValuesToMatchRegexValidator else matches
            assert dimension.failedRows == expected_failures
            assert dimension.passedRows == 3 - expected_failures
    assert len(launches) == 2
