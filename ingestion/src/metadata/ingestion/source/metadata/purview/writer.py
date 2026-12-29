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
"""SDK writes shared by every Purview migration step: creates, patches, definitions and reporting."""

import json
import time
import traceback
from collections import Counter
from collections.abc import Callable, Generator, Iterable, Iterator
from typing import TYPE_CHECKING, Any

from metadata.generated.schema.api.classification.createClassification import CreateClassificationRequest
from metadata.generated.schema.api.classification.createTag import CreateTagRequest
from metadata.generated.schema.api.data.createCustomProperty import CreateCustomPropertyRequest
from metadata.generated.schema.entity.data.glossaryTerm import GlossaryTerm
from metadata.generated.schema.entity.data.table import Table
from metadata.generated.schema.entity.services.connections.metadata.purviewConnection import PurviewConnection
from metadata.generated.schema.type.assetCertification import AssetCertification
from metadata.generated.schema.type.basic import Timestamp
from metadata.generated.schema.type.customProperties.enumConfig import EnumConfig
from metadata.generated.schema.type.customProperty import CustomPropertyConfig, EntityTypes, Format
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.generated.schema.type.tagLabel import LabelType, State, TagFQN, TagLabel, TagSource
from metadata.ingestion.api.models import Either, StackTraceError
from metadata.ingestion.api.status import Status
from metadata.ingestion.models.custom_properties import CustomPropertyDataTypes, OMetaCustomProperties
from metadata.ingestion.models.ometa_classification import OMetaTagAndClassification
from metadata.ingestion.models.patch_request import (
    ALLOWED_COMMON_PATCH_FIELDS,
    ARRAY_ENTITY_FIELDS,
    RESTRICT_UPDATE_LIST,
)
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.ometa.utils import model_str
from metadata.ingestion.source.metadata.purview.asset_mapper import (
    AssetMatch,
    AssetMatcher,
)
from metadata.ingestion.source.metadata.purview.client import PurviewApiError
from metadata.ingestion.source.metadata.purview.identity import IdentityResolver
from metadata.ingestion.source.metadata.purview.models import (
    ClassicAttributes,
    Contact,
)
from metadata.ingestion.source.metadata.purview.utils import (
    CONFLICTING,
    DATE_FORMAT,
    EXPERTS_PROPERTY,
    AttributeType,
    custom_property_name,
    expert_value,
    map_status,
    normalize_attribute_value,
    tag_label,
    typed_attribute_value,
)
from metadata.utils.constants import ENTITY_REFERENCE_TYPE_MAP
from metadata.utils.lru_cache import LRUCache

MAX_CUSTOM_PROPERTIES = 1000
# Column lists read for lineage and data quality, kept for the tables touched most recently.
MAX_CACHED_TABLES = 1000
# What later steps read from a matched asset; the rest of the fetched entity is let go.
KEPT_MATCH_FIELDS = ("id", "name", "fullyQualifiedName", "serviceType")
TEXT_PROPERTY_TYPES = frozenset({"string", "markdown"})
# The shared sink allowlist plus the governance fields this migration curates. Kept here so
# Purview patching does not widen what every other connector may patch.
PURVIEW_PATCH_FIELDS = {
    **ALLOWED_COMMON_PATCH_FIELDS,
    "certification": True,
    "dataProductType": True,
    "domains": True,
    "experts": True,
    "synonyms": True,
    "relatedTerms": True,
    "references": True,
}
# Purview endorsement is a yes/no flag; it lands on the seeded certification classification's top tier.
# The server validates the tag against the certification settings and stamps the validity window.
ENDORSED_CERTIFICATION = "Certification.Gold"


def has_description(value: Any) -> bool:
    return value is not None and bool(model_str(value).strip())


def as_text(value: Any) -> str:
    """A value for a text property: strings as they are, anything else as JSON."""
    if isinstance(value, str):
        return value
    return json.dumps(value, ensure_ascii=False, sort_keys=True, default=str)


def record_name(record: Any) -> str:
    """The name a create is reported under."""
    if isinstance(record, OMetaCustomProperties):
        return f"{record.entity_type.__name__}.{record.createCustomPropertyRequest.name.root}"
    if isinstance(record, OMetaTagAndClassification):
        return f"{model_str(record.classification_request.name)}.{model_str(record.tag_request.name)}"
    return f"{type(record).__name__}:{model_str(record.name)}"


class PurviewWriter:
    """Writes through the OpenMetadata SDK and reports each item's outcome; mixed into PurviewSource."""

    # Run state, set up by PurviewSource._init_run_state and shared by every migration step.
    metadata: OpenMetadata
    service_connection: PurviewConnection
    purview_client: Any
    asset_matcher: AssetMatcher
    identity_resolver: IdentityResolver
    report: Counter[str]
    domain_fqns: dict[str, str]
    domain_refs: dict[str, EntityReference]
    unified_term_fqns: dict[str, str]
    classic_term_fqns: dict[str, str]
    classic_matches: dict[str, AssetMatch]
    status: Status
    _defined_properties: dict[tuple[str, str], str]
    _defined_tags: set[str]
    _failed_tags: set[str]
    _created_governance: set[str]
    _claimed_fqns: dict[str, str]
    _unavailable: set[str]
    _unmapped_roles: set[str]
    _attribute_types: dict[str, AttributeType]
    _process_types: tuple[set[str], set[str]] | None
    _product_assets: list[tuple[str, str, str, AssetMatch]]
    _columns: LRUCache[list[Any]]

    if TYPE_CHECKING:
        # Defined by sibling steps (assets.py, glossaries.py) that PurviewSource mixes in alongside this one.
        def _match_unified_asset(self, asset: Any) -> AssetMatch: ...

        def _asset_patch(
            self,
            match: AssetMatch,
            description: str | None,
            owners: list[EntityReference],
            experts: list[EntityReference],
            tags: list[TagLabel],
            attributes: dict[str, Any],
        ) -> Iterator[Either]: ...

        def _write_term_curation(
            self,
            requests: dict[str, Any],
            key: str,
            term_fqn: str,
            relations: list[tuple[str, str]],
            synonyms: list[str],
        ) -> Iterator[Either]: ...

    @property
    def _dry_run(self) -> bool:
        return self.service_connection.dryRun is not False

    def _includes(self, switch: str) -> bool:
        """Whether the connection's include switch, such as includeOwners, lets that metadata through."""
        return getattr(self.service_connection, switch) is not False

    def _resolve_roles(
        self, contacts: dict[str, list[Contact]], context: str
    ) -> tuple[list[EntityReference], list[EntityReference]]:
        """Owners and experts for one item, or none when the run leaves owners out."""
        if not self._includes("includeOwners"):
            return [], []
        return self.identity_resolver.resolve_roles(contacts, context)

    def _guarded(self, name: str, operation: Callable[[], Iterable[Either]]) -> Iterator[Either]:
        try:
            yield from operation()
        except Exception as exc:
            self.report["failed"] += 1
            yield self._error(name, exc)

    def _plane(self, name: str, operation: Callable[[], Iterable[Either]]) -> Iterator[Either]:
        """Run one Purview API plane; skip it with one warning if this identity cannot reach it."""

        def run() -> Iterator[Either]:
            try:
                yield from operation()
            except PurviewApiError as exc:
                if not exc.unavailable:
                    raise
                self._mark_unavailable(name, exc)

        yield from self._guarded(name, run)

    def _optional_call(self, plane: str, call: Callable[[], Any], default: Any) -> Any:
        """One read in a plane: a 404 means nothing to migrate, 401 or 403 marks the plane unavailable."""
        if plane in self._unavailable:
            return default
        try:
            return call()
        except PurviewApiError as exc:
            if exc.status_code == 404:
                return default
            if not exc.unavailable:
                raise
            self._mark_unavailable(plane, exc)
            return default

    def _mark_unavailable(self, plane: str, exc: PurviewApiError) -> None:
        if plane not in self._unavailable:
            self._unavailable.add(plane)
            self.report["unavailable_planes"] += 1
            self.status.warning(
                plane, f"Not available to this Purview identity (HTTP {exc.status_code}); that part was skipped"
            )

    def _create(self, record: Any) -> Generator[Either, None, bool]:
        """Create or update one definition through the SDK, reporting a failure for that item only.

        Writing here instead of through the sink keeps each create ordered before the writes that
        reference it, so no barrier is needed, and gives every write the same error reporting.
        Returns whether the write went through, or would have in a dry run.
        """
        if self._dry_run:
            self.report["planned_writes"] += 1
            return True
        name = record_name(record)
        try:
            self._send(record)
        except Exception as exc:
            self.report["failed"] += 1
            yield self._error(name, exc)
            return False
        self.report["created"] += 1
        self.status.scanned(name)
        return True

    def _define_properties(
        self, definitions: list[OMetaCustomProperties], extension: dict[str, Any]
    ) -> Generator[Either, None, dict[str, Any]]:
        """Create the property definitions one item needs, and return the extension values that can be written.

        OpenMetadata rejects a whole patch or create that carries a value with no definition, so a
        failed definition drops its value instead of taking the item's other metadata down with it.
        It is also forgotten, so the next item that carries it tries to define it again.
        """
        writable = dict(extension)
        for definition in definitions:
            created = yield from self._create(definition)
            if not created:
                name = model_str(definition.createCustomPropertyRequest.name)
                self._defined_properties.pop((definition.entity_type.__name__, name), None)
                writable.pop(name, None)
        return writable

    def _send(self, record: Any) -> None:
        if isinstance(record, OMetaCustomProperties):
            self.metadata.create_or_update_custom_property(record)
        elif isinstance(record, OMetaTagAndClassification):
            self.metadata.create_or_update(record.classification_request)
            self.metadata.create_or_update(record.tag_request)
        else:
            self.metadata.create_or_update(record)

    def _patch(self, source: Any, destination: Any, name: str) -> Iterator[Either]:
        """Patch an existing entity through the SDK with the Purview field allowlist.

        The generic sink patches with the shared ingestion allowlist, which leaves out the
        governance fields this migration curates. Patching here keeps that allowlist untouched.
        """
        if self._dry_run:
            self.report["planned_writes"] += 1
            return
        try:
            self.metadata.patch(
                entity=type(source),
                source=source,
                destination=destination,
                allowed_fields=PURVIEW_PATCH_FIELDS,
                restrict_update_fields=RESTRICT_UPDATE_LIST,
                array_entity_fields=ARRAY_ENTITY_FIELDS,
                override_metadata=True,
                skip_on_failure=False,
            )
        except Exception as exc:
            self.report["failed"] += 1
            yield self._error(name, exc)
            return
        self.report["patched"] += 1
        self.status.scanned(name)

    def _invalid_record(self, key: str, reason: str) -> None:
        """A record Purview returned in a shape the migration cannot read; the rest still migrate."""
        self.report["invalid_records"] += 1
        self.status.warning(key, reason)

    def _claim_fqn(self, key: str, target_fqn: str) -> bool:
        """Reserve a OpenMetadata FQN for one Purview item; a second item that would land on it is reported.

        OpenMetadata compares names case-insensitively, so two Purview terms differing only in case, or
        sharing a name under one parent, would otherwise overwrite each other.
        """
        owner = self._claimed_fqns.setdefault(target_fqn.casefold(), key)
        if owner != key:
            self.report["duplicate_names"] += 1
            self.status.warning(key, f"{target_fqn} is already taken by {owner} in this run; skipped")
        return owner == key

    def _skip_orphan(self, key: str, reason: str) -> None:
        """Report an item whose place in a Purview hierarchy is unknown; the rest still migrate."""
        self.report["skipped_orphans"] += 1
        self.status.warning(key, reason)

    def _discovered(self, category: str) -> None:
        self.report[category] += 1
        self.status.increment_record_count()

    def _custom_properties(
        self, entity_type: type[Any], attributes: dict[str, Any]
    ) -> tuple[list[OMetaCustomProperties], dict[str, Any]]:
        """Property definitions to create first, and the extension values for one item.

        A property's type is fixed by the first value seen in a run. A later value of another type
        is written as text when the property is text, and otherwise left out with a warning, since
        the server would reject the item's whole patch for it.
        """
        definitions: list[OMetaCustomProperties] = []
        extension: dict[str, Any] = {}
        if not self._includes("includeCustomProperties"):
            return definitions, extension
        for source_name, value in attributes.items():
            if value is None:
                continue
            if value is CONFLICTING:
                self._skip_attribute(source_name, "Purview holds different values for it in different places")
                continue
            name = custom_property_name(source_name)
            data_type, normalized, config = self._attribute_value(source_name, value)
            key = (entity_type.__name__, name)
            defined = self._defined_properties.get(key)
            if defined is None:
                if len(self._defined_properties) >= MAX_CUSTOM_PROPERTIES:
                    self._skip_attribute(source_name, f"the run already defines {MAX_CUSTOM_PROPERTIES} properties")
                    continue
                self._defined_properties[key] = data_type
                if not self._dry_run:
                    definitions.append(self._property_definition(entity_type, name, source_name, data_type, config))
            elif not self._fits(defined, data_type):
                if defined not in TEXT_PROPERTY_TYPES:
                    self._skip_attribute(source_name, f"its property holds {defined} values, not {data_type}")
                    continue
                normalized = as_text(normalized)
            extension[name] = normalized
        return definitions, extension

    def _experts_property(
        self, entity_type: type[Any], experts: list[EntityReference]
    ) -> tuple[list[OMetaCustomProperties], dict[str, Any]]:
        """The experts property to define first, and its value for one item.

        Experts follow the owners switch, not the custom properties one: they are people, and
        _resolve_roles already returns none when owners are left out.
        """
        if not experts:
            return [], {}
        definitions: list[OMetaCustomProperties] = []
        key = (entity_type.__name__, EXPERTS_PROPERTY)
        if key not in self._defined_properties:
            self._defined_properties[key] = CustomPropertyDataTypes.ENTITY_REFERENCE_LIST.value
            if not self._dry_run:
                definitions.append(
                    OMetaCustomProperties(
                        entity_type=entity_type,
                        createCustomPropertyRequest=CreateCustomPropertyRequest.model_validate(
                            {
                                "name": EXPERTS_PROPERTY,
                                "displayName": "Experts",
                                "description": "People Microsoft Purview lists as experts: who to ask about this data.",
                                "propertyType": self.metadata.get_property_type_ref(
                                    CustomPropertyDataTypes.ENTITY_REFERENCE_LIST
                                ),
                                "customPropertyConfig": CustomPropertyConfig(config=EntityTypes(root=["user", "team"])),
                            }
                        ),
                    )
                )
        return definitions, {EXPERTS_PROPERTY: [expert_value(reference) for reference in experts]}

    def _property_definition(
        self, entity_type: type[Any], name: str, source_name: str, data_type: str, config: Any
    ) -> OMetaCustomProperties:
        return OMetaCustomProperties(
            entity_type=entity_type,
            createCustomPropertyRequest=CreateCustomPropertyRequest.model_validate(
                {
                    "name": name,
                    "displayName": source_name,
                    "description": f"Imported from Microsoft Purview attribute {source_name}",
                    "propertyType": self.metadata.get_property_type_ref(CustomPropertyDataTypes(data_type)),
                    "customPropertyConfig": config,
                }
            ),
        )

    @staticmethod
    def _fits(defined: str, data_type: str) -> bool:
        return defined == data_type or (defined == "number" and data_type == "integer")

    def _skip_attribute(self, source_name: str, reason: str) -> None:
        self.report["manual_review"] += 1
        self.status.warning(f"attribute:{source_name}", f"Value was not migrated: {reason}")

    def _attribute_value(self, source_name: str, value: Any) -> tuple[str, Any, CustomPropertyConfig | None]:
        """Type a value from its Atlas typedef when there is one, otherwise infer the type from the value."""
        attribute_type = self._attribute_types.get(source_name)
        if attribute_type is not None:
            try:
                typed = typed_attribute_value(value, attribute_type)
            except ValueError as exc:
                self.status.warning(
                    f"attribute:{source_name}", f"Value does not fit its Purview type; kept as text: {exc}"
                )
            else:
                return attribute_type.data_type, typed, self._property_config(attribute_type)
        data_type, normalized = normalize_attribute_value(value)
        return data_type, normalized, None

    @staticmethod
    def _property_config(attribute_type: AttributeType) -> CustomPropertyConfig | None:
        if attribute_type.data_type == "enum":
            return CustomPropertyConfig(
                config=EnumConfig(values=list(attribute_type.choices), multiSelect=attribute_type.multi_select)
            )
        if attribute_type.data_type == "date-cp":
            return CustomPropertyConfig(config=Format(DATE_FORMAT))
        return None

    def _tag_labels(self, names: Iterable[str], description: str) -> Generator[Either, None, list[TagLabel]]:
        """Labels for the named tags, defining each the first time it is seen.

        A tag whose create failed is reported once and left off every item that carries it, so their
        other curation still lands.
        """
        classification = self.service_connection.classificationName or "Purview"
        labels = []
        for name in dict.fromkeys(names):
            if name not in self._defined_tags:
                self._defined_tags.add(name)
                if not (yield from self._create(self._tag_definition(name, description))):
                    self._failed_tags.add(name)
            if name not in self._failed_tags:
                labels.append(tag_label(classification, name))
        return labels

    def _tag_definition(self, name: str, description: str) -> OMetaTagAndClassification:
        classification = self.service_connection.classificationName or "Purview"
        return OMetaTagAndClassification(
            classification_request=CreateClassificationRequest.model_validate(
                {
                    "name": classification,
                    "description": "Curated classifications and labels migrated from Microsoft Purview",
                    "mutuallyExclusive": False,
                }
            ),
            tag_request=CreateTagRequest.model_validate(
                {"name": name, "classification": classification, "description": description}
            ),
        )

    def _status_patch(self, entity_type: type[Any], target_fqn: str, status: str | None) -> Iterator[Either]:
        if not map_status(status):
            return
        if entity_type is GlossaryTerm:
            self._review_term_status(target_fqn, status)
            return
        if self._dry_run:
            self.report["planned_writes"] += 1
            return
        entity = self.metadata.get_by_name(entity=entity_type, fqn=target_fqn, fields=["entityStatus"])
        if entity:
            yield from self._entity_status_patch(entity, status)

    def _review_term_status(self, term_fqn: str, status: str | None) -> None:
        """Report a Purview term status that differs from the term's status in OpenMetadata.

        OpenMetadata's glossary approval workflow owns a term's lifecycle and rejects a direct status
        patch, so the status is left for a person to set through that workflow.
        """
        mapped = map_status(status)
        term = self.metadata.get_by_name(entity=GlossaryTerm, fqn=term_fqn, fields=["entityStatus"])
        current = getattr(term, "entityStatus", None)
        if mapped != getattr(current, "value", current):
            self.report["manual_review"] += 1
            self.status.warning(
                term_fqn,
                f"Purview status {status} was not applied: OpenMetadata's glossary approval workflow owns term status",
            )

    def _certify(self, entity_type: type[Any], target_fqn: str) -> Iterator[Either]:
        """Certify a Purview-endorsed entity, leaving a certification someone already set in OpenMetadata.

        A separate patch, so a certification the server refuses (no certification classification
        configured, or a different one) fails alone instead of taking the curation patch with it.
        """
        if self._dry_run:
            self.report["planned_writes"] += 1
            return
        entity = self.metadata.get_by_name(entity=entity_type, fqn=target_fqn, fields=["certification"])
        if entity is None or (entity.certification is not None and not self.service_connection.overwriteMetadata):
            return
        destination = entity.model_copy(deep=True)
        # The server replaces both dates with its configured validity window.
        now = int(time.time() * 1000)
        destination.certification = AssetCertification(
            tagLabel=TagLabel(
                tagFQN=TagFQN(ENDORSED_CERTIFICATION),
                source=TagSource.Classification,
                labelType=LabelType.Manual,
                state=State.Confirmed,
            ),
            appliedDate=Timestamp(now),
            expiryDate=Timestamp(now),
        )
        yield from self._patch(entity, destination, f"{target_fqn} certification")

    def _entity_status_patch(self, entity: Any, status: str | None) -> Iterator[Either]:
        """Set the Purview status on an item this run created, or on any item when overwriting.

        The server gives every new item its initial status, so a status alone does not say someone chose it.
        """
        mapped = map_status(status)
        if not mapped or self._dry_run or not hasattr(entity, "entityStatus"):
            return
        created = model_str(entity.fullyQualifiedName) in self._created_governance
        if entity.entityStatus and not created and not self.service_connection.overwriteMetadata:
            return
        destination = entity.model_copy(deep=True)
        destination.entityStatus = mapped
        if destination != entity:
            yield from self._patch(entity, destination, model_str(entity.fullyQualifiedName))

    def _user_experts(self, experts: list[EntityReference], context: str) -> list[EntityReference]:
        users = []
        for expert in experts:
            if model_str(expert.type) == "user":
                users.append(expert)
            else:
                self.status.warning(context, f"Expert {expert.name} is not a user and was not assigned")
        return users

    def _table_columns(self, table_fqn: str) -> list[Any]:
        if table_fqn not in self._columns:
            table = self.metadata.get_by_name(entity=Table, fqn=table_fqn, fields=["columns"])
            self._columns.put(table_fqn, table.columns if table else [])
        return self._columns.get(table_fqn)

    @staticmethod
    def _kept_match(match: AssetMatch) -> AssetMatch:
        """A match small enough to hold for the whole run: lineage and data quality read only these fields.

        The looked-up entity carries owners, tags and extensions, which on a large tenant add up.
        """
        entity = match.entity
        kept = {field: getattr(entity, field) for field in KEPT_MATCH_FIELDS if field in type(entity).model_fields}
        return AssetMatch(
            entity_type=match.entity_type,
            fqn=match.fqn,
            column_name=match.column_name,
            entity=type(entity).model_construct(**kept),
        )

    @staticmethod
    def _entity_reference(entity: Any) -> EntityReference:
        return EntityReference(
            id=entity.id,
            type=ENTITY_REFERENCE_TYPE_MAP[type(entity).__name__],
            name=model_str(entity.name),
            fullyQualifiedName=model_str(entity.fullyQualifiedName),
            displayName=entity.displayName,
        )

    @staticmethod
    def _glossary_label(term_fqn: str) -> TagLabel:
        return TagLabel(
            tagFQN=TagFQN(term_fqn), source=TagSource.Glossary, labelType=LabelType.Manual, state=State.Confirmed
        )

    @staticmethod
    def _classic_contacts(entity: Any) -> dict[str, list[Contact]]:
        # A glossary term's `attributes` holds its term-template values, not Atlas attributes.
        attributes = getattr(entity, "attributes", None)
        if not isinstance(attributes, ClassicAttributes):
            attributes = None
        contacts = {**(attributes.contacts if attributes else {}), **entity.contacts}
        for contact in [*(attributes.contact if attributes else []), *entity.contact]:
            role = (contact.contact_type or "owner").casefold()
            contacts.setdefault(role, []).append(contact)
        return contacts

    @staticmethod
    def _error(name: str, exc: Exception) -> Either:
        return Either(
            left=StackTraceError(
                name=name,
                error=f"Purview migration item failed: {exc}",
                stackTrace="".join(traceback.format_exception(exc)),
            ),
            right=None,
        )
