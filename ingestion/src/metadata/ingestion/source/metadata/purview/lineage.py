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
"""Lineage that exists only in Purview, added between existing OpenMetadata assets."""

from collections import defaultdict
from collections.abc import Iterator
from typing import Any

from metadata.generated.schema.api.lineage.addLineage import AddLineageRequest
from metadata.generated.schema.entity.data.table import Table
from metadata.generated.schema.type.entityLineage import ColumnLineage, EntitiesEdge, LineageDetails
from metadata.generated.schema.type.entityLineage import Source as LineageSource
from metadata.ingestion.api.models import Either
from metadata.ingestion.source.metadata.purview.asset_mapper import (
    AssetMappingError,
    AssetMatch,
    find_column,
)
from metadata.ingestion.source.metadata.purview.governance import GovernanceWriter
from metadata.ingestion.source.metadata.purview.utils import (
    column_mapping_pairs,
)


class LineageMigration(GovernanceWriter):
    """Hand-drawn and custom-process lineage; scanner lineage is left to OpenMetadata's own connectors."""

    def _migrate_classic_lineage(self) -> Iterator[Either]:
        """Lineage that exists only in Purview: hand-drawn edges and edges through custom processes.

        Lineage through a process type Purview ships is what its scanners derived, which OpenMetadata's own
        connectors regenerate from the source, so it is counted and skipped.
        """
        if self._process_types is None:
            self.status.warning("Data Map lineage", "Type definitions were unavailable, so lineage was skipped")
            return
        for guid, match in list(self.classic_matches.items()):
            yield from self._guarded(
                f"Lineage:{guid}", lambda guid=guid, match=match: self._migrate_asset_lineage(guid, match)
            )

    def _migrate_asset_lineage(self, guid: str, match: AssetMatch) -> Iterator[Either]:
        """One asset's lineage; a failed read is reported for this asset and the next is still read."""
        # Only the customer's process types are followed; edges through Purview's own are skipped anyway.
        _, custom = self._process_types or (set(), set())
        lineage = self._optional_call(
            "Data Map lineage", lambda: self.purview_client.get_lineage(guid, through=custom), None
        )
        if lineage:
            yield from self._lineage_from(guid, match, lineage)

    def _lineage_from(self, guid: str, match: AssetMatch, lineage: dict[str, Any]) -> Iterator[Either]:
        """Every Purview-only edge out of one asset, one write per target.

        Two paths to the same target (a direct edge and a process, or two processes) are written as
        one edge with both descriptions and all column pairs. An edge OpenMetadata already holds keeps
        its source, description, query and pipeline: only Purview's column pairs are merged into it.
        """
        entities = lineage.get("guidEntityMap", {})
        processes, custom = self._process_types or (set(), set())
        outgoing: dict[str, list[dict[str, Any]]] = defaultdict(list)
        for relation in lineage.get("relations", []):
            outgoing[relation.get("fromEntityId") or ""].append(relation)
        edges: dict[str, tuple[list[str], list[tuple[str, str]]]] = {}

        def add(target: str | None, pairs: list[tuple[str, str]], description: str) -> None:
            if target and target != guid:
                descriptions, all_pairs = edges.setdefault(target, ([], []))
                descriptions.append(description)
                all_pairs.extend(pair for pair in pairs if pair not in all_pairs)

        for relation in outgoing[guid]:
            target = relation.get("toEntityId")
            header = entities.get(target, {})
            if header.get("typeName") not in processes:
                add(target, column_mapping_pairs(relation.get("columnMapping")), "Lineage drawn in Microsoft Purview")
            elif header.get("typeName") not in custom:
                self.report["lineage_regenerated_by_connectors"] += 1
            else:
                process = header.get("displayText") or header.get("attributes", {}).get("name") or target
                pairs = column_mapping_pairs(header.get("attributes", {}).get("columnMapping"))
                for output in outgoing[target or ""]:
                    add(output.get("toEntityId"), pairs, f"Through the Microsoft Purview process {process}")
        for target, (descriptions, pairs) in edges.items():
            description = "; ".join(dict.fromkeys(descriptions))
            yield from self._lineage_edge(match, target, entities, pairs, description)

    def _lineage_edge(
        self,
        source: AssetMatch,
        target_guid: str,
        entities: dict[str, Any],
        pairs: list[tuple[str, str]],
        description: str,
    ) -> Iterator[Either]:
        self._discovered("lineage_edges")
        header = entities.get(target_guid, {})
        try:
            target = self.classic_matches.get(target_guid) or self.asset_matcher.lookup(
                self.asset_matcher.match(
                    header.get("typeName") or "", header.get("attributes", {}).get("qualifiedName"), target_guid
                )
            )
        except AssetMappingError as exc:
            self.report["unmatched_lineage"] += 1
            self.status.filter(f"lineage:{target_guid}", str(exc))
            return
        if target.fqn == source.fqn:
            return
        if self._dry_run:
            self.report["planned_writes"] += 1
            return
        request = AddLineageRequest(
            edge=EntitiesEdge(
                fromEntity=self._entity_reference(source.entity),
                toEntity=self._entity_reference(target.entity),
                lineageDetails=LineageDetails(
                    source=LineageSource.Manual,
                    description=description,
                    columnsLineage=self._columns_lineage(source, target, pairs) or None,
                ),
            )
        )
        name = f"{source.fqn} -> {target.fqn}"
        result = self.metadata.add_lineage(request, check_patch=True, return_lineage=False)
        if isinstance(result, dict) and result.get("error"):
            self.report["failed"] += 1
            yield self._error(name, ValueError(result["error"]))
            return
        self.report["lineage_edges_added"] += 1
        self.status.scanned(name)

    def _columns_lineage(
        self, source: AssetMatch, target: AssetMatch, pairs: list[tuple[str, str]]
    ) -> list[ColumnLineage]:
        if not pairs or source.entity_type is not Table or target.entity_type is not Table:
            return []
        lineage = []
        for from_name, to_name in pairs:
            try:
                from_column = find_column(self._table_columns(source.fqn), from_name)
                to_column = find_column(self._table_columns(target.fqn), to_name)
            except AssetMappingError as exc:
                self.status.warning(f"{source.fqn} -> {target.fqn}", f"Column lineage {from_name} -> {to_name}: {exc}")
                continue
            if from_column is None or to_column is None:
                self.status.warning(
                    f"{source.fqn} -> {target.fqn}", f"Column lineage {from_name} -> {to_name} not found"
                )
                continue
            lineage.append(
                ColumnLineage.model_validate(
                    {"fromColumns": [from_column.fullyQualifiedName], "toColumn": to_column.fullyQualifiedName}
                )
            )
        return lineage
