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
 * Create or update an independent ontology. Approval is managed through existing approval
 * workflows.
 */
export interface CreateOntology {
    approvalRule?:  OntologyApprovalRule;
    description?:   string;
    displayName?:   string;
    iri:            string;
    layer?:         Layer;
    mappingSource?: EntityReference;
    name:           string;
    namespace:      string;
    owners?:        EntityReference[];
    prefixes?:      Prefix[];
    provider?:      ProviderType;
    reviewers?:     EntityReference[];
}

/**
 * How many reviewers must approve a release review. Frozen into each review task when a
 * review is requested.
 *
 * How many of an ontology's reviewers must approve a release review. AnyReviewer decides on
 * the first approval. AllReviewers waits for every reviewer entry; a reviewer team counts
 * once and any member covers it. Frozen into the review task when a review is requested.
 */
export enum OntologyApprovalRule {
    AllReviewers = "AllReviewers",
    AnyReviewer = "AnyReviewer",
}

/**
 * Governance layer of an ontology model.
 */
export enum Layer {
    L1 = "L1",
    L2 = "L2",
    L3 = "L3",
}

/**
 * The one database whose tables this ontology's classes bind. Once it is set, every table
 * binding written for a class of this ontology must sit in this database. Bindings written
 * earlier are left as they are and listed by the mapping health read. It is operational
 * metadata. A change of it records no new version of the ontology, and releases and their
 * digests leave it out. Setting, changing or clearing it requires EditAll on the ontology.
 * Request it with `fields=mappingSource`.
 *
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
 * A compact IRI prefix and its absolute namespace.
 */
export interface Prefix {
    namespace: string;
    prefix:    string;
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
