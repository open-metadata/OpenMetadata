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
"""Curation of existing OpenMetadata assets: descriptions, owners, labels, terms and attributes."""

from collections.abc import Iterator
from typing import Any

from metadata.generated.schema.type.basic import EntityExtension, Markdown
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.generated.schema.type.entityReferenceList import EntityReferenceList
from metadata.generated.schema.type.tagLabel import TagLabel
from metadata.ingestion.api.models import Either
from metadata.ingestion.source.metadata.purview.asset_mapper import (
    AssetMappingError,
    AssetMatch,
    find_column,
)
from metadata.ingestion.source.metadata.purview.governance import GovernanceWriter
from metadata.ingestion.source.metadata.purview.identity import merge_references
from metadata.ingestion.source.metadata.purview.models import (
    ClassicEntity,
    UnifiedAsset,
)
from metadata.ingestion.source.metadata.purview.utils import (
    curated_classic_description,
    managed_attribute_values,
    merge_attributes,
    merge_extensions,
    merge_labels,
    rich_text_to_markdown,
    tag_label,
)
from metadata.ingestion.source.metadata.purview.writer import has_description


class AssetCuration(GovernanceWriter):
    """Correlates Purview assets to existing OpenMetadata assets and patches their curated metadata."""

    def _enrich_classic_assets(self) -> Iterator[Either]:
        for entity in self.purview_client.iter_classic_entities():
            self._discovered("classic_assets")
            yield from self._guarded(
                f"Classic asset:{entity.guid}",
                lambda entity=entity: self._enrich_classic_asset(entity),
            )

    def _enrich_classic_asset(self, entity: ClassicEntity) -> Iterator[Either]:
        try:
            match = self.asset_matcher.match(entity.type_name, entity.attributes.qualified_name, entity.guid)
            match = self.asset_matcher.lookup(match)
        except AssetMappingError as exc:
            self.report["unmatched_assets"] += 1
            self.status.filter(entity.guid, str(exc))
            return
        if not match.column_name:
            self.classic_matches[entity.guid] = self._kept_match(match)
        contacts = self._classic_contacts(entity)
        owners, experts = self._resolve_roles(contacts, f"classic-asset:{entity.guid}")
        endorsements = [*entity.endorsement, *entity.attributes.endorsement]
        certify = bool(endorsements) and not match.column_name and "certification" in match.entity_type.model_fields
        labels = (
            [
                *[classification.type_name for classification in entity.classifications],
                *entity.labels,
                *entity.attributes.labels,
                *([] if certify else endorsements),
            ]
            if self._includes("includeTags")
            else []
        )
        tags = [
            tag_label((self.service_connection.classificationName or "Purview"), name) for name in dict.fromkeys(labels)
        ]
        for name in dict.fromkeys(labels):
            yield from self._ensure_tag(name, "Classification or label migrated from Microsoft Purview")
        for meaning in entity.term_assignments if self._includes("includeGlossaries") else []:
            term_fqn = self.classic_term_fqns.get(meaning.guid or "")
            if term_fqn:
                tags.append(self._glossary_label(term_fqn))
            else:
                self.status.warning(
                    f"asset:{entity.guid}",
                    f"Glossary term assignment {meaning.guid or meaning.display_text} was not resolved",
                )
        yield from self._asset_patch(
            match=match,
            description=(
                curated_classic_description(entity, self.service_connection.includeLegacyDescriptions is True)
                if self._includes("includeDescriptions")
                else None
            ),
            owners=owners,
            experts=experts,
            tags=tags,
            attributes=merge_attributes(entity),
        )
        if certify:
            yield from self._certify(match.entity_type, match.fqn)

    def _enrich_unified_assets(self) -> Iterator[Either]:
        for asset in self.purview_client.iter_unified_assets():
            self._discovered("unified_assets")
            yield from self._guarded(
                f"Unified asset:{asset.id}",
                lambda asset=asset: self._enrich_unified_asset(asset),
            )

    def _enrich_unified_asset(self, asset: UnifiedAsset) -> Iterator[Either]:
        try:
            match = self.asset_matcher.lookup(self._match_unified_asset(asset))
        except AssetMappingError as exc:
            self.report["unmatched_assets"] += 1
            self.status.filter(asset.id, str(exc))
            return
        owners, experts = self._resolve_roles(asset.contacts, f"unified-asset:{asset.id}")
        classifications = asset.classifications if self._includes("includeTags") else []
        tags = [tag_label((self.service_connection.classificationName or "Purview"), name) for name in classifications]
        for name in classifications:
            yield from self._ensure_tag(name, "Classification migrated from Microsoft Purview")
        term_relations = (
            self.purview_client.iter_relationships("dataAssets", asset.id, "TERM")
            if self._includes("includeGlossaries")
            else []
        )
        for relation in term_relations:
            if relation.entity_id in self.unified_term_fqns:
                tags.append(self._glossary_label(self.unified_term_fqns[relation.entity_id]))
            else:
                self.status.warning(f"asset:{asset.id}", f"Glossary term {relation.entity_id} was not migrated")
        yield from self._asset_patch(
            match=match,
            description=rich_text_to_markdown(asset.description) if self._includes("includeDescriptions") else None,
            owners=owners,
            experts=experts,
            tags=tags,
            attributes=managed_attribute_values(asset.managed_attributes),
        )
        domain_relations = list(self.purview_client.iter_relationships("dataAssets", asset.id, "DOMAIN"))
        domain_refs = [
            self.domain_refs[relation.entity_id]
            for relation in domain_relations
            if relation.entity_id in self.domain_refs
        ]
        for relation in domain_relations:
            if relation.entity_id not in self.domain_fqns:
                self.status.warning(f"asset:{asset.id}", f"Business domain {relation.entity_id} was not migrated")
        if domain_refs and not self._dry_run:
            yield from self._asset_domains_patch(match, domain_refs)

    def _asset_domains_patch(self, match: AssetMatch, domain_refs: list[EntityReference]) -> Iterator[Either]:
        """Add Purview's domains to the asset, keeping every domain it already has in OpenMetadata.

        A patch of its own, so a domain the server refuses fails alone instead of taking the
        curation patch with it. Columns carry no domain, and a column's domain is not its table's.
        """
        if match.column_name:
            self.status.warning(match.fqn, f"Purview domains of column {match.column_name} have no column-level target")
            return
        entity = self.metadata.get_by_name(entity=match.entity_type, fqn=match.fqn, fields=["domains"])
        if entity is None:
            raise AssetMappingError(f"Existing OpenMetadata asset was not found: {match.fqn}")
        existing = entity.domains.root if entity.domains else []
        known = {str(reference.id) for reference in existing}
        added = [reference for reference in domain_refs if str(reference.id) not in known]
        if added:
            destination = entity.model_copy(deep=True)
            destination.domains = EntityReferenceList(root=[*existing, *added])
            yield from self._patch(entity, destination, f"{match.fqn} domains")

    def _match_unified_asset(self, asset: UnifiedAsset) -> AssetMatch:
        source = asset.source
        purview_type = (source.asset_type if source else None) or asset.type
        qualified_name = source.fqn if source else None
        if not purview_type:
            raise AssetMappingError(f"Unified asset {asset.id} has no source assetType")
        return self.asset_matcher.match(purview_type, qualified_name, (source.asset_id if source else None) or asset.id)

    def _asset_patch(
        self,
        match: AssetMatch,
        description: str | None,
        owners: list[EntityReference],
        experts: list[EntityReference],
        tags: list[TagLabel],
        attributes: dict[str, Any],
    ) -> Iterator[Either]:
        destination = match.entity.model_copy(deep=True)
        if match.column_name:
            if owners or experts or attributes:
                self.status.warning(
                    match.fqn, "Purview column contacts and attributes have no column-level target and were not written"
                )
            column = find_column(destination.columns, match.column_name)
            if column is None:
                raise AssetMappingError(f"Column {match.column_name} disappeared before the curated patch")
            if description and (self.service_connection.overwriteMetadata or not has_description(column.description)):
                column.description = Markdown(description)
            column.tags = merge_labels(column.tags, tags)
        else:
            definitions, extension = self._custom_properties(match.entity_type, attributes)
            expert_definitions, expert_extension = self._experts_property(match.entity_type, experts)
            extension = yield from self._define_properties(
                [*definitions, *expert_definitions], {**extension, **expert_extension}
            )
            if description and (
                self.service_connection.overwriteMetadata or not has_description(destination.description)
            ):
                destination.description = Markdown(description)
            existing_owners = destination.owners.root if destination.owners else []
            merged_owners = merge_references(existing_owners, owners)
            destination.owners = EntityReferenceList(root=merged_owners) if merged_owners else destination.owners
            destination.tags = merge_labels(destination.tags, tags)
            if extension:
                existing_extension = destination.extension.root if destination.extension else {}
                destination.extension = EntityExtension(root=merge_extensions(existing_extension, extension))
        if destination != match.entity:
            yield from self._patch(match.entity, destination, match.fqn)
