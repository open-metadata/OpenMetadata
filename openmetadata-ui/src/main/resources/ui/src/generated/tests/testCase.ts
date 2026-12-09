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
 * Test case is a test definition to capture data quality tests against tables, columns, and
 * other data assets.
 */
export interface TestCase {
    /**
     * Automatically resolve an open incident when a subsequent test result succeeds.
     */
    autoCloseIncident?: boolean;
    /**
     * Change that lead to this version of the entity.
     */
    changeDescription?: ChangeDescription;
    /**
     * Compute the passed and failed row count for the test case.
     */
    computePassedFailedRowCount?: boolean;
    /**
     * User who made the update.
     */
    createdBy?: string;
    /**
     * List of data products this test case is part of. When not set, the test case inherits the
     * data products from the table it belongs to.
     */
    dataProducts?: EntityReference[];
    /**
     * Data quality dimension this test case belongs to. When not set at creation time, it
     * defaults to the dimension of the test definition. Any dimension registered in Settings >
     * Preferences > Data Quality can be used, system and custom alike.
     */
    dataQualityDimension?: EntityReference;
    /**
     * When `true` indicates the entity has been soft deleted.
     */
    deleted?: boolean;
    /**
     * Description of the testcase.
     */
    description?: string;
    /**
     * List of columns to group test results by dimensions. When specified, the test will be
     * executed both overall and grouped by these columns to provide fine-grained data quality
     * insights.
     */
    dimensionColumns?: string[];
    /**
     * Display Name that identifies this test.
     */
    displayName?: string;
    /**
     * Domains the test case belongs to. When not set, the test case inherits the domain from
     * the table it belongs to.
     */
    domains?:   EntityReference[];
    entityFQN?: string;
    /**
     * Link to the entity that this test case is testing.
     */
    entityLink: string;
    /**
     * Current status of the test case.
     */
    entityStatus?: EntityStatus;
    /**
     * Sample of failed rows for this test case.
     */
    failedRowsSample?: TableData;
    /**
     * Followers of this test case. When not set, the test case inherits the followers from the
     * table it belongs to.
     */
    followers?: EntityReference[];
    /**
     * FullyQualifiedName same as `name`.
     */
    fullyQualifiedName?: string;
    /**
     * Present when the server generated this test from a shape constraint. A create or a patch
     * that sends it is refused, and so is a change to the test definition, the entity link or
     * the parameter values of such a test.
     */
    generatedBy?: GeneratedBy;
    /**
     * Link to the resource corresponding to this entity.
     */
    href?: string;
    /**
     * Unique identifier of this table instance.
     */
    id?: string;
    /**
     * Reference to an ongoing Incident ID (stateId) for this test case.
     */
    incidentId?: string;
    /**
     * Latest incident resolution status for this test case. Inlined so clients can render the
     * current incident status without an additional lookup per test case.
     */
    incidentStatus?: TestCaseResolutionStatus;
    /**
     * Change that lead to this version of the entity.
     */
    incrementalChangeDescription?: ChangeDescription;
    /**
     * SQL query to retrieve the failed rows for this test case.
     */
    inspectionQuery?: string;
    /**
     * Name that identifies this test case.
     */
    name: string;
    /**
     * Owners of this Pipeline.
     */
    owners?:          EntityReference[];
    parameterValues?: TestCaseParameterValue[];
    /**
     * List of reviewers for this entity.
     */
    reviewers?: EntityReference[];
    /**
     * Tags for this test case. This is an inherited field from the parent entity and is not set
     * directly on the test case.
     */
    tags?: TagLabel[];
    /**
     * Latest test case result obtained for this test case.
     */
    testCaseResult?: TestCaseResult;
    /**
     * Status of Test Case run.
     */
    testCaseStatus?: TestCaseStatus;
    /**
     * Test definition that this test case is based on.
     */
    testDefinition: EntityReference;
    /**
     * Basic Test Suite that this test case belongs to.
     */
    testSuite: EntityReference;
    /**
     * Basic and Logical Test Suites this test case belongs to
     */
    testSuites?: TestSuite[];
    /**
     * Number of top dimension values to show before grouping the rest as Others. Controls the
     * cardinality of dimensional test results. Defaults to 5 when not specified.
     */
    topDimensions?: number;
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
     * If the test definition supports it, use dynamic assertion to evaluate the test case.
     */
    useDynamicAssertion?: boolean;
    /**
     * Metadata version of the entity.
     */
    version?: number;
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
 * List of data products this test case is part of. When not set, the test case inherits the
 * data products from the table it belongs to.
 *
 * This schema defines the EntityReferenceList type used for referencing an entity.
 * EntityReference is used for capturing relationships from one entity to another. For
 * example, a table has an attribute called database of type EntityReference that captures
 * the relationship of a table `belongs to a` database.
 *
 * This schema defines the EntityReference type used for referencing an entity.
 * EntityReference is used for capturing relationships from one entity to another. For
 * example, a table has an attribute called database of type EntityReference that captures
 * the relationship of a table `belongs to a` database.
 *
 * Data quality dimension this test case belongs to. When not set at creation time, it
 * defaults to the dimension of the test definition. Any dimension registered in Settings >
 * Preferences > Data Quality can be used, system and custom alike.
 *
 * The class whose records the test counts violations of.
 *
 * The shape whose constraint the test checks.
 *
 * Test case reference
 *
 * User working on failure resolution.
 *
 * Assignee of the incident at resolution.
 *
 * User who resolved the test case failure.
 *
 * User who updated the test case failure status.
 *
 * Reference to the test case for efficient querying of dimensional time series
 *
 * Test case that this result is for.
 *
 * Test definition that this result is for.
 *
 * Test definition that this test case is based on.
 *
 * Basic Test Suite that this test case belongs to.
 *
 * Entity reference the test suite needs to execute the test against. Only applicable if the
 * test suite is basic.
 *
 * Reference to the data contract that this test suite is associated with.
 *
 * DEPRECATED in 1.6.2: Use 'basicEntityReference'.
 *
 * Link to the ingestion pipeline that ingested this entity.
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
 * Current status of the test case.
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
 * Sample of failed rows for this test case.
 *
 * This schema defines the type to capture rows of sample data for a table.
 */
export interface TableData {
    /**
     * List of local column names (not fully qualified column names) of the table.
     */
    columns?:         string[];
    executionSource?: TableExecutionSource;
    /**
     * Data for multiple rows of the table.
     */
    rows?: Array<any[]>;
}

/**
 * Physical execution target.
 */
export interface TableExecutionSource {
    databaseName: string;
    schemaName:   string;
    shardDate?:   Date;
    tableName:    string;
}

/**
 * Present when the server generated this test from a shape constraint. A create or a patch
 * that sends it is refused, and so is a change to the test definition, the entity link or
 * the parameter values of such a test.
 *
 * Where a generated test comes from: the part of a shape constraint it checks on one table.
 * Only a suggestion that creates the test and the server's own reconcile set it, and the
 * test definition, the entity link and the parameter values of such a test cannot be edited.
 */
export interface GeneratedBy {
    /**
     * The class whose records the test counts violations of.
     */
    class: EntityReference;
    /**
     * Id of the constraint within its shape.
     */
    constraintId: string;
    /**
     * Lowercase hex SHA-256 of the canonical JSON of the test definition, the entity link and
     * the parameter values.
     */
    contentDigest: string;
    /**
     * Lowercase hex SHA-256 that names the check. It holds no test definition and no value of
     * the constraint, so a changed bound keeps it.
     */
    identity: string;
    /**
     * The part of the constraint the test checks: minCount, maxCount, class, datatype, range,
     * in or pattern.
     */
    part: string;
    /**
     * Every table binding the statement was built from.
     */
    readBindings: GeneratedByBinding[];
    /**
     * The shape whose constraint the test checks.
     */
    shape: EntityReference;
}

/**
 * One table binding that the statement of a generated test was built from, with the binding
 * revision of its class.
 */
export interface GeneratedByBinding {
    /**
     * Id of the bound table.
     */
    assetId: string;
    /**
     * Id of the class that binds the table.
     */
    conceptId: string;
    /**
     * Revision of the bindings of the class when the test was generated.
     */
    revision: number;
}

/**
 * Latest incident resolution status for this test case. Inlined so clients can render the
 * current incident status without an additional lookup per test case.
 *
 * Schema to capture test case resolution status.
 */
export interface TestCaseResolutionStatus {
    /**
     * Human-readable summary of the test failure that opened the incident, denormalized from
     * the failed test case result so incident listings do not need a per-incident result lookup.
     */
    failureSummary?: string;
    /**
     * Unique identifier of this failure instance
     */
    id?: string;
    /**
     * List of metrics associated with the test case resolution.
     */
    metrics?: Array<any[] | boolean | number | number | null | MetricObject | string>;
    /**
     * Severity failure for the test associated with the resolution.
     */
    severity?: Severities;
    /**
     * Sequence ID for a failure status. Statuses belonging to the same sequence will have the
     * same ID. Unique across a failure cycle, i.e. new -> ack -> ... -> resolved.
     */
    stateId?: string;
    /**
     * Test case reference
     */
    testCaseReference?: EntityReference;
    /**
     * Details of the test case failure status.
     */
    testCaseResolutionStatusDetails?: Assigned;
    /**
     * Status of Test Case Acknowledgement.
     */
    testCaseResolutionStatusType: TestCaseResolutionStatusTypes;
    /**
     * Timestamp on which the failure was created.
     */
    timestamp?: number;
    /**
     * Time when test case resolution was updated.
     */
    updatedAt?: number;
    /**
     * User who updated the test case failure status.
     */
    updatedBy?: EntityReference;
}

export interface MetricObject {
    /**
     * Name of the metric.
     */
    name?: string;
    /**
     * Value of the metric.
     */
    value?: number;
    [property: string]: any;
}

/**
 * Severity failure for the test associated with the resolution.
 *
 * Test case resolution status type.
 */
export enum Severities {
    Severity1 = "Severity1",
    Severity2 = "Severity2",
    Severity3 = "Severity3",
    Severity4 = "Severity4",
    Severity5 = "Severity5",
}

/**
 * Details of the test case failure status.
 *
 * test case failure details for assigned failures
 *
 * test case failure details for resolved failures
 */
export interface Assigned {
    /**
     * User working on failure resolution.
     *
     * Assignee of the incident at resolution.
     */
    assignee?: EntityReference;
    /**
     * User who resolved the test case failure.
     */
    resolvedBy?: EntityReference;
    /**
     * Test case failure resolution comment.
     */
    testCaseFailureComment?: string;
    /**
     * Reason of Test Case resolution.
     */
    testCaseFailureReason?: TestCaseFailureReasonType;
}

/**
 * Reason of Test Case resolution.
 *
 * Reason of Test Case initial failure.
 */
export enum TestCaseFailureReasonType {
    Duplicates = "Duplicates",
    FalsePositive = "FalsePositive",
    MissingData = "MissingData",
    Other = "Other",
    OutOfBounds = "OutOfBounds",
}

/**
 * Status of Test Case Acknowledgement.
 *
 * Test case resolution status type.
 */
export enum TestCaseResolutionStatusTypes {
    ACK = "Ack",
    Assigned = "Assigned",
    New = "New",
    Resolved = "Resolved",
}

/**
 * This schema defines the parameter values that can be passed for a Test Case.
 */
export interface TestCaseParameterValue {
    /**
     * name of the parameter. Must match the parameter names in testCaseParameterDefinition
     */
    name?: string;
    /**
     * value to be passed for the Parameters. These are input from Users. We capture this in
     * string and convert during the runtime.
     */
    value?: string;
    [property: string]: any;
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
 * Latest test case result obtained for this test case.
 *
 * Schema to capture test case result.
 */
export interface TestCaseResult {
    /**
     * Failure threshold the run was judged by, as configured when it executed. Absent for a run
     * recorded before the snapshot existed, whose threshold cannot be recovered.
     */
    appliedThreshold?: TestCaseAppliedThreshold;
    /**
     * Upper bound the test case asked for when the run executed, before the failure threshold
     * widened it into `maxBound`. Absent for a run that recorded no threshold snapshot.
     */
    configuredMaxBound?: number;
    /**
     * Lower bound the test case asked for when the run executed, before the failure threshold
     * widened it into `minBound`. Absent for a run that recorded no threshold snapshot.
     */
    configuredMinBound?: number;
    /**
     * List of dimensional test results. Only populated when the test case has dimensionColumns
     * specified.
     */
    dimensionResults?: TestCaseDimensionResult[];
    /**
     * Wall-clock time the test case run took, in milliseconds.
     */
    duration?: number;
    /**
     * Structured error details when the run was aborted by an error.
     */
    errorDetails?: TestCaseErrorDetails;
    /**
     * Which rows the run was measured on. Absent for a run that recorded no scope.
     */
    evaluationScope?: TestCaseEvaluationScope;
    /**
     * Number of rows that failed.
     */
    failedRows?: number;
    /**
     * Percentage of rows that failed.
     */
    failedRowsPercentage?: number;
    /**
     * Unique identifier of this failure instance
     */
    id?: string;
    /**
     * Incident State ID associated with this result. This association happens when the result
     * is created, and will stay there even when the incident is resolved.
     */
    incidentId?: string;
    /**
     * Upper bound limit for the test case result as defined in the test definition.
     */
    maxBound?: number;
    /**
     * Lower bound limit for the test case result as defined in the test definition.
     */
    minBound?: number;
    /**
     * Number of rows that passed.
     */
    passedRows?: number;
    /**
     * Percentage of rows that passed.
     */
    passedRowsPercentage?: number;
    /**
     * Details of test case results.
     */
    result?: string;
    /**
     * sample data to capture rows/columns that didn't match the expressed testcase.
     */
    sampleData?: string;
    /**
     * Test case that this result is for.
     */
    testCase?: EntityReference;
    /**
     * Fully qualified name of the test case.
     */
    testCaseFQN?: string;
    /**
     * Status of Test Case run.
     */
    testCaseStatus?: TestCaseStatus;
    /**
     * Test definition that this result is for.
     */
    testDefinition?:  EntityReference;
    testResultValue?: TestResultValue[];
    /**
     * Data one which test case result is taken.
     */
    timestamp: number;
    [property: string]: any;
}

/**
 * Failure threshold the run was judged by, as configured when it executed. Absent for a run
 * recorded before the snapshot existed, whose threshold cannot be recovered.
 *
 * The failure threshold a test case run was judged by, as the evaluator read it while the
 * run executed. Recorded by the agent that ran the test and never re-read from the test
 * case afterwards: an edit between the run and the result being stored would otherwise be
 * attributed to the run.
 *
 * Failure threshold the parent run was judged by, as configured when it executed. Every
 * dimension of a run shares it.
 */
export interface TestCaseAppliedThreshold {
    /**
     * Whether this run used a failure tolerance. False when the execution mode did not apply
     * one, such as columnValuesToBeInSet with matchEnum disabled. When false, value and unit do
     * not explain the verdict. An absent snapshot means applicability is unknown.
     */
    applied?: boolean;
    unit?:    ThresholdUnit;
    /**
     * Deviation the run tolerated before it was reported as failed. `0` tolerated nothing.
     */
    value?: number;
}

/**
 * How a failure threshold reads: `ABSOLUTE` for a raw deviation, `PERCENTAGE` for a share
 * of what it applies to.
 */
export enum ThresholdUnit {
    Absolute = "ABSOLUTE",
    Percentage = "PERCENTAGE",
}

/**
 * Test case result for dimensional analysis - supports both single and multi-dimensional
 * groupings
 */
export interface TestCaseDimensionResult {
    /**
     * Failure threshold the parent run was judged by, as configured when it executed. Every
     * dimension of a run shares it.
     */
    appliedThreshold?: TestCaseAppliedThreshold;
    /**
     * Upper bound the test case asked for when the run executed, before the failure threshold
     * widened it into `maxBound`.
     */
    configuredMaxBound?: number;
    /**
     * Lower bound the test case asked for when the run executed, before the failure threshold
     * widened it into `minBound`.
     */
    configuredMinBound?: number;
    /**
     * Composite key for API filtering: 'region=mumbai' or 'region=mumbai,product=laptop'
     */
    dimensionKey: string;
    /**
     * Array of dimension name-value pairs for this result (e.g., [{'name': 'region', 'value':
     * 'mumbai'}, {'name': 'product', 'value': 'laptop'}])
     */
    dimensionValues: DimensionValue[];
    /**
     * Which rows the parent run was measured on. Every dimension of a run shares it.
     */
    evaluationScope?: TestCaseEvaluationScope;
    /**
     * Whether this dimension has fewer rows than the test case's `minRowsPerDimension`. Its
     * status is still reported, but it does not fail the test case under the `ANY_DIMENSION`
     * policy.
     */
    excludedFromRollUp?: boolean;
    /**
     * Number of rows that failed for this dimension combination
     */
    failedRows?: number;
    /**
     * Percentage of rows that failed for this dimension combination
     */
    failedRowsPercentage?: number;
    /**
     * Unique identifier of this dimensional result instance
     */
    id: string;
    /**
     * Impact score indicating the significance of this dimension for revealing data quality
     * variations. Higher scores indicate dimensions with more significant quality issues
     * considering both failure rate and data volume.
     */
    impactScore?: number;
    /**
     * Upper bound this dimension was evaluated against: the configured bound, widened by the
     * failure threshold or learned by dynamic assertion when either applies.
     */
    maxBound?: number;
    /**
     * Lower bound this dimension was evaluated against: the configured bound, widened by the
     * failure threshold or learned by dynamic assertion when either applies.
     */
    minBound?: number;
    /**
     * Number of rows that passed for this dimension combination
     */
    passedRows?: number;
    /**
     * Percentage of rows that passed for this dimension combination
     */
    passedRowsPercentage?: number;
    /**
     * Details of test case results for this dimension combination
     */
    result?: string;
    /**
     * Reference to the test case for efficient querying of dimensional time series
     */
    testCase?: EntityReference;
    /**
     * Reference to the parent TestCaseResult execution that generated this dimensional result
     */
    testCaseResultId: string;
    /**
     * Status of the test for this dimension combination
     */
    testCaseStatus: TestCaseStatus;
    /**
     * Test result values for this dimension combination
     */
    testResultValue?: TestResultValue[];
    /**
     * Timestamp when the dimensional test result was captured (same as parent TestCaseResult)
     */
    timestamp: number;
}

/**
 * A single dimension name-value pair for dimensional test results
 */
export interface DimensionValue {
    /**
     * Name of the dimension (e.g., 'column', 'region', 'tier')
     */
    name: string;
    /**
     * Value for this dimension (e.g., 'address', 'US', 'gold')
     */
    value: string;
}

/**
 * Which rows the parent run was measured on. Every dimension of a run shares it.
 *
 * Which rows a test case run was measured on. The verdict is the subset's: nothing
 * extrapolates it back to the table.
 *
 * Which rows the run was measured on. Absent for a run that recorded no scope.
 */
export interface TestCaseEvaluationScope {
    executionSource?: TableExecutionSource;
    /**
     * Column the partition filter was applied on.
     */
    partitionColumnName?: string;
    /**
     * Whether the rows read were restricted to a partition. False when the test runs its own
     * SQL, which ignores the configured partition.
     */
    partitioned?: boolean;
    /**
     * Size of the sample read, in the unit `profileSampleType` names.
     */
    profileSample?: number;
    /**
     * Whether `profileSample` is a percentage of the table or a number of rows. Read only when
     * `sampled` is true.
     */
    profileSampleType?: ProfileSampleType;
    /**
     * Whether the run read a sample of the table. False when the test runs its own SQL, which
     * ignores the configured sample.
     */
    sampled?: boolean;
}

/**
 * Whether `profileSample` is a percentage of the table or a number of rows. Read only when
 * `sampled` is true.
 *
 * Type of Profile Sample (percentage or rows)
 */
export enum ProfileSampleType {
    Percentage = "PERCENTAGE",
    Rows = "ROWS",
}

/**
 * Status of the test for this dimension combination
 *
 * Status of Test Case run.
 *
 * Status of the test case.
 */
export enum TestCaseStatus {
    Aborted = "Aborted",
    Failed = "Failed",
    Queued = "Queued",
    Success = "Success",
}

/**
 * Schema to capture test case result values.
 */
export interface TestResultValue {
    /**
     * name of the value
     */
    name?: string;
    /**
     * predicted value
     */
    predictedValue?: string;
    /**
     * test result value
     */
    value?: string;
    [property: string]: any;
}

/**
 * Structured error details when the run was aborted by an error.
 *
 * Structured details of the error that aborted a test case run.
 */
export interface TestCaseErrorDetails {
    /**
     * Type of the error, e.g. the exception class name.
     */
    errorType?: string;
    /**
     * Human-readable error message.
     */
    message?: string;
    /**
     * Formatted stack trace of the error.
     */
    stackTrace?: string;
}

/**
 * TestSuite is a set of test cases grouped together to capture data quality tests against
 * data entities.
 */
export interface TestSuite {
    /**
     * Indicates if the test suite is basic, i.e., the parent suite of a test and linked to an
     * entity. Set on the backend.
     */
    basic?: boolean;
    /**
     * Entity reference the test suite needs to execute the test against. Only applicable if the
     * test suite is basic.
     */
    basicEntityReference?: EntityReference;
    /**
     * Change that lead to this version of the entity.
     */
    changeDescription?: ChangeDescription;
    /**
     * TestSuite mock connection, since it needs to implement a Service.
     */
    connection?: TestSuiteConnection;
    /**
     * Reference to the data contract that this test suite is associated with.
     */
    dataContract?: EntityReference;
    /**
     * When `true` indicates the entity has been soft deleted.
     */
    deleted?: boolean;
    /**
     * Description of the test suite.
     */
    description?: string;
    /**
     * Display Name that identifies this test suite.
     */
    displayName?: string;
    /**
     * Domains the test Suite belongs to. When not set, the test Suite inherits the domain from
     * the table it belongs to.
     */
    domains?: EntityReference[];
    /**
     * DEPRECATED in 1.6.2: Use 'basic'
     */
    executable?: boolean;
    /**
     * DEPRECATED in 1.6.2: Use 'basicEntityReference'.
     */
    executableEntityReference?: EntityReference;
    /**
     * FullyQualifiedName same as `name`.
     */
    fullyQualifiedName?: string;
    /**
     * Link to the resource corresponding to this entity.
     */
    href?: string;
    /**
     * Unique identifier of this test suite instance.
     */
    id?: string;
    /**
     * Change that lead to this version of the entity.
     */
    incrementalChangeDescription?: ChangeDescription;
    /**
     * Link to the ingestion pipeline that ingested this entity.
     */
    ingestionRunner?: EntityReference;
    /**
     * Indicates if the test suite is inherited from a parent entity.
     */
    inherited?: boolean;
    /**
     * Name that identifies this test suite.
     */
    name: string;
    /**
     * Owners of this TestCase definition.
     */
    owners?: EntityReference[];
    /**
     * References to pipelines deployed for this Test Suite to execute the tests.
     */
    pipelines?: EntityReference[];
    /**
     * List of reviewers for this entity.
     */
    reviewers?: EntityReference[];
    /**
     * Type of database service such as MySQL, BigQuery, Snowflake, Redshift, Postgres...
     */
    serviceType?: ServiceType;
    /**
     * Summary of the previous day test cases execution for this test suite.
     */
    summary?: TestSummary;
    /**
     * Tags for this test suite. This is an inherited field from the parent entity if the
     * testSuite is native.
     */
    tags?: TagLabel[];
    /**
     * Summary of test case execution
     */
    testCaseResultSummary?: Array<any[] | boolean | number | number | null | TestCaseResultSummaryObject | string>;
    /**
     * Result of the test connection.
     */
    testConnectionResult?: TestConnectionResult;
    tests?:                EntityReference[];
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
     * Metadata version of the entity.
     */
    version?: number;
}

/**
 * TestSuite mock connection, since it needs to implement a Service.
 */
export interface TestSuiteConnection {
    config?: null;
    [property: string]: any;
}

/**
 * Type of database service such as MySQL, BigQuery, Snowflake, Redshift, Postgres...
 */
export enum ServiceType {
    TestSuite = "TestSuite",
}

/**
 * Summary of the previous day test cases execution for this test suite.
 *
 * Schema to capture test case execution summary.
 */
export interface TestSummary {
    /**
     * Number of test cases that aborted.
     */
    aborted?:           number;
    columnTestSummary?: ColumnTestSummaryDefinition[];
    /**
     * Number of test cases that failed.
     */
    failed?: number;
    /**
     * Number of test cases that are queued for execution.
     */
    queued?: number;
    /**
     * Number of test cases that passed.
     */
    success?: number;
    /**
     * Total number of test cases.
     */
    total?: number;
    [property: string]: any;
}

/**
 * Schema to capture test case execution summary at the column level.
 */
export interface ColumnTestSummaryDefinition {
    /**
     * Number of test cases that aborted.
     */
    aborted?:    number;
    entityLink?: string;
    /**
     * Number of test cases that failed.
     */
    failed?: number;
    /**
     * Number of test cases that are queued for execution.
     */
    queued?: number;
    /**
     * Number of test cases that passed.
     */
    success?: number;
    /**
     * Total number of test cases.
     */
    total?: number;
    [property: string]: any;
}

export interface TestCaseResultSummaryObject {
    /**
     * Status of the test case.
     */
    status?: TestCaseStatus;
    /**
     * Name of the test case.
     */
    testCaseName?: string;
    /**
     * Timestamp of the test case execution.
     */
    timestamp?: number;
    [property: string]: any;
}

/**
 * Result of the test connection.
 *
 * TestConnectionResult is the definition that will encapsulate result of running the test
 * connection steps.
 */
export interface TestConnectionResult {
    /**
     * Last time that the test connection was executed
     */
    lastUpdatedAt?: number;
    /**
     * Test Connection Result computation status.
     */
    status?: StatusType;
    /**
     * Steps to test the connection. Order matters.
     */
    steps: TestConnectionStepResult[];
}

/**
 * Test Connection Result computation status.
 *
 * Enum defining possible Test Connection Result status
 */
export enum StatusType {
    Failed = "Failed",
    Running = "Running",
    Successful = "Successful",
}

/**
 * Function that tests one specific element of the service. E.g., listing schemas, lineage,
 * or tags.
 */
export interface TestConnectionStepResult {
    /**
     * Classified, actionable explanation of a failure, separate from the raw errorLog.
     */
    diagnosis?: Diagnosis;
    /**
     * Wall-clock time the step took, in milliseconds.
     */
    durationMs?: number;
    /**
     * In case of failed step, this field would contain the actual error faced during the step.
     */
    errorLog?: string;
    /**
     * The command or statement the step actually ran, when applicable.
     */
    executedCommand?: string;
    /**
     * Is this step mandatory to be passed?
     */
    mandatory: boolean;
    /**
     * Results or exceptions to be shared after running the test. This message comes from the
     * test connection definition
     */
    message?: string;
    /**
     * Name of the step being tested
     */
    name: string;
    /**
     * Did the step pass successfully?
     */
    passed: boolean;
    /**
     * Human-readable summary of what the step found on success.
     */
    resultSummary?: string;
    /**
     * Why a step did not run, when status is Skipped.
     */
    skipReason?: SkipReason;
    /**
     * Lifecycle state of this step.
     */
    status?: Status;
}

/**
 * Classified, actionable explanation of a failure, separate from the raw errorLog.
 */
export interface Diagnosis {
    /**
     * Link to relevant documentation.
     */
    docUrl?: string;
    /**
     * What the user can do to fix it.
     */
    remediation?: string;
    /**
     * Short statement of what went wrong.
     */
    title?: string;
}

/**
 * Why a step did not run, when status is Skipped.
 */
export enum SkipReason {
    ConnectionNotEstablished = "ConnectionNotEstablished",
    NotImplemented = "NotImplemented",
}

/**
 * Lifecycle state of this step.
 */
export enum Status {
    Failed = "Failed",
    Passed = "Passed",
    Queued = "Queued",
    Running = "Running",
    Skipped = "Skipped",
    Warning = "Warning",
}
