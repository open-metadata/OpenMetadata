# Copyright 2026 SmartMetadata authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0

from __future__ import annotations

from typing import Any

import pytest

from smartmetadata_ingestion.data_quality.builder import ValidatorBuilder
from smartmetadata_ingestion.data_quality.location_shapes import (
    LOCATION_SHAPES_ENV_VAR,
)
from smartmetadata_ingestion.data_quality.models import (
    PulledTestCase,
    TableColumnInfo,
    TableContext,
    TableRef,
    TestCaseParameter,
)
from smartmetadata_ingestion.data_quality.sql import (
    NO_DATABASE_CONCEPT_DIALECTS,
    table_sql,
)
from smartmetadata_ingestion.data_quality.validators import (
    VALIDATORS,
    is_safe_sql_query,
    parse_set_param,
    parse_threshold,
    render_sql_template,
    row_within,
    widen_bounds,
)
from smartmetadata_ingestion.errors import WorkflowError
from smartmetadata_ingestion.records import TestCaseResultRecord

TABLE = TableRef(service="warehouse", database="analytics", schema="public", table="orders")
COLUMNS = (
    TableColumnInfo(name="id", data_type="INT", constraint="PRIMARY_KEY"),
    TableColumnInfo(name="email", data_type="VARCHAR"),
    TableColumnInfo(name="age", data_type="INT"),
    TableColumnInfo(name="active", data_type="BOOLEAN"),
    TableColumnInfo(name="score", data_type="FLOAT"),
)


def _table(*, columns: tuple[TableColumnInfo, ...] = COLUMNS) -> TableContext:
    return TableContext(table=TABLE, columns=columns, service_name="warehouse")


def _case(
    definition: str,
    *,
    column: str | None = "email",
    params: dict[str, str] | None = None,
    name: str = "case",
    validator_class: str | None = None,
    definition_sql_expression: str | None = None,
    declares_threshold_unit: bool = False,
) -> PulledTestCase:
    link = f"<#E::table::{TABLE.fqn}"
    if column is not None:
        link += f"::columns::{column}"
    link += ">"
    return PulledTestCase(
        name=name,
        fully_qualified_name=f"warehouse.analytics.public.orders.{name}",
        entity_link=link,
        test_definition_name=definition,
        test_definition_fqn=definition,
        parameter_values=tuple(
            TestCaseParameter(name=key, value=value) for key, value in (params or {}).items()
        ),
        validator_class=validator_class,
        definition_sql_expression=definition_sql_expression,
        definition_declares_threshold_unit=declares_threshold_unit,
    )


class _FakeExecute:
    """Answer scalar SQL by substring match, in insertion order."""

    def __init__(self, answers: dict[str, Any]) -> None:
        self._answers = answers
        self.seen: list[str] = []

    def __call__(self, sql: str) -> Any:
        self.seen.append(sql)
        for needle, value in self._answers.items():
            if needle in sql:
                return value
        raise AssertionError(f"unexpected SQL: {sql}")


def _run(
    definition: str,
    answers: dict[str, Any],
    *,
    column: str | None = "email",
    params: dict[str, str] | None = None,
    dialect: str = "postgres",
    table: TableContext | None = None,
    validator_class: str | None = None,
    definition_sql_expression: str | None = None,
    declares_threshold_unit: bool = False,
    fetch_all: Any | None = None,
    location_shapes: Any | None = None,
) -> tuple[TestCaseResultRecord, _FakeExecute]:
    execute = _FakeExecute(answers)
    builder = ValidatorBuilder(
        dialect=dialect,
        execute=execute,
        fetch_all=fetch_all,
        location_shapes=location_shapes,
    )
    validator = builder.build(
        _case(
            definition,
            column=column,
            params=params,
            validator_class=validator_class,
            definition_sql_expression=definition_sql_expression,
            declares_threshold_unit=declares_threshold_unit,
        ),
        table or _table(),
        timestamp=1000,
    )
    return validator.run(), execute


def _value(record: TestCaseResultRecord, name: str) -> str | None:
    for item in record.test_result_value:
        if item["name"] == name:
            return str(item["value"])
    return None


# -- threshold helpers ------------------------------------------------------


def test_threshold_parsing_and_bounds() -> None:
    assert parse_threshold(_case("x")).value == 0
    assert (
        parse_threshold(_case("x", params={"threshold": "5", "thresholdUnit": "PERCENTAGE"})).unit
        == "PERCENTAGE"
    )
    # Unusable thresholds tolerate nothing (official `is_usable`).
    assert parse_threshold(_case("x", params={"threshold": "-1"})).value == 0
    assert parse_threshold(_case("x", params={"threshold": "inf"})).value == 0
    with pytest.raises(WorkflowError):
        parse_threshold(_case("x", params={"thresholdUnit": "NOPE"}))
    assert row_within(2, 100, parse_threshold(_case("x", params={"threshold": "2"})))
    assert not row_within(3, 100, parse_threshold(_case("x", params={"threshold": "2"})))
    pct = parse_threshold(_case("x", params={"threshold": "2", "thresholdUnit": "PERCENTAGE"}))
    assert row_within(2, 100, pct)
    assert not row_within(3, 100, pct)
    # A count sitting exactly on a percentage threshold must pass: the
    # float division 7 / 100 * 100 is 7.000000000000001, so the official
    # helper compares in Decimal.
    pct7 = parse_threshold(
        _case("x", params={"threshold": "7", "thresholdUnit": "PERCENTAGE"})
    )
    assert row_within(7, 100, pct7)
    assert not row_within(8, 100, pct7)
    t5 = parse_threshold(_case("x", params={"threshold": "5"}))
    assert widen_bounds(10.0, 20.0, t5) == (5.0, 25.0)
    pct10 = parse_threshold(_case("x", params={"threshold": "10", "thresholdUnit": "PERCENTAGE"}))
    assert widen_bounds(10.0, 20.0, pct10) == (9.0, 22.0)
    assert widen_bounds(None, 20.0, t5) == (None, 25.0)


def test_parse_set_param_literal_then_json() -> None:
    assert parse_set_param("['a', 'b']", boolean_column=False) == ["a", "b"]
    assert parse_set_param('["a", "b"]', boolean_column=False) == ["a", "b"]
    assert parse_set_param("[1, 2]", boolean_column=False) == [1, 2]
    assert parse_set_param('["true", "false"]', boolean_column=True) == [True, False]
    assert parse_set_param('["true"]', boolean_column=False) == ["true"]
    with pytest.raises(WorkflowError):
        parse_set_param("not-a-list", boolean_column=False)


# -- column validators ------------------------------------------------------


def test_not_null_pass_and_fail_and_percentage_threshold() -> None:
    record, execute = _run(
        "columnValuesToBeNotNull",
        {"IS NULL": 0, "COUNT(*)": 10},
    )
    assert record.test_case_status == "Success"
    assert _value(record, "nullCount") == "0"
    assert _value(record, "rowCount") == "10"
    assert record.passed_rows == 10 and record.failed_rows == 0
    assert execute.seen[0] == (
        'SELECT COUNT(*) FROM "analytics"."public"."orders" WHERE "email" IS NULL'
    )

    record, _ = _run(
        "columnValuesToBeNotNull",
        {"IS NULL": 1, "COUNT(*)": 10},
    )
    assert record.test_case_status == "Failed"

    record, _ = _run(
        "columnValuesToBeNotNull",
        {"IS NULL": 1, "COUNT(*)": 100},
        params={"threshold": "1", "thresholdUnit": "PERCENTAGE"},
    )
    assert record.test_case_status == "Success"


def test_unique_counts_duplicates() -> None:
    record, execute = _run(
        "columnValuesToBeUnique",
        {"COUNT(DISTINCT": 9, "COUNT(*)": 10},
    )
    assert record.test_case_status == "Failed"
    assert _value(record, "distinctCount") == "9"
    assert record.passed_rows == 9 and record.failed_rows == 1
    assert execute.seen[0] == ('SELECT COUNT(DISTINCT "email") FROM "analytics"."public"."orders"')


def test_between_bounds_and_violation_count() -> None:
    record, execute = _run(
        "columnValuesToBeBetween",
        {"MIN(": 2, "MAX(": 8, "WHERE": 0, "COUNT(*)": 10},
        column="age",
        params={"minValue": "1", "maxValue": "10"},
    )
    assert record.test_case_status == "Success"
    assert _value(record, "min") == "2"
    assert _value(record, "max") == "8"
    # Violation predicate uses the raw bounds.
    assert '"age" < 1' in execute.seen[3] or '"age" < 1.0' in execute.seen[3]
    assert '"age" > 10' in execute.seen[3] or '"age" > 10.0' in execute.seen[3]

    record, _ = _run(
        "columnValuesToBeBetween",
        {"MIN(": 0, "MAX(": 8, "WHERE": 0, "COUNT(*)": 10},
        column="age",
        params={"minValue": "1", "maxValue": "10"},
    )
    assert record.test_case_status == "Failed"

    # One-sided bound: only the max applies.
    record, _ = _run(
        "columnValuesToBeBetween",
        {"MIN(": 0, "MAX(": 8, "WHERE": 0, "COUNT(*)": 10},
        column="age",
        params={"maxValue": "10"},
    )
    assert record.test_case_status == "Success"

    # Empty column: no observed min/max, nothing violates the bounds.
    record, _ = _run(
        "columnValuesToBeBetween",
        {"MIN(": None, "MAX(": None, "WHERE": 0, "COUNT(*)": 0},
        column="age",
        params={"minValue": "1", "maxValue": "10"},
    )
    assert record.test_case_status == "Success"


def test_between_bound_tolerance_and_row_threshold() -> None:
    record, _ = _run(
        "columnValuesToBeBetween",
        {"MIN(": 0, "MAX(": 11, "WHERE": 1, "COUNT(*)": 100},
        column="age",
        params={"minValue": "1", "maxValue": "10", "threshold": "1"},
    )
    # min 0 is inside the widened bound [0, 11]; the single violation is
    # within the absolute row threshold of 1.
    assert record.test_case_status == "Success"

    record, _ = _run(
        "columnValuesToBeBetween",
        {"MIN(": 0, "MAX(": 11, "WHERE": 2, "COUNT(*)": 100},
        column="age",
        params={"minValue": "1", "maxValue": "10", "threshold": "1"},
    )
    assert record.test_case_status == "Failed"


@pytest.mark.parametrize(
    "definition,params,aggregate,observed",
    [
        (
            "columnValueMeanToBeBetween",
            {"minValueForMeanInCol": "1", "maxValueForMeanInCol": "10"},
            "AVG(",
            5.5,
        ),
        (
            "columnValueMinToBeBetween",
            {"minValueForMinInCol": "1", "maxValueForMinInCol": "10"},
            "MIN(",
            2,
        ),
        (
            "columnValueMaxToBeBetween",
            {"minValueForMaxInCol": "1", "maxValueForMaxInCol": "10"},
            "MAX(",
            9,
        ),
        (
            "columnValueStdDevToBeBetween",
            {"minValueForStdDevInCol": "1", "maxValueForStdDevInCol": "10"},
            "STDDEV(",
            3.2,
        ),
        (
            "columnValuesSumToBeBetween",
            {"minValueForColSum": "1", "maxValueForColSum": "100"},
            "SUM(",
            42,
        ),
    ],
)
def test_aggregate_between(definition, params, aggregate, observed) -> None:
    record, execute = _run(definition, {aggregate: observed}, column="age", params=params)
    assert record.test_case_status == "Success"
    assert aggregate in execute.seen[0]
    assert "postgres" not in execute.seen[0]

    record, _ = _run(definition, {aggregate: 999}, column="age", params=params)
    assert record.test_case_status == "Failed"


def test_aggregate_on_empty_column_has_no_observed_value() -> None:
    # An empty column's aggregate is NULL: no observed value, so no bound
    # can be violated and the case holds.
    record, _ = _run(
        "columnValueMeanToBeBetween",
        {"AVG(": None},
        column="age",
        params={"minValueForMeanInCol": "1", "maxValueForMeanInCol": "10"},
    )
    assert record.test_case_status == "Success"
    assert _value(record, "mean") == "None"


def test_stddev_uses_stdev_on_mssql() -> None:
    _, execute = _run(
        "columnValueStdDevToBeBetween",
        {"STDEV(": 2.0},
        column="age",
        params={"minValueForStdDevInCol": "1", "maxValueForStdDevInCol": "10"},
        dialect="mssql",
    )
    assert "STDEV(" in execute.seen[0]


def test_median_sql_per_dialect_mysql_renders_and_mariadb_fails_closed() -> None:
    _, execute = _run(
        "columnValueMedianToBeBetween",
        {"percentile_cont(0.50)": 5.0},
        column="age",
        params={"minValueForMedianInCol": "1", "maxValueForMedianInCol": "10"},
    )
    assert execute.seen[0] == (
        'SELECT percentile_cont(0.50) WITHIN GROUP (ORDER BY "age" ASC) '
        'FROM "analytics"."public"."orders"'
    )
    _, execute = _run(
        "columnValueMedianToBeBetween",
        {"approx_percentile": 5.0},
        column="age",
        params={"minValueForMedianInCol": "1", "maxValueForMedianInCol": "10"},
        dialect="snowflake",
    )
    assert "approx_percentile(" in execute.seen[0]
    _, execute = _run(
        "columnValueMedianToBeBetween",
        {"percentile_approx": 5.0},
        column="age",
        params={"minValueForMedianInCol": "1", "maxValueForMedianInCol": "10"},
        dialect="databricks",
    )
    assert "percentile_approx(" in execute.seen[0]
    _, execute = _run(
        "columnValueMedianToBeBetween",
        {"OVER()": 5.0},
        column="age",
        params={"minValueForMedianInCol": "1", "maxValueForMedianInCol": "10"},
        dialect="mssql",
    )
    assert "OVER()" in execute.seen[0]
    # MySQL renders the official ROW_NUMBER subquery against the table
    # (schema.table: no database concept, pin's rule).
    _, execute = _run(
        "columnValueMedianToBeBetween",
        {"ROW_NUMBER()": 5.0},
        column="age",
        params={"minValueForMedianInCol": "1", "maxValueForMedianInCol": "10"},
        dialect="mysql",
    )
    assert execute.seen[0] == (
        "SELECT (SELECT _pct_col FROM (SELECT `age` AS _pct_col, "
        "ROW_NUMBER() OVER (ORDER BY `age`) AS row_num, "
        "COUNT(*) OVER () AS total_count FROM `public`.`orders`) temp "
        "WHERE temp.row_num = ROUND(0.50 * temp.total_count)) "
        "FROM `public`.`orders`"
    )
    # Doris renders percentile_approx.
    _, execute = _run(
        "columnValueMedianToBeBetween",
        {"percentile_approx": 5.0},
        column="age",
        params={"minValueForMedianInCol": "1", "maxValueForMedianInCol": "10"},
        dialect="doris",
    )
    assert "percentile_approx(`age`, 0.50)" in execute.seen[0]
    # String columns median over their length (official LenFn).
    _, execute = _run(
        "columnValueMedianToBeBetween",
        {"percentile_cont(0.50)": 3.0},
        column="email",
        params={"minValueForMedianInCol": "1", "maxValueForMedianInCol": "10"},
    )
    assert execute.seen[0] == (
        'SELECT percentile_cont(0.50) WITHIN GROUP (ORDER BY CHAR_LENGTH("email") ASC) '
        'FROM "analytics"."public"."orders"'
    )
    # No official compile for MariaDB: fail closed, never a substitute value.
    with pytest.raises(WorkflowError, match="no MariaDB compile"):
        _run(
            "columnValueMedianToBeBetween",
            {},
            column="age",
            params={"minValueForMedianInCol": "1", "maxValueForMedianInCol": "10"},
            dialect="mariadb",
        )


def test_median_on_enum_column_fails_closed() -> None:
    # PDR-1: L6 removed "enum" from is_string_type (pin: ENUM is neither
    # quantifiable nor concatenable, so official Median.fn returns None).
    # The validator must fail closed instead of running percentile over the
    # raw ENUM values and comparing the returned string against the float
    # bounds (TypeError in _AggregateBetweenValidator.run).
    enum_table = _table(
        columns=COLUMNS + (TableColumnInfo(name="status", data_type="ENUM"),)
    )
    with pytest.raises(WorkflowError, match="median"):
        _run(
            "columnValueMedianToBeBetween",
            {"percentile_cont(0.50)": "active"},
            column="status",
            params={"minValueForMedianInCol": "1", "maxValueForMedianInCol": "10"},
            table=enum_table,
        )


@pytest.mark.parametrize(
    "definition,min_param,max_param,aggregate,metric",
    [
        (
            "columnValueMinToBeBetween",
            "minValueForMinInCol",
            "maxValueForMinInCol",
            "MIN(",
            "min",
        ),
        (
            "columnValueMaxToBeBetween",
            "minValueForMaxInCol",
            "maxValueForMaxInCol",
            "MAX(",
            "max",
        ),
    ],
)
def test_min_max_on_enum_column_fails_closed(
    definition, min_param, max_param, aggregate, metric
) -> None:
    # PDR pending-1: same shape as the median case — pin's Min/Max.fn
    # returns None for ENUM (static/min.py, static/max.py: neither
    # concatenable, quantifiable, nor date-time), so the official
    # validator aborts instead of comparing a string against the float
    # bounds (TypeError in _AggregateBetweenValidator.run).
    enum_table = _table(
        columns=COLUMNS + (TableColumnInfo(name="status", data_type="ENUM"),)
    )
    with pytest.raises(WorkflowError, match=metric):
        _run(
            definition,
            {aggregate: "active"},
            column="status",
            params={min_param: "1", max_param: "10"},
            table=enum_table,
        )


@pytest.mark.parametrize(
    "definition,min_param,max_param,aggregate",
    [
        (
            "columnValueMinToBeBetween",
            "minValueForMinInCol",
            "maxValueForMinInCol",
            "MIN(",
        ),
        (
            "columnValueMaxToBeBetween",
            "minValueForMaxInCol",
            "maxValueForMaxInCol",
            "MAX(",
        ),
    ],
)
def test_min_max_on_string_column_uses_length(
    definition, min_param, max_param, aggregate
) -> None:
    # Pin Min/Max.fn takes the min/max of the length for concatenable
    # columns (MinFn(LenFn(col))); without the wrap the raw string
    # crashes the float comparison, like the ENUM case.
    record, execute = _run(
        definition,
        {aggregate: 3},
        column="email",
        params={min_param: "1", max_param: "10"},
    )
    assert record.test_case_status == "Success"
    assert execute.seen[0] == (
        f'SELECT {aggregate}CHAR_LENGTH("email")) '
        'FROM "analytics"."public"."orders"'
    )


def test_in_set_match_enum_and_any() -> None:
    record, execute = _run(
        "columnValuesToBeInSet",
        {"IN (": 8, "COUNT(": 10},
        params={"allowedValues": "['a', 'b']", "matchEnum": "true"},
    )
    assert record.test_case_status == "Failed"
    assert _value(record, "countInSet") == "8"
    assert record.passed_rows == 8 and record.failed_rows == 2
    assert execute.seen[0] == (
        'SELECT COUNT(*) FROM "analytics"."public"."orders" WHERE "email" IN (\'a\', \'b\')'
    )

    record, _ = _run(
        "columnValuesToBeInSet",
        {"IN (": 3},
        params={"allowedValues": '["a", "b"]'},
    )
    assert record.test_case_status == "Success"

    record, _ = _run(
        "columnValuesToBeInSet",
        {"IN (": 0},
        params={"allowedValues": '["a", "b"]'},
    )
    assert record.test_case_status == "Failed"

    with pytest.raises(WorkflowError, match="missing required parameter"):
        _run("columnValuesToBeInSet", {"IN (": 0}, params={})


def test_not_in_set_and_boolean_set_values() -> None:
    record, _ = _run(
        "columnValuesToBeNotInSet",
        {"IN (": 0, "COUNT(*)": 5},
        params={"forbiddenValues": "['x']"},
    )
    assert record.test_case_status == "Success"
    record, _ = _run(
        "columnValuesToBeNotInSet",
        {"IN (": 1, "COUNT(*)": 5},
        params={"forbiddenValues": "['x']"},
    )
    assert record.test_case_status == "Failed"

    # Boolean columns map "true"/"false" strings to booleans.
    _, execute = _run(
        "columnValuesToBeInSet",
        {"IN (": 2},
        column="active",
        params={"allowedValues": '["true"]'},
    )
    assert "IN (TRUE)" in execute.seen[0]


def test_regex_per_dialect() -> None:
    record, execute = _run(
        "columnValuesToMatchRegex",
        {"WHERE": 9, "COUNT(": 10},
        params={"regex": "^a.*"},
    )
    assert record.test_case_status == "Failed"
    assert "\"email\" ~ '^a.*'" in execute.seen[1]
    assert _value(record, "valuesCount") == "10"
    assert _value(record, "regexCount") == "9"

    _, execute = _run(
        "columnValuesToMatchRegex",
        {"WHERE": 10, "COUNT(": 10},
        params={"regex": "^a.*"},
        dialect="mysql",
    )
    assert "\"email\" REGEXP '^a.*'" in execute.seen[1] or "`email` REGEXP" in execute.seen[1]

    _, execute = _run(
        "columnValuesToMatchRegex",
        {"WHERE": 10, "COUNT(": 10},
        params={"regex": "^a.*"},
        dialect="snowflake",
    )
    assert "REGEXP_LIKE(" in execute.seen[1]

    _, execute = _run(
        "columnValuesToMatchRegex",
        {"WHERE": 10, "COUNT(": 10},
        params={"regex": "^a.*"},
        dialect="mssql",
    )
    assert "LIKE" in execute.seen[1]

    record, _ = _run(
        "columnValuesToNotMatchRegex",
        {"WHERE": 0, "COUNT(": 10},
        params={"forbiddenRegex": "^a.*"},
    )
    assert record.test_case_status == "Success"


def test_lengths_between() -> None:
    record, execute = _run(
        "columnValueLengthsToBeBetween",
        {"MIN(": 2, "MAX(": 8},
        params={"minLength": "1", "maxLength": "10"},
    )
    assert record.test_case_status == "Success"
    assert "CHAR_LENGTH(" in execute.seen[0]

    _, execute = _run(
        "columnValueLengthsToBeBetween",
        {"MIN(": 2, "MAX(": 8},
        params={"minLength": "1", "maxLength": "10"},
        dialect="mssql",
    )
    assert "LEN(" in execute.seen[0]

    record, _ = _run(
        "columnValueLengthsToBeBetween",
        {"MIN(": 0, "MAX(": 8},
        params={"minLength": "1", "maxLength": "10"},
    )
    assert record.test_case_status == "Failed"


def test_missing_count() -> None:
    record, execute = _run(
        "columnValuesMissingCount",
        {"WHERE": 3},
        params={"missingCountValue": "3"},
    )
    assert record.test_case_status == "Success"
    # VARCHAR columns count NULL + ''.
    assert '"email" IS NULL OR "email" = \'\'' in execute.seen[0]
    assert _value(record, "nullMissingCount") == "3"
    assert _value(record, "total_missing_count") == "3"

    record, _ = _run(
        "columnValuesMissingCount",
        {"IS NULL": 2, "N/A": 1},
        params={"missingCountValue": "3", "missingValueMatch": "N/A"},
    )
    assert record.test_case_status == "Success"
    assert _value(record, "countInSet") == "1"

    # INT columns cannot hold '': only NULLs count.
    record, execute = _run(
        "columnValuesMissingCount",
        {"WHERE": 1},
        column="age",
        params={"missingCountValue": "1"},
    )
    assert record.test_case_status == "Success"
    assert "= ''" not in execute.seen[0]


@pytest.mark.parametrize(
    "data_type,counts_empty",
    [
        ("bit", False),
        ("set", False),
        ("array<string>", False),
        ("map<string,string>", True),
        ("struct<a:int>", True),
        ("enum", False),
        ("uuid", False),
        ("json", False),
        ("varchar", True),
        ("int", False),
        ("point", True),
    ],
)
def test_missing_count_empty_string_predicate_matches_profiler_rule(
    data_type, counts_empty
) -> None:
    # PDR pending-3: the DQ copy of can_hold_empty_string used to disagree
    # with the profiler's pin-verified rule on bit/set (and on POINT,
    # uniqueidentifier, inet, and nested arrays, via substring matching).
    # Both paths now share one function
    # (profile_sql.can_hold_empty_string, pin null_missing_count.py:57-78);
    # lock the missing-count predicate per type.
    table = _table(
        columns=COLUMNS + (TableColumnInfo(name="probe", data_type=data_type),)
    )
    record, execute = _run(
        "columnValuesMissingCount",
        {"WHERE": 1},
        column="probe",
        params={"missingCountValue": "1"},
        table=table,
    )
    assert record.test_case_status == "Success"
    if counts_empty:
        assert "\"probe\" = ''" in execute.seen[0]
    else:
        assert "\"probe\" = ''" not in execute.seen[0]


# -- table validators -------------------------------------------------------


def test_row_count_between_and_equal() -> None:
    record, _ = _run(
        "tableRowCountToBeBetween",
        {"COUNT(*)": 50},
        column=None,
        params={"minValue": "10", "maxValue": "100"},
    )
    assert record.test_case_status == "Success"
    assert _value(record, "rowCount") == "50"

    record, _ = _run(
        "tableRowCountToBeBetween",
        {"COUNT(*)": 5},
        column=None,
        params={"minValue": "10", "maxValue": "100"},
    )
    assert record.test_case_status == "Failed"

    record, _ = _run(
        "tableRowCountToEqual",
        {"COUNT(*)": 42},
        column=None,
        params={"value": "42"},
    )
    assert record.test_case_status == "Success"

    record, _ = _run(
        "tableRowCountToEqual",
        {"COUNT(*)": 41},
        column=None,
        params={"value": "42", "threshold": "1"},
    )
    assert record.test_case_status == "Success"


def test_column_count_from_pulled_table_entity() -> None:
    record, _ = _run(
        "tableColumnCountToBeBetween",
        {},
        column=None,
        params={"minColValue": "1", "maxColValue": "5"},
    )
    assert record.test_case_status == "Success"
    assert _value(record, "columnCount") == "5"

    record, _ = _run(
        "tableColumnCountToEqual",
        {},
        column=None,
        params={"columnCount": "5"},
    )
    assert record.test_case_status == "Success"

    record, _ = _run(
        "tableColumnCountToEqual",
        {},
        column=None,
        params={"columnCount": "4"},
    )
    assert record.test_case_status == "Failed"


# -- registry / builder ------------------------------------------------------


def test_registry_covers_the_batch_set() -> None:
    assert set(VALIDATORS) == {
        "columnValuesToBeNotNull",
        "columnValuesToBeUnique",
        "columnValuesToBeBetween",
        "columnValueMeanToBeBetween",
        "columnValueMinToBeBetween",
        "columnValueMaxToBeBetween",
        "columnValueStdDevToBeBetween",
        "columnValueMedianToBeBetween",
        "columnValuesSumToBeBetween",
        "columnValuesToBeInSet",
        "columnValuesToBeNotInSet",
        "columnValuesToMatchRegex",
        "columnValuesToNotMatchRegex",
        "columnValueLengthsToBeBetween",
        "columnValuesMissingCount",
        "columnValuesToBeAtExpectedLocation",
        "tableRowCountToBeBetween",
        "tableRowCountToEqual",
        "tableColumnCountToBeBetween",
        "tableColumnCountToEqual",
        "tableColumnNameToExist",
        "tableColumnToMatchSet",
        "tableCustomSQLQuery",
        "tableRowInsertedCountToBeBetween",
    }
    assert "tableDiff" not in VALIDATORS  # built by the tableDiff path
    # Rule-library validators are routed by validatorClass, not by name.
    assert "ColumnRuleLibrarySqlExpressionValidator" not in VALIDATORS
    assert "TableRuleLibrarySqlExpressionValidator" not in VALIDATORS


def test_builder_unknown_definition_fails_closed() -> None:
    builder = ValidatorBuilder(dialect="postgres", execute=lambda sql: 1)
    # The former next-batch definitions now build.
    assert (
        builder.build(_case("columnValuesToBeAtExpectedLocation"), _table(), timestamp=1)
        is not None
    )
    with pytest.raises(WorkflowError, match="not a known test definition"):
        builder.build(_case("columnValuesToBeMadeUp"), _table(), timestamp=1)


def test_mysql_table_reference_uses_schema() -> None:
    # Live-377: the platform run aborted with MySQL 1049 because table_sql
    # rendered ``default.dim_station``; pin renders schema.table for
    # databases without a database concept.
    _, execute = _run(
        "columnValuesToBeNotNull",
        {"IS NULL": 0, "COUNT(*)": 1},
        dialect="mysql",
    )
    assert execute.seen[0] == ("SELECT COUNT(*) FROM `public`.`orders` WHERE `email` IS NULL")


def test_table_sql_renders_schema_for_no_database_concept_dialects() -> None:
    # The shared set is pin's DATABASES_WITHOUT_DATABASE_CONCEPT plus
    # Doris (same OM model as MySQL: database is the "default" placeholder).
    assert NO_DATABASE_CONCEPT_DIALECTS == {
        "athena",
        "cockroach",
        "doris",
        "mariadb",
        "mysql",
        "sqlite",
    }
    mysql_table = TableRef(
        service="ismart-demo-mysql",
        database="default",
        schema="aetherforge",
        table="dim_station",
    )
    assert table_sql("mysql", mysql_table) == "`aetherforge`.`dim_station`"
    assert table_sql("mariadb", mysql_table) == "`aetherforge`.`dim_station`"
    doris_table = TableRef(
        service="ismart-demo-doris",
        database="default",
        schema="sales",
        table="chg_demo_dms_flow_detail",
    )
    assert table_sql("doris", doris_table) == "`sales`.`chg_demo_dms_flow_detail`"
    assert table_sql("postgres", TABLE) == '"analytics"."public"."orders"'
    assert table_sql("mssql", TABLE) == "[analytics].[public].[orders]"
    assert table_sql("snowflake", TABLE) == '"analytics"."public"."orders"'

# -- P0: next-batch validators ------------------------------------------------


class _FakeFetchAll:
    """Answer a row-fetch SQL with canned rows, in insertion order."""

    def __init__(self, rows: list[tuple[Any, ...]]) -> None:
        self._rows = rows
        self.seen: list[str] = []

    def __call__(self, sql: str) -> list[tuple[Any, ...]]:
        self.seen.append(sql)
        return list(self._rows)


# One square city around (lon 2, lat 48), side 2 degrees: the point
# (2, 48) is inside, (10, 48) is outside, (3.5, 48) is 0.5 degrees
# outside the eastern edge.
_CITY_SHAPES = {
    "CITY": {
        "paris": ((((1.0, 47.0), (3.0, 47.0), (3.0, 49.0), (1.0, 49.0)),),),
    },
    "POSTAL_CODE": {
        "75001": ((((1.0, 47.0), (3.0, 47.0), (3.0, 49.0), (1.0, 49.0)),),),
    },
}


def _location_case(
    rows: list[tuple[Any, ...]],
    *,
    params: dict[str, str] | None = None,
    shapes: Any = _CITY_SHAPES,
    column: str = "email",
) -> tuple[TestCaseResultRecord, _FakeFetchAll]:
    fetch_all = _FakeFetchAll(rows)
    record, _ = _run(
        "columnValuesToBeAtExpectedLocation",
        {},
        column=column,
        params={
            "locationReferenceType": "CITY",
            "longitudeColumnName": "id",
            "latitudeColumnName": "age",
            "radius": "1000",
            **(params or {}),
        },
        fetch_all=fetch_all,
        location_shapes=shapes,
    )
    return record, fetch_all


def test_expected_location_counts_valid_invalid_unknown() -> None:
    # (ref, lon, lat): inside, outside, unknown city, zero coords.
    record, fetch_all = _location_case(
        [
            ("Paris", 2, 48),
            ("Paris", 10, 48),
            ("Nowhere", 2, 48),
            ("Paris", 0, 0),
        ]
    )
    assert record.test_case_status == "Failed"  # one invalid row fails
    assert _value(record, "validLocation") == "1"
    assert _value(record, "invalidLocation") == "1"
    assert _value(record, "unknownLocation") == "2"
    assert record.passed_rows == 1 and record.failed_rows == 1
    assert '"email", "id", "age"' in fetch_all.seen[0]

    record, _ = _location_case([("Paris", 2, 48), ("Nowhere", 2, 48)])
    assert record.test_case_status == "Success"  # unknown rows do not fail

    # Radius buffer: 0.5 degrees outside the edge is within a 100 km radius.
    record, _ = _location_case(
        [("Paris", 3.5, 48)],
        params={"radius": "100000"},
    )
    assert record.test_case_status == "Success"

    # Comma decimal separators and postal-code references.
    record, _ = _location_case(
        [("75001", "2,0", "48,0")],
        params={"locationReferenceType": "POSTAL_CODE"},
    )
    assert record.test_case_status == "Success"

    # A threshold does not tolerate invalid rows (official verdict).
    record, _ = _location_case(
        [("Paris", 10, 48)],
        params={"threshold": "5"},
    )
    assert record.test_case_status == "Failed"


def test_expected_location_fails_closed_without_shapes_or_fetch(
    monkeypatch: pytest.MonkeyPatch, tmp_path: Any
) -> None:
    # Pin the dataset path to a missing file: the fail-closed behaviour
    # must not depend on whether the image's dataset happens to exist.
    monkeypatch.setenv(LOCATION_SHAPES_ENV_VAR, str(tmp_path / "missing.json"))
    with pytest.raises(WorkflowError, match="reference shapes"):
        _location_case([("Paris", 2, 48)], shapes=None)
    with pytest.raises(WorkflowError, match="row-fetch callback"):
        _run(
            "columnValuesToBeAtExpectedLocation",
            {},
            params={
                "locationReferenceType": "CITY",
                "longitudeColumnName": "id",
                "latitudeColumnName": "age",
                "radius": "1000",
            },
            location_shapes=_CITY_SHAPES,
        )
    with pytest.raises(WorkflowError, match="locationReferenceType"):
        _location_case([("Paris", 2, 48)], params={"locationReferenceType": "STATE"})
    with pytest.raises(WorkflowError, match="unreadable coordinate"):
        _location_case([("Paris", "not-a-number", 48)])


def test_expected_location_loads_packaged_dataset_when_not_injected(
    monkeypatch: pytest.MonkeyPatch, tmp_path: Any
) -> None:
    # The validator falls back to the reference dataset file when no
    # shapes are injected (the image build provisions it; the path is
    # overridable for local runs).
    dataset = tmp_path / "cities.json"
    dataset.write_text(
        '{"type": "FeatureCollection", "features": [{"type": "Feature", '
        '"properties": {"libgeo": "Paris", "codgeo": "75056"}, '
        '"geometry": {"type": "Polygon", "coordinates": '
        '[[[1, 47], [3, 47], [3, 49], [1, 49], [1, 47]]]}}]}',
        encoding="utf-8",
    )
    monkeypatch.setenv(LOCATION_SHAPES_ENV_VAR, str(dataset))
    record, _ = _location_case([("Paris", 2, 48)], shapes=None)
    assert record.test_case_status == "Success"


def test_column_name_to_exist_and_match_set() -> None:
    record, _ = _run(
        "tableColumnNameToExist",
        {},
        column=None,
        params={"columnName": "email"},
    )
    assert record.test_case_status == "Success"
    assert _value(record, "columnNameExits") == "1"

    record, _ = _run(
        "tableColumnNameToExist",
        {},
        column=None,
        params={"columnName": "missing"},
    )
    assert record.test_case_status == "Failed"
    assert _value(record, "columnNameExits") == "0"

    with pytest.raises(WorkflowError, match="missing required parameter"):
        _run("tableColumnNameToExist", {}, column=None, params={})

    record, _ = _run(
        "tableColumnToMatchSet",
        {},
        column=None,
        params={"columnNames": "score, id, email, age, active"},
    )
    assert record.test_case_status == "Success"  # unordered by default
    assert _value(record, "columnNames") == "1"

    record, _ = _run(
        "tableColumnToMatchSet",
        {},
        column=None,
        params={"columnNames": "id, email, age, active, score", "ordered": "true"},
    )
    assert record.test_case_status == "Success"

    record, _ = _run(
        "tableColumnToMatchSet",
        {},
        column=None,
        params={"columnNames": "id, email, age, active", "ordered": "true"},
    )
    assert record.test_case_status == "Failed"

    # Duplicated expected names break the multiset comparison.
    record, _ = _run(
        "tableColumnToMatchSet",
        {},
        column=None,
        params={"columnNames": "id, email, age, active, score, score"},
    )
    assert record.test_case_status == "Failed"


def test_custom_sql_rows_and_count_strategies() -> None:
    record, execute = _run(
        "tableCustomSQLQuery",
        {"COUNT(*) FROM (SELECT": 0, "COUNT(*)": 10},
        column=None,
        params={"sqlExpression": "SELECT * FROM orders WHERE amount < 0"},
    )
    assert record.test_case_status == "Success"
    assert _value(record, "resultRowCount") == "0"
    assert "COUNT(*) FROM (SELECT * FROM orders WHERE amount < 0)" in execute.seen[0]
    assert record.passed_rows == 10 and record.failed_rows == 0

    record, _ = _run(
        "tableCustomSQLQuery",
        {"COUNT(*) FROM (SELECT": 2, "COUNT(*)": 10},
        column=None,
        params={"sqlExpression": "SELECT * FROM orders WHERE amount < 0"},
    )
    assert record.test_case_status == "Failed"
    assert record.passed_rows == 8 and record.failed_rows == 2

    # COUNT strategy runs the query as written and reads its integer.
    record, execute = _run(
        "tableCustomSQLQuery",
        {"SELECT COUNT(*) FROM orders WHERE": 0, "COUNT(*)": 10},
        column=None,
        params={
            "sqlExpression": "SELECT COUNT(*) FROM orders WHERE amount < 0",
            "strategy": "COUNT",
        },
    )
    assert record.test_case_status == "Success"
    assert execute.seen[0] == "SELECT COUNT(*) FROM orders WHERE amount < 0"

    with pytest.raises(WorkflowError, match="did not return an integer"):
        _run(
            "tableCustomSQLQuery",
            {"SELECT COUNT(*) FROM orders WHERE": "not-a-count"},
            column=None,
            params={
                "sqlExpression": "SELECT COUNT(*) FROM orders WHERE amount < 0",
                "strategy": "COUNT",
            },
        )

    # Operator ">" inverts the comparison.
    record, _ = _run(
        "tableCustomSQLQuery",
        {"COUNT(*) FROM (SELECT": 5, "COUNT(*)": 10},
        column=None,
        params={
            "sqlExpression": "SELECT * FROM orders WHERE amount > 0",
            "operator": ">",
            "threshold": "3",
        },
    )
    assert record.test_case_status == "Success"

    # Percentage threshold divides by the table row count.
    record, _ = _run(
        "tableCustomSQLQuery",
        {"COUNT(*) FROM (SELECT": 1, "COUNT(*)": 100},
        column=None,
        params={
            "sqlExpression": "SELECT * FROM orders WHERE amount < 0",
            "threshold": "1",
            "thresholdUnit": "PERCENTAGE",
        },
    )
    assert record.test_case_status == "Success"

    record, _ = _run(
        "tableCustomSQLQuery",
        {"COUNT(*) FROM (SELECT": 2, "COUNT(*)": 100},
        column=None,
        params={
            "sqlExpression": "SELECT * FROM orders WHERE amount < 0",
            "threshold": "1",
            "thresholdUnit": "PERCENTAGE",
        },
    )
    assert record.test_case_status == "Failed"


def test_custom_sql_safety_and_strategy() -> None:
    with pytest.raises(WorkflowError, match="unsafe sqlExpression"):
        _run(
            "tableCustomSQLQuery",
            {},
            column=None,
            params={"sqlExpression": "DROP TABLE orders"},
        )
    with pytest.raises(WorkflowError, match="unsafe sqlExpression"):
        _run(
            "tableCustomSQLQuery",
            {},
            column=None,
            params={"sqlExpression": "SELECT * FROM orders INTO OUTFILE '/tmp/x'"},
        )
    with pytest.raises(WorkflowError, match="unsupported strategy"):
        _run(
            "tableCustomSQLQuery",
            {},
            column=None,
            params={"sqlExpression": "SELECT 1", "strategy": "SUM"},
        )
    with pytest.raises(WorkflowError, match="missing required parameter"):
        _run("tableCustomSQLQuery", {}, column=None, params={})


def test_custom_sql_percentage_without_row_count_aborts() -> None:
    # An aggregate query can return rows from an empty table; a
    # percentage of nothing cannot be computed.
    with pytest.raises(WorkflowError, match="no row count"):
        _run(
            "tableCustomSQLQuery",
            {"COUNT(*) FROM (SELECT": 1, "COUNT(*)": 0},
            column=None,
            params={
                "sqlExpression": "SELECT COUNT(*) FROM orders",
                "threshold": "1",
                "thresholdUnit": "PERCENTAGE",
            },
        )


def test_inserted_count_between() -> None:
    record, execute = _run(
        "tableRowInsertedCountToBeBetween",
        {"COUNT(*)": 5},
        column=None,
        params={
            "columnName": "id",
            "rangeType": "DAY",
            "rangeInterval": "1",
            "min": "1",
            "max": "10",
        },
    )
    assert record.test_case_status == "Success"
    assert _value(record, "rowCount") == "5"
    assert "NOW() - INTERVAL '1 DAY'" in execute.seen[0]

    record, _ = _run(
        "tableRowInsertedCountToBeBetween",
        {"COUNT(*)": 0},
        column=None,
        params={
            "columnName": "id",
            "rangeType": "DAY",
            "rangeInterval": "1",
            "min": "1",
            "max": "10",
        },
    )
    assert record.test_case_status == "Failed"

    _, execute = _run(
        "tableRowInsertedCountToBeBetween",
        {"COUNT(*)": 5},
        column=None,
        params={
            "columnName": "id",
            "rangeType": "HOUR",
            "rangeInterval": "2",
            "min": "1",
        },
        dialect="mysql",
    )
    assert "NOW() - INTERVAL 2 HOUR" in execute.seen[0]

    _, execute = _run(
        "tableRowInsertedCountToBeBetween",
        {"COUNT(*)": 5},
        column=None,
        params={
            "columnName": "id",
            "rangeType": "MONTH",
            "rangeInterval": "1",
        },
        dialect="mssql",
    )
    assert "DATEADD(MONTH, -1, GETDATE())" in execute.seen[0]

    _, execute = _run(
        "tableRowInsertedCountToBeBetween",
        {"COUNT(*)": 5},
        column=None,
        params={
            "columnName": "id",
            "rangeType": "YEAR",
            "rangeInterval": "1",
        },
        dialect="snowflake",
    )
    assert "DATEADD(YEAR, -1, CURRENT_TIMESTAMP())" in execute.seen[0]

    # A DATE column counts against a date cutoff (official
    # dispatch_to_date_or_datetime -> DateAddFn), not a timestamp one:
    # a DATE value reads as midnight, so the timestamp cutoff would
    # drop the cutoff day's rows.
    _, execute = _run(
        "tableRowInsertedCountToBeBetween",
        {"COUNT(*)": 5},
        column=None,
        params={
            "columnName": "id",
            "rangeType": "DAY",
            "rangeInterval": "1",
            "min": "1",
        },
        table=_table(columns=(TableColumnInfo(name="id", data_type="DATE"),)),
    )
    assert "CAST(CURRENT_DATE - INTERVAL '1 DAY' AS DATE)" in execute.seen[0]

    _, execute = _run(
        "tableRowInsertedCountToBeBetween",
        {"COUNT(*)": 5},
        column=None,
        params={
            "columnName": "id",
            "rangeType": "DAY",
            "rangeInterval": "1",
            "min": "1",
        },
        dialect="mssql",
        table=_table(columns=(TableColumnInfo(name="id", data_type="date"),)),
    )
    assert "CAST(DATEADD(DAY, -1, GETDATE()) AS DATE)" in execute.seen[0]

    with pytest.raises(WorkflowError, match="unsupported rangeType"):
        _run(
            "tableRowInsertedCountToBeBetween",
            {"COUNT(*)": 5},
            column=None,
            params={"columnName": "id", "rangeType": "WEEK", "rangeInterval": "1"},
        )
    with pytest.raises(WorkflowError, match="is not in table"):
        _run(
            "tableRowInsertedCountToBeBetween",
            {"COUNT(*)": 5},
            column=None,
            params={"columnName": "missing", "rangeType": "DAY", "rangeInterval": "1"},
        )

# -- rule-library validators ------------------------------------------------


_RULE_TEMPLATE = (
    "SELECT * FROM {{ table_name }} WHERE {{ column_name }} = '{{ wanted }}'"
)


def _rule_case(
    validator_class: str,
    *,
    params: dict[str, str] | None = None,
    definition_sql_expression: str | None = _RULE_TEMPLATE,
    declares_threshold_unit: bool = False,
    dialect: str = "postgres",
) -> tuple[TestCaseResultRecord, _FakeExecute]:
    return _run(
        "custom-rule",
        {"COUNT(*) FROM (SELECT": 0, "COUNT(*)": 10},
        params=params or {"wanted": "x"},
        validator_class=validator_class,
        definition_sql_expression=definition_sql_expression,
        declares_threshold_unit=declares_threshold_unit,
        dialect=dialect,
    )


def test_rule_library_column_validator() -> None:
    record, execute = _rule_case("ColumnRuleLibrarySqlExpressionValidator")
    assert record.test_case_status == "Success"
    assert _value(record, "Row Count") == "0"
    assert record.passed_rows == 10 and record.failed_rows == 0
    assert "COUNT(*) FROM (SELECT * FROM analytics.public.orders" in execute.seen[0]
    assert "WHERE email = 'x'" in execute.seen[0]

    record, _ = _rule_case(
        "ColumnRuleLibrarySqlExpressionValidator",
        params={"wanted": "x"},
        definition_sql_expression="SELECT 1",
    )
    # A template without placeholders still renders; 0 violations pass.
    assert record.test_case_status == "Success"


def test_rule_library_table_validator_and_mysql_table_name() -> None:
    record, execute = _rule_case(
        "TableRuleLibrarySqlExpressionValidator",
        definition_sql_expression="SELECT * FROM {{ table_name }} WHERE amount < 0",
    )
    assert record.test_case_status == "Success"
    assert "FROM analytics.public.orders WHERE amount < 0" in execute.seen[0]

    # MySQL drops the database segment from the template table path
    # (schema.table, like the official parts[2:] rule).
    record, execute = _rule_case(
        "TableRuleLibrarySqlExpressionValidator",
        definition_sql_expression="SELECT * FROM {{ table_name }} WHERE amount < 0",
        dialect="mysql",
    )
    assert "FROM public.orders WHERE amount < 0" in execute.seen[0]

    # Without a threshold opt-in, any violation fails.
    record, _ = _run(
        "custom-rule",
        {"COUNT(*) FROM (SELECT": 1, "COUNT(*)": 10},
        params={},
        validator_class="TableRuleLibrarySqlExpressionValidator",
        definition_sql_expression="SELECT * FROM {{ table_name }}",
    )
    assert record.test_case_status == "Failed"

    # With the definition declaring thresholdUnit, the threshold tolerates.
    record, _ = _run(
        "custom-rule",
        {"COUNT(*) FROM (SELECT": 1, "COUNT(*)": 100},
        params={"threshold": "1", "thresholdUnit": "PERCENTAGE"},
        validator_class="TableRuleLibrarySqlExpressionValidator",
        definition_sql_expression="SELECT * FROM {{ table_name }}",
        declares_threshold_unit=True,
    )
    assert record.test_case_status == "Success"

    # A fanned-out rule (more violations than table rows) reports no split.
    record, _ = _run(
        "custom-rule",
        {"COUNT(*) FROM (SELECT": 12, "COUNT(*)": 10},
        params={},
        validator_class="TableRuleLibrarySqlExpressionValidator",
        definition_sql_expression="SELECT * FROM {{ table_name }}",
    )
    assert record.test_case_status == "Failed"
    assert record.passed_rows is None and record.failed_rows is None


def test_rule_library_template_and_safety() -> None:
    assert (
        render_sql_template(
            "SELECT * FROM {{ table_name }} WHERE {{ column_name }} = 'x'",
            {"table_name": "db.schema.t", "column_name": "email"},
        )
        == "SELECT * FROM db.schema.t WHERE email = 'x'"
    )
    with pytest.raises(WorkflowError, match="undefined parameters"):
        render_sql_template("{{ missing }}", {"table_name": "t"})
    with pytest.raises(WorkflowError, match="no sqlExpression"):
        _rule_case(
            "ColumnRuleLibrarySqlExpressionValidator",
            params={},
            definition_sql_expression=None,
        )
    # A sqlExpression carried only by the test-case parameters is not a
    # template: the official validator reads the definition only.
    with pytest.raises(WorkflowError, match="no sqlExpression"):
        _rule_case(
            "TableRuleLibrarySqlExpressionValidator",
            params={"sqlExpression": "SELECT 1"},
            definition_sql_expression=None,
        )
    with pytest.raises(WorkflowError, match="unsafe sqlExpression"):
        _rule_case(
            "TableRuleLibrarySqlExpressionValidator",
            definition_sql_expression="DELETE FROM {{ table_name }}",
        )
    # A validatorClass the builder does not know fails closed as unknown.
    with pytest.raises(WorkflowError, match="not a known test definition"):
        _run(
            "custom-rule",
            {},
            validator_class="SomeOtherValidator",
        )


def test_is_safe_sql_query() -> None:
    assert is_safe_sql_query("SELECT * FROM t WHERE x = 1")
    assert is_safe_sql_query("WITH c AS (SELECT 1) SELECT * FROM c")
    assert not is_safe_sql_query("SELECT 1; DROP TABLE t")
    assert not is_safe_sql_query("UPDATE t SET x = 1")
    assert not is_safe_sql_query("SELECT LOAD_FILE('/etc/passwd')")
    assert not is_safe_sql_query("SELECT * FROM (DELETE FROM t) AS x")
