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
"""What Tableau's Metadata API reports for a published workbook, compared with `baseline.py`.

The connector reads sheets, data sources, fields, upstream tables and custom SQL from the Metadata
API, which indexes new content asynchronously. A freshly published copy is only usable once this
read matches the declaration exactly, and the IDs it returns are the names OM gives the data models.
"""

from __future__ import annotations

from dataclasses import dataclass
from typing import Any

from . import baseline

WORKBOOK_QUERY = """
query workbook($luid: String!) {
  workbooks(filter: {luid: $luid}) {
    luid name projectName tags { name }
    sheets { luid name }
    dashboards { luid name }
    embeddedDatasources {
      id name
      upstreamDatasources {
        id luid name projectName
        fields { name __typename ... on ColumnField { dataType } ... on CalculatedField { dataType } }
        upstreamTables { name schema database { name } }
      }
    }
  }
}
"""

CUSTOM_SQL_QUERY = """
query customSql {
  customSQLTables { query downstreamDatasources { id } }
}
"""


@dataclass(frozen=True)
class WorkbookCatalog:
    """The catalog IDs OM names the data models by, once the workbook's catalog matches the baseline."""

    embedded_datasource_id: str
    published_datasource_id: str
    view_luids: dict[str, str]


def workbook_catalog(
    response: dict[str, Any],
    custom_sql: dict[str, Any],
    *,
    workbook_luid: str,
    workbook_name: str,
    project_name: str,
    datasource_luid: str,
) -> WorkbookCatalog:
    """Raise `AssertionError` listing every difference from the baseline; return the catalog IDs otherwise."""
    if response.get("errors") or custom_sql.get("errors"):
        raise AssertionError(f"Metadata API errors: {response.get('errors') or custom_sql.get('errors')}")
    workbooks = (response.get("data") or {}).get("workbooks") or []
    assert len(workbooks) == 1, f"workbook {workbook_luid} not indexed yet ({len(workbooks)} results)"
    workbook = workbooks[0]
    diffs: list[str] = []

    def same(label: str, actual: Any, expected: Any) -> None:
        if actual != expected:
            diffs.append(f"{label}: expected {expected!r}, actual {actual!r}")

    same("workbook.luid", workbook["luid"], workbook_luid)
    same("workbook.name", workbook["name"], workbook_name)
    same("workbook.projectName", workbook["projectName"], project_name)
    same("workbook.tags", {tag["name"] for tag in workbook["tags"]}, set(baseline.TAGS))
    views = {view["name"]: view["luid"] for view in [*workbook["sheets"], *workbook["dashboards"]]}
    same("workbook.views", set(views), {view.name for view in baseline.VIEWS})
    embedded = workbook["embeddedDatasources"]
    same("embeddedDatasources", [item["name"] for item in embedded], [baseline.DATASOURCE_NAME])
    upstream = [source for item in embedded for source in item["upstreamDatasources"]]
    same("upstreamDatasources.luid", [source["luid"] for source in upstream], [datasource_luid])
    if diffs or len(upstream) != 1:
        raise AssertionError("; ".join(diffs))
    published = upstream[0]
    same("published.name", published["name"], baseline.DATASOURCE_NAME)
    same("published.projectName", published["projectName"], project_name)
    same(
        "published.fields",
        {field["name"]: field.get("dataType") for field in published["fields"]},
        baseline.PUBLISHED_FIELDS,
    )
    same(
        "published.calculatedFields",
        {field["name"] for field in published["fields"] if field["__typename"] == "CalculatedField"},
        set(baseline.CALCULATED_FIELDS),
    )
    same(
        "published.upstreamTables",
        {(table["database"]["name"], table["schema"], table["name"]) for table in published["upstreamTables"]},
        set(baseline.UPSTREAM_TABLES),
    )
    queries = [
        table["query"]
        for table in (custom_sql.get("data") or {}).get("customSQLTables") or []
        if any(source.get("id") == published["id"] for source in table.get("downstreamDatasources") or [])
    ]
    same(
        "customSQLTables",
        [baseline.normalized_sql(query) for query in queries],
        [baseline.normalized_sql(baseline.CUSTOM_SQL)],
    )
    if diffs:
        raise AssertionError("; ".join(diffs))
    return WorkbookCatalog(
        embedded_datasource_id=embedded[0]["id"],
        published_datasource_id=published["id"],
        view_luids=views,
    )
