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
 * Create or update an independent ontologyProperty. Approval is managed through existing
 * approval workflows.
 */
export interface CreateOntologyProperty {
    characteristics?: Characteristic[];
    deprecated?:      boolean;
    description?:     string;
    disjointWith?:    string[];
    displayName?:     string;
    domain?:          string[];
    enumValues?:      Literal[];
    inverse?:         string;
    /**
     * Semantic IRI preserved for imported definitions. If omitted, creation mints an IRI from
     * the ontology namespace and entity UUID; updates preserve the stored IRI.
     */
    iri?:           string;
    isDisplayName?: boolean;
    isIdentifier?:  boolean;
    kind:           Kind;
    name:           string;
    /**
     * Fully qualified name of the owning ontology.
     */
    ontology:         string;
    owners?:          EntityReference[];
    propertyChain?:   string[];
    provider?:        ProviderType;
    range?:           string[];
    replacedBy?:      string;
    superProperties?: string[];
    textAnnotations?: OntologyTextAnnotation[];
    unit?:            string;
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

/**
 * A typed OWL literal.
 */
export interface Literal {
    datatypeIri?: string;
    value:        string;
}

export enum Kind {
    Annotation = "ANNOTATION",
    Data = "DATA",
    Object = "OBJECT",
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
