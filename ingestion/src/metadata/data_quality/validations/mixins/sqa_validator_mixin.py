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
Validator Mixin for SQA tests cases
"""

from collections.abc import Callable
from enum import Enum, auto
from typing import Any, cast

from sqlalchemy import (
    Column,
    String,
    Table,
    case,
    func,
    inspect,
    literal,
    literal_column,
    select,
)
from sqlalchemy.exc import SQLAlchemyError
from sqlalchemy.sql.elements import ColumnElement
from sqlalchemy.sql.expression import ClauseElement, FromClause

from metadata.data_quality.validations.base_test_handler import (
    DIMENSION_FAILED_COUNT_KEY,
    DIMENSION_IMPACT_SCORE_KEY,
    DIMENSION_NULL_LABEL,
    DIMENSION_OTHERS_LABEL,
    DIMENSION_TOTAL_COUNT_KEY,
    DIMENSION_VALUE_KEY,
)
from metadata.data_quality.validations.checkers.between_bounds_checker import (
    is_unbounded,
)
from metadata.data_quality.validations.impact_score import (
    DEFAULT_TOP_DIMENSIONS,
    get_impact_score_expression,
)
from metadata.data_quality.validations.mixins.protocols import HasValidatorContext
from metadata.profiler.metrics.core import add_props
from metadata.profiler.metrics.registry import Metrics
from metadata.profiler.processor.runner import QueryRunner
from metadata.sampler.sqlalchemy.sampler import original_column_name
from metadata.utils.entity_link import get_decoded_column
from metadata.utils.fqn import split_raw_name, unquote_name
from metadata.utils.logger import test_suite_logger

logger = test_suite_logger()

# Type alias for failed count builder in SQL
# Takes metric expression and total count expression, returns failed count expression
FailedCountBuilderSQA = Callable[[ClauseElement], ClauseElement]

# CTE names for dimensional queries
CTE_DIMENSION_STATS = "dimension_stats"
CTE_TOP_DIMENSIONS = "top_dimensions"
CTE_CATEGORIZED = "categorized"
CTE_DIMENSION_RAW_METRICS = "dimension_raw_metrics"  # For statistical validators: raw aggregates
CTE_DIMENSION_WITH_IMPACT = "dimension_with_impact"  # For statistical validators: metrics + impact score
CTE_FINAL_METRICS = "final_metrics"  # For final aggregated metrics

DIMENSION_GROUP_LABEL = "dimension_group"


class DataQualityQueryType(Enum):
    DIMENSIONAL = auto()
    OTHERS = auto()


class SQAValidatorMixin:
    """Validator mixin for SQA test cases"""

    def get_set_values_type(self):
        """The column's type as OpenMetadata records it, mapped to SQLAlchemy, so a set compares in that type"""
        return self.get_column().type  # type: ignore

    def get_column(self: HasValidatorContext, column_name: str | None = None) -> Column:
        """Get column object for the given column name

        Args:
            column_name: Optional column name. If None, returns the main validation column.

        Returns:
            Column: Column object
        """
        runner = cast("QueryRunner", self.runner)
        table: Table = cast(Table, inspect(runner.dataset))  # noqa: TC006
        if column_name is None:
            if runner.test_column_name is not None:
                for column in table.c:
                    if original_column_name(column) == runner.test_column_name:
                        return column
                raise ValueError(f"Cannot find column {runner.test_column_name}")
            return SQAValidatorMixin.get_column_from_list(
                self.test_case.entityLink.root,
                table.c,
            )
        return SQAValidatorMixin.get_column_from_list(
            column_name,
            table.c,
        )

    @staticmethod
    def get_column_from_list(entity_link: str, columns: list) -> Column:
        """Given a column name get the column object

        Args:
            column_name (str): Column name
        Returns:
            Column: Column object
        """
        column = get_decoded_column(entity_link)
        column_obj = next(
            (
                col
                for col in columns
                if "om_nested_path" not in getattr(col, "info", {}) and original_column_name(col) == column
            ),
            None,
        )
        if column_obj is None:
            path = tuple(unquote_name(part) for part in split_raw_name(column))
            column_obj = next(
                (
                    col
                    for col in columns
                    if (nested := getattr(col, "info", {}).get("om_nested_path"))
                    and tuple(unquote_name(part) for part in split_raw_name(nested)) == path
                ),
                None,
            )
        if column_obj is None:
            raise ValueError(f"Cannot find column {column}")
        return column_obj

    def run_query_results(
        self,
        runner: QueryRunner,
        metric: Metrics,
        column: Column | None = None,
        **kwargs: Any | None,
    ) -> int | None:
        """Run the metric query against the column

        Args:
            runner (QueryRunner): runner object witj sqlalchemy session object
            metric (Metrics): metric object
            column (Column): column object
            props_ (Optional[Any], optional): props to pass to metric object at runtime. Defaults to None.

        Raises:
            ValueError: error if no value is returned

        Returns:
            Any: value returned by the metric query
        """
        metric_obj = add_props(**kwargs)(metric.value) if kwargs else metric.value
        metric_fn = metric_obj(column).fn() if column is not None else metric_obj().fn()

        values = self._select_metrics(runner, metric_fn)

        return self._read_metric(values, metric, column)

    def run_query_results_with_row_count(
        self,
        runner: QueryRunner,
        metric: Metrics,
        column: Column,
        **kwargs: Any | None,
    ) -> dict[str, int | None]:
        """Run `metric` and the row count denominator as a single query

        A PERCENTAGE failure threshold needs the row count to divide the violation count
        by, whether or not the test case asks for row level results. Both are aggregates
        over the same dataset, so the denominator costs one more column rather than one
        more round trip.

        Args:
            runner (QueryRunner): runner object with sqlalchemy session object
            metric (Metrics): metric counting the violating rows
            column (Column): column object
            **kwargs: props to pass to the violation metric at runtime

        Returns:
            dict[str, int | None]: both values, keyed by `Metrics` enum name
        """
        metric_obj = add_props(**kwargs)(metric.value) if kwargs else metric.value

        values = self._select_metrics(
            runner,
            metric_obj(column).fn(),
            Metrics.rowCount(column).fn(),
        )

        return {
            metric.name: self._read_metric(values, metric, column),
            Metrics.rowCount.name: self._read_metric(values, Metrics.rowCount, column),
        }

    @staticmethod
    def _select_metrics(runner: QueryRunner, *metric_fns: Any) -> dict[str, Any]:
        """Run the metric expressions against the dataset in a single query"""
        try:
            row = runner.dispatch_query_select_first(*metric_fns)  # type: ignore
        except Exception as exc:
            raise SQLAlchemyError(exc)  # noqa: B904

        # An empty dataset yields no row; `_read_metric` turns the missing value into
        # the "your table might be empty" error that names the metric that came back void.
        return dict(row._mapping) if row is not None else {}

    @staticmethod
    def _read_metric(values: dict[str, Any], metric: Metrics, column: Column | None) -> int | None:
        """Read one metric out of a query result, rejecting the empty answer"""
        res = values.get(metric.name)

        if res is None:
            raise ValueError(
                f"\nQuery on table/column {column.name if column is not None else ''} returned None. Your table might be empty. "
                "If you confirmed your table is not empty and are still seeing this message you can:\n"
                "\t1. check the documentation: https://docs.open-metadata.org/v1.3.x/connectors/ingestion/workflows/data-quality/tests\n"
                "\t2. reach out to the Collate team for support"
            )

        return res

    def _compute_row_count_between(
        self,
        runner: QueryRunner,
        column: Column,
        query_filter: dict,
    ):
        """compute row count for between tests

        Args:
            runner (QueryRunner): runner
            column (Column): column
            query_filter (dict): filter to apply to the query

        Raises:
            SQLAlchemyError:

        Returns:
        """
        try:
            row = runner.dispatch_query_select_first(
                Metrics.rowCount(column).fn(),
                query_filter_=query_filter,
            )
            value = dict(row._mapping)
            res = value.get(Metrics.rowCount.name)
        except Exception as exc:
            raise SQLAlchemyError(exc)  # noqa: B904

        return res

    def _count_rows_outside(
        self,
        runner: QueryRunner,
        column: Column,
        expression: ColumnElement,
        min_bound: Any,
        max_bound: Any,
    ) -> int | None:
        """Rows whose `expression` falls outside [min_bound, max_bound]

        An unbounded side excludes nothing. With both sides unbounded no row is outside, and a
        count with no filter at all would count the whole table.
        """
        filters = [
            (expression, operator, bound)
            for operator, bound in (("lt", min_bound), ("gt", max_bound))
            if not is_unbounded(bound)
        ]
        return (
            self._compute_row_count_between(runner, column, {"filters": filters, "or_filter": True}) if filters else 0
        )

    def _compute_row_violations(self, runner: QueryRunner, violations_expr: ColumnElement) -> tuple[Any, Any]:
        """Count the rows read and the violating ones among them, in a single aggregate query

        Both counts come from the same scan so they are always counted against each other: a
        violation count read from one query and a population from another can disagree on a
        table that changed in between.

        Args:
            runner: runner with the sqlalchemy session
            violations_expr: aggregate expression counting the violating rows, built by a checker

        Returns:
            tuple[Any, Any]: rows evaluated, violating rows
        """
        try:
            row = runner.dispatch_query_select_first(
                Metrics.rowCount().fn().label(DIMENSION_TOTAL_COUNT_KEY),
                violations_expr.label(DIMENSION_FAILED_COUNT_KEY),
            )
        except Exception as exc:
            raise SQLAlchemyError(exc)  # noqa: B904

        if row is None:
            raise SQLAlchemyError("The row violation count query returned no row")

        values = dict(row._mapping)
        return values.get(DIMENSION_TOTAL_COUNT_KEY), values.get(DIMENSION_FAILED_COUNT_KEY)

    def _compute_row_count(self, runner: QueryRunner, column: Column, **kwargs):
        """compute row count

        Args:
            runner (QueryRunner): runner to run the test case against)
            column (SQALikeColumn): column to compute row count for
        """
        return self.run_query_results(runner, Metrics.rowCount, column, **kwargs)

    def _get_normalized_dimension_expression(self, dimension_col: Column) -> ColumnElement:
        """Build normalized dimension expression for dimensional validation.

        Handles NULL values and type casting for compatibility with string literals
        ('NULL', 'Others'). This prevents type mismatch errors when mixing numeric
        dimension columns with string labels.

        Uses literal_column instead of literal to inline string constants directly
        in the SQL. This avoids bind parameters in the CASE expression, which is
        critical for Trino: when this expression appears in both SELECT and GROUP BY,
        bind parameters get different positional indices, making Trino unable to
        match the two expressions as equivalent (EXPRESSION_NOT_AGGREGATE error).

        Args:
            dimension_col: The dimension column to normalize

        Returns:
            ColumnElement: Normalized dimension expression (CASE statement)
        """
        dimension_col_as_string = func.cast(dimension_col, String)
        null_label = literal_column(f"'{DIMENSION_NULL_LABEL}'")

        normalized_dimension = case(
            (dimension_col.is_(None), null_label),
            (
                func.upper(dimension_col_as_string) == null_label,
                null_label,
            ),
            else_=dimension_col_as_string,
        )

        return normalized_dimension  # noqa: RET504

    @staticmethod
    def _get_metrics_query(
        source: Any,
        dimension_expr: ColumnElement,
        metric_expressions: dict[str, ClauseElement],
        query_type: DataQualityQueryType,
        filter_clause: ColumnElement | None = None,
        failed_count_builder: Callable | None = None,
        top_n: int = DEFAULT_TOP_DIMENSIONS,
    ):
        if DIMENSION_TOTAL_COUNT_KEY not in metric_expressions:
            raise ValueError(
                f"metric_expressions must contain 'DIMENSION_TOTAL_COUNT_KEY' key"  # noqa: F541
            )
        if DIMENSION_FAILED_COUNT_KEY not in metric_expressions and failed_count_builder is None:
            raise ValueError(
                f"metric_expressions must contain 'DIMENSION_FAILED_COUNT_KEY' key"  # noqa: F541
            )

        # === Level 1: Basic Metrics CTE ===
        # Compute all metrics from metric_expressions
        basic_metrics_columns = []

        for metric_name, metric_expr in metric_expressions.items():
            basic_metrics_columns.append(metric_expr.label(metric_name))

        match query_type:
            case DataQualityQueryType.DIMENSIONAL:
                basic_metrics_columns.append(dimension_expr.label(DIMENSION_VALUE_KEY))
            case DataQualityQueryType.OTHERS:
                basic_metrics_columns.append(literal(DIMENSION_OTHERS_LABEL).label(DIMENSION_VALUE_KEY))

        query = select(*basic_metrics_columns).select_from(source)

        if filter_clause is not None:
            query = query.where(filter_clause)

        if query_type == DataQualityQueryType.DIMENSIONAL:
            query = query.group_by(dimension_expr)

        basic_metrics_cte = query.cte("basic_metrics")

        # === Level 2: Final Metrics CTE ===
        # Compute derived metrics
        final_metrics_columns = []

        match query_type:
            case DataQualityQueryType.DIMENSIONAL:
                final_metrics_columns.append(
                    getattr(basic_metrics_cte.c, DIMENSION_VALUE_KEY).label(DIMENSION_VALUE_KEY)
                )
            case DataQualityQueryType.OTHERS:
                final_metrics_columns.append(literal(DIMENSION_OTHERS_LABEL).label(DIMENSION_VALUE_KEY))

        for metric_name in metric_expressions.keys():  # noqa: SIM118
            if metric_name != DIMENSION_FAILED_COUNT_KEY:
                final_metrics_columns.append(getattr(basic_metrics_cte.c, metric_name).label(metric_name))  # noqa: PERF401

        total_count_col = getattr(basic_metrics_cte.c, DIMENSION_TOTAL_COUNT_KEY)
        failed_count_expr = (
            failed_count_builder(basic_metrics_cte, total_count_col)
            if failed_count_builder
            else getattr(basic_metrics_cte.c, DIMENSION_FAILED_COUNT_KEY)
        )

        impact_score_expr = get_impact_score_expression(failed_count_expr, total_count_col)

        final_metrics_columns.append(failed_count_expr.label(DIMENSION_FAILED_COUNT_KEY))
        final_metrics_columns.append(impact_score_expr.label(DIMENSION_IMPACT_SCORE_KEY))

        final_metrics_cte = select(*final_metrics_columns).cte("final_metrics")

        final_query = select(final_metrics_cte)

        if query_type == DataQualityQueryType.DIMENSIONAL:
            final_query = final_query.order_by(
                getattr(final_metrics_cte.c, DIMENSION_IMPACT_SCORE_KEY).desc(),
                getattr(final_metrics_cte.c, DIMENSION_VALUE_KEY).asc(),
            ).limit(top_n + 1)

        return final_query

    def _run_dimensional_validation_query(
        self: HasValidatorContext,
        source: FromClause,
        dimension_expr: ColumnElement,
        metric_expressions: dict[str, ClauseElement],
        failed_count_builder: Callable | None = None,
        others_source_builder: Callable[[list[str]], FromClause] | None = None,
        others_metric_expressions_builder: Callable[[FromClause], dict[str, ClauseElement]] | None = None,
        top_n: int = DEFAULT_TOP_DIMENSIONS,
    ) -> list[dict[str, Any]]:
        """Execute two-pass dimensional validation with metrics.

        Pass 1: Get top N+1 dimensions with full metrics
        Pass 2: If N+1 exists, compute "Others" by rerunning aggregation with optional customization

        This pattern works for all validator types:
        - Simple validators: source = runner.dataset
        - Statistical validators: source = runner.dataset
        - Median validator: source = normalized_dimension_cte, custom Others metrics (no add_props)
        - Unique validator: source = value_counts_cte, custom Others source + metrics (re-grouped)

        Args:
            source: CTE or table to aggregate from for DIMENSIONAL query
            dimension_expr: Normalized dimension expression
            metric_expressions: Dict of {metric_name: SQLAlchemy expression} for DIMENSIONAL query
            others_source_builder: Optional callable(top_values) -> FromClause for custom Others source
                                   When provided, source is pre-filtered and no additional filter applied
            others_metric_expressions_builder: Optional callable(others_source) -> Dict for custom Others metrics
                                               Useful when metrics need different expressions for Others aggregation

        Returns:
            List[Dict]: Top N dimensions + "Others" (if exists), ordered by impact score
        """
        top_n_plus_one_query = SQAValidatorMixin._get_metrics_query(
            source=source,
            dimension_expr=dimension_expr,
            metric_expressions=metric_expressions,
            query_type=DataQualityQueryType.DIMENSIONAL,
            failed_count_builder=failed_count_builder,
            top_n=top_n,
        )

        top_n_plus_one_results = self.runner.session.execute(top_n_plus_one_query).fetchall()

        result_dicts = [dict(row._mapping) for row in top_n_plus_one_results[:top_n]]

        if len(top_n_plus_one_results) > top_n:
            top_n_values = [row[DIMENSION_VALUE_KEY] for row in result_dicts]

            # Build custom source and metrics if builders provided
            if others_source_builder:
                others_source_cte = others_source_builder(top_n_values)
                # Custom source should already be pre-filtered
                others_filter = None
            else:
                others_source_cte = source
                others_filter = dimension_expr.notin_(top_n_values)

            if others_metric_expressions_builder:
                others_metrics = others_metric_expressions_builder(others_source_cte)
            else:
                others_metrics = metric_expressions

            others_query = SQAValidatorMixin._get_metrics_query(
                source=others_source_cte,
                dimension_expr=dimension_expr,  # Only used for grouping, not SELECT
                metric_expressions=others_metrics,
                query_type=DataQualityQueryType.OTHERS,
                failed_count_builder=failed_count_builder,
                filter_clause=others_filter,
                top_n=top_n,
            )

            others_result = self.runner.session.execute(others_query).fetchone()

            if others_result:
                result_dicts.append(dict(others_result._mapping))

        return result_dicts
