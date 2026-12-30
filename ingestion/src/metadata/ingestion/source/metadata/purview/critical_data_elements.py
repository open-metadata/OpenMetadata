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
"""Critical data elements, which have no OpenMetadata entity, as glossary terms tagged onto their columns."""

from collections.abc import Iterator
from dataclasses import replace

from metadata.generated.schema.api.data.createGlossary import CreateGlossaryRequest
from metadata.generated.schema.api.data.createGlossaryTerm import CreateGlossaryTermRequest
from metadata.generated.schema.entity.data.glossary import Glossary
from metadata.generated.schema.entity.data.glossaryTerm import GlossaryTerm
from metadata.generated.schema.type.entityReferenceList import EntityReferenceList
from metadata.ingestion.api.models import Either
from metadata.ingestion.source.metadata.purview.asset_mapper import (
    AssetMappingError,
    AssetMatch,
)
from metadata.ingestion.source.metadata.purview.governance import GovernanceWriter
from metadata.ingestion.source.metadata.purview.models import (
    CriticalDataElement,
)
from metadata.ingestion.source.metadata.purview.utils import (
    managed_attribute_values,
    rich_text_to_markdown,
)
from metadata.utils import fqn


class CriticalDataElementMigration(GovernanceWriter):
    """Each CDE becomes a term in a per-domain glossary and labels the columns it groups."""

    def _migrate_critical_data_elements(self) -> Iterator[Either]:
        """Each CDE becomes a term in a per-domain glossary, tagged onto the columns it groups.

        OpenMetadata has no CDE entity; a glossary term carries what a CDE has (owners, status,
        attributes, links to business terms) and tagging its columns lets data products show it.
        """
        elements = list(self.purview_client.iter_critical_data_elements())
        glossary_domains: set[str] = set()
        for domain_id in sorted({element.domain for element in elements}):
            if domain_id not in self.domain_fqns:
                self.status.warning(domain_id, "Critical data element references an unknown business domain")
                continue
            glossary_name = self._cde_glossary(domain_id)
            if not self._claim_fqn(f"cde-glossary:{domain_id}", fqn.quote_name(glossary_name)):
                continue
            glossary_domains.add(domain_id)
            request = CreateGlossaryRequest.model_validate(
                {
                    "name": glossary_name,
                    "displayName": glossary_name,
                    "description": "Critical data elements migrated from the Microsoft Purview Unified Catalog",
                    "domains": [self.domain_fqns[domain_id]],
                }
            )
            yield from self._write_governance(request, Glossary, fqn.quote_name(glossary_name))
        for element in elements:
            self._discovered("critical_data_elements")
            if element.domain in glossary_domains:
                yield from self._guarded(
                    f"Critical data element:{element.name}",
                    lambda element=element: self._migrate_critical_data_element(element),
                )

    def _cde_glossary(self, domain_id: str) -> str:
        return self._domain_glossary("Purview Critical Data Elements", domain_id)

    def _migrate_critical_data_element(self, element: CriticalDataElement) -> Iterator[Either]:
        glossary_name = self._cde_glossary(element.domain)
        term_fqn = f"{fqn.quote_name(glossary_name)}.{fqn.quote_name(element.name)}"
        if not self._claim_fqn(f"cde:{element.id}", term_fqn):
            return
        owners, experts = self._resolve_roles(element.contacts, f"cde:{element.id}")
        attributes = managed_attribute_values(element.managed_attributes)
        if element.data_type:
            attributes["Purview data type"] = element.data_type
        definitions, extension = self._custom_properties(GlossaryTerm, attributes)
        expert_definitions, expert_extension = self._experts_property(GlossaryTerm, experts)
        extension = yield from self._define_properties(
            [*definitions, *expert_definitions], {**extension, **expert_extension}
        )
        request = CreateGlossaryTermRequest.model_validate(
            {
                "glossary": fqn.quote_name(glossary_name),
                "name": element.name,
                "displayName": element.name,
                "description": rich_text_to_markdown(element.description) or "",
                "owners": EntityReferenceList(root=owners) if owners else None,
                "domains": [self.domain_fqns[element.domain]],
                "extension": extension or None,
            }
        )
        failed = False
        for record in self._write_governance(request, GlossaryTerm, term_fqn):
            failed = failed or record.left is not None
            yield record
        if failed:
            # Its curation, status and column tags would each fail again against a missing term.
            return
        related = [
            (self.unified_term_fqns[relation.entity_id], "relatedTo")
            for relation in self.purview_client.iter_relationships("criticalDataElements", element.id, "TERM")
            if relation.entity_id in self.unified_term_fqns
        ]
        yield from self._write_term_curation({element.id: request}, element.id, term_fqn, related, [])
        yield from self._status_patch(GlossaryTerm, term_fqn, element.status)
        for relation in self.purview_client.iter_relationships("criticalDataElements", element.id, "DATACOLUMN"):
            yield from self._guarded(
                f"Critical data element column:{element.name}:{relation.entity_id}",
                lambda column_id=relation.entity_id: self._tag_cde_column(element, column_id, term_fqn),
            )

    def _tag_cde_column(self, element: CriticalDataElement, column_id: str, term_fqn: str) -> Iterator[Either]:
        try:
            match = self._match_data_column(column_id)
        except AssetMappingError as exc:
            self.report["unmatched_assets"] += 1
            self.status.filter(f"cde:{element.id}:{column_id}", str(exc))
            return
        yield from self._asset_patch(match, None, [], [], [self._glossary_label(term_fqn)], {})

    def _match_data_column(self, column_id: str) -> AssetMatch:
        column = self.purview_client.get_data_column(column_id)
        if not column.source or not column.source.asset_id:
            raise AssetMappingError(f"Purview column {column_id} names no source asset")
        table = self._match_unified_asset(self.purview_client.get_unified_asset(column.source.asset_id))
        return self.asset_matcher.lookup(replace(table, column_name=column.name, entity=None))
