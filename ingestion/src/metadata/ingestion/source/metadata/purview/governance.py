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
"""Create a governance entity, or merge Purview curation into the one OpenMetadata already has."""

from collections.abc import Iterable, Iterator
from typing import Any

from metadata.generated.schema.api.data.createGlossary import CreateGlossaryRequest
from metadata.generated.schema.api.data.createGlossaryTerm import CreateGlossaryTermRequest
from metadata.generated.schema.api.domains.createDataProduct import CreateDataProductRequest
from metadata.generated.schema.api.domains.createDomain import CreateDomainRequest
from metadata.generated.schema.entity.data.glossaryTerm import GlossaryTerm
from metadata.generated.schema.type.basic import EntityExtension
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.generated.schema.type.entityReferenceList import EntityReferenceList
from metadata.generated.schema.type.termRelation import RelationType, TermRelation
from metadata.ingestion.api.models import Either
from metadata.ingestion.ometa.utils import model_str
from metadata.ingestion.source.metadata.purview.identity import merge_references
from metadata.ingestion.source.metadata.purview.utils import (
    merge_extensions,
    merge_labels,
)
from metadata.ingestion.source.metadata.purview.writer import PurviewWriter, has_description
from metadata.utils import fqn

# Fields read back before merging. Each read asks only for those its entity type has: the server
# rejects the whole read when asked for a field the type lacks, such as synonyms on a Domain.
GOVERNANCE_FIELDS = (
    "description",
    "displayName",
    "owners",
    "tags",
    "extension",
    "experts",
    "domains",
    "synonyms",
    "relatedTerms",
    "references",
    "certification",
)


class GovernanceWriter(PurviewWriter):
    """Domains, glossaries, terms and data products: create when new, merge and patch when they exist."""

    def _write_governance(
        self,
        request: Any,
        entity_type: type[Any],
        target_fqn: str,
        expert_references: list[EntityReference] | None = None,
        term_relations: list[tuple[str, str]] | None = None,
    ) -> Iterator[Either]:
        existing = self.metadata.get_by_name(
            entity=entity_type,
            fqn=target_fqn,
            fields=[field for field in GOVERNANCE_FIELDS if field in entity_type.model_fields],
        )
        if existing is None:
            if (yield from self._create(request)):
                self._created_governance.add(target_fqn)
            return
        merged = self._merge_governance(request, existing)
        if self._dry_run:
            self._check_planned_references(merged, term_relations)
            self.report["planned_writes"] += 1
            return
        destination = self._governance_destination(merged, existing, expert_references, term_relations)
        if destination != existing:
            yield from self._patch(existing, destination, target_fqn)

    def _check_planned_references(self, request: Any, term_relations: list[tuple[str, str]] | None) -> None:
        """Fail a dry run where a real run would: on a domain or related term that will not exist.

        A dry run creates nothing, so references are checked against what the run plans to migrate,
        then against what OpenMetadata already holds.
        """
        planned_domains = set(self.domain_fqns.values())
        missing = [model_str(domain) for domain in getattr(request, "domains", None) or []]
        missing = [domain for domain in missing if domain not in planned_domains]
        if missing:
            raise ValueError(f"Migrated domain references are unavailable: {missing}")
        related = (
            [term_fqn for term_fqn, _ in term_relations]
            if term_relations is not None
            else [model_str(term_fqn) for term_fqn in getattr(request, "relatedTerms", None) or []]
        )
        planned_terms = {*self.unified_term_fqns.values(), *self.classic_term_fqns.values()}
        for term_fqn in related:
            if term_fqn not in planned_terms and not self.metadata.get_by_name(
                entity=GlossaryTerm, fqn=term_fqn, fields=[]
            ):
                raise ValueError(f"Related glossary term was not found after migration: {term_fqn}")

    def _merge_governance(self, request: Any, existing: Any) -> Any:
        updates: dict[str, Any] = {}
        keep_existing = not self.service_connection.overwriteMetadata
        if has_description(existing.description) and keep_existing:
            updates["description"] = existing.description
        if getattr(existing, "displayName", None) and keep_existing:
            updates["displayName"] = existing.displayName
        existing_owners = existing.owners.root if existing.owners else []
        request_owners = request.owners.root if request.owners else []
        owners = merge_references(existing_owners, request_owners)
        if owners:
            updates["owners"] = EntityReferenceList(root=owners)
        if hasattr(request, "tags"):
            tags = merge_labels(existing.tags, request.tags)
            if tags:
                updates["tags"] = tags
        if hasattr(request, "extension"):
            existing_extension = existing.extension.root if existing.extension else {}
            request_extension = request.extension.root if request.extension else {}
            extension = merge_extensions(existing_extension, request_extension)
            if extension:
                updates["extension"] = EntityExtension(root=extension)
        if isinstance(request, (CreateDataProductRequest, CreateDomainRequest)):
            existing_experts = (
                [model_str(reference.name) for reference in existing.experts.root] if existing.experts else []
            )
            experts = list(dict.fromkeys([*existing_experts, *(request.experts or [])]))
            if experts:
                updates["experts"] = experts
        return request.model_copy(update=updates, deep=True) if updates else request

    def _governance_destination(
        self,
        request: Any,
        existing: Any,
        expert_references: list[EntityReference] | None,
        term_relations: list[tuple[str, str]] | None = None,
    ) -> Any:
        destination = existing.model_copy(deep=True)
        for field in ("displayName", "description", "owners", "tags", "extension"):
            value = getattr(request, field, None)
            if value is not None:
                setattr(destination, field, value)
        typed_product = isinstance(request, CreateDataProductRequest) and request.dataProductType is not None
        if typed_product and (existing.dataProductType is None or self.service_connection.overwriteMetadata):
            destination.dataProductType = request.dataProductType
        if isinstance(request, CreateGlossaryTermRequest):
            self._patch_term_fields(request, existing, destination, term_relations)
        if isinstance(request, (CreateDataProductRequest, CreateGlossaryRequest, CreateGlossaryTermRequest)):
            self._patch_governance_domains(request, existing, destination)
        if isinstance(request, (CreateDataProductRequest, CreateDomainRequest)) and expert_references:
            destination.experts = EntityReferenceList(
                root=merge_references(existing.experts.root if existing.experts else [], expert_references)
            )
        return destination

    def _patch_governance_domains(self, request: Any, existing: Any, destination: Any) -> None:
        if request.domains is None:
            return
        imported = self._domain_references(request.domains)
        destination.domains = EntityReferenceList(
            root=merge_references(existing.domains.root if existing.domains else [], imported)
        )

    def _domain_glossary(self, prefix: str, domain_id: str) -> str:
        """The name of a glossary kept per business domain: the prefix and the domain's path.

        The path is unquoted, so a domain whose name holds a "." still gives a name the server accepts.
        """
        return f"{prefix} - {'.'.join(fqn.unquote_name(part) for part in fqn.split(self.domain_fqns[domain_id]))}"

    def _domain_references(self, domain_fqns: Iterable[str]) -> list[EntityReference]:
        available = {model_str(reference.fullyQualifiedName): reference for reference in self.domain_refs.values()}
        missing = [model_str(domain_fqn) for domain_fqn in domain_fqns if model_str(domain_fqn) not in available]
        if missing:
            raise ValueError(f"Migrated domain references are unavailable: {missing}")
        return [available[model_str(domain_fqn)] for domain_fqn in domain_fqns]

    def _patch_term_fields(
        self,
        request: CreateGlossaryTermRequest,
        existing: Any,
        destination: Any,
        term_relations: list[tuple[str, str]] | None = None,
    ) -> None:
        if request.synonyms is not None:
            destination.synonyms = list(
                dict.fromkeys(
                    [
                        *[model_str(item) for item in existing.synonyms or []],
                        *[model_str(item) for item in request.synonyms],
                    ]
                )
            )
        if request.references is not None:
            references = {str(reference.endpoint): reference for reference in existing.references or []}
            for reference in request.references:
                references.setdefault(str(reference.endpoint), reference)
            destination.references = list(references.values())
        typed = term_relations
        if typed is None and request.relatedTerms is not None:
            typed = [(model_str(term_fqn), "relatedTo") for term_fqn in request.relatedTerms]
        if typed:
            relations = {
                (model_str(relation.term.id), model_str(relation.relationType or "relatedTo")): relation
                for relation in existing.relatedTerms or []
            }
            for term_fqn, relation_type in typed:
                term = self.metadata.get_by_name(entity=GlossaryTerm, fqn=term_fqn, fields=[])
                if term is None:
                    raise ValueError(f"Related glossary term was not found after migration: {term_fqn}")
                relations.setdefault(
                    (model_str(term.id), relation_type),
                    TermRelation(term=self._entity_reference(term), relationType=RelationType(relation_type)),
                )
            destination.relatedTerms = list(relations.values())
