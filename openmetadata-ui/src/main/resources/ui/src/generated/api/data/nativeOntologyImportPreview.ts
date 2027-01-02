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
 * Dry run of a native ontology import into one target. Nothing is persisted until the
 * change set is created and applied.
 */
export interface NativeOntologyImportPreview {
    /**
     * Draft operations that bring the target to the parsed definitions.
     */
    changeSet: CreateOntologyChangeSetRequest;
    summary:   NativeOntologyImportSummary;
}

/**
 * Draft operations that bring the target to the parsed definitions.
 *
 * Create or update an ontology authoring session.
 */
export interface CreateOntologyChangeSetRequest {
    /**
     * Expected native working revision when applying this proposal.
     */
    baseWorkingRevision?: number;
    description:          string;
    displayName:          string;
    /**
     * Fully qualified names of affected ontology models.
     */
    glossaries?: string[];
    name:        string;
    /**
     * Fully qualified native ontology name. Mutually exclusive with glossaries.
     */
    ontology?:   string;
    operations?: OntologyChangeOperation[];
    owners?:     EntityReference[];
    provider?:   ProviderType;
    /**
     * Library pack selection this native proposal installs, as stamped by the library preview.
     */
    sourcePack?: OntologyPackSource;
    state?:      ChangeSetState;
    undoCursor?: number;
}

/**
 * A typed, reversible operation in an ontology authoring session.
 */
export interface OntologyChangeOperation {
    axiom?: OntologyAxiom;
    /**
     * Version used for optimistic concurrency. Omitted for create operations. On a binding
     * operation it is the binding revision of the class that the operation was built against,
     * required when the table is already bound to the class.
     */
    baseVersion?: number;
    /**
     * Only on an UPSERT_SHAPE operation.
     */
    basis?: Basis;
    /**
     * The payload of an UPSERT_BINDING operation.
     */
    binding?: OntologyBindingChange;
    concept?: OntologyConcept;
    /**
     * Model confidence in this AI suggestion, from 0 to 1.
     */
    confidence?: number;
    /**
     * The tables and columns that support the operation. A save stores the entries about tables
     * its writer may view and keeps the stored entries its writer was not shown. A read returns
     * only the entries whose table the reader may view. A change event has no single reader, so
     * no change event and no recorded change carries an entry.
     */
    evidence?: OntologyChangeEvidence[];
    glossary?: Glossary;
    id:        string;
    mapping?:  ConceptMapping;
    /**
     * Identifier of the model that produced this AI suggestion.
     */
    modelId?:      string;
    operationType: OperationType;
    property?:     OntologyProperty;
    /**
     * Model explanation of the evidence behind this AI suggestion.
     */
    rationale?:    string;
    relationship?: OntologyRelationship;
    /**
     * IRIs of concepts that the operation needs in the ontology. Applying the operation is
     * refused unless each of them is declared by the ontology or created by an UPSERT_CONCEPT
     * operation of the same change set. A binding or a shape operation always needs its own
     * class, listed here or not.
     */
    requiresConceptIris?: string[];
    /**
     * The payload of an UPSERT_SHAPE operation. Its `targetConcept` names the class by IRI.
     */
    shape?: OntologyShape;
    /**
     * Published context memories that support this AI suggestion.
     */
    sourceMemoryIds?: string[];
    state:            OperationState;
    targetId?:        string;
    term?:            GlossaryTerm;
    /**
     * How many evidence entries a read left out of this operation because the reader may not
     * view the table they name, or because that table no longer exists. The server sets it on
     * every operation it returns that stores evidence. It is never stored. It is read-only in
     * effect: a client sends it back unchanged on a save, and when it is present and differs
     * from the number the server withholds from that writer now for the stored operation, the
     * save is refused with a 412 and the writer reads the change set again. A save that sends
     * none is not checked.
     */
    withheldEvidenceCount?: number;
}

/**
 * A governed OWL axiom whose relational representation remains authoritative when RDF is
 * disabled.
 */
export interface OntologyAxiom {
    axiomType:          AxiomType;
    changeDescription?: ChangeDescription;
    deleted?:           boolean;
    description:        string;
    displayName:        string;
    /**
     * Class expressions participating in the axiom, ordered from left to right.
     */
    expressions:        OntologyExpression[];
    fullyQualifiedName: string;
    /**
     * One editable OWL axiom in Functional Syntax using absolute IRIs.
     */
    functionalSyntax?: string;
    href?:             string;
    id:                string;
    /**
     * Bot user that performed the action on behalf of the actual user.
     */
    impersonatedBy?:               string;
    incrementalChangeDescription?: ChangeDescription;
    literal?:                      Literal;
    name:                          string;
    ontology:                      EntityReference;
    owners?:                       EntityReference[];
    propertyIri?:                  string;
    provenance:                    Provenance;
    provider?:                     ProviderType;
    subjectIri:                    string;
    targetIri?:                    string;
    updatedAt?:                    number;
    updatedBy?:                    string;
    version?:                      number;
}

export enum AxiomType {
    ClassAssertion = "CLASS_ASSERTION",
    DataPropertyAssertion = "DATA_PROPERTY_ASSERTION",
    DisjointWith = "DISJOINT_WITH",
    EquivalentClass = "EQUIVALENT_CLASS",
    ObjectPropertyAssertion = "OBJECT_PROPERTY_ASSERTION",
    OwlAxiom = "OWL_AXIOM",
    SubclassOf = "SUBCLASS_OF",
}

/**
 * Description of the change.
 *
 * Change that lead to this version of the entity.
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
 * A recursive OWL class expression represented without untyped maps.
 *
 * Class expression qualifying a restriction.
 */
export interface OntologyExpression {
    /**
     * Non-negative cardinality for MIN, MAX, and EXACT restrictions.
     */
    cardinality?: number;
    /**
     * Class IRI when kind is NAMED_CLASS.
     */
    classIri?: string;
    /**
     * Class expression qualifying a restriction.
     */
    filler?: OntologyExpression;
    /**
     * Individual value for an object has-value restriction.
     */
    individualIri?: string;
    /**
     * Named individuals used by an enumeration expression. Presence is enforced per expression
     * kind by the OWL profile guard.
     */
    individualIris?: string[];
    kind:            ExpressionKind;
    /**
     * Literal value for a data has-value restriction.
     */
    literal?: Literal;
    /**
     * Nested expressions for intersection, union and unary complement expressions. Minimum
     * operand counts are enforced per expression kind by the OWL profile guard.
     */
    operands?: OntologyExpression[];
    /**
     * Property constrained by a restriction.
     */
    propertyIri?:     string;
    restrictionKind?: RestrictionKind;
}

/**
 * Kind of recursive class expression.
 */
export enum ExpressionKind {
    Complement = "COMPLEMENT",
    Intersection = "INTERSECTION",
    NamedClass = "NAMED_CLASS",
    OneOf = "ONE_OF",
    Restriction = "RESTRICTION",
    Union = "UNION",
}

/**
 * Literal value for a data has-value restriction.
 *
 * A typed OWL literal.
 */
export interface Literal {
    datatypeIri?: string;
    value:        string;
}

/**
 * Supported OWL restriction operator.
 */
export enum RestrictionKind {
    Exact = "EXACT",
    Max = "MAX",
    Min = "MIN",
    Only = "ONLY",
    Some = "SOME",
    Value = "VALUE",
}

/**
 * This schema defines the EntityReference type used for referencing an entity.
 * EntityReference is used for capturing relationships from one entity to another. For
 * example, a table has an attribute called database of type EntityReference that captures
 * the relationship of a table `belongs to a` database.
 *
 * This schema defines the EntityReferenceList type used for referencing an entity.
 * EntityReference is used for capturing relationships from one entity to another. For
 * example, a table has an attribute called database of type EntityReference that captures
 * the relationship of a table `belongs to a` database.
 *
 * Owning ontology entity. Glossaries do not own ontology definitions.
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
 * How this relation edge originated.
 *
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
 * Only on an UPSERT_SHAPE operation.
 *
 * Where a proposed shape comes from. `declared` restates what the catalog already declares,
 * such as a column constraint. `observed` generalizes from what the stored metadata shows,
 * such as a profile.
 */
export enum Basis {
    Declared = "declared",
    Observed = "observed",
}

/**
 * The payload of an UPSERT_BINDING operation.
 *
 * One table binding of one class, as a change set operation carries it. The class and each
 * property are named by IRI, so the operation can refer to definitions that the same change
 * set creates. Applying it adds or replaces the binding of this table and keeps the other
 * bindings of the class.
 */
export interface OntologyBindingChange {
    /**
     * Full IRI of the class the table is bound to.
     */
    classIri: string;
    columns?: ColumnBinding[];
    role?:    Role;
    /**
     * Applying an operation that sets or changes it also requires ViewSampleData on the table.
     */
    rowFilter?: RowFilter;
    /**
     * Present exactly when the binding has a role.
     */
    subjectKey?: Array<string[]>;
    /**
     * The table that holds records of the class.
     */
    tableId: string;
}

/**
 * One property bound to one column of the table.
 */
export interface ColumnBinding {
    columnPath: string[];
    /**
     * Required when the property is an OBJECT property, and not allowed otherwise.
     */
    join?: Join;
    /**
     * Full IRI of a DATA or OBJECT property of the ontology.
     */
    propertyIri: string;
}

/**
 * Required when the property is an OBJECT property, and not allowed otherwise.
 *
 * How a column bound to an OBJECT property reaches the table that holds the related
 * records. It carries no status. A join that a change set writes is stored as `confirmed`
 * when the bound table declares a foreign key onto the target table on exactly these column
 * pairs, in any order, and as `inferred` otherwise. The change set cannot ask for either.
 */
export interface Join {
    on: JoinColumnPair[];
    /**
     * The table that holds the related records. It sits in the same database as the bound table.
     */
    targetAssetId: string;
}

/**
 * One equality of a join. `child` is a column of the bound table and `parent` is a column
 * of the target table.
 */
export interface JoinColumnPair {
    child:  string[];
    parent: string[];
}

/**
 * How a bound table takes part in the records of its class. An `identity` table defines the
 * records, and a class has at most one. A `contributing` table adds columns or relations to
 * records the identity table defines. A binding without a role is unassigned.
 */
export enum Role {
    Contributing = "contributing",
    Identity = "identity",
}

/**
 * Applying an operation that sets or changes it also requires ViewSampleData on the table.
 *
 * One comparison on one column of the bound table that says which rows belong to the class.
 * A write that sets or changes it parses each value as the data type of the column and
 * refuses a value that does not parse. The value is stored as written.
 */
export interface RowFilter {
    column:   string[];
    operator: RowFilterOperator;
    /**
     * The value the column is compared with. A string of at most 1024 characters, a number or a
     * boolean for the comparison operators, an array of 1 to 100 of those for `in`, and absent
     * for `isNull` and `isNotNull`.
     */
    value?: any;
}

/**
 * The closed set of row filter comparisons. `equals`, `notEquals`, `lessThan`,
 * `lessThanOrEquals`, `greaterThan` and `greaterThanOrEquals` compare the column with one
 * value. `in` matches any of a list of values. `isNull` and `isNotNull` take no value.
 */
export enum RowFilterOperator {
    Equals = "equals",
    GreaterThan = "greaterThan",
    GreaterThanOrEquals = "greaterThanOrEquals",
    In = "in",
    IsNotNull = "isNotNull",
    IsNull = "isNull",
    LessThan = "lessThan",
    LessThanOrEquals = "lessThanOrEquals",
    NotEquals = "notEquals",
}

/**
 * A formal class, SKOS concept, or both, owned by an ontology independently of glossary
 * terms.
 */
export interface OntologyConcept {
    /**
     * An abstract class has no direct instances; data is classified by its subclasses.
     */
    abstract?:          boolean;
    changeDescription?: ChangeDescription;
    conceptMappings?:   ConceptMapping[];
    conceptType:        OntologyConceptType;
    /**
     * IRI of the document or standard this definition is taken from.
     */
    definitionSource?: string;
    deleted?:          boolean;
    /**
     * A deprecated definition stays resolvable for existing references but should not be used
     * for new ones.
     */
    deprecated?:        boolean;
    description?:       string;
    displayName?:       string;
    fullyQualifiedName: string;
    href?:              string;
    id:                 string;
    /**
     * Bot user that performed the action on behalf of the actual user.
     */
    impersonatedBy?:               string;
    incrementalChangeDescription?: ChangeDescription;
    /**
     * Persisted semantic IRI. Renaming the catalog entity must preserve this identity.
     */
    iri: string;
    /**
     * Release review state of this concept, derived by the server from ontology releases. Not
     * stored or independently editable.
     */
    lifecycleStatus?: OntologyDefinitionStatus;
    name:             string;
    /**
     * Owning ontology entity. Glossaries do not own ontology definitions.
     */
    ontology:  EntityReference;
    owners?:   EntityReference[];
    provider?: ProviderType;
    /**
     * IRI of the concept in the same ontology that replaces this one.
     */
    replacedBy?: string;
    /**
     * Direct named subclasses, derived from non-deleted ontology-owned SUBCLASS_OF axioms. Not
     * stored or independently editable.
     */
    subClasses?: string[];
    /**
     * Direct named superclasses, derived from non-deleted ontology-owned SUBCLASS_OF axioms.
     * Not stored or independently editable.
     */
    superClasses?: string[];
    synonyms?:     string[];
    /**
     * Text annotations for multilingual RDF labels and descriptions.
     */
    textAnnotations?: OntologyTextAnnotation[];
    updatedAt?:       number;
    updatedBy?:       string;
    version?:         number;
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
 * Vocabulary a source ontology used to assert a concept. Preserved so imported ontologies
 * round-trip with the typing they were authored with.
 */
export enum OntologyConceptType {
    Both = "BOTH",
    OwlClass = "OWL_CLASS",
    SkosConcept = "SKOS_CONCEPT",
}

/**
 * Release review state of this concept, derived by the server from ontology releases. Not
 * stored or independently editable.
 *
 * Release review state of an ontology definition. The server derives it from ontology
 * releases, and clients cannot set it.
 */
export enum OntologyDefinitionStatus {
    Approved = "Approved",
    Draft = "Draft",
    InReview = "InReview",
}

/**
 * An RDF text annotation in its source language. An absent language represents a plain
 * string.
 */
export interface OntologyTextAnnotation {
    language?: string;
    predicate: Predicate;
    value:     string;
}

export enum Predicate {
    HTTPWWWW3Org200001RDFSchemaComment = "http://www.w3.org/2000/01/rdf-schema#comment",
    HTTPWWWW3Org200001RDFSchemaLabel = "http://www.w3.org/2000/01/rdf-schema#label",
    HTTPWWWW3Org200402SkosCoreAltLabel = "http://www.w3.org/2004/02/skos/core#altLabel",
    HTTPWWWW3Org200402SkosCoreDefinition = "http://www.w3.org/2004/02/skos/core#definition",
    HTTPWWWW3Org200402SkosCorePrefLabel = "http://www.w3.org/2004/02/skos/core#prefLabel",
}

/**
 * One piece of catalog metadata that supports a change set operation: a table and, when the
 * support is narrower, some of its columns. A caller of the change set API reads and writes
 * only the entries whose table that caller may view.
 */
export interface OntologyChangeEvidence {
    /**
     * The columns of that table the evidence is about. Absent when it is about the table as a
     * whole.
     */
    columns?: Array<string[]>;
    kind:     EvidenceKind;
    /**
     * The table the evidence is about.
     */
    tableId: string;
}

/**
 * The closed set of metadata that can support an operation. `declaredKey` is a key
 * constraint declared on the table. `storedJoinCount` is a join count that the catalog
 * stores for the columns. `testCase` is a data quality test on the table or its columns.
 * `lineage` is lineage that reaches the table or its columns. `profile` is a stored profile
 * of the table or its columns. `name` is the name of the table or of its columns.
 * `sampleData` is values seen in the sample rows that the catalog stores for the table.
 * `measured` is a count or a rate computed by running a query against the source table,
 * such as the distinct and null counts of a key column, or the share of the values of a
 * join column that find a match in the target column.
 */
export enum EvidenceKind {
    DeclaredKey = "declaredKey",
    Lineage = "lineage",
    Measured = "measured",
    Name = "name",
    Profile = "profile",
    SampleData = "sampleData",
    StoredJoinCount = "storedJoinCount",
    TestCase = "testCase",
}

/**
 * This schema defines the Glossary entity. A Glossary is collection of hierarchical
 * GlossaryTerms.
 */
export interface Glossary {
    /**
     * Change that lead to this version of the entity.
     */
    changeDescription?: ChangeDescription;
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
     * Description of the glossary.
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
     * Domains the Glossary belongs to.
     */
    domains?: EntityReference[];
    /**
     * Status of the Glossary.
     */
    entityStatus?: EntityStatus;
    /**
     * Entity extension data with custom attributes added to the entity.
     */
    extension?: any;
    /**
     * FullyQualifiedName same as name.
     */
    fullyQualifiedName?: string;
    /**
     * Link to the resource corresponding to this entity.
     */
    href?: string;
    /**
     * Unique identifier of a glossary instance.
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
     * Glossary terms that are direct children in this glossary are mutually exclusive. When
     * mutually exclusive is `true` only one term can be used to label an entity. When mutually
     * exclusive is `false`, multiple terms from this group can be used to label an entity.
     */
    mutuallyExclusive?: boolean;
    /**
     * Name of the glossary
     */
    name: string;
    /**
     * Namespace prefix to IRI mappings for terms imported from an external ontology. Used to
     * render CURIEs and preserve identity when re-exporting the glossary as RDF/OWL.
     */
    namespaces?: Namespace[];
    /**
     * Owners of this glossary.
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
     * Tags for this glossary.
     */
    tags?: TagLabel[];
    /**
     * Total number of terms in the glossary. This includes all the children in the hierarchy.
     */
    termCount?: number;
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
     * Count of how many times terms from this glossary are used.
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
 * Status of the Glossary.
 *
 * General lifecycle stage for entities that reference this vocabulary. Specialized entities
 * can declare their own status schema and lifecycle policy. Entity types without an
 * entityStatus property have no lifecycle. When a create request omits the stage, the
 * server assigns the entity type's initial stage.
 *
 * Approval status of the glossary term.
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

export interface Namespace {
    /**
     * Full namespace IRI the prefix expands to (e.g., `http://example.com/ontology/hcp#`).
     */
    namespace?: string;
    /**
     * Short prefix for the namespace (e.g., `hcp`).
     */
    prefix?: string;
}

/**
 * A typed property that a glossary declares for every term in it, or that a glossary term
 * declares for itself and, when inheritable, for every term below it. See
 * ADR:2026-11-12-glossary-terms-declare-their-own-properties-and-values.
 *
 * The property definition.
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
    state:  TagState;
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
export enum TagState {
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

export enum OperationType {
    AddRelationship = "ADD_RELATIONSHIP",
    CreateGlossary = "CREATE_GLOSSARY",
    CreateTerm = "CREATE_TERM",
    DeleteAxiom = "DELETE_AXIOM",
    DeleteConcept = "DELETE_CONCEPT",
    DeleteMapping = "DELETE_MAPPING",
    DeleteProperty = "DELETE_PROPERTY",
    DeleteRelationship = "DELETE_RELATIONSHIP",
    DeleteTerm = "DELETE_TERM",
    UpdateRelationship = "UPDATE_RELATIONSHIP",
    UpdateTerm = "UPDATE_TERM",
    UpsertAxiom = "UPSERT_AXIOM",
    UpsertBinding = "UPSERT_BINDING",
    UpsertConcept = "UPSERT_CONCEPT",
    UpsertMapping = "UPSERT_MAPPING",
    UpsertProperty = "UPSERT_PROPERTY",
    UpsertShape = "UPSERT_SHAPE",
}

/**
 * A formal object, data, or annotation property owned by an ontology, independent of
 * glossary relation types.
 */
export interface OntologyProperty {
    changeDescription?: ChangeDescription;
    characteristics?:   Characteristic[];
    deleted?:           boolean;
    /**
     * A deprecated definition stays resolvable for existing references but should not be used
     * for new ones.
     */
    deprecated?:  boolean;
    description?: string;
    /**
     * Semantic IRIs of properties disjoint with this property.
     */
    disjointWith?: string[];
    displayName?:  string;
    /**
     * Semantic IRIs of the classes in the property domain.
     */
    domain?: string[];
    /**
     * Allowed typed values for a DATA property, projected as an OWL data enumeration. An absent
     * datatype denotes xsd:string. Empty means no enumeration constraint; an enumeration needs
     * at least two allowed values.
     */
    enumValues?:        Literal[];
    fullyQualifiedName: string;
    href?:              string;
    id:                 string;
    /**
     * Bot user that performed the action on behalf of the actual user.
     */
    impersonatedBy?:               string;
    incrementalChangeDescription?: ChangeDescription;
    /**
     * Semantic IRI of the inverse object property.
     */
    inverse?: string;
    /**
     * Persisted semantic IRI. Renaming the catalog entity must preserve this identity.
     */
    iri: string;
    /**
     * Marks a DATA property as the one whose value names its class's instances. This annotation
     * does not assert functionality or uniqueness. A class has at most one such property, and
     * the field is absent when unset.
     */
    isDisplayName?: boolean;
    /**
     * Identifier intent for a DATA property. This annotation does not assert functionality, an
     * OWL key, or uniqueness in source data.
     */
    isIdentifier?: boolean;
    kind:          PropertyKind;
    name:          string;
    /**
     * Owning ontology entity. Glossaries do not own ontology definitions.
     */
    ontology: EntityReference;
    owners?:  EntityReference[];
    /**
     * Ordered object-property IRIs whose composition implies this property.
     */
    propertyChain?: string[];
    provider?:      ProviderType;
    /**
     * Semantic IRIs of range classes or datatypes.
     */
    range?: string[];
    /**
     * IRI of the property in the same ontology that replaces this one.
     */
    replacedBy?: string;
    /**
     * Semantic IRIs of the named properties this property specializes (rdfs:subPropertyOf).
     * Each must be a declared property of the same kind; a property cannot name itself, and the
     * links cannot form a cycle.
     */
    superProperties?: string[];
    /**
     * Text annotations for multilingual RDF labels and descriptions.
     */
    textAnnotations?: OntologyTextAnnotation[];
    /**
     * Unit IRI or display symbol for a DATA property, retained as an annotation without
     * implying conversion.
     */
    unit?:      string;
    updatedAt?: number;
    updatedBy?: string;
    version?:   number;
}

export enum Characteristic {
    Asymmetric = "ASYMMETRIC",
    Functional = "FUNCTIONAL",
    InverseFunctional = "INVERSE_FUNCTIONAL",
    Irreflexive = "IRREFLEXIVE",
    Reflexive = "REFLEXIVE",
    Symmetric = "SYMMETRIC",
    Transitive = "TRANSITIVE",
}

export enum PropertyKind {
    Annotation = "ANNOTATION",
    Data = "DATA",
    Object = "OBJECT",
}

/**
 * A stable, directed semantic relationship between two glossary terms.
 */
export interface OntologyRelationship {
    createdAt: number;
    /**
     * User who first authored or imported the relationship.
     */
    createdBy:        string;
    fromTerm:         EntityReference;
    id:               string;
    provenance:       Provenance;
    relationshipType: EntityReference;
    status:           EntityStatus;
    toTerm:           EntityReference;
}

/**
 * The payload of an UPSERT_SHAPE operation. Its `targetConcept` names the class by IRI.
 *
 * A SHACL node shape that targets one class of an ontology and lists constraints on the
 * properties of its instances.
 */
export interface OntologyShape {
    changeDescription?: ChangeDescription;
    /**
     * Constraints on the properties of the target class, in authored order.
     */
    constraints:        OntologyShapeConstraint[];
    deleted?:           boolean;
    description:        string;
    displayName:        string;
    fullyQualifiedName: string;
    href?:              string;
    id:                 string;
    /**
     * Bot user that performed the action on behalf of the actual user.
     */
    impersonatedBy?:               string;
    incrementalChangeDescription?: ChangeDescription;
    name:                          string;
    ontology:                      EntityReference;
    owners?:                       EntityReference[];
    provider?:                     ProviderType;
    severity:                      Severity;
    /**
     * Full IRI of the class the shape applies to.
     */
    targetConcept: string;
    updatedAt?:    number;
    updatedBy?:    string;
    version?:      number;
}

/**
 * One constraint of an ontology shape: the values a property may take on instances of the
 * shape's target class.
 */
export interface OntologyShapeConstraint {
    /**
     * Every value must be an instance of this class.
     */
    classIri?: string;
    /**
     * Every value must be a literal of this datatype.
     */
    datatypeIri?: string;
    /**
     * Identity of the constraint inside its shape. It stays the same when the constraint is
     * edited.
     */
    id: string;
    /**
     * Every value must be one of these nodes.
     */
    in?:           Value[];
    maxCount?:     number;
    maxInclusive?: Literal;
    minCount?:     number;
    minInclusive?: Literal;
    /**
     * Full IRI of the ontology property the constraint applies to.
     */
    path: string;
    /**
     * Every value's lexical form must match this regular expression.
     */
    pattern?: string;
}

/**
 * A node a constraint accepts: an IRI or a literal, never both.
 */
export interface Value {
    iri?:     string;
    literal?: Literal;
}

/**
 * How serious a failed constraint is, as SHACL defines the severities.
 */
export enum Severity {
    Info = "Info",
    Violation = "Violation",
    Warning = "Warning",
}

export enum OperationState {
    Active = "ACTIVE",
    Undone = "UNDONE",
}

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
 * Library pack selection this native proposal installs, as stamped by the library preview.
 *
 * Verified library pack selection that a native ontology change set installs.
 */
export interface OntologyPackSource {
    /**
     * Selected modules with their dependencies, in catalogue order.
     */
    moduleIds: string[];
    packId:    string;
    /**
     * Set when a library install job cut the pack into change sets. Applying the change set
     * verifies its operations against the job's recorded plan.
     */
    slice?:  Slice;
    version: string;
}

/**
 * Set when a library install job cut the pack into change sets. Applying the change set
 * verifies its operations against the job's recorded plan.
 */
export interface Slice {
    /**
     * Number of slices in the plan.
     */
    count: number;
    /**
     * Zero-based position of this slice in the plan.
     */
    index: number;
    /**
     * Background job that planned this slice.
     */
    jobId: number;
    /**
     * SHA-256 of the plan's ordered slice digests.
     */
    planDigest: string;
}

export enum ChangeSetState {
    Applied = "APPLIED",
    ApplyFailed = "APPLY_FAILED",
    Discarded = "DISCARDED",
    Draft = "DRAFT",
    Submitted = "SUBMITTED",
}

/**
 * What a native ontology import would change, counted from one parse of the source. Nothing
 * is persisted.
 */
export interface NativeOntologyImportSummary {
    counts: Counts;
    /**
     * Format the server parsed: the requested format, or the detected one when the request
     * omits it.
     */
    detectedFormat: Format;
    /**
     * The parsed definitions in the order the source lists them, each with the status applying
     * it would give, at most 5,000 of them. Past that budget ALREADY_EXISTS items are left out
     * first, since nothing can be done with them; `counts` still covers every definition. On a
     * preview against a target each NEW or UPDATE item names its change set operation; a
     * preview against a new ontology has no operations yet.
     */
    items?: NativeOntologyImportItem[];
    /**
     * Parsed definitions beyond the listed items.
     */
    omittedItems?: number;
    /**
     * Label of the source ontology, when the source declares exactly one ontology header with a
     * label.
     */
    ontologyLabel?:     string;
    skippedStatements?: SkippedStatements;
}

/**
 * Every parsed concept, property, and axiom is counted once as new, updated, or skipped.
 * `newMappings` counts mappings inside new and updated concepts, so it overlaps the concept
 * counts.
 */
export interface Counts {
    newConcepts: number;
    /**
     * Concept mappings the target does not hold yet.
     */
    newMappings:   number;
    newProperties: number;
    /**
     * Parsed axioms the target does not hold yet.
     */
    newRelations: number;
    /**
     * Parsed concepts and properties identical to the stored ones.
     */
    skippedDefinitions: number;
    /**
     * Parsed axioms the target already holds.
     */
    skippedRelations:  number;
    updatedConcepts:   number;
    updatedProperties: number;
}

/**
 * Format the server parsed: the requested format, or the detected one when the request
 * omits it.
 *
 * Serialization of a native ontology import source.
 */
export enum Format {
    CSV = "csv",
    Functional = "functional",
    Jsonld = "jsonld",
    Manchester = "manchester",
    Ntriples = "ntriples",
    Owlxml = "owlxml",
    Rdfxml = "rdfxml",
    Turtle = "turtle",
}

/**
 * One definition an import source states, with what applying it would do to the target.
 */
export interface NativeOntologyImportItem {
    /**
     * Concepts the warning names, the clashing concept first.
     */
    conceptIds?: string[];
    /**
     * IRIs of the NEW concepts of this same import that the item states a fact about. A
     * relationship or rule applies only with every one of them.
     */
    dependsOnIris?: string[];
    /**
     * For UPDATE, what changes, for example `Description: none to A customer.`.
     */
    detail?: string;
    /**
     * Derived from what the item states, so it is the same in every preview of one source and a
     * selection survives a second preview.
     */
    id: string;
    /**
     * IRI of the concept or property, or of the subject of a relationship or rule.
     */
    iri?: string;
    kind: ItemKind;
    /**
     * What a reader calls the item: a display name, or the sentence of a relationship or rule.
     */
    label: string;
    /**
     * The change set operation that applies this item. Absent for ALREADY_EXISTS, DUPLICATE,
     * and SKIPPED.
     */
    operationId?: string;
    /**
     * Why the item is DUPLICATE or SKIPPED.
     */
    reason?: string;
    status:  Status;
    /**
     * A finding applying the item would cause, for example a disjointness clash. The item stays
     * selectable.
     */
    warning?: string;
}

/**
 * What the item is. A rule is any axiom other than a named subclass link or an object
 * property assertion between two named concepts.
 */
export enum ItemKind {
    Concept = "CONCEPT",
    Property = "PROPERTY",
    Relationship = "RELATIONSHIP",
    Rule = "RULE",
}

/**
 * NEW and UPDATE carry a change set operation. ALREADY_EXISTS matches a stored definition.
 * DUPLICATE repeats an earlier item of the same source. SKIPPED names a reason in `reason`
 * and carries no operation.
 */
export enum Status {
    AlreadyExists = "ALREADY_EXISTS",
    Duplicate = "DUPLICATE",
    New = "NEW",
    Skipped = "SKIPPED",
    Update = "UPDATE",
}

/**
 * What the importer left out of an RDF source because the native model cannot hold it, so a
 * reviewer sees what the preview does not cover. A native export re-imported skips nothing.
 */
export interface SkippedStatements {
    /**
     * At most 100 groups, largest first.
     */
    groups: SkipGroup[];
    /**
     * Groups beyond the listed ones.
     */
    omittedGroups: number;
    /**
     * Statements skipped across all groups, including groups omitted from the list.
     */
    total: number;
}

/**
 * RDF statements skipped for one reason and predicate. Blank-node structure hanging off a
 * skipped statement is part of that statement and is not counted separately.
 */
export interface SkipGroup {
    count: number;
    /**
     * IRI of the object, set only when the predicate is rdf:type.
     */
    object?: string;
    /**
     * IRI of the skipped statements' predicate. Absent for INDIVIDUAL, which covers every
     * predicate of the individual.
     */
    predicate?: string;
    reason:     SkipReason;
    /**
     * A bounded sample of the subjects, the lexicographically first, so the sample is the same
     * on every parse.
     */
    subjects?: string[];
}

/**
 * Why an RDF statement was left out. NON_PREFERRED_LANGUAGE: another language of a text the
 * import keeps in its preferred language (untagged, then `en`, then the lexicographically
 * first tag). EXTRA_VALUE: a further value of a single-valued field; the import keeps the
 * lexicographically first. UNSUPPORTED_ANNOTATION: an annotation the native model has no
 * field for. UNSUPPORTED_STRUCTURE: a construct the native model cannot represent
 * faithfully, such as a union domain or a SHACL shape. INDIVIDUAL: a statement about a
 * named individual that is not a class or concept. IMPORTS: an `owl:imports` statement; the
 * importer never fetches other documents. UNDECLARED_REFERENCE: a link, such as
 * `rdfs:subPropertyOf`, to a property that neither the source nor the target ontology
 * declares; the definition is kept without the link.
 */
export enum SkipReason {
    ExtraValue = "EXTRA_VALUE",
    Imports = "IMPORTS",
    Individual = "INDIVIDUAL",
    NonPreferredLanguage = "NON_PREFERRED_LANGUAGE",
    UndeclaredReference = "UNDECLARED_REFERENCE",
    UnsupportedAnnotation = "UNSUPPORTED_ANNOTATION",
    UnsupportedStructure = "UNSUPPORTED_STRUCTURE",
}
