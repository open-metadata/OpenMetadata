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
"""Purview data quality rules as OpenMetadata test cases: the translation, then the migration step.

Purview scores a rule as the share of passing rows and has no per-rule threshold, so every plan
fails on any failing row, which is the closest reading of a rule whose ideal score is 100%.
A rule with no safe translation raises ``UntranslatableRuleError`` with the reason, and is reported instead
of being written as a guess.
"""

import json
import re
from collections.abc import Callable, Iterator, Sequence
from dataclasses import dataclass, field
from typing import TYPE_CHECKING, Any

from metadata.generated.schema.api.tests.createTestCase import CreateTestCaseRequest
from metadata.generated.schema.entity.data.table import Table
from metadata.generated.schema.tests.testCase import TestCaseParameterValue
from metadata.ingestion.api.models import Either
from metadata.ingestion.ometa.utils import model_str
from metadata.ingestion.source.metadata.purview.asset_mapper import AssetMappingError, AssetMatch, find_column
from metadata.ingestion.source.metadata.purview.governance import GovernanceWriter
from metadata.ingestion.source.metadata.purview.models import QualityRule
from metadata.ingestion.source.metadata.purview.utils import rich_text_to_markdown
from metadata.utils import fqn
from metadata.utils.entity_link import get_entity_link

if TYPE_CHECKING:
    from metadata.generated.schema.type.tagLabel import TagLabel

# Purview dimensions onto OpenMetadata's. Conformity and Timeliness have no OpenMetadata
# dimension; the original is kept as a tag on the test case.
DIMENSION_MAP = {
    "completeness": "Completeness",
    "uniqueness": "Uniqueness",
    "accuracy": "Accuracy",
    "consistency": "Consistency",
    "validity": "Validity",
    "conformity": "Validity",
    "timeliness": "Accuracy",
    "freshness": "Accuracy",
}
# An ADF expression this simple reads the same as SQL once its {column} references, string
# literals and operators are rewritten. Anything with a function call is left for a person.
SIMPLE_CODE = re.compile(r"^[\w\s.<>=!&|()+\-*/%,]*$")
FUNCTION_CALL = re.compile(r"\b\w+\s*\(")
STRING_LITERAL = re.compile(r"('[^']*'|\"[^\"]*\")")
COLUMN_REFERENCE = re.compile(r"\{([^{}]+)\}")
CODE_TOKEN = re.compile(r"(==|!=)\s*null\b|&&|\|\||==|!=|!", re.IGNORECASE)
CODE_REPLACEMENTS = {"&&": " AND ", "||": " OR ", "==": "=", "!=": "<>", "!": " NOT "}
NULL_COMPARISON = re.compile(r"(=|<>)\s*null\b|\bnull\s*(=|<>)", re.IGNORECASE)
# Identifiers that need no quoting in any dialect. Quoting one that does not need it would make it
# case-sensitive in Snowflake and Postgres, where OpenMetadata's names may differ in case from the source.
PLAIN_IDENTIFIER = re.compile(r"^[A-Za-z_][A-Za-z0-9_]*$")
RESERVED_WORDS = frozenset(
    [
        "all",
        "and",
        "as",
        "between",
        "by",
        "case",
        "check",
        "column",
        "constraint",
        "create",
        "cross",
        "default",
        "delete",
        "desc",
        "distinct",
        "drop",
        "else",
        "end",
        "exists",
        "false",
        "from",
        "full",
        "grant",
        "group",
        "having",
        "in",
        "index",
        "inner",
        "insert",
        "into",
        "is",
        "join",
        "key",
        "left",
        "like",
        "limit",
        "not",
        "null",
        "of",
        "on",
        "or",
        "order",
        "outer",
        "primary",
        "references",
        "right",
        "select",
        "set",
        "table",
        "then",
        "to",
        "true",
        "union",
        "unique",
        "update",
        "user",
        "using",
        "values",
        "view",
        "when",
        "where",
        "with",
    ]
)
BRACKET_DIALECTS = frozenset({"Mssql", "AzureSQL", "Synapse", "MicrosoftFabric", "MicrosoftAccess", "SSAS"})
BACKTICK_DIALECTS = frozenset(
    {
        "Mysql",
        "MariaDB",
        "BigQuery",
        "Databricks",
        "UnityCatalog",
        "Hive",
        "Impala",
        "Glue",
        "Datalake",
        "SingleStore",
        "Doris",
        "StarRocks",
        "Iomete",
        "Clickhouse",
    }
)
NOT_TRANSLATED = {
    "freshness": "Purview freshness reads file modification dates, which OpenMetadata tests do not see",
    "datatype": "Data type match uses the Azure Data Factory type system, which has no OpenMetadata test",
    "lookup": "Table lookup references another asset whose mapping the rule does not carry",
}


class UntranslatableRuleError(ValueError):
    """The rule has no safe translation; the message says why."""


@dataclass(frozen=True)
class TestPlan:
    definition: str
    column: str | None
    parameters: dict[str, str]
    dimension: str | None
    purview_dimension: str | None
    notes: list[str] = field(default_factory=list)


def identifier_quoter(service_type: str | None) -> Callable[[str], str]:
    """Quote an identifier for the source's SQL dialect, and only when it needs it."""
    if service_type in BRACKET_DIALECTS:
        opening, closing = "[", "]"
    elif service_type in BACKTICK_DIALECTS:
        opening, closing = "`", "`"
    else:
        opening, closing = '"', '"'

    def quote(name: str) -> str:
        if PLAIN_IDENTIFIER.fullmatch(name) and name.casefold() not in RESERVED_WORDS:
            return name
        return f"{opening}{name.replace(closing, closing * 2)}{closing}"

    return quote


def plan_test(rule: QualityRule, table: Sequence[str], service_type: str | None = None) -> TestPlan:
    """The OpenMetadata test for a Purview rule on ``table`` (its schema and table names)."""
    quote = identifier_quoter(service_type)
    table_name = ".".join(quote(part) for part in table)
    kind = re.sub(r"[^a-z]", "", rule.type.casefold())
    for marker, reason in NOT_TRANSLATED.items():
        if marker in kind:
            raise UntranslatableRuleError(reason)
    columns = rule.type_properties.column_names
    definition, column, parameters, notes = _translate(kind, rule, columns, table_name, quote)
    purview_dimension = rule.dimension
    dimension = DIMENSION_MAP.get((purview_dimension or "").casefold())
    return TestPlan(
        definition=definition,
        column=column,
        parameters=parameters,
        dimension=dimension,
        purview_dimension=purview_dimension,
        notes=notes,
    )


def _translate(
    kind: str, rule: QualityRule, columns: list[str], table_name: str, quote: Callable[[str], str]
) -> tuple[str, str | None, dict[str, str], list[str]]:
    properties = rule.type_properties
    if "duplicate" in kind:
        if not columns:
            raise UntranslatableRuleError("Duplicate rows rule names no columns")
        column_list = ", ".join(quote(column) for column in columns)
        query = f"SELECT {column_list} FROM {table_name} GROUP BY {column_list} HAVING COUNT(*) > 1"
        return "tableCustomSQLQuery", None, _custom_sql(query), []
    if "unique" in kind:
        return "columnValuesToBeUnique", _single_column(columns, rule), {}, []
    if kind in {"notnull", "empty", "blank", "emptyblank", "emptyorblank", "notempty", "emptyblankfields"}:
        notes = ["Purview also failed whitespace-only strings; this test checks for nulls only"]
        return "columnValuesToBeNotNull", _single_column(columns, rule), {}, notes
    if "custom" in kind or "sql" in kind:
        query = _custom_query(kind, properties, table_name, quote)
        return "tableCustomSQLQuery", None, _custom_sql(query), [_custom_note(kind)]
    pattern = properties.pattern
    if not pattern:
        raise UntranslatableRuleError(f"Unrecognized Purview rule type {rule.type}")
    column = _single_column(columns, rule)
    if "enum" in kind:
        return "columnValuesToBeInSet", column, {"allowedValues": json.dumps(split_enumeration(pattern))}, []
    if "like" in kind:
        return "columnValuesToMatchRegex", column, {"regex": like_to_regex(pattern)}, []
    if "regex" in kind:
        return "columnValuesToMatchRegex", column, {"regex": pattern}, []
    raise UntranslatableRuleError(f"Unrecognized Purview rule type {rule.type}")


def _single_column(columns: list[str], rule: QualityRule) -> str:
    if len(columns) != 1:
        raise UntranslatableRuleError(f"Rule {rule.type} must name exactly one column, found {len(columns)}")
    return columns[0]


def _custom_sql(query: str) -> dict[str, str]:
    return {"sqlExpression": query, "strategy": "ROWS", "threshold": "0"}


def _custom_query(kind: str, properties, table_name: str, quote: Callable[[str], str]) -> str:
    """Rows Purview would not count as passing: in the filter, and empty or failing the condition."""
    if not (properties.condition or "").strip():
        raise UntranslatableRuleError("Custom rule has no row expression")

    def translate(expression: str) -> str:
        return expression if "sql" in kind else translate_adf_expression(expression, quote)

    condition = translate(properties.condition)
    clauses = [f"(({translate(properties.empty_criteria)}) OR NOT ({condition}))"] if properties.empty_criteria else []
    clauses = clauses or [f"NOT ({condition})"]
    if properties.filter_criteria:
        clauses.insert(0, f"({translate(properties.filter_criteria)})")
    return f"SELECT * FROM {table_name} WHERE {' AND '.join(clauses)}"


def _custom_note(kind: str) -> str:
    if "sql" in kind:
        return "Translated from a Purview Spark SQL rule; check it runs in this source's SQL dialect"
    return "Translated from a Purview expression rule; check the rewritten condition"


def translate_adf_expression(expression: str, quote: Callable[[str], str] | None = None) -> str:
    """Rewrite a simple ADF data-flow condition as SQL, or raise for anything without a safe rewrite.

    String literals are kept apart so nothing inside them is rewritten, and become single-quoted SQL
    strings (double quotes name an identifier in SQL). ``{column}`` becomes the quoted column,
    comparisons with null become IS [NOT] NULL, and a lone ``!`` becomes NOT.
    """
    quote = quote or (lambda name: name)
    if "\\" in expression:
        raise UntranslatableRuleError("Custom expression uses escape sequences with no SQL translation")
    parts = STRING_LITERAL.split(expression)
    translated = [
        "'" + part[1:-1].replace("'", "''") + "'" if index % 2 else _translate_code(part, quote)
        for index, part in enumerate(parts)
    ]
    return "".join(translated).strip()


def _translate_code(code: str, quote: Callable[[str], str]) -> str:
    """One stretch of an expression between string literals."""
    columns = COLUMN_REFERENCE.findall(code)
    code = COLUMN_REFERENCE.sub(" __column__ ", code)
    if FUNCTION_CALL.search(code) or not SIMPLE_CODE.fullmatch(code):
        raise UntranslatableRuleError("Custom expression uses data-flow functions with no SQL translation")
    code = CODE_TOKEN.sub(_sql_operator, code)
    if NULL_COMPARISON.search(code):
        raise UntranslatableRuleError("Custom expression compares with null in a form with no SQL translation")
    code = re.sub(r"\s*\)", ")", re.sub(r"\(\s*", "(", re.sub(r"\s+", " ", code)))
    pieces = code.split("__column__")
    return pieces[0] + "".join(quote(column) + piece for column, piece in zip(columns, pieces[1:], strict=True))


def _sql_operator(match: re.Match) -> str:
    if match.group(1):
        return " IS NULL" if match.group(1) == "==" else " IS NOT NULL"
    return CODE_REPLACEMENTS[match.group(0)]


def split_enumeration(pattern: str) -> list[str]:
    """Split Purview's comma-separated enumeration, where a backslash escapes a comma or backslash."""
    values: list[str] = []
    current: list[str] = []
    characters = iter(pattern)
    for character in characters:
        if character == "\\":
            current.append(next(characters, ""))
        elif character == ",":
            values.append("".join(current).strip())
            current = []
        else:
            current.append(character)
    values.append("".join(current).strip())
    return [value for value in values if value]


def like_to_regex(pattern: str) -> str:
    """A SQL LIKE pattern as an anchored regular expression."""
    parts = [".*" if part == "%" else "." if part == "_" else re.escape(part) for part in re.split(r"([%_])", pattern)]
    return f"^{''.join(parts)}$"


class DataQualityMigration(GovernanceWriter):
    """Rules on data product assets become test cases on the matching tables."""

    def _migrate_quality_rules(self) -> Iterator[Either]:
        for domain_id, product_id, asset_id, match in self._product_assets:
            yield from self._guarded(
                f"Data quality rules:{asset_id}",
                lambda domain_id=domain_id, product_id=product_id, asset_id=asset_id, match=match: (
                    self._migrate_asset_quality_rules(domain_id, product_id, asset_id, match)
                ),
            )

    def _migrate_asset_quality_rules(
        self, domain_id: str, product_id: str, asset_id: str, match: AssetMatch
    ) -> Iterator[Either]:
        """One asset's rules; a failed read is reported for this asset and the next asset is still read."""
        rules = self._optional_call(
            "Data quality",
            lambda: list(self.purview_client.iter_quality_rules(domain_id, product_id, asset_id)),
            [],
        )
        for rule in rules:
            self._discovered("quality_rules")
            yield from self._guarded(
                f"Data quality rule:{rule.id}",
                lambda rule=rule, match=match: self._migrate_quality_rule(rule, match),
            )

    def _migrate_quality_rule(self, rule: QualityRule, match: AssetMatch) -> Iterator[Either]:
        try:
            plan, column = self._plan_quality_test(rule, match)
        except (UntranslatableRuleError, AssetMappingError) as exc:
            self.report["manual_review"] += 1
            self.status.warning(
                f"quality-rule:{rule.id}:{rule.name or rule.type}", f"Data quality rule needs manual migration: {exc}"
            )
            return
        tags: list[TagLabel] = []
        if plan.purview_dimension and plan.purview_dimension.casefold() not in {(plan.dimension or "").casefold()}:
            tag_name = f"DQ {plan.purview_dimension}"
            tags = yield from self._tag_labels(
                [tag_name], "Purview data quality dimension with no OpenMetadata equivalent"
            )
        notes = list(plan.notes)
        if rule.status and rule.status.casefold() != "active":
            notes.append(f"The rule was {rule.status} in Purview when it was migrated.")
        description = "\n\n".join(item for item in [rich_text_to_markdown(rule.description), *notes] if item)
        request = CreateTestCaseRequest.model_validate(
            {
                "name": f"purview_{rule.id}",
                "displayName": rule.name or rule.type,
                "description": description or None,
                "testDefinition": plan.definition,
                "entityLink": get_entity_link(
                    Table, fqn=match.fqn, column_name=model_str(column.name) if column is not None else None
                ),
                "parameterValues": [
                    TestCaseParameterValue(name=key, value=value) for key, value in plan.parameters.items()
                ]
                or None,
                "dataQualityDimension": plan.dimension,
                "tags": tags or None,
            }
        )
        yield from self._create(request)

    def _plan_quality_test(self, rule: QualityRule, match: AssetMatch) -> tuple[Any, Any]:
        if match.entity_type is not Table:
            raise UntranslatableRuleError(
                f"Rule is on a {match.entity_type.__name__}; OpenMetadata tests run on tables"
            )
        service_type = getattr(match.entity, "serviceType", None)
        plan = plan_test(rule, fqn.split(match.fqn)[-2:], getattr(service_type, "value", service_type))
        column = find_column(self._table_columns(match.fqn), plan.column) if plan.column else None
        if plan.column and column is None:
            raise UntranslatableRuleError(f"Column {plan.column} was not found on {match.fqn}")
        return plan, column
