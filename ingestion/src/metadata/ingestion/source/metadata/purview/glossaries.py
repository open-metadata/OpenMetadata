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
"""Unified Catalog and classic glossaries, their terms, relations and statuses."""

from collections.abc import Generator, Iterator
from typing import Any

from metadata.generated.schema.api.data.createGlossary import CreateGlossaryRequest
from metadata.generated.schema.api.data.createGlossaryTerm import CreateGlossaryTermRequest
from metadata.generated.schema.entity.data.glossary import Glossary
from metadata.generated.schema.entity.data.glossaryTerm import GlossaryTerm, TermReference
from metadata.generated.schema.type.entityReferenceList import EntityReferenceList
from metadata.ingestion.api.models import Either
from metadata.ingestion.ometa.utils import model_str
from metadata.ingestion.source.metadata.purview.governance import GovernanceWriter
from metadata.ingestion.source.metadata.purview.models import (
    ClassicCategory,
    ClassicGlossary,
    ClassicTerm,
    UnifiedTerm,
)
from metadata.ingestion.source.metadata.purview.utils import (
    CLASSIC_RELATION_TYPES,
    classic_term_attributes,
    hierarchy_order,
    managed_attribute_values,
    rich_text_to_markdown,
)
from metadata.utils import fqn


class GlossaryMigration(GovernanceWriter):
    """Unified terms land in one glossary per domain; each classic glossary keeps its own."""

    def _migrate_unified_terms(self) -> Iterator[Either]:
        terms = list(self.purview_client.iter_unified_terms())
        glossary_domains: set[str] = set()
        for domain_id in sorted({term.domain for term in terms}):
            if domain_id not in self.domain_fqns:
                self.status.warning(domain_id, "Unified term references an unknown business domain")
                continue
            glossary_name = self._domain_glossary("Purview Unified", domain_id)
            if not self._claim_fqn(f"unified-glossary:{domain_id}", fqn.quote_name(glossary_name)):
                continue
            glossary_domains.add(domain_id)
            glossary_request = CreateGlossaryRequest.model_validate(
                {
                    "name": glossary_name,
                    "displayName": glossary_name,
                    "description": "Terms migrated from the Microsoft Purview Unified Catalog",
                    "domains": [self.domain_fqns[domain_id]],
                }
            )
            yield from self._write_governance(glossary_request, Glossary, fqn.quote_name(glossary_name))
        requests: dict[str, CreateGlossaryTermRequest] = {}
        known = [term for term in terms if term.domain in glossary_domains]
        ordered, skipped = hierarchy_order(known, lambda item: item.parent_id)
        for term in [*(term for term in terms if term.domain not in glossary_domains), *skipped]:
            self._discovered("unified_terms")
            self._skip_orphan(
                f"unified-term:{term.id}", "Term's business domain or parent term was not migrated; term skipped"
            )
        for term in ordered:
            self._discovered("unified_terms")
            yield from self._guarded(
                f"Unified term:{term.name}",
                lambda term=term: self._migrate_unified_term(term, requests),
            )
        for term in ordered:
            yield from self._guarded(
                f"Unified term relationships:{term.name}",
                lambda term=term: self._migrate_unified_term_relationships(term, requests),
            )

    def _migrate_unified_term(
        self,
        term: UnifiedTerm,
        requests: dict[str, CreateGlossaryTermRequest],
    ) -> Iterator[Either]:
        glossary_name = self._domain_glossary("Purview Unified", term.domain)
        parent_fqn = self.unified_term_fqns.get(term.parent_id or "")
        if term.parent_id and parent_fqn is None:
            self._skip_orphan(f"unified-term:{term.id}", "Parent term was not migrated; term skipped")
            return
        term_fqn = f"{parent_fqn or fqn.quote_name(glossary_name)}.{fqn.quote_name(term.name)}"
        if not self._claim_fqn(f"unified-term:{term.id}", term_fqn):
            return
        self.unified_term_fqns[term.id] = term_fqn
        owners, experts = self._resolve_roles(term.contacts, f"unified-term:{term.id}")
        definitions, extension = self._custom_properties(
            GlossaryTerm, managed_attribute_values(term.managed_attributes)
        )
        expert_definitions, expert_extension = self._experts_property(GlossaryTerm, experts)
        extension = yield from self._define_properties(
            [*definitions, *expert_definitions], {**extension, **expert_extension}
        )
        request = CreateGlossaryTermRequest.model_validate(
            {
                "glossary": fqn.quote_name(glossary_name),
                "parent": parent_fqn,
                "name": term.name,
                "displayName": term.name,
                "description": rich_text_to_markdown(term.description) or "",
                "synonyms": term.acronyms or None,
                "references": [
                    TermReference.model_validate({"name": resource.name, "endpoint": resource.url})
                    for resource in term.resources
                ]
                or None,
                "owners": EntityReferenceList(root=owners) if owners else None,
                "domains": [self.domain_fqns[term.domain]],
                "extension": extension or None,
            }
        )
        requests[term.id] = request
        yield from self._write_governance(request, GlossaryTerm, term_fqn)

    def _migrate_unified_term_relationships(
        self,
        term: UnifiedTerm,
        requests: dict[str, CreateGlossaryTermRequest],
    ) -> Iterator[Either]:
        if term.id not in requests:
            return
        related = list(self.purview_client.iter_relationships("terms", term.id, "TERM"))
        related_fqns = [
            self.unified_term_fqns[relation.entity_id]
            for relation in related
            if relation.relationship_type == "Related" and relation.entity_id in self.unified_term_fqns
        ]
        for relation in related:
            if relation.entity_id not in self.unified_term_fqns:
                self.status.warning(f"term:{term.id}", f"Related term {relation.entity_id} was not migrated")
        synonym_names = [
            requests[relation.entity_id].name.root
            for relation in related
            if relation.relationship_type == "Synonym" and relation.entity_id in requests
        ]
        request = requests[term.id]
        term_fqn = self.unified_term_fqns[term.id]
        synonyms = list(dict.fromkeys([*[model_str(item) for item in request.synonyms or []], *synonym_names]))
        relations = [(related_fqn, "relatedTo") for related_fqn in related_fqns]
        yield from self._write_term_curation(requests, term.id, term_fqn, relations, synonyms if synonym_names else [])
        yield from self._status_patch(GlossaryTerm, term_fqn, term.status)

    def _write_term_curation(
        self,
        requests: dict[str, CreateGlossaryTermRequest],
        key: str,
        term_fqn: str,
        relations: list[tuple[str, str]],
        synonyms: list[str],
    ) -> Iterator[Either]:
        """Second write for a term, once every term exists to be referenced: relations and synonyms."""
        if not (relations or synonyms):
            return
        update: dict[str, Any] = {"relatedTerms": list(dict.fromkeys(fqn_ for fqn_, _ in relations)) or None}
        if synonyms:
            update["synonyms"] = synonyms
        updated = requests[key].model_copy(update=update, deep=True)
        requests[key] = updated
        yield from self._write_governance(updated, GlossaryTerm, term_fqn, term_relations=relations)

    def _migrate_classic_glossaries(self) -> Iterator[Either]:
        for glossary in self.purview_client.iter_classic_glossaries():
            self._discovered("classic_glossaries")
            yield from self._guarded(
                f"Classic glossary:{glossary.name}",
                lambda glossary=glossary: self._migrate_classic_glossary(glossary),
            )

    def _migrate_classic_glossary(self, glossary: ClassicGlossary) -> Iterator[Either]:
        glossary_name = f"Purview Classic - {glossary.name}"
        description = glossary.long_description or glossary.short_description or ""
        owners, experts = self._resolve_roles(self._classic_contacts(glossary), f"classic-glossary:{glossary.guid}")
        definitions, extension = self._custom_properties(Glossary, glossary.custom_attributes)
        expert_definitions, expert_extension = self._experts_property(Glossary, experts)
        extension = yield from self._define_properties(
            [*definitions, *expert_definitions], {**extension, **expert_extension}
        )
        glossary_request = CreateGlossaryRequest.model_validate(
            {
                "name": glossary_name,
                "displayName": glossary.name,
                "description": rich_text_to_markdown(description) or "",
                "owners": EntityReferenceList(root=owners) if owners else None,
                "extension": extension or None,
            }
        )
        yield from self._write_governance(glossary_request, Glossary, fqn.quote_name(glossary_name))
        category_fqns: dict[str, str] = {}
        categories = yield from self._fetch_classic_categories(glossary)
        for category in categories:
            yield from self._guarded(
                f"Classic category:{category.guid}",
                lambda category=category: self._migrate_classic_category(glossary_name, category, category_fqns),
            )
        requests: dict[str, CreateGlossaryTermRequest] = {}
        classic_terms: list[ClassicTerm] = []
        for summary in glossary.terms:
            guid = summary.get("termGuid")
            if guid:
                self._discovered("classic_terms")
                yield from self._guarded(
                    f"Classic term:{guid}",
                    lambda guid=guid: self._migrate_classic_term(
                        glossary_name, guid, category_fqns, requests, classic_terms
                    ),
                )
        for term in classic_terms:
            yield from self._guarded(
                f"Classic term curation:{term.name}",
                lambda term=term: self._migrate_classic_term_curation(term, requests),
            )

    def _fetch_classic_categories(self, glossary: ClassicGlossary) -> Generator[Either, None, list[ClassicCategory]]:
        """Read a glossary's categories, parents first.

        A category that cannot be read is reported, and so is every category below it, since its
        place in the hierarchy is unknown; their terms then sit at the glossary root.
        """
        fetched: dict[str, ClassicCategory] = {}
        for item in glossary.categories:
            guid = item.get("categoryGuid")
            if not guid:
                continue
            try:
                fetched[guid] = self.purview_client.get_classic_category(guid)
            except Exception as exc:
                self.report["failed"] += 1
                yield self._error(f"Classic category:{guid}", exc)
        ordered, skipped = hierarchy_order(
            list(fetched.values()),
            lambda item: (item.parent_category or {}).get("categoryGuid"),
            identifier=lambda item: item.guid,
        )
        for category in skipped:
            self._skip_orphan(f"classic-category:{category.guid}", "Parent category was not migrated; category skipped")
        return ordered

    def _migrate_classic_category(
        self, glossary_name: str, category: ClassicCategory, category_fqns: dict[str, str]
    ) -> Iterator[Either]:
        name = f"Category: {category.display_name or category.name or category.guid}"
        parent = category_fqns.get((category.parent_category or {}).get("categoryGuid") or "")
        category_fqn = f"{parent or fqn.quote_name(glossary_name)}.{fqn.quote_name(name)}"
        if not self._claim_fqn(f"classic-category:{category.guid}", category_fqn):
            return
        category_fqns[category.guid] = category_fqn
        owners, experts = self._resolve_roles(self._classic_contacts(category), f"classic-category:{category.guid}")
        expert_definitions, extension = self._experts_property(GlossaryTerm, experts)
        extension = yield from self._define_properties(expert_definitions, extension)
        category_request = CreateGlossaryTermRequest.model_validate(
            {
                "glossary": fqn.quote_name(glossary_name),
                "parent": parent,
                "name": name,
                "displayName": category.display_name or category.name,
                "description": rich_text_to_markdown(category.long_description or category.short_description) or "",
                "owners": EntityReferenceList(root=owners) if owners else None,
                "extension": extension or None,
            }
        )
        yield from self._write_governance(category_request, GlossaryTerm, category_fqn)

    def _migrate_classic_term(
        self,
        glossary_name: str,
        guid: str,
        category_fqns: dict[str, str],
        requests: dict[str, CreateGlossaryTermRequest],
        classic_terms: list[ClassicTerm],
    ) -> Iterator[Either]:
        term = self.purview_client.get_classic_term(guid)
        parent = next(
            (
                category_fqns[item["categoryGuid"]]
                for item in term.categories
                if item.get("categoryGuid") in category_fqns
            ),
            None,
        )
        term_fqn = f"{parent or fqn.quote_name(glossary_name)}.{fqn.quote_name(term.name)}"
        if not self._claim_fqn(f"classic-term:{guid}", term_fqn):
            return
        owners, experts = self._resolve_roles(self._classic_contacts(term), f"classic-term:{term.guid}")
        definitions, extension = self._custom_properties(GlossaryTerm, classic_term_attributes(term))
        expert_definitions, expert_extension = self._experts_property(GlossaryTerm, experts)
        extension = yield from self._define_properties(
            [*definitions, *expert_definitions], {**extension, **expert_extension}
        )
        aliases = [alias for alias in (term.abbreviation, term.nick_name) if alias and alias != term.name]
        request = CreateGlossaryTermRequest.model_validate(
            {
                "glossary": fqn.quote_name(glossary_name),
                "parent": parent,
                "name": term.name,
                "description": rich_text_to_markdown(term.long_description or term.short_description) or "",
                "synonyms": list(dict.fromkeys(aliases)) or None,
                "references": [
                    TermReference.model_validate({"name": resource.name, "endpoint": resource.url})
                    for resource in term.resources
                ]
                or None,
                "owners": EntityReferenceList(root=owners) if owners else None,
                "extension": extension or None,
            }
        )
        self.classic_term_fqns[guid] = term_fqn
        requests[guid] = request
        classic_terms.append(term)
        yield from self._write_governance(request, GlossaryTerm, term_fqn)

    def _migrate_classic_term_curation(
        self, term: ClassicTerm, requests: dict[str, CreateGlossaryTermRequest]
    ) -> Iterator[Either]:
        term_fqn = self.classic_term_fqns[term.guid]
        relations: list[tuple[str, str]] = []
        for field, relation_type in CLASSIC_RELATION_TYPES:
            for relation in getattr(term, field):
                if relation.target_id in self.classic_term_fqns:
                    relations.append((self.classic_term_fqns[relation.target_id], relation_type))
                else:
                    self.status.warning(
                        f"classic-term:{term.guid}",
                        f"{relation_type} term {relation.target_id or relation.display_text} was not migrated",
                    )
        synonym_names = [
            model_str(requests[relation.target_id].name) for relation in term.synonyms if relation.target_id in requests
        ]
        existing_synonyms = [model_str(item) for item in requests[term.guid].synonyms or []]
        synonyms = list(dict.fromkeys([*existing_synonyms, *synonym_names])) if synonym_names else []
        yield from self._write_term_curation(requests, term.guid, term_fqn, relations, synonyms)
        yield from self._status_patch(GlossaryTerm, term_fqn, term.status)
