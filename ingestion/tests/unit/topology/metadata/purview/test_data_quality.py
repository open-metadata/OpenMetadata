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

import json
import re

import pytest

from metadata.ingestion.source.metadata.purview.data_quality import (
    UntranslatableRuleError,
    identifier_quoter,
    like_to_regex,
    plan_test,
    split_enumeration,
    translate_adf_expression,
)
from metadata.ingestion.source.metadata.purview.models import QualityRule


def rule(rule_type: str, dimension: str | None = None, **properties) -> QualityRule:
    return QualityRule.model_validate(
        {"id": "r", "type": rule_type, "dimension": dimension, "typeProperties": properties}
    )


@pytest.mark.parametrize(
    ("purview_rule", "definition", "column", "parameters"),
    [
        (rule("UniqueCheck", column={"value": "id"}), "columnValuesToBeUnique", "id", {}),
        (rule("NotNull", column={"value": "email"}), "columnValuesToBeNotNull", "email", {}),
        (
            rule("Regex", column={"value": "zip"}, pattern=r"^\d{5}$"),
            "columnValuesToMatchRegex",
            "zip",
            {"regex": r"^\d{5}$"},
        ),
        (
            rule("StringFormatEnum", column={"value": "tier"}, pattern=r"gold,silver\,plus,bronze"),
            "columnValuesToBeInSet",
            "tier",
            {"allowedValues": json.dumps(["gold", "silver,plus", "bronze"])},
        ),
        (
            rule("Like", column={"value": "sku"}, pattern="AB_%"),
            "columnValuesToMatchRegex",
            "sku",
            {"regex": "^AB..*$"},
        ),
    ],
)
def test_column_rules_map_to_builtin_tests(purview_rule, definition, column, parameters):
    plan = plan_test(purview_rule, ("sales", "orders"))

    assert (plan.definition, plan.column, plan.parameters) == (definition, column, parameters)


def test_duplicate_rows_become_a_grouping_query():
    plan = plan_test(rule("DuplicateRows", columns=[{"value": "a"}, {"value": "b"}]), ("sales", "orders"))

    assert plan.definition == "tableCustomSQLQuery"
    assert plan.parameters == {
        "sqlExpression": "SELECT a, b FROM sales.orders GROUP BY a, b HAVING COUNT(*) > 1",
        "strategy": "ROWS",
        "threshold": "0",
    }


def test_simple_custom_expression_becomes_failing_rows_query():
    plan = plan_test(
        rule(
            "CustomTruth",
            "Conformity",
            condition="{REVENUE} > 50000 && {REGION} != 'X'",
            filterCriteria="{REGION} == 'India'",
            emptyCriteria="{REVENUE_TARGET} < 100000",
        ),
        ("sales", "orders"),
    )

    assert plan.parameters["sqlExpression"] == (
        "SELECT * FROM sales.orders WHERE (REGION = 'India') AND "
        "((REVENUE_TARGET < 100000) OR NOT (REVENUE > 50000 AND REGION <> 'X'))"
    )
    assert (plan.dimension, plan.purview_dimension) == ("Validity", "Conformity")


@pytest.mark.parametrize(
    "purview_rule",
    [
        rule("CustomTruth", condition="avg(toLong({bankBalance})) > 50000"),
        rule("Freshness"),
        rule("TableLookup", column={"value": "id"}),
        rule("DataTypeMatch", column={"value": "id"}),
        rule("SomethingNew", column={"value": "id"}),
        rule("UniqueCheck", columns=[{"value": "a"}, {"value": "b"}]),
    ],
)
def test_rules_without_a_safe_translation_need_manual_review(purview_rule):
    with pytest.raises(UntranslatableRuleError):
        plan_test(purview_rule, ("sales", "orders"))


def test_spark_sql_rules_pass_through_with_a_dialect_note():
    plan = plan_test(rule("CustomSql", condition="amount BETWEEN 0 AND 10"), ("sales", "orders"))

    assert plan.parameters["sqlExpression"] == "SELECT * FROM sales.orders WHERE NOT (amount BETWEEN 0 AND 10)"
    assert "dialect" in plan.notes[0]


def test_enumeration_and_like_helpers():
    assert split_enumeration(r"a\\b, c\,d ,") == ["a\\b", "c,d"]
    assert re.fullmatch(like_to_regex("ice%"), "icecream")
    assert not re.fullmatch(like_to_regex("a.b"), "axb")
    assert translate_adf_expression("{a} == 1 || {b} == 2") == "a = 1 OR b = 2"


@pytest.mark.parametrize(
    ("expression", "expected"),
    [
        ("{status} == null", "status IS NULL"),
        ("{status} != NULL && {amount} > 0", "status IS NOT NULL AND amount > 0"),
        ('{region} == "India"', "region = 'India'"),
        ("{note} == 'a && b || c == d'", "note = 'a && b || c == d'"),
        ('{name} == "O\'Brien"', "name = 'O''Brien'"),
        ("!({active} == true)", "NOT (active = true)"),
        ("{a} >= 1 && {b} <= 2", "a >= 1 AND b <= 2"),
        ("{a}+{b} == {c} * 2", "a + b = c * 2"),
        ("{city} == '{not a column}'", "city = '{not a column}'"),
        ("{x} == '' || {x} == 'f(y)'", "x = '' OR x = 'f(y)'"),
        ("{x} == 'two  spaces ( kept )'", "x = 'two  spaces ( kept )'"),
        ("( {a}   ==   1 )", "(a = 1)"),
    ],
)
def test_adf_expressions_keep_their_meaning_in_sql(expression, expected):
    assert translate_adf_expression(expression) == expected


@pytest.mark.parametrize(
    "expression",
    [
        "null == {status}",
        "isNull({status})",
        "{a} == 'it\\'s'",
        "{amount} > 0 ? 1 : 0",
        "{a} == 'unterminated",
        "{a} == $param",
    ],
)
def test_adf_expressions_without_a_safe_rewrite_are_refused(expression):
    with pytest.raises(UntranslatableRuleError):
        translate_adf_expression(expression)


@pytest.mark.parametrize(
    ("service_type", "name", "expected"),
    [
        (None, "amount", "amount"),
        ("Snowflake", "AMOUNT", "AMOUNT"),
        ("Postgres", "order", '"order"'),
        ("Postgres", "net amount", '"net amount"'),
        ("Postgres", 'say "hi"', '"say ""hi"""'),
        ("Mssql", "net amount", "[net amount]"),
        ("AzureSQL", "a]b", "[a]]b]"),
        ("Databricks", "net-amount", "`net-amount`"),
        ("Mysql", "a`b", "`a``b`"),
        ("Synapse", "user", "[user]"),
        ("Postgres", "1st", '"1st"'),
    ],
)
def test_identifiers_are_quoted_for_their_dialect_only_when_needed(service_type, name, expected):
    assert identifier_quoter(service_type)(name) == expected


def test_generated_queries_quote_awkward_names_for_the_source():
    duplicate = plan_test(
        rule("DuplicateRows", columns=[{"value": "order id"}, {"value": "region"}]),
        ("sales data", "orders"),
        "Mssql",
    )
    custom = plan_test(
        rule("CustomTruth", condition="{net amount} > 0 && {order} != null"),
        ("sales", "order"),
        "Databricks",
    )

    assert duplicate.parameters["sqlExpression"] == (
        "SELECT [order id], region FROM [sales data].orders GROUP BY [order id], region HAVING COUNT(*) > 1"
    )
    assert custom.parameters["sqlExpression"] == (
        "SELECT * FROM sales.`order` WHERE NOT (`net amount` > 0 AND `order` IS NOT NULL)"
    )


def test_spark_sql_is_never_rewritten():
    plan = plan_test(rule("CustomSql", condition='name == "x" && flag'), ("s", "t"), "Mssql")

    assert plan.parameters["sqlExpression"] == 'SELECT * FROM s.t WHERE NOT (name == "x" && flag)'


@pytest.mark.parametrize(
    "purview_rule",
    [
        rule("CustomTruth", condition="   "),
        rule("CustomTruth"),
        rule("DuplicateRows"),
        rule("NotNull"),
        rule("Regex", column={"value": "zip"}),
        rule("Regex", columns=[{"value": "a"}, {"value": "b"}], pattern="x"),
    ],
)
def test_rules_missing_what_they_need_are_refused_with_a_reason(purview_rule):
    with pytest.raises(UntranslatableRuleError, match=r"\w"):
        plan_test(purview_rule, ("s", "t"))


@pytest.mark.parametrize(
    ("rule_type", "definition"),
    [
        ("UniqueCheck", "columnValuesToBeUnique"),
        ("unique-values", "columnValuesToBeUnique"),
        ("Empty/Blank fields", "columnValuesToBeNotNull"),
        ("EMPTY_OR_BLANK", "columnValuesToBeNotNull"),
        ("notNull", "columnValuesToBeNotNull"),
    ],
)
def test_rule_type_spelling_and_case_do_not_matter(rule_type, definition):
    assert plan_test(rule(rule_type, column={"value": "c"}), ("s", "t")).definition == definition


@pytest.mark.parametrize(
    ("dimension", "expected"),
    [("COMPLETENESS", "Completeness"), ("Timeliness", "Accuracy"), ("Made up", None), (None, None)],
)
def test_dimensions_map_case_insensitively_and_unknown_ones_are_left_unset(dimension, expected):
    plan = plan_test(rule("NotNull", dimension, column={"value": "c"}), ("s", "t"))

    assert (plan.dimension, plan.purview_dimension) == (expected, dimension)


@pytest.mark.parametrize(
    ("pattern", "matches", "rejects"),
    [
        ("a.b%", ["a.b", "a.bcd"], ["axb"]),
        ("50\\%", ["50\\x"], ["50"]),
        ("(x)_+", ["(x)1+"], ["(x)+"]),
        ("%", ["", "anything"], []),
    ],
)
def test_like_patterns_escape_regex_characters(pattern, matches, rejects):
    regex = like_to_regex(pattern)

    assert all(re.fullmatch(regex, value) for value in matches)
    assert not any(re.fullmatch(regex, value) for value in rejects)


@pytest.mark.parametrize(
    ("pattern", "expected"),
    [
        ("", []),
        (",,", []),
        ("a,  b  ,c", ["a", "b", "c"]),
        ("trailing\\", ["trailing"]),
        ("ünïcode,日本", ["ünïcode", "日本"]),
        ("a\\,b\\\\,c", ["a,b\\", "c"]),
    ],
)
def test_enumeration_splitting_edge_cases(pattern, expected):
    assert split_enumeration(pattern) == expected
