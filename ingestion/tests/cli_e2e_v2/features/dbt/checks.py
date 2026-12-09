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
"""Exact persisted-state checks for what a dbt workflow attaches to ingested tables.

Every check compares the complete observed value with an independently authored
expectation: a missing or an extra data-model column, tag, owner, test case or
upstream edge is a mismatch.
"""

from __future__ import annotations

from dataclasses import dataclass, field
from typing import TYPE_CHECKING, Any

from metadata.generated.schema.tests.testCase import TestCase
from metadata.generated.schema.type.entityLineage import Source as LineageSource
from metadata.ingestion.ometa.utils import model_str

from ...runtime.expect import Query

if TYPE_CHECKING:
    from collections.abc import Mapping

    from metadata.generated.schema.entity.data.table import DataType, Table
    from metadata.generated.schema.tests.basic import TestCaseStatus

# testDefinition and testSuite are required by the generated TestCase model.
_TEST_CASE_FIELDS = ["testDefinition", "testSuite", "testCaseResult"]


@dataclass(frozen=True)
class ExpectedModelColumn:
    """A column the dbt project declares; undeclared columns never reach the data model."""

    name: str
    data_type: DataType
    ordinal_position: int
    description: str | None = None
    tags: frozenset[str] = frozenset()


@dataclass(frozen=True)
class ExpectedDataModel:
    resource_type: str
    project: str
    path: str
    description: str | None
    raw_sql: str | None
    sql: str | None
    upstream: tuple[str, ...]
    owners: frozenset[str]
    tags: frozenset[str] = frozenset()
    columns: tuple[ExpectedModelColumn, ...] = ()


def _text(value) -> str | None:
    return None if value is None else model_str(value)


def _owner_names(owners) -> set[str]:
    return {owner.name for owner in (owners.root if owners else [])}


def _tag_fqns(tags) -> set[str]:
    return {model_str(tag.tagFQN) for tag in tags or []}


def data_model_matches(expected: ExpectedDataModel):
    def check(table: Table | None) -> None:
        assert table is not None, "table missing"
        model = table.dataModel
        assert model is not None, "table has no data model"
        actual = {
            "modelType": model.modelType.value,
            "resourceType": model.resourceType,
            "project": model.dbtSourceProject,
            "path": model.path,
            "description": _text(model.description),
            "rawSql": _text(model.rawSql),
            "sql": _text(model.sql),
            "upstream": sorted(model.upstream or []),
            "owners": _owner_names(model.owners),
            "tags": _tag_fqns(model.tags),
        }
        wanted = {
            "modelType": "DBT",
            "resourceType": expected.resource_type,
            "project": expected.project,
            "path": expected.path,
            "description": expected.description,
            "rawSql": expected.raw_sql,
            "sql": expected.sql,
            "upstream": sorted(expected.upstream),
            "owners": set(expected.owners),
            "tags": set(expected.tags),
        }
        mismatched = {key: (actual[key], wanted[key]) for key in wanted if actual[key] != wanted[key]}
        assert not mismatched, f"data model mismatch (actual, expected): {mismatched}"
        columns = {
            model_str(column.name): (
                column.dataType,
                column.ordinalPosition,
                _text(column.description),
                _tag_fqns(column.tags),
            )
            for column in model.columns or []
        }
        wanted_columns = {
            column.name: (column.data_type, column.ordinal_position, column.description, set(column.tags))
            for column in expected.columns
        }
        assert columns == wanted_columns, f"data model columns {columns} != {wanted_columns}"

    return check


def descriptions_are(table_description: str | None, columns: Mapping[str, str | None]):
    """The table's and every column's description; columns not named must have none."""

    def check(table: Table | None) -> None:
        assert table is not None, "table missing"
        actual = {model_str(column.name): _text(column.description) for column in table.columns}
        wanted = {name: columns.get(name) for name in actual}
        assert set(columns) <= set(actual), f"unknown columns {sorted(set(columns) - set(actual))}"
        assert _text(table.description) == table_description, (
            f"table description {_text(table.description)!r} != {table_description!r}"
        )
        assert actual == wanted, f"column descriptions {actual} != {wanted}"

    return check


def tags_are(table_tags: frozenset[str], columns: Mapping[str, frozenset[str]]):
    """The table's and every column's tag FQNs; columns not named must have none."""

    def check(table: Table | None) -> None:
        assert table is not None, "table missing"
        actual = {model_str(column.name): _tag_fqns(column.tags) for column in table.columns}
        wanted = {name: set(columns.get(name, frozenset())) for name in actual}
        assert set(columns) <= set(actual), f"unknown columns {sorted(set(columns) - set(actual))}"
        assert _tag_fqns(table.tags) == set(table_tags), f"table tags {_tag_fqns(table.tags)} != {set(table_tags)}"
        assert actual == wanted, f"column tags {actual} != {wanted}"

    return check


def owners_are(names: frozenset[str]):
    def check(table: Table | None) -> None:
        assert table is not None, "table missing"
        assert _owner_names(table.owners) == set(names), f"owners {_owner_names(table.owners)} != {set(names)}"

    return check


@dataclass(frozen=True)
class ExpectedTestCase:
    """One dbt test attached to a table or column, with the status of its latest result."""

    entity_link: str
    definition: str
    status: TestCaseStatus
    result: str | None = None
    parameters: Mapping[str, str | None] = field(default_factory=dict)


def dbt_test_cases_query(om, table_fqn: str) -> Query[list[TestCase]]:
    """Every test case on the table and its columns, across all pages."""
    params = {"entityLink": f"<#E::table::{table_fqn}>", "includeAllTests": "true"}
    return Query(
        f"test cases on {table_fqn}",
        lambda: list(om.list_all_entities(entity=TestCase, fields=_TEST_CASE_FIELDS, params=params)),
    )


def dbt_test_cases_match(expected: Mapping[str, ExpectedTestCase]):
    """Test cases keyed by FQN, each with its definition, link, parameters and latest result."""

    def check(cases: list[TestCase]) -> None:
        actual: dict[str, Any] = {}
        for case in cases:
            result = case.testCaseResult
            actual[model_str(case.fullyQualifiedName)] = ExpectedTestCase(
                entity_link=model_str(case.entityLink),
                definition=model_str(case.testDefinition.fullyQualifiedName),
                status=result.testCaseStatus if result else None,  # type: ignore[arg-type]
                result=result.result if result else None,
                parameters={model_str(item.name): item.value for item in case.parameterValues or []},
            )
        assert actual == dict(expected), f"test cases {actual} != {dict(expected)}"

    return check


def upstream_tables_are(table_fqn: str, upstream: frozenset[str], source: LineageSource = LineageSource.DbtLineage):
    """Exactly these tables feed `table_fqn`, every edge recorded by `source`."""

    def check(graph: dict[str, Any] | None) -> None:
        assert graph is not None, "lineage missing"
        central = graph["entity"]
        assert central["fullyQualifiedName"] == table_fqn, f"lineage centred on {central['fullyQualifiedName']}"
        nodes = {node["id"]: node["fullyQualifiedName"] for node in graph.get("nodes") or []}
        edges = {
            nodes[edge["fromEntity"]]: (edge.get("lineageDetails") or {}).get("source")
            for edge in graph.get("upstreamEdges") or []
            if edge["toEntity"] == central["id"]
        }
        assert set(edges) == set(upstream), f"upstream {sorted(edges)} != {sorted(upstream)}"
        wrong = {name: recorded for name, recorded in edges.items() if recorded != source.value}
        assert not wrong, f"upstream edges not recorded by {source.value}: {wrong}"

    return check
