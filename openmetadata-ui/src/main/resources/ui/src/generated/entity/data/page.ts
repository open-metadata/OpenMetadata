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
 * This schema defines the type of Page.
 */
export interface Page {
    /**
     * Attachments for the Knowledge Page
     */
    attachments?: Asset[];
    /**
     * Certification of the Knowledge Page.
     */
    certification?: AssetCertification;
    /**
     * Change that lead to this version of the entity.
     */
    changeDescription?: ChangeDescription;
    /**
     * Children of this Knowledge Center.
     */
    children?: EntityReference[];
    /**
     * Count of immediate children glossary terms.
     */
    childrenCount?: number;
    /**
     * List of data products this entity is part of.
     */
    dataProducts?: EntityReference[];
    /**
     * When true the page is in the archive: readers, search and agents no longer get it, and it
     * can be restored.
     */
    deleted?: boolean;
    /**
     * Description of a Knowledge Page.
     */
    description?: string;
    /**
     * Display Name that identifies this Knowledge Page. It could be title or label.
     */
    displayName?: string;
    /**
     * Fully qualified name of the domains the Knowledge Page belongs to.
     */
    domains?: EntityReference[];
    /**
     * List of users who are updating the entity
     */
    editors?: EntityReference[];
    /**
     * Lifecycle stage of the page.
     */
    entityStatus?: EntityStatus;
    /**
     * Entity extension data with custom attributes added to the entity.
     */
    extension?: any;
    /**
     * Statistics from the most recent knowledge-pill extraction run on this page's body.
     */
    extractionStats?: ExtractionStats;
    /**
     * Followers of this Knowledge Page.
     */
    followers?: EntityReference[];
    /**
     * Fully qualified name of a Knowledge Page.
     */
    fullyQualifiedName?: string;
    /**
     * Link to this Knowledge Page resource.
     */
    href?: string;
    /**
     * Unique identifier of the Knowledge Page.
     */
    id?: string;
    /**
     * Bot user that performed the action on behalf of the actual user.
     */
    impersonatedBy?: string;
    /**
     * Change that lead to this version of the entity.
     */
    incrementalChangeDescription?: ChangeDescription;
    /**
     * Number of knowledge pills (context memories) extracted from this page.
     */
    memoryCount?: number;
    /**
     * Name of Knowledge Page belongs to
     */
    name: string;
    /**
     * Whether this article has a body but its memories were never extracted, so it shows as Not
     * processed. Computed on read and never stored.
     */
    neverExtracted?: boolean;
    /**
     * Owners of this Knowledge Page.
     */
    owners?: EntityReference[];
    /**
     * Knowledge Page Schema
     */
    page: Article;
    /**
     * Type of the Knowledge Page.
     */
    pageType: PageType;
    /**
     * Parent of this Knowledege Center.
     */
    parent?: EntityReference;
    /**
     * Error message from the most recent failed knowledge-pill extraction run, if any.
     */
    processingError?: string;
    /**
     * Status of the most recent knowledge-pill extraction run on this article's body.
     */
    processingStatus?: PageProcessingStatus;
    /**
     * Related Entities for the Knowledge Page
     */
    relatedEntities?: EntityReference[];
    /**
     * User references of the reviewers for this tag.
     */
    reviewers?: EntityReference[];
    /**
     * Tags for this SQL query.
     */
    tags?: TagLabel[];
    /**
     * Last update time corresponding to the new version of the entity in Unix epoch time
     * milliseconds.
     */
    updatedAt?: number;
    /**
     * User who updated the Knowledge Page.
     */
    updatedBy?: string;
    /**
     * Metadata version of the entity.
     */
    version?: number;
    /**
     * Votes for this Knowledge Page.
     */
    votes?: Votes;
}

/**
 * Represents an uploaded asset record (e.g. an image, pdf or attachment) for an entity.
 */
export interface Asset {
    /**
     * Type of the asset.
     */
    assetType?: AssetType;
    /**
     * SHA-256 of the file's bytes, hex-encoded. Two uploads with the same checksum hold the
     * same file.
     */
    checksum?: string;
    /**
     * MIME type of the asset.
     */
    contentType?: string;
    /**
     * Structure and statistics of a tabular file, absent until the Query Runner has read it.
     */
    dataProfile?: TabularProfile;
    /**
     * When `true` indicates the entity has been marked for permanent deletion.
     */
    deleted?: boolean;
    /**
     * Link to the entity that this asset belongs to.
     */
    entityLink: string;
    /**
     * File extension of the asset.
     */
    extension?: string;
    /**
     * The original file name of the asset.
     */
    fileName: string;
    /**
     * Fully qualified name of a data asset the attachment belongsTo`.
     */
    fullyQualifiedName?: string;
    /**
     * Unique identifier of the asset.
     */
    id: string;
    /**
     * File size in bytes.
     */
    size?: number;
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
     * URL where the asset is accessible.
     */
    url?: string;
}

/**
 * Type of the asset.
 *
 * This schema defines the type used for describing different types of Attachments.
 */
export enum AssetType {
    External = "External",
    Inline = "Inline",
}

/**
 * Structure and statistics of a tabular file, absent until the Query Runner has read it.
 *
 * How the Query Runner reads a tabular file, taken once after the upload by the worker that
 * later queries it.
 */
export interface TabularProfile {
    /**
     * Why the file could not be read, when the read failed. A profile with an error has no
     * relations.
     */
    error?:     string;
    readAt?:    number;
    relations?: TabularRelation[];
}

/**
 * One relation the Query Runner registers from a tabular file: the file itself for a CSV,
 * one per sheet for a workbook.
 */
export interface TabularRelation {
    columns?: TabularColumn[];
    /**
     * Relation name, as registered for a file uploaded under its own name.
     */
    name: string;
    /**
     * Row and column counts of the relation, in the shape a table's profile has.
     */
    profile?: TableProfile;
}

/**
 * One column of a relation read from a tabular file.
 */
export interface TabularColumn {
    /**
     * The column's type as the engine that read the file names it, for example BIGINT or
     * VARCHAR.
     */
    dataType?: string;
    name:      string;
    /**
     * Statistics of the column's values, in the shape a table column's profile has. Filled as
     * far as the read goes: counts, null share, distinct count, min, max and mean, and for a
     * text column its most frequent values as the cardinality distribution (at most fifty, most
     * frequent first).
     */
    profile?: ColumnProfile;
}

/**
 * Statistics of the column's values, in the shape a table column's profile has. Filled as
 * far as the read goes: counts, null share, distinct count, min, max and mean, and for a
 * text column its most frequent values as the cardinality distribution (at most fifty, most
 * frequent first).
 *
 * This schema defines the type to capture the table's column profile.
 */
export interface ColumnProfile {
    cardinalityDistribution?: CardinalityDistribution;
    /**
     * Custom Metrics profile list bound to a column.
     */
    customMetrics?: CustomMetricProfile[];
    /**
     * Number of values that contain distinct values.
     */
    distinctCount?: number;
    /**
     * Proportion of distinct values in a column.
     */
    distinctProportion?: number;
    /**
     * No.of Rows that contain duplicates in a column.
     */
    duplicateCount?:  number;
    executionSource?: TableExecutionSource;
    /**
     * First quartile of a column.
     */
    firstQuartile?: number;
    /**
     * Histogram of a column.
     */
    histogram?: any[] | boolean | HistogramClass | number | number | null | string;
    /**
     * Inter quartile range of a column.
     */
    interQuartileRange?: number;
    /**
     * Maximum value in a column.
     */
    max?: number | string;
    /**
     * Maximum string length in a column.
     */
    maxLength?: number;
    /**
     * Avg value in a column.
     */
    mean?: number;
    /**
     * Median of a column.
     */
    median?: number;
    /**
     * Minimum value in a column.
     */
    min?: number | string;
    /**
     * Minimum string length in a column.
     */
    minLength?: number;
    /**
     * Missing count is calculated by subtracting valuesCount - validCount.
     */
    missingCount?: number;
    /**
     * Missing Percentage is calculated by taking percentage of validCount/valuesCount.
     */
    missingPercentage?: number;
    /**
     * Column Name.
     */
    name: string;
    /**
     * Non parametric skew of a column.
     */
    nonParametricSkew?: number;
    /**
     * No.of null values in a column.
     */
    nullCount?: number;
    /**
     * No. of null and empty string values in a column.
     */
    nullMissingCount?: number;
    /**
     * No.of null value proportion in columns.
     */
    nullProportion?: number;
    /**
     * Standard deviation of a column.
     */
    stddev?: number;
    /**
     * Median value in a column.
     */
    sum?: number;
    /**
     * First quartile of a column.
     */
    thirdQuartile?: number;
    /**
     * Timestamp on which profile is taken.
     */
    timestamp: number;
    /**
     * No. of unique values in the column.
     */
    uniqueCount?: number;
    /**
     * Proportion of number of unique values in a column.
     */
    uniqueProportion?: number;
    /**
     * Total count of valid values in this column.
     */
    validCount?: number;
    /**
     * Total count of the values in this column.
     */
    valuesCount?: number;
    /**
     * Percentage of values in this column with respect to row count.
     */
    valuesPercentage?: number;
    /**
     * Variance of a column.
     */
    variance?: number;
}

/**
 * Cardinality distribution showing top categories with an 'Others' bucket.
 */
export interface CardinalityDistribution {
    /**
     * Flag indicating that all values in the column are unique, so no distribution is
     * calculated.
     */
    allValuesUnique?: boolean;
    /**
     * List of category names including 'Others'.
     */
    categories?: string[];
    /**
     * List of counts corresponding to each category.
     */
    counts?: number[];
    /**
     * List of percentages corresponding to each category.
     */
    percentages?: number[];
}

/**
 * Profiling results of a Custom Metric.
 */
export interface CustomMetricProfile {
    /**
     * Custom metric name.
     */
    name?: string;
    /**
     * Profiling results for the metric.
     */
    value?: number;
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

export interface HistogramClass {
    /**
     * Boundaries of Histogram.
     */
    boundaries?: any[];
    /**
     * Frequencies of Histogram.
     */
    frequencies?: any[];
}

/**
 * Row and column counts of the relation, in the shape a table's profile has.
 *
 * This schema defines the type to capture the table's data profile.
 */
export interface TableProfile {
    /**
     * No.of columns in the table.
     */
    columnCount?: number;
    /**
     * Table creation time.
     */
    createDateTime?: Date;
    /**
     * Custom Metrics profile list bound to a column.
     */
    customMetrics?:   CustomMetricProfile[];
    executionSource?: TableExecutionSource;
    /**
     * Percentage of data or no. of rows we want to execute the profiler and tests on
     */
    profileSample?:     number;
    profileSampleType?: ProfileSampleType;
    /**
     * No.of rows in the table. This is always executed on the whole table.
     */
    rowCount?: number;
    /**
     * Table size in GB
     */
    sizeInByte?: number;
    /**
     * Timestamp on which profile is taken.
     */
    timestamp: number;
}

/**
 * Type of Profile Sample (percentage or rows)
 */
export enum ProfileSampleType {
    Percentage = "PERCENTAGE",
    Rows = "ROWS",
}

/**
 * Certification of the Knowledge Page.
 *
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
 * Children of this Knowledge Center.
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
 * Parent of this Knowledege Center.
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
 * Lifecycle stage of the page.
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
 * Statistics from the most recent knowledge-pill extraction run on this page's body.
 *
 * Statistics from the most recent knowledge-pill extraction run.
 */
export interface ExtractionStats {
    /**
     * Number of chunks the LLM successfully processed.
     */
    chunksProcessed?: number;
    /**
     * Number of chunks the document text splits into.
     */
    chunksTotal?: number;
    /**
     * Time of the last extraction run in Unix epoch time milliseconds.
     */
    lastExtractedAt?: number;
    /**
     * Number of knowledge pills persisted by the run.
     */
    pillsCreated?: number;
    /**
     * Hash of the source content used for the most recent extraction. Lets the processing
     * engine skip re-extraction when the content is unchanged.
     */
    sourceHash?: string;
}

/**
 * Knowledge Page Schema
 *
 * Article Knowledge Page
 *
 * Quick Link Knowledge Page Store.
 */
export interface Article {
    /**
     * The publication date of the article.
     */
    publicationDate?: Date;
    /**
     * An array of related articles.
     */
    relatedArticles?: EntityReference[];
    /**
     * The URL or destination of the Quick Link.
     */
    url?: string;
}

/**
 * Type of the Knowledge Page.
 *
 * Type of the Knowledge Page. A Folder only holds other pages: it has no body, is never
 * extracted into memories and is not given to agents as knowledge. Its `page` payload is an
 * empty object.
 */
export enum PageType {
    Article = "Article",
    Folder = "Folder",
    QuickLink = "QuickLink",
}

/**
 * Status of the most recent knowledge-pill extraction run on this article's body.
 *
 * Status of the asynchronous knowledge-pill extraction for an article's body. Distinct from
 * the governance entityStatus.
 */
export enum PageProcessingStatus {
    Failed = "Failed",
    Processed = "Processed",
    Processing = "Processing",
    Queued = "Queued",
}

/**
 * Votes for this Knowledge Page.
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
