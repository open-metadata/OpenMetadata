# Copyright 2026 SmartMetadata authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0

"""Validator library for server-pulled test cases.

Clean-room port of the official validator *semantics* at pin ``a3012259ca``
(``data_quality/validations/column|table/base/*.py``) onto the product's
execution surface: each validator compiles its pulled test case into scalar
SQL statements run through the existing DB-API execute callback, and
computes the verdict itself. No validator is a stub — every registered
definition runs real SQL. Definitions with no validator fail closed in
the builder.

Parameter names are verbatim from the official test-definition seed JSONs
(``openmetadata-service/.../json/data/tests/*.json``). Threshold semantics
mirror official ``validations/thresholds.py``.

ADR:2026-11-08-validator-compile-table-diff-params
"""

from __future__ import annotations

import json
import math
import re
from abc import ABC, abstractmethod
from ast import literal_eval
from collections import Counter
from collections.abc import Callable
from dataclasses import dataclass
from decimal import Decimal
from typing import Any, ClassVar

import sqlparse
from sqlparse import tokens as sql_tokens
from sqlparse.sql import Parenthesis

from smartmetadata_ingestion.connectors.profile_sql import (
    can_hold_empty_string,
    is_numeric_type,
    is_string_type,
)
from smartmetadata_ingestion.data_quality import sql as dq_sql
from smartmetadata_ingestion.data_quality.location_shapes import (
    LOCATION_SHAPES_ENV_VAR,
    LocationRing,
    LocationShape,
    LocationShapes,
    default_location_shapes,
    resolve_location_shapes_path,
)
from smartmetadata_ingestion.data_quality.models import (
    PulledTestCase,
    TableContext,
)
from smartmetadata_ingestion.errors import WorkflowError
from smartmetadata_ingestion.records import TestCaseResultRecord

ExecuteFn = Callable[[str], Any]
FetchAllFn = Callable[[str], list[tuple[Any, ...]]]

# Dialects whose tables carry no database segment in a rule-library
# template's table path (official
# ``column|tableRuleLibrarySqlExpressionValidator.DATABASES_WITHOUT_DATABASE_CONCEPT``).
_NO_DATABASE_CONCEPT_DIALECTS = frozenset(
    {"athena", "mysql", "mariadb", "sqlite", "cockroach"}
)

@dataclass(frozen=True)
class FailureThreshold:
    """What a test case tolerates before it is reported as failed."""

    value: float = 0.0
    unit: str = "ABSOLUTE"


def parse_threshold(test_case: PulledTestCase) -> FailureThreshold:
    raw = test_case.param("threshold")
    unit = (test_case.param("thresholdUnit") or "ABSOLUTE").strip().upper()
    if unit not in {"ABSOLUTE", "PERCENTAGE"}:
        raise WorkflowError(
            f"test case {test_case.fully_qualified_name!r} has an unsupported "
            f"thresholdUnit {unit!r}"
        )
    if raw is None:
        return FailureThreshold()
    try:
        value = float(raw)
    except (TypeError, ValueError) as exc:
        raise WorkflowError(
            f"test case {test_case.fully_qualified_name!r} has a non-numeric threshold {raw!r}"
        ) from exc
    if not math.isfinite(value) or value < 0:
        # Official `is_usable`: an unusable threshold tolerates nothing.
        return FailureThreshold()
    return FailureThreshold(value=value, unit=unit)


def row_within(failed: int, total: int | None, threshold: FailureThreshold) -> bool:
    """Row tolerance: failures within the threshold (official `_apply_row_threshold`).

    The percentage comparison is exact Decimal arithmetic, like the
    official helper: dividing the failures first goes through an
    inexact float (7 / 100 * 100 is 7.000000000000001) and fails a count
    sitting exactly on the threshold.
    """
    if threshold.unit == "PERCENTAGE":
        if total is None or total <= 0:
            return failed <= 0
        allowed = Decimal(str(threshold.value)) / 100 * total
        return failed <= allowed
    return failed <= threshold.value


def widen_bounds(
    min_bound: float | None,
    max_bound: float | None,
    threshold: FailureThreshold,
) -> tuple[float | None, float | None]:
    """Widen already-resolved bounds by the failure threshold (official `apply_bound_tolerance`).

    An unset bound stays unset; a zero reference stays strict (a percentage
    of 0 is 0).
    """
    if threshold.value == 0:
        return min_bound, max_bound

    def widen(bound: float | None, sign: float) -> float | None:
        if bound is None:
            return None
        if threshold.unit == "PERCENTAGE":
            return bound + sign * abs(bound) * threshold.value / 100
        return bound + sign * threshold.value

    return widen(min_bound, -1), widen(max_bound, 1)


def within_tolerance(actual: float, expected: float, threshold: FailureThreshold) -> bool:
    """Deviation tolerance for exact-value validators."""
    if threshold.unit == "PERCENTAGE":
        tolerance = abs(expected) * threshold.value / 100
    else:
        tolerance = threshold.value
    return abs(actual - expected) <= tolerance


def parse_set_param(raw: str, *, boolean_column: bool) -> list[Any]:
    """Parse an allowed/forbidden set exactly like official `parse_set_values`.

    ``literal_eval`` first, JSON fallback; on a boolean column the strings
    ``"true"``/``"false"`` become booleans.
    """
    try:
        value = literal_eval(raw)
    except (ValueError, SyntaxError):
        try:
            value = json.loads(raw)
        except (ValueError, TypeError) as exc:
            raise WorkflowError(f"could not parse set value {raw!r}") from exc
    if not isinstance(value, (list, tuple, set)):
        raise WorkflowError(f"a set of values must be a list, got {raw!r}")
    parsed = list(value)
    if boolean_column:
        return [
            {"true": True, "false": False}.get(item.lower(), item)
            if isinstance(item, str)
            else item
            for item in parsed
        ]
    return parsed


class Validator(ABC):
    """One compiled test case: SQL in, ``TestCaseResultRecord`` out."""

    definition_name: ClassVar[str]

    def __init__(
        self,
        *,
        test_case: PulledTestCase,
        table: TableContext,
        dialect: str,
        execute: ExecuteFn,
        timestamp: int,
        fetch_all: FetchAllFn | None = None,
        location_shapes: LocationShapes | None = None,
    ) -> None:
        self.test_case = test_case
        self.table = table
        self.dialect = dialect
        self._execute = execute
        self.timestamp = timestamp
        # Row fetching (expected-location validator) and the reference
        # shapes it checks against. Both are injected by the builder; a
        # validator that needs one and does not get it fails closed.
        self._fetch_all = fetch_all
        self._location_shapes = location_shapes

    @abstractmethod
    def run(self) -> TestCaseResultRecord: ...

    # -- shared helpers -------------------------------------------------

    def _scalar(self, sql: str) -> Any:
        value = self._execute(sql)
        if value is None:
            raise WorkflowError(
                f"test case {self.test_case.fully_qualified_name!r} query returned no rows: {sql}"
            )
        return value

    def _scalar_or_none(self, sql: str) -> Any:
        # Aggregates over an empty (or all-NULL) column return one row with
        # NULL — that is an observed "no value", not a missing row, so the
        # callers that guard `is not None` read through here instead of
        # `_scalar`, which would raise and make their guards dead code.
        return self._execute(sql)

    def _count(self, sql: str) -> int:
        return int(self._scalar(sql))

    def _fetch_all_rows(self, sql: str) -> list[tuple[Any, ...]]:
        if self._fetch_all is None:
            raise WorkflowError(
                f"test case {self.test_case.fully_qualified_name!r} needs a "
                "row-fetch callback, but the workflow did not provide one"
            )
        rows = self._fetch_all(sql)
        return [tuple(row) for row in rows]

    def _table_sql(self) -> str:
        return dq_sql.table_sql(self.dialect, self.table.table)

    def _column(self) -> str:
        name = self.test_case.column_name()
        if not name:
            raise WorkflowError(
                f"test case {self.test_case.fully_qualified_name!r} is a "
                "column test but its entityLink names no column"
            )
        if self.table.column(name) is None:
            raise WorkflowError(
                f"column {name!r} of test case "
                f"{self.test_case.fully_qualified_name!r} is not in table "
                f"{self.table.table.fqn!r}"
            )
        return name

    def _column_sql(self) -> str:
        return dq_sql.quote_ident(self.dialect, self._column())

    def _column_data_type(self) -> str | None:
        info = self.table.column(self._column())
        return info.data_type if info is not None else None

    def _threshold(self) -> FailureThreshold:
        return parse_threshold(self.test_case)

    def _param(self, name: str, *, required: bool = False) -> str | None:
        value = self.test_case.param(name)
        if value is None and required:
            raise WorkflowError(
                f"test case {self.test_case.fully_qualified_name!r} is "
                f"missing required parameter {name!r}"
            )
        return value

    def _float_param(
        self, name: str, *, required: bool = False, default: float | None = None
    ) -> float | None:
        raw = self._param(name, required=required)
        if raw is None:
            return default
        try:
            return float(raw)
        except (TypeError, ValueError) as exc:
            raise WorkflowError(
                f"test case {self.test_case.fully_qualified_name!r} has a "
                f"non-numeric parameter {name}={raw!r}"
            ) from exc

    def _int_param(
        self, name: str, *, required: bool = False, default: int | None = None
    ) -> int | None:
        value = self._float_param(name, required=required)
        if value is None:
            return default
        if not value.is_integer():
            raise WorkflowError(
                f"test case {self.test_case.fully_qualified_name!r} has a "
                f"non-integer parameter {name}={value!r}"
            )
        return int(value)

    def _bool_param(self, name: str, *, default: bool = False) -> bool:
        raw = self._param(name)
        if raw is None:
            return default
        lowered = raw.strip().lower()
        if lowered in {"true", "false"}:
            return lowered == "true"
        raise WorkflowError(
            f"test case {self.test_case.fully_qualified_name!r} has a "
            f"non-boolean parameter {name}={raw!r}"
        )

    def _set_param(self, name: str, *, required: bool = False) -> list[Any]:
        raw = self._param(name, required=required)
        if raw is None:
            return []
        return parse_set_param(
            raw,
            boolean_column=((self._column_data_type() or "").lower().strip() == "boolean"),
        )

    def _result(
        self,
        status: str,
        message: str,
        values: list[tuple[str, Any]],
        *,
        passed_rows: int | None = None,
        failed_rows: int | None = None,
    ) -> TestCaseResultRecord:
        record = TestCaseResultRecord(
            test_case_fqn=self.test_case.fully_qualified_name,
            timestamp=self.timestamp,
            test_case_status=status,
            test_result_value=[
                {"name": name, "value": _result_str(value)} for name, value in values
            ],
            result=message,
        )
        if self.test_case.compute_passed_failed_row_count and passed_rows is not None:
            record.passed_rows = passed_rows
        if self.test_case.compute_passed_failed_row_count and failed_rows is not None:
            record.failed_rows = failed_rows
        return record

    def _status(self, matched: bool) -> str:
        return "Success" if matched else "Failed"


def _result_str(value: Any) -> str:
    if value is None:
        return "None"
    if isinstance(value, float):
        return repr(value)
    return str(value)


# -- user-authored SQL ------------------------------------------------------
# The custom-SQL and rule-library validators execute SQL the user wrote
# (a test-case parameter or a rule-library template), so it is screened
# exactly like official ``is_safe_sql_query`` (``utils/helpers.py``):
# only read statements, no writes, no file/system functions, no
# ``INTO OUTFILE``/``DUMPFILE``. An unsafe expression fails closed with a
# WorkflowError, which the workflow turns into a per-case Aborted result.

_FORBIDDEN_STATEMENT_TYPES = frozenset(
    {"CREATE", "ALTER", "DROP", "TRUNCATE", "INSERT", "UPDATE", "DELETE", "MERGE"}
)
_FORBIDDEN_STATEMENT_STARTS = _FORBIDDEN_STATEMENT_TYPES | frozenset(
    {
        "COMMENT",
        "RENAME",
        "CALL",
        "GRANT",
        "REVOKE",
        "BEGIN",
        "COMMIT",
        "ROLLBACK",
        "SAVEPOINT",
        "COPY",
        "EXEC",
        "EXECUTE",
    }
)
_FORBIDDEN_STATEMENT_PREFIXES = (
    ("EXPLAIN", "PLAN"),
    ("LOCK", "TABLE"),
    ("UNLOCK", "TABLE"),
    ("SET", "TRANSACTION"),
)
_FORBIDDEN_SQL_FUNCTIONS = frozenset(
    {
        "LOAD_FILE",
        "PG_READ_FILE",
        "PG_WRITE_FILE",
        "PG_READ_BINARY_FILE",
        "LO_IMPORT",
        "LO_EXPORT",
        "LO_FROM_BYTEA",
        "LO_GET",
        "XP_CMDSHELL",
        "XP_REGREAD",
        "XP_REGWRITE",
        "XP_SERVICECONTROL",
        "SP_OACREATE",
        "SP_OAMETHOD",
    }
)
_FORBIDDEN_SQL_CLAUSES = (("INTO", "OUTFILE"), ("INTO", "DUMPFILE"))


def _significant_tokens(statement: Any) -> list[str]:
    return [
        token.normalized.upper()
        for token in statement.flatten()
        if not token.is_whitespace and token.ttype not in sql_tokens.Comment
    ]


def _statement_is_forbidden(values: list[str], statement: Any) -> bool:
    if not values:
        return False
    statement_type = statement.get_type()
    if statement_type is not None and statement_type.upper() in _FORBIDDEN_STATEMENT_TYPES:
        return True
    if values[0] in _FORBIDDEN_STATEMENT_STARTS:
        return True
    return any(values[: len(prefix)] == list(prefix) for prefix in _FORBIDDEN_STATEMENT_PREFIXES)


def _group_contains_forbidden_statement(group: Any) -> bool:
    for token in group.tokens:
        if isinstance(token, Parenthesis) and not isinstance(token.parent, sqlparse.sql.Function):
            for nested in sqlparse.parse(token.value[1:-1]):
                if _statement_is_forbidden(_significant_tokens(nested), nested):
                    return True
                if _group_contains_forbidden_statement(nested):
                    return True
        elif token.is_group and _group_contains_forbidden_statement(token):
            return True
    return False


def is_safe_sql_query(sql_query: str) -> bool:
    """Whether user-authored SQL is a read-only query (official ``is_safe_sql_query``)."""
    for statement in sqlparse.parse(sql_query):
        values = _significant_tokens(statement)
        if _statement_is_forbidden(values, statement):
            return False
        if _group_contains_forbidden_statement(statement):
            return False
        for index, value in enumerate(values):
            if (
                value.strip('`"[]') in _FORBIDDEN_SQL_FUNCTIONS
                and index + 1 < len(values)
                and values[index + 1] == "("
            ):
                return False
        if any(
            values[index : index + len(clause)] == list(clause)
            for clause in _FORBIDDEN_SQL_CLAUSES
            for index in range(len(values) - len(clause) + 1)
        ):
            return False
    return True


_OPERATORS: dict[str, Callable[[Any, Any], bool]] = {
    "<": lambda result, threshold: result < threshold,
    "<=": lambda result, threshold: result <= threshold,
    ">": lambda result, threshold: result > threshold,
    ">=": lambda result, threshold: result >= threshold,
    "==": lambda result, threshold: result == threshold,
    "!=": lambda result, threshold: result != threshold,
}


def evaluate_operator(threshold: float, operator: str, result: float) -> bool:
    """Compare ``result`` against ``threshold`` (official ``evaluate_threshold``).

    An unknown operator reads as ``<=``, like the official lookup's
    default.
    """
    return _OPERATORS.get(operator, _OPERATORS["<="])(result, threshold)


def _count_rows_sql(sql: str) -> str:
    """Wrap a user query so the scalar execute callback returns its row count."""
    return f"SELECT COUNT(*) FROM ({sql.rstrip().rstrip(';')}) AS _counted_rows"


_TEMPLATE_PLACEHOLDER = re.compile(r"\{\{\s*([A-Za-z_][A-Za-z0-9_]*)\s*\}\}")


def render_sql_template(template: str, params: dict[str, str]) -> str:
    """Render ``{{ name }}`` placeholders of a rule-library SQL template.

    Official ``render_sql_expression`` renders the template with a
    sandboxed Jinja2 environment; this surface has no Jinja2 dependency,
    so only plain ``{{ name }}`` placeholders are substituted — no
    filters or control structures. An unknown placeholder fails closed
    instead of rendering silently, like the official strict-undefined
    environment.
    """
    missing: list[str] = []

    def substitute(match: re.Match[str]) -> str:
        name = match.group(1)
        if name not in params:
            missing.append(name)
            return match.group(0)
        return params[name]

    rendered = _TEMPLATE_PLACEHOLDER.sub(substitute, template)
    if missing:
        raise WorkflowError(
            f"SQL expression template names undefined parameters: "
            f"{', '.join(sorted(set(missing)))}; "
            f"available parameters: {', '.join(sorted(params))}"
        )
    return rendered


# -- point-in-shape geometry --------------------------------------------------
# The expected-location validator checks a lat/lon point against reference
# shapes buffered by the radius (official
# ``columnValuesToBeAtExpectedLocation``: the shape buffered by
# ``radius / 100000`` degrees, then ``contains``). A point is inside a
# buffered shape exactly when it is inside the shape or within the radius
# of its boundary, so no geometry library is needed: ray casting for
# containment, segment distance for the buffer.


def _point_in_ring(lon: float, lat: float, ring: LocationRing) -> bool:
    """Even-odd ray casting: is the point inside this ring?"""
    inside = False
    count = len(ring)
    for index in range(count):
        x1, y1 = ring[index]
        x2, y2 = ring[(index + 1) % count]
        if (y1 > lat) != (y2 > lat):
            intersect_x = (x2 - x1) * (lat - y1) / (y2 - y1) + x1
            if lon < intersect_x:
                inside = not inside
    return inside


def _point_segment_distance(
    lon: float, lat: float, x1: float, y1: float, x2: float, y2: float
) -> float:
    dx, dy = x2 - x1, y2 - y1
    length_sq = dx * dx + dy * dy
    if length_sq == 0:
        return math.hypot(lon - x1, lat - y1)
    fraction = ((lon - x1) * dx + (lat - y1) * dy) / length_sq
    fraction = max(0.0, min(1.0, fraction))
    return math.hypot(lon - (x1 + fraction * dx), lat - (y1 + fraction * dy))


def _point_in_buffered_shape(
    lon: float, lat: float, shape: LocationShape, radius_degrees: float
) -> bool:
    """Is the point inside the shape, or within the radius of its boundary?"""
    rings = shape
    if not rings:
        return False
    if _point_in_ring(lon, lat, rings[0]) and not any(
        _point_in_ring(lon, lat, hole) for hole in rings[1:]
    ):
        return True
    if radius_degrees <= 0:
        return False
    for ring in rings:
        for index in range(len(ring)):
            x1, y1 = ring[index]
            x2, y2 = ring[(index + 1) % len(ring)]
            if _point_segment_distance(lon, lat, x1, y1, x2, y2) <= radius_degrees:
                return True
    return False


# -- column validators ----------------------------------------------------


class ColumnValuesToBeNotNullValidator(Validator):
    definition_name = "columnValuesToBeNotNull"

    def run(self) -> TestCaseResultRecord:
        table = self._table_sql()
        column = self._column_sql()
        nulls = self._count(f"SELECT COUNT(*) FROM {table} WHERE {column} IS NULL")
        total = self._count(f"SELECT COUNT(*) FROM {table}")
        threshold = self._threshold()
        matched = row_within(nulls, total, threshold)
        return self._result(
            self._status(matched),
            f"Found {nulls} null values out of {total} rows in column {self._column()}",
            [("nullCount", nulls), ("rowCount", total)],
            passed_rows=total - nulls,
            failed_rows=nulls,
        )


class ColumnValuesToBeUniqueValidator(Validator):
    definition_name = "columnValuesToBeUnique"

    def run(self) -> TestCaseResultRecord:
        table = self._table_sql()
        column = self._column_sql()
        distinct = self._count(f"SELECT COUNT(DISTINCT {column}) FROM {table}")
        total = self._count(f"SELECT COUNT(*) FROM {table}")
        duplicates = total - distinct
        threshold = self._threshold()
        matched = row_within(duplicates, total, threshold)
        return self._result(
            self._status(matched),
            f"Found {duplicates} duplicate values out of {total} rows in column {self._column()}",
            [("distinctCount", distinct), ("rowCount", total)],
            passed_rows=total - duplicates,
            failed_rows=duplicates,
        )


class ColumnValuesToBeBetweenValidator(Validator):
    definition_name = "columnValuesToBeBetween"

    def run(self) -> TestCaseResultRecord:
        table = self._table_sql()
        column = self._column_sql()
        raw_min = self._float_param("minValue")
        raw_max = self._float_param("maxValue")
        min_bound, max_bound = widen_bounds(raw_min, raw_max, self._threshold())
        observed_min = self._scalar_or_none(f"SELECT MIN({column}) FROM {table}")
        observed_max = self._scalar_or_none(f"SELECT MAX({column}) FROM {table}")
        matched = self._in_bounds(observed_min, observed_max, min_bound, max_bound)
        total = violations = None
        if self.test_case.compute_passed_failed_row_count:
            total = self._count(f"SELECT COUNT(*) FROM {table}")
            # Violations count against the raw bounds (official
            # `_run_violation_count` reads the test parameters, not the
            # widened bounds); the row threshold then tolerates them.
            violations = self._count(
                "SELECT COUNT(*) FROM "
                f"{table} WHERE {self._violation_predicate(column, raw_min, raw_max)}"
            )
            if self._threshold().value > 0:
                matched = matched and row_within(violations, total, self._threshold())
        return self._result(
            self._status(matched),
            f"Column {self._column()} min {observed_min} max {observed_max} "
            f"against bounds [{min_bound}, {max_bound}]",
            [("min", observed_min), ("max", observed_max)],
            passed_rows=None if total is None else total - (violations or 0),
            failed_rows=violations,
        )

    @staticmethod
    def _in_bounds(
        observed_min: Any,
        observed_max: Any,
        min_bound: float | None,
        max_bound: float | None,
    ) -> bool:
        # An empty (or all-NULL) column has no observed min/max; there is
        # nothing outside the bounds, so that side holds.
        if observed_min is not None and min_bound is not None:
            if not observed_min >= min_bound:
                return False
        if observed_max is not None and max_bound is not None:
            if not observed_max <= max_bound:
                return False
        return True

    def _violation_predicate(
        self, column: str, min_bound: float | None, max_bound: float | None
    ) -> str:
        conditions: list[str] = []
        if min_bound is not None:
            conditions.append(f"{column} < {dq_sql.literal(min_bound)}")
        if max_bound is not None:
            conditions.append(f"{column} > {dq_sql.literal(max_bound)}")
        if not conditions:
            return "1 = 0"
        return " OR ".join(conditions)


class _AggregateBetweenValidator(Validator):
    """A column aggregate that must lie between two bounds."""

    min_param: ClassVar[str]
    max_param: ClassVar[str]
    metric_name: ClassVar[str]

    def _aggregate_sql(self, column_sql: str) -> str:
        raise NotImplementedError

    def _require_computable_aggregate(self, metric_name: str) -> None:
        """Fail closed before issuing SQL when pin's metric for this
        validator returns None.

        Pin's Min/Max/Median ``fn()`` returns None for columns that are
        neither quantifiable nor concatenable (``static/min.py``,
        ``static/max.py``, ``window/median.py``; ENUM is in neither set,
        ``orm/registry.py`` QUANTIFIABLE_SET / CONCATENABLE_SET), and
        the official validator aborts the case instead of comparing a
        value. Running the aggregate over the raw values would return
        a string and crash the float comparison in ``run()``, so fail
        closed here; the workflow turns the WorkflowError into a
        per-case Aborted result.

        Date-time columns fail closed here too, although pin's Min/Max
        compute them: the product's bounds are floats and the shared
        ``run()`` cannot compare a datetime, so running the SQL would
        crash the same way. Full date-time-bound support is a separate
        gap, not invented here.
        """
        data_type = self._column_data_type()
        if not is_numeric_type(data_type) and not is_string_type(data_type):
            raise WorkflowError(
                f"test case {self.test_case.fully_qualified_name!r} cannot "
                f"compute a {metric_name} for column {self._column()!r} of type "
                f"{data_type!r}: official {metric_name.capitalize()} is None "
                "for columns that are neither quantifiable nor concatenable"
            )

    def run(self) -> TestCaseResultRecord:
        table = self._table_sql()
        column = self._column_sql()
        aggregate_sql = self._aggregate_sql(column)
        observed = self._scalar_or_none(f"SELECT {aggregate_sql} FROM {table}")
        min_bound, max_bound = widen_bounds(
            self._float_param(self.min_param),
            self._float_param(self.max_param),
            self._threshold(),
        )
        matched = True
        if observed is not None and min_bound is not None:
            matched = matched and observed >= min_bound
        if observed is not None and max_bound is not None:
            matched = matched and observed <= max_bound
        return self._result(
            self._status(matched),
            f"Column {self._column()} {self.metric_name} {observed} against "
            f"bounds [{min_bound}, {max_bound}]",
            [(self.metric_name, observed)],
        )


class ColumnValueMeanToBeBetweenValidator(_AggregateBetweenValidator):
    definition_name = "columnValueMeanToBeBetween"
    min_param = "minValueForMeanInCol"
    max_param = "maxValueForMeanInCol"
    metric_name = "mean"

    def _aggregate_sql(self, column_sql: str) -> str:
        return f"AVG({column_sql})"


class ColumnValueMinToBeBetweenValidator(_AggregateBetweenValidator):
    definition_name = "columnValueMinToBeBetween"
    min_param = "minValueForMinInCol"
    max_param = "maxValueForMinInCol"
    metric_name = "min"

    def run(self) -> TestCaseResultRecord:
        self._require_computable_aggregate("min")
        return super().run()

    def _aggregate_sql(self, column_sql: str) -> str:
        # Pin Min.fn: concatenable columns take the min of the length
        # (static/min.py: MinFn(LenFn(col))).
        if is_string_type(self._column_data_type()):
            column_sql = dq_sql.length_sql(self.dialect, column_sql)
        return f"MIN({column_sql})"


class ColumnValueMaxToBeBetweenValidator(_AggregateBetweenValidator):
    definition_name = "columnValueMaxToBeBetween"
    min_param = "minValueForMaxInCol"
    max_param = "maxValueForMaxInCol"
    metric_name = "max"

    def run(self) -> TestCaseResultRecord:
        self._require_computable_aggregate("max")
        return super().run()

    def _aggregate_sql(self, column_sql: str) -> str:
        # Pin Max.fn: concatenable columns take the max of the length
        # (static/max.py: MaxFn(LenFn(col))).
        if is_string_type(self._column_data_type()):
            column_sql = dq_sql.length_sql(self.dialect, column_sql)
        return f"MAX({column_sql})"


class ColumnValueStdDevToBeBetweenValidator(_AggregateBetweenValidator):
    definition_name = "columnValueStdDevToBeBetween"
    min_param = "minValueForStdDevInCol"
    max_param = "maxValueForStdDevInCol"
    metric_name = "stddev"

    def _aggregate_sql(self, column_sql: str) -> str:
        return dq_sql.stddev_sql(self.dialect, column_sql)


class ColumnValueMedianToBeBetweenValidator(_AggregateBetweenValidator):
    """Median bounds. SQL compiles this batch; live acceptance waits for
    the (c) window metric `median` (Wave 3 serial point 6) — no median
    value is ever faked inside the validator.

    String columns median over their length (official Median.fn: LenFn
    for concatenable columns); the shared percentile renderer supplies
    the per-dialect compile, including MySQL (needs the table source).

    ADR:2026-11-08-validator-compile-table-diff-params
    ADR:2026-11-10-profiler-window-hybrid-metrics
    """

    definition_name = "columnValueMedianToBeBetween"
    min_param = "minValueForMedianInCol"
    max_param = "maxValueForMedianInCol"
    metric_name = "median"

    def run(self) -> TestCaseResultRecord:
        self._require_computable_aggregate("median")
        return super().run()

    def _aggregate_sql(self, column_sql: str) -> str:
        if is_string_type(self._column_data_type()):
            column_sql = dq_sql.length_sql(self.dialect, column_sql)
        return dq_sql.median_sql(self.dialect, column_sql, table_sql=self._table_sql())


class ColumnValuesSumToBeBetweenValidator(_AggregateBetweenValidator):
    definition_name = "columnValuesSumToBeBetween"
    min_param = "minValueForColSum"
    max_param = "maxValueForColSum"
    metric_name = "sum"

    def _aggregate_sql(self, column_sql: str) -> str:
        return f"SUM({column_sql})"


class ColumnValuesToBeInSetValidator(Validator):
    definition_name = "columnValuesToBeInSet"

    def run(self) -> TestCaseResultRecord:
        table = self._table_sql()
        column = self._column_sql()
        allowed = self._set_param("allowedValues", required=True)
        match_enum = self._bool_param("matchEnum", default=False)
        in_set = self._count(
            f"SELECT COUNT(*) FROM {table} WHERE {column} IN {dq_sql.literal_list(allowed)}"
        )
        values: list[tuple[str, Any]] = [("countInSet", in_set)]
        if match_enum:
            total = self._count(f"SELECT COUNT({column}) FROM {table}")
            violations = total - in_set
            matched = row_within(violations, total, self._threshold())
            values.append(("rowCount", total))
            return self._result(
                self._status(matched),
                f"Found {violations} values outside the allowed set out of "
                f"{total} non-null values in column {self._column()}",
                values,
                passed_rows=in_set,
                failed_rows=violations,
            )
        matched = in_set > 0
        return self._result(
            self._status(matched),
            f"Found {in_set} values inside the allowed set in column {self._column()}",
            values,
            passed_rows=in_set,
        )


class ColumnValuesToBeNotInSetValidator(Validator):
    definition_name = "columnValuesToBeNotInSet"

    def run(self) -> TestCaseResultRecord:
        table = self._table_sql()
        column = self._column_sql()
        forbidden = self._set_param("forbiddenValues", required=True)
        in_set = self._count(
            f"SELECT COUNT(*) FROM {table} WHERE {column} IN {dq_sql.literal_list(forbidden)}"
        )
        total = self._count(f"SELECT COUNT(*) FROM {table}")
        matched = row_within(in_set, total, self._threshold())
        return self._result(
            self._status(matched),
            f"Found {in_set} forbidden values out of {total} rows in column {self._column()}",
            [("countInSet", in_set), ("rowCount", total)],
            passed_rows=total - in_set,
            failed_rows=in_set,
        )


class ColumnValuesToMatchRegexValidator(Validator):
    definition_name = "columnValuesToMatchRegex"

    def run(self) -> TestCaseResultRecord:
        table = self._table_sql()
        column = self._column_sql()
        pattern = self._param("regex", required=True)
        assert pattern is not None
        match_sql = dq_sql.regex_match_sql(self.dialect, column, dq_sql.literal(pattern))
        values_count = self._count(f"SELECT COUNT({column}) FROM {table}")
        match_count = self._count(f"SELECT COUNT(*) FROM {table} WHERE {match_sql}")
        violations = values_count - match_count
        matched = row_within(violations, values_count, self._threshold())
        return self._result(
            self._status(matched),
            f"Found {violations} values not matching the regex out of "
            f"{values_count} non-null values in column {self._column()}",
            [("valuesCount", values_count), ("regexCount", match_count)],
            passed_rows=match_count,
            failed_rows=violations,
        )


class ColumnValuesToNotMatchRegexValidator(Validator):
    definition_name = "columnValuesToNotMatchRegex"

    def run(self) -> TestCaseResultRecord:
        table = self._table_sql()
        column = self._column_sql()
        pattern = self._param("forbiddenRegex", required=True)
        assert pattern is not None
        match_sql = dq_sql.regex_match_sql(self.dialect, column, dq_sql.literal(pattern))
        values_count = self._count(f"SELECT COUNT({column}) FROM {table}")
        match_count = self._count(f"SELECT COUNT(*) FROM {table} WHERE {match_sql}")
        matched = row_within(match_count, values_count, self._threshold())
        return self._result(
            self._status(matched),
            f"Found {match_count} values matching the forbidden regex out "
            f"of {values_count} non-null values in column {self._column()}",
            [("valuesCount", values_count), ("regexCount", match_count)],
            passed_rows=values_count - match_count,
            failed_rows=match_count,
        )


class ColumnValueLengthsToBeBetweenValidator(Validator):
    definition_name = "columnValueLengthsToBeBetween"

    def run(self) -> TestCaseResultRecord:
        table = self._table_sql()
        column = self._column_sql()
        length_expr = dq_sql.length_sql(self.dialect, column)
        min_bound, max_bound = widen_bounds(
            self._float_param("minLength"),
            self._float_param("maxLength"),
            self._threshold(),
        )
        observed_min = self._scalar_or_none(f"SELECT MIN({length_expr}) FROM {table}")
        observed_max = self._scalar_or_none(f"SELECT MAX({length_expr}) FROM {table}")
        matched = ColumnValuesToBeBetweenValidator._in_bounds(
            observed_min, observed_max, min_bound, max_bound
        )
        return self._result(
            self._status(matched),
            f"Column {self._column()} value lengths min {observed_min} max "
            f"{observed_max} against bounds [{min_bound}, {max_bound}]",
            [("minLength", observed_min), ("maxLength", observed_max)],
        )


class ColumnValuesMissingCountValidator(Validator):
    definition_name = "columnValuesMissingCount"

    def run(self) -> TestCaseResultRecord:
        table = self._table_sql()
        column = self._column_sql()
        expected = self._int_param("missingCountValue", required=True)
        assert expected is not None
        match_value = self._param("missingValueMatch")
        predicate = self._missing_predicate(column)
        null_missing = self._count(f"SELECT COUNT(*) FROM {table} WHERE {predicate}")
        values: list[tuple[str, Any]] = [("nullMissingCount", null_missing)]
        total = null_missing
        if match_value is not None:
            in_set = self._count(
                f"SELECT COUNT(*) FROM {table} WHERE {column} = {dq_sql.literal(match_value)}"
            )
            values.append(("countInSet", in_set))
            total += in_set
        values.append(("total_missing_count", total))
        matched = within_tolerance(float(total), float(expected), self._threshold())
        return self._result(
            self._status(matched),
            f"Found {total} missing values in column {self._column()}, expected {expected}",
            values,
        )

    def _missing_predicate(self, column: str) -> str:
        # Official `NullMissingCount`: NULL + '' — but only when the column
        # type can hold '' (numeric/date/boolean/UUID/JSON/array types raise
        # or mis-count on the comparison).
        if can_hold_empty_string(self._column_data_type()):
            return f"{column} IS NULL OR {column} = ''"
        return f"{column} IS NULL"


class ColumnValuesToBeAtExpectedLocationValidator(Validator):
    """Lat/lon points must lie at the expected location (official
    ``columnValuesToBeAtExpectedLocation``).

    The reference column (from the entity link) names a city or a postal
    code; the longitude/latitude columns hold the point. Each row is
    valid when its point lies inside one of the reference shapes for its
    reference value, buffered by ``radius`` metres
    (``radius / 100000`` degrees, like the official buffer); a row whose
    reference has no shape, or whose coordinates are missing or zero, is
    unknown. The verdict is the official one — it passes only when no
    row is invalid; the seed's ``threshold`` is not read by the official
    validator either. Dimensional results (``dimensionColumns``,
    ``dimensionFailurePolicy``) are not produced: the product's result
    record has no dimensional face.

    The reference shapes are injected through the builder, or loaded from
    the reference dataset packaged into the ingestion image at build time
    (the official 51 MB GeoJSON of French communes;
    ``SM_LOCATION_SHAPES_PATH`` overrides the path); without them the case
    fails closed instead of reporting every row unknown.
    """

    definition_name = "columnValuesToBeAtExpectedLocation"

    def run(self) -> TestCaseResultRecord:
        ref_type = self._reference_type()
        radius = self._float_param("radius", required=True)
        assert radius is not None
        longitude_column = self._named_column(self._param("longitudeColumnName", required=True))
        latitude_column = self._named_column(self._param("latitudeColumnName", required=True))
        shapes = self._shapes_for(ref_type)
        rows = self._fetch_all_rows(
            "SELECT "
            f"{self._column_sql()}, "
            f"{dq_sql.quote_ident(self.dialect, longitude_column)}, "
            f"{dq_sql.quote_ident(self.dialect, latitude_column)} "
            f"FROM {self._table_sql()}"
        )
        radius_degrees = radius / 100000
        valid = invalid = unknown = 0
        for ref, raw_lon, raw_lat in rows:
            outcome = self._classify(ref, raw_lon, raw_lat, shapes, radius_degrees)
            if outcome is True:
                valid += 1
            elif outcome is False:
                invalid += 1
            else:
                unknown += 1
        matched = invalid == 0
        return self._result(
            self._status(matched),
            f"Found validLocation={valid}, invalidLocation={invalid}, "
            f"unknownLocation={unknown} vs. expected 0 invalidLocation.",
            [
                ("validLocation", valid),
                ("invalidLocation", invalid),
                ("unknownLocation", unknown),
            ],
            passed_rows=valid,
            failed_rows=invalid,
        )

    def _reference_type(self) -> str:
        raw = self._param("locationReferenceType", required=True)
        assert raw is not None
        value: Any = raw.strip()
        try:
            parsed = literal_eval(value)
        except (ValueError, SyntaxError):
            parsed = value
        if isinstance(parsed, (list, tuple)) and len(parsed) == 1:
            value = parsed[0]
        value = str(value).strip().upper()
        if value not in {"CITY", "POSTAL_CODE"}:
            raise WorkflowError(
                f"test case {self.test_case.fully_qualified_name!r} has an "
                f"unsupported locationReferenceType {raw!r}: expected CITY or POSTAL_CODE"
            )
        return value

    def _named_column(self, name: str | None) -> str:
        if not name:
            raise WorkflowError(
                f"test case {self.test_case.fully_qualified_name!r} is missing "
                "a required location column parameter"
            )
        if self.table.column(name) is None:
            raise WorkflowError(
                f"column {name!r} of test case "
                f"{self.test_case.fully_qualified_name!r} is not in table "
                f"{self.table.table.fqn!r}"
            )
        return name

    def _shapes_for(self, ref_type: str) -> dict[str, tuple[LocationShape, ...]]:
        shapes = self._location_shapes
        if shapes is None:
            # No shapes were injected: fall back to the reference dataset
            # packaged into the image (SM_LOCATION_SHAPES_PATH overrides
            # the path). Absent entirely, the case fails closed.
            shapes = default_location_shapes()
        if shapes is None:
            raise WorkflowError(
                f"test case {self.test_case.fully_qualified_name!r} needs the "
                "location reference shapes, but no reference dataset is "
                f"available at {resolve_location_shapes_path()!r} "
                f"(override with {LOCATION_SHAPES_ENV_VAR})"
            )
        return shapes.get(ref_type, {})

    def _parse_coordinate(self, raw: Any) -> float | None:
        if raw is None:
            return None
        if isinstance(raw, str):
            text = raw.strip()
            if not text:
                return None
            try:
                return float(text)
            except ValueError:
                # Coordinates may use a comma decimal separator ("1,7743058").
                try:
                    return float(text.replace(",", "."))
                except ValueError as exc:
                    raise WorkflowError(
                        f"test case {self.test_case.fully_qualified_name!r} has an "
                        f"unreadable coordinate {raw!r}"
                    ) from exc
        try:
            return float(raw)
        except (TypeError, ValueError) as exc:
            raise WorkflowError(
                f"test case {self.test_case.fully_qualified_name!r} has an "
                f"unreadable coordinate {raw!r}"
            ) from exc

    def _classify(
        self,
        ref: Any,
        raw_lon: Any,
        raw_lat: Any,
        shapes: dict[str, tuple[LocationShape, ...]],
        radius_degrees: float,
    ) -> bool | None:
        lon = self._parse_coordinate(raw_lon)
        lat = self._parse_coordinate(raw_lat)
        if not lon or not lat:
            return None
        if ref is None or str(ref).strip() == "":
            return None
        candidates = shapes.get(str(ref).strip().casefold())
        if not candidates:
            return None
        point = (lon, lat)
        for shape in candidates:
            if _point_in_buffered_shape(point[0], point[1], shape, radius_degrees):
                return True
        return False


# -- table validators -------------------------------------------------------


class TableRowCountToBeBetweenValidator(Validator):
    definition_name = "tableRowCountToBeBetween"

    def run(self) -> TestCaseResultRecord:
        table = self._table_sql()
        total = self._count(f"SELECT COUNT(*) FROM {table}")
        min_bound, max_bound = widen_bounds(
            self._float_param("minValue"),
            self._float_param("maxValue"),
            self._threshold(),
        )
        matched = True
        if min_bound is not None:
            matched = matched and total >= min_bound
        if max_bound is not None:
            matched = matched and total <= max_bound
        return self._result(
            self._status(matched),
            f"Table {self.table.table.fqn} row count {total} against bounds "
            f"[{min_bound}, {max_bound}]",
            [("rowCount", total)],
        )


class TableRowCountToEqualValidator(Validator):
    definition_name = "tableRowCountToEqual"

    def run(self) -> TestCaseResultRecord:
        table = self._table_sql()
        expected = self._int_param("value", required=True)
        assert expected is not None
        total = self._count(f"SELECT COUNT(*) FROM {table}")
        matched = within_tolerance(float(total), float(expected), self._threshold())
        return self._result(
            self._status(matched),
            f"Table {self.table.table.fqn} row count {total}, expected {expected}",
            [("rowCount", total)],
        )


class TableColumnCountToBeBetweenValidator(Validator):
    definition_name = "tableColumnCountToBeBetween"

    def run(self) -> TestCaseResultRecord:
        count = self.table.column_count
        min_bound, max_bound = widen_bounds(
            self._float_param("minColValue"),
            self._float_param("maxColValue"),
            self._threshold(),
        )
        matched = True
        if min_bound is not None:
            matched = matched and count >= min_bound
        if max_bound is not None:
            matched = matched and count <= max_bound
        return self._result(
            self._status(matched),
            f"Table {self.table.table.fqn} column count {count} against "
            f"bounds [{min_bound}, {max_bound}]",
            [("columnCount", count)],
        )


class TableColumnCountToEqualValidator(Validator):
    definition_name = "tableColumnCountToEqual"

    def run(self) -> TestCaseResultRecord:
        expected = self._int_param("columnCount", required=True)
        assert expected is not None
        count = self.table.column_count
        matched = within_tolerance(float(count), float(expected), self._threshold())
        return self._result(
            self._status(matched),
            f"Table {self.table.table.fqn} column count {count}, expected {expected}",
            [("columnCount", count)],
        )


class TableColumnNameToExistValidator(Validator):
    """A named column must exist on the table (official
    ``tableColumnNameToExist``).

    The official validator reads the column names from the table itself;
    here they come from the pulled table entity, the same source the
    column-count validators read.
    """

    definition_name = "tableColumnNameToExist"

    def run(self) -> TestCaseResultRecord:
        expected = self._param("columnName", required=True)
        assert expected is not None
        exists = self.table.has_column(expected)
        names = [column.name for column in self.table.columns]
        return self._result(
            self._status(exists),
            f"{expected} column expected vs {names}",
            [("columnNameExits", 1 if exists else 0)],
        )


class TableColumnToMatchSetValidator(Validator):
    """The table's columns must match an expected set (official
    ``tableColumnToMatchSet``).

    Unordered by default (multiset comparison, so a duplicated name
    matters); ``ordered=true`` compares the lists in order. The expected
    names arrive as one comma-separated string.
    """

    definition_name = "tableColumnToMatchSet"

    def run(self) -> TestCaseResultRecord:
        raw = self._param("columnNames")
        expected = [item.strip() for item in raw.split(",")] if raw else []
        ordered = self._bool_param("ordered", default=False)
        actual = [column.name for column in self.table.columns]
        matched = expected == actual if ordered else Counter(expected) == Counter(actual)
        return self._result(
            self._status(matched),
            f"Found {actual} column vs. the expected column names {expected}.",
            [("columnNames", 1 if matched else 0)],
        )


class TableCustomSQLQueryValidator(Validator):
    """A custom SQL query's result must satisfy an operator/threshold
    (official ``tableCustomSQLQuery``).

    ``strategy`` ROWS (default) counts the rows the query returns; COUNT
    reads the query's single integer result. The comparison is
    ``result <operator> threshold`` with ``operator`` defaulting to
    ``<=``; under a PERCENTAGE threshold the result is the share of the
    table's rows. The user query is screened with the official safety
    check before it runs, and a ROWS query is counted through a
    ``SELECT COUNT(*)`` wrapper so the scalar execute callback can run
    it. ``partitionExpression``, when given, scopes the table row count
    the passed/failed split and the percentage denominator are computed
    against (the official validator instead rewrites the custom query's
    own WHERE clause for that count; the table-scoped count is the same
    whenever the custom query reads the table directly).
    """

    definition_name = "tableCustomSQLQuery"

    def run(self) -> TestCaseResultRecord:
        expression = self._param("sqlExpression", required=True)
        assert expression is not None
        if not is_safe_sql_query(expression):
            raise WorkflowError(
                f"test case {self.test_case.fully_qualified_name!r} has an "
                f"unsafe sqlExpression; only read-only queries are allowed"
            )
        strategy = self._strategy()
        operator = self._param("operator") or "<="
        threshold = self._threshold_value()
        found = self._found_rows(expression, strategy)
        total: int | None = None
        if self._threshold().unit == "PERCENTAGE" or self.test_case.compute_passed_failed_row_count:
            total = self._table_row_count()
        if self._threshold().unit == "PERCENTAGE":
            percentage = self._percentage(found, total)
            matched = evaluate_operator(threshold, operator, percentage)
            message = (
                f"Found {found} row(s), {percentage}% of the {total} row(s) "
                f"counted. Test query is expected to return {operator} "
                f"{threshold}% of the row count."
            )
        else:
            matched = evaluate_operator(threshold, operator, float(found))
            message = (
                f"Found {found} row(s). Test query is expected to return "
                f"{operator} {int(threshold)} row(s)."
            )
        record = self._result(
            self._status(matched),
            message,
            [("resultRowCount", found)],
        )
        if self.test_case.compute_passed_failed_row_count and total is not None:
            threshold_rows = (
                round(threshold * total / 100)
                if self._threshold().unit == "PERCENTAGE"
                else int(threshold)
            )
            passed, failed = self._passed_failed_rows(
                test_passed=matched,
                operator=operator,
                threshold_rows=threshold_rows,
                found_rows=found,
                row_count=total,
            )
            record.passed_rows = passed
            record.failed_rows = failed
        return record

    def _strategy(self) -> str:
        value = (self._param("strategy") or "").strip().upper()
        if value in {"", "ROWS", "COUNT"}:
            return value or "ROWS"
        raise WorkflowError(
            f"test case {self.test_case.fully_qualified_name!r} has an "
            f"unsupported strategy {value!r}: expected ROWS or COUNT"
        )

    def _threshold_value(self) -> float:
        threshold = self._threshold()
        if threshold.unit == "PERCENTAGE":
            return threshold.value
        value = threshold.value
        if not float(value).is_integer():
            raise WorkflowError(
                f"test case {self.test_case.fully_qualified_name!r} has a "
                f"non-integer ABSOLUTE threshold {value!r}"
            )
        return float(value)

    def _found_rows(self, expression: str, strategy: str) -> int:
        if strategy == "COUNT":
            result = self._execute(expression)
            if isinstance(result, bool):
                raise WorkflowError(
                    f"test case {self.test_case.fully_qualified_name!r} used "
                    "COUNT strategy but the query did not return an integer"
                )
            if isinstance(result, float) and result.is_integer():
                return int(result)
            if isinstance(result, int):
                return result
            raise WorkflowError(
                f"test case {self.test_case.fully_qualified_name!r} used "
                "COUNT strategy but the query did not return an integer"
            )
        return self._count(_count_rows_sql(expression))

    def _table_row_count(self) -> int:
        table = self._table_sql()
        partition = self._param("partitionExpression")
        where = f" WHERE {partition}" if partition else ""
        return self._count(f"SELECT COUNT(*) FROM {table}{where}")

    @staticmethod
    def _percentage(found: int, total: int | None) -> float:
        if found == 0:
            return 0.0
        if not total:
            raise WorkflowError(
                f"Found {found} row(s), but no row count to compute a "
                "percentage against. Test query is expected to return a "
                "share of the row count."
            )
        return found * 100 / total

    @staticmethod
    def _passed_failed_rows(
        *,
        test_passed: bool,
        operator: str,
        threshold_rows: int,
        found_rows: int,
        row_count: int,
    ) -> tuple[int, int]:
        """Passed/failed split (official ``_calculate_passed_failed_rows``)."""
        if test_passed:
            if operator in (">", ">="):
                passed, failed = found_rows, row_count - found_rows
            elif operator in ("<", "<="):
                passed, failed = row_count - found_rows, found_rows
            elif operator == "==":
                passed, failed = found_rows, row_count - found_rows
            else:
                passed, failed = found_rows, 0
        elif operator in (">", ">="):
            passed, failed = found_rows, row_count - found_rows
        elif operator in ("<", "<="):
            passed, failed = row_count - found_rows, found_rows
        elif operator == "==":
            if row_count:
                if found_rows > threshold_rows:
                    failed = found_rows - threshold_rows
                    passed = row_count - failed
                else:
                    failed = row_count - found_rows
                    passed = found_rows
            else:
                failed = abs(found_rows - threshold_rows)
                passed = 0
        else:
            passed, failed = 0, row_count if row_count else found_rows
        return max(0, passed), max(0, failed)


class TableRowInsertedCountToBeBetweenValidator(Validator):
    """Rows inserted in a recent window must lie between bounds (official
    ``tableRowInsertedCountToBeBetween``).

    Counts rows whose timestamp column (``columnName``) is at or after
    now minus ``rangeInterval`` ``rangeType`` (HOUR/DAY/MONTH/YEAR), then
    compares against the ``min``/``max`` bounds widened by the failure
    threshold, like the other between validators. A DATE column counts
    against a date cutoff: the official ``dispatch_to_date_or_datetime``
    dispatches DATE to ``DateAddFn``, which casts the cutoff back to a
    date — a timestamp cutoff would drop the cutoff day's rows.
    """

    definition_name = "tableRowInsertedCountToBeBetween"

    def run(self) -> TestCaseResultRecord:
        column_name = self._param("columnName", required=True)
        assert column_name is not None
        column_info = self.table.column(column_name)
        if column_info is None:
            raise WorkflowError(
                f"column {column_name!r} of test case "
                f"{self.test_case.fully_qualified_name!r} is not in table "
                f"{self.table.table.fqn!r}"
            )
        range_type = self._param("rangeType", required=True)
        assert range_type is not None
        range_interval = self._int_param("rangeInterval", required=True)
        assert range_interval is not None
        table = self._table_sql()
        column = dq_sql.quote_ident(self.dialect, column_name)
        if (column_info.data_type or "").strip().upper() == "DATE":
            cutoff = dq_sql.date_cutoff_sql(self.dialect, range_interval, range_type)
        else:
            cutoff = dq_sql.timestamp_cutoff_sql(
                self.dialect, range_interval, range_type
            )
        inserted = self._count(f"SELECT COUNT(*) FROM {table} WHERE {column} >= {cutoff}")
        min_bound, max_bound = widen_bounds(
            self._float_param("min"),
            self._float_param("max"),
            self._threshold(),
        )
        matched = True
        if min_bound is not None:
            matched = matched and inserted >= min_bound
        if max_bound is not None:
            matched = matched and inserted <= max_bound
        return self._result(
            self._status(matched),
            f"Inserted row count {inserted} against bounds [{min_bound}, {max_bound}]",
            [("rowCount", inserted)],
        )


# -- rule-library validators --------------------------------------------------
# Rule-library test definitions are user-authored: the SQL template lives
# on the definition (``sqlExpression``), and the builder addresses these
# validators by the definition's ``validatorClass``, not by a seeded
# definition name. The template renders ``{{ column_name }}``,
# ``{{ table_name }}`` and any other test-case parameter, then the
# rendered SQL is screened and counted like a custom-SQL query. The
# verdict follows the official rule-library threshold mixin: the rule's
# rows are the violations, and a failure threshold is only read when the
# definition declares ``thresholdUnit`` — otherwise the verdict is
# ``violations == 0``.


class _RuleLibraryValidator(Validator):
    """Shared template compile + threshold verdict for rule-library rules."""

    reserved_params: ClassVar[frozenset[str]]

    def _sql_template(self) -> str:
        # The template lives on the definition only (official
        # ``compile_sql_expression`` reads ``test_definition.sqlExpression``
        # and raises when it is absent); a test-case parameter of the same
        # name is not a template.
        template = self.test_case.definition_sql_expression
        if not template:
            raise WorkflowError(
                f"test case {self.test_case.fully_qualified_name!r} has no "
                "sqlExpression on its test definition or parameters"
            )
        return template

    def _user_params(self) -> dict[str, str]:
        params: dict[str, str] = {}
        for parameter in self.test_case.parameter_values:
            name = parameter.name
            if not name or not parameter.value:
                continue
            if name in self.reserved_params or name == "sqlExpression":
                continue
            if name.endswith("RuntimeParameters"):
                continue
            params[name] = parameter.value
        return params

    def _table_name(self) -> str:
        table = self.table.table
        if self.dialect in _NO_DATABASE_CONCEPT_DIALECTS:
            return f"{table.schema}.{table.table}"
        return f"{table.database}.{table.schema}.{table.table}"

    def _violation_count(self, rendered: str) -> int:
        if not is_safe_sql_query(rendered):
            raise WorkflowError(
                f"test case {self.test_case.fully_qualified_name!r} has an "
                "unsafe sqlExpression; only read-only queries are allowed"
            )
        return self._count(_count_rows_sql(rendered))

    def _rule_result(self, subject: str, violations: int) -> TestCaseResultRecord:
        threshold = self._threshold()
        opted_in = self.test_case.definition_declares_threshold_unit
        row_count: int | None = None
        if self.test_case.compute_passed_failed_row_count or (
            opted_in and threshold.unit == "PERCENTAGE"
        ):
            row_count = self._count(f"SELECT COUNT(*) FROM {self._table_sql()}")
        if opted_in:
            matched = row_within(violations, row_count, threshold)
            if violations and not row_count and threshold.unit == "PERCENTAGE":
                # Rows from an empty table are not a share of anything, so
                # no percentage can tolerate them (official mixin).
                matched = False
        else:
            matched = violations == 0
        if opted_in and threshold.value:
            expectation = (
                f"expected at most {threshold.value}"
                f"{'%' if threshold.unit == 'PERCENTAGE' else ''} violations"
            )
        else:
            expectation = "expected 0 violations"
        record = self._result(
            self._status(matched),
            f"{subject}: found {violations} rows matching the condition, {expectation}.",
            [("Row Count", violations)],
        )
        # The rule's SQL may join or fan out past the table's own rows;
        # a negative passed count would be meaningless, so the split is
        # left unreported instead (official mixin).
        reportable = row_count is not None and violations <= row_count
        if self.test_case.compute_passed_failed_row_count and reportable:
            assert row_count is not None
            record.passed_rows = row_count - violations
            record.failed_rows = violations
        return record


class ColumnRuleLibrarySqlExpressionValidator(_RuleLibraryValidator):
    definition_name = "ColumnRuleLibrarySqlExpressionValidator"
    reserved_params = frozenset({"column_name", "table_name"})

    def run(self) -> TestCaseResultRecord:
        column_name = self._column()
        table_name = self._table_name()
        params = {"column_name": column_name, "table_name": table_name}
        params.update(self._user_params())
        rendered = render_sql_template(self._sql_template(), params)
        violations = self._violation_count(rendered)
        return self._rule_result(
            f"Column '{column_name}' in table '{table_name}'", violations
        )


class TableRuleLibrarySqlExpressionValidator(_RuleLibraryValidator):
    definition_name = "TableRuleLibrarySqlExpressionValidator"
    reserved_params = frozenset({"table_name"})

    def run(self) -> TestCaseResultRecord:
        table_name = self._table_name()
        params = {"table_name": table_name}
        params.update(self._user_params())
        rendered = render_sql_template(self._sql_template(), params)
        violations = self._violation_count(rendered)
        return self._rule_result(f"Table '{table_name}'", violations)


VALIDATORS: dict[str, type[Validator]] = {
    cls.definition_name: cls
    for cls in (
        ColumnValuesToBeNotNullValidator,
        ColumnValuesToBeUniqueValidator,
        ColumnValuesToBeBetweenValidator,
        ColumnValueMeanToBeBetweenValidator,
        ColumnValueMinToBeBetweenValidator,
        ColumnValueMaxToBeBetweenValidator,
        ColumnValueStdDevToBeBetweenValidator,
        ColumnValueMedianToBeBetweenValidator,
        ColumnValuesSumToBeBetweenValidator,
        ColumnValuesToBeInSetValidator,
        ColumnValuesToBeNotInSetValidator,
        ColumnValuesToMatchRegexValidator,
        ColumnValuesToNotMatchRegexValidator,
        ColumnValueLengthsToBeBetweenValidator,
        ColumnValuesMissingCountValidator,
        TableRowCountToBeBetweenValidator,
        TableRowCountToEqualValidator,
        TableColumnCountToBeBetweenValidator,
        TableColumnCountToEqualValidator,
        ColumnValuesToBeAtExpectedLocationValidator,
        TableColumnNameToExistValidator,
        TableColumnToMatchSetValidator,
        TableCustomSQLQueryValidator,
        TableRowInsertedCountToBeBetweenValidator,
    )
}

# Rule-library validators are addressed by the test definition's
# ``validatorClass``, not by a seeded definition name, so they are routed
# in the builder and deliberately absent from ``VALIDATORS``.
RULE_LIBRARY_VALIDATORS: dict[str, type[Validator]] = {
    cls.definition_name: cls
    for cls in (
        ColumnRuleLibrarySqlExpressionValidator,
        TableRuleLibrarySqlExpressionValidator,
    )
}
