/*
 *  Copyright 2026 Collate.
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
/**
 * This schema defines te Glossary term entities.
 */
export interface GlossaryTerm {
    /**
     * Change that lead to this version of the entity.
     */
    changeDescription?: ChangeDescription;
    /**
     * Other glossary terms that are children of this glossary term.
     */
    children?: EntityReference[];
    /**
     * Count of immediate children glossary terms.
     */
    childrenCount?: number;
    /**
     * Optional mappings to external concepts (e.g., SKOS alignments).
     */
    conceptMappings?: ConceptMapping[];
    /**
     * Reference to the data contract for this entity.
     */
    dataContract?: EntityReference;
    /**
     * List of data products this entity is part of.
     */
    dataProducts?: EntityReference[];
    /**
     * When `true` indicates the entity has been soft deleted.
     */
    deleted?: boolean;
    /**
     * Description of the glossary term.
     */
    description: string;
    /**
     * System glossary can't be deleted. Use this flag to disable them.
     */
    disabled?: boolean;
    /**
     * Display Name that identifies this glossary.
     */
    displayName?: string;
    /**
     * Domains the Glossary Term belongs to. When not set, the Glossary TErm inherits the domain
     * from the Glossary it belongs to.
     */
    domains?: EntityReference[];
    /**
     * Read-only. Every property the term has, declared by the glossary, an ancestor or the term
     * itself, with the values the term stores. Computed on read when `fields` asks for it.
     */
    effectiveProperties?: EffectiveGlossaryTermProperty[];
    /**
     * Approval status of the glossary term.
     */
    entityStatus?: EntityStatus;
    /**
     * Entity extension data with custom attributes added to the entity.
     */
    extension?: any;
    /**
     * A unique name that identifies a glossary term. It captures name hierarchy of glossary of
     * terms in the form of `glossaryName.parentTerm.childTerm`.
     */
    fullyQualifiedName?: string;
    /**
     * Glossary that this term belongs to.
     */
    glossary: EntityReference;
    /**
     * Link to the resource corresponding to this entity.
     */
    href?: string;
    /**
     * Unique identifier of a glossary term instance.
     */
    id: string;
    /**
     * Bot user that performed the action on behalf of the actual user.
     */
    impersonatedBy?: string;
    /**
     * Change that lead to this version of the entity.
     */
    incrementalChangeDescription?: ChangeDescription;
    /**
     * Canonical IRI of this term in its source ontology (e.g.,
     * `http://example.com/ontology/hcp#HealthcareProvider`). Preserves identity across ontology
     * import/export round-trips and is used as the RDF subject when present. Empty for terms
     * not sourced from an external ontology.
     */
    iri?: string;
    /**
     * Glossary terms that are children of this term are mutually exclusive. When mutually
     * exclusive is `true` only one term can be used to label an entity from this group. When
     * mutually exclusive is `false`, multiple terms from this group can be used to label an
     * entity.
     */
    mutuallyExclusive?: boolean;
    /**
     * Preferred name for the glossary term.
     */
    name: string;
    /**
     * Owners of this glossary term.
     */
    owners?: EntityReference[];
    /**
     * Parent glossary term that this term is child of. When `null` this term is the root term
     * of the glossary.
     */
    parent?: EntityReference;
    /**
     * Typed properties this term declares. Inheritable ones apply to every term below it.
     */
    propertyDefinitions?: GlossaryTermProperty[];
    /**
     * Values this term stores, keyed by the name of a property the term has. A term stores only
     * its own values; none are inherited. An empty list means no value and is removed before
     * the term is stored.
     */
    propertyValues?: { [key: string]: string[] };
    provider?:       ProviderType;
    /**
     * Link to a reference from an external glossary.
     */
    references?: TermReference[];
    /**
     * Other glossary terms that are related to this glossary term with typed semantic relations.
     */
    relatedTerms?: TermRelation[];
    /**
     * User names of the reviewers for this glossary.
     */
    reviewers?: EntityReference[];
    style?:     Style;
    /**
     * Alternate names that are synonyms or near-synonyms for the glossary term.
     */
    synonyms?: string[];
    /**
     * Tags associated with this glossary term. These tags captures relationship of a glossary
     * term with a tag automatically. As an example a glossary term 'User.PhoneNumber' might
     * have an associated tag 'PII.Sensitive'. When 'User.Address' is used to label a column in
     * a table, 'PII.Sensitive' label is also applied automatically due to Associated tag
     * relationship.
     */
    tags?: TagLabel[];
    /**
     * Last update time corresponding to the new version of the entity in Unix epoch time
     * milliseconds.
     */
    updatedAt?: number;
    /**
     * User who made the update.
     */
    updatedBy?: string;
    /**
     * Count of how many times this and it's children glossary terms are used as labels.
     */
    usageCount?: number;
    /**
     * Metadata version of the entity.
     */
    version?: number;
    /**
     * Votes on the entity.
     */
    votes?: Votes;
}

/**
 * Change that lead to this version of the entity.
 *
 * Description of the change.
 */
export interface ChangeDescription {
    changeSummary?: { [key: string]: ChangeSummary };
    /**
     * Names of fields added during the version changes.
     */
    fieldsAdded?: FieldChange[];
    /**
     * Fields deleted during the version changes with old value before deleted.
     */
    fieldsDeleted?: FieldChange[];
    /**
     * Fields modified during the version changes with old and new values.
     */
    fieldsUpdated?: FieldChange[];
    /**
     * When a change did not result in change, this could be same as the current version.
     */
    previousVersion?: number;
}

export interface ChangeSummary {
    changedAt?: number;
    /**
     * Name of the user or bot who made this change
     */
    changedBy?:    string;
    changeSource?: ChangeSource;
    [property: string]: any;
}

/**
 * The source of the change. This will change based on the context of the change (example:
 * manual vs programmatic)
 */
export enum ChangeSource {
    Automated = "Automated",
    Derived = "Derived",
    Ingested = "Ingested",
    Manual = "Manual",
    Propagated = "Propagated",
    Suggested = "Suggested",
}

export interface FieldChange {
    /**
     * Name of the entity field that changed.
     */
    name?: string;
    /**
     * New value of the field. Note that this is a JSON string and use the corresponding field
     * type to deserialize it.
     */
    newValue?: any;
    /**
     * Previous value of the field. Note that this is a JSON string and use the corresponding
     * field type to deserialize it.
     */
    oldValue?: any;
}

/**
 * Other glossary terms that are children of this glossary term.
 *
 * This schema defines the EntityReferenceList type used for referencing an entity.
 * EntityReference is used for capturing relationships from one entity to another. For
 * example, a table has an attribute called database of type EntityReference that captures
 * the relationship of a table `belongs to a` database.
 *
 * This schema defines the EntityReference type used for referencing an entity.
 * EntityReference is used for capturing relationships from one entity to another. For
 * example, a table has an attribute called database of type EntityReference that captures
 * the relationship of a table `belongs to a` database.
 *
 * Reference to the data contract for this entity.
 *
 * The glossary or glossary term that declares the property.
 *
 * Glossary that this term belongs to.
 *
 * Parent glossary term that this term is child of. When `null` this term is the root term
 * of the glossary.
 *
 * Resolved first-class relationship type.
 *
 * Reference to the related glossary term.
 */
export interface EntityReference {
    /**
     * If true the entity referred to has been soft-deleted.
     */
    deleted?: boolean;
    /**
     * Optional description of entity.
     */
    description?: string;
    /**
     * Display Name that identifies this entity.
     */
    displayName?: string;
    /**
     * Fully qualified name of the entity instance. For entities such as tables, databases
     * fullyQualifiedName is returned in this field. For entities that don't have name hierarchy
     * such as `user` and `team` this will be same as the `name` field.
     */
    fullyQualifiedName?: string;
    /**
     * Link to the entity resource.
     */
    href?: string;
    /**
     * Unique identifier that identifies an entity instance.
     */
    id: string;
    /**
     * If true the relationship indicated by this entity reference is inherited from the parent
     * entity.
     */
    inherited?: boolean;
    /**
     * Name of the entity instance.
     */
    name?: string;
    /**
     * Entity type/class name - Examples: `database`, `table`, `metrics`, `databaseService`,
     * `dashboardService`...
     */
    type: string;
}

/**
 * Mapping from an ontology term to an external concept.
 */
export interface ConceptMapping {
    /**
     * External concept IRI to map this ontology term to.
     */
    conceptIri: string;
    /**
     * Type of mapping used for the external concept alignment.
     */
    mappingType: ConceptMappingType;
    /**
     * Optional external concept scheme IRI for the mapped concept.
     */
    schemeIri?: string;
    /**
     * Optional source label or catalog for the external concept.
     */
    source?: string;
}

/**
 * Type of mapping used for the external concept alignment.
 *
 * Type of mapping used to align this term with an external concept.
 */
export enum ConceptMappingType {
    BroadMatch = "BROAD_MATCH",
    CloseMatch = "CLOSE_MATCH",
    ExactMatch = "EXACT_MATCH",
    NarrowMatch = "NARROW_MATCH",
    RelatedMatch = "RELATED_MATCH",
    SameAs = "SAME_AS",
}

/**
 * A property a glossary term has, declared by the glossary, by the term itself or by an
 * ancestor, with the values the term stores for it.
 */
export interface EffectiveGlossaryTermProperty {
    /**
     * The glossary or glossary term that declares the property.
     */
    declaredBy: EntityReference;
    /**
     * True when the glossary or another term declares the property.
     */
    inherited: boolean;
    /**
     * The property definition.
     */
    property: GlossaryTermProperty;
    /**
     * For an `entityReference` property, the entities `values` name, in the same order.
     * Entities that were hard deleted, or that the caller may not view, are left out.
     */
    references?: EntityReference[];
    /**
     * The values this term stores. Empty when the term stores none.
     */
    values: string[];
}

/**
 * The property definition.
 *
 * A typed property that a glossary declares for every term in it, or that a glossary term
 * declares for itself and, when inheritable, for every term below it. See
 * ADR:2026-11-12-glossary-terms-declare-their-own-properties-and-values.
 */
export interface GlossaryTermProperty {
    /**
     * Datatype of the property's values. It never changes after the property is declared.
     */
    datatype: GlossaryTermPropertyDatatype;
    /**
     * What the property captures.
     */
    description?: string;
    /**
     * Label shown for the property. It can change at any time.
     */
    displayName?: string;
    /**
     * Entity types an `entityReference` property may name, such as `user`, `team` or `table`.
     * Required for `entityReference` and rejected otherwise.
     */
    entityTypes?: string[];
    /**
     * Allowed values of an `enum` property. Required for `enum` and rejected otherwise.
     */
    enumValues?: string[];
    /**
     * Term definitions only. When true, which is also the meaning of an absent flag, every term
     * below the declaring term has the property. A glossary definition that carries it is
     * rejected.
     */
    inheritable?: boolean;
    /**
     * When true the property holds up to 100 values. Allowed for `string`, `enum` and
     * `entityReference` only.
     */
    multiValued?: boolean;
    /**
     * Name of the property. Values are keyed by it, so it never changes.
     */
    name: string;
    /**
     * When true every term the property applies to must hold a value, and the server refuses a
     * write of a term that lacks one.
     */
    required?: boolean;
    /**
     * Display unit for the values. Nothing converts between units.
     */
    unit?: string;
}

/**
 * Datatype of the property's values. It never changes after the property is declared.
 *
 * Datatype of a glossary term property. Values are stored as lexical strings and checked
 * against the matching XSD datatype.
 */
export enum GlossaryTermPropertyDatatype {
    Boolean = "boolean",
    Date = "date",
    DateTime = "dateTime",
    Decimal = "decimal",
    EntityReference = "entityReference",
    Enum = "enum",
    Integer = "integer",
    Markdown = "markdown",
    String = "string",
    URL = "url",
}

/**
 * Approval status of the glossary term.
 *
 * General lifecycle stage for entities that reference this vocabulary. Specialized entities
 * can declare their own status schema and lifecycle policy. Entity types without an
 * entityStatus property have no lifecycle. When a create request omits the stage, the
 * server assigns the entity type's initial stage.
 *
 * Approval status of this relation edge.
 */
export enum EntityStatus {
    Approved = "Approved",
    Archived = "Archived",
    Deprecated = "Deprecated",
    Draft = "Draft",
    InReview = "In Review",
    Rejected = "Rejected",
    Unprocessed = "Unprocessed",
}

/**
 * Type of provider of an entity. Some entities are provided by the `system`. Some are
 * entities created and provided by the `user`. Typically `system` provide entities can't be
 * deleted and can only be disabled. Some apps such as AutoPilot create entities with
 * `automation` provider type. These entities can be deleted by the user.
 */
export enum ProviderType {
    Automation = "automation",
    System = "system",
    User = "user",
}

export interface TermReference {
    /**
     * Name that identifies the source of an external glossary term. Example `HealthCare.gov`.
     */
    endpoint?: string;
    /**
     * Name that identifies the source of an external glossary term. Example `HealthCare.gov`.
     */
    name?: string;
}

/**
 * This schema defines the TermRelation type used for establishing typed semantic
 * relationships between glossary terms.
 */
export interface TermRelation {
    /**
     * Time the relationship was first persisted.
     */
    createdAt?: number;
    /**
     * User who first authored or imported the relationship.
     */
    createdBy?: string;
    /**
     * Unique identifier of this relation edge.
     */
    id?: string;
    /**
     * How this relation edge originated. Absent on a new relation defaults to 'Manual' on the
     * server; absent on an update of an existing relation keeps the stored provenance.
     */
    provenance?: Provenance;
    /**
     * Resolved first-class relationship type.
     */
    relationshipType?: EntityReference;
    /**
     * Type of the relation (e.g., 'broader', 'narrower', 'synonym', 'relatedTo'). Defaults to
     * 'relatedTo' for backward compatibility.
     */
    relationType?: string;
    /**
     * Approval status of this relation edge.
     */
    status?: EntityStatus;
    /**
     * Reference to the related glossary term.
     */
    term: EntityReference;
}

/**
 * How this relation edge originated. Absent on a new relation defaults to 'Manual' on the
 * server; absent on an update of an existing relation keeps the stored provenance.
 */
export enum Provenance {
    AISuggested = "AiSuggested",
    Imported = "Imported",
    Inferred = "Inferred",
    Manual = "Manual",
}

/**
 * UI Style is used to associate a color code and/or icon to entity to customize the look of
 * that entity in UI.
 */
export interface Style {
    /**
     * Hex Color Code to mark an entity such as GlossaryTerm, Tag, Domain or Data Product.
     */
    color?: string;
    /**
     * Cover image configuration for the entity.
     */
    coverImage?: CoverImage;
    /**
     * An icon to associate with GlossaryTerm, Tag, Domain or Data Product.
     */
    iconURL?: string;
}

/**
 * Cover image configuration for the entity.
 *
 * Cover image configuration for an entity. This is used to display a banner or header image
 * for entities like Domain, Glossary, Data Product, etc.
 */
export interface CoverImage {
    /**
     * Position of the cover image in CSS background-position format. Supports keywords (top,
     * center, bottom) or pixel values (e.g., '20px 30px').
     */
    position?: string;
    /**
     * URL of the cover image.
     */
    url?: string;
}

/**
 * This schema defines the type for labeling an entity with a Tag.
 */
export interface TagLabel {
    /**
     * Timestamp when this tag was applied in ISO 8601 format
     */
    appliedAt?: Date;
    /**
     * Who it is that applied this tag (e.g: a bot, AI or a human)
     */
    appliedBy?: string;
    /**
     * Description for the tag label.
     */
    description?: string;
    /**
     * Display Name that identifies this tag.
     */
    displayName?: string;
    /**
     * Link to the tag resource.
     */
    href?: string;
    /**
     * Label type describes how a tag label was applied. 'Manual' indicates the tag label was
     * applied by a person. 'Derived' indicates a tag label was derived using the associated tag
     * relationship (see Classification.json for more details). 'Propagated` indicates a tag
     * label was propagated from upstream based on lineage. 'Automated' is used when a tool was
     * used to determine the tag label.
     */
    labelType: LabelType;
    /**
     * Additional metadata associated with this tag label, such as recognizer information for
     * automatically applied tags.
     */
    metadata?: TagLabelMetadata;
    /**
     * Name of the tag or glossary term.
     */
    name?: string;
    /**
     * An explanation of why this tag was proposed, specially for autoclassification tags
     */
    reason?: string;
    /**
     * Label is from Tags or Glossary.
     */
    source: TagSource;
    /**
     * 'Suggested' state is used when a tag label is suggested by users or tools. Owner of the
     * entity must confirm the suggested labels before it is marked as 'Confirmed'.
     */
    state:  State;
    style?: Style;
    tagFQN: string;
}

/**
 * Label type describes how a tag label was applied. 'Manual' indicates the tag label was
 * applied by a person. 'Derived' indicates a tag label was derived using the associated tag
 * relationship (see Classification.json for more details). 'Propagated` indicates a tag
 * label was propagated from upstream based on lineage. 'Automated' is used when a tool was
 * used to determine the tag label.
 */
export enum LabelType {
    Automated = "Automated",
    Derived = "Derived",
    Generated = "Generated",
    Manual = "Manual",
    Propagated = "Propagated",
}

/**
 * Additional metadata associated with this tag label, such as recognizer information for
 * automatically applied tags.
 *
 * Additional metadata associated with a tag label, including information about how the tag
 * was applied.
 */
export interface TagLabelMetadata {
    /**
     * Epoch time in milliseconds when the certification tag expires
     */
    expiryDate?: number;
    /**
     * Metadata about the recognizer that automatically applied this tag
     */
    recognizer?: TagLabelRecognizerMetadata;
}

/**
 * Metadata about the recognizer that automatically applied this tag
 *
 * Metadata about the recognizer that applied a tag, including scoring and pattern
 * information.
 */
export interface TagLabelRecognizerMetadata {
    /**
     * Details of patterns that matched during recognition
     */
    patterns?: PatternMatch[];
    /**
     * Unique identifier of the recognizer that applied this tag
     */
    recognizerId: string;
    /**
     * Human-readable name of the recognizer
     */
    recognizerName: string;
    /**
     * Confidence score assigned by the recognizer (0.0 to 1.0)
     */
    score: number;
    /**
     * What the recognizer analyzed to apply this tag
     */
    target?: Target;
}

/**
 * Information about a pattern that matched during recognition
 */
export interface PatternMatch {
    /**
     * Name of the pattern that matched
     */
    name: string;
    /**
     * Regular expression or pattern definition
     */
    regex?: string;
    /**
     * Confidence score for this specific pattern match
     */
    score: number;
}

/**
 * What the recognizer analyzed to apply this tag
 */
export enum Target {
    ColumnName = "column_name",
    Content = "content",
}

/**
 * Label is from Tags or Glossary.
 */
export enum TagSource {
    Classification = "Classification",
    Glossary = "Glossary",
}

/**
 * 'Suggested' state is used when a tag label is suggested by users or tools. Owner of the
 * entity must confirm the suggested labels before it is marked as 'Confirmed'.
 */
export enum State {
    Confirmed = "Confirmed",
    Suggested = "Suggested",
}

/**
 * Votes on the entity.
 *
 * This schema defines the Votes for a Data Asset.
 */
export interface Votes {
    /**
     * List of all the Users who downVoted
     */
    downVoters?: EntityReference[];
    /**
     * Total down-votes the entity has
     */
    downVotes?: number;
    /**
     * List of all the Users who upVoted
     */
    upVoters?: EntityReference[];
    /**
     * Total up-votes the entity has
     */
    upVotes?: number;
}
