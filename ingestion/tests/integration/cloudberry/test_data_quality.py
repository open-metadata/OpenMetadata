#  Copyright 2026 Collate
#  Licensed under the Collate Community License, Version 1.0 (the "License");
#  you may not use this file except in compliance with the License.
#  You may obtain a copy of the License at
#  https://github.com/open-metadata/OpenMetadata/blob/main/ingestion/LICENSE
#  Unless required by applicable law or agreed to in writing, software
#  distributed under the License is distributed on an "AS IS" BASIS,
#  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
#  See the License for the specific language governing permissions and
#  limitations under the License.
"""Run SQL validators on heap and AO tables in different Cloudberry databases."""

from copy import deepcopy
from uuid import uuid4

import pytest

from metadata.generated.schema.api.services.createDatabaseService import CreateDatabaseServiceRequest
from metadata.generated.schema.entity.services.databaseService import DatabaseServiceType
from metadata.generated.schema.tests.basic import TestCaseStatus
from metadata.generated.schema.tests.testCase import TestCase
from metadata.workflow.data_quality import TestSuiteWorkflow
from metadata.workflow.metadata import MetadataWorkflow

TEST_CASES = [
    {
        "name": "row_count",
        "testDefinitionName": "tableRowCountToEqual",
        "parameterValues": [{"name": "value", "value": "4"}],
        "expected": (TestCaseStatus.Success, TestCaseStatus.Failed),
    },
    {
        "name": "column_count",
        "testDefinitionName": "tableColumnCountToEqual",
        "parameterValues": [{"name": "columnCount", "value": "4"}],
        "expected": (TestCaseStatus.Success, TestCaseStatus.Success),
    },
    {
        "name": "id_not_null",
        "testDefinitionName": "columnValuesToBeNotNull",
        "columnName": "id",
        "expected": (TestCaseStatus.Success, TestCaseStatus.Success),
    },
    {
        "name": "amount_not_null",
        "testDefinitionName": "columnValuesToBeNotNull",
        "columnName": "amount",
        "expected": (TestCaseStatus.Failed, TestCaseStatus.Success),
    },
    {
        "name": "code_unique",
        "testDefinitionName": "columnValuesToBeUnique",
        "columnName": "code",
        "expected": (TestCaseStatus.Failed, TestCaseStatus.Success),
    },
    {
        "name": "id_between",
        "testDefinitionName": "columnValuesToBeBetween",
        "columnName": "id",
        "parameterValues": [{"name": "minValue", "value": "1"}, {"name": "maxValue", "value": "4"}],
        "expected": (TestCaseStatus.Success, TestCaseStatus.Success),
    },
    {
        "name": "amount_between",
        "testDefinitionName": "columnValuesToBeBetween",
        "columnName": "amount",
        "parameterValues": [{"name": "minValue", "value": "10"}, {"name": "maxValue", "value": "30"}],
        "expected": (TestCaseStatus.Failed, TestCaseStatus.Success),
    },
    {
        "name": "label_in_set",
        "testDefinitionName": "columnValuesToBeInSet",
        "columnName": "label",
        "parameterValues": [
            {"name": "allowedValues", "value": "['alpha', 'beta']"},
            {"name": "matchEnum", "value": "true"},
        ],
        "expected": (TestCaseStatus.Failed, TestCaseStatus.Success),
    },
    {
        "name": "label_contains_allowed_value",
        "testDefinitionName": "columnValuesToBeInSet",
        "columnName": "label",
        "parameterValues": [
            {"name": "allowedValues", "value": "['alpha', 'beta']"},
            {"name": "matchEnum", "value": "false"},
        ],
        "expected": (TestCaseStatus.Success, TestCaseStatus.Success),
    },
    {
        "name": "label_matches_regex",
        "testDefinitionName": "columnValuesToMatchRegex",
        "columnName": "label",
        "parameterValues": [{"name": "regex", "value": "^[a-z]+$"}],
        "expected": (TestCaseStatus.Failed, TestCaseStatus.Success),
    },
    {
        "name": "label_has_no_digits",
        "testDefinitionName": "columnValuesToNotMatchRegex",
        "columnName": "label",
        "parameterValues": [{"name": "forbiddenRegex", "value": "[0-9]"}],
        "expected": (TestCaseStatus.Failed, TestCaseStatus.Success),
    },
    {
        "name": "custom_count",
        "testDefinitionName": "tableCustomSQLQuery",
        "parameterValues": [
            {"name": "sqlExpression", "value": "SELECT COUNT(*) FROM data_quality.checks WHERE amount > 30"},
            {"name": "strategy", "value": "COUNT"},
            {"name": "threshold", "value": "0"},
        ],
        "expected": (TestCaseStatus.Failed, TestCaseStatus.Success),
    },
    {
        "name": "custom_rows",
        "testDefinitionName": "tableCustomSQLQuery",
        "parameterValues": [
            {"name": "sqlExpression", "value": "SELECT * FROM data_quality.checks WHERE amount IS NULL"},
            {"name": "strategy", "value": "ROWS"},
            {"name": "threshold", "value": "0"},
        ],
        "expected": (TestCaseStatus.Failed, TestCaseStatus.Success),
    },
]


@pytest.fixture(scope="module")
def create_service_request(cloudberry_connection):
    return CreateDatabaseServiceRequest(
        name=f"cloudberry_quality_{uuid4().hex[:8]}",
        serviceType=DatabaseServiceType.Cloudberry,
        connection=cloudberry_connection,
    )


@pytest.fixture(scope="module")
def ingested_quality_tables(ingestion_config, run_workflow):
    config = deepcopy(ingestion_config)
    config["source"]["serviceConnection"]["config"]["ingestAllDatabases"] = True
    config["source"]["sourceConfig"]["config"].update(
        databaseFilterPattern={"includes": ["^om_cloudberry(_second)?$"]},
        schemaFilterPattern={"includes": ["^data_quality$"]},
        markDeletedTables=False,
    )
    run_workflow(MetadataWorkflow, config)


@pytest.fixture(scope="module", params=["om_cloudberry", "om_cloudberry_second"])
def test_case_results(
    request, ingested_quality_tables, db_service, metadata, workflow_config, sink_config, run_workflow
):
    table_fqn = f"{db_service.name.root}.{request.param}.data_quality.checks"
    run_workflow(
        TestSuiteWorkflow,
        {
            "source": {
                "type": "cloudberry",
                "serviceName": db_service.name.root,
                "sourceConfig": {
                    "config": {
                        "type": "TestSuite",
                        "entityFullyQualifiedName": table_fqn,
                        "serviceConnections": [
                            {
                                "serviceName": db_service.name.root,
                                "serviceConnection": db_service.connection.model_dump(),
                            }
                        ],
                    }
                },
            },
            "processor": {
                "type": "orm-test-runner",
                "config": {
                    "testCases": [
                        {**{k: v for k, v in case.items() if k != "expected"}, "computePassedFailedRowCount": True}
                        for case in TEST_CASES
                    ]
                },
            },
            "sink": sink_config,
            "workflowConfig": workflow_config,
        },
    )
    results = {}
    for case in TEST_CASES:
        parent = f"{table_fqn}.{case['columnName']}" if "columnName" in case else table_fqn
        test_case = metadata.get_by_name(
            TestCase, f"{parent}.{case['name']}", fields=["testCaseResult", "testDefinition", "testSuite"]
        )
        assert test_case is not None
        assert test_case.testCaseResult is not None
        results[case["name"]] = test_case.testCaseResult
    return request.param, results


@pytest.mark.parametrize("case", TEST_CASES, ids=lambda case: case["name"])
def test_sql_validation_persists_expected_verdict(test_case_results, case):
    database, results = test_case_results
    result = results[case["name"]]
    expected = case["expected"][database == "om_cloudberry_second"]
    assert result.testCaseStatus == expected, result.result


def test_sql_metrics_use_the_target_database(test_case_results):
    database, results = test_case_results
    row_count = 2 if database == "om_cloudberry_second" else 4
    null_count = 0 if database == "om_cloudberry_second" else 1
    assert {value.name: value.value for value in results["row_count"].testResultValue} == {"rowCount": str(row_count)}
    assert results["amount_not_null"].passedRows == row_count - null_count
    assert results["amount_not_null"].failedRows == null_count
