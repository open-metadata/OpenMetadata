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
Failed rows sample of the pandas column rule-library validator.
"""

from datetime import datetime
from uuid import uuid4

import pandas as pd
import pytest

from metadata.data_quality.api.models import TestCaseResultResponse
from metadata.data_quality.validations.column.pandas.columnRuleLibrarySqlExpressionValidator import (
    ColumnRuleLibrarySqlExpressionValidator,
)
from metadata.data_quality.validations.models import (
    RuleLibrarySqlExpressionRuntimeParameters,
)
from metadata.generated.schema.entity.services.connections.database.datalakeConnection import (
    DatalakeConnection,
)
from metadata.generated.schema.entity.services.databaseService import DatabaseConnection
from metadata.generated.schema.tests.basic import TestCaseStatus
from metadata.generated.schema.tests.testCase import TestCase, TestCaseParameterValue
from metadata.generated.schema.tests.testDefinition import EntityType, TestDefinition
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.profiler.processor.runner import PandasRunner

EXECUTION_DATE = int(datetime(2021, 7, 3).timestamp() * 1000)
COLUMN_LINK = "<#E::table::service.default.bucket.orders::columns::amount>"


def build_validator(chunks: list[pd.DataFrame], expression: str) -> ColumnRuleLibrarySqlExpressionValidator:
    test_definition = TestDefinition(
        id=uuid4(),
        name="noNegativeAmounts",
        description="Amounts must not be negative",
        entityType=EntityType.COLUMN,
        testPlatforms=["OpenMetadata"],
        sqlExpression=expression,
    )  # type: ignore
    runtime_params = RuleLibrarySqlExpressionRuntimeParameters(
        conn_config=DatabaseConnection(config=DatalakeConnection(configSource={})),  # type: ignore
        test_definition=test_definition,
    )
    test_case = TestCase(
        name="no_negative_amounts",
        entityLink=COLUMN_LINK,
        testSuite=EntityReference(id=uuid4(), type="TestSuite"),  # type: ignore
        testDefinition=EntityReference(id=uuid4(), type="TestDefinition"),  # type: ignore
        computePassedFailedRowCount=True,
        parameterValues=[
            TestCaseParameterValue(
                name=RuleLibrarySqlExpressionRuntimeParameters.__name__, value=runtime_params.model_dump_json()
            )
        ],
    )  # type: ignore
    runner = PandasRunner(dataset=lambda: iter(chunks), raw_dataset=lambda: iter(chunks))
    return ColumnRuleLibrarySqlExpressionValidator(runner, test_case, EXECUTION_DATE)


def chunk(ids: range, negative: int) -> pd.DataFrame:
    return pd.DataFrame({"id": list(ids), "amount": [-i if n < negative else i for n, i in enumerate(ids)]})


def test_failed_run_stores_a_bounded_sample_of_matching_rows_across_chunks():
    # 30 + 20 matching rows fill the sample, so the third chunk's matches must never be read
    chunks = [chunk(range(1, 41), negative=30), chunk(range(41, 81), negative=20), chunk(range(81, 121), negative=40)]
    validator = build_validator(chunks, "{{ column_name }} < 0")

    result = validator.run_validation()
    response = TestCaseResultResponse(testCaseResult=result, testCase=validator.test_case)
    validator.result_with_failed_samples(response)

    assert result.testCaseStatus == TestCaseStatus.Failed
    assert result.failedRows == 90
    sample = response.failedRowsSample
    assert sample is not None
    assert [column.root for column in sample.columns] == ["id", "amount"]
    assert len(sample.rows) == 50
    assert all(amount < 0 for _, amount in sample.rows)
    assert sorted(row_id for row_id, _ in sample.rows) == [*range(1, 31), *range(41, 61)]


def test_sample_never_exceeds_the_limit_when_a_chunk_overshoots_it():
    # 30 + 40 matching rows: the second chunk alone would take the sample past 50
    chunks = [chunk(range(1, 41), negative=30), chunk(range(41, 81), negative=40)]
    validator = build_validator(chunks, "{{ column_name }} < 0")

    result = validator.run_validation()
    response = TestCaseResultResponse(testCaseResult=result, testCase=validator.test_case)
    validator.result_with_failed_samples(response)

    sample = response.failedRowsSample
    assert sample is not None
    assert sorted(row_id for row_id, _ in sample.rows) == [*range(1, 31), *range(41, 61)]


def test_unsafe_expression_never_reaches_query_in_the_sample_path(tmp_path):
    marker = tmp_path / "pwned"
    validator = build_validator(
        [chunk(range(1, 5), negative=2)], f"{{{{ column_name }}}} < 0 or {{{{ column_name }}}}.to_csv('{marker}')"
    )
    validator.runtime_params = validator.get_runtime_parameters(RuleLibrarySqlExpressionRuntimeParameters)

    with pytest.raises(RuntimeError, match="Unsafe pandas query expression"):
        validator.fetch_failed_rows_sample()
    assert not marker.exists()
