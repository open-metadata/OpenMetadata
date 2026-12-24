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
Base validator class
"""

from __future__ import annotations

import math
import reprlib
import sys
import time
import traceback
from abc import ABC, abstractmethod
from collections.abc import Callable
from decimal import Decimal
from functools import partial
from typing import (
    TYPE_CHECKING,
    TypedDict,
    TypeVar,
    cast,
)
from uuid import uuid4

from pydantic import BaseModel
from sqlalchemy.exc import SQLAlchemyError

from metadata.data_quality.api.models import TestCaseResultResponse  # noqa: TC001
from metadata.data_quality.validations import result_messages, thresholds, utils
from metadata.data_quality.validations.impact_score import (
    DEFAULT_TOP_DIMENSIONS,
    MAX_TOP_DIMENSIONS,
)
from metadata.data_quality.validations.models import EvaluationScopeRuntimeParameters
from metadata.data_quality.validations.result_messages import SamplingStability
from metadata.data_quality.validations.thresholds import (
    DIMENSION_FAILURE_POLICY_PARAM,
    MIN_ROWS_PER_DIMENSION_PARAM,
    THRESHOLD_PARAM,
    THRESHOLD_UNIT_PARAM,
    DimensionFailurePolicy,
    FailureThreshold,
    ThresholdUnit,
)
from metadata.generated.schema.tests.basic import (
    DimensionValue,
    TestCaseAppliedThreshold,
    TestCaseDimensionResult,
    TestCaseErrorDetails,
    TestCaseEvaluationScope,
    TestCaseResult,
    TestCaseStatus,
    TestResultValue,
)
from metadata.generated.schema.tests.basic import ThresholdUnit as ResultThresholdUnit
from metadata.generated.schema.tests.dimensionResult import DimensionResult
from metadata.generated.schema.tests.testCase import TestCase, TestCaseParameterValue  # noqa: TC001
from metadata.generated.schema.type.basic import Timestamp  # noqa: TC001
from metadata.profiler.processor.runner import PandasRunner, QueryRunner
from metadata.utils import entity_link
from metadata.utils.logger import test_suite_logger
from metadata.utils.sqa_like_column import SQALikeColumn  # noqa: TC001

if TYPE_CHECKING:
    from sqlalchemy import Column

    from metadata.profiler.metrics.registry import Metrics

logger = test_suite_logger()

T = TypeVar("T", bound=Callable)
R = TypeVar("R")
S = TypeVar("S", bound=BaseModel)

# Constants for dimensional validation
DIMENSION_OTHERS_LABEL = "Others"
DIMENSION_NULL_LABEL = "NULL"
DIMENSION_VALUE_KEY = "dimension_value"
DIMENSION_IMPACT_SCORE_KEY = "impact_score"
DIMENSION_FAILED_COUNT_KEY = "failed_count"
DIMENSION_TOTAL_COUNT_KEY = "total_count"
DIMENSION_SUM_VALUE_KEY = "sum_value"  # For statistical validators weighted calculations
# Value of the one row an unevaluated dimension column reports: its query never returned a group.
DIMENSION_NOT_EVALUATED_LABEL = "(not evaluated)"


def reportable_bound(bound: object) -> float | None:
    """A bound as a result reports it: unset bounds resolve to ∓inf and date bounds to a date,
    and neither fits the numeric `minBound`/`maxBound` fields, so both are left out."""
    if isinstance(bound, bool) or not isinstance(bound, (int, float)) or math.isinf(bound):
        return None
    return float(bound)


def elapsed_ms(start: float) -> float:
    """Milliseconds elapsed since a `time.perf_counter()` reading"""
    return (time.perf_counter() - start) * 1000


# A trace or message is stored in the result, both search indexes and every search response, and
# drivers put whole SQL statements and bound parameters in them, so both are capped.
MAX_STACK_TRACE_CHARS = 16_000
MAX_ERROR_MESSAGE_CHARS = 2_000
TRUNCATION_MARKER = "... [truncated {count} characters]\n"


def _root_error_type(exc: BaseException) -> str:
    """Name of the driver exception behind a SQLAlchemy error, or of the exception itself

    SQLAlchemy wraps the driver's exception (e.g. psycopg2 `QueryCanceled` for a statement
    timeout) and keeps it on `orig`; our validators also re-raise as a bare `SQLAlchemyError`
    with the wrapped one chained behind it. The driver type is what says what went wrong.
    """
    seen: set[int] = set()
    current: BaseException | None = exc
    while current is not None and id(current) not in seen:
        seen.add(id(current))
        orig = getattr(current, "orig", None)
        if orig is not None:
            return type(orig).__name__
        if not isinstance(current, SQLAlchemyError):
            break
        current = current.__cause__ or current.__context__
    return type(exc).__name__


def _keep_head(text: str, limit: int) -> str:
    return text if len(text) <= limit else text[:limit] + TRUNCATION_MARKER.format(count=len(text) - limit).rstrip()


def _keep_tail(text: str, limit: int) -> str:
    # The raising frame and the exception line are at the end of a traceback.
    return text if len(text) <= limit else TRUNCATION_MARKER.format(count=len(text) - limit) + text[-limit:]


def error_details(exc: BaseException | None) -> TestCaseErrorDetails | None:
    """Structured details of the exception that aborted a test run"""
    if exc is None:
        return None
    return TestCaseErrorDetails(
        errorType=_root_error_type(exc),
        message=_keep_head(str(exc), MAX_ERROR_MESSAGE_CHARS),
        stackTrace=_keep_tail("".join(traceback.format_exception(exc)), MAX_STACK_TRACE_CHARS),
    )


class TestEvaluation(TypedDict, total=False):
    """Result of evaluating a test condition

    Attributes:
        matched: Whether the test passed
        passed_rows: Number of rows that passed the test
        failed_rows: Number of rows that failed the test
        total_rows: Total number of rows (optional, test-specific)
    """

    matched: bool
    passed_rows: int | None
    failed_rows: int | None
    total_rows: int | None


class DimensionInfo(TypedDict):
    """Information about a dimension for result formatting

    Attributes:
        dimension_name: Name of the dimension column
        dimension_value: Value of this dimension group
    """

    dimension_name: str
    dimension_value: str


class BaseTestValidator(ABC):
    """Abstract class for test case handlers
    The runtime_parameter_setter is run after the test case is created to set the runtime parameters.
    This can be useful to resolve complex test parameters based on the parameters given by the user.
    """

    # Memoized reading of the failure threshold parameters. Declared on the class so that
    # validators overriding __init__ without calling super() still get the default.
    _failure_threshold: FailureThreshold | None = None
    _min_rows_per_dimension: float | None = None

    # Memoized reading of the evaluation scope, and the last widening the threshold produced as
    # `(effective bounds, configured bounds)`. Declared on the class for the same reason.
    _evaluation_scope: EvaluationScopeRuntimeParameters | None = None
    _bound_widening: tuple[tuple, tuple] | None = None

    # How this validator's metric behaves once only part of the table is read. Overridden by
    # validators whose metric a sample distorts, so the result message can say so.
    SAMPLING_STABILITY: SamplingStability = SamplingStability.STABLE

    # Whether the test runs its own SQL against the table rather than reading the sampled
    # dataset. Rule-library and custom SQL tests do, and the message has to say so.
    BYPASSES_SAMPLER: bool = False

    # Whether this validator reads `threshold` as a deviation the verdict tolerates. Overridden
    # by the validators whose `threshold` means something else, so their results do not record a
    # tolerance they never applied.
    THRESHOLD_IS_TOLERANCE: bool = True

    def __init__(
        self,
        runner: QueryRunner | PandasRunner,
        test_case: TestCase,
        execution_date: Timestamp,
    ) -> None:
        self.runner = runner
        self.test_case = test_case
        self.execution_date = execution_date

    def is_dimensional_test(self) -> bool:
        """Check if test case has dimension columns configured for dimensional analysis

        Returns:
            bool: True if this test should be executed with dimensional grouping
        """
        return (
            hasattr(self.test_case, "dimensionColumns")
            and self.test_case.dimensionColumns is not None
            and len(self.test_case.dimensionColumns) > 0
        )

    def _get_top_dimensions(self) -> int:
        value = getattr(self.test_case, "topDimensions", None)
        if not value or value < 1:
            return DEFAULT_TOP_DIMENSIONS
        return min(value, MAX_TOP_DIMENSIONS)

    def run_validation(self) -> TestCaseResult:
        """Template method defining the validation flow with optional dimensional analysis

        This method orchestrates the overall validation process:
        1. Execute the main validation logic (overall results)
        2. Add dimensional results if configured

        Child classes can override this method to provide custom validation logic.
        If not overridden, this template method provides the default dimensional behavior.

        Returns:
            TestCaseResult: The test case result with optional dimensional results
        """
        # Execute the main validation logic (overall results)
        test_result = self._run_validation()
        if test_result.result:
            test_result.result = self.with_evaluation_scope(test_result.result, test_result.testCaseStatus)
        test_result.evaluationScope = self.result_evaluation_scope(test_result.testCaseStatus)
        test_result.appliedThreshold = self.result_applied_threshold(test_result.testCaseStatus)

        # Add dimensional results if configured
        if self.is_dimensional_test():
            logger.debug("Executing dimensional validation for test case: %s", self.test_case.fullyQualifiedName)
            logger.debug("Dimension columns: %s", self.test_case.dimensionColumns)

            try:
                dimension_results = self._run_dimensional_validation()
                if dimension_results:
                    logger.debug("Dimensional validation completed with %d results", len(dimension_results))

                    test_case_dimension_results = self._convert_to_test_case_dimension_results(
                        dimension_results, test_result
                    )

                    test_result.dimensionResults = test_case_dimension_results
                    logger.debug("Attached %d dimension results to main test result", len(test_case_dimension_results))
                    self._roll_up_dimension_results(test_result, test_case_dimension_results)
                    self._report_unevaluated_dimensions(test_result, test_case_dimension_results)
                else:
                    logger.debug("Dimensional validation completed with no results")

            except Exception as exc:
                logger.warning("Dimensional validation failed for %s: %s", self.test_case.fullyQualifiedName, exc)
                logger.debug(traceback.format_exc())

        return test_result

    def get_dimension_failure_policy(self) -> DimensionFailurePolicy:
        """Read how the dimension group verdicts roll up into the test case status

        A test case that does not set the parameter, or sets a value this agent does not know,
        keeps `OVERALL_ONLY`: the status it had before the policy existed.
        """
        # Read through `str` with a `str` default, so it is always a string. The helper's
        # annotation cannot express that.
        raw_policy = cast(
            "str",
            self.get_test_case_param_value(
                self.test_case.parameterValues or [],
                DIMENSION_FAILURE_POLICY_PARAM,
                str,
                default=DimensionFailurePolicy.OVERALL_ONLY.value,
            ),
        )
        try:
            return DimensionFailurePolicy(raw_policy.upper())
        except ValueError:
            logger.warning(
                "Unknown %s '%s' for %s. Rolling dimension results up as %s.",
                DIMENSION_FAILURE_POLICY_PARAM,
                raw_policy,
                self.test_case.fullyQualifiedName,
                DimensionFailurePolicy.OVERALL_ONLY.value,
            )
            return DimensionFailurePolicy.OVERALL_ONLY

    def get_min_rows_per_dimension(self) -> float:
        """Rows a dimension group needs to take part in the `ANY_DIMENSION` roll-up

        Only a PERCENTAGE threshold is distorted by a small group: 1 violation in a 3-row group is
        33%. An ABSOLUTE threshold compares the same violation count whatever the group size, and
        under `OVERALL_ONLY` nothing rolls up, so both read 0 and exempt nothing. The parameters
        cannot change while the test case runs, so the reading is memoized like the threshold.
        """
        minimum = self._min_rows_per_dimension
        if minimum is None:
            minimum = self._min_rows_per_dimension = self._read_min_rows_per_dimension()
        return minimum

    def _read_min_rows_per_dimension(self) -> float:
        """Parse `minRowsPerDimension`, falling back to exempting no group"""
        if self.get_dimension_failure_policy() is not DimensionFailurePolicy.ANY_DIMENSION:
            return 0.0
        if self.get_failure_threshold().unit is not ThresholdUnit.PERCENTAGE:
            return 0.0

        try:
            raw_minimum = self.get_test_case_param_value(
                self.test_case.parameterValues or [], MIN_ROWS_PER_DIMENSION_PARAM, float, default=0.0
            )
        except (TypeError, ValueError):
            raw_minimum = None
        minimum = raw_minimum if isinstance(raw_minimum, float) else None

        # Infinity would exempt every group and silently turn ANY_DIMENSION into OVERALL_ONLY.
        if minimum is None or not thresholds.is_usable(minimum):
            logger.warning(
                "Unreadable or out of range %s '%s' for %s. It has to be a finite, non-negative "
                "number. Rolling every dimension group up.",
                MIN_ROWS_PER_DIMENSION_PARAM,
                raw_minimum,
                self.test_case.fullyQualifiedName,
            )
            return 0.0
        return minimum

    def _is_excluded_from_roll_up(self, group_rows: int | None) -> bool:
        """Whether a dimension group is too small to fail the test case under `ANY_DIMENSION`"""
        minimum = self.get_min_rows_per_dimension()
        return bool(minimum) and group_rows is not None and group_rows < minimum

    def _roll_up_dimension_results(
        self,
        test_result: TestCaseResult,
        dimension_results: list[TestCaseDimensionResult],
    ) -> None:
        """Fail a passing test case when a dimension group failed and the policy asks for it

        Only a `Success` is ever turned into a `Failed`: an aborted run computed nothing to roll
        up, and a failed one already is. A failed aggregate still gets the explanation for any
        excluded failing groups. The `Others` group takes part like any other group, but it is the
        aggregate of every group beyond `topDimensions`, so those groups are only ever checked
        together.

        A group below `minRowsPerDimension` keeps its own `Failed` status but does not fail the
        test case. The message names it, so a failing small group is never silently ignored.
        """
        if test_result.testCaseStatus is TestCaseStatus.Aborted:
            return
        if self.get_dimension_failure_policy() is not DimensionFailurePolicy.ANY_DIMENSION:
            return

        failed_groups: list[str] = []
        excluded_failed_groups: list[str] = []
        for dimension_result in dimension_results:
            if dimension_result.testCaseStatus is not TestCaseStatus.Failed:
                continue
            if dimension_result.excludedFromRollUp:
                excluded_failed_groups.append(dimension_result.dimensionKey)
            else:
                failed_groups.append(dimension_result.dimensionKey)

        sentences = []
        if failed_groups and test_result.testCaseStatus is TestCaseStatus.Success:
            test_result.testCaseStatus = TestCaseStatus.Failed
            if test_result.result:
                test_result.result = test_result.result.replace(
                    result_messages.verdict(True), "so the aggregate passed", 1
                )
            sentences.append(result_messages.dimension_rollup_sentence(failed_groups))
        if excluded_failed_groups:
            sentences.append(
                result_messages.excluded_dimensions_sentence(excluded_failed_groups, self.get_min_rows_per_dimension())
            )
        if not sentences:
            return

        rollup = " ".join(sentences)
        test_result.result = f"{test_result.result} {rollup}" if test_result.result else rollup

    @staticmethod
    def _report_unevaluated_dimensions(
        test_result: TestCaseResult,
        dimension_results: list[TestCaseDimensionResult],
    ) -> None:
        """Name the dimension columns that could not be evaluated in the test case message

        An aborted dimension never produced a verdict, so it does not change the test case status
        under any policy: the status is the aggregate's, rolled up with the groups that were
        evaluated. Saying so in the message keeps a timed out dimension from passing unnoticed.
        """
        if test_result.testCaseStatus is TestCaseStatus.Aborted:
            return

        unevaluated = [
            dimension_value.name
            for dimension_result in dimension_results
            if dimension_result.testCaseStatus is TestCaseStatus.Aborted
            for dimension_value in dimension_result.dimensionValues
        ]
        if not unevaluated:
            return

        sentence = result_messages.unevaluated_dimensions_sentence(unevaluated)
        test_result.result = f"{test_result.result} {sentence}" if test_result.result else sentence

    def _rollback_session(self) -> None:
        """Leave the session usable after a failed query

        Postgres aborts the whole transaction on an error, so without a rollback every later
        query on the session -- the next dimension column, the next test case -- fails too.
        Pandas runners have no session and nothing to roll back.
        """
        session = getattr(self.runner, "session", None)
        if session is None:
            return
        try:
            session.rollback()
        except Exception as exc:
            logger.debug("Could not roll back the session after a failed dimensional query: %s", exc)

    def _aborted_dimension_result(self, dimension_column: str, exc: BaseException) -> DimensionResult:
        """The one row a dimension column reports when its grouped query could not run

        It has no group to describe, so it carries the column under a placeholder value and the
        error as its message. A SQLAlchemy error spells out the whole statement it ran, so the
        driver's own error is reported instead: that is the part that says what went wrong.
        """
        cause = getattr(exc, "orig", None) or exc
        return self.get_dimension_result_object(
            dimension_values={dimension_column: DIMENSION_NOT_EVALUATED_LABEL},
            test_case_status=TestCaseStatus.Aborted,
            result=(
                f"Dimension {dimension_column} could not be evaluated ({_root_error_type(exc)}): "
                f"{_keep_head(str(cause).strip(), MAX_ERROR_MESSAGE_CHARS)}"
            ),
            test_result_value=[],
        )

    def result_with_failed_samples(self, result: TestCaseResultResponse) -> None:  # noqa: B027
        """Hook for failed row sampling. No-op by default.

        Overridden by FailedSampleValidatorMixin to fetch and stash
        failed row samples on the validator instance.
        """

    @abstractmethod
    def _run_validation(self) -> TestCaseResult:
        """Execute the specific test validation logic

        This method should contain the core validation logic that was previously
        in the run_validation method of child classes.

        Returns:
            TestCaseResult: The test case result for the overall validation
        """
        raise NotImplementedError

    def _run_dimensional_validation(self) -> list[DimensionResult]:
        """Execute dimensional validation for this test

        Default implementation that delegates to _execute_dimensional_validation
        for each dimension column. This provides a common pattern across validators.

        The new approach runs separate queries for each dimension column instead of
        combining them with GROUP BY. For example, if dimensionColumns = ["country", "age"],
        this method will:
        1. Run one query: GROUP BY country -> {"Spain": result1, "Argentina": result2}
        2. Run another query: GROUP BY age -> {"10": result3, "12": result4}

        Override this method only if you need completely different dimensional logic.
        Most validators should just implement _execute_dimensional_validation instead.

        A dimension column whose query fails -- a database error, a timeout, a column that no
        longer exists -- reports one `Aborted` row instead of disappearing, and the other columns
        still run. A validator that does not support dimensions reports nothing, as before.

        Returns:
            List[DimensionResult]: List of dimension-specific test results
        """
        dimension_columns = self.test_case.dimensionColumns or []
        if not dimension_columns:
            return []

        try:
            column: SQALikeColumn | Column = self.get_column()
            test_params = self._get_test_parameters()
            metrics_to_compute = self._get_metrics_to_compute(test_params)
            top_n = self._get_top_dimensions()
        except Exception as exc:
            logger.warning("Error preparing dimensional validation: %s", exc)
            logger.debug(traceback.format_exc())
            return [self._aborted_dimension_result(dimension_column, exc) for dimension_column in dimension_columns]

        dimension_results = []
        for dimension_column in dimension_columns:
            try:
                dimension_col = self.get_column(dimension_column)
                dimension_results.extend(
                    self._execute_dimensional_validation(column, dimension_col, metrics_to_compute, test_params, top_n)
                )
            except NotImplementedError:
                logger.warning("%s does not support dimensional validation", self.__class__.__name__)
                return []
            except Exception as exc:
                logger.warning(f"Error executing dimensional query for column {dimension_column}: {exc}")
                logger.debug(traceback.format_exc())
                self._rollback_session()
                dimension_results.append(self._aborted_dimension_result(dimension_column, exc))

        return dimension_results

    def _get_test_parameters(self) -> dict:
        """Get test-specific parameters from test case

        Default implementation returns empty dict. Override in child classes
        that need to extract and process test parameters.

        Returns:
            dict: Test parameters, or empty dict if validator has no parameters.
        """
        return {}

    def _get_metrics_to_compute(self, test_params: dict | None = None) -> dict:
        """Get metrics that need to be computed for this test

        Default implementation returns empty dict. Override in child classes
        that implement dimensional validation.

        Args:
            test_params: Optional test parameters (may affect which metrics to compute)

        Returns:
            dict: Dictionary mapping metric names to Metrics enum values
                  e.g., {"MIN": Metrics.min} or {"COUNT": Metrics.valuesCount, "UNIQUE_COUNT": Metrics.uniqueCount}
        """
        return {}

    def get_column(self, column_name: str | None = None) -> SQALikeColumn | Column:
        """Get column object from column_name. If no column_name is present,
        it returns the main column for the test.

        Uses cooperative multiple inheritance. Implementation provided by
        SQAValidatorMixin or PandasValidatorMixin via MRO chain.
        Concrete validators must inherit from one of these mixins.

        Returns:
            Column object (sqlalchemy.Column or SQALikeColumn depending on mixin)
        """
        return super().get_column(column_name)  # type: ignore

    def _execute_dimensional_validation(
        self,
        column: SQALikeColumn | Column,
        dimension_col: SQALikeColumn | Column,
        metrics_to_compute: dict,
        test_params: dict | None,
        top_n: int = DEFAULT_TOP_DIMENSIONS,
    ) -> list[DimensionResult]:
        """Execute dimensional validation query for a single dimension column

        Must be implemented by child classes to support dimensional validation.

        Args:
            column: The column being tested (e.g., revenue)
            dimension_col: The dimension column to group by (e.g., region)
            metrics_to_compute: Dict mapping metric names to Metrics enum values
            test_params: Test parameters including bounds, allowed values, etc.
            top_n: Number of top dimension values before grouping as "Others"

        Returns:
            List[DimensionResult]: List of dimension results for each dimension value

        Raises:
            NotImplementedError: If child class doesn't override this method
        """
        raise NotImplementedError(
            f"{self.__class__.__name__} must implement _execute_dimensional_validation() for dimensional validation"
        )

    def _evaluate_test_condition(self, metric_values: dict, test_params: dict | None = None) -> TestEvaluation:
        """Evaluate the test condition based on computed metrics

        This is the core logic that determines if the test passes or fails.
        Override in child classes to implement test-specific evaluation logic.

        Default implementation raises NotImplementedError. Validators that have been
        migrated to the new pattern should override this method.

        Args:
            metric_values: Dictionary with Metrics enum names as keys
                          e.g., {"COUNT": 100, "MEAN": 42.5}
            test_params: Optional test parameters (bounds, allowed values, etc.)
                        Some validators don't need parameters (e.g., uniqueness test)

        Returns:
            TestEvaluation: TypedDict with keys:
                - matched: bool - whether test passed
                - passed_rows: Optional[int] - number of passing rows (None for statistical tests)
                - failed_rows: Optional[int] - number of failing rows (None for statistical tests)
                - total_rows: Optional[int] - total row count (None for statistical tests)

        Raises:
            NotImplementedError: If child class doesn't override this method
        """
        raise NotImplementedError(f"{self.__class__.__name__} must implement _evaluate_test_condition()")

    def get_failure_threshold(self) -> FailureThreshold:
        """Read the failure threshold and the unit it is expressed in

        Both parameters are optional. A test case that does not set them tolerates no
        deviation at all (`0` ABSOLUTE), which is the verdict tests had before thresholds
        were introduced. Both threshold semantics read this same configuration: the row
        tolerance counts violating rows, the deviation tolerance widens the bounds of a
        statistic or the delta around an expected value.

        The parameters cannot change while the test case runs, so the reading is memoized:
        it is asked for once per dimension row, and a misconfigured test case would
        otherwise log the same warning once per call.

        Returns:
            FailureThreshold: the tolerated deviation and its unit
        """
        threshold = self._failure_threshold
        if threshold is None:
            threshold = self._failure_threshold = self._read_failure_threshold()
        return threshold

    def _read_failure_threshold(self) -> FailureThreshold:
        """Parse the threshold parameters, falling back to tolerating no deviation"""
        param_values = self.test_case.parameterValues or []

        try:
            raw_threshold = self.get_test_case_param_value(param_values, THRESHOLD_PARAM, float, default=0.0)
        except (TypeError, ValueError):
            logger.warning(
                "Unreadable %s for %s. Tolerating no deviation.",
                THRESHOLD_PARAM,
                self.test_case.fullyQualifiedName,
            )
            return FailureThreshold()

        # The parameter is read through `float`, so anything else is a test case without the
        # parameter set and tolerates no deviation.
        threshold = raw_threshold if isinstance(raw_threshold, float) else 0.0

        if not thresholds.is_usable(threshold):
            logger.warning(
                "Out of range %s '%s' for %s. A threshold is a tolerance, so it has to be a finite, "
                "non-negative number. Tolerating no deviation.",
                THRESHOLD_PARAM,
                threshold,
                self.test_case.fullyQualifiedName,
            )
            return FailureThreshold()

        return FailureThreshold(value=threshold, unit=self.get_threshold_unit())

    def get_threshold_unit(self) -> ThresholdUnit:
        """Parse `thresholdUnit`, falling back to ABSOLUTE when it is unset or unknown

        Readable on its own for the tests whose `threshold` is not a failure tolerance, and so
        cannot go through `get_failure_threshold()`.
        """
        raw_unit = self.get_test_case_param_value(
            self.test_case.parameterValues or [], THRESHOLD_UNIT_PARAM, str, default=ThresholdUnit.ABSOLUTE.value
        )
        unit_value = raw_unit if isinstance(raw_unit, str) else ThresholdUnit.ABSOLUTE.value
        try:
            return ThresholdUnit(unit_value.upper())
        except ValueError:
            logger.warning(
                "Unknown %s '%s' for %s. Reading the threshold as %s.",
                THRESHOLD_UNIT_PARAM,
                unit_value,
                self.test_case.fullyQualifiedName,
                ThresholdUnit.ABSOLUTE.value,
            )
            return ThresholdUnit.ABSOLUTE

    def _needs_row_count(self) -> bool:
        """Whether the total row count has to be computed

        Row level reporting needs it, and so does a percentage threshold: without the
        denominator there is nothing to compute the share of failing rows against.
        """
        if self.test_case.computePassedFailedRowCount:
            return True
        return self.get_failure_threshold().unit is ThresholdUnit.PERCENTAGE

    def _run_results_with_row_count(self, metric: Metrics, column, **kwargs) -> dict:
        """Compute a violation count, and the row count denominator when one is needed

        The denominator is only computed when `_needs_row_count()` asks for it, so an
        ABSOLUTE threshold never pays for a metric its verdict does not read.

        Args:
            metric: metric counting the rows that break the test condition
            column: column the test runs against
            **kwargs: props to pass to the violation metric at runtime

        Returns:
            dict: metric values keyed by `Metrics` enum name, ready to be evaluated
        """
        if not self._needs_row_count():
            return {metric.name: self._run_results(metric, column, **kwargs)}  # type: ignore

        return self._run_results_and_row_count(metric, column, **kwargs)

    def _run_results_and_row_count(self, metric: Metrics, column, **kwargs) -> dict:
        """Compute the violation count and the row count denominator together

        Two passes over the dataset by default. Validators whose runner can compute both
        at once - SQA folds them into a single `SELECT` - override this.

        Args:
            metric: metric counting the rows that break the test condition
            column: column the test runs against
            **kwargs: props to pass to the violation metric at runtime

        Returns:
            dict: metric values keyed by `Metrics` enum name
        """
        # Local import: the registry reaches back into this module through
        # `metadata.utils.importer`, so importing it at module level is a cycle.
        from metadata.profiler.metrics.registry import Metrics as MetricsRegistry

        return {
            metric.name: self._run_results(metric, column, **kwargs),  # type: ignore
            MetricsRegistry.rowCount.name: self.get_row_count(),  # type: ignore
        }

    def _apply_row_threshold(self, violations: int | None, denominator: int | None) -> bool:
        """Check a violation count against the test case failure threshold

        ABSOLUTE tolerates `threshold` violations. PERCENTAGE tolerates `threshold` percent
        of `denominator`; an empty denominator has nothing to violate, so it passes instead
        of dividing by zero.

        Args:
            violations: Number of rows that broke the test condition
            denominator: Rows the violations are counted against. Validator specific: tests
                         that only look at non-null values count against those, not the
                         table row count.

        Returns:
            bool: True if the test passes
        """
        violations = violations or 0
        threshold = self.get_failure_threshold()

        if threshold.unit is ThresholdUnit.PERCENTAGE:
            if not denominator:
                return True
            # Compare rows to the rows the percentage allows. Dividing the violations first goes
            # through an inexact float (7 / 100 * 100 is 7.000000000000001) and fails a count
            # sitting exactly on the threshold; Decimal keeps a typed 7 or 2.9 exact.
            allowed = Decimal(str(threshold.value)) / 100 * denominator
            return violations <= allowed

        return violations <= threshold.value

    def get_evaluation_scope(self) -> EvaluationScopeRuntimeParameters:
        """What this test case was actually measured against

        Injected by `EvaluationScopeParamsSetter`, like every other runtime parameter. A test
        case run without it -- a unit test building a validator by hand, or a caller that does
        not go through the test suite interface -- falls back to the full table, which is the
        scope a table with no sampling and no partitioning has.

        Returns:
            EvaluationScopeRuntimeParameters: the resolved sample and partition
        """
        scope = self._evaluation_scope
        if scope is None:
            try:
                scope = self.get_runtime_parameters(EvaluationScopeRuntimeParameters)
            except ValueError:
                logger.debug(
                    "No evaluation scope for %s. Reporting the result as measured on the full table.",
                    self.test_case.fullyQualifiedName,
                )
                scope = EvaluationScopeRuntimeParameters()
            self._evaluation_scope = scope
        return scope

    def evaluation_scope_sentence(self) -> str:
        """The sentence every result message ends with: which rows the verdict was measured on"""
        return result_messages.scope_sentence(
            self.get_evaluation_scope(),
            stability=self.SAMPLING_STABILITY,
            bypasses_sampler=self.BYPASSES_SAMPLER,
            threshold=self.get_failure_threshold(),
        )

    def with_evaluation_scope(self, message: str, status: TestCaseStatus | None) -> str:
        """Append the sampling and partition provenance to a result message

        An aborted test case computed nothing, so there is no population to qualify: its message
        is the error and is left alone. Provenance is reporting, never a verdict, so a scope
        that cannot be rendered leaves the message as it was rather than failing the run.
        """
        if not message or status is TestCaseStatus.Aborted:
            return message
        try:
            return f"{message} {self.evaluation_scope_sentence()}"
        except Exception as exc:
            logger.debug("Could not describe the evaluation scope of %s: %s", self.test_case, exc)
            return message

    def result_evaluation_scope(self, status: TestCaseStatus | None) -> TestCaseEvaluationScope | None:
        """The scope to record on the result, or none for an aborted run, which read no rows

        Like the scope sentence, this is reporting: a scope that cannot be resolved is left off
        the result rather than failing the run.
        """
        if status is TestCaseStatus.Aborted:
            return None
        try:
            return self.get_evaluation_scope().to_result_scope(self.BYPASSES_SAMPLER)
        except Exception as exc:
            logger.debug("Could not record the evaluation scope of %s: %s", self.test_case, exc)
            return None

    def result_applied_threshold(self, status: TestCaseStatus | None) -> TestCaseAppliedThreshold | None:
        """The threshold to record on the result, as this run read it

        The verdict is only readable next to the tolerance it was taken under, and the test case
        can be edited between this run and the next one. The snapshot is taken here, from the
        parameters the evaluator itself read, rather than left for the server to re-read from the
        test case: an edit landing in between would otherwise be attributed to this run.

        An aborted run took no verdict, so it applied no threshold, and neither did a test whose
        `threshold` is not a tolerance. Like the evaluation scope, this is reporting: a threshold
        that cannot be read is left off rather than failing the run.
        """
        if status is TestCaseStatus.Aborted or not self.THRESHOLD_IS_TOLERANCE:
            return None
        try:
            threshold = self.get_failure_threshold()
            return TestCaseAppliedThreshold(
                value=threshold.value,
                unit=ResultThresholdUnit(threshold.unit.value),
            )
        except Exception as exc:
            logger.debug("Could not record the applied threshold of %s: %s", self.test_case, exc)
            return None

    @staticmethod
    def _dimension_prefix(dimension_info: DimensionInfo | None) -> str:
        """`Dimension country=Spain: ` for a dimensional row, nothing for the overall result"""
        if not dimension_info:
            return ""
        return f"Dimension {dimension_info['dimension_name']}={dimension_info['dimension_value']}: "

    def _matched(self, metric_values: dict, test_params: dict | None = None) -> bool:
        """Re-evaluate the verdict so a message can state it

        `_format_result_message` is only handed the metrics, but a message that does not say
        whether the test passed leaves the reader to work it out from the numbers. Re-evaluating
        is free: `_evaluate_test_condition` is arithmetic on metrics that are already computed.
        """
        return bool(self._evaluate_test_condition(metric_values, test_params).get("matched"))

    def format_violation_message(
        self,
        violations: int | None,
        population: int | None,
        violation_noun: str,
        matched: bool,
        dimension_info: DimensionInfo | None = None,
    ) -> str:
        """Message for a row-tolerance test: violations, population, threshold, verdict

        Args:
            violations: rows that broke the test condition
            population: rows they were counted against, None when the validator did not count it
            violation_noun: what the violating rows are, e.g. "null rows"
            matched: the verdict
            dimension_info: dimension details, for a dimensional row

        Returns:
            str: e.g. "Found 120 null rows out of 9,981 evaluated (1.20%). Threshold is 1.00%,
                 so this test failed."
        """
        return self._dimension_prefix(dimension_info) + result_messages.violation_sentence(
            violations,
            population,
            violation_noun,
            self.get_failure_threshold(),
            matched,
        )

    def format_statistic_message(
        self,
        statistic: str,
        value,
        effective_bounds: tuple[float | None, float | None],
        matched: bool,
        dimension_info: DimensionInfo | None = None,
        noun: str = "metric units",
    ) -> str:
        """Message for a deviation test against bounds: statistic, bounds, widening, verdict

        Args:
            statistic: what was measured, e.g. "Mean of `amount`"
            value: the observed value
            effective_bounds: the bounds the value was evaluated against, threshold included
            matched: the verdict
            dimension_info: dimension details, for a dimensional row
            noun: units of an absolute deviation

        Returns:
            str: e.g. "Mean of `amount` is 87.4. Expected between 90 and 110, widened by a 5%
                 tolerance to 85.5 and 115.5, so this test passed."
        """
        return self._dimension_prefix(dimension_info) + result_messages.statistic_sentence(
            statistic,
            value,
            self.configured_bounds(effective_bounds),
            effective_bounds,
            self.get_failure_threshold(),
            matched,
            noun,
        )

    def format_expected_value_message(
        self,
        statistic: str,
        value,
        expected,
        matched: bool,
        dimension_info: DimensionInfo | None = None,
        noun: str = "rows",
    ) -> str:
        """Message for a deviation test against an exact value: statistic, expectation, verdict

        Args:
            statistic: what was measured, e.g. "Row count"
            value: the observed value
            expected: the value the test case expects
            matched: the verdict
            dimension_info: dimension details, for a dimensional row
            noun: units of an absolute deviation

        Returns:
            str: e.g. "Row count is 9,981. Expected 10,000, with a 1.00% tolerance, so this test
                 passed."
        """
        return self._dimension_prefix(dimension_info) + result_messages.expected_value_sentence(
            statistic,
            value,
            expected,
            self.get_failure_threshold(),
            matched,
            noun,
        )

    def column_label(self, fallback: str = "the column") -> str:
        """The column under test, backticked, for a result message"""
        try:
            column_name = entity_link.get_column_name_or_none(self.test_case.entityLink.root)
        except Exception:  # pragma: no cover - a malformed entity link is not worth failing a test case for
            column_name = None
        return f"`{column_name}`" if column_name else fallback

    def _format_result_message(
        self,
        metric_values: dict,
        dimension_info: DimensionInfo | None = None,
        test_params: dict | None = None,
    ) -> str:
        """Format the result message for the test

        Override in child classes to provide human-readable test results.

        Default implementation raises NotImplementedError. Validators that have been
        migrated to the new pattern should override this method.

        Args:
            metric_values: Dictionary with Metrics enum names as keys
            dimension_info: Optional dimension details for dimensional results
            test_params: Optional test parameters (for displaying bounds, thresholds, etc.)

        Returns:
            str: Formatted result message

        Raises:
            NotImplementedError: If child class doesn't override this method
        """
        raise NotImplementedError(f"{self.__class__.__name__} must implement _format_result_message()")

    def _extract_dimension_value(self, row: dict) -> str:
        """Extract and format dimension value from result row

        Args:
            row: Result row from dimensional query

        Returns:
            str: Formatted dimension value (NULL label if value is None)
        """
        return str(row[DIMENSION_VALUE_KEY]) if row[DIMENSION_VALUE_KEY] is not None else DIMENSION_NULL_LABEL

    def _build_metric_values_from_row(
        self,
        row: dict,
        metrics_to_compute: dict,
        test_params: dict | None = None,
    ) -> dict:
        """Build metric_values dictionary from result row

        Args:
            row: Result row from dimensional query
            metrics_to_compute: Metrics that were computed (keys are enum names)
            test_params: Optional test parameters for conditional metric inclusion

        Returns:
            dict: Metric values with enum names as keys, defaulting to 0 for missing values
        """
        return {metric_name: row.get(metric_name, 0) or 0 for metric_name in metrics_to_compute.keys()}  # noqa: SIM118

    def _build_dimension_metric_values(
        self,
        row: dict,
        metrics_to_compute: dict,
        test_params: dict | None = None,
    ) -> dict | None:
        """Hook for custom metric extraction in dimensional validation.

        Override in child classes that need custom metric extraction logic,
        such as None-skipping or adding extra keys from the row.

        Return None to skip the row.
        """
        return self._build_metric_values_from_row(row, metrics_to_compute, test_params)

    def _process_dimension_rows(
        self,
        result_rows,
        dimension_col_name: str,
        metrics_to_compute: dict,
        test_params: dict | None,
    ) -> list["DimensionResult"]:  # noqa: UP037
        """Common loop: build metrics, evaluate, create result for each row."""
        if isinstance(self.runner, QueryRunner):
            dimension_col_name = self.runner.dimension_names.get(dimension_col_name, dimension_col_name)
        results: list[DimensionResult] = []
        for row in result_rows:
            metric_values = self._build_dimension_metric_values(row, metrics_to_compute, test_params)
            if metric_values is None:
                continue
            evaluation = self._evaluate_test_condition(metric_values, test_params)
            results.append(
                self._create_dimension_result(row, dimension_col_name, metric_values, evaluation, test_params)
            )
        return results

    def _create_dimension_result(
        self,
        row: dict,
        dimension_col_name: str,
        metric_values: dict,
        evaluation: TestEvaluation,
        test_params: dict | None = None,
    ) -> DimensionResult:
        """Create a DimensionResult from a result row

        This method encapsulates the common pattern of creating dimensional results:
        1. Extract dimension value
        2. Format result message
        3. Get test result values
        4. Create DimensionResult object

        Args:
            row: Result row from dimensional query
            dimension_col_name: Name of the dimension column
            metric_values: Computed metric values
            evaluation: Test evaluation result from _evaluate_test_condition
            test_params: Optional test parameters

        Returns:
            DimensionResult: Formatted dimension result
        """
        dimension_value = self._extract_dimension_value(row)
        status = self.get_test_case_status(bool(evaluation.get("matched")))

        result_message = self.with_evaluation_scope(
            self._format_result_message(
                metric_values,
                dimension_info=DimensionInfo(
                    dimension_name=dimension_col_name,
                    dimension_value=dimension_value,
                ),
                test_params=test_params,
            ),
            status,
        )

        test_result_values = self._get_test_result_values(metric_values)
        impact_score = row.get(DIMENSION_IMPACT_SCORE_KEY, 0.0)
        # Between validators name their bound parameters in `MIN_BOUND`/`MAX_BOUND`, and their
        # `test_params` hold the bounds each group was evaluated against under those names. Read
        # here rather than declared on this class, which would widen the subclasses' `str`.
        params = test_params or {}
        min_bound_param = getattr(self, "MIN_BOUND", None)
        max_bound_param = getattr(self, "MAX_BOUND", None)
        # The group's row count rather than the evaluation's denominator: some validators count
        # violations against the non-null values only, and the minimum is set in rows.
        group_rows = row.get(DIMENSION_TOTAL_COUNT_KEY)
        if group_rows is None:
            group_rows = evaluation.get("total_rows")

        return self.get_dimension_result_object(
            dimension_values={dimension_col_name: dimension_value},
            test_case_status=status,
            result=result_message,
            test_result_value=test_result_values,
            total_rows=evaluation["total_rows"],
            passed_rows=evaluation["passed_rows"],
            failed_rows=evaluation["failed_rows"],
            impact_score=impact_score,
            min_bound=params.get(min_bound_param) if min_bound_param else None,
            max_bound=params.get(max_bound_param) if max_bound_param else None,
            excluded_from_roll_up=self._is_excluded_from_roll_up(group_rows),
        )

    @staticmethod
    def get_test_case_param_value(
        test_case_param_vals: list[TestCaseParameterValue],
        name: str,
        type_: T,
        default: R | None = None,
        pre_processor: Callable | None = None,
    ) -> R | T | None:
        return utils.get_test_case_param_value(test_case_param_vals, name, type_, default, pre_processor)

    def get_test_case_result_object(  # pylint: disable=too-many-arguments
        self,
        execution_date: Timestamp,
        status: TestCaseStatus,
        result: str,
        test_result_value: list[TestResultValue],
        row_count: int | None = None,
        failed_rows: int | None = None,
        passed_rows: int | None = None,
        min_bound: float | None = None,
        max_bound: float | None = None,
        *,
        exc: BaseException | None = None,
    ) -> TestCaseResult:
        """Returns a TestCaseResult object with the given args

        Args:
            execution_date (Union[datetime, float]): test case execution datetime
            status (TestCaseStatus): failed, success, aborted
            result (str): test case result
            test_result_value (List[TestResultValue]): test result value to display in UI
            exc (BaseException): the exception that aborted the run; defaults to the one being handled
        Returns:
            TestCaseResult:
        """
        configured_min, configured_max = self.configured_bounds((min_bound, max_bound))
        test_case_result = TestCaseResult(
            timestamp=execution_date,  # type: ignore
            testCaseStatus=status,
            result=result,
            testResultValue=test_result_value,
            sampleData=None,
            # if users don't set the min/max bound, we'll change the inf/-inf (used for computation) to None
            minBound=None if min_bound == float("-inf") else min_bound,
            maxBound=None if max_bound == float("inf") else max_bound,
            # The window the test case asked for, kept beside the one the threshold widened it
            # into: an edit to either can no longer be read back onto this run.
            configuredMinBound=reportable_bound(configured_min),
            configuredMaxBound=reportable_bound(configured_max),
            # Validators build their Aborted result inside the `except` block that caught the error,
            # so without an explicit `exc` the exception being handled is the cause; that spares each
            # of them from threading it through.
            errorDetails=(
                error_details(exc if exc is not None else sys.exc_info()[1])
                if status == TestCaseStatus.Aborted
                else None
            ),
        )

        if (row_count is not None and row_count != 0) and (
            # we'll need at least one of these to be not None to compute the other
            (failed_rows is not None) or (passed_rows is not None)
        ):
            passed_rows = passed_rows if passed_rows is not None else (row_count - failed_rows)  # type: ignore
            failed_rows = failed_rows if failed_rows is not None else (row_count - passed_rows)
            test_case_result.passedRows = int(passed_rows)
            test_case_result.failedRows = int(failed_rows)
            test_case_result.passedRowsPercentage = float(passed_rows / row_count) * 100
            test_case_result.failedRowsPercentage = float(failed_rows / row_count) * 100  # type: ignore

        return test_case_result

    def _convert_to_test_case_dimension_results(
        self,
        dimension_results: list[DimensionResult],
        test_result: TestCaseResult,
    ) -> list[TestCaseDimensionResult]:
        """Convert DimensionResult objects to TestCaseDimensionResult objects"""
        test_case_dimension_results = []
        # Every group of a run was judged by the same threshold, so they share the run's snapshot.
        applied_threshold = test_result.appliedThreshold

        for dim_result in dimension_results:
            dimension_key = ",".join([f"{dim_val.name}={dim_val.value}" for dim_val in dim_result.dimensionValues])
            configured_min, configured_max = self.configured_bounds((dim_result.minBound, dim_result.maxBound))

            test_case_dim_result = TestCaseDimensionResult(
                id=str(uuid4()),
                testCaseResultId=test_result.id or str(uuid4()),
                testCase=None,  # Backend will populate EntityReference during retrieval using testCaseFQN
                timestamp=test_result.timestamp,
                dimensionValues=dim_result.dimensionValues,
                dimensionKey=dimension_key,
                testCaseStatus=dim_result.testCaseStatus,
                result=dim_result.result,
                testResultValue=dim_result.testResultValue,
                passedRows=dim_result.passedRows,
                failedRows=dim_result.failedRows,
                passedRowsPercentage=dim_result.passedRowsPercentage,
                failedRowsPercentage=dim_result.failedRowsPercentage,
                impactScore=dim_result.impactScore,  # Include the impact score
                minBound=dim_result.minBound,
                maxBound=dim_result.maxBound,
                configuredMinBound=reportable_bound(configured_min),
                configuredMaxBound=reportable_bound(configured_max),
                appliedThreshold=applied_threshold,
                excludedFromRollUp=dim_result.excludedFromRollUp,
            )

            test_case_dimension_results.append(test_case_dim_result)

        return test_case_dimension_results

    def are_dimension_columns_valid(self) -> bool:
        """Validate that all dimension columns exist in the target table

        Returns:
            bool: True if all dimension columns are valid, False otherwise
        """
        if not self.is_dimensional_test():
            return False  # No dimensions to validate

        if not hasattr(self, "get_column"):
            logger.warning("Validator does not support dimensional column validation")
            return False

        try:
            missing_columns = []
            for dim_col in self.test_case.dimensionColumns:
                try:
                    self.get_column(dim_col)  # type: ignore[attr-defined] - Delegates to child class
                except ValueError:
                    missing_columns.append(dim_col)
                except NotImplementedError:
                    # Child class doesn't support dimensional validation yet
                    logger.warning("Validator does not support dimensional column validation")
                    return False

            if missing_columns:
                logger.warning(
                    f"Dimensional validation skipped: Dimension columns not found in table: {', '.join(missing_columns)}"
                )
                return False

            return True  # noqa: TRY300

        except Exception as exc:
            logger.warning(f"Unable to validate dimension columns: {exc}")
            return False

    def get_dimension_result_object(
        self,
        dimension_values: dict,
        test_case_status: TestCaseStatus,
        result: str,
        test_result_value: list[TestResultValue],
        total_rows: int | None = None,
        passed_rows: int | None = None,
        failed_rows: int | None = None,
        impact_score: float | None = None,
        min_bound: float | None = None,
        max_bound: float | None = None,
        excluded_from_roll_up: bool = False,
    ) -> "DimensionResult":  # noqa: UP037
        """Returns a DimensionResult object with automatic percentage calculations

        Args:
            dimension_values: Dictionary mapping dimension column names to their values
            test_case_status: Status of the test for this dimension combination
            result: Details of test case results for this dimension combination
            test_result_value: List of test result values
            total_rows: Total number of rows in this dimension (None for statistical validators)
            passed_rows: Number of rows that passed for this dimension (None for statistical validators)
            failed_rows: Number of rows that failed for this dimension (auto-calculated if None, None for statistical validators)
            impact_score: Optional impact score for this dimension (0-1 range)
            min_bound: lower bound the dimension was evaluated against
            max_bound: upper bound the dimension was evaluated against
            excluded_from_roll_up: whether the dimension is below `minRowsPerDimension`

        Returns:
            DimensionResult: Dimension result object with calculated percentages
        """
        # Handle row counts and percentages for statistical validators
        if total_rows is None or passed_rows is None:
            passed_rows_percentage = None
            failed_rows_percentage = None
        else:
            # Row-by-row validators: calculate percentages
            if failed_rows is None:
                failed_rows = total_rows - passed_rows

            # Derive one percentage from the other to ensure they sum to 100%
            if total_rows > 0:
                passed_rows_percentage = round(passed_rows / total_rows * 100, 2)
                failed_rows_percentage = round(100 - passed_rows_percentage, 2)
            else:
                passed_rows_percentage = 0
                failed_rows_percentage = 0

        dimension_values_array = [DimensionValue(name=name, value=value) for name, value in dimension_values.items()]

        dimension_result = DimensionResult(
            dimensionValues=dimension_values_array,
            testCaseStatus=test_case_status,
            result=result,
            testResultValue=test_result_value,
            passedRows=passed_rows,
            failedRows=failed_rows,
            passedRowsPercentage=passed_rows_percentage,
            failedRowsPercentage=failed_rows_percentage,
            impactScore=round(impact_score, 4) if impact_score is not None else None,
            minBound=reportable_bound(min_bound),
            maxBound=reportable_bound(max_bound),
            # Left out rather than False, so results without the parameter stay unchanged.
            excludedFromRollUp=True if excluded_from_roll_up else None,
        )

        return dimension_result  # noqa: RET504

    def format_column_list(self, status: TestCaseStatus, cols: list):
        """Format column list based on the test status

        Args:
            cols: list of columns
        """
        if status == TestCaseStatus.Success:
            return reprlib.repr(cols)
        return cols

    def get_test_case_status(self, condition: bool) -> TestCaseStatus:
        """Returns TestCaseStatus based on condition

        Args:
            condition (bool): condition to check
        Returns:
            TestCaseStatus:
        """
        return TestCaseStatus.Success if condition else TestCaseStatus.Failed

    def get_min_bound(self, param_name: str) -> float | None:
        """get min value for max value in column test case"""
        return self.get_test_case_param_value(
            self.test_case.parameterValues,  # type: ignore
            param_name,
            float,
            default=float("-inf"),
        )

    def get_max_bound(self, param_name: str) -> float | None:
        """get max value for max value in column test case"""
        return self.get_test_case_param_value(
            self.test_case.parameterValues,  # type: ignore
            param_name,
            float,
            default=float("inf"),
        )

    def get_set_param_value(self, param_name: str) -> list:
        """An allowed or forbidden set, typed by the column it is checked against"""
        return self.get_test_case_param_value(
            self.test_case.parameterValues,  # type: ignore
            param_name,
            partial(utils.parse_set_values, column_type=self.get_set_values_type()),
        )

    def get_set_values_type(self):
        """The column type a set is parsed against, or None to keep its values as written.

        Implementation provided by SQAValidatorMixin or PandasValidatorMixin via MRO chain.
        """
        return super().get_set_values_type()  # type: ignore

    def get_bounds(self, min_param_name: str, max_param_name: str) -> tuple[float | None, float | None]:
        """Resolve the test case bounds and widen them by the failure threshold.

        The tolerance is applied here rather than in `get_min_bound`/`get_max_bound` so that it also
        holds for validators that resolve their bounds dynamically by overriding those getters.

        Args:
            min_param_name: name of the parameter holding the lower bound
            max_param_name: name of the parameter holding the upper bound

        Returns:
            tuple[float | None, float | None]: the effective bounds to evaluate the observed value against
        """
        return self.apply_bound_tolerance(self.get_min_bound(min_param_name), self.get_max_bound(max_param_name))

    def apply_bound_tolerance(
        self, min_bound: float | None, max_bound: float | None
    ) -> tuple[float | None, float | None]:
        """Widen already resolved bounds by the failure threshold.

        The bounds the test case asked for are kept alongside what they widened into, so that
        the result message can report both: a reader has to see the tolerance that was applied,
        not only the window it produced. A validator resolves its bounds once per run and hands
        the same pair to the message, so only the latest widening is worth keeping.

        Args:
            min_bound: resolved lower bound
            max_bound: resolved upper bound

        Returns:
            tuple[float | None, float | None]: the effective bounds
        """
        threshold = self.get_failure_threshold()
        effective = thresholds.apply_bound_tolerance(min_bound, max_bound, threshold.value, threshold.unit)
        self._bound_widening = (effective, (min_bound, max_bound))
        return effective

    def configured_bounds(
        self, effective_bounds: tuple[float | None, float | None]
    ) -> tuple[float | None, float | None]:
        """The bounds the test case asked for, before the threshold widened them

        Falls back to the effective bounds for a validator that never went through
        `apply_bound_tolerance`, or that widened a different pair: without a recorded widening
        for these bounds there is none to report.
        """
        widening = self._bound_widening
        # Dimension results serialize unbounded sides as None rather than infinity.
        if widening and tuple(map(reportable_bound, widening[0])) == tuple(map(reportable_bound, effective_bounds)):
            return widening[1]
        return effective_bounds

    def matches_expected(
        self, observed: float | None, expected: float | None, label: str = "the expected value"
    ) -> bool:
        """Whether `observed` matches `expected` within the failure threshold.

        Args:
            observed: value computed against the data
            expected: value the test case expects
            label: what `expected` is, used for logging only

        Returns:
            bool: True when the deviation is tolerated
        """
        threshold = self.get_failure_threshold()
        return thresholds.within_deviation(observed, expected, threshold.value, threshold.unit, label)

    def get_predicted_value(self) -> str | None:
        """Get predicted value"""
        return None

    def get_runtime_parameters(self, setter_class: type[S]) -> S:
        """Get runtime parameters"""
        for param in self.test_case.parameterValues or []:
            if param.name == setter_class.__name__:
                return setter_class.model_validate_json(param.value)
        raise ValueError(f"Runtime parameter {setter_class.__name__} not found")
