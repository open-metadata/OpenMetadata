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
"""Allowlisted Purview payloads used by the curated-metadata migration."""

from typing import Any

from pydantic import AliasChoices, BaseModel, ConfigDict, Field


class PurviewModel(BaseModel):
    model_config = ConfigDict(extra="ignore", populate_by_name=True)


class Contact(PurviewModel):
    id: str | None = None
    description: str | None = Field(default=None, validation_alias=AliasChoices("description", "info"))
    contact_type: str | None = Field(default=None, alias="contactType")


class ManagedAttribute(PurviewModel):
    name: str
    value: Any = None
    is_required: bool | None = Field(default=None, alias="isRequired")


class ExternalLink(PurviewModel):
    name: str | None = Field(default=None, validation_alias=AliasChoices("name", "displayName"))
    url: str


class CatalogSource(PurviewModel):
    asset_id: str | None = Field(default=None, alias="assetId")
    asset_type: str | None = Field(default=None, alias="assetType")
    fqn: str | None = None


class UnifiedDomain(PurviewModel):
    id: str
    name: str
    description: str | None = None
    parent_id: str | None = Field(default=None, alias="parentId")
    status: str | None = None
    type: str | None = None
    managed_attributes: list[ManagedAttribute] = Field(default_factory=list, alias="managedAttributes")


class UnifiedTerm(PurviewModel):
    id: str
    name: str
    description: str | None = None
    domain: str
    parent_id: str | None = Field(default=None, alias="parentId")
    acronyms: list[str] = Field(default_factory=list)
    resources: list[ExternalLink] = Field(default_factory=list)
    contacts: dict[str, list[Contact]] = Field(default_factory=dict)
    managed_attributes: list[ManagedAttribute] = Field(default_factory=list, alias="managedAttributes")
    status: str | None = None


class UnifiedDataProduct(PurviewModel):
    id: str
    name: str
    description: str | None = None
    domain: str
    business_use: str | None = Field(default=None, alias="businessUse")
    contacts: dict[str, list[Contact]] = Field(default_factory=dict)
    documentation: list[ExternalLink] = Field(default_factory=list)
    terms_of_use: list[ExternalLink] = Field(default_factory=list, alias="termsOfUse")
    managed_attributes: list[ManagedAttribute] = Field(default_factory=list, alias="managedAttributes")
    status: str | None = None
    endorsed: bool = False
    type: str | None = None


class UnifiedAsset(PurviewModel):
    id: str
    name: str
    description: str | None = None
    source: CatalogSource | None = None
    contacts: dict[str, list[Contact]] = Field(default_factory=dict)
    classifications: list[str] = Field(default_factory=list)
    type: str | None = None
    managed_attributes: list[ManagedAttribute] = Field(default_factory=list, alias="managedAttributes")


class Relationship(PurviewModel):
    entity_id: str = Field(alias="entityId")
    relationship_type: str | None = Field(default=None, alias="relationshipType")
    description: str | None = None


class ClassicAttributes(PurviewModel):
    name: str | None = None
    qualified_name: str | None = Field(default=None, alias="qualifiedName")
    description: str | None = None
    user_description: str | None = Field(default=None, alias="userDescription")
    business_attributes: dict[str, Any] = Field(default_factory=dict, alias="businessAttributes")
    custom_attributes: dict[str, Any] = Field(default_factory=dict, alias="customAttributes")
    managed_attributes: dict[str, Any] = Field(default_factory=dict, alias="managedAttributes")
    contacts: dict[str, list[Contact]] = Field(default_factory=dict)
    contact: list[Contact] = Field(default_factory=list)
    labels: list[str] = Field(default_factory=list)
    endorsement: list[str] = Field(default_factory=list)


class ClassicClassification(PurviewModel):
    type_name: str = Field(alias="typeName")


class ClassicTermAssignment(PurviewModel):
    guid: str | None = Field(default=None, validation_alias=AliasChoices("guid", "termGuid"))
    qualified_name: str | None = Field(default=None, alias="qualifiedName")
    display_text: str | None = Field(default=None, alias="displayText")


class ClassicRelatedEntity(PurviewModel):
    guid: str | None = None
    type_name: str | None = Field(default=None, alias="typeName")


class ClassicRelationships(PurviewModel):
    """The relationships a bulk read returns; Purview puts term assignments here, not on the entity."""

    meanings: list[ClassicTermAssignment] = Field(default_factory=list)
    # Snowflake, Oracle and BigQuery tables, and some views, name their column relation differently.
    columns: list[ClassicRelatedEntity] = Field(
        default_factory=list, validation_alias=AliasChoices("columns", "table_columns", "view_columns")
    )


class ClassicEntity(PurviewModel):
    guid: str
    type_name: str = Field(alias="typeName")
    attributes: ClassicAttributes
    classifications: list[ClassicClassification] = Field(default_factory=list)
    labels: list[str] = Field(default_factory=list)
    endorsement: list[str] = Field(default_factory=list)
    meanings: list[ClassicTermAssignment] = Field(default_factory=list)
    relationships: ClassicRelationships = Field(default_factory=ClassicRelationships, alias="relationshipAttributes")
    business_attributes: dict[str, Any] = Field(default_factory=dict, alias="businessAttributes")
    custom_attributes: dict[str, Any] = Field(default_factory=dict, alias="customAttributes")
    managed_attributes: dict[str, Any] = Field(default_factory=dict, alias="managedAttributes")
    contacts: dict[str, list[Contact]] = Field(default_factory=dict)
    contact: list[Contact] = Field(default_factory=list)

    @property
    def term_assignments(self) -> list[ClassicTermAssignment]:
        """Assigned glossary terms, wherever the response put them, each term once."""
        assignments = {}
        for assignment in [*self.meanings, *self.relationships.meanings]:
            assignments.setdefault(assignment.guid or assignment.display_text, assignment)
        return list(assignments.values())

    @property
    def column_guids(self) -> list[str]:
        return [column.guid for column in self.relationships.columns if column.guid]


class GlossaryAnchor(PurviewModel):
    glossary_guid: str | None = Field(default=None, alias="glossaryGuid")


class ClassicRelationship(PurviewModel):
    term_guid: str | None = Field(default=None, alias="termGuid")
    guid: str | None = None
    display_text: str | None = Field(default=None, alias="displayText")

    @property
    def target_id(self) -> str | None:
        return self.term_guid or self.guid


class ClassicTerm(PurviewModel):
    guid: str
    name: str
    qualified_name: str | None = Field(default=None, alias="qualifiedName")
    long_description: str | None = Field(default=None, alias="longDescription")
    short_description: str | None = Field(default=None, alias="shortDescription")
    anchor: GlossaryAnchor | None = None
    synonyms: list[ClassicRelationship] = Field(default_factory=list)
    antonyms: list[ClassicRelationship] = Field(default_factory=list)
    related_terms: list[ClassicRelationship] = Field(default_factory=list, alias="relatedTerms")
    see_also: list[ClassicRelationship] = Field(default_factory=list, alias="seeAlso")
    preferred_terms: list[ClassicRelationship] = Field(default_factory=list, alias="preferredTerms")
    replacement_terms: list[ClassicRelationship] = Field(default_factory=list, alias="replacementTerms")
    valid_values: list[ClassicRelationship] = Field(default_factory=list, alias="validValues")
    translated_terms: list[ClassicRelationship] = Field(default_factory=list, alias="translatedTerms")
    is_a: list[ClassicRelationship] = Field(default_factory=list, alias="isA")
    classifies: list[ClassicRelationship] = Field(default_factory=list)
    status: str | None = None
    abbreviation: str | None = None
    nick_name: str | None = Field(default=None, alias="nickName")
    examples: list[str] = Field(default_factory=list)
    usage: str | None = None
    categories: list[dict[str, str]] = Field(default_factory=list)
    resources: list[ExternalLink] = Field(default_factory=list)
    attributes: dict[str, dict[str, Any]] = Field(default_factory=dict)
    custom_attributes: dict[str, Any] = Field(default_factory=dict, alias="customAttributes")
    contacts: dict[str, list[Contact]] = Field(default_factory=dict)
    contact: list[Contact] = Field(default_factory=list)


class ClassicCategory(PurviewModel):
    guid: str
    name: str | None = None
    display_name: str | None = Field(default=None, alias="displayName")
    short_description: str | None = Field(default=None, alias="shortDescription")
    long_description: str | None = Field(default=None, alias="longDescription")
    anchor: GlossaryAnchor | None = None
    parent_category: dict[str, str] | None = Field(default=None, alias="parentCategory")
    terms: list[dict[str, str]] = Field(default_factory=list)
    contacts: dict[str, list[Contact]] = Field(default_factory=dict)
    contact: list[Contact] = Field(default_factory=list)


class ClassicGlossary(PurviewModel):
    guid: str
    name: str
    qualified_name: str | None = Field(default=None, alias="qualifiedName")
    long_description: str | None = Field(default=None, alias="longDescription")
    short_description: str | None = Field(default=None, alias="shortDescription")
    terms: list[dict[str, str]] = Field(default_factory=list)
    categories: list[dict[str, str]] = Field(default_factory=list)
    custom_attributes: dict[str, Any] = Field(default_factory=dict, alias="customAttributes")
    contacts: dict[str, list[Contact]] = Field(default_factory=dict)
    contact: list[Contact] = Field(default_factory=list)


class CriticalDataElement(PurviewModel):
    id: str
    name: str
    description: str | None = None
    domain: str
    data_type: str | None = Field(default=None, alias="dataType")
    status: str | None = None
    contacts: dict[str, list[Contact]] = Field(default_factory=dict)
    managed_attributes: list[ManagedAttribute] = Field(default_factory=list, alias="managedAttributes")


class DataColumnSource(PurviewModel):
    asset_id: str | None = Field(default=None, alias="assetId")
    column_id: str | None = Field(default=None, alias="columnId")


class DataColumn(PurviewModel):
    id: str
    name: str
    source: DataColumnSource | None = None


class QualityColumn(PurviewModel):
    value: str
    type: str | None = None


class QualityTypeProperties(PurviewModel):
    column: QualityColumn | None = None
    columns: list[QualityColumn] = Field(default_factory=list)
    condition: str | None = None
    empty_criteria: str | None = Field(default=None, alias="emptyCriteria")
    filter_criteria: str | None = Field(default=None, alias="filterCriteria")
    pattern: str | None = None

    @property
    def column_names(self) -> list[str]:
        names = [self.column.value] if self.column else []
        return list(dict.fromkeys([*names, *(column.value for column in self.columns)]))


class QualityRule(PurviewModel):
    id: str
    name: str | None = None
    description: str | None = None
    type: str
    status: str | None = None
    dimension: str | None = None
    type_properties: QualityTypeProperties = Field(default_factory=QualityTypeProperties, alias="typeProperties")
