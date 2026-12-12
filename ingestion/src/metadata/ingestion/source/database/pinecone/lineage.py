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
Lineage from the files Pinecone records were embedded from to their namespace.

Pipelines that embed documents usually store the source file's URI in each
record's metadata. Each distinct URI resolves to the most specific container a
storage connector has ingested: the file itself when files are cataloged one by
one, else its nearest folder, else the bucket.

An edge this connector drew earlier is removed once no record cites anything
under its container any more, or once everything under it resolves to a more
specific container. Removal needs proof, so the edge stays when the run did not
read every record of the namespace, when a URI under the container does not
resolve (the search may have failed), when it resolves no deeper than the
container (the search missed it), or when two containers share its path.
See ADR:2026-12-08-pinecone-removes-only-its-own-lineage-edges-and-only-on-proof.
"""

from __future__ import annotations

from collections import Counter
from dataclasses import dataclass, field
from functools import lru_cache
from typing import TYPE_CHECKING, Any
from uuid import UUID

from metadata.generated.schema.api.lineage.addLineage import AddLineageRequest
from metadata.generated.schema.type.basic import Uuid
from metadata.generated.schema.type.entityLineage import EntitiesEdge, LineageDetails
from metadata.generated.schema.type.entityLineage import Source as LineageSource
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.ingestion.ometa.utils import model_str
from metadata.ingestion.source.database.external_table_lineage_mixin import container_lookup_paths
from metadata.utils.logger import ingestion_logger

if TYPE_CHECKING:
    from collections.abc import Iterable

    from metadata.ingestion.ometa.ometa_api import OpenMetadata
    from metadata.ingestion.source.database.pinecone.models import PineconeRecord

logger = ingestion_logger()

RESOLVE_CACHE_SIZE = 1024
MAX_SOURCES_PER_NAMESPACE = 200
# Every edge this connector draws says this, which tells its edges from manual or other connectors' ones.
# The description carries no counts: the sink keeps an edge's description once written, so counts would go stale.
EDGE_MARKER = "Records in this namespace were embedded from"


@dataclass(frozen=True)
class SourceContainer:
    id: str
    fully_qualified_name: str
    full_path: str


@dataclass
class NamespaceSources:
    """The containers a namespace's records cite, with how many records cite each."""

    chunks: Counter[SourceContainer] = field(default_factory=Counter)
    resolved: dict[str, SourceContainer] = field(default_factory=dict)
    unresolved: Counter[str] = field(default_factory=Counter)


def source_uris(records: Iterable[PineconeRecord], uri_field: str) -> Counter[str]:
    """How many records cite each URI. A field may hold one URI or a list of them."""
    counts: Counter[str] = Counter()
    for record in records:
        value = record.metadata.get(uri_field)
        for uri in value if isinstance(value, list) else [value]:
            if isinstance(uri, str) and uri.strip():
                counts[uri.strip()] += 1
    return counts


def ancestor_paths(uri: str) -> list[str]:
    """The URI, then each enclosing folder up to the bucket, most specific first."""
    scheme, separator, path = uri.partition("://")
    parts = [part for part in path.split("/") if part]
    if not separator or not parts:
        return []
    return [f"{scheme}://{'/'.join(parts[:depth])}" for depth in range(len(parts), 0, -1)]


class ContainerResolver:
    """Finds the most specific ingested container holding a URI."""

    def __init__(self, metadata: OpenMetadata) -> None:
        self._metadata = metadata
        # Shared across namespaces: their files sit in the same few folders. Misses are cached too;
        # a failed search raises, and lru_cache does not cache it.
        self._find = lru_cache(maxsize=RESOLVE_CACHE_SIZE)(self._search)

    def resolve(self, uri: str) -> SourceContainer | None:
        """The most specific container holding the URI, or None when no single one does.

        A path two containers share stops the walk: lineage does not guess between them, and
        resolving to the folder above would make their edges look superseded.
        """
        for path in ancestor_paths(uri):
            found = self._find(path)
            if len(found) > 1:
                return None
            if found:
                return found[0]
        return None

    def _search(self, path: str) -> tuple[SourceContainer, ...]:
        for candidate in container_lookup_paths(path):
            hits = self._metadata.es_search_container_by_path(
                full_path=candidate, fields="fullPath", raise_on_error=True
            )
            # The search reads * and ? in a path as wildcards, so a hit counts only when its path is the one asked for.
            found = {
                model_str(hit.id): SourceContainer(
                    id=model_str(hit.id),
                    fully_qualified_name=model_str(hit.fullyQualifiedName),
                    full_path=candidate,
                )
                for hit in hits or []
                if hit and hit.fullPath == candidate
            }
            if found:
                return tuple(found.values())
        return ()


def collect_sources(records: list[PineconeRecord], uri_field: str, resolver: ContainerResolver) -> NamespaceSources:
    sources = NamespaceSources()
    for uri, count in source_uris(records, uri_field).items():
        try:
            container = resolver.resolve(uri)
        except Exception as exc:
            # Left unresolved, the URI keeps the edges of the containers that hold it.
            logger.warning("Could not look up the container holding [%s]: %s", uri, exc)
            container = None
        if container is None:
            sources.unresolved[uri] += count
        else:
            sources.chunks[container] += count
            sources.resolved[uri] = container
    return sources


def canonical_path(location: str | None) -> str | None:
    """A location as the storage connectors record a container's fullPath."""
    paths = container_lookup_paths(location)
    return paths[0] if paths else None


def connector_edge_sources(lineage: dict[str, Any] | None, table_id: str) -> list[str]:
    """IDs of the containers this connector drew an edge from into the table."""
    if not lineage:
        return []
    containers = {str(node["id"]) for node in lineage.get("nodes") or [] if node.get("type") == "container"}
    sources = []
    for edge in lineage.get("upstreamEdges") or []:
        details = edge.get("lineageDetails") or {}
        if (
            str(edge.get("toEntity")) == table_id
            and str(edge.get("fromEntity")) in containers
            and details.get("source") == LineageSource.ExternalTableLineage.value
            and EDGE_MARKER in (details.get("description") or "")
        ):
            sources.append(str(edge["fromEntity"]))
    return sources


def drawn_sources(sources: NamespaceSources) -> Counter[SourceContainer]:
    """The containers a namespace gets edges from: its most cited, up to the cap."""
    return Counter(dict(sources.chunks.most_common(MAX_SOURCES_PER_NAMESPACE)))


def is_stale(container_id: str, container_path: str | None, sources: NamespaceSources) -> bool:
    """Whether an earlier edge from this container no longer reflects records that were all read.

    It does when the container is cited but past the cap, so this run draws no edge from it; when
    nothing the records cite lies under it; or when everything under it resolves deeper.
    """
    if any(found.id == container_id for found in drawn_sources(sources)):
        return False
    if any(found.id == container_id for found in sources.chunks):
        return True
    folder = canonical_path(container_path)
    if folder is None:
        return False
    for uri in (*sources.resolved, *sources.unresolved):
        location = canonical_path(uri)
        if not location or not (location == folder or location.startswith(f"{folder}/")):
            continue
        found = sources.resolved.get(uri)
        found_path = canonical_path(found.full_path) if found else None
        if not found_path or not found_path.startswith(f"{folder}/"):
            return False
    return True


def lineage_requests(sources: NamespaceSources, table_id: Any, uri_field: str) -> Iterable[AddLineageRequest]:
    """One edge per container, from the most cited, capped to keep the lineage graph readable."""
    for container in drawn_sources(sources):
        yield AddLineageRequest(
            edge=EntitiesEdge(
                fromEntity=EntityReference(id=Uuid(UUID(container.id)), type="container"),
                toEntity=EntityReference(id=table_id, type="table"),
                lineageDetails=LineageDetails(
                    source=LineageSource.ExternalTableLineage,
                    description=(
                        f"{EDGE_MARKER} `{container.full_path}` or a file under it, per their `{uri_field}` field."
                    ),
                ),
            )
        )
