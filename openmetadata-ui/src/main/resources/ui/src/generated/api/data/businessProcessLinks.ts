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
 * Links from the elements of a business process's document to catalog entities, as the
 * caller may see them.
 */
export interface BusinessProcessLinks {
    /**
     * Number of links left out of `links` because the caller may not view their entity.
     */
    hiddenLinks: number;
    /**
     * Links to entities the caller may view. A link whose element is no longer in the document
     * is marked `dangling`.
     */
    links: ElementLink[];
    /**
     * The draft's links revision these links belong to, which a publish names to make public
     * only the links its caller saw. Present for the draft's links only.
     */
    linksRevision?: number;
    /**
     * Every BPMN element kind that can carry links, with the entity types it may link to.
     */
    linkTargets: LinkTarget[];
    /**
     * Per element, the links to entities the caller cannot view. The UI shows each as a
     * restricted asset.
     */
    restricted?: RestrictedLinks[];
}

/**
 * The entity types one kind of BPMN element may link to.
 */
export interface LinkTarget {
    /**
     * Entity types an element of this kind may link to.
     */
    entityTypes: string[];
    /**
     * BPMN element name, for example `dataStoreReference` or `userTask`.
     */
    kind: string;
}

/**
 * A link from one BPMN element to a data asset, team, user or business process.
 */
export interface ElementLink {
    /**
     * True when the element is no longer in the current document.
     */
    dangling?: boolean;
    /**
     * True when the linked entity is soft-deleted.
     */
    deleted?: boolean;
    /**
     * Id of the BPMN element in the document.
     */
    elementId: string;
    /**
     * The linked entity.
     */
    entity: EntityReference;
}

/**
 * The linked entity.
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
 * Links of one element to entities the caller cannot view. Only the count is disclosed.
 */
export interface RestrictedLinks {
    /**
     * Number of links the caller cannot see.
     */
    count: number;
    /**
     * Id of the BPMN element.
     */
    elementId: string;
}
