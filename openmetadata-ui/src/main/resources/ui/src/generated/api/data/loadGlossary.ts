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
 * Load a glossary
 */
export interface LoadGlossary {
    createGlossary: CreateGlossaryRequest;
    createTerms?:   CreateGlossaryTermRequest[];
}

/**
 * Create Glossary entity request
 */
export interface CreateGlossaryRequest {
    /**
     * Description of the glossary instance.
     */
    description: string;
    /**
     * Display Name that identifies this glossary.
     */
    displayName?: string;
    /**
     * Fully qualified names of the domains the Glossary belongs to.
     */
    domains?: string[];
    /**
     * Entity extension data with custom attributes added to the entity.
     */
    extension?: any;
    /**
     * Glossary terms that are direct children in this glossary are mutually exclusive. When
     * mutually exclusive is `true` only one term can be used to label an entity. When mutually
     * exclusive is `false`, multiple terms from this group can be used to label an entity.
     */
    mutuallyExclusive?: boolean;
    /**
     * Name that identifies this glossary.
     */
    name: string;
    /**
     * Owners of this glossary
     */
    owners?: EntityReference[];
    /**
     * Typed properties this glossary declares. They apply to every term in the glossary, at any
     * depth.
     */
    propertyDefinitions?: GlossaryTermProperty[];
    provider?:            ProviderType;
    /**
     * User references of the reviewers for this glossary.
     */
    reviewers?: EntityReference[];
    /**
     * Tags for this glossary
     */
    tags?: TagLabel[];
}

/**
 * Owners of this glossary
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
 * Create Glossary term entity request
 */
export interface CreateGlossaryTermRequest {
    /**
     * Optional mappings to external concepts (e.g., SKOS alignments).
     */
    conceptMappings?: ConceptMapping[];
    /**
     * Description of the glossary term.
     */
    description: string;
    /**
     * Display Name that identifies this glossary term.
     */
    displayName?: string;
    /**
     * Fully qualified names of the domains the Glossary Term belongs to.
     */
    domains?: string[];
    /**
     * Entity extension data with custom attributes added to the entity.
     */
    extension?: any;
    /**
     * FullyQualifiedName of the glossary that this term is part of.
     */
    glossary: string;
    /**
     * Canonical IRI of this term in its source ontology. Preserves identity across ontology
     * import/export round-trips.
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
     * Fully qualified name of  the parent glossary term.
     */
    parent?: string;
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
     * Other array of glossary term fully qualified names that are related to this glossary term.
     */
    relatedTerms?: string[];
    /**
     * User or Team references of the reviewers for this glossary.
     */
    reviewers?: EntityReference[];
    style?:     Style;
    /**
     * Alternate names that are synonyms or near-synonyms for the glossary term.
     */
    synonyms?: string[];
    /**
     * Tags for this glossary term.
     */
    tags?: TagLabel[];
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
