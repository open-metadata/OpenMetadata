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
 * Create Workflow Definition entity request
 */
export interface CreateWorkflowDefinition {
    /**
     * Configuration for the Workflow Definition
     */
    config?: WorkflowConfiguration;
    /**
     * Description of the Workflow Definition. What it has and how to use it.
     */
    description: string;
    /**
     * Display Name that identifies this Workflow Definition.
     */
    displayName?: string;
    /**
     * List of edges that connect the workflow elements and guide its flow.
     */
    edges?: EdgeDefinition[];
    /**
     * Name that identifies this Workflow Definition.
     */
    name: string;
    /**
     * List of processes used on the workflow.
     */
    nodes?: CheckEntityAttributesTaskDefinition[];
    /**
     * Owners of this API Collection
     */
    owners?:  EntityReference[];
    trigger?: EntityTriggerDefinition;
    type?:    Type;
}

/**
 * Configuration for the Workflow Definition
 */
export interface WorkflowConfiguration {
    /**
     * If True, tasks created by this workflow are assigned to the owners of the entity they are
     * about (for incidents, the test case owners). Defaults to True when not set.
     */
    autoAssignOwners?: boolean;
    lifecycle?:        LifecycleConfiguration;
    /**
     * If True, all the stage status will be stored in the database.
     */
    storeStageStatus: boolean;
}

/**
 * Optional presentation metadata for guided lifecycle workflows. Executable nodes and edges
 * remain authoritative; editors must verify that the metadata compiles to the saved graph
 * before editing it as stages.
 */
export interface LifecycleConfiguration {
    entityType: EntityType;
    gates:      LifecycleGate[];
    /**
     * Moves besides the onboarding path, from the stages each one lists or from any stage, to
     * any stage: made once the asset meets their conditions, or when a user requests them.
     */
    transitions?: LifecycleTransition[];
    version:      number;
}

export enum EntityType {
    DataProduct = "dataProduct",
    Domain = "domain",
    Glossary = "glossary",
    GlossaryTerm = "glossaryTerm",
    Metric = "metric",
}

/**
 * A stage of the guided lifecycle: the fields and conditions an asset needs before it can
 * leave the stage, and who is asked to complete them.
 */
export interface LifecycleGate {
    /**
     * Fields the asset must fill in before it can leave the stage.
     */
    checks: LifecycleFieldCheck[];
    /**
     * JSON Logic condition the asset must also meet before it can leave the stage.
     */
    conditions?: string;
    stage:       EntityStatus;
    /**
     * Who is asked to fill in the missing fields or get the conditions met. Without it the
     * stage holds the asset and asks no one
     * (ADR:2026-10-15-a-lifecycle-stage-asks-for-its-missing-metadata-in-one-task).
     */
    task?: Task;
}

/**
 * A field the asset must fill in before it can leave the gate's stage.
 */
export interface LifecycleFieldCheck {
    field: string;
    /**
     * Number and boolean fields accept zero and false as filled-in values.
     */
    valueType?: ValueType;
}

/**
 * Number and boolean fields accept zero and false as filled-in values.
 */
export enum ValueType {
    Boolean = "boolean",
    Number = "number",
}

/**
 * General lifecycle stage for entities that reference this vocabulary. Specialized entities
 * can declare their own status schema and lifecycle policy. Entity types without an
 * entityStatus property have no lifecycle. When a create request omits the stage, the
 * server assigns the entity type's initial stage.
 *
 * The stage the asset moves to.
 *
 * Stage the asset is in while the approval is pending. Left out for a move made from any
 * stage, whose task names the stage the asset is in when it is asked.
 *
 * Stage the asset moves to once approved.
 *
 * The task applies while the asset is in this stage.
 *
 * The stage the asset moves to once the fields are filled in.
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
 * Who is asked to fill in the missing fields or get the conditions met. Without it the
 * stage holds the asset and asks no one
 * (ADR:2026-10-15-a-lifecycle-stage-asks-for-its-missing-metadata-in-one-task).
 */
export interface Task {
    assignees:   TaskAssigneesEnum;
    candidates?: EntityReference[];
}

/**
 * Who is asked to complete what the stage still needs.
 */
export enum TaskAssigneesEnum {
    Candidates = "candidates",
    Owners = "owners",
    Reviewers = "reviewers",
}

/**
 * This schema defines the EntityReference type used for referencing an entity.
 * EntityReference is used for capturing relationships from one entity to another. For
 * example, a table has an attribute called database of type EntityReference that captures
 * the relationship of a table `belongs to a` database.
 *
 * Owners of this API Collection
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
 * A move the lifecycle makes between two of its stages: a step of its onboarding path made
 * on request, or a move besides that path such as In Review to Rejected, Rejected back to
 * Draft, or any stage to Deprecated.
 */
export interface LifecycleTransition {
    /**
     * Who approves the move. An on-request transition always names approvers, and its request
     * is a status update task assigned to them; an automatic one may name approvers, who are
     * asked once the conditions are met.
     */
    approval?: Approval;
    /**
     * JSON Logic condition the asset must meet: an automatic transition waits for it, and a
     * request for an on-request one is refused until it holds. Required for an automatic
     * transition.
     */
    conditions?: string;
    /**
     * Stages the move is made from. Empty or absent means any stage other than the one it moves
     * to.
     */
    from?: EntityStatus[];
    /**
     * This transition is a step of the onboarding path that the lifecycle makes on request
     * instead of automatically. The path's own stage holds the asset until the request is
     * approved.
     */
    onPath?: boolean;
    /**
     * The stage the asset moves to.
     */
    to: EntityStatus;
    /**
     * automatic moves the asset once the conditions are met, after its approvers approve when
     * it names any; onRequest waits until a user requests the move, which its conditions must
     * allow and its approvers approve.
     */
    trigger: Trigger;
}

/**
 * Who approves the move. An on-request transition always names approvers, and its request
 * is a status update task assigned to them; an automatic one may name approvers, who are
 * asked once the conditions are met.
 */
export interface Approval {
    /**
     * Groups of the asset asked to approve.
     */
    assignees?: Assignee[];
    /**
     * Specific users and teams asked in addition to the groups.
     */
    candidates?: EntityReference[];
}

export enum Assignee {
    Owners = "owners",
    Reviewers = "reviewers",
}

/**
 * automatic moves the asset once the conditions are met, after its approvers approve when
 * it names any; onRequest waits until a user requests the move, which its conditions must
 * allow and its approvers approve.
 */
export enum Trigger {
    Automatic = "automatic",
    OnRequest = "onRequest",
}

/**
 * Governance Workflow Edge.
 */
export interface EdgeDefinition {
    /**
     * Defines if the edge will follow a path depending on the source node result.
     */
    condition?: string;
    /**
     * Element from which the edge will start.
     */
    from: string;
    /**
     * Element on which the edge will end.
     */
    to: string;
}

/**
 * Checks if an Entity attributes fit given rules.
 *
 * Evaluates entity data completeness based on field presence and outputs quality bands.
 *
 * Sets any Entity attribute field to the configured value.
 *
 * EndEvent.
 *
 * StartEvent.
 *
 * Defines a Task for a given User to approve.
 *
 * Runs the Policy Agent to enforce data access on supported connectors, or falls back to a
 * manual grant step.
 *
 * Creates (or updates) a service-scoped AI Automation from a seed template and runs it.
 *
 * Keeps one Metadata Completion task open on an asset while it is in this node's stage and
 * any listed field is still empty or the stage's conditions are not met
 * (ADR:2026-10-15-a-lifecycle-stage-asks-for-its-missing-metadata-in-one-task). The stage
 * gate, not the task, decides whether the asset advances.
 */
export interface CheckEntityAttributesTaskDefinition {
    /**
     * Outgoing branches this node's delegate can emit. Grant path uses ['granted', 'manual',
     * 'denied']; revoke path (accessType override = Revoke) uses ['revoked', 'manual']. Node
     * authors declare only the branches their delegate actually emits, and each declared branch
     * must have a matching outgoing edge in the workflow.
     */
    branches?: string[];
    config?:   NodeConfiguration;
    /**
     * Description of the Node.
     *
     * Description of what this completeness check does
     */
    description?: string;
    /**
     * Display Name that identifies this Node.
     *
     * User-friendly display name for this node
     */
    displayName?:       string;
    input?:             string[];
    inputNamespaceMap?: InputNamespaceMap;
    /**
     * Name that identifies this Node.
     *
     * Unique name that identifies this node in the workflow
     */
    name?:    string;
    subType?: string;
    type?:    string;
    /**
     * Variables this node outputs for use in subsequent nodes
     */
    output?: string[];
    [property: string]: any;
}

export interface NodeConfiguration {
    /**
     * Define certain set of rules that you would like to check. If all the rules apply, this
     * will be set as 'True' and will continue through the positive flow. Otherwise it will be
     * set to 'False' and continue through the negative flow.
     */
    rules?: string;
    /**
     * List of entity field paths to evaluate. Supports dot notation for nested fields (e.g.,
     * 'owner.name', 'columns[].description')
     */
    fieldsToCheck?: string[];
    /**
     * Define quality levels based on completeness scores. Bands are evaluated from highest to
     * lowest score.
     */
    qualityBands?: QualityBand[];
    /**
     * Entity field name to set (e.g., 'status', 'description', 'displayName')
     */
    fieldName?: string;
    /**
     * Value to set for the field
     */
    fieldValue?: string;
    /**
     * In a workflow in Enforce approval mode, let reviewers approve or reject some of a change
     * request's changes and leave the rest pending. Changes reviewers agree to approve are
     * published and changes they agree to reject are dropped, while this task stays open with
     * the remaining changes; the workflow leaves it through approve or reject once nothing is
     * pending. A change is agreed once it reaches the approval or rejection threshold.
     */
    allowPartialDecisions?: boolean;
    /**
     * Number of reviewers that must approve for the task to be completed. Default is 1 (any
     * single reviewer can approve).
     */
    approvalThreshold?: number;
    /**
     * People/Teams assigned to the Task.
     */
    assignees?: Assignees;
    /**
     * Optional label describing how assignees are derived for the stage.
     */
    assigneeStrategy?: string;
    /**
     * Auto-fires from either a relative ISO 8601 duration variable or an absolute ISO 8601 date
     * variable. The boundary timer interrupts the user task and exits the subprocess with the
     * configured transitionId as the node's result, so an outgoing edge with that condition
     * routes the workflow downstream (e.g. to auto-revoke or auto-close).
     */
    expiryTimer?: ExpiryTimer;
    /**
     * Set when the approval gates a lifecycle stage move: the task then asks to approve moving
     * the asset from one stage to the next instead of listing the changes that led to it.
     */
    lifecycleMove?: LifecycleMove;
    /**
     * Number of reviewers that must reject for the task to be rejected. Default is 1 (any
     * single reviewer can reject). This allows for scenarios where you want multiple approvals
     * but a single rejection can veto.
     */
    rejectionThreshold?: number;
    /**
     * Human-readable stage label shown to task assignees.
     */
    stageDisplayName?: string;
    /**
     * Workflow stage identifier stored on the task while this user task is active.
     */
    stageId?: string;
    /**
     * Coarse task status mapped while this user task is active.
     */
    taskStatus?: TaskStatus;
    /**
     * Transitions available from this stage. Edge conditions should match these transition ids.
     */
    transitionMetadata?: TransitionMetadatum[];
    /**
     * When set, forces the accessType sent to the Policy Agent for every asset, overriding the
     * value on the Data Access Request payload. Set to 'Revoke' to tear down previously granted
     * access (the connector emits REVOKE instead of GRANT); on revoke the connector strips
     * whatever the principal holds on the scope (a revoke takes back everything, not a specific
     * level) — requestedAccess on the payload is preserved for audit/UI display but is not used
     * to decide what to tear down. When unset, the agent uses the accessType from the request
     * payload.
     */
    accessType?: AccessType;
    /**
     * Maximum seconds to wait for the Policy Agent pipeline to complete.
     *
     * Seconds to wait before treating the run as timed out.
     */
    timeoutSeconds?: number;
    /**
     * If true, waits for the Policy Agent ingestion pipeline to finish before continuing.
     *
     * Set if this step should wait until the Automation run finishes.
     */
    waitForCompletion?: boolean;
    /**
     * If True, it will be created/updated and run. Otherwise it will only be created/updated.
     */
    shouldRun?: boolean;
    /**
     * Name of the seed AI Automation template to instantiate per service (e.g.
     * DescriptionAutomation).
     */
    template?: string;
    /**
     * Assignees when the task goes to specific users or teams.
     */
    candidates?: EntityReference[];
    /**
     * JSON Logic condition the asset must also meet before it leaves the stage. The task only
     * reports that it is not met.
     */
    conditions?: string;
    /**
     * Fields the task asks for; it lists only the ones still empty.
     */
    fields?: RequiredField[];
    /**
     * Set on the steps a rejected approval adds instead of collecting fields: `request` asks
     * the stage's assignees to revise the asset, with the reviewer's comment; `resubmit` closes
     * that request when the stage's approval opens again
     * (ADR:2026-10-21-a-rejected-lifecycle-approval-asks-for-a-revision-and-the-next-edit-resubmits-it).
     */
    revision?: Revision;
    /**
     * The task applies while the asset is in this stage.
     */
    stage?: EntityStatus;
    /**
     * The stage the asset moves to once the fields are filled in.
     */
    targetStage?: EntityStatus;
    /**
     * Who is asked to complete what the stage still needs.
     */
    taskAssignees?: TaskAssigneesEnum;
}

/**
 * When set, forces the accessType sent to the Policy Agent for every asset, overriding the
 * value on the Data Access Request payload. Set to 'Revoke' to tear down previously granted
 * access (the connector emits REVOKE instead of GRANT); on revoke the connector strips
 * whatever the principal holds on the scope (a revoke takes back everything, not a specific
 * level) — requestedAccess on the payload is preserved for audit/UI display but is not used
 * to decide what to tear down. When unset, the agent uses the accessType from the request
 * payload.
 *
 * Access operation the Policy Agent should perform. Grant variants — FullAccess (all
 * columns), ColumnLevel (restricted to the columns listed in 'columns'), Masked
 * (anonymized/masked columns) — grant privileges at the given scope. Revoke tears down
 * whatever the principal currently holds at the scope (a revoke takes back everything, not
 * a specific level).
 */
export enum AccessType {
    ColumnLevel = "ColumnLevel",
    FullAccess = "FullAccess",
    Masked = "Masked",
    Revoke = "Revoke",
}

/**
 * People/Teams assigned to the Task.
 */
export interface Assignees {
    /**
     * Resolve owners from the asset’s domains at execution time. For a domain, use its own
     * owners.
     */
    addDomainOwners?: boolean;
    /**
     * Add the Owners to the assignees List.
     */
    addOwners?: boolean;
    /**
     * Add the Reviewers to the assignees List.
     */
    addReviewers?: boolean;
    /**
     * List of specific candidates (users or teams) assigned to this task.
     */
    candidates?: EntityReference[];
    /**
     * Strategy applied when no reviewers, owners, or candidates resolve to assignees. 'none'
     * keeps the default behavior (the gateway auto-approves event-driven approvals and leaves
     * workflow-managed tasks unassigned); 'assignAdmins' falls back to all platform admins,
     * excluding the requester so self-approval can never happen. 'wait' creates an unassigned
     * task when no eligible assignee is available, without auto-approval or an admin fallback.
     * 'serviceAndDomainOwners' assigns the asset's service's owners, then, when those resolve
     * to no one, its domains' owners, then falls back to the admins as 'assignAdmins' does.
     * 'domainOwners' assigns the asset's domains' owners, then falls back to the admins as
     * 'assignAdmins' does.
     */
    emptyAssigneeStrategy?: EmptyAssigneeStrategy;
}

/**
 * Strategy applied when no reviewers, owners, or candidates resolve to assignees. 'none'
 * keeps the default behavior (the gateway auto-approves event-driven approvals and leaves
 * workflow-managed tasks unassigned); 'assignAdmins' falls back to all platform admins,
 * excluding the requester so self-approval can never happen. 'wait' creates an unassigned
 * task when no eligible assignee is available, without auto-approval or an admin fallback.
 * 'serviceAndDomainOwners' assigns the asset's service's owners, then, when those resolve
 * to no one, its domains' owners, then falls back to the admins as 'assignAdmins' does.
 * 'domainOwners' assigns the asset's domains' owners, then falls back to the admins as
 * 'assignAdmins' does.
 */
export enum EmptyAssigneeStrategy {
    AssignAdmins = "assignAdmins",
    DomainOwners = "domainOwners",
    None = "none",
    ServiceAndDomainOwners = "serviceAndDomainOwners",
    Wait = "wait",
}

/**
 * Auto-fires from either a relative ISO 8601 duration variable or an absolute ISO 8601 date
 * variable. The boundary timer interrupts the user task and exits the subprocess with the
 * configured transitionId as the node's result, so an outgoing edge with that condition
 * routes the workflow downstream (e.g. to auto-revoke or auto-close).
 */
export interface ExpiryTimer {
    /**
     * When set, the underlying Task entity is closed at the moment the timer fires with this
     * resolutionType (the final taskStatus is derived from it by TaskRepository — Expired maps
     * to Expired; TimedOut maps to Failed). Leave unset when a downstream node is responsible
     * for closing the Task (avoids double-resolve).
     */
    closeAsResolution?: ResolutionType;
    /**
     * Name of the process variable holding the absolute ISO 8601 date/time when the timer
     * should fire (e.g. 'accessExpirationDate' → '2026-12-31T23:59:59Z'). Must be a bare
     * variable name: letters, digits and '_', starting with a letter or underscore.
     */
    dateVariable?: string;
    /**
     * Name of the process variable holding the ISO 8601 duration (e.g. 'accessDuration' →
     * 'P14D'). Must be a bare variable name: letters, digits and '_', starting with a letter or
     * underscore.
     */
    durationVariable?: string;
    /**
     * Result value emitted when the timer fires. Must match an outgoing edge condition from
     * this node.
     */
    transitionId: string;
}

/**
 * When set, the underlying Task entity is closed at the moment the timer fires with this
 * resolutionType (the final taskStatus is derived from it by TaskRepository — Expired maps
 * to Expired; TimedOut maps to Failed). Leave unset when a downstream node is responsible
 * for closing the Task (avoids double-resolve).
 *
 * How the task was resolved.
 */
export enum ResolutionType {
    Approved = "Approved",
    AutoApproved = "AutoApproved",
    AutoRejected = "AutoRejected",
    Cancelled = "Cancelled",
    Completed = "Completed",
    Expired = "Expired",
    Rejected = "Rejected",
    Revoked = "Revoked",
    TimedOut = "TimedOut",
}

/**
 * A field the asset must fill in, with the JSON Logic condition that is true once it is
 * filled in.
 */
export interface RequiredField {
    /**
     * Path of the field, such as description, owners or extension.<property>.
     */
    field: string;
    /**
     * JSON Logic condition that is true once the field is filled in.
     */
    rules: string;
}

/**
 * Set when the approval gates a lifecycle stage move: the task then asks to approve moving
 * the asset from one stage to the next instead of listing the changes that led to it.
 */
export interface LifecycleMove {
    /**
     * Stage the asset is in while the approval is pending. Left out for a move made from any
     * stage, whose task names the stage the asset is in when it is asked.
     */
    stage?: EntityStatus;
    /**
     * Stage the asset moves to once approved.
     */
    targetStage: EntityStatus;
}

export interface QualityBand {
    /**
     * Minimum completeness percentage for this band
     */
    minimumScore: number;
    /**
     * Name for this quality band (e.g., 'gold', 'excellent', 'tier1')
     */
    name: string;
}

/**
 * Set on the steps a rejected approval adds instead of collecting fields: `request` asks
 * the stage's assignees to revise the asset, with the reviewer's comment; `resubmit` closes
 * that request when the stage's approval opens again
 * (ADR:2026-10-21-a-rejected-lifecycle-approval-asks-for-a-revision-and-the-next-edit-resubmits-it).
 */
export enum Revision {
    Request = "request",
    Resubmit = "resubmit",
}

/**
 * Coarse task status mapped while this user task is active.
 *
 * Current status of the task in its lifecycle.
 */
export enum TaskStatus {
    Approved = "Approved",
    Cancelled = "Cancelled",
    Completed = "Completed",
    Expired = "Expired",
    Failed = "Failed",
    Granted = "Granted",
    InProgress = "InProgress",
    ManualRevoke = "ManualRevoke",
    Open = "Open",
    Pending = "Pending",
    Rejected = "Rejected",
    Revoked = "Revoked",
}

export interface TransitionMetadatum {
    formRef?:         string;
    id:               string;
    label:            string;
    requiresComment?: boolean;
    resolutionType?:  ResolutionType;
    targetStageId:    string;
    targetTaskStatus: TaskStatus;
}

export interface InputNamespaceMap {
    relatedEntity: string;
    updatedBy?:    string;
}

/**
 * Event Based Entity Trigger.
 *
 * Periodic Batch Entity Trigger.
 */
export interface EntityTriggerDefinition {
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
    events?: Event[];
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
     * Names of the bots whose changes start this workflow. A change made by any other bot never
     * starts it. Only bots an admin created can be listed: system bots and application bots
     * cannot.
     */
    triggeringBots?: string[];
    /**
     * Number of Entities to process at once.
     */
    batchSize?: number;
    /**
     * Search filters for entities. Can be a string (applied to all entity types) or an object
     * mapping entity types to their specific filters.
     */
    filters?: FiltersObject | string;
    /**
     * Defines the schedule of the Periodic Trigger.
     */
    schedule?: any[] | boolean | AppScheduleClass | number | number | null | string;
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

/**
 * Entity-specific filters with optional default
 */
export type FiltersObject = {
    /**
     * Default filter for entity types not explicitly configured
     */
    default?: string;
} & {
    [property: string]: string;
};

export interface AppScheduleClass {
    /**
     * Cron Expression in case of Custom scheduled Trigger
     */
    cronExpression?:  string;
    scheduleTimeline: ScheduleTimeline;
    /**
     * IANA timezone the schedule runs in, for example Europe/Berlin. When unset the server
     * timezone applies, which is UTC in the official images.
     */
    timezone?: string;
}

/**
 * This schema defines the Application ScheduleTimeline Options
 */
export enum ScheduleTimeline {
    Custom = "Custom",
    Daily = "Daily",
    Hourly = "Hourly",
    Monthly = "Monthly",
    None = "None",
    Weekly = "Weekly",
}

export enum Type {
    EventBasedEntity = "eventBasedEntity",
    NoOp = "noOp",
    PeriodicBatchEntity = "periodicBatchEntity",
}
