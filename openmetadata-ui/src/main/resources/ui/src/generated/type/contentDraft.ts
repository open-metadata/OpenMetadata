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
 * Unpublished text of an entity. Readers and agents keep getting the published text until
 * the draft is published.
 */
export interface ContentDraft {
    /**
     * Names the published text the draft was started from.
     */
    base: string;
    /**
     * The working text. The published text when nothing was drafted yet.
     */
    content?: string;
    /**
     * Entity the text belongs to.
     */
    entityId: string;
    /**
     * Names the text that is published now. It differs from `base` when the entity was changed
     * after the draft was started.
     */
    publishedBase: string;
    /**
     * Names one saved state of the draft. It changes with every save, so a writer that sends an
     * old one is refused instead of overwriting newer text. Absent when nothing was drafted yet.
     */
    revision?: string;
    /**
     * When the draft was started.
     */
    startedAt?: number;
    /**
     * When the draft was last saved.
     */
    updatedAt?: number;
    /**
     * Who last saved the draft.
     */
    updatedBy?: EntityReference;
}

/**
 * Who last saved the draft.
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
