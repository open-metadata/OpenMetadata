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
"""Resolution of Purview contacts to identities already provisioned by SCIM."""

import re
from collections.abc import Callable, Iterable
from typing import Any

from metadata.generated.schema.entity.teams.team import Team, TeamType
from metadata.generated.schema.entity.teams.user import User
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.ometa.utils import model_str
from metadata.ingestion.source.metadata.purview.models import Contact
from metadata.utils.constants import ENTITY_REFERENCE_TYPE_MAP

EMAIL_OR_UPN = re.compile(r"^[^\s@]+@[^\s@]+\.[^\s@]+$")
OWNER_ROLES = {"owner", "steward", "datasteward", "data-steward", "data_steward"}
EXPERT_ROLES = {"expert"}


class IdentityResolver:
    def __init__(
        self,
        metadata: OpenMetadata,
        identity_limit: int,
        warning: Callable[[str, str], None],
    ) -> None:
        self.metadata = metadata
        self.identity_limit = identity_limit
        self.warning = warning
        self._external_ids: dict[str, list[EntityReference]] = {}
        self._emails: dict[str, list[EntityReference]] = {}
        self._loaded = False
        self._inventory_error: str | None = None

    def resolve(self, contact: Contact, context: str) -> EntityReference | None:
        self._load()
        if self._inventory_error:
            return None
        candidates = self._external_ids.get(contact.id.casefold(), []) if contact.id else []
        if len(candidates) == 1:
            return candidates[0]
        if len(candidates) > 1:
            self.warning(context, f"Multiple OpenMetadata identities have SCIM externalId {contact.id}")
            return None
        if contact.description and EMAIL_OR_UPN.fullmatch(contact.description):
            candidates = self._emails.get(contact.description.casefold(), [])
            if len(candidates) == 1:
                return candidates[0]
            if len(candidates) > 1:
                self.warning(context, f"Multiple OpenMetadata identities match {contact.description}")
                return None
        self.warning(context, "No existing SCIM identity matched the Purview contact; no identity was created")
        return None

    def resolve_roles(
        self,
        contacts: dict[str, list[Contact]],
        context: str,
    ) -> tuple[list[EntityReference], list[EntityReference]]:
        owners: dict[str, EntityReference] = {}
        experts: dict[str, EntityReference] = {}
        for role, role_contacts in contacts.items():
            if role.casefold() not in OWNER_ROLES | EXPERT_ROLES:
                continue
            for contact in role_contacts:
                reference = self.resolve(contact, f"{context}:{role}:{contact.id or contact.description}")
                if reference is None:
                    continue
                if role.casefold() in OWNER_ROLES:
                    owners[str(reference.id)] = reference
                if role.casefold() in EXPERT_ROLES:
                    experts[str(reference.id)] = reference
        return list(owners.values()), list(experts.values())

    def _load(self) -> None:
        """Index OpenMetadata's users and groups once per run.

        If the inventory cannot be read in full (too large for identityLimit, or the listing fails),
        no contact is resolved for the rest of the run: owners from a partial inventory could be
        wrong. That is warned once, and everything else about each item still migrates.
        """
        if self._loaded:
            return
        self._loaded = True
        try:
            self._index_identities()
        except Exception as exc:
            self._external_ids.clear()
            self._emails.clear()
            self._inventory_error = str(exc)
            self.warning(
                "identities", f"OpenMetadata users and teams could not be indexed, so no owners were assigned: {exc}"
            )

    def _index_identities(self) -> None:
        count = 0
        for entity_type in (User, Team):
            fields = (
                ["externalId", "email", "scimUserName"] if entity_type is User else ["externalId", "email", "teamType"]
            )
            for identity in self.metadata.list_all_entities(entity=entity_type, fields=fields, limit=1000):
                count += 1
                if count > self.identity_limit:
                    raise ValueError(f"Identity inventory exceeds configured identityLimit={self.identity_limit}")
                if entity_type is Team and identity.teamType != TeamType.Group:
                    continue
                reference = self._reference(identity, entity_type)
                self._index(self._external_ids, identity.externalId, reference)
                self._index(self._emails, identity.email, reference)
                if entity_type is User:
                    self._index(self._emails, identity.scimUserName, reference)

    @staticmethod
    def _index(index: dict[str, list[EntityReference]], key: Any, reference: EntityReference) -> None:
        if key:
            references = index.setdefault(model_str(key).casefold(), [])
            if all(str(existing.id) != str(reference.id) for existing in references):
                references.append(reference)

    @staticmethod
    def _reference(identity: Any, entity_type: type[Any]) -> EntityReference:
        return EntityReference(
            id=identity.id,
            type=ENTITY_REFERENCE_TYPE_MAP[entity_type.__name__],
            name=model_str(identity.name),
            fullyQualifiedName=model_str(identity.fullyQualifiedName) if identity.fullyQualifiedName else None,
            displayName=identity.displayName,
        )


def merge_references(*groups: Iterable[EntityReference] | None) -> list[EntityReference]:
    merged: dict[str, EntityReference] = {}
    for group in groups:
        for reference in group or []:
            merged[str(reference.id)] = reference
    return list(merged.values())
