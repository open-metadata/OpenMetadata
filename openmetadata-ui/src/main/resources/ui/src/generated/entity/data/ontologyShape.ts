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
 * A typed OWL literal.
 */
export interface Literal {
    datatypeIri?: string;
    value:        string;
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
 * How serious a failed constraint is, as SHACL defines the severities.
 */
export enum Severity {
    Info = "Info",
    Violation = "Violation",
    Warning = "Warning",
}
