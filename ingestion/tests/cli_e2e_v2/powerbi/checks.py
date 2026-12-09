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
"""PowerBI checks the shared dashboard catalog does not make: dashboard kinds, data-model columns and
column lineage. Each compares complete sets, so a missing and an extra item both fail."""

from __future__ import annotations

from typing import TYPE_CHECKING, Any

from metadata.generated.schema.entity.data.dashboardDataModel import DashboardDataModel
from metadata.ingestion.ometa.utils import model_str
from metadata.utils.fqn import quote_name

from ..features.dashboard.catalog import DashboardSnapshot, dashboard_catalog_matches
from ..runtime.expect import Query

if TYPE_CHECKING:
    from collections.abc import Callable, Iterable

    from metadata.generated.schema.entity.data.dashboard import DashboardType
    from metadata.generated.schema.entity.data.table import Column
    from metadata.ingestion.ometa.ometa_api import OpenMetadata

    from ..features.dashboard.catalog import ExpectedDashboardCatalog
    from .expected import ExpectedColumn, ExpectedPowerBIModel


def catalog_and_types_match(
    expected: ExpectedDashboardCatalog, types: dict[str, DashboardType]
) -> Callable[[DashboardSnapshot], None]:
    """The complete catalog, and whether each dashboard is a PowerBI report or dashboard."""
    catalog = dashboard_catalog_matches(expected)

    def check(snapshot: DashboardSnapshot) -> None:
        catalog(snapshot)
        actual = {model_str(item.name): item.dashboardType for item in snapshot.dashboards}
        assert actual == types, f"dashboardType: expected {types}, actual {actual}"

    return check


def datamodels_query(om: OpenMetadata, service_name: str) -> Query[tuple[DashboardDataModel, ...]]:
    def read() -> tuple[DashboardDataModel, ...]:
        return tuple(
            om.list_all_entities(entity=DashboardDataModel, params={"service": quote_name(service_name)}, limit=100)
        )

    return Query(f"data models of {service_name}", read)


def _columns(columns: Iterable[Column] | None) -> tuple:
    return tuple(
        (
            model_str(column.name),
            column.dataType.value,
            column.dataTypeDisplay,
            _columns(column.children),
        )
        for column in columns or ()
    )


def _expected_columns(columns: Iterable[ExpectedColumn]) -> tuple:
    return tuple(
        (column.name, column.data_type, column.data_type_display, _expected_columns(column.children))
        for column in columns
    )


def datamodels_match(expected: Iterable[ExpectedPowerBIModel]) -> Callable[[tuple[DashboardDataModel, ...]], None]:
    """Exactly these data models, each with its type, description, project, URL and ordered columns."""
    wanted = {model.name: model for model in expected}

    def check(models: tuple[DashboardDataModel, ...]) -> None:
        actual = {model_str(model.name): model for model in models}
        assert set(actual) == set(wanted), f"data models: expected {sorted(wanted)}, actual {sorted(actual)}"
        diffs = []
        for name, declared in wanted.items():
            model = actual[name]
            observed = {
                "displayName": model.displayName,
                "description": None if model.description is None else model_str(model.description),
                "dataModelType": model.dataModelType,
                "project": model.project,
                "sourceUrl": None if model.sourceUrl is None else model_str(model.sourceUrl),
                "columns": _columns(model.columns),
            }
            authored = {
                "displayName": declared.display_name,
                "description": declared.description,
                "dataModelType": declared.model_type,
                "project": declared.project,
                "sourceUrl": declared.source_url,
                "columns": _expected_columns(declared.columns),
            }
            diffs += [
                f"dataModel[{name}].{field}: expected {authored[field]!r}, actual {observed[field]!r}"
                for field in authored
                if authored[field] != observed[field]
            ]
        assert not diffs, "\n".join(diffs)

    return check


def column_lineage_is(upstream_fqn: str, pairs: Iterable[tuple[str, str]]) -> Callable[[dict[str, Any] | None], None]:
    """The single edge from `upstream_fqn` into the central entity maps exactly these column FQNs."""
    wanted = frozenset(pairs)

    def check(graph: dict[str, Any] | None) -> None:
        assert graph is not None, "lineage missing: entity not found"
        central = graph["entity"]["id"]
        ids = {node["id"]: node["fullyQualifiedName"] for node in graph.get("nodes") or []}
        edges = [
            edge
            for edge in graph.get("upstreamEdges") or []
            if edge["toEntity"] == central and ids.get(edge["fromEntity"]) == upstream_fqn
        ]
        assert len(edges) == 1, f"{len(edges)} edges from {upstream_fqn}"
        actual = {
            (source, mapping["toColumn"])
            for mapping in (edges[0].get("lineageDetails") or {}).get("columnsLineage") or []
            for source in mapping["fromColumns"]
        }
        assert actual == wanted, (
            f"column lineage: missing {sorted(wanted - actual)}, unexpected {sorted(actual - wanted)}"
        )

    return check
