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
"""Unified Catalog business domains, their roles, data products, memberships and data contracts."""

from collections.abc import Iterator

from metadata.generated.schema.api.data.createDataContract import CreateDataContractRequest
from metadata.generated.schema.api.domains.createDataProduct import CreateDataProductRequest
from metadata.generated.schema.api.domains.createDomain import CreateDomainRequest
from metadata.generated.schema.entity.data.dataContract import ContractSecurity, Policy
from metadata.generated.schema.entity.domains.dataProduct import DataProduct
from metadata.generated.schema.entity.domains.domain import Domain
from metadata.generated.schema.type.basic import Markdown
from metadata.generated.schema.type.bulkOperationResult import BulkOperationResult
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.generated.schema.type.entityReferenceList import EntityReferenceList
from metadata.ingestion.api.models import Either, StackTraceError
from metadata.ingestion.ometa.utils import model_str
from metadata.ingestion.source.metadata.purview.governance import GovernanceWriter
from metadata.ingestion.source.metadata.purview.models import (
    Contact,
    UnifiedDataProduct,
    UnifiedDomain,
)
from metadata.ingestion.source.metadata.purview.utils import (
    access_policy_text,
    domain_role_ids,
    hierarchy_order,
    managed_attribute_values,
    map_data_product_type,
    product_description,
    rich_text_to_markdown,
)
from metadata.utils import fqn

DOMAIN_OWNER_ROLE = "business-domain-owner"


class DomainMigration(GovernanceWriter):
    """Business domains become OpenMetadata domains and data products keep their assets and contracts."""

    def _migrate_unified_domains(self) -> Iterator[Either]:
        domains = list(self.purview_client.iter_unified_domains())
        roles = domain_role_ids(self.purview_client.iter_policies()) if domains else {}
        ordered, skipped = hierarchy_order(domains, lambda item: item.parent_id)
        for domain in skipped:
            self._discovered("domains")
            self._skip_orphan(f"domain:{domain.id}", "Parent business domain was not readable; domain skipped")
        for domain in ordered:
            self._discovered("domains")
            if domain.parent_id and domain.parent_id not in self.domain_fqns:
                self._skip_orphan(f"domain:{domain.id}", "Parent business domain was not migrated; domain skipped")
                continue
            if not fqn.is_valid_entity_name(domain.name):
                self.report["manual_review"] += 1
                self.status.warning(
                    f"domain:{domain.id}", "Name is not a valid OpenMetadata name; domain and its subdomains skipped"
                )
                continue
            self.domain_fqns[domain.id] = self._domain_fqn(domain)
            yield from self._guarded(
                f"Domain:{domain.name}",
                lambda domain=domain: self._migrate_unified_domain(domain, roles.get(domain.id, {})),
            )
        for domain in (domain for domain in ordered if domain.id in self.domain_fqns):
            yield from self._guarded(
                f"Domain status:{domain.name}",
                lambda domain=domain: self._finish_domain(domain),
            )

    def _domain_fqn(self, domain: UnifiedDomain) -> str:
        if not domain.parent_id:
            return fqn.quote_name(domain.name)
        return f"{self.domain_fqns[domain.parent_id]}.{fqn.quote_name(domain.name)}"

    def _migrate_unified_domain(self, domain: UnifiedDomain, roles: dict[str, list[str]]) -> Iterator[Either]:
        owners, experts = self._resolve_roles(self._role_contacts(roles), f"domain:{domain.id}")
        experts = self._user_experts(experts, f"domain:{domain.id}")
        target_fqn = self.domain_fqns[domain.id]
        attributes = managed_attribute_values(domain.managed_attributes)
        if domain.type:
            attributes["Purview domain type"] = domain.type
        definitions, extension = self._custom_properties(Domain, attributes)
        extension = yield from self._define_properties(definitions, extension)
        request = CreateDomainRequest.model_validate(
            {
                "name": domain.name,
                "displayName": domain.name,
                "description": rich_text_to_markdown(domain.description) or "",
                "domainType": "Source-aligned",
                "parent": self.domain_fqns.get(domain.parent_id or ""),
                "owners": EntityReferenceList(root=owners) if owners else None,
                "experts": [model_str(reference.name) for reference in experts] or None,
                "extension": extension or None,
            }
        )
        yield from self._write_governance(request, Domain, target_fqn, expert_references=experts)

    def _role_contacts(self, roles: dict[str, list[str]]) -> dict[str, list[Contact]]:
        """Domain owners stay owners and every steward role becomes a domain expert.

        Other Purview roles grant permissions inside Purview rather than naming who is accountable
        for the domain, so they are reported for a person to map and not recreated as OpenMetadata access.
        """
        contacts: dict[str, list[Contact]] = {"owner": [], "expert": []}
        for role, identifiers in roles.items():
            target = "owner" if role == DOMAIN_OWNER_ROLE else "expert" if "steward" in role else None
            if target:
                contacts[target].extend(Contact(id=identifier) for identifier in identifiers)
            elif role not in self._unmapped_roles:
                self._unmapped_roles.add(role)
                self.report["manual_review"] += 1
                self.status.warning(f"role:{role}", "Purview role has no OpenMetadata equivalent; assign it by hand")
        return contacts

    def _finish_domain(self, domain: UnifiedDomain) -> Iterator[Either]:
        target_fqn = self.domain_fqns[domain.id]
        if not self._dry_run:
            entity = self.metadata.get_by_name(entity=Domain, fqn=target_fqn, fields=["entityStatus"])
            if entity:
                self.domain_refs[domain.id] = self._entity_reference(entity)
                yield from self._entity_status_patch(entity, domain.status)

    def _migrate_data_products(self) -> Iterator[Either]:
        for product in self.purview_client.iter_data_products():
            self._discovered("data_products")
            yield from self._guarded(
                f"Data product:{product.name}",
                lambda product=product: self._migrate_data_product(product),
            )

    def _migrate_data_product(self, product: UnifiedDataProduct) -> Iterator[Either]:
        if product.domain not in self.domain_fqns:
            raise ValueError(f"Data product {product.id} references an unknown domain {product.domain}")
        domain_fqn = self.domain_fqns[product.domain]
        # A data product's FQN is its name alone, not nested under its domain, so two Purview
        # products with one name in different domains would land on the same OpenMetadata product.
        product_fqn = fqn.quote_name(product.name)
        if not self._claim_fqn(f"data-product:{product.id}", product_fqn):
            return
        owners, experts = self._resolve_roles(product.contacts, f"data-product:{product.id}")
        experts = self._user_experts(experts, f"data-product:{product.id}")
        attributes = managed_attribute_values(product.managed_attributes)
        if product.type:
            attributes["Purview data product type"] = product.type
        definitions, extension = self._custom_properties(DataProduct, attributes)
        extension = yield from self._define_properties(definitions, extension)
        request = CreateDataProductRequest.model_validate(
            {
                "name": product.name,
                "displayName": product.name,
                "description": product_description(
                    product.description, product.business_use, product.documentation, product.terms_of_use
                ),
                "domains": [domain_fqn],
                "owners": EntityReferenceList(root=owners) if owners else None,
                "experts": [model_str(reference.name) for reference in experts] or None,
                "dataProductType": map_data_product_type(product.type),
                "extension": extension or None,
            }
        )
        yield from self._write_governance(request, DataProduct, product_fqn, expert_references=experts)
        # Each follow-up step fails alone, so a contract or certification problem never keeps the
        # product's assets out of it.
        yield from self._guarded(
            f"Data product status:{product.name}",
            lambda: self._status_patch(DataProduct, product_fqn, product.status),
        )
        if product.endorsed:
            yield from self._guarded(
                f"Data product certification:{product.name}", lambda: self._certify(DataProduct, product_fqn)
            )
        yield from self._guarded(
            f"Data contract:{product.name}", lambda: self._migrate_data_contract(product, product_fqn)
        )
        yield from self._add_product_assets(product, product_fqn)

    def _add_product_assets(self, product: UnifiedDataProduct, product_fqn: str) -> Iterator[Either]:
        references: list[EntityReference] = []
        for relation in self.purview_client.iter_relationships("dataProducts", product.id, "DATAASSET"):
            self._discovered("data_product_memberships")
            try:
                asset = self.purview_client.get_unified_asset(relation.entity_id)
                match = self.asset_matcher.lookup(self._match_unified_asset(asset))
                reference = self._entity_reference(match.entity)
                if all(existing.id != reference.id for existing in references):
                    references.append(reference)
                    self._product_assets.append(
                        (product.domain, product.id, relation.entity_id, self._kept_match(match))
                    )
            except Exception as exc:
                self.report["failed"] += 1
                yield self._error(f"Data product membership:{product.id}:{relation.entity_id}", exc)
        for offset in range(0, len(references), 100):
            batch = references[offset : offset + 100]
            if self._dry_run:
                self.report["planned_data_product_assets"] += len(batch)
                continue
            try:
                result = BulkOperationResult.model_validate(
                    self.metadata.add_assets_to_data_product(name=product_fqn, assets=batch)
                )
            except Exception as exc:
                self.report["failed"] += len(batch)
                yield self._error(f"Data product assets:{product_fqn}:{offset}", exc)
                continue
            yield from self._record_membership_result(product, product_fqn, batch, result)

    def _record_membership_result(
        self,
        product: UnifiedDataProduct,
        product_fqn: str,
        batch: list[EntityReference],
        result: BulkOperationResult,
    ) -> Iterator[Either]:
        for failure in result.failedRequest or []:
            self.report["failed"] += 1
            yield Either(
                left=StackTraceError(
                    name=f"{product_fqn}:{product.id}",
                    error=f"Data-product membership failed with status {failure.status}: {failure.message or 'Unknown error'}",
                    stackTrace=None,
                ),
                right=None,
            )
        passed = (
            result.numberOfRowsPassed.root
            if result.numberOfRowsPassed is not None
            else max(0, len(batch) - len(result.failedRequest or []))
        )
        pending = result.numberOfRowsPendingApproval.root if result.numberOfRowsPendingApproval else 0
        completed = max(0, passed - pending)
        self.report["data_product_assets"] += completed
        self.report["data_product_pending_approval"] += pending
        if completed:
            self.status.updated(f"{product_fqn} ({completed} assets)")
        if pending:
            self.status.warning(product_fqn, f"{pending} data-product memberships are pending approval")

    def _migrate_data_contract(self, product: UnifiedDataProduct, product_fqn: str) -> Iterator[Either]:
        """Terms of use and the access policy become the data product's data contract.

        Purview never enforced these policies, so recording them in a contract loses no enforcement.
        A contract someone already wrote in OpenMetadata is left alone.
        """
        policies = self._optional_call(
            "Data access policies", lambda: self.purview_client.get_data_product_policies(product.id), {}
        )
        terms = [f"- [{link.name or link.url}]({link.url})" for link in product.terms_of_use]
        access, approvers = access_policy_text(policies)
        if not (terms or access):
            return
        if self._dry_run:
            self.report["planned_writes"] += 1
            return
        entity = self.metadata.get_by_name(entity=DataProduct, fqn=product_fqn, fields=[])
        if entity is None:
            return
        name = f"purview_{product.id}"
        existing = self.metadata.get_data_contract_by_entity_id(entity.id, "dataProduct")
        if existing is not None and model_str(existing.name) != name:
            self.status.warning(product_fqn, "Data product already has a data contract; Purview terms were not merged")
            return
        sections = ["## Terms of use\n\n" + "\n".join(terms)] if terms else []
        if access:
            sections.append("## Access policy\n\n" + access)
        request = CreateDataContractRequest.model_validate(
            {
                "name": name,
                "displayName": f"{product.name} (Microsoft Purview)",
                "description": "Terms of use and access policy migrated from Microsoft Purview.",
                "entity": self._entity_reference(entity),
                "termsOfUse": Markdown("\n\n".join(sections)),
                "security": ContractSecurity(policies=[Policy(accessPolicy=access, identities=approvers or None)])
                if access
                else None,
            }
        )
        yield from self._create(request)
