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
 * This schema defines the Pipeline entity. A pipeline enables the flow of data from source
 * to destination through a series of processing steps. ETL is a type of pipeline where the
 * series of steps Extract, Transform and Load the data.
 */
export interface Pipeline {
    /**
     * Airflow-specific DAG bundle details. Only populated for Airflow 3 pipelines.
     */
    airflowDetails?: AirflowDetails;
    certification?:  AssetCertification;
    /**
     * Change that lead to this version of the entity.
     */
    changeDescription?: ChangeDescription;
    /**
     * Concurrency of the Pipeline.
     */
    concurrency?: number;
    /**
     * Timestamp in Unix epoch time milliseconds corresponding to when this entity was created
     * in OpenMetadata.
     */
    createdAt?: number;
    /**
     * User or Bot who created this entity in OpenMetadata.
     */
    createdBy?: string;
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
     * Description of this Pipeline.
     */
    description?: string;
    /**
     * Display Name that identifies this Pipeline. It could be title or label from the source
     * services.
     */
    displayName?: string;
    /**
     * Domains the Pipeline belongs to. When not set, the pipeline inherits the domain from the
     * Pipeline service it belongs to.
     */
    domains?: EntityReference[];
    /**
     * End date of the workflow.
     */
    endDate?: Date;
    /**
     * Status of the Pipeline.
     */
    entityStatus?: EntityStatus;
    /**
     * Entity extension data with custom attributes added to the entity.
     */
    extension?: any;
    /**
     * Followers of this Pipeline.
     */
    followers?: EntityReference[];
    /**
     * A unique name that identifies a pipeline in the format 'ServiceName.PipelineName'.
     */
    fullyQualifiedName?: string;
    /**
     * Link to the resource corresponding to this entity.
     */
    href?: string;
    /**
     * Unique identifier that identifies a pipeline instance.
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
     * Life Cycle properties of the entity
     */
    lifeCycle?: LifeCycle;
    /**
     * Name that identifies this pipeline instance uniquely.
     */
    name: string;
    /**
     * Owners of this pipeline.
     */
    owners?: EntityReference[];
    /**
     * Pipeline Code Location.
     */
    pipelineLocation?: string;
    /**
     * Latest Pipeline Status.
     */
    pipelineStatus?: PipelineStatus;
    /**
     * Scheduler Interval for the pipeline in cron format.
     */
    scheduleInterval?: string;
    /**
     * Link to service where this pipeline is hosted in.
     */
    service: EntityReference;
    /**
     * Service type where this pipeline is hosted in.
     */
    serviceType?: PipelineServiceType;
    /**
     * Source hash of the entity
     */
    sourceHash?: string;
    /**
     * Pipeline  URL to visit/manage. This URL points to respective pipeline service UI.
     */
    sourceUrl?: string;
    /**
     * Start date of the workflow.
     */
    startDate?: Date;
    /**
     * State of the Pipeline.
     */
    state?: PipelineState;
    /**
     * Tags for this Pipeline.
     */
    tags?: TagLabel[];
    /**
     * All the tasks that are part of pipeline.
     */
    tasks?: Task[];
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
     * Latest usage information for this pipeline.
     */
    usageSummary?: UsageDetails;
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
 * Airflow-specific DAG bundle details. Only populated for Airflow 3 pipelines.
 *
 * Airflow 3 DAG bundle provenance: which bundle supplies the DAG's code and at which
 * revision.
 */
export interface AirflowDetails {
    /**
     * Name of the DAG bundle that supplies this DAG's code.
     */
    bundleName?: string;
    /**
     * Version of the DAG bundle last processed, e.g. a git commit SHA for git-backed bundles.
     */
    bundleVersion?: string;
    /**
     * Path of the DAG file relative to the bundle root.
     */
    relativeFileloc?: string;
}

/**
 * Defines the Asset Certification schema.
 */
export interface AssetCertification {
    /**
     * The date when the certification was applied.
     */
    appliedDate: number;
    /**
     * The date when the certification expires.
     */
    expiryDate: number;
    tagLabel:   TagLabel;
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
 * Change that lead to this version of the entity.
 *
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
 * Reference to the data contract for this entity.
 *
 * This schema defines the EntityReference type used for referencing an entity.
 * EntityReference is used for capturing relationships from one entity to another. For
 * example, a table has an attribute called database of type EntityReference that captures
 * the relationship of a table `belongs to a` database.
 *
 * List of data products this entity is part of.
 *
 * This schema defines the EntityReferenceList type used for referencing an entity.
 * EntityReference is used for capturing relationships from one entity to another. For
 * example, a table has an attribute called database of type EntityReference that captures
 * the relationship of a table `belongs to a` database.
 *
 * User, Pipeline, Query that created,updated or accessed the data asset
 *
 * User or service that triggered the execution
 *
 * Link to service where this pipeline is hosted in.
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
 * Status of the Pipeline.
 *
 * General lifecycle stage for entities that reference this vocabulary. Specialized entities
 * can declare their own status schema and lifecycle policy. Entity types without an
 * entityStatus property have no lifecycle. When a create request omits the stage, the
 * server assigns the entity type's initial stage.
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
 * Life Cycle properties of the entity
 *
 * This schema defines Life Cycle Properties.
 */
export interface LifeCycle {
    /**
     * Access Details about accessed aspect of the data asset
     */
    accessed?: AccessDetails;
    /**
     * Access Details about created aspect of the data asset
     */
    created?: AccessDetails;
    /**
     * Access Details about updated aspect of the data asset
     */
    updated?: AccessDetails;
}

/**
 * Access Details about accessed aspect of the data asset
 *
 * Access details of an entity
 *
 * Access Details about created aspect of the data asset
 *
 * Access Details about updated aspect of the data asset
 */
export interface AccessDetails {
    /**
     * User, Pipeline, Query that created,updated or accessed the data asset
     */
    accessedBy?: EntityReference;
    /**
     * Any process that accessed the data asset that is not captured in OpenMetadata.
     */
    accessedByAProcess?: string;
    /**
     * Timestamp of data asset accessed for creation, update, read.
     */
    timestamp: number;
}

/**
 * Latest Pipeline Status.
 *
 * Series of pipeline executions, its status and task status.
 */
export interface PipelineStatus {
    /**
     * Wall clock time the execution finished. With the per-task `startTime`/`endTime` this is
     * what alerting reads to decide whether an execution predates a subscription.
     */
    endTime?: number;
    /**
     * Error details if execution failed
     */
    error?: ExecutionError;
    /**
     * User or service that triggered the execution
     */
    executedBy?: EntityReference;
    /**
     * External execution ID from the orchestrator (e.g., Airflow run_id)
     */
    executionId?: string;
    /**
     * Status at a specific execution date.
     */
    executionStatus: StatusType;
    /**
     * Input datasets consumed by this execution
     */
    inputs?: DatasetUsage[];
    /**
     * Execution metrics
     */
    metrics?: ExecutionMetrics;
    /**
     * Output datasets generated by this execution
     */
    outputs?: DatasetGeneration[];
    /**
     * Execution parameters/configuration
     */
    parameters?: { [key: string]: any };
    /**
     * Series of task executions and its status.
     */
    taskStatus?: TaskStatus[];
    /**
     * Unique key identifying this execution within the pipeline's status history. Connector
     * defined and NOT a reliable wall clock: sources fill it with whatever is stable per run,
     * from a scheduler's logical date to the ingestion time. For when the execution actually
     * ran, use `endTime` or the per-task `startTime`/`endTime`.
     */
    timestamp: number;
    /**
     * Pipeline version that was executed
     */
    version?: string;
}

/**
 * Error details if execution failed
 */
export interface ExecutionError {
    errorMessage?: string;
    errorType?:    string;
    failedTask?:   string;
    stackTrace?:   string;
    [property: string]: any;
}

/**
 * Status at a specific execution date.
 *
 * Enum defining the possible Status.
 */
export enum StatusType {
    Failed = "Failed",
    Pending = "Pending",
    Skipped = "Skipped",
    Successful = "Successful",
}

export interface DatasetUsage {
    /**
     * Specific columns used
     */
    columns?: string[];
    /**
     * Fully qualified name of the dataset
     */
    datasetFQN: string;
    /**
     * Filter applied when reading
     */
    filter?: string;
    /**
     * Number of rows read
     */
    rowCount?: number;
    /**
     * Data size in bytes
     */
    sizeBytes?: number;
    /**
     * Dataset version/snapshot used
     */
    version?: string;
    [property: string]: any;
}

/**
 * Execution metrics
 */
export interface ExecutionMetrics {
    /**
     * Execution cost if applicable
     */
    cost?: number;
    /**
     * CPU time in seconds
     */
    cpuTime?: number;
    /**
     * Peak memory usage in bytes
     */
    memoryUsed?:          number;
    totalBytesProcessed?: number;
    totalRowsProcessed?:  number;
    [property: string]: any;
}

export interface DatasetGeneration {
    /**
     * Columns written/updated
     */
    columns?: string[];
    /**
     * Fully qualified name of the dataset
     */
    datasetFQN: string;
    /**
     * Write mode
     */
    mode?: Mode;
    /**
     * Partitions written
     */
    partitions?: string[];
    /**
     * Number of rows written
     */
    rowCount?: number;
    /**
     * Data size in bytes
     */
    sizeBytes?: number;
    /**
     * Dataset version created
     */
    version?: string;
    [property: string]: any;
}

/**
 * Write mode
 */
export enum Mode {
    Append = "append",
    Merge = "merge",
    Overwrite = "overwrite",
    Upsert = "upsert",
}

/**
 * This schema defines a time series of the status of a Pipeline or Task.
 */
export interface TaskStatus {
    /**
     * Task end time
     */
    endTime?: number;
    /**
     * Status at a specific execution date.
     */
    executionStatus: StatusType;
    /**
     * Task-specific inputs
     */
    inputs?: DatasetUsage[];
    /**
     * Task end time
     */
    logLink?: string;
    metrics?: TaskMetrics;
    /**
     * Name of the Task.
     */
    name: string;
    /**
     * Task-specific outputs
     */
    outputs?: DatasetGeneration[];
    /**
     * Task start time
     */
    startTime?: number;
    /**
     * Task ID from orchestrator
     */
    taskId?: string;
    /**
     * SQL or code executed
     */
    transformationLogic?: string;
    /**
     * Type of transformation
     */
    transformationType?: TransformationType;
}

export interface TaskMetrics {
    executionTimeMs?: number;
    rowsFiltered?:    number;
    rowsRead?:        number;
    rowsWritten?:     number;
    [property: string]: any;
}

/**
 * Type of transformation
 */
export enum TransformationType {
    Aggregate = "aggregate",
    Custom = "custom",
    Extract = "extract",
    Filter = "filter",
    Join = "join",
    Load = "load",
    Pivot = "pivot",
}

/**
 * Service type where this pipeline is hosted in.
 *
 * Type of pipeline service - Airflow or Prefect.
 */
export enum PipelineServiceType {
    Airbyte = "Airbyte",
    Airflow = "Airflow",
    CustomPipeline = "CustomPipeline",
    DBTCloud = "DBTCloud",
    Dagster = "Dagster",
    Data360Pipeline = "Data360Pipeline",
    DataFactory = "DataFactory",
    DatabricksPipeline = "DatabricksPipeline",
    DomoPipeline = "DomoPipeline",
    Fivetran = "Fivetran",
    Flink = "Flink",
    GluePipeline = "GluePipeline",
    KafkaConnect = "KafkaConnect",
    KinesisFirehose = "KinesisFirehose",
    Matillion = "Matillion",
    MicrosoftFabricPipeline = "MicrosoftFabricPipeline",
    Mulesoft = "Mulesoft",
    Nifi = "Nifi",
    OpenLineage = "OpenLineage",
    Prefect = "Prefect",
    SapBw4HanaPipeline = "SapBw4HanaPipeline",
    Snowplow = "Snowplow",
    Spark = "Spark",
    Spline = "Spline",
    Ssis = "SSIS",
    Stitch = "Stitch",
    TableauPipeline = "TableauPipeline",
    Wherescape = "Wherescape",
}

/**
 * State of the Pipeline.
 *
 * Enum defining the possible Pipeline State.
 */
export enum PipelineState {
    Active = "Active",
    Inactive = "Inactive",
}

export interface Task {
    /**
     * Description of this Task.
     */
    description?: string;
    /**
     * Display Name that identifies this Task. It could be title or label from the pipeline
     * services.
     */
    displayName?: string;
    /**
     * All the tasks that are downstream of this task.
     */
    downstreamTasks?: string[];
    /**
     * end date for the task.
     */
    endDate?: string;
    /**
     * A unique name that identifies a pipeline in the format
     * 'ServiceName.PipelineName.TaskName'.
     */
    fullyQualifiedName?: string;
    /**
     * Name that identifies this task instance uniquely.
     */
    name: string;
    /**
     * Owners of this task.
     */
    owners?: EntityReference[];
    /**
     * Task URL to visit/manage. This URL points to respective pipeline service UI.
     */
    sourceUrl?: string;
    /**
     * start date for the task.
     */
    startDate?: string;
    /**
     * Tags for this task.
     */
    tags?: TagLabel[];
    /**
     * SQL used in the task. Can be used to determine the lineage.
     */
    taskSQL?: string;
    /**
     * Type of the Task. Usually refers to the class it implements.
     */
    taskType?: string;
}

/**
 * Latest usage information for this pipeline.
 *
 * This schema defines the type for usage details. Daily, weekly, and monthly aggregation of
 * usage is computed along with the percentile rank based on the usage for a given day.
 */
export interface UsageDetails {
    /**
     * Daily usage stats of a data asset on the start date.
     */
    dailyStats: UsageStats;
    /**
     * Date in UTC.
     */
    date: Date;
    /**
     * Monthly (last 30 days) rolling usage stats of a data asset on the start date.
     */
    monthlyStats?: UsageStats;
    /**
     * Weekly (last 7 days) rolling usage stats of a data asset on the start date.
     */
    weeklyStats?: UsageStats;
}

/**
 * Daily usage stats of a data asset on the start date.
 *
 * Type used to return usage statistics.
 *
 * Monthly (last 30 days) rolling usage stats of a data asset on the start date.
 *
 * Weekly (last 7 days) rolling usage stats of a data asset on the start date.
 */
export interface UsageStats {
    /**
     * Usage count of a data asset on the start date.
     */
    count: number;
    /**
     * Optional daily percentile rank data asset use when relevant.
     */
    percentileRank?: number;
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
