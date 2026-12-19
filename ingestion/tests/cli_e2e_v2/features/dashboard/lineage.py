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
"""Exact direct lineage of a dashboard-family entity, and the search reads lineage resolves through.

Dashboard connectors find a chart's upstream tables through the search index, not by FQN lookup, so
a table that is persisted but not yet indexed silently gets no edge. `table_search_query` makes the
same call the connectors make, so a test can wait for its database service to be searchable before
it ingests the dashboards.
"""

from __future__ import annotations

from typing import TYPE_CHECKING, Any

from metadata.generated.schema.api.lineage.addLineage import AddLineageRequest
from metadata.generated.schema.entity.data.table import Table
from metadata.ingestion.ometa.client import APIError
from metadata.ingestion.ometa.utils import get_entity_type, model_str, quote

from ...runtime.expect import Query

if TYPE_CHECKING:
    from collections.abc import Iterable

    from metadata.ingestion.ometa.ometa_api import OpenMetadata

Neighbor = tuple[str, str]
"""An adjacent lineage node as (entity type, fully qualified name), e.g. ("table", "svc.db.s.t")."""


def lineage_query(om: OpenMetadata, entity: type, fqn: str) -> Query[dict[str, Any] | None]:
    """Depth-1 lineage in both directions; `None` when the entity does not exist."""
    endpoint = (
        f"{om.get_suffix(AddLineageRequest)}/{get_entity_type(entity)}"
        f"/name/{quote(model_str(fqn))}?upstreamDepth=1&downstreamDepth=1"
    )

    def read():
        try:
            return om.client.get(endpoint)
        except APIError as error:
            if error.code == 404:
                return None
            raise

    return Query(f"lineage for {get_entity_type(entity)} {fqn}", read)


def _validated(neighbors: Iterable[Neighbor], direction: str) -> frozenset[Neighbor]:
    items = list(neighbors)
    if any(len(item) != 2 or not all(isinstance(part, str) and part for part in item) for item in items):
        raise ValueError(f"{direction} neighbors must be (entity type, fqn) pairs")
    if len(set(items)) != len(items):
        raise ValueError(f"duplicate {direction} neighbors")
    return frozenset(items)


def lineage_neighbors(graph: dict[str, Any] | None) -> tuple[set[Neighbor], set[Neighbor]]:
    """The central entity's direct upstream and downstream nodes."""
    assert graph is not None, "lineage missing: entity not found"
    central = graph["entity"]
    nodes = {node["id"]: (node["type"], node["fullyQualifiedName"]) for node in [central, *(graph.get("nodes") or [])]}
    upstream = {
        nodes[edge["fromEntity"]] for edge in graph.get("upstreamEdges") or [] if edge["toEntity"] == central["id"]
    }
    downstream = {
        nodes[edge["toEntity"]] for edge in graph.get("downstreamEdges") or [] if edge["fromEntity"] == central["id"]
    }
    return upstream, downstream


def lineage_neighbors_are(*, upstream: Iterable[Neighbor] = (), downstream: Iterable[Neighbor] = ()):
    """Exactly these direct neighbors: a missing edge and an extra edge both fail."""
    wanted_up = _validated(upstream, "upstream")
    wanted_down = _validated(downstream, "downstream")

    def check(graph) -> None:
        actual_up, actual_down = lineage_neighbors(graph)
        problems = []
        for direction, wanted, actual in (("upstream", wanted_up, actual_up), ("downstream", wanted_down, actual_down)):
            if actual != wanted:
                problems.append(f"{direction}: missing {sorted(wanted - actual)}, unexpected {sorted(actual - wanted)}")
        assert not problems, "; ".join(problems)

    return check


def table_search_query(om: OpenMetadata, fqn: str) -> Query[tuple[str, ...]]:
    """Table FQNs the search index returns for `fqn`, through the call dashboard lineage uses."""
    if not fqn:
        raise ValueError("fqn must not be empty")

    def read() -> tuple[str, ...]:
        found = om.search_in_any_service(entity_type=Table, fqn_search_string=fqn, fetch_multiple_entities=True)
        tables = [found] if isinstance(found, Table) else found or []
        return tuple(sorted(model_str(table.fullyQualifiedName) for table in tables))

    return Query(f"table search {fqn}", read)


def finds_exactly(*fqns: str):
    if not fqns or any(not fqn for fqn in fqns):
        raise ValueError("expected FQNs must be nonempty")
    wanted = tuple(sorted(fqns))

    def check(found: tuple[str, ...]) -> None:
        assert found == wanted, f"search found {list(found)}, expected {list(wanted)}"

    return check
