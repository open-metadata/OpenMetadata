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
 * Structured form of the materialized AI context shared by members of a Persona.
 */
export interface PersonaContext {
    /**
     * Stable definition hash followed by a content hash for detecting a changed materialization.
     */
    fingerprint?: string;
    generatedAt?: number;
    manifest?:    ManifestEntry[];
    persona?:     EntityReference;
    /**
     * The persona's prompt from its context definition; absent when unset or while the context
     * is disabled. Carried only here because consumers treat the markdown document as reference
     * data, not instructions.
     */
    prompt?:          string;
    rules?:           RuleResult[];
    searchScope?:     SearchScope;
    sharedKnowledge?: SharedKnowledge;
    /**
     * Whether selection stopped before all caller-visible matches were counted, at least one
     * selected entity was compacted or omitted, or required knowledge exceeded the configured
     * budget.
     */
    truncated?: boolean;
}

/**
 * An entity that was compacted or omitted because the global character budget was exhausted.
 */
export interface ManifestEntry {
    entityType:         string;
    fullyQualifiedName: string;
    reason:             Reason;
}

export enum Reason {
    Compact = "compact",
    Omitted = "omitted",
}

/**
 * This schema defines the EntityReference type used for referencing an entity.
 * EntityReference is used for capturing relationships from one entity to another. For
 * example, a table has an attribute called database of type EntityReference that captures
 * the relationship of a table `belongs to a` database.
 *
 * For a metric found by find_context, the parent metric it is a variant of.
 *
 * Resolved first-class relationship type.
 *
 * Reference to the related glossary term.
 *
 * Reference (id, name, type) to the service the asset belongs to, when applicable.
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
 * Materialization result for one persona context rule.
 */
export interface RuleResult {
    entities?:     AIContext[];
    entityType?:   string;
    manifestOnly?: number;
    /**
     * Total matches visible to the caller. Absent when selection stopped at maxAssets before
     * all candidates were checked; the document is then truncated.
     */
    matched?:         number;
    renderedCompact?: number;
    renderedFull?:    number;
    ruleName?:        string;
}

/**
 * AI Context (also called a Context Profile) for a data asset. A normalized, LLM-ready
 * projection of an asset's structural signals and the business knowledge attached to it
 * (glossary terms, metrics, Context Center articles). It is assembled server-side so any
 * agent can pull the full context for an asset of any type (table, dashboard, pipeline,
 * topic, ...) in a single call to give strong signals to downstream tasks such as SQL
 * generation. The common envelope (identity, knowledge, lineage) applies to every entity
 * type; the type-specific structural details live under `assetContext`.
 */
export interface AIContext {
    /**
     * Context Center articles and knowledge pills attached to the asset.
     */
    articles?: KnowledgeItem[];
    /**
     * Type-specific structural context for the asset.
     */
    assetContext?: AssetContext;
    description?:  string;
    displayName?:  string;
    /**
     * Immediate downstream lineage (fully qualified names).
     */
    downstream?: string[];
    /**
     * Immediate downstream lineage edges with optional column mappings. Supplements the
     * downstream fully qualified name list.
     */
    downstreamEdges?: LineageEdgeContext[];
    /**
     * Entity type of the asset (table, dashboard, pipeline, topic, ...).
     */
    entityType?: string;
    /**
     * Content fingerprint of this context, including attached knowledge, used to detect
     * staleness.
     */
    fingerprint?: string;
    /**
     * Fully qualified name of the asset this context describes.
     */
    fullyQualifiedName?: string;
    /**
     * Time at which this context was assembled.
     */
    generatedAt?: number;
    /**
     * Approved glossary terms attached to the asset itself. Column-level definitions are
     * preserved on each fieldContext.glossaryTerms.
     */
    glossaryTerms?: KnowledgeItem[];
    /**
     * Unique identifier of the asset this context describes.
     */
    id?: string;
    /**
     * Metrics associated with the asset.
     */
    metrics?: KnowledgeItem[];
    /**
     * Name of the asset this context describes.
     */
    name?: string;
    /**
     * Runtime signals (profiled shape + data-quality standing) for query construction and
     * answer qualification.
     */
    observability?: Observability;
    /**
     * Owners (users/teams) of the asset.
     */
    owners?: EntityReference[];
    /**
     * Canonical URI of the asset this context describes (the OKF `resource` frontmatter key).
     */
    resource?: string;
    /**
     * Reference (id, name, type) to the service the asset belongs to, when applicable.
     */
    service?: EntityReference;
    /**
     * Service type of the asset's service (e.g. Snowflake, BigQuery).
     */
    serviceType?: string;
    /**
     * Classification tags and tier applied to the asset (tag fully qualified names).
     */
    tags?: string[];
    /**
     * Immediate upstream lineage (fully qualified names).
     */
    upstream?: string[];
    /**
     * Immediate upstream lineage edges with optional column mappings. Supplements the upstream
     * fully qualified name list.
     */
    upstreamEdges?: LineageEdgeContext[];
}

/**
 * A single piece of business knowledge attached to the asset (glossary term definition,
 * metric definition, or Context Center article/pill).
 */
export interface KnowledgeItem {
    /**
     * For a metric found by find_context, how many non-deleted variants (child metrics) it has.
     */
    childrenCount?: number;
    /**
     * The definition, business rule, metric expression, or article body for this item. May be a
     * bounded lead excerpt when contentTruncated is true, or null when omitted to stay within
     * the context budget.
     */
    content?: string;
    /**
     * True when content is a lead excerpt or has been omitted to fit the context budget; fetch
     * the full body with get_entity_details using this item's fullyQualifiedName and
     * include=["content"].
     */
    contentTruncated?:   boolean;
    displayName?:        string;
    fullyQualifiedName?: string;
    /**
     * Unique identifier of the knowledge entity.
     */
    id?:   string;
    name?: string;
    /**
     * For a metric found by find_context, the parent metric it is a variant of.
     */
    parent?: EntityReference;
    /**
     * True when read-time trust signals indicate this item may no longer reflect the asset it
     * is attached to (e.g. the asset changed after the knowledge was last updated, or the
     * asset's data-quality tests are failing). Absent means no staleness signal.
     */
    stale?: boolean;
    /**
     * Machine-readable reasons for the stale flag (e.g. assetUpdated, dataQualityFailing).
     */
    staleReasons?: string[];
    /**
     * The entity type of the knowledge item.
     */
    type?: Type;
}

/**
 * The entity type of the knowledge item.
 */
export enum Type {
    ContextMemory = "contextMemory",
    GlossaryTerm = "glossaryTerm",
    Metric = "metric",
    Page = "page",
}

/**
 * Type-specific structural context for the asset.
 *
 * Type-specific structural context, selected by the asset's entity type. Metrics carry
 * their generic expression, semantic fields and source assets alongside conceptContext. New
 * asset types are added as optional sub-contexts without breaking existing consumers.
 */
export interface AssetContext {
    conceptContext?: ConceptContext;
    dashboard?:      DashboardContext;
    generic?:        GenericAssetContext;
    pipeline?:       PipelineContext;
    table?:          TableContext;
    topic?:          TopicContext;
}

/**
 * A business concept's definition and its physical bindings, related metrics and
 * saved-query evidence. Counts include only caller-visible bindings, including those
 * omitted by the response caps.
 */
export interface ConceptContext {
    bindings?:   ConceptBinding[];
    definition?: string;
    evidence?:   ConceptEvidence[];
    /**
     * Metrics only: the SQL conditions the metric is defined under, each to be applied with the
     * definition. The number is wrong without them.
     */
    filters?: string[];
    /**
     * Metrics only: the time grain the metric is reported at (DAY, MONTH, ...).
     */
    granularity?: string;
    /**
     * Applied or related metrics with their expressions, sharing the envelope's knowledge
     * budget.
     */
    metrics?:      KnowledgeItem[];
    relatedTerms?: TermRelation[];
    synonyms?:     string[];
    /**
     * Number of caller-visible assets with bindings, before the ten-asset cap. Counting stops
     * after 500 candidate assets, so the value is a lower bound when that scan cap is reached.
     */
    totalAssets?: number;
    /**
     * Number of caller-visible asset and column bindings, before the per-asset and asset-count
     * caps. A lower bound when the 500-candidate scan cap is reached.
     */
    totalBindings?: number;
    /**
     * True when bindings were omitted by the ten-asset or 25-bindings-per-asset cap, or when
     * the 500-candidate scan cap stopped counting early.
     */
    truncated?: boolean;
    /**
     * Metrics only: the unit the value is measured in. The custom unit when unitOfMeasurement
     * is OTHER, otherwise the unitOfMeasurement value.
     */
    unit?: string;
}

/**
 * One asset or column that realizes a glossary term or supplies a metric. Profiles and
 * samples are permission checked and PII masked.
 */
export interface ConceptBinding {
    assetFqn:  string;
    assetType: string;
    /**
     * Fully qualified column name. Absent for an asset-level binding.
     */
    column?:   string;
    dataType?: string;
    profile?:  ColumnProfileSummary;
    /**
     * Latest profiled row count of the bound table, repeated on each of its bindings. Present
     * only for tables whose data profile the caller may view.
     */
    rowCount?: number;
    /**
     * Up to ten stored sample values for this column, available only with VIEW_SAMPLE_DATA and
     * existing PII masking. These are representative samples, not the complete value set.
     */
    sampleValues?: any[];
}

/**
 * Latest profiled shape of a column: the signals an LLM needs to write accurate filters
 * (null ratio, cardinality, observed value bounds).
 */
export interface ColumnProfileSummary {
    /**
     * Top observed values with counts and percentages (plus an 'Others' bucket), when the
     * profiler computed it — lets an agent write exact filter predicates.
     */
    cardinalityDistribution?: CardinalityDistribution;
    /**
     * Number of distinct values observed.
     */
    distinctCount?: number;
    /**
     * Observed maximum value (numeric/date columns).
     */
    max?: string;
    /**
     * Mean value (numeric/date columns; the profiler stores string-length stats here for text
     * columns).
     */
    mean?: number;
    /**
     * Median value (numeric/date columns; the profiler stores string-length stats here for text
     * columns).
     */
    median?: number;
    /**
     * Observed minimum value (numeric/date columns).
     */
    min?:  string;
    name?: string;
    /**
     * Fraction of rows where this column is null (0..1).
     */
    nullProportion?: number;
    /**
     * Fraction of rows whose value occurs exactly once (0..1) — near 1 suggests a
     * key/identifier column.
     */
    uniqueProportion?: number;
}

/**
 * Top observed values with counts and percentages (plus an 'Others' bucket), when the
 * profiler computed it — lets an agent write exact filter predicates.
 *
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
 * A caller-visible, non-deleted saved Query linked by id through the concept's source
 * memories.
 */
export interface ConceptEvidence {
    fullyQualifiedName?: string;
    id?:                 string;
    lastRunAt?:          number;
    /**
     * Last execution status, only when recorded by the query provider. Absence means unknown,
     * not successful.
     */
    lastRunStatus?:  string;
    query?:          string;
    queryTruncated?: boolean;
}

/**
 * This schema defines the TermRelation type used for establishing typed semantic
 * relationships between glossary terms.
 */
export interface TermRelation {
    /**
     * Time the relationship was first persisted.
     */
    createdAt?: number;
    /**
     * User who first authored or imported the relationship.
     */
    createdBy?: string;
    /**
     * Unique identifier of this relation edge.
     */
    id?: string;
    /**
     * How this relation edge originated. Defaults to 'Manual'.
     */
    provenance?: Provenance;
    /**
     * Resolved first-class relationship type.
     */
    relationshipType?: EntityReference;
    /**
     * Type of the relation (e.g., 'broader', 'narrower', 'synonym', 'relatedTo'). Defaults to
     * 'relatedTo' for backward compatibility.
     */
    relationType?: string;
    /**
     * Approval status of this relation edge.
     */
    status?: EntityStatus;
    /**
     * Reference to the related glossary term.
     */
    term: EntityReference;
}

/**
 * How this relation edge originated. Defaults to 'Manual'.
 *
 * How this relation edge originated.
 */
export enum Provenance {
    AISuggested = "AiSuggested",
    Imported = "Imported",
    Inferred = "Inferred",
    Manual = "Manual",
}

/**
 * Approval status of this relation edge.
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
 * Dashboard-specific context: the charts it renders, its data models, and the tables it is
 * ultimately backed by.
 */
export interface DashboardContext {
    /**
     * Fully qualified names of the charts on this dashboard.
     */
    charts?: string[];
    /**
     * Fully qualified names of the data models backing this dashboard.
     */
    dataModels?: string[];
    project?:    string;
    /**
     * Fully qualified names of upstream tables that feed this dashboard.
     */
    sourceTables?: string[];
}

/**
 * Fallback structural context for asset types without a dedicated context (container,
 * mlmodel, searchIndex, storedProcedure, apiEndpoint, ...). Holds the asset's
 * fields/columns and an optional definition (DDL, code, or query).
 */
export interface GenericAssetContext {
    /**
     * DDL, stored-procedure code, or query text backing this asset, when available.
     */
    definition?: string;
    /**
     * Dimensions available when slicing a metric. Omitted when the metric declares none.
     */
    dimensions?: MetricDimension[];
    fields?:     FieldContext[];
    /**
     * Non-blank SQL conditions defining a metric. Every condition applies together with the
     * definition; render as one AND conjunction.
     */
    filters?: string[];
    /**
     * Measures and their aggregations used by a metric. Omitted when the metric declares none.
     */
    measures?: MetricMeasure[];
    /**
     * Distinct related metric FQNs already admitted to the visible, bounded concept metrics
     * list. References only, without duplicating their content.
     */
    relatedMetrics?: string[];
    /**
     * True when metric dimensions, measures, related FQNs or the complete filter group were
     * omitted to fit the shared knowledge budget or the existing 50-item limit. Retained
     * entries are complete; a filter group is kept in full or omitted in full. Fetch the metric
     * entity for complete semantic declarations. The conceptContext contract and default
     * concept Markdown are unchanged.
     */
    semanticFieldsTruncated?: boolean;
    /**
     * Fully qualified names of upstream assets, when known.
     */
    sourceAssets?: string[];
}

/**
 * A dimension associated with a metric from a semantic layer.
 */
export interface MetricDimension {
    /**
     * Description of the dimension.
     */
    description?: string;
    /**
     * Expression used to compute the dimension.
     */
    expression?: string;
    /**
     * Fully qualified name of the dimension, in the format 'metricFQN.dimension.<name>'.
     */
    fullyQualifiedName?: string;
    /**
     * Name of the dimension.
     */
    name: string;
    /**
     * Type of the dimension.
     */
    type?: DimensionType;
}

/**
 * Type of the dimension.
 */
export enum DimensionType {
    Categorical = "CATEGORICAL",
    Time = "TIME",
}

/**
 * Compact, query-relevant description of a field. Reused across the columnar/field-bearing
 * asset types (table columns, topic schema fields, search-index fields, ML features,
 * container columns, API request/response fields).
 */
export interface FieldContext {
    /**
     * Field-level constraint (e.g. PRIMARY_KEY, NOT_NULL), when applicable.
     */
    constraint?: string;
    dataType?:   string;
    /**
     * Raw data-type enum name of the field (e.g. VARCHAR, BIGINT — a ColumnDataType value for
     * table columns), for programmatic type branching. `dataType` may carry the source display
     * form (e.g. varchar(255)).
     */
    dataTypeEnum?: string;
    description?:  string;
    /**
     * Approved, caller-visible glossary definitions bound to this field, rather than to the
     * whole asset.
     */
    glossaryTerms?: KnowledgeItem[];
    name?:          string;
}

/**
 * A measure associated with a metric from a semantic layer.
 */
export interface MetricMeasure {
    /**
     * Aggregation function for the measure (e.g., sum, count, average).
     */
    aggregation?: string;
    /**
     * Description of the measure.
     */
    description?: string;
    /**
     * Expression used to compute the measure.
     */
    expression?: string;
    /**
     * Fully qualified name of the measure, in the format 'metricFQN.measure.<name>'.
     */
    fullyQualifiedName?: string;
    /**
     * Name of the measure.
     */
    name: string;
}

/**
 * Pipeline-specific context: its tasks and the assets it reads from and writes to.
 */
export interface PipelineContext {
    scheduleInterval?: string;
    /**
     * Fully qualified names of assets this pipeline writes to.
     */
    sinkAssets?: string[];
    /**
     * Fully qualified names of assets this pipeline reads from.
     */
    sourceAssets?: string[];
    tasks?:        FieldContext[];
}

/**
 * Table-specific structural context (schema, keys, joins) that gives strong signals for SQL
 * generation.
 */
export interface TableContext {
    columns?: FieldContext[];
    /**
     * The dbt/DDL model that produces this table (type, path, and defining SQL), when available.
     */
    dataModel?:     TableDataModel;
    foreignKeys?:   ForeignKey[];
    frequentJoins?: JoinHint[];
    /**
     * Column names the table is partitioned on.
     */
    partitionColumns?: string[];
    /**
     * Column names forming the primary key.
     */
    primaryKey?: string[];
    /**
     * A permission-filtered preview of stored sample data, masked when the caller lacks PII
     * access. The AI context returns at most 10 rows.
     */
    sampleData?: TableData;
    /**
     * DDL for tables and views, when available.
     */
    schemaDefinition?: string;
}

/**
 * The dbt/DDL model that produces this table (type, path, and defining SQL), when
 * available.
 *
 * The data model that produces a table — the dbt (or DDL) model behind it: its type, where
 * the model file lives, and the SQL that defines the table. A strong signal for how the
 * table is built and what logic it encodes.
 */
export interface TableDataModel {
    /**
     * Model type that produced the table (e.g. DBT or DDL).
     */
    modelType?: string;
    /**
     * Path to the model definition file (e.g. the dbt `.sql` model path).
     */
    path?: string;
    /**
     * The dbt project the model belongs to, when applicable.
     */
    sourceProject?: string;
    /**
     * SQL that defines the table: the compiled dbt/DDL model SQL when available, otherwise the
     * raw templated model SQL. May be bounded server-side.
     */
    sql?: string;
}

/**
 * A foreign-key relationship derived from a table's constraints. Provides explicit join
 * keys to other tables.
 */
export interface ForeignKey {
    /**
     * Local column names participating in the foreign key.
     */
    columns?: string[];
    /**
     * Fully qualified names of the referenced columns in the parent table(s).
     */
    referredColumns?: string[];
    /**
     * Cardinality of the relationship (e.g. MANY_TO_ONE).
     */
    relationshipType?: string;
}

/**
 * An empirical join between a column of this table and a column of another table, derived
 * from observed query usage. A strong, data-driven signal for how tables are joined in
 * practice.
 */
export interface JoinHint {
    /**
     * Local column name on this table.
     */
    column?: string;
    /**
     * Number of observed joins over the recorded window.
     */
    joinCount?: number;
    /**
     * Fully qualified name of the column this column is frequently joined with.
     */
    joinedWith?: string;
}

/**
 * A permission-filtered preview of stored sample data, masked when the caller lacks PII
 * access. The AI context returns at most 10 rows.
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
 * Topic-specific context: its message schema and partitioning.
 */
export interface TopicContext {
    cleanupPolicies?: string[];
    partitions?:      number;
    schemaFields?:    FieldContext[];
    schemaType?:      string;
}

/**
 * One immediate lineage edge of the asset: the neighboring asset's fully qualified name
 * plus the column-level mappings recorded on the edge, when available.
 */
export interface LineageEdgeContext {
    /**
     * Column-level lineage recorded on this edge, capped server-side; fetch the full graph with
     * the get_entity_lineage tool.
     */
    columns?: ColumnLineage[];
    /**
     * True when column-level lineage was truncated at the server-side per-edge cap; fetch the
     * full graph with the get_entity_lineage tool.
     */
    columnsTruncated?: boolean;
    /**
     * Fully qualified name of the neighboring upstream or downstream asset.
     */
    fullyQualifiedName?: string;
}

export interface ColumnLineage {
    /**
     * One or more source columns identified by fully qualified column name used by
     * transformation function to create destination column.
     */
    fromColumns?: string[];
    /**
     * Transformation function applied to source columns to create destination column. That is
     * `function(fromColumns) -> toColumn`.
     */
    function?: string;
    /**
     * Destination column identified by fully qualified column name created by the
     * transformation of source columns.
     */
    toColumn?: string;
    /**
     * Structured transformation subtype (e.g., IDENTITY, TRANSFORMATION, AGGREGATION, FILTER,
     * JOIN, GROUP_BY, SORT, WINDOW, CONDITIONAL).
     */
    transformationSubtype?: string;
    /**
     * Structured transformation type (e.g., DIRECT, INDIRECT).
     */
    transformationType?: string;
    [property: string]: any;
}

/**
 * Runtime signals (profiled shape + data-quality standing) for query construction and
 * answer qualification.
 *
 * Runtime signals about the asset: its profiled shape (for constructing accurate queries)
 * and its data-quality/incident standing (for qualifying answers). Volatile — assembled on
 * read, not part of the semantic embedding.
 */
export interface Observability {
    columnProfiles?: ColumnProfileSummary[];
    dataQuality?:    DataQuality;
    /**
     * Timestamp of the latest profile run.
     */
    profiledAt?: number;
    /**
     * Sample size the profile ran on — a percentage when profileSampleType is PERCENTAGE,
     * otherwise an absolute row count. Absent when the profile ran on the full dataset.
     */
    profileSample?: number;
    /**
     * Interpretation of profileSample: PERCENTAGE or ROWS.
     */
    profileSampleType?: string;
    /**
     * Latest profiled row count.
     */
    rowCount?: number;
}

/**
 * Data-quality standing of the asset, so an agent can caveat its answer when tests are
 * failing or an incident is open.
 */
export interface DataQuality {
    aborted?: number;
    failed?:  number;
    /**
     * Number of currently-open (unresolved) data-quality incidents on the asset.
     */
    openIncidents?: number;
    passed?:        number;
    total?:         number;
}

/**
 * Default search scope built from the persona's filteredInSearch rules. Consumers apply
 * queryFilter to every AI search so the persona only sees the entities its rules select,
 * instead of preloading them into the document.
 */
export interface SearchScope {
    /**
     * Distinct entity types named by the contributing rules. An entity type absent from this
     * list is outside the scope entirely.
     */
    entityTypes?: string[];
    /**
     * Ready-to-use Elasticsearch query DSL string unioning every contributing rule. Empty when
     * the persona has no filteredInSearch rules, in which case search is unscoped.
     */
    queryFilter?: string;
    /**
     * The contributing rules, kept for display and debugging.
     */
    rules?: SearchScopeRule[];
}

/**
 * One filteredInSearch rule contributing to the persona search scope.
 */
export interface SearchScopeRule {
    entityType: string;
    /**
     * Elasticsearch query DSL string configured on the rule. Empty selects every entity of the
     * configured type.
     */
    queryFilter?: string;
    ruleName:     string;
}

/**
 * Distinct knowledge referenced by selected assets, rendered once in full in the document
 * appendix.
 */
export interface SharedKnowledge {
    articles?:      KnowledgeItem[];
    glossaryTerms?: KnowledgeItem[];
    metrics?:       KnowledgeItem[];
}
