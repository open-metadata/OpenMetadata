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
This Processor is in charge of executing the test cases
"""

import traceback
from copy import deepcopy
from typing import List, Optional, cast  # noqa: UP035

from pydantic import RootModel

from metadata.data_quality.api.models import (
    TableAndTests,
    TestCaseDefinition,
    TestCaseResultResponse,
    TestCaseResults,
    TestSuiteProcessorConfig,
)
from metadata.data_quality.runner.base_test_suite_source import BaseTestSuiteRunner
from metadata.data_quality.runner.core import DataTestsRunner
from metadata.generated.schema.api.tests.createTestCase import CreateTestCaseRequest
from metadata.generated.schema.entity.data.table import Column, Table
from metadata.generated.schema.entity.services.ingestionPipelines.status import (
    StackTraceError,
)
from metadata.generated.schema.metadataIngestion.workflow import (
    OpenMetadataWorkflowConfig,
)
from metadata.generated.schema.tests.basic import TestCaseStatus
from metadata.generated.schema.tests.testCase import TestCase
from metadata.generated.schema.tests.testDefinition import (
    EntityType,
    TestDefinition,
    TestPlatform,
)
from metadata.generated.schema.type.basic import EntityLink, FullyQualifiedEntityName
from metadata.ingestion.api.models import Either
from metadata.ingestion.api.parser import parse_workflow_config_gracefully
from metadata.ingestion.api.step import Step  # noqa: TC001
from metadata.ingestion.api.steps import Processor
from metadata.ingestion.models.custom_basemodel_validation import revert_separators
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.ometa.utils import model_str
from metadata.utils import entity_link
from metadata.utils.entity_reference import require_entity_reference_id
from metadata.utils.fqn import split_raw_name, unquote_name
from metadata.utils.logger import test_suite_logger

logger = test_suite_logger()


def _find_column(columns: list[Column], name: str) -> Column | None:
    """Exact-case name match first, then case-insensitive, mirroring the server's resolution."""
    fallback = None
    folded_name = name.casefold()
    for column in columns or []:
        column_name = column.name.root
        if column_name == name:
            return column
        if fallback is None and column_name.casefold() == folded_name:
            fallback = column
    return fallback


def resolve_column_path(table: Table, column_path: str, *, encoded: bool = False) -> tuple[Column | None, int]:
    """Resolve the column path of a test case entityLink against the table's columns.

    Returns the column and how many child hops the resolution used (0 for a top-level column).
    Mirrors the server's ColumnUtil.resolveColumnByPath: a quoted-aware segment walk over the
    nested children, exact-case matches winning, with a whole-name fallback for legacy links
    that carry a dotted column name unquoted.
    """
    if not column_path:
        return None, 0
    decode_name = revert_separators if encoded else str
    segments = [decode_name(unquote_name(segment)) for segment in split_raw_name(column_path)]
    columns = table.columns or []
    walked = _find_column(columns, segments[0])
    for segment in segments[1:]:
        next_column = _find_column(walked.children or [], segment) if walked else None
        if next_column is None:
            walked = None
            break
        walked = next_column
    if walked is not None:
        return walked, len(segments) - 1
    return _find_column(columns, decode_name(unquote_name(column_path))), 0


class TestCaseRunner(Processor):
    """Execute the test suite tests and create test cases from the YAML config"""

    def __init__(self, config: OpenMetadataWorkflowConfig, metadata: OpenMetadata):
        super().__init__()

        self.config = config
        self.metadata = metadata

        self.processor_config: TestSuiteProcessorConfig = TestSuiteProcessorConfig.model_validate(
            self.config.processor.model_dump().get("config")
        )

    @property
    def name(self) -> str:
        return "Data Quality"

    def _run(self, record: TableAndTests) -> Either:
        # First, create the executable test suite if it does not exist yet
        # This could happen if the process is executed from YAML and not the UI
        if record.executable_test_suite:
            # We pass the test suite request to the sink
            return Either(right=record.executable_test_suite)

        # Add the test cases from the YAML file, if any
        test_cases = self.get_test_cases(
            test_cases=record.test_cases,
            table_fqn=record.table.fullyQualifiedName.root,
        )
        openmetadata_test_cases = self.filter_for_om_test_cases(test_cases)
        openmetadata_test_cases = self.filter_incompatible_test_cases(record.table, openmetadata_test_cases)

        self.config.source.serviceConnection = RootModel(record.service_connection)
        test_suite_runner = self.get_test_suite_runner(record.table)

        logger.debug(
            f"Found {len(openmetadata_test_cases)} test cases for table {record.table.fullyQualifiedName.root}"
        )
        if len(openmetadata_test_cases) == 0:
            logger.warning("No test cases found for the table")

        test_results = [
            test_case_result
            for test_case in openmetadata_test_cases
            if (test_case_result := self._run_test_case(test_case, test_suite_runner))
        ]

        return Either(right=TestCaseResults(test_results=test_results))

    def get_test_cases(self, test_cases: List[TestCase], table_fqn: str) -> List[TestCase]:  # noqa: UP006
        """
        Based on the test suite test cases that we already know, pick up
        the rest from the YAML config, compare and create the new ones
        """
        if self.processor_config.testCases is not None:
            cli_test_cases = self.get_test_case_from_cli_config()
            return self.compare_and_create_test_cases(
                cli_test_cases_definitions=cli_test_cases,
                test_cases=test_cases,
                table_fqn=table_fqn,
            )

        return test_cases

    def get_test_case_from_cli_config(
        self,
    ) -> List[TestCaseDefinition]:  # noqa: UP006
        """Get all the test cases names defined in the CLI config file"""
        return list(self.processor_config.testCases or [])

    def compare_and_create_test_cases(
        self,
        cli_test_cases_definitions: List[TestCaseDefinition],  # noqa: UP006
        test_cases: List[TestCase],  # noqa: UP006
        table_fqn: str,
    ) -> List[TestCase]:  # noqa: UP006
        """
        compare test cases defined in CLI config workflow with test cases
        defined on the server

        Args:
            cli_test_cases_definitions: test cases defined in CLI workflow associated with its test suite
            test_cases: list of test cases entities fetch from the server using test suite names in the config file
            table_fqn: table being tested
            test_suite_fqn: FQN of the table + .testSuite
        """
        if not cli_test_cases_definitions:
            return test_cases
        test_cases = deepcopy(test_cases) or []
        test_case_names = {test_case.name.root for test_case in test_cases} if test_cases else set()

        # we'll check the test cases defined in the CLI config file and not present in the platform
        test_cases_to_create = [
            cli_test_case_definition
            for cli_test_case_definition in cli_test_cases_definitions
            if cli_test_case_definition.name not in test_case_names
        ]

        if self.processor_config and self.processor_config.forceUpdate:
            test_cases_to_update = [
                cli_test_case_definition
                for cli_test_case_definition in cli_test_cases_definitions
                if cli_test_case_definition.name in test_case_names
            ]
            test_cases = self._update_test_cases(test_cases_to_update, test_cases, table_fqn)

        if not test_cases_to_create:
            return test_cases

        for test_case_to_create in test_cases_to_create:
            logger.debug(f"Creating test case with name {test_case_to_create.name}")
            try:
                test_case = self.metadata.create_or_update(
                    CreateTestCaseRequest(
                        name=test_case_to_create.name,
                        description=test_case_to_create.description,
                        displayName=test_case_to_create.displayName,
                        testDefinition=FullyQualifiedEntityName(test_case_to_create.testDefinitionName),
                        entityLink=EntityLink(
                            entity_link.get_entity_link(
                                Table,
                                fqn=table_fqn,
                                column_name=test_case_to_create.columnName,
                            )
                        ),
                        parameterValues=(
                            list(test_case_to_create.parameterValues) if test_case_to_create.parameterValues else None
                        ),
                        owners=None,
                        computePassedFailedRowCount=test_case_to_create.computePassedFailedRowCount,
                    )
                )
                test_cases.append(test_case)
            except Exception as exc:
                error = f"Couldn't create test case name {test_case_to_create.name}: {exc}"
                logger.error(error)
                logger.debug(traceback.format_exc())
                self.status.failed(
                    StackTraceError(
                        name=table_fqn,
                        error=error,
                        stackTrace=traceback.format_exc(),
                    )
                )

        return test_cases

    def _update_test_cases(
        self,
        test_cases_to_update: List[TestCaseDefinition],  # noqa: UP006
        test_cases: List[TestCase],  # noqa: UP006
        table_fqn: str,
    ):
        """Given a list of CLI test definition patch test cases in the platform

        Args:
            test_cases_to_update (List[TestCaseDefinition]): list of test case definitions
        """
        test_cases_to_update_names = {test_case_to_update.name for test_case_to_update in test_cases_to_update}
        for indx, test_case in enumerate(deepcopy(test_cases)):
            if test_case.name.root in test_cases_to_update_names:
                test_case_definition = next(
                    test_case_to_update
                    for test_case_to_update in test_cases_to_update
                    if test_case_to_update.name == test_case.name.root
                )
                updated_test_case = self.metadata.patch_test_case_definition(
                    test_case=test_case,
                    entity_link=entity_link.get_entity_link(
                        Table,
                        fqn=table_fqn,
                        column_name=test_case_definition.columnName,
                    ),
                    test_case_parameter_values=test_case_definition.parameterValues,
                    compute_passed_failed_row_count=test_case_definition.computePassedFailedRowCount,
                )
                if updated_test_case:
                    test_cases.pop(indx)
                    test_cases.append(updated_test_case)

        return test_cases

    def filter_for_om_test_cases(self, test_cases: List[TestCase]) -> List[TestCase]:  # noqa: UP006
        """
        Filter test cases for OM test cases only. This will prevent us from running non OM test cases

        Args:
            test_cases: list of test cases
        """
        om_test_cases: List[TestCase] = []  # noqa: UP006
        for test_case in test_cases:
            test_definition_id = require_entity_reference_id(test_case.testDefinition, "Test definition")
            test_definition = cast(
                "TestDefinition",
                self.metadata.get_by_id(TestDefinition, test_definition_id, nullable=False),
            )
            if TestPlatform.OpenMetadata not in test_definition.testPlatforms:
                logger.debug(f"Test case {test_case.name.root} is not an OpenMetadata test case.")
                continue
            if not getattr(test_definition, "enabled", True):
                logger.debug(f"Test case {test_case.name.root} is disabled. Skipping execution.")
                continue
            om_test_cases.append(test_case)

        return om_test_cases

    def _record_if_aborted(
        self,
        test_case: TestCase,
        test_result: Optional[TestCaseResultResponse],  # noqa: UP045
    ) -> bool:
        """Count a test that could not be evaluated as a failure of this step.

        A validation does not raise when it cannot run. It catches the error and
        returns a result carrying ``TestCaseStatus.Aborted`` - a connection that
        failed, a metric that could not be computed, an unsupported dialect. That
        result is still worth sending to the server, so it reaches the sink; it is
        only kept out of the scanned records, because ``Status.calculate_success``
        divides those by themselves plus the failures. Counting an aborted case on
        both sides of that ratio reports 10 cases with 5 aborted as 66.67% rather
        than 50%, which is enough to end a failed run in ``partialSuccess``.

        Without this, the step only ever sees successes: a run in which not one
        test could execute reports ``Errors: 0`` and ``Success %: 100.0``, and the
        pipeline ends in ``PipelineState.success``. A scheduled suite whose
        credentials expire then reports success indefinitely.

        Returns whether the result was aborted.
        """
        result = test_result.testCaseResult if test_result else None
        if result is None or result.testCaseStatus is not TestCaseStatus.Aborted:
            return False
        error = result.result or f"Test case {test_case.name.root} was aborted"
        logger.warning("Test case %s was aborted: %s", test_case.name.root, error)
        self.status.failed(
            StackTraceError(
                name=test_case.name.root,
                error=error,
            )
        )
        return True

    def _run_test_case(
        self, test_case: TestCase, test_suite_runner: DataTestsRunner
    ) -> Optional[TestCaseResultResponse]:  # noqa: UP045
        """Execute the test case and return the result, if any"""
        try:
            test_result = test_suite_runner.run_and_handle(test_case)
            if not self._record_if_aborted(test_case, test_result):
                self.status.scanned(model_str(test_case.fullyQualifiedName))
            return test_result  # noqa: TRY300
        except Exception as exc:
            error = f"Could not run test case {test_case.name.root}: {exc}"
            logger.debug(traceback.format_exc())
            logger.error(error)
            self.status.failed(
                StackTraceError(
                    name=test_case.name.root,
                    error=error,
                    stackTrace=traceback.format_exc(),
                )
            )
        return None

    @classmethod
    def create(
        cls,
        config_dict: dict,
        metadata: OpenMetadata,
        pipeline_name: Optional[str] = None,  # noqa: UP045
    ) -> "Step":
        config = parse_workflow_config_gracefully(config_dict)
        return cls(config=config, metadata=metadata)

    def close(self) -> None:
        """Nothing to close"""

    def filter_incompatible_test_cases(self, table: Table, test_cases: List[TestCase]) -> List[TestCase]:  # noqa: UP006
        """Filter out test cases that are defined for incompatible columns. An example of this is a
        test case that checks for a column value to be between two values, but the column is of type
        VARCHAR and not a numeric type. Incompatible test cases will be logged as failures.

        Args:
            table: Table entity the test cases are run against
            test_cases: List of test cases

        Returns:
            List of test cases that are compatible with the table columns
        """
        result: List[TestCase] = []  # noqa: UP006
        for tc in test_cases:
            test_definition_id = require_entity_reference_id(tc.testDefinition, "Test definition")
            test_definition: TestDefinition = self.metadata.get_by_id(
                TestDefinition, test_definition_id, nullable=False
            )
            if test_definition.entityType != EntityType.COLUMN:
                result.append(tc)
                continue
            column_path = entity_link.get_decoded_column(tc.entityLink.root)
            column, nested_depth = resolve_column_path(table, column_path)

            if column is None:
                table_fqn = model_str(table.fullyQualifiedName) if table.fullyQualifiedName else "unknown"
                self.status.failed(
                    StackTraceError(
                        name="Incompatible Column for Test Case",
                        error=f"Test case {tc.name.root} of type {test_definition.name.root}"
                        f" references column {column_path}, which does not exist in table"
                        f" {table_fqn}",
                    )
                )
                continue

            if nested_depth > 0:
                # A nested path cannot be executed here: no validator resolves its column beyond
                # the top-level SQLAlchemy ones. Fail it cleanly instead of crashing the filter.
                self.status.failed(
                    StackTraceError(
                        name="Incompatible Column for Test Case",
                        error=f"Test case {tc.name.root} of type {test_definition.name.root}"
                        f" targets nested column {column_path}; running tests on nested"
                        f" columns is not supported yet",
                    )
                )
                continue

            if column.dataType not in (test_definition.supportedDataTypes or []):
                self.status.failed(
                    StackTraceError(
                        name="Incompatible Column for Test Case",
                        error=f"Test case {tc.name.root} of type {test_definition.name.root}"
                        f" is not compatible with column {column.name.root} of type {column.dataType.value}",
                    )
                )
            else:
                result.append(tc)
        return result

    def get_test_suite_runner(self, table: Table):
        return BaseTestSuiteRunner(self.config, self.metadata, table).get_data_quality_runner()
