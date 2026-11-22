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
 * Create or update an ontology shape.
 */
export interface CreateOntologyShape {
    constraints?:  OntologyShapeConstraint[];
    description:   string;
    displayName:   string;
    name:          string;
    ontology:      string;
    owners?:       EntityReference[];
    provider?:     ProviderType;
    severity?:     Severity;
    targetConcept: string;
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
