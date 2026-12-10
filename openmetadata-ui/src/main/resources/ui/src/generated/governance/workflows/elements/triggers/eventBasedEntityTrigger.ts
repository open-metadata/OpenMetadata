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
 * Event Based Entity Trigger.
 */
export interface EventBasedEntityTrigger {
    config?: TriggerConfiguration;
    output?: string[];
    type?:   string;
}

/**
 * Entity Event Trigger Configuration.
 */
export interface TriggerConfiguration {
    /**
     * How the workflow treats edits to the fields it watches. Default runs it after the edit is
     * published. Enforce holds the edit for review: the workflow's user approval task publishes
     * it when approved and discards it when rejected.
     */
    approvalMode?: ApprovalMode;
    /**
     * Deprecated: Single entity type for which workflow should be triggered. Use 'entityTypes'
     * for multiple types.
     */
    entityType?: string;
    /**
     * Array of Entity Types for which this workflow should be triggered. Supports multiple
     * entity types in one workflow.
     */
    entityTypes?: string[];
    /**
     * Select the events that should trigger this workflow
     */
    events: Event[];
    /**
     * Select fields that should not trigger the workflow if only them are modified.
     */
    exclude?: string[];
    /**
     * JSON Logic expression to determine if the workflow should be triggered. Can be a string
     * (applied to all entity types) or an object mapping entity types to their specific filters.
     */
    filter?: FilterConditionObject | string;
    /**
     * Array of field names that must be present in the change description to trigger the
     * workflow. Takes priority over exclude fields.
     */
    include?: string[];
    /**
     * Applies only to entities that inherit from a parent, such as a table from its schema, a
     * glossary term from its glossary or a subdomain from its domain. When the parent changes a
     * field the entity inherits, this workflow also starts for the entity, judged as if it had
     * changed that field: include, exclude and the filter apply, reading the inherited values.
     * An entity that sets the field itself, or has no parent, is not started. Runs only in
     * Default approval mode.
     */
    startOnInheritedChanges?: boolean;
    /**
     * Names of the bots whose changes start this workflow. A change made by any other bot never
     * starts it. Only bots an admin created can be listed: system bots and application bots
     * cannot.
     */
    triggeringBots?: string[];
}

/**
 * How the workflow treats edits to the fields it watches. Default runs it after the edit is
 * published. Enforce holds the edit for review: the workflow's user approval task publishes
 * it when approved and discards it when rejected.
 */
export enum ApprovalMode {
    Default = "Default",
    Enforce = "Enforce",
}

/**
 * Event for which it should be triggered.
 */
export enum Event {
    Created = "Created",
    Updated = "Updated",
}

/**
 * Entity-specific filters with optional default
 */
export type FilterConditionObject = {
    /**
     * Default filter for entity types not explicitly configured
     */
    default?: string;
} & {
    [property: string]: string;
};
