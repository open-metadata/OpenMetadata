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
 * One pipeline's progress update multiplexed onto a service-scoped SSE stream.
 */
export interface ServiceProgressEvent {
    /**
     * The per-run progress update
     */
    event: ProgressUpdate;
    /**
     * The ingestion pipeline (agent) this run belongs to. Populated on the DISCOVERY event that
     * opens a run, so the UI can discover a newly created agent without a separate lookup.
     */
    ingestionPipeline?: IngestionPipeline;
    /**
     * Fully qualified name of the ingestion pipeline this event belongs to
     */
    pipelineFqn: string;
    /**
     * Pipeline run ID
     */
    runId: string;
}

/**
 * The per-run progress update
 *
 * Real-time progress update for SSE streaming during ingestion pipeline execution
 */
export interface ProgressUpdate {
    /**
     * FQN of the entity currently being processed
     */
    currentEntity?: string;
    /**
     * Estimated seconds until the run completes; null when not yet computable
     */
    estimatedSecondsRemaining?: number | null;
    /**
     * Run-level counters that survive scope pruning (e.g. Database, DatabaseSchema, Workspace).
     * Each carries done and an optional upfront total.
     */
    globalCounters?: GlobalCounter[];
    /**
     * Human-readable status message
     */
    message?: string;
    /**
     * Root of the hierarchical progress tree for this run
     */
    progress?: ProgressNode;
    /**
     * Pipeline run ID
     */
    runId: string;
    /**
     * Name of the current step
     */
    stepName?: string;
    /**
     * When this update was created
     */
    timestamp: number;
    /**
     * Monotonic count of leaf assets ingested so far (tables + stored procedures + other leaf
     * entities). Survives scope pruning and is present on the terminal PIPELINE_COMPLETE event,
     * so it carries the run's final asset total.
     */
    totalAssetsIngested?: number | null;
    /**
     * Type of progress update
     */
    updateType: ProgressUpdateType;
}

export interface GlobalCounter {
    done?:       number;
    entityType?: string;
    /**
     * Completed entities recovered from checkpoints, included in done
     */
    restored?: number;
    total?:    number | null;
}

/**
 * Root of the hierarchical progress tree for this run
 *
 * One node of the hierarchical progress tree. A node counts its direct children (root
 * counts databases, a database counts schemas, a schema counts tables).
 */
export interface ProgressNode {
    /**
     * Opened and not yet complete
     */
    active?: boolean;
    /**
     * Active or relevant child nodes only
     */
    children?: ProgressNode[];
    /**
     * Type of children this node counts (Database, DatabaseSchema, Table, ...)
     */
    entityType?: string;
    /**
     * Number of children, or null when the producer was iterated lazily
     */
    expected?: number | null;
    /**
     * Display name of this node (database or schema name; empty for the run root)
     */
    label?: string;
    /**
     * Active children beyond the per-parent display cap
     */
    overflow?: number;
    /**
     * Children completed
     */
    processed?: number;
}

/**
 * Type of progress update
 */
export enum ProgressUpdateType {
    Discovery = "DISCOVERY",
    Error = "ERROR",
    PipelineComplete = "PIPELINE_COMPLETE",
    Processing = "PROCESSING",
    StepComplete = "STEP_COMPLETE",
}

/**
 * The ingestion pipeline (agent) this run belongs to. Populated on the DISCOVERY event that
 * opens a run, so the UI can discover a newly created agent without a separate lookup.
 *
 * Ingestion Pipeline Config is used to set up a DAG and deploy. This entity is used to
 * setup metadata/quality pipelines on Apache Airflow.
 */
export interface IngestionPipeline {
    airflowConfig: AirflowConfig;
    /**
     * Type of the application when pipelineType is 'application'.
     */
    applicationType?: string;
    /**
     * Change that led to this version of the entity.
     */
    changeDescription?: ChangeDescription;
    /**
     * When `true` indicates the entity has been soft deleted.
     */
    deleted?: boolean;
    /**
     * Indicates if the workflow has been successfully deployed to Airflow.
     */
    deployed?: boolean;
    /**
     * Description of the Pipeline.
     */
    description?: string;
    /**
     * Display Name that identifies this Pipeline.
     */
    displayName?: string;
    /**
     * Domains the asset belongs to. When not set, the asset inherits the domain from the parent
     * it belongs to.
     */
    domains?: EntityReference[];
    /**
     * True if the pipeline is ready to be run in the next schedule. False if it is paused.
     */
    enabled?: boolean;
    /**
     * Enable real-time log streaming to the OpenMetadata server. When enabled, ingestion logs
     * will be automatically shipped to the server's configured log storage backend (S3 or
     * compatible).
     */
    enableStreamableLogs?: boolean;
    /**
     * Followers of this entity.
     */
    followers?: EntityReference[];
    /**
     * Name that uniquely identifies a Pipeline.
     */
    fullyQualifiedName?: string;
    /**
     * Link to this ingestion pipeline resource.
     */
    href?: string;
    /**
     * Unique identifier that identifies this pipeline.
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
     * The ingestion agent responsible for executing the ingestion pipeline.
     */
    ingestionRunner?: EntityReference;
    /**
     * Set the logging level for the workflow.
     */
    loggerLevel?: LogLevels;
    /**
     * Name that identifies this pipeline instance uniquely.
     */
    name:                          string;
    openMetadataServerConnection?: OpenMetadataConnection;
    /**
     * Owners of this Pipeline.
     */
    owners?: EntityReference[];
    /**
     * List of the most recent executions and status for the Pipeline.
     */
    pipelineStatuses?: PipelineStatus[];
    pipelineType:      PipelineType;
    /**
     * The processing engine responsible for executing the ingestion pipeline logic.
     */
    processingEngine?: EntityReference;
    provider?:         ProviderType;
    /**
     * Control if we want to flag the workflow as failed if we encounter any processing errors.
     */
    raiseOnError?: boolean;
    /**
     * Link to the service (such as database, messaging, storage services, etc. for which this
     * ingestion pipeline ingests the metadata from.
     */
    service?:     EntityReference;
    sourceConfig: SourceConfig;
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
 * Properties to configure the Airflow pipeline that will run the workflow.
 */
export interface AirflowConfig {
    /**
     * Concurrency of the Pipeline.
     */
    concurrency?: number;
    /**
     * Email to notify workflow status.
     */
    email?: string;
    /**
     * End Date of the pipeline.
     */
    endDate?: Date;
    /**
     * Maximum Number of active runs.
     */
    maxActiveRuns?: number;
    /**
     * pause the pipeline from running once the deploy is finished successfully.
     */
    pausePipeline?: boolean;
    /**
     * Run past executions if the start date is in the past.
     */
    pipelineCatchup?: boolean;
    /**
     * Timezone in which pipeline going to be scheduled.
     */
    pipelineTimezone?: string;
    /**
     * Retry pipeline in case of failure.
     */
    retries?: number;
    /**
     * Delay between retries in seconds.
     */
    retryDelay?: number;
    /**
     * Scheduler Interval for the pipeline in cron format.
     */
    scheduleInterval?: string;
    /**
     * Start date of the pipeline.
     */
    startDate?: Date;
    /**
     * Default view in Airflow.
     */
    workflowDefaultView?: string;
    /**
     * Default view Orientation in Airflow.
     */
    workflowDefaultViewOrientation?: string;
    /**
     * Timeout for the workflow in seconds.
     */
    workflowTimeout?: number;
}

/**
 * Change that led to this version of the entity.
 *
 * Description of the change.
 *
 * Change that lead to this version of the entity.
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
 * Domains the asset belongs to. When not set, the asset inherits the domain from the parent
 * it belongs to.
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
 * The ingestion agent responsible for executing the ingestion pipeline.
 *
 * The processing engine responsible for executing the ingestion pipeline logic.
 *
 * Link to the service (such as database, messaging, storage services, etc. for which this
 * ingestion pipeline ingests the metadata from.
 *
 * Service to be modified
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
 * Set the logging level for the workflow.
 *
 * Supported logging levels
 */
export enum LogLevels {
    Debug = "DEBUG",
    Error = "ERROR",
    Info = "INFO",
    Warn = "WARN",
}

/**
 * OpenMetadata Connection Config
 */
export interface OpenMetadataConnection {
    /**
     * OpenMetadata server API version to use.
     */
    apiVersion?: string;
    /**
     * OpenMetadata Server Authentication Provider.
     */
    authProvider?: AuthProvider;
    /**
     * Cluster name to differentiate OpenMetadata Server instance
     */
    clusterName?: string;
    /**
     * Regex to only include/exclude databases that matches the pattern.
     */
    databaseFilterPattern?: FilterPattern;
    /**
     * Configuration for Sink Component in the OpenMetadata Ingestion Framework.
     */
    elasticsSearch?: OpenMetadataServerConnectionElasticsSearch;
    /**
     * Validate Openmetadata Server & Client Version.
     */
    enableVersionValidation?: boolean;
    extraHeaders?:            { [key: string]: string };
    /**
     * Force the overwriting of any entity during the ingestion.
     */
    forceEntityOverwriting?: boolean;
    /**
     * OpenMetadata Server Config. Must include API end point ex: http://localhost:8585/api
     */
    hostPort: string;
    /**
     * Include Dashboards for Indexing
     */
    includeDashboards?: boolean;
    /**
     * Include Database Services for Indexing
     */
    includeDatabaseServices?: boolean;
    /**
     * Include Glossary Terms for Indexing
     */
    includeGlossaryTerms?: boolean;
    /**
     * Include Messaging Services for Indexing
     */
    includeMessagingServices?: boolean;
    /**
     * Include MlModels for Indexing
     */
    includeMlModels?: boolean;
    /**
     * Include Pipelines for Indexing
     */
    includePipelines?: boolean;
    /**
     * Include Pipeline Services for Indexing
     */
    includePipelineServices?: boolean;
    /**
     * Include Tags for Policy
     */
    includePolicy?: boolean;
    /**
     * Include Tables for Indexing
     */
    includeTables?: boolean;
    /**
     * Include Tags for Indexing
     */
    includeTags?: boolean;
    /**
     * Include Teams for Indexing
     */
    includeTeams?: boolean;
    /**
     * Include Topics for Indexing
     */
    includeTopics?: boolean;
    /**
     * Include Users for Indexing
     */
    includeUsers?: boolean;
    /**
     * Limit the number of records for Indexing.
     */
    limitRecords?: number;
    /**
     * Regex to only include/exclude schemas that matches the pattern.
     */
    schemaFilterPattern?: FilterPattern;
    /**
     * Secrets Manager Loader for the Pipeline Service Client.
     */
    secretsManagerLoader?: SecretsManagerClientLoader;
    /**
     * Secrets Manager Provider for OpenMetadata Server.
     */
    secretsManagerProvider?: SecretsManagerProvider;
    /**
     * OpenMetadata Client security configuration.
     */
    securityConfig?: OpenMetadataJWTClientConfig;
    /**
     * SSL Configuration for OpenMetadata Server
     */
    sslConfig?: DbtSSLConfigClass;
    /**
     * If set to true, when creating a service during the ingestion we will store its Service
     * Connection. Otherwise, the ingestion will create a bare service without connection
     * details.
     */
    storeServiceConnection?: boolean;
    /**
     * Flag to enable Data Insight Extraction
     */
    supportsDataInsightExtraction?: boolean;
    /**
     * Flag to enable ElasticSearch Reindexing Extraction
     */
    supportsElasticSearchReindexingExtraction?: boolean;
    /**
     * Regex to only include/exclude tables that matches the pattern.
     */
    tableFilterPattern?: FilterPattern;
    /**
     * Service Type
     */
    type?: OpenmetadataType;
    /**
     * Flag to verify SSL Certificate for OpenMetadata Server.
     */
    verifySSL?: VerifySSL;
}

/**
 * OpenMetadata Server Authentication Provider.
 *
 * OpenMetadata Server Authentication Provider. Make sure configure same auth providers as
 * the one configured on OpenMetadata server.
 */
export enum AuthProvider {
    Auth0 = "auth0",
    AwsCognito = "aws-cognito",
    Azure = "azure",
    Basic = "basic",
    CustomOidc = "custom-oidc",
    Google = "google",
    LDAP = "ldap",
    Okta = "okta",
    Openmetadata = "openmetadata",
    Saml = "saml",
}

/**
 * Regex to only include/exclude databases that matches the pattern.
 *
 * Regex to only fetch entities that matches the pattern.
 *
 * Regex to only include/exclude schemas that matches the pattern.
 *
 * Regex to only include/exclude tables that matches the pattern.
 *
 * Regex to only include/exclude stored procedures that matches the pattern.
 *
 * Regex to only fetch databases that matches the pattern.
 *
 * Regex to only fetch tables or databases that matches the pattern.
 *
 * Regex to only fetch stored procedures that matches the pattern.
 *
 * Regex exclude tables or databases that matches the pattern.
 *
 * Regex exclude or include charts that matches the pattern.
 *
 * Regex to exclude or include dashboards that matches the pattern.
 *
 * Regex exclude or include data models that matches the pattern.
 *
 * Regex to exclude or include projects that matches the pattern.
 *
 * Regex to only fetch topics that matches the pattern.
 *
 * Regex to only compute metrics for entities that match the pattern
 *
 * Regex to only compute metrics for table that matches the given tag, tiers, gloassary
 * pattern.
 *
 * Regex exclude pipelines.
 *
 * Regex to only fetch MlModels with names matching the pattern.
 *
 * Regex to only fetch containers that matches the pattern.
 *
 * Regex to only fetch buckets (top-level containers) that match the pattern.
 *
 * Regex to only compute metrics for containers that matches the given tag, tiers, glossary
 * pattern.
 *
 * Regex to only include/exclude directories that matches the pattern.
 *
 * Regex to only include/exclude files that matches the pattern.
 *
 * Regex to only include/exclude spreadsheets that matches the pattern.
 *
 * Regex to only include/exclude worksheets that matches the pattern.
 *
 * Regex to only fetch search indexes that matches the pattern.
 *
 * Regex to only fetch api collections with names matching the pattern.
 *
 * Regex to only fetch api endpoints with names matching the pattern.
 *
 * Regex to exclude or include charts that matches the pattern.
 *
 * Regex to exclude or include data models (Omni topics) that matches the pattern.
 *
 * Regex to only include or exclude matching databases.
 *
 * Regex to only include or exclude matching schemas.
 *
 * Regex to only include or exclude matching tables.
 *
 * Regex to include or exclude Databend catalogs. Only the `default` catalog is currently
 * ingested.
 *
 * Regex to include or exclude Databend databases.
 *
 * Regex to include or exclude tables and views.
 *
 * Regex to only include/exclude schemas that matches the pattern. System schemas
 * (information_schema, _statistics_, sys) are excluded by default.
 *
 * Regex to include/exclude FHIR resource categories
 *
 * Regex to include/exclude FHIR resource types
 *
 * Regex to only include/exclude namespaces (sources/spaces) that match the pattern. In
 * Dremio Cloud, namespaces are mapped as databases.
 *
 * Regex to only include/exclude folders that match the pattern. In Dremio Cloud, folders
 * are mapped as schemas.
 *
 * Regex to only include/exclude tables that match the pattern.
 *
 * Regex to only include/exclude dictionaries (tables) that matches the pattern.
 *
 * Regex to only include/exclude IOMETE databases (e.g. 'default', 'finance_db') that match
 * the pattern. In IOMETE, a database corresponds to an OpenMetadata schema.
 *
 * Regex to only include/exclude InfoAreas that match the pattern.
 *
 * Regex to only include/exclude InfoProviders (ADSOs, CompositeProviders) that match the
 * pattern.
 *
 * Regex to only include/exclude node and relationship properties (columns) that match the
 * pattern, e.g. properties written back by graph algorithms.
 *
 * Regex to only fetch subjects/streams that match the pattern.
 *
 * Regex to only include/exclude domains that match the pattern.
 *
 * Regex to only include/exclude glossaries that match the pattern.
 *
 * Regex to filter MuleSoft applications by name.
 *
 * Regex to only include/exclude pipelines that matches the pattern.
 *
 * Regex to only include/exclude Process Chains that match the pattern.
 *
 * Regex exclude or include pipelines that match the pattern.
 *
 * Regex to only include/exclude directories that match the pattern.
 *
 * Regex to only include/exclude files that match the pattern.
 *
 * Regex to only fetch servers with names matching the pattern
 *
 * Regex to only fetch tags that matches the pattern.
 *
 * Regex to only fetch MCP servers with names matching the pattern.
 */
export interface FilterPattern {
    /**
     * List of strings/regex patterns to match and exclude only database entities that match.
     */
    excludes?: string[];
    /**
     * List of strings/regex patterns to match and include only database entities that match.
     */
    includes?: string[];
}

/**
 * Configuration for Sink Component in the OpenMetadata Ingestion Framework.
 */
export interface OpenMetadataServerConnectionElasticsSearch {
    config?: { [key: string]: any };
    /**
     * Type of sink component ex: metadata
     */
    type: string;
}

/**
 * Secrets Manager Loader for the Pipeline Service Client.
 *
 * OpenMetadata Secrets Manager Client Loader. Lets the client know how the Secrets Manager
 * Credentials should be loaded from the environment.
 */
export enum SecretsManagerClientLoader {
    Airflow = "airflow",
    Env = "env",
    Noop = "noop",
}

/**
 * Secrets Manager Provider for OpenMetadata Server.
 *
 * OpenMetadata Secrets Manager Provider. Make sure to configure the same secrets manager
 * providers as the ones configured on the OpenMetadata server.
 */
export enum SecretsManagerProvider {
    Aws = "aws",
    AwsSsm = "aws-ssm",
    AzureKv = "azure-kv",
    DB = "db",
    Gcp = "gcp",
    InMemory = "in-memory",
    Kubernetes = "kubernetes",
    ManagedAws = "managed-aws",
    ManagedAwsSsm = "managed-aws-ssm",
    ManagedAzureKv = "managed-azure-kv",
}

/**
 * OpenMetadata Client security configuration.
 *
 * openMetadataJWTClientConfig security configs.
 */
export interface OpenMetadataJWTClientConfig {
    /**
     * OpenMetadata generated JWT token.
     */
    jwtToken: string;
}

/**
 * SSL Configuration for OpenMetadata Server
 *
 * Client SSL configuration
 *
 * SSL Configuration details.
 *
 * CA certificate, client certificate, and private key for SSL validation. Required when
 * verifySSL is 'validate'.
 *
 * SSL Configuration details for DB2 connection. Provide CA certificate for server
 * validation, and optionally client certificate and key for mutual TLS authentication.
 *
 * SSL/TLS certificate configuration for client authentication. Provide CA certificate,
 * client certificate, and private key for mutual TLS authentication.
 *
 * The CA certificate that signed the certificate of the Dremio server. Used when Verify SSL
 * is 'validate'.
 *
 * SSL Configuration details. Provide the CA certificate to validate the Informix server
 * certificate. Paste the PEM content directly or upload the certificate file.
 *
 * Consumer Config SSL Config. Configuration for enabling SSL for the Consumer Config
 * connection.
 *
 * Schema Registry SSL Config. Configuration for enabling SSL for the Schema Registry
 * connection.
 *
 * TLS/SSL configuration for secure NATS connections.
 *
 * SSL Configuration for Prefect API connection.
 *
 * SSL certificate configuration for validating the server certificate when fetching dbt
 * artifacts.
 *
 * OpenMetadata Client configured to validate SSL certificates.
 */
export interface DbtSSLConfigClass {
    /**
     * The CA certificate used for SSL validation.
     */
    caCertificate?: string;
    /**
     * The SSL certificate used for client authentication.
     */
    sslCertificate?: string;
    /**
     * The private key associated with the SSL certificate.
     */
    sslKey?: string;
}

/**
 * Service Type
 *
 * OpenMetadata service type
 */
export enum OpenmetadataType {
    OpenMetadata = "OpenMetadata",
}

/**
 * Flag to verify SSL Certificate for OpenMetadata Server.
 *
 * Client SSL verification. Make sure to configure the SSLConfig if enabled.
 *
 * Client SSL verification.
 *
 * Client SSL verification. Use 'no-ssl' for plain HTTP, 'ignore' to skip certificate
 * validation, 'validate' to verify against a CA certificate.
 *
 * How the certificate of the Dremio server is checked when Host and Port is an https URL.
 * 'no-ssl' checks it against the trusted authorities of the system, 'ignore' does not check
 * it (self-signed certificate), 'validate' checks it against the CA Certificate of the SSL
 * Config.
 *
 * SSL/TLS verification mode when fetching dbt artifacts over HTTPS.
 */
export enum VerifySSL {
    Ignore = "ignore",
    NoSSL = "no-ssl",
    Validate = "validate",
}

/**
 * This defines runtime status of Pipeline.
 */
export interface PipelineStatus {
    /**
     * Pipeline configuration for this particular execution.
     */
    config?: { [key: string]: any };
    /**
     * endDate of the pipeline run for this particular execution.
     */
    endDate?: number;
    /**
     * Metadata for the pipeline status.
     */
    metadata?: { [key: string]: any };
    /**
     * Pipeline status denotes if its failed or succeeded.
     */
    pipelineState?: PipelineState;
    /**
     * Pipeline unique run ID.
     */
    runId?: string;
    /**
     * startDate of the pipeline run for this particular execution.
     */
    startDate?: number;
    /**
     * Ingestion Pipeline summary status. Informed at the end of the execution.
     */
    status?: StepSummary[];
    /**
     * executionDate of the pipeline run for this particular execution.
     */
    timestamp?: number;
    /**
     * User who triggered the run on demand, when known. Not set for scheduled runs.
     */
    triggeredBy?: string;
}

/**
 * Pipeline status denotes if its failed or succeeded.
 */
export enum PipelineState {
    Failed = "failed",
    PartialSuccess = "partialSuccess",
    Queued = "queued",
    Running = "running",
    Stopped = "stopped",
    Success = "success",
}

/**
 * Ingestion Pipeline summary status. Informed at the end of the execution.
 *
 * Summary for each step of the ingestion pipeline
 *
 * Defines the summary status of each step executed in an Ingestion Pipeline.
 */
export interface StepSummary {
    /**
     * Number of records with errors.
     */
    errors?: number;
    /**
     * Sample of errors encountered in the step
     */
    failures?: StackTraceError[];
    /**
     * Number of filtered records.
     */
    filtered?: number;
    /**
     * Step name
     */
    name: string;
    /**
     * Operation metrics by category (db_queries, api_calls) -> operation -> entityType ->
     * summary
     */
    operationMetrics?: { [key: string]: { [key: string]: { [key: string]: OperationMetric } } };
    /**
     * Detailed progress tracking by entity type (databases, schemas, tables, stored procedures)
     */
    progress?: { [key: string]: Progress };
    /**
     * Number of successfully processed records.
     */
    records?: number;
    /**
     * Total time spent processing and sinking data to OpenMetadata (milliseconds)
     */
    sinkTimeMs?: number;
    /**
     * Total time spent fetching data from source systems (milliseconds)
     */
    sourceTimeMs?: number;
    /**
     * Number of successfully updated records.
     */
    updated_records?: number;
    /**
     * Number of records raising warnings.
     */
    warnings?: number;
}

/**
 * Represents a failure status
 */
export interface StackTraceError {
    /**
     * Error being handled
     */
    error: string;
    /**
     * Name of the asset with the error
     */
    name: string;
    /**
     * Exception stack trace
     */
    stackTrace?: string;
}

export interface OperationMetric {
    /**
     * Average time per operation in milliseconds
     */
    avgTimeMs?: number;
    /**
     * Total number of operations
     */
    count?: number;
    /**
     * Maximum operation time in milliseconds
     */
    maxTimeMs?: number;
    /**
     * Minimum operation time in milliseconds
     */
    minTimeMs?: number;
    /**
     * Total time spent in milliseconds
     */
    totalTimeMs?: number;
    [property: string]: any;
}

export interface Progress {
    /**
     * Estimated remaining time in seconds for this entity type
     */
    estimatedRemainingSeconds?: number;
    /**
     * Number of entities processed
     */
    processed?: number;
    /**
     * Total number of entities discovered
     */
    total?: number;
    [property: string]: any;
}

/**
 * Type of Pipeline - metadata, usage
 */
export enum PipelineType {
    Application = "application",
    AutoClassification = "autoClassification",
    DataInsight = "dataInsight",
    Dbt = "dbt",
    ElasticSearchReindex = "elasticSearchReindex",
    Lineage = "lineage",
    Metadata = "metadata",
    PolicyAgent = "policyAgent",
    Profiler = "profiler",
    ReverseMetadata = "reverseMetadata",
    TestSuite = "TestSuite",
    Usage = "usage",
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
 * Additional connection configuration.
 */
export interface SourceConfig {
    config?: Pipeline;
}

/**
 * DatabaseService Metadata Pipeline Configuration.
 *
 * DatabaseService Query Usage Pipeline Configuration.
 *
 * DatabaseService Query Lineage Pipeline Configuration.
 *
 * DashboardService Metadata Pipeline Configuration.
 *
 * MessagingService Metadata Pipeline Configuration.
 *
 * MessagingService AutoClassification Pipeline Configuration.
 *
 * DatabaseService Profiler Pipeline Configuration.
 *
 * DatabaseService AutoClassification & Auto Classification Pipeline Configuration.
 *
 * PipelineService Metadata Pipeline Configuration.
 *
 * MlModelService Metadata Pipeline Configuration.
 *
 * StorageService Metadata Pipeline Configuration.
 *
 * StorageService AutoClassification Pipeline Configuration.
 *
 * DriveService Metadata Pipeline Configuration.
 *
 * SearchService Metadata Pipeline Configuration.
 *
 * TestSuite Pipeline Configuration.
 *
 * Data Insight Pipeline Configuration.
 *
 * DBT Pipeline Configuration.
 *
 * Application Pipeline Configuration.
 *
 * ApiService Metadata Pipeline Configuration.
 *
 * Apply a set of operations on a service
 *
 * McpService Metadata Pipeline Configuration.
 *
 * Policy Agent Pipeline Configuration. Applies access grants against the source system.
 */
export interface Pipeline {
    /**
     * Regex to only include/exclude databases that matches the pattern.
     *
     * Regex to only fetch databases that matches the pattern.
     */
    databaseFilterPattern?: FilterPattern;
    /**
     * Extract JSON schema from JSON columns by sampling data. This requires SELECT permission
     * on the tables. If disabled or if SELECT fails, JSON columns will be ingested without
     * schema information.
     */
    extractJsonSchema?: boolean;
    /**
     * Optional configuration to toggle the ingestion of source-specific custom properties (e.g.
     * Iceberg table properties) onto the entity extension. When disabled, no custom property
     * definitions are registered and no extension values are set.
     *
     * Optional configuration to toggle the ingestion of source-specific custom properties (e.g.
     * the app views, last run status, run time and refresh time of Hex projects) onto the
     * dashboard extension. The custom property definitions are shared by every dashboard in
     * OpenMetadata, so this is disabled by default.
     */
    includeCustomProperties?: boolean;
    /**
     * Optional configuration to toggle the DDL Statements ingestion.
     */
    includeDDL?: boolean;
    /**
     * Set the 'Include Owners' toggle to control whether to include owners to the ingested
     * entity if the owner email matches with a user stored in the OM server as part of metadata
     * ingestion. If the ingested entity already exists and has an owner, the owner will not be
     * overwritten.
     *
     * Enabling a flag will replace the current owner with a new owner from the source during
     * metadata ingestion, if the current owner is null. It is recommended to keep the flag
     * enabled to obtain the owner information during the first metadata ingestion.
     */
    includeOwners?: boolean;
    /**
     * Optional configuration to toggle the Stored Procedures ingestion.
     */
    includeStoredProcedures?: boolean;
    /**
     * Optional configuration to turn off fetching metadata for tables.
     */
    includeTables?: boolean;
    /**
     * Optional configuration to toggle the tags ingestion.
     */
    includeTags?: boolean;
    /**
     * Optional configuration to turn off fetching metadata for views.
     */
    includeViews?: boolean;
    /**
     * Use incremental Metadata extraction after the first execution. This is commonly done by
     * getting the changes from Audit tables on the supporting databases.
     */
    incremental?: IncrementalMetadataExtractionConfiguration;
    /**
     * Number of rows to sample for inferring JSON schema. A larger sample size provides more
     * accurate schema inference but increases query time.
     */
    jsonSchemaSampleSize?: number;
    /**
     * Optional configuration to soft delete databases in OpenMetadata if the source databases
     * are deleted. Also, if the database is deleted, all the associated entities like schemas,
     * tables, views, stored procedures, lineage, etc., with that database will be deleted
     */
    markDeletedDatabases?: boolean;
    /**
     * Optional configuration to soft delete schemas in OpenMetadata if the source schemas are
     * deleted. Also, if the schema is deleted, all the associated entities like tables, views,
     * stored procedures, lineage, etc., with that schema will be deleted
     */
    markDeletedSchemas?: boolean;
    /**
     * Optional configuration to soft delete stored procedures in OpenMetadata if the source
     * stored procedures are deleted. Also, if the stored procedures is deleted, all the
     * associated entities like lineage, etc., with that stored procedures will be deleted
     */
    markDeletedStoredProcedures?: boolean;
    /**
     * This is an optional configuration for enabling soft deletion of tables. When this option
     * is enabled, only tables that have been deleted from the source will be soft deleted, and
     * this will apply solely to the schema that is currently being ingested via the pipeline.
     * Any related entities such as test suites or lineage information that were associated with
     * those tables will also be deleted.
     */
    markDeletedTables?:       boolean;
    maxChildrenPerColumn?:    number;
    maxSchemaInferenceDepth?: number;
    /**
     * Set the 'Override Metadata' toggle to control whether to override the existing metadata
     * in the OpenMetadata server with the metadata fetched from the source. If the toggle is
     * set to true, the metadata fetched from the source will override the existing metadata in
     * the OpenMetadata server. If the toggle is set to false, the metadata fetched from the
     * source will not override the existing metadata in the OpenMetadata server. This is
     * applicable for fields like description, tags, owner and displayName
     *
     * Set the 'Override Metadata' toggle to control whether to override the existing metadata
     * in the OpenMetadata server with the metadata fetched from the source.
     */
    overrideMetadata?: boolean;
    /**
     * Advanced configuration for managing owners at multiple hierarchy levels (Service,
     * Database, Schema, Table) with custom mappings and inheritance rules.
     */
    ownerConfig?: OwnerConfiguration;
    /**
     * Configuration to tune how far we want to look back in query logs to process Stored
     * Procedures results.
     *
     * Configuration to tune how far we want to look back in query logs to process usage data.
     *
     * Configuration to tune how far we want to look back in query logs to process lineage data.
     */
    queryLogDuration?: number;
    /**
     * Configuration to set the timeout for parsing the query in seconds.
     */
    queryParsingTimeoutLimit?: number;
    /**
     * Regex to only include/exclude schemas that matches the pattern.
     *
     * Regex to only fetch tables or databases that matches the pattern.
     */
    schemaFilterPattern?: FilterPattern;
    /**
     * BigQuery daily shard grouping. Omitted configuration remains disabled.
     */
    shardedTables?: BigQueryShardedTables;
    /**
     * Regex to only include/exclude stored procedures that matches the pattern.
     *
     * Regex to only fetch stored procedures that matches the pattern.
     */
    storedProcedureFilterPattern?: FilterPattern;
    /**
     * Regex to only include/exclude tables that matches the pattern.
     *
     * Regex exclude tables or databases that matches the pattern.
     */
    tableFilterPattern?: FilterPattern;
    /**
     * Number of Threads to use in order to parallelize Table ingestion.
     *
     * Number of Threads to use in order to parallelize lineage ingestion.
     *
     * Number of Threads to use in order to parallelize Drive ingestion.
     */
    threads?: number;
    /**
     * Pipeline type
     */
    type?: ConfigType;
    /**
     * Regex will be applied on fully qualified name (e.g
     * service_name.db_name.schema_name.table_name) instead of raw name (e.g. table_name)
     *
     * Regex will be applied on fully qualified name (e.g
     * service_name.db_name.schema_name.table_name) instead of on the short name (e.g.
     * table_name). Short name is used as default.
     *
     * Regex will be applied on fully qualified name (e.g service_name.container_name) instead
     * of raw name (e.g. container_name)
     *
     * Regex will be applied on fully qualified name (e.g service_name.directory_name.file_name)
     * instead of raw name (e.g. file_name)
     */
    useFqnForFiltering?: boolean;
    /**
     * Configuration the condition to filter the query history.
     */
    filterCondition?: string;
    /**
     * Configuration to process query cost
     */
    processQueryCostAnalysis?: boolean;
    /**
     * Configuration to set the file path for query logs
     */
    queryLogFilePath?: string;
    /**
     * Configuration to set the limit for query logs
     */
    resultLimit?: number;
    /**
     * Temporary file name to store the query logs before processing. Absolute file path
     * required.
     */
    stageFileLocation?: string;
    /**
     * Set 'Cross Database Service Names' to process lineage with the database.
     */
    crossDatabaseServiceNames?: string[];
    /**
     * Handle Lineage for Snowflake Temporary and Transient Tables.
     */
    enableTempTableLineage?: boolean;
    /**
     * Set the 'Incremental Lineage Processing' toggle to control whether to process lineage
     * incrementally.
     */
    incrementalLineageProcessing?: boolean;
    /**
     * Set the 'Override View Lineage' toggle to control whether to override the existing view
     * lineage.
     */
    overrideViewLineage?: boolean;
    /**
     * Configuration to set the timeout for parsing the query in seconds.
     */
    parsingTimeoutLimit?: number;
    /**
     * Set the 'Process Cross Database Lineage' toggle to control whether to process table
     * lineage across different databases.
     */
    processCrossDatabaseLineage?: boolean;
    /**
     * Set the 'Process Query Lineage' toggle to control whether to process query lineage.
     */
    processQueryLineage?: boolean;
    /**
     * Set the 'Process Stored ProcedureLog Lineage' toggle to control whether to process stored
     * procedure lineage.
     */
    processStoredProcedureLineage?: boolean;
    /**
     * Set the 'Process View Lineage' toggle to control whether to process view lineage.
     */
    processViewLineage?: boolean;
    /**
     * Configuration for SQL query parser selection for lineage extraction.
     */
    queryParserConfig?: QueryParserConfig;
    /**
     * Regex exclude or include charts that matches the pattern.
     */
    chartFilterPattern?: FilterPattern;
    /**
     * Regex to exclude or include dashboards that matches the pattern.
     */
    dashboardFilterPattern?: FilterPattern;
    /**
     * Regex exclude or include data models that matches the pattern.
     */
    dataModelFilterPattern?: FilterPattern;
    /**
     * Optional configuration to toggle the ingestion of data models.
     */
    includeDataModels?: boolean;
    /**
     * Optional configuration to toggle direct lineage from a chart's upstream sources to the
     * chart, such as Looker Explore to Chart and Metabase Table to Chart. When disabled, the
     * charts are not looked up for this lineage and no direct edges are written, while the
     * lineage from those sources to the dashboard and the Dashboard to Chart lineage are still
     * created.
     */
    includeDirectChartLineage?: boolean;
    /**
     * Optional Configuration to include/exclude draft dashboards. By default it will include
     * draft dashboards
     */
    includeDraftDashboard?: boolean;
    /**
     * Optional configuration to toggle the ingestion of semantic-layer measures (e.g. LookML
     * measures) as first-class Metric entities. Metric names are unique across the whole
     * OpenMetadata instance, so this is disabled by default. Measures are discovered from the
     * data models that expose them, so this requires 'Include Data Models' to be enabled as
     * well.
     *
     * Optional configuration to toggle the ingestion of dbt semantic layer metrics.
     */
    includeMetrics?: boolean;
    /**
     * Optional configuration to toggle the ingestion of usage metadata for dashboards. When
     * enabled, usage statistics will be collected and ingested.
     */
    includeUsage?: boolean;
    /**
     * Details required to generate Lineage
     */
    lineageInformation?: LineageInformation;
    /**
     * Optional configuration to soft delete charts in OpenMetadata if the source charts are
     * deleted.
     */
    markDeletedCharts?: boolean;
    /**
     * Optional configuration to soft delete dashboards in OpenMetadata if the source dashboards
     * are deleted. Also, if the dashboard is deleted, all the associated entities like lineage,
     * etc., with that dashboard will be deleted
     */
    markDeletedDashboards?: boolean;
    /**
     * Optional configuration to soft delete data models in OpenMetadata if the source data
     * models are deleted. Also, if the data models is deleted, all the associated entities like
     * lineage, etc., with that data models will be deleted
     */
    markDeletedDataModels?: boolean;
    /**
     * Set the 'Override Lineage' toggle to control whether to override the existing lineage.
     */
    overrideLineage?: boolean;
    /**
     * Regex to exclude or include projects that matches the pattern.
     */
    projectFilterPattern?: FilterPattern;
    /**
     * Option to turn on/off generating sample data during metadata extraction.
     */
    generateSampleData?: boolean;
    /**
     * Optional configuration to soft delete topics in OpenMetadata if the source topics are
     * deleted. Also, if the topic is deleted, all the associated entities like sample data,
     * lineage, etc., with that topic will be deleted
     */
    markDeletedTopics?: boolean;
    /**
     * Number of messages to sample from each topic when 'Generate Sample Data' is enabled.
     * Sampling stops early, with fewer messages, when a topic has no more to read within the
     * per-topic polling window. Pub/Sub does not sample messages.
     *
     * No. of messages to fetch during sample data ingestion.
     *
     * Number of sample rows to ingest when 'Generate Sample Data' is enabled
     */
    sampleDataCount?: number;
    /**
     * Regex to only fetch topics that matches the pattern.
     */
    topicFilterPattern?: FilterPattern;
    /**
     * Regex to only compute metrics for entities that match the pattern
     *
     * Regex to only compute metrics for table that matches the given tag, tiers, gloassary
     * pattern.
     *
     * Regex to only compute metrics for containers that matches the given tag, tiers, glossary
     * pattern.
     */
    classificationFilterPattern?: FilterPattern;
    /**
     * Language used for auto classification recognizers. Use 'any' to run all recognizers
     * regardless of their configured language, using each language's default model. For
     * specific languages, only recognizers that support that language will be used, and an
     * optional spaCy model override may be configured.
     *
     * Language to use for auto classification recognizers. Use 'any' to run all recognizers
     * regardless of their configured language, using each language's default model. For
     * specific languages, only recognizers that support that language will be used, and an
     * optional spaCy model override may be configured.
     */
    classificationLanguage?: ClassificationLanguage;
    /**
     * Set the Confidence value for which you want the column to be tagged as PII. Confidence
     * value ranges from 0 to 100. A higher number will tag less columns as PII, whereas a lower
     * number will tag more columns as PII.
     *
     * Set the Confidence value for which you want the column to be tagged as PII. Confidence
     * value ranges from 0 to 100. A higher number will yield less false positives but more
     * false negatives. A lower number will yield more false positives but less false negatives.
     */
    confidence?: number;
    /**
     * Optional configuration to automatically tag columns that might contain sensitive
     * information.
     *
     * Optional configuration to automatically tag columns that might contain sensitive
     * information
     */
    enableAutoClassification?: boolean;
    /**
     * Optional installed spaCy model package name to use instead of the default model for the
     * selected classification language (for example, en_core_web_trf). Leave blank to use the
     * language default. The model must already be installed in the ingestion environment. Not
     * supported when classificationLanguage is 'any'.
     */
    spacyModel?: string;
    /**
     * Option to turn on/off storing sample data. If enabled, we will ingest sample data for
     * each topic.
     *
     * Option to turn on/off storing sample data. If enabled, we will ingest sample data for
     * each table.
     *
     * Option to turn on/off storing sample data. If enabled, we will ingest sample data for
     * each structured container.
     */
    storeSampleData?: boolean;
    /**
     * Option to turn on/off column metric computation. If enabled, profiler will compute column
     * level metrics.
     */
    computeColumnMetrics?: boolean;
    /**
     * Option to turn on/off table metric computation. If enabled, profiler will compute table
     * level metrics.
     */
    computeTableMetrics?: boolean;
    /**
     * Use the partition metadata collected during metadata ingestion to only profile the most
     * recent time or integer range partitions of tables without an explicit partition
     * configuration. Tables with a partition configuration defined in their profiler settings
     * are not affected.
     */
    enableAutoPartitionDetection?: boolean;
    /**
     * List of metrics to compute. If empty, then all metrics will be computed
     */
    metrics?:             MetricType[];
    processingEngine?:    ProcessingEngine;
    profileSampleConfig?: ProfileSampleConfig;
    /**
     * Whether to randomize the sample data or not.
     */
    randomizedSample?: boolean;
    /**
     * Only the system metric uses this list of additional BigQuery projects that run jobs
     * against these tables. The billing project (or the table project if unset) is always
     * included. The profiler needs bigquery.jobs.listAll in each project.
     */
    systemMetricsJobProjectIds?: string[];
    /**
     * Number of UTC calendar days of activity to collect for the system metric (1–30),
     * including the day the run starts. The default of 2 covers today and yesterday in UTC.
     * Available history depends on database retention.
     */
    systemMetricsLookbackDays?: number;
    /**
     * Number of threads to use during metric computations
     */
    threadCount?: number | null;
    /**
     * Profiler Timeout in Seconds
     */
    timeoutSeconds?: number;
    /**
     * Use system tables to extract table metrics. Metrics that cannot be gathered from system
     * tables will use the default methods. Using system tables can be faster but requires
     * gathering statistics before running (for example using the ANALYZE procedure). More
     * information can be found in the documentation:
     * https://docs.openmetadata.org/latest/profler
     */
    useStatistics?: boolean;
    /**
     * Optional configuration to turn off fetching lineage from pipelines.
     */
    includeLineage?: boolean;
    /**
     * Optional configuration to toggle whether the un-deployed pipelines should be ingested or
     * not. If set to false, only deployed pipelines will be ingested.
     */
    includeUnDeployedPipelines?: boolean;
    /**
     * Optional configuration to soft delete Pipelines in OpenMetadata if the source Pipelines
     * are deleted. Also, if the Pipeline is deleted, all the associated entities like lineage,
     * etc., with that Pipeline will be deleted
     */
    markDeletedPipelines?: boolean;
    /**
     * Set how owners from source metadata update Pipeline owners. In replace mode, resolved
     * owners from the current source replace existing owners. In append mode, resolved owners
     * are appended to active existing Pipeline owners.
     */
    ownershipUpdateMode?: OwnershipUpdateMode;
    /**
     * Regex exclude pipelines.
     */
    pipelineFilterPattern?: FilterPattern;
    /**
     * Number of days of pipeline run status history to ingest. Only runs within the last N days
     * will be fetched.
     */
    statusLookbackDays?: number;
    /**
     * Optional configuration to soft delete MlModels in OpenMetadata if the source MlModels are
     * deleted. Also, if the MlModel is deleted, all the associated entities like lineage, etc.,
     * with that MlModels will be deleted
     */
    markDeletedMlModels?: boolean;
    /**
     * Regex to only fetch MlModels with names matching the pattern.
     */
    mlModelFilterPattern?: FilterPattern;
    /**
     * Regex to only fetch containers that matches the pattern.
     */
    containerFilterPattern?: FilterPattern;
    /**
     * Fallback manifest applied to any bucket that does not have its own openmetadata.json
     * file. If a bucket has a manifest file, that file takes precedence and this value is
     * ignored for that bucket. Paste the same JSON you would place in a bucket's
     * openmetadata.json file — entries accept literal paths or glob-style dataPath patterns.
     */
    defaultManifest?: string;
    /**
     * Optional configuration to soft delete containers in OpenMetadata if the source containers
     * are deleted. Also, if the topic is deleted, all the associated entities with that
     * containers will be deleted
     */
    markDeletedContainers?: boolean;
    /**
     * Global manifest source. When configured, entries here take precedence over any
     * bucket-level openmetadata.json and over defaultManifest for buckets whose containerName
     * matches.
     */
    storageMetadataConfigSource?: StorageMetadataConfigurationSource;
    /**
     * Regex to only fetch buckets (top-level containers) that match the pattern.
     */
    bucketFilterPattern?: FilterPattern;
    /**
     * Regex to only include/exclude directories that matches the pattern.
     */
    directoryFilterPattern?: FilterPattern;
    /**
     * Regex to only include/exclude files that matches the pattern.
     */
    fileFilterPattern?: FilterPattern;
    /**
     * Optional configuration to turn off fetching metadata for directories.
     */
    includeDirectories?: boolean;
    /**
     * Optional configuration to turn off fetching metadata for files.
     */
    includeFiles?: boolean;
    /**
     * Optional configuration to turn off fetching metadata for spreadsheets.
     */
    includeSpreadsheets?: boolean;
    /**
     * Optional configuration to turn off fetching metadata for worksheets.
     */
    includeWorksheets?: boolean;
    /**
     * Optional configuration to soft delete directories in OpenMetadata if the source
     * directories are deleted. Also, if the directory is deleted, all the associated entities
     * like files, spreadsheets, worksheets, lineage, etc., with that directory will be deleted
     */
    markDeletedDirectories?: boolean;
    /**
     * Optional configuration to soft delete files in OpenMetadata if the source files are
     * deleted. Also, if the file is deleted, all the associated entities like lineage, etc.,
     * with that file will be deleted
     */
    markDeletedFiles?: boolean;
    /**
     * Optional configuration to soft delete spreadsheets in OpenMetadata if the source
     * spreadsheets are deleted. Also, if the spreadsheet is deleted, all the associated
     * entities like worksheets, lineage, etc., with that spreadsheet will be deleted
     */
    markDeletedSpreadsheets?: boolean;
    /**
     * Optional configuration to soft delete worksheets in OpenMetadata if the source worksheets
     * are deleted. Also, if the worksheet is deleted, all the associated entities like lineage,
     * etc., with that worksheet will be deleted
     */
    markDeletedWorksheets?: boolean;
    /**
     * Regex to only include/exclude spreadsheets that matches the pattern.
     */
    spreadsheetFilterPattern?: FilterPattern;
    /**
     * Regex to only include/exclude worksheets that matches the pattern.
     */
    worksheetFilterPattern?: FilterPattern;
    /**
     * Enable the 'Include Index Template' toggle to manage the ingestion of index template data.
     */
    includeIndexTemplate?: boolean;
    /**
     * Optional configuration to turn off fetching sample data for search index.
     */
    includeSampleData?: boolean;
    /**
     * Optional configuration to soft delete search indexes in OpenMetadata if the source search
     * indexes are deleted. Also, if the search index is deleted, all the associated entities
     * like lineage, etc., with that search index will be deleted
     */
    markDeletedSearchIndexes?: boolean;
    /**
     * No. of records of sample data we want to ingest.
     */
    sampleSize?: number;
    /**
     * Regex to only fetch search indexes that matches the pattern.
     */
    searchIndexFilterPattern?: FilterPattern;
    /**
     * Fully qualified name of the entity to be tested, if we're working with a basic suite.
     */
    entityFullyQualifiedName?: string;
    /**
     * Service connections to be used for the logical test suite.
     */
    serviceConnections?: ServiceConnections[];
    /**
     * List of test cases to be executed on the entity. If null, all test cases will be executed.
     */
    testCases?: string[];
    /**
     * Maximum number of events entities in a batch (Default 1000).
     */
    batchSize?: number;
    /**
     * Certificate path to be added in configuration. The path should be local in the Ingestion
     * Container.
     */
    caCerts?:       string;
    recreateIndex?: boolean;
    /**
     * Region name. Required when using AWS Credentials.
     */
    regionName?: string;
    /**
     * Recreate Indexes with updated Language
     */
    searchIndexMappingLanguage?: SearchIndexMappingLanguage;
    /**
     * Connection Timeout
     */
    timeout?: number;
    /**
     * Indicates whether to use aws credentials when connecting to OpenSearch in AWS.
     */
    useAwsCredentials?: boolean;
    /**
     * Indicates whether to use SSL when connecting to ElasticSearch. By default, we will ignore
     * SSL settings.
     */
    useSSL?: boolean;
    /**
     * Indicates whether to verify certificates when using SSL connection to ElasticSearch.
     * Ignored by default. Is set to true, make sure to send the certificates in the property
     * `CA Certificates`.
     */
    verifyCerts?: boolean;
    /**
     * Optional map from a database name in the dbt manifest to the database it is ingested
     * under in OpenMetadata, for when the engine dbt runs on names it differently. For example,
     * dbt-trino writes the Trino catalog name (bq_catalog) for tables that the BigQuery
     * connector ingests under the GCP project id (my-gcp-project). Mapped tables are looked up
     * in every database service.
     */
    catalogMapping?: { [key: string]: string };
    /**
     * Custom OpenMetadata Classification name for dbt tags.
     */
    dbtClassificationName?: string;
    /**
     * Available sources to fetch DBT catalog and manifest files.
     */
    dbtConfigSource?: DBTConfigurationSource;
    /**
     * Optional configuration to update the description from DBT or not
     */
    dbtUpdateDescriptions?: boolean;
    /**
     * Optional configuration to update the owners from DBT or not
     */
    dbtUpdateOwners?: boolean;
    /**
     * Optional configuration to search across databases for tables or not
     */
    searchAcrossDatabases?: boolean;
    /**
     * Regex to only fetch tags that matches the pattern.
     */
    tagFilterPattern?: FilterPattern;
    /**
     * Application configuration
     */
    appConfig?: any[] | boolean | number | null | CollateAIAppConfig | string;
    /**
     * Application private configuration
     */
    appPrivateConfig?: PrivateConfig;
    /**
     * Source Python Class Name to run the application
     */
    sourcePythonClass?: string;
    /**
     * Regex to only fetch api collections with names matching the pattern.
     */
    apiCollectionFilterPattern?: FilterPattern;
    /**
     * Regex to only fetch api endpoints with names matching the pattern.
     */
    apiEndpointFilterPattern?: FilterPattern;
    /**
     * Optional configuration to soft delete api collections in OpenMetadata if the source
     * collections are deleted. Also, if the collection is deleted, all the associated entities
     * like endpoints, etc., with that collection will be deleted
     */
    markDeletedApiCollections?: boolean;
    /**
     * Reverse Metadata Agent: JSONLogic expression selecting the assets whose changes are
     * propagated. Empty means all assets of the service.
     */
    filter?: string;
    /**
     * Optional value of the ingestion runner name responsible for running the workflow
     */
    ingestionRunner?: string;
    /**
     * List of operations to be performed on the service
     */
    operations?: Operation[];
    /**
     * Service to be modified
     */
    service?: EntityReference;
    /**
     * Reverse Metadata Agent: name of the security service (e.g. Ranger) the changes are
     * applied to instead of this service.
     */
    sinkService?: string;
    /**
     * Reverse Metadata Agent: templated SQL command used instead of the default operations.
     */
    SQLTemplate?: string;
    /**
     * Reverse Metadata Agent: propagate description changes to the source.
     */
    updateDescriptions?: boolean;
    /**
     * Reverse Metadata Agent: propagate owner changes to the source.
     */
    updateOwners?: boolean;
    /**
     * Reverse Metadata Agent: propagate tag changes to the source.
     */
    updateTags?: boolean;
    /**
     * Regex to only fetch MCP servers with names matching the pattern.
     */
    serverFilterPattern?: FilterPattern;
    /**
     * List of access grants to apply on the source.
     */
    policies?: Policy[];
}

/**
 * Configuration for the CollateAI External Application.
 *
 * Configuration for the Automator External Application.
 *
 * This schema defines the Slack App Information
 *
 * No configuration needed to instantiate the Data Insights Pipeline. The logic is handled
 * in the backend.
 *
 * Search Indexing App.
 *
 * Cache Warmup Application Configuration.
 *
 * RDF indexing application configuration.
 *
 * Configuration for the AutoPilot Application.
 */
export interface CollateAIAppConfig {
    /**
     * Query filter to be passed to ES. E.g.,
     * `{"query":{"bool":{"must":[{"bool":{"should":[{"term":{"domains.displayName.keyword":"DG
     * Anim"}}]}}]}}}`. This is the same payload as in the Explore page.
     */
    filter?: string;
    /**
     * Patch the description if it is empty, instead of raising a suggestion
     */
    patchIfEmpty?: boolean;
    /**
     * Application Type
     */
    type?: CollateAIAppConfigType;
    /**
     * Action to take on those entities. E.g., propagate description through lineage, auto
     * tagging, etc.
     */
    actions?: Action[];
    /**
     * Entities selected to run the automation.
     */
    resources?: Resource;
    /**
     * App-level token (xapp-*) required for Socket Mode. Generate from Slack app settings under
     * App-Level Tokens with connections:write scope.
     */
    appToken?: string;
    /**
     * Bot Token
     */
    botToken?: string;
    /**
     * Client Id of the Application
     */
    clientId?: string;
    /**
     * Client Secret of the Application.
     */
    clientSecret?: string;
    /**
     * Connection mode for receiving Slack events. Webhook (recommended, and Slack's guidance
     * for production) receives events on a public HTTP endpoint and scales horizontally behind
     * a load balancer. SocketMode uses an outbound WebSocket connection for single-instance
     * deployments that cannot expose a public endpoint (on-prem/firewalled).
     */
    connectionMode?: ConnectionMode;
    /**
     * Signing Secret of the Application. Confirm that each request comes from Slack by
     * verifying its unique signature.
     */
    signingSecret?: string;
    /**
     * User Token
     */
    userToken?:             string;
    backfillConfiguration?: BackfillConfiguration;
    /**
     * Maximum number of events processed at a time (Default 100).
     *
     * Maximum number of events sent in a batch (Default 100).
     *
     * Number of entities to process in each batch.
     *
     * Maximum number of entities processed in a batch.
     */
    batchSize?:           number;
    moduleConfiguration?: ModuleConfiguration;
    /**
     * Recreates the DataAssets index on DataInsights. Useful if you changed a Custom Property
     * Type and are facing errors. Bear in mind that recreating the index will delete your
     * DataAssets and a backfill will be needed.
     */
    recreateDataAssetsIndex?: boolean;
    sendToAdmins?:            boolean;
    sendToTeams?:             boolean;
    /**
     * Enable automatic performance tuning based on cluster capabilities and database entity
     * count
     */
    autoTune?: boolean;
    /**
     * Overrides applied to staged indexes during bulk reindex. Reverted to liveIndexSettings
     * before alias swap. Nothing reads from staged indexes, so refresh=-1 and replicas=0 are
     * safe. Defaults: refresh=-1, replicas=0, durability=async, syncInterval=30s,
     * forceMergeOnPromote=false.
     */
    bulkIndexSettings?: BulkIndexOverrides;
    /**
     * Number of threads to use for reindexing
     */
    consumerThreads?: number;
    /**
     * List of Entities to Reindex
     *
     * List of entity types to warm up in cache. Use 'all' to warm up all entity types.
     *
     * List of entities that you need to reindex. Leave empty to index all supported entities.
     */
    entities?: string[];
    /**
     * Initial backoff time in milliseconds
     */
    initialBackoff?: number;
    /**
     * Settings applied to staged indexes before alias swap (live serving values). Tune for read
     * freshness and HA. Defaults: refresh=1s (near-real-time, required if users/agents
     * read-after-write), replicas=1, shards=1, durability=request.
     */
    liveIndexSettings?: IndexSettings;
    /**
     * Override liveIndexSettings for specific entity types. Useful for large or specialized
     * entities (e.g. 'container' on instances with 500k+ assets, 'queryCostRecord' for
     * high-cardinality time series). Keys are entity type names; values override the global
     * liveIndexSettings.
     */
    liveIndexSettingsByEntity?: { [key: string]: IndexSettings };
    /**
     * Maximum backoff time in milliseconds
     */
    maxBackoff?: number;
    /**
     * Maximum number of concurrent requests to the search index
     */
    maxConcurrentRequests?: number;
    /**
     * Maximum number of retries for a failed request
     */
    maxRetries?: number;
    /**
     * Number of entities per partition for distributed indexing. Smaller values create more
     * partitions for better distribution across servers. Range: 1000-50000.
     */
    partitionSize?: number;
    /**
     * Maximum number of events sent in a batch (Default 100).
     */
    payLoadSize?: number;
    /**
     * Number of threads to use for reindexing
     *
     * Number of threads loading entities to index. Writes always go through one writer, because
     * Fuseki accepts one write transaction at a time.
     */
    producerThreads?: number;
    /**
     * Queue Size to user internally for reindexing.
     */
    queueSize?: number;
    /**
     * Search index mapping language.
     */
    searchIndexMappingLanguage?: SearchIndexMappingLanguage;
    /**
     * Per-entity-type override for time series max days. Keys are entity type names (e.g.
     * testCaseResult, queryCostRecord), values are number of days. Entities not listed here use
     * the default Time Series Max Days value.
     */
    timeSeriesEntityDays?: { [key: string]: number };
    /**
     * Maximum age in days for time series data during reindexing. Default 0 (index all data).
     * Set to a positive value like 15 to limit to recent data only.
     */
    timeSeriesMaxDays?: number;
    /**
     * In multi-instance deployments, claim each entity type via Redis SETNX so only one
     * instance warms it. Disable to let every instance warm independently (idempotent but
     * redundant).
     */
    enableDistributedClaim?: boolean;
    /**
     * Force cache warmup even if another instance is detected (use with caution).
     */
    force?: boolean;
    /**
     * Pre-warm the per-entity bundle cache (tags + certification) so the first read after
     * deploy doesn't fan out to the DB. Disable for very large installs.
     */
    warmBundles?: boolean;
    /**
     * Optionally pre-warm common relationship fields in the read bundle cache. Requires Warm
     * Read Bundles. This adds extra relationship-table and entity-reference reads during
     * warmup, so enable it only when first-read relationship latency matters.
     */
    warmRelationships?: boolean;
    /**
     * Build the rebuild into an idle dataset and switch to it only after the run succeeds, so
     * queries keep seeing the previous graph instead of a partially-rebuilt one. Requires
     * roughly twice the dataset size on disk. Only applies when Recreate RDF Store is enabled.
     */
    blueGreenRebuild?: boolean;
    /**
     * Fraction of records that must index successfully before a blue/green rebuild is allowed
     * to become the served dataset. Below this the previous dataset keeps serving and the run
     * is marked failed.
     */
    minSuccessRatio?: number;
    /**
     * Recreate the RDF store before indexing.
     */
    recreateIndex?: boolean;
    /**
     * Maximum failed per-source writes during isolation of a failed RDF relationship batch.
     * Once this limit is reached, remaining sources are recorded as failures. Successful writes
     * do not consume the budget; zero disables per-source isolation. This is separate from HTTP
     * request retries.
     */
    relationshipIsolationMaxFailures?: number;
    /**
     * Enter the retention period for comments on Activity Events in days. Use 0 to retain
     * activity comments forever.
     */
    activityCommentsRetentionPeriod?: number;
    /**
     * Enter the retention period in days for activity stream events: the entity change entries
     * shown in the activity feed. Events older than this are deleted, except those with
     * comments, which stay until the Activity Comments retention removes their comments. Use 0
     * to retain them forever.
     */
    activityStreamRetentionPeriod?: number;
    /**
     * Enter the retention period for Activity Threads of type = 'Conversation' records in days
     * (e.g., 30 for one month, 60 for two months).
     */
    activityThreadsRetentionPeriod?: number;
    /**
     * Enter the retention period for Audit Log entries in days (e.g., 90 for three months).
     */
    auditLogRetentionPeriod?: number;
    /**
     * Enter the retention period for change event records in days (e.g., 7 for one week, 30 for
     * one month).
     */
    changeEventRetentionPeriod?: number;
    /**
     * Retention periods for cleanups contributed by distributions built on OpenMetadata, keyed
     * by the extension's name. OpenMetadata never reads these values; it hands them to the
     * registered DataRetentionExtension, which decides what a missing key means.
     */
    extensions?: any;
    /**
     * Enter the retention period for Profile Data in days (e.g., 30 for one month, 60 for two
     * months).
     */
    profileDataRetentionPeriod?: number;
    /**
     * Enter the retention period for Test Case Results in days (e.g., 30 for one month, 60 for
     * two months).
     */
    testCaseResultsRetentionPeriod?: number;
    /**
     * Enter the retention period in days for the run history of governance workflows. A
     * finished run older than this is deleted with its stages, but the latest run of each
     * workflow for every entity is always kept. Use 0 to retain the history forever.
     */
    workflowInstanceRetentionPeriod?: number;
    /**
     * Enter the retention period in days for automation Workflows: the short-lived records left
     * behind by test connection, query runner and reverse ingestion runs. Use 0 to retain them
     * forever.
     */
    workflowRetentionPeriod?: number;
    /**
     * Whether the AutoPilot Workflow should be active or not.
     */
    active?: boolean;
    /**
     * Service Entity Link for which to trigger the application.
     */
    entityLink?: string;
    [property: string]: any;
}

/**
 * Action to take on those entities. E.g., propagate description through lineage, auto
 * tagging, etc.
 *
 * Apply Classification Tags to the selected assets.
 *
 * Remove Classification Tags Action Type
 *
 * Apply Glossary Terms to the selected assets.
 *
 * Remove Glossary Terms Action Type
 *
 * Add domains to the selected assets.
 *
 * Remove domains from the selected assets.
 *
 * Apply Tags to the selected assets.
 *
 * Add a Custom Property to the selected assets.
 *
 * Remove Owner Action Type
 *
 * Add an owner to the selected assets.
 *
 * Add Test Cases to the selected assets.
 *
 * Remove Test Cases Action Type
 *
 * Add owners to the selected assets.
 *
 * Remove Custom Properties Action Type
 *
 * Add a Data Product to the selected assets.
 *
 * Remove a Data Product to the selected assets.
 *
 * Propagate description, tags and glossary terms via lineage
 *
 * ML Tagging action configuration for external automator.
 */
export interface Action {
    /**
     * Apply tags to the children of the selected assets that match the criteria. E.g., columns,
     * tasks, topic fields,...
     *
     * Remove tags from the children of the selected assets. E.g., columns, tasks, topic
     * fields,...
     *
     * Apply terms to the children of the selected assets that match the criteria. E.g.,
     * columns, tasks, topic fields,...
     *
     * Remove terms from the children of the selected assets. E.g., columns, tasks, topic
     * fields,...
     *
     * Apply the description to the children of the selected assets that match the criteria.
     * E.g., columns, tasks, topic fields,...
     *
     * Remove descriptions from the children of the selected assets. E.g., columns, tasks, topic
     * fields,...
     *
     * Add tests to the selected table columns
     *
     * Remove tests to the selected table columns
     */
    applyToChildren?: string[];
    /**
     * Update tags even if they are already defined in the asset. By default, incoming tags are
     * merged with the existing ones.
     *
     * Update terms even if they are already defined in the asset. By default, incoming terms
     * are merged with the existing ones.
     *
     * Update the domains even if they are defined in the asset. By default, we will only apply
     * the domains to assets without domains.
     *
     * Update the description even if they are already defined in the asset. By default, we'll
     * only add the descriptions to assets without the description set.
     *
     * Update the Custom Property even if it is defined in the asset. By default, we will only
     * apply the owners to assets without the given Custom Property informed.
     *
     * Update the tier even if it is defined in the asset. By default, we will only apply the
     * tier to assets without tier.
     *
     * Update the test even if it is defined in the asset. By default, we will only apply the
     * test to assets without the existing test already existing.
     *
     * Update the owners even if it is defined in the asset. By default, we will only apply the
     * owners to assets without owner.
     *
     * Update the Data Product even if the asset belongs to a different Domain. By default, we
     * will only add the Data Product if the asset has no Domain, or it belongs to the same
     * domain as the Data Product.
     *
     * Update descriptions, tags and Glossary Terms via lineage even if they are already defined
     * in the asset. By default, descriptions are only updated if they are not already defined
     * in the asset, and incoming tags are merged with the existing ones.
     */
    overwriteMetadata?: boolean;
    /**
     * Classification Tags to apply (source must be 'Classification')
     *
     * Classification Tags to remove (source must be 'Classification')
     */
    tags?: TierElement[];
    /**
     * Application Type
     */
    type: ActionType;
    /**
     * Remove tags from all the children and parent of the selected assets.
     *
     * Remove terms from all the children and parent of the selected assets.
     *
     * Remove descriptions from all the children and parent of the selected assets.
     */
    applyToAll?: boolean;
    /**
     * Remove tags by its label type
     *
     * Remove terms by its label type
     */
    labels?: LabelElement[];
    /**
     * Glossary Terms to apply
     *
     * Glossary Terms to remove
     */
    terms?: TierElement[];
    /**
     * Domains to apply
     */
    domains?: EntityReference[];
    /**
     * Description to apply
     */
    description?: string;
    /**
     * Owners to apply
     *
     * Custom Properties keys to remove
     */
    customProperties?: any;
    /**
     * tier to apply
     */
    tier?: TierElement;
    /**
     * Test Cases to apply
     */
    testCases?: TestCaseDefinitions[];
    /**
     * Remove all test cases
     */
    removeAll?: boolean;
    /**
     * Test Cases to remove
     */
    testCaseDefinitions?: string[];
    /**
     * Owners to apply
     */
    owners?: EntityReference[];
    /**
     * Data Products to apply
     *
     * Data Products to remove
     */
    dataProducts?: EntityReference[];
    /**
     * Propagate the metadata to columns via column-level lineage.
     */
    propagateColumnLevel?: boolean;
    /**
     * Propagate description through lineage
     */
    propagateDescription?: boolean;
    /**
     * Propagate domains from the parent through lineage
     */
    propagateDomains?: boolean;
    /**
     * Propagate glossary terms through lineage
     */
    propagateGlossaryTerms?: boolean;
    /**
     * Propagate owner from the parent
     */
    propagateOwner?: boolean;
    /**
     * Propagate the metadata to the parents (e.g., tables) via lineage.
     */
    propagateParent?: boolean;
    /**
     * Propagate tags through lineage
     */
    propagateTags?: boolean;
    /**
     * Propagate tier from the parent
     */
    propagateTier?: boolean;
    /**
     * Number of levels to propagate lineage. If not set, it will propagate to all levels.
     */
    propagationDepth?: number;
    /**
     * Mode for calculating propagation depth. 'ROOT' calculates depth from root nodes (sources
     * with no parents). 'DATA_ASSET' calculates depth relative to each data asset being
     * processed, ensuring each asset only receives metadata from nodes within the specified
     * number of hops upstream.
     */
    propagationDepthMode?: PropagationDepthMode;
    /**
     * Determines how the filter selects entities. 'SOURCE' (default): filtered entities push
     * their metadata downstream to all discovered entities via lineage. 'TARGET': filtered
     * entities receive metadata from upstream lineage.
     */
    propagationFilterMode?: PropagationFilterMode;
    /**
     * List of configurations to stop propagation based on conditions
     */
    propagationStopConfigs?: PropagationStopConfig[];
    /**
     * Use the optimized propagation algorithm that reduces memory usage and API calls.
     * Recommended for large lineage graphs. If set to false, uses the original propagation
     * algorithm. Default is true.
     */
    useOptimizedPropagation?: boolean;
}

/**
 * Remove tags by its label type
 *
 * Remove terms by its label type
 */
export enum LabelElement {
    Automated = "Automated",
    Manual = "Manual",
    Propagated = "Propagated",
}

/**
 * Mode for calculating propagation depth. 'ROOT' calculates depth from root nodes (sources
 * with no parents). 'DATA_ASSET' calculates depth relative to each data asset being
 * processed, ensuring each asset only receives metadata from nodes within the specified
 * number of hops upstream.
 */
export enum PropagationDepthMode {
    DataAsset = "DATA_ASSET",
    Root = "ROOT",
}

/**
 * Determines how the filter selects entities. 'SOURCE' (default): filtered entities push
 * their metadata downstream to all discovered entities via lineage. 'TARGET': filtered
 * entities receive metadata from upstream lineage.
 */
export enum PropagationFilterMode {
    Source = "SOURCE",
    Target = "TARGET",
}

/**
 * Configuration to stop lineage propagation based on conditions
 */
export interface PropagationStopConfig {
    /**
     * The metadata attribute to check for stopping propagation
     */
    metadataAttribute: MetadataAttribute;
    /**
     * List of attribute values that will stop propagation when any of them is matched
     */
    value: Array<TagLabel | string>;
}

/**
 * The metadata attribute to check for stopping propagation
 */
export enum MetadataAttribute {
    Description = "description",
    Domains = "domains",
    GlossaryTerms = "glossaryTerms",
    Owner = "owner",
    Tags = "tags",
    Tier = "tier",
}

/**
 * This schema defines the type for labeling an entity with a Tag.
 *
 * tier to apply
 *
 * Domains the asset belongs to. When not set, the asset inherits the domain from the parent
 * it belongs to.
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
 * The ingestion agent responsible for executing the ingestion pipeline.
 *
 * The processing engine responsible for executing the ingestion pipeline logic.
 *
 * Link to the service (such as database, messaging, storage services, etc. for which this
 * ingestion pipeline ingests the metadata from.
 *
 * Service to be modified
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
     *
     * Optional description of entity.
     */
    description?: string;
    /**
     * Display Name that identifies this tag.
     *
     * Display Name that identifies this entity.
     */
    displayName?: string;
    /**
     * Link to the tag resource.
     *
     * Link to the entity resource.
     */
    href?: string;
    /**
     * Label type describes how a tag label was applied. 'Manual' indicates the tag label was
     * applied by a person. 'Derived' indicates a tag label was derived using the associated tag
     * relationship (see Classification.json for more details). 'Propagated` indicates a tag
     * label was propagated from upstream based on lineage. 'Automated' is used when a tool was
     * used to determine the tag label.
     */
    labelType?: LabelTypeEnum;
    /**
     * Additional metadata associated with this tag label, such as recognizer information for
     * automatically applied tags.
     */
    metadata?: TagLabelMetadata;
    /**
     * Name of the tag or glossary term.
     *
     * Name of the entity instance.
     */
    name?: string;
    /**
     * An explanation of why this tag was proposed, specially for autoclassification tags
     */
    reason?: string;
    /**
     * Label is from Tags or Glossary.
     */
    source?: TagSource;
    /**
     * 'Suggested' state is used when a tag label is suggested by users or tools. Owner of the
     * entity must confirm the suggested labels before it is marked as 'Confirmed'.
     */
    state?:  State;
    style?:  Style;
    tagFQN?: string;
    /**
     * If true the entity referred to has been soft-deleted.
     */
    deleted?: boolean;
    /**
     * Fully qualified name of the entity instance. For entities such as tables, databases
     * fullyQualifiedName is returned in this field. For entities that don't have name hierarchy
     * such as `user` and `team` this will be same as the `name` field.
     */
    fullyQualifiedName?: string;
    /**
     * Unique identifier that identifies an entity instance.
     */
    id?: string;
    /**
     * If true the relationship indicated by this entity reference is inherited from the parent
     * entity.
     */
    inherited?: boolean;
    /**
     * Entity type/class name - Examples: `database`, `table`, `metrics`, `databaseService`,
     * `dashboardService`...
     */
    type?: string;
}

/**
 * Label type describes how a tag label was applied. 'Manual' indicates the tag label was
 * applied by a person. 'Derived' indicates a tag label was derived using the associated tag
 * relationship (see Classification.json for more details). 'Propagated` indicates a tag
 * label was propagated from upstream based on lineage. 'Automated' is used when a tool was
 * used to determine the tag label.
 */
export enum LabelTypeEnum {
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
 * This schema defines the type for labeling an entity with a Tag.
 *
 * tier to apply
 */
export interface TierElement {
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
    labelType: LabelTypeEnum;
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
 * Minimum set of requirements to get a Test Case request ready
 */
export interface TestCaseDefinitions {
    /**
     * Compute the passed and failed row count for the test case.
     */
    computePassedFailedRowCount?: boolean;
    parameterValues?:             TestCaseParameterValue[];
    /**
     * Tags to apply
     */
    tags?: TierElement[];
    /**
     * Fully qualified name of the test definition.
     */
    testDefinition?: string;
    /**
     * If the test definition supports it, use dynamic assertion to evaluate the test case.
     */
    useDynamicAssertion?: boolean;
    [property: string]: any;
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
 * Application Type
 *
 * Add Tags action type.
 *
 * Remove Classification Tags Action Type.
 *
 * Add Terms action type.
 *
 * Remove Terms Action Type.
 *
 * Add Domain Action Type.
 *
 * Remove Domain Action Type
 *
 * Add Description Action Type.
 *
 * Add Custom Properties Action Type.
 *
 * Remove Description Action Type
 *
 * Add Tier Action Type.
 *
 * Remove Tier Action Type
 *
 * Add Test Case Action Type.
 *
 * Remove Test Case Action Type
 *
 * Add Owner Action Type.
 *
 * Remove Owner Action Type
 *
 * Remove Custom Properties Action Type.
 *
 * Add Data Products Action Type.
 *
 * Remove Data Products Action Type.
 *
 * Lineage propagation action type.
 *
 * ML PII Tagging action type.
 */
export enum ActionType {
    AddCustomPropertiesAction = "AddCustomPropertiesAction",
    AddDataProductAction = "AddDataProductAction",
    AddDescriptionAction = "AddDescriptionAction",
    AddDomainAction = "AddDomainAction",
    AddOwnerAction = "AddOwnerAction",
    AddTagsAction = "AddTagsAction",
    AddTermsAction = "AddTermsAction",
    AddTestCaseAction = "AddTestCaseAction",
    AddTierAction = "AddTierAction",
    LineagePropagationAction = "LineagePropagationAction",
    MLTaggingAction = "MLTaggingAction",
    RemoveCustomPropertiesAction = "RemoveCustomPropertiesAction",
    RemoveDataProductAction = "RemoveDataProductAction",
    RemoveDescriptionAction = "RemoveDescriptionAction",
    RemoveDomainAction = "RemoveDomainAction",
    RemoveOwnerAction = "RemoveOwnerAction",
    RemoveTagsAction = "RemoveTagsAction",
    RemoveTermsAction = "RemoveTermsAction",
    RemoveTestCaseAction = "RemoveTestCaseAction",
    RemoveTierAction = "RemoveTierAction",
}

/**
 * Backfill Configuration
 */
export interface BackfillConfiguration {
    /**
     * Enable Backfill for the configured dates
     */
    enabled?: boolean;
    /**
     * Date for which the backfill will end
     */
    endDate?: Date;
    /**
     * Date from which to start the backfill
     */
    startDate?: Date;
    [property: string]: any;
}

/**
 * Overrides applied to staged indexes during bulk reindex. Reverted to liveIndexSettings
 * before alias swap. Nothing reads from staged indexes, so refresh=-1 and replicas=0 are
 * safe. Defaults: refresh=-1, replicas=0, durability=async, syncInterval=30s,
 * forceMergeOnPromote=false.
 *
 * Overrides applied to a staged index DURING bulk reindex for write throughput. Reverted to
 * indexSettings before alias swap. Nothing reads from the staged index, so refresh=-1 and
 * replicas=0 are safe here.
 */
export interface BulkIndexOverrides {
    /**
     * Run _forcemerge to 1 segment before swapping the alias. Improves post-reindex query
     * performance at the cost of build time.
     */
    forceMergeOnPromote?:  boolean;
    numberOfReplicas?:     number;
    refreshInterval?:      string;
    translogDurability?:   TranslogDurability;
    translogSyncInterval?: string;
}

/**
 * 'request' = fsync per write (durable). 'async' = fsync on interval (faster, can lose
 * <syncInterval seconds on crash).
 */
export enum TranslogDurability {
    Async = "async",
    Request = "request",
}

/**
 * Connection mode for receiving Slack events. Webhook (recommended, and Slack's guidance
 * for production) receives events on a public HTTP endpoint and scales horizontally behind
 * a load balancer. SocketMode uses an outbound WebSocket connection for single-instance
 * deployments that cannot expose a public endpoint (on-prem/firewalled).
 */
export enum ConnectionMode {
    SocketMode = "SocketMode",
    Webhook = "Webhook",
}

/**
 * Settings applied to staged indexes before alias swap (live serving values). Tune for read
 * freshness and HA. Defaults: refresh=1s (near-real-time, required if users/agents
 * read-after-write), replicas=1, shards=1, durability=request.
 *
 * Index settings applied to live (post-promote) search indexes. Tune for read freshness,
 * durability, and HA. These do not affect bulk reindex throughput; bulkIndexOverrides
 * controls that. numberOfShards is applied when the staged index is created, since shards
 * cannot change on an existing index.
 */
export interface IndexSettings {
    /**
     * Replica shard count. 1 for HA on multi-node clusters; 0 for single-node.
     */
    numberOfReplicas?: number;
    /**
     * Primary shard count of the staged index, set when it is created. Unset keeps the cluster
     * default (5 on AWS OpenSearch). 1 is enough for most catalogs and keeps single-node
     * clusters under cluster.max_shards_per_node during a reindex.
     */
    numberOfShards?: number;
    /**
     * How often new writes become searchable. '1s' = near-real-time (default; required if
     * users/agents read-after-write). Higher values reduce CPU/segment churn but delay search
     * visibility.
     */
    refreshInterval?: string;
    /**
     * 'request' = fsync per write (durable). 'async' = fsync on interval (faster, can lose
     * <syncInterval seconds on crash).
     */
    translogDurability?: TranslogDurability;
    /**
     * Translog fsync cadence when durability=async. Ignored when durability=request.
     */
    translogSyncInterval?: string;
}

/**
 * Different Module Configurations
 */
export interface ModuleConfiguration {
    /**
     * App Analytics Module configuration
     */
    appAnalytics: AppAnalyticsConfig;
    /**
     * Cost Analysis Insights Module configuration
     */
    costAnalysis: CostAnalysisConfig;
    /**
     * Data Assets Insights Module configuration
     */
    dataAssets: DataAssetsConfig;
}

/**
 * App Analytics Module configuration
 */
export interface AppAnalyticsConfig {
    /**
     * If Enabled, App Analytics insights will be populated when the App runs.
     */
    enabled: boolean;
}

/**
 * Cost Analysis Insights Module configuration
 */
export interface CostAnalysisConfig {
    /**
     * If Enabled, Cost Analysis insights will be populated when the App runs.
     */
    enabled: boolean;
}

/**
 * Data Assets Insights Module configuration
 */
export interface DataAssetsConfig {
    /**
     * If Enabled, Data Asset insights will be populated when the App runs.
     */
    enabled: boolean;
    /**
     * List of Entities to Reindex
     */
    entities?: string[];
    /**
     * Defines the number of days the Data Assets Insights information will be kept. After it
     * they will be deleted.
     */
    retention?:     number;
    serviceFilter?: ServiceFilter;
}

export interface ServiceFilter {
    serviceName?: string;
    serviceType?: string;
}

/**
 * Entities selected to run the automation.
 */
export interface Resource {
    /**
     * Filter JSON tree to be used for rendering the filters in the UI. This comes from
     * Immutable Tree type of react-awesome-query-builder.
     */
    filterJsonTree?: string;
    /**
     * Query filter to be passed to ES. E.g.,
     * `{"query":{"bool":{"must":[{"bool":{"should":[{"term":{"domains.displayName.keyword":"DG
     * Anim"}}]}}]}}}`. This is the same payload as in the Explore page.
     */
    queryFilter?: string;
    /**
     * Type of the entity. E.g., 'table', 'chart',...
     */
    type?: string[];
    [property: string]: any;
}

/**
 * Recreate Indexes with updated Language
 *
 * This schema defines the language options available for search index mappings.
 *
 * Search index mapping language.
 */
export enum SearchIndexMappingLanguage {
    En = "EN",
    Jp = "JP",
    Ko = "KO",
    Ru = "RU",
    Zh = "ZH",
}

/**
 * Application Type
 *
 * Application type.
 */
export enum CollateAIAppConfigType {
    AutoPilotApplication = "AutoPilotApplication",
    Automator = "Automator",
    CacheWarmup = "CacheWarmup",
    CollateAI = "CollateAI",
    DataInsights = "DataInsights",
    DataInsightsReport = "DataInsightsReport",
    RDFIndexing = "RdfIndexing",
    SearchIndexing = "SearchIndexing",
}

/**
 * Application private configuration
 *
 * Private Configuration for the CollateAI External Application.
 */
export interface PrivateConfig {
    /**
     * Collate Server public URL. WAII will use this information to interact with the server.
     * E.g., https://sandbox.getcollate.io
     */
    collateURL?: string;
    /**
     * Limits for the CollateAI Application.
     */
    limits?: AppLimitsConfig;
    /**
     * WAII API Token
     */
    token?: string;
    /**
     * WAII API host URL
     */
    waiiInstance?: string;
    [property: string]: any;
}

/**
 * Limits for the CollateAI Application.
 *
 * Private Configuration for the App Limits.
 */
export interface AppLimitsConfig {
    /**
     * The records of the limits.
     */
    actions: { [key: string]: number };
    /**
     * The start of this limit cycle. DEPRECATED: Use central billingCycleStart from
     * LimitsConfiguration in openmetadata.yaml
     */
    billingCycleStart?: Date;
}

/**
 * Language used for auto classification recognizers. Use 'any' to run all recognizers
 * regardless of their configured language, using each language's default model. For
 * specific languages, only recognizers that support that language will be used, and an
 * optional spaCy model override may be configured.
 *
 * Supported languages for auto classification recognizers (ISO 639-1 codes). Use 'any' to
 * apply all recognizers regardless of their configured language.
 *
 * Language to use for auto classification recognizers. Use 'any' to run all recognizers
 * regardless of their configured language, using each language's default model. For
 * specific languages, only recognizers that support that language will be used, and an
 * optional spaCy model override may be configured.
 */
export enum ClassificationLanguage {
    AF = "af",
    Am = "am",
    Any = "any",
    Ar = "ar",
    Az = "az",
    Be = "be",
    Bg = "bg",
    Bn = "bn",
    Bs = "bs",
    CA = "ca",
    CS = "cs",
    Cy = "cy",
    Da = "da",
    De = "de",
    El = "el",
    En = "en",
    Es = "es",
    Et = "et",
    Eu = "eu",
    Fa = "fa",
    Fi = "fi",
    Fr = "fr",
    Ga = "ga",
    Gl = "gl",
    Gu = "gu",
    HT = "ht",
    He = "he",
    Hi = "hi",
    Hr = "hr",
    Hu = "hu",
    Hy = "hy",
    ID = "id",
    Is = "is",
    It = "it",
    Ja = "ja",
    KM = "km",
    Ka = "ka",
    Kk = "kk",
    Kn = "kn",
    Ko = "ko",
    Ku = "ku",
    Ky = "ky",
    LV = "lv",
    Lo = "lo",
    Lt = "lt",
    MS = "ms",
    MT = "mt",
    Mi = "mi",
    Mk = "mk",
    Ml = "ml",
    Mn = "mn",
    Mr = "mr",
    My = "my",
    Ne = "ne",
    Nl = "nl",
    No = "no",
    PS = "ps",
    Pa = "pa",
    Pl = "pl",
    Pt = "pt",
    Ro = "ro",
    Ru = "ru",
    Si = "si",
    Sk = "sk",
    Sl = "sl",
    So = "so",
    Sq = "sq",
    Sr = "sr",
    Sv = "sv",
    Sw = "sw",
    Ta = "ta",
    Te = "te",
    Th = "th",
    Tl = "tl",
    Tr = "tr",
    Uk = "uk",
    Ur = "ur",
    Uz = "uz",
    Vi = "vi",
    Yi = "yi",
    Zh = "zh",
    Zu = "zu",
}

/**
 * Available sources to fetch DBT catalog and manifest files.
 *
 * dbt Cloud configuration.
 *
 * DBT Catalog, Manifest and Run Results file path config.
 *
 * DBT Catalog, Manifest and Run Results HTTP path configuration.
 *
 * DBT Catalog, Manifest and Run Results files in S3 bucket. We will search for
 * catalog.json, manifest.json and run_results.json.
 *
 * DBT Catalog, Manifest and Run Results files in GCS storage. We will search for
 * catalog.json, manifest.json and run_results.json.
 *
 * DBT Catalog, Manifest and Run Results files in Azure bucket. We will search for
 * catalog.json, manifest.json and run_results.json.
 */
export interface DBTConfigurationSource {
    /**
     * dbt cloud account Id
     */
    dbtCloudAccountId?: string;
    /**
     * dbt cloud account authentication token
     */
    dbtCloudAuthToken?: string;
    /**
     * When no job IDs are set, extract the dbt run artifacts from the latest completed run of
     * every job of the project (or of the account, when no project is set) instead of only the
     * most recent run. CI jobs are skipped.
     */
    dbtCloudIngestAllJobs?: boolean;
    /**
     * Comma-separated IDs of the dbt cloud jobs to extract the dbt run artifacts from, using
     * the latest completed run of each job. If left empty, the artifacts of the most recent
     * completed run across all jobs are used.
     */
    dbtCloudJobId?: string;
    /**
     * In case of multiple projects in a dbt cloud account, specify the project's id from which
     * you want to extract the dbt run artifacts
     */
    dbtCloudProjectId?: string;
    /**
     * URL to connect to your dbt cloud instance. E.g., https://cloud.getdbt.com or
     * https://emea.dbt.com/
     */
    dbtCloudUrl?: string;
    /**
     * dbt Configuration type
     */
    dbtConfigType: DbtConfigType;
    /**
     * DBT catalog file path to extract dbt models with their column schemas.
     */
    dbtCatalogFilePath?: string;
    /**
     * DBT manifest file path to extract dbt models and associate with tables.
     */
    dbtManifestFilePath?: string;
    /**
     * DBT run results file path to extract the test results information.
     */
    dbtRunResultsFilePath?: string;
    /**
     * DBT sources file path to extract the freshness test result.
     */
    dbtSourcesFilePath?: string;
    /**
     * DBT catalog http file path to extract dbt models with their column schemas.
     */
    dbtCatalogHttpPath?: string;
    /**
     * Custom HTTP headers to include in every request when fetching dbt artifacts (e.g.
     * Authorization for private GitLab/GitHub repos).
     */
    dbtHttpHeaders?: { [key: string]: string };
    /**
     * DBT manifest http file path to extract dbt models and associate with tables.
     */
    dbtManifestHttpPath?: string;
    /**
     * DBT run results http file path to extract the test results information.
     */
    dbtRunResultsHttpPath?: string;
    /**
     * DBT sources http file path to extract freshness test results information.
     */
    dbtSourcesHttpPath?: string;
    /**
     * SSL certificate configuration for validating the server certificate when fetching dbt
     * artifacts.
     */
    dbtSSLConfig?: DbtSSLConfigClass;
    /**
     * SSL/TLS verification mode when fetching dbt artifacts over HTTPS.
     */
    dbtVerifySSL?: VerifySSL;
    /**
     * Details of the bucket where the dbt files are stored
     */
    dbtPrefixConfig?:   DBTPrefixConfig;
    dbtSecurityConfig?: DbtSecurityConfigClass;
}

/**
 * dbt Configuration type
 */
export enum DbtConfigType {
    Azure = "azure",
    Cloud = "cloud",
    Gcs = "gcs",
    HTTP = "http",
    Local = "local",
    S3 = "s3",
}

/**
 * Details of the bucket where the dbt files are stored
 */
export interface DBTPrefixConfig {
    /**
     * Name of the bucket where the dbt files are stored
     */
    dbtBucketName?: string;
    /**
     * Path of the folder where the dbt files are stored
     */
    dbtObjectPrefix?: string;
}

/**
 * AWS credentials configs.
 *
 * AWS credentials required to access the S3 file.
 *
 * AWS credentials for generating MWAA CLI token.
 *
 * AWS credentials configuration.
 *
 * Azure Cloud Credentials
 *
 * Azure Credentials
 *
 * Available sources to fetch metadata.
 *
 * GCP credentials configs.
 *
 * GCP credentials to use. If not provided, Application Default Credentials will be used.
 *
 * GCP Credentials
 *
 * GCP credentials configuration for authenticating with Pub/Sub.
 *
 * GCP credentials configuration.
 *
 * GCP Credentials for Google Drive API
 */
export interface DbtSecurityConfigClass {
    /**
     * The Amazon Resource Name (ARN) of the role to assume. Required Field in case of Assume
     * Role
     */
    assumeRoleArn?: string;
    /**
     * An identifier for the assumed role session. Use the role session name to uniquely
     * identify a session when the same role is assumed by different principals or for different
     * reasons. Required Field in case of Assume Role
     */
    assumeRoleSessionName?: string;
    /**
     * The Amazon Resource Name (ARN) of the role to assume. Optional Field in case of Assume
     * Role
     */
    assumeRoleSourceIdentity?: string;
    /**
     * AWS Access key ID.
     */
    awsAccessKeyId?: string;
    /**
     * AWS Region
     */
    awsRegion?: string;
    /**
     * AWS Secret Access Key.
     */
    awsSecretAccessKey?: string;
    /**
     * AWS Session Token.
     */
    awsSessionToken?: string;
    /**
     * Enable AWS IAM authentication. When enabled, uses the default credential provider chain
     * (environment variables, instance profile, etc.). Defaults to false for backward
     * compatibility.
     */
    enabled?: boolean;
    /**
     * EndPoint URL for the AWS
     */
    endPointURL?: string;
    /**
     * The name of a profile to use with the boto session.
     */
    profileName?: string;
    /**
     * Account Name of your storage account
     */
    accountName?: string;
    /**
     * Optional Microsoft Entra ID (Azure AD) authority host override (for example,
     * 'https://login.microsoftonline.us' for Azure US Government or
     * 'https://login.chinacloudapi.cn' for Azure China). Automatically inferred from
     * endpointSuffix when omitted.
     */
    authority?: string;
    /**
     * Your Service Principal App ID (Client ID)
     */
    clientId?: string;
    /**
     * Your Service Principal Password (Client Secret)
     */
    clientSecret?: string;
    /**
     * DNS suffix for Azure Storage endpoints. Use 'core.windows.net' for Azure Commercial
     * (default), 'core.usgovcloudapi.net' for Azure US Government, 'core.chinacloudapi.cn' for
     * Azure China, or a custom sovereign/private DNS suffix.
     */
    endpointSuffix?: string;
    /**
     * Scopes to get access token, for e.g. api://6dfX33ab-XXXX-49df-XXXX-3459eX817d3e/.default
     */
    scopes?: string;
    /**
     * Tenant ID of your Azure Subscription
     */
    tenantId?: string;
    /**
     * Key Vault Name
     */
    vaultName?: string;
    /**
     * We support two ways of authenticating to GCP i.e via GCP Credentials Values or GCP
     * Credentials Path
     */
    gcpConfig?: GCPCredentialsConfiguration;
    /**
     * we enable the authenticated service account to impersonate another service account
     */
    gcpImpersonateServiceAccount?: GCPImpersonateServiceAccountValues;
}

/**
 * We support two ways of authenticating to GCP i.e via GCP Credentials Values or GCP
 * Credentials Path
 *
 * Pass the raw credential values provided by GCP
 *
 * Pass the path of file containing the GCP credentials info
 *
 * Use the application default credentials
 */
export interface GCPCredentialsConfiguration {
    /**
     * Google Cloud auth provider certificate.
     */
    authProviderX509CertUrl?: string;
    /**
     * Google Cloud auth uri.
     */
    authUri?: string;
    /**
     * Google Cloud email.
     */
    clientEmail?: string;
    /**
     * Google Cloud Client ID.
     */
    clientId?: string;
    /**
     * Google Cloud client certificate uri.
     */
    clientX509CertUrl?: string;
    /**
     * Google Cloud private key.
     */
    privateKey?: string;
    /**
     * Google Cloud private key id.
     */
    privateKeyId?: string;
    /**
     * Project ID
     *
     * GCP Project ID to parse metadata from
     */
    projectId?: string[] | string;
    /**
     * Google Cloud token uri.
     */
    tokenUri?: string;
    /**
     * Google Cloud Platform account type.
     *
     * Google Cloud Platform ADC ( Application Default Credentials )
     */
    type?: string;
    /**
     * Google Cloud service domain, used to override the default `googleapis.com` domain for
     * sovereign or partner clouds (e.g. Trusted Partner Cloud service accounts).
     */
    universeDomain?: string;
    /**
     * Path of the file containing the GCP credentials info
     */
    path?: string;
    /**
     * Google Security Token Service audience which contains the resource name for the workload
     * identity pool and the provider identifier in that pool.
     */
    audience?: string;
    /**
     * This object defines the mechanism used to retrieve the external credential from the local
     * environment so that it can be exchanged for a GCP access token via the STS endpoint
     */
    credentialSource?: { [key: string]: string };
    /**
     * Google Cloud Platform account type.
     */
    externalType?: string;
    /**
     * Google Security Token Service subject token type based on the OAuth 2.0 token exchange
     * spec.
     */
    subjectTokenType?: string;
    /**
     * Google Security Token Service token exchange endpoint.
     */
    tokenURL?: string;
    [property: string]: any;
}

/**
 * we enable the authenticated service account to impersonate another service account
 *
 * Pass the values to impersonate a service account of Google Cloud
 */
export interface GCPImpersonateServiceAccountValues {
    /**
     * The impersonated service account email
     */
    impersonateServiceAccount?: string;
    /**
     * Number of seconds the delegated credential should be valid
     */
    lifetime?: number;
    [property: string]: any;
}

/**
 * Use incremental Metadata extraction after the first execution. This is commonly done by
 * getting the changes from Audit tables on the supporting databases.
 */
export interface IncrementalMetadataExtractionConfiguration {
    /**
     * If True, enables Metadata Extraction to be incremental
     */
    enabled: boolean;
    /**
     * Number os days to search back for a successful pipeline run. The timestamp of the last
     * found successful pipeline run will be used as a base to search for updated entities.
     */
    lookbackDays?: number;
    /**
     * Number of days to add to the last successful pipeline run timestamp to search for updated
     * entities.
     */
    safetyMarginDays?: number;
}

/**
 * Details required to generate Lineage
 */
export interface LineageInformation {
    /**
     * List of service path prefixes for lineage matching. Supported formats: DBServiceName,
     * DBServiceName.DatabaseName, DBServiceName.DatabaseName.SchemaName, or
     * DBServiceName.DatabaseName.SchemaName.TableName
     */
    dbServicePrefixes?: string[];
    /**
     * List of API Service Names for creation of lineage
     */
    apiServiceNames?: string[];
    /**
     * List of Database Service Names for creation of lineage
     */
    dbServiceNames?: string[];
    /**
     * List of Messaging Service Names for creation of lineage
     */
    messagingServiceNames?: string[];
    /**
     * List of Search Service Names for creation of lineage
     */
    searchServiceNames?: string[];
    /**
     * List of Storage Service Names for creation of lineage
     */
    storageServiceNames?: string[];
    [property: string]: any;
}

/**
 * This schema defines all possible metric types in OpenMetadata.
 */
export enum MetricType {
    CardinalityDistribution = "cardinalityDistribution",
    ColumnCount = "columnCount",
    ColumnNames = "columnNames",
    CountInSet = "countInSet",
    DistinctCount = "distinctCount",
    DistinctProportion = "distinctProportion",
    DuplicateCount = "duplicateCount",
    FirstQuartile = "firstQuartile",
    Histogram = "histogram",
    ILikeCount = "iLikeCount",
    ILikeRatio = "iLikeRatio",
    InterQuartileRange = "interQuartileRange",
    LikeCount = "likeCount",
    LikeRatio = "likeRatio",
    Max = "max",
    MaxLength = "maxLength",
    Mean = "mean",
    Median = "median",
    Min = "min",
    MinLength = "minLength",
    NonParametricSkew = "nonParametricSkew",
    NotLikeCount = "notLikeCount",
    NotRegexCount = "notRegexCount",
    NullCount = "nullCount",
    NullMissingCount = "nullMissingCount",
    NullProportion = "nullProportion",
    RegexCount = "regexCount",
    RowCount = "rowCount",
    Stddev = "stddev",
    Sum = "sum",
    System = "system",
    ThirdQuartile = "thirdQuartile",
    UniqueCount = "uniqueCount",
    UniqueProportion = "uniqueProportion",
    ValueRank = "valueRank",
    ValuesCount = "valuesCount",
}

/**
 * Operation to be performed on the entity
 */
export interface Operation {
    /**
     * Entity to be modified
     */
    entityLink: string;
    /**
     * The id of the operation
     */
    id: string;
    /**
     * The configuration for the operation to be applied
     */
    parameters: ReverseIngestionConfig;
    /**
     * Templated SQL command to be used for the operation. Context parameters will be populated
     * based on the event type.
     */
    SQLTemplate?: string;
    /**
     * Type of operation to perform
     */
    type: OperationType;
}

/**
 * The configuration for the operation to be applied
 *
 * Configuration for updating descriptions
 *
 * Configuration for updating owners
 *
 * Configuration for updating tags
 */
export interface ReverseIngestionConfig {
    /**
     * New description of the service
     */
    newDescription?: string;
    /**
     * Previous description of the service
     */
    previousDescription?: string;
    /**
     * Added owners to be applied
     */
    addedOwners?: EntityReference[];
    /**
     * Removed owners from the entity
     */
    removedOwners?: EntityReference[];
    /**
     * Added tags to be applied
     */
    addedTags?: TierElement[];
    /**
     * Removed tags of the entity
     */
    removedTags?: TierElement[];
}

/**
 * Type of operation to perform
 */
export enum OperationType {
    UpdateDescription = "UPDATE_DESCRIPTION",
    UpdateOwner = "UPDATE_OWNER",
    UpdateTags = "UPDATE_TAGS",
}

/**
 * Advanced configuration for managing owners at multiple hierarchy levels (Service,
 * Database, Schema, Table) with custom mappings and inheritance rules.
 *
 * Configuration for assigning owners to ingested entities following topology hierarchy with
 * inheritance support
 */
export interface OwnerConfiguration {
    /**
     * Owner for database entities. Can be a single owner for all databases, or a map of
     * database names to owner(s).
     */
    database?: { [key: string]: string[] | string } | string;
    /**
     * Owner for schema entities. Can be a single owner for all schemas, or a map of schema FQNs
     * to owner(s).
     */
    databaseSchema?: { [key: string]: string[] | string } | string;
    /**
     * Default owner applied to all entities when no specific owner is configured (user or team
     * name/email)
     */
    default?: string;
    /**
     * Enable child entities to inherit owner from parent entities when they don't have a
     * specific owner configured
     */
    enableInheritance?: boolean;
    /**
     * Owner for the service level
     */
    service?: string;
    /**
     * Owner for table entities. Can be a single owner for all tables, or a map of table FQNs to
     * owner(s).
     */
    table?: { [key: string]: string[] | string } | string;
}

/**
 * Set how owners from source metadata update Pipeline owners. In replace mode, resolved
 * owners from the current source replace existing owners. In append mode, resolved owners
 * are appended to active existing Pipeline owners.
 */
export enum OwnershipUpdateMode {
    Append = "append",
    Replace = "replace",
}

/**
 * A single access grant entry. The per-service shape lives under `config`.
 */
export interface Policy {
    /**
     * Per-service-type policy configuration.
     */
    config: DatabasePolicyConfig;
    /**
     * Unique id of the policy entry.
     */
    id: string;
}

/**
 * Per-service-type policy configuration.
 *
 * Policy config for database service connectors (snowflake, postgres, etc.).
 */
export interface DatabasePolicyConfig {
    accessType: AccessType;
    /**
     * Column on which the grant is applied. Requires tableName. Supported only by connectors
     * that allow column-level grants; ignored otherwise.
     */
    columnName?: string;
    /**
     * List of column names requested when accessType is ColumnLevel.
     */
    columns?: string[];
    /**
     * Database on which the grant is applied.
     */
    databaseName: string;
    /**
     * ISO 8601 duration for which access is granted (e.g. P14D). Connectors that support
     * time-limited grants may use this; others ignore it.
     */
    duration?: string;
    /**
     * Grantee identifier. For USER this is typically the email/username; for ROLE the role name.
     */
    principal:       string;
    principalType?:  PrincipalType;
    requestedAccess: RequestedAccess;
    /**
     * Schema on which the grant is applied. If omitted, the grant is scoped to the database.
     */
    schemaName?: string;
    /**
     * Table on which the grant is applied. Requires schemaName.
     */
    tableName?: string;
}

/**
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
 * Type of principal the grant is issued to.
 */
export enum PrincipalType {
    Role = "ROLE",
    User = "USER",
}

/**
 * Permission level being requested.
 */
export enum RequestedAccess {
    Admin = "Admin",
    Read = "Read",
    Write = "Write",
}

/**
 * Processing Engine Configuration. If not provided, the Native Engine will be used by
 * default.
 *
 * Configuration for the native metadata ingestion engine
 *
 * This schema defines the configuration for a Spark Engine runner.
 */
export interface ProcessingEngine {
    /**
     * The type of the engine configuration
     */
    type:    ProcessingEngineType;
    config?: Config;
    /**
     * Spark Connect Remote URL.
     */
    remote?: string;
}

export interface Config {
    /**
     * Additional Spark configuration properties as key-value pairs.
     */
    extraConfig?: { [key: string]: any };
    /**
     * Temporary path to store the data.
     */
    tempPath?: string;
    [property: string]: any;
}

/**
 * The type of the engine configuration
 */
export enum ProcessingEngineType {
    Native = "Native",
    Spark = "Spark",
}

/**
 * Profile sample configuration supporting static and dynamic sampling strategies.
 */
export interface ProfileSampleConfig {
    config?: ICSamplingConfig;
    /**
     * Type of sampling to apply. STATIC: fixed sample size. DYNAMIC: sample size determined at
     * runtime based on row count thresholds.
     */
    sampleConfigType?: SampleConfigType;
}

/**
 * Configuration for dynamic sampling based on table row count.
 *
 * Configuration for static sampling based on table row count.
 */
export interface ICSamplingConfig {
    /**
     * Set to true to dynamically determine sampling percentage based on row count thresholds.
     * If false, the thresholds values passed will be used as the sampling configuration.
     */
    smartSampling?: boolean;
    /**
     * Row count thresholds for sampling. Evaluated in order from highest to lowest threshold.
     * Tables below the lowest threshold are profiled at 100% (no sampling).
     */
    thresholds?: Threshold[];
    /**
     * Percentage of data or no. of rows used to compute the profiler metrics and run data
     * quality tests
     */
    profileSample?:      number;
    profileSampleType?:  ProfileSampleType;
    samplingMethodType?: SamplingMethodType;
}

/**
 * Type of Profile Sample (percentage or rows)
 */
export enum ProfileSampleType {
    Percentage = "PERCENTAGE",
    Rows = "ROWS",
}

/**
 * Type of Sampling Method (BERNOULLI or SYSTEM)
 */
export enum SamplingMethodType {
    Bernoulli = "BERNOULLI",
    System = "SYSTEM",
}

export interface Threshold {
    /**
     * Sample percentage or row count to use for tables at or above this threshold
     */
    profileSample:      number;
    profileSampleType?: ProfileSampleType;
    /**
     * Minimum row count for this tier to apply
     */
    rowCountThreshold:   number;
    samplingMethodType?: SamplingMethodType;
}

/**
 * Type of sampling to apply. STATIC: fixed sample size. DYNAMIC: sample size determined at
 * runtime based on row count thresholds.
 */
export enum SampleConfigType {
    Dynamic = "DYNAMIC",
    Static = "STATIC",
}

/**
 * Configuration for SQL query parser selection for lineage extraction.
 *
 * Configuration for SQL query parser selection for lineage and usage extraction.
 */
export interface QueryParserConfig {
    /**
     * Choose the SQL parser for lineage extraction:
     * • Auto (default): Automatically tries SqlGlot first, falls back to SqlFluff, then
     * SqlParse. Recommended for best results.
     * • SqlGlot: High-performance parser with excellent dialect support. Falls back to SqlParse
     * on failure.
     * • SqlFluff: Comprehensive parser with strong dialect support. Falls back to SqlParse on
     * failure.
     */
    type?: QueryParserType;
}

/**
 * Choose the SQL parser for lineage extraction:
 * • Auto (default): Automatically tries SqlGlot first, falls back to SqlFluff, then
 * SqlParse. Recommended for best results.
 * • SqlGlot: High-performance parser with excellent dialect support. Falls back to SqlParse
 * on failure.
 * • SqlFluff: Comprehensive parser with strong dialect support. Falls back to SqlParse on
 * failure.
 *
 * Type of SQL query parser to use for lineage and usage extraction. Auto mode is
 * recommended for best results.
 */
export enum QueryParserType {
    Auto = "Auto",
    SQLFluff = "SqlFluff",
    SQLGlot = "SqlGlot",
}

/**
 * Service connections available for the logical test suite.
 */
export interface ServiceConnections {
    /**
     * Connection configuration for the source. ex: mysql , tableau connection.
     */
    serviceConnection: ServiceConnection;
    serviceName:       string;
}

/**
 * Connection configuration for the source. ex: mysql , tableau connection.
 *
 * Supported services
 *
 * API Service Connection.
 *
 * Dashboard Connection.
 *
 * Database Connection.
 *
 * Metadata Service Connection.
 *
 * Pipeline Connection.
 *
 * MlModel Connection.
 *
 * Storage Connection.
 *
 * search Connection.
 *
 * Security Connection.
 *
 * Drive Connection.
 *
 * MCP Service Connection.
 */
export interface ServiceConnection {
    config?: any[] | boolean | number | null | AirflowConnectionObject | string;
}

/**
 * REST Connection Config
 *
 * Looker Connection Config
 *
 * Metabase Connection Config
 *
 * PowerBI Connection Config
 *
 * PowerBIReportServer Connection Config
 *
 * Redash Connection Config
 *
 * Superset Connection Config
 *
 * Tableau Connection Config
 *
 * Mode Connection Config
 *
 * Custom Dashboard Service connection to build a source that is not supported by
 * OpenMetadata yet.
 *
 * Domo Dashboard Connection Config
 *
 * QuickSight Connection Config
 *
 * Qlik Sense Connection Config
 *
 * Lightdash Connection Config
 *
 * MicroStrategy Connection Config
 *
 * Qlik Cloud Connection Config
 *
 * Sigma Connection Config
 *
 * ThoughtSpot Connection Config
 *
 * Grafana Connection Config
 *
 * Hex Connection Config
 *
 * SQL Server Reporting Services (SSRS) provides a set of on-premises tools and services to
 * create, deploy, and manage paginated reports
 *
 * Rill Connection Config
 *
 * SAP S/4HANA Connection Config for Embedded Analytics
 *
 * Omni BI connector: models, topics, workbooks/dashboards and lineage
 *
 * Google BigQuery Connection Config
 *
 * Google BigTable Connection Config
 *
 * AWS Athena Connection Config
 *
 * Azure SQL Connection Config
 *
 * Clickhouse Connection Config
 *
 * ClickZetta Database Connection Config
 *
 * Databricks Connection Config
 *
 * Databend Database Connection Config
 *
 * Db2 Connection Config
 *
 * Druid Connection Config
 *
 * DynamoDB Connection Config
 *
 * DuckDB Connection Config
 *
 * Glue Connection Config
 *
 * Hive SQL Connection Config
 *
 * Impala SQL Connection Config
 *
 * MariaDB Database Connection Config
 *
 * Mssql Database Connection Config
 *
 * Microsoft Access Database Connection Config
 *
 * Mysql Database Connection Config
 *
 * SQLite Database Connection Config
 *
 * Oracle Database Connection Config
 *
 * Postgres Database Connection Config
 *
 * TimescaleDB Database Connection Config
 *
 * Presto Database Connection Config
 *
 * Redshift  Connection Config
 *
 * Salesforce Connection Config
 *
 * SAP SuccessFactors Connection Config
 *
 * SingleStore Database Connection Config
 *
 * Snowflake Connection Config
 *
 * Trino Connection Config
 *
 * Vertica Connection Config
 *
 * PinotDB Database Connection Config
 *
 * Datalake Connection Config
 *
 * Domo Database Connection Config
 *
 * Custom Database Service connection to build a source that is not supported by
 * OpenMetadata yet.
 *
 * Sap Hana Database Connection Config
 *
 * Logical business entities exposed by SAP S/4HANA OData services over HTTPS.
 *
 * MongoDB Connection Config
 *
 * Cassandra Connection Config
 *
 * Couchbase Connection Config
 *
 * Greenplum Database Connection Config
 *
 * Doris Database Connection Config
 *
 * StarRocks Database Connection Config
 *
 * UnityCatalog Connection Config
 *
 * SAS Connection Config
 *
 * Teradata Database Connection Config
 *
 * Sap ERP Database Connection Config
 *
 * Synapse Database Connection Config
 *
 * Exasol Database Connection Config
 *
 * Cockroach Database Connection Config
 *
 * SSAS Metadata Database Connection Config
 *
 * Epic FHIR Connection Config
 *
 * ServiceNow Connection Config
 *
 * Dremio Connection Config supporting both Dremio Cloud (SaaS) and Dremio Software
 * (self-hosted)
 *
 * Microsoft Fabric Warehouse and Lakehouse Connection Config
 *
 * BurstIQ LifeGraph Database Connection Config
 *
 * IBM Informix Database Connection Config
 *
 * IOMETE Connection Config
 *
 * QuestDB Connection Config
 *
 * Salesforce Data 360 (formerly DataCloud) Connection Config
 *
 * SAP BW/4HANA Database Connection Config
 *
 * Neo4j Connection Config
 *
 * Apache Cloudberry Database Connection Config
 *
 * Kafka Connection Config
 *
 * Redpanda Connection Config
 *
 * Kinesis Connection Config
 *
 * NATS Connection Config
 *
 * Google Cloud Pub/Sub Connection Config
 *
 * Custom Messaging Service Connection to build a source that is not supported by
 * OpenMetadata yet.
 *
 * Amundsen Connection Config
 *
 * Metadata to ElasticSearch Connection Config
 *
 * OpenMetadata Connection Config
 *
 * Atlas Connection Config
 *
 * Alation Connection Config
 *
 * Alation Sink Connection Config
 *
 * Collibra Connection Config
 *
 * Microsoft Purview curated-metadata migration connection. Only governance objects and
 * curated fields on existing OpenMetadata assets are processed.
 *
 * Airflow Metadata Database Connection Config
 *
 * Wherescape Metadata Database Connection Config
 *
 * SSIS Metadata Database Connection Config
 *
 * Glue Pipeline Connection Config
 *
 * AWS Kinesis Firehose Pipeline Connection Config
 *
 * Airbyte Metadata Database Connection Config
 *
 * Fivetran Metadata Database Connection Config
 *
 * Flink Metadata Connection Config
 *
 * Dagster Metadata Database Connection Config
 *
 * Nifi Metadata Pipeline Connection Config
 *
 * Domo Pipeline Connection Config
 *
 * Custom Pipeline Service connection to build a source that is not supported by
 * OpenMetadata yet.
 *
 * Spline Metadata Database Connection Config
 *
 * Spark Metadata Pipeline Connection Config
 *
 * OpenLineage Connection Config
 *
 * KafkaConnect Connection Config
 *
 * DBTCloud Connection Config
 *
 * Matillion Connection
 *
 * Azure Data Factory Connection Config
 *
 * Stitch Connection
 *
 * Snowplow Pipeline Connection Config
 *
 * MuleSoft Anypoint Platform Connection Config
 *
 * Microsoft Fabric Data Factory Pipeline Connection Config
 *
 * Salesforce Data 360 Pipeline Connection Config
 *
 * SAP BW/4HANA Pipeline Connection Config for Process Chain extraction.
 *
 * Tableau Pipeline Connection Config
 *
 * Lobster Connection Config. Reads the Lobster_data profiles either from the exports
 * Lobster writes (QuickReport and per-profile XML exports) in a local folder, an S3 bucket
 * or an Azure Blob container, or from a Lobster database, which also holds the run
 * history.
 *
 * MlFlow Connection Config
 *
 * Sklearn Connection Config
 *
 * Custom MlModel Service connection to build a source that is not supported by OpenMetadata
 * yet.
 *
 * SageMaker Connection Config
 *
 * Google VertexAI Connection Config
 *
 * S3 Connection.
 *
 * ADLS Connection.
 *
 * GCS Connection.
 *
 * Custom Storage Service connection to build a source that is not supported by OpenMetadata
 * yet.
 *
 * ElasticSearch Connection.
 *
 * OpenSearch Connection Config
 *
 * Custom Search Service connection to build a source that is not supported by OpenMetadata
 * yet.
 *
 * Apache Solr Connection.
 *
 * Apache Ranger Connection Config
 *
 * Google Drive Connection Config
 *
 * SharePoint Connection Config
 *
 * SFTP Connection Config for secure file transfer protocol servers.
 *
 * Custom Drive Connection to build a source that is not supported.
 *
 * MCP (Model Context Protocol) Service Connection for discovering and cataloging MCP
 * servers, their tools, resources, and prompts.
 */
export interface AirflowConnectionObject {
    /**
     * Regex to only fetch api collections with names matching the pattern.
     */
    apiCollectionFilterPattern?: FilterPattern;
    /**
     * Regex to only fetch api endpoints with names matching the pattern.
     */
    apiEndpointFilterPattern?: FilterPattern;
    /**
     * Documentation URL for the schema.
     */
    docURL?: string;
    /**
     * OpenAPI Schema source config. Provide exactly one of: a schema URL (openAPISchemaURL), a
     * local file path (openAPISchemaFilePath), or an S3 file (openAPISchemaS3URL with
     * awsCredentials).
     */
    openAPISchemaConnection?: OpenAPISchemaConnection;
    /**
     * SSL Configuration details.
     *
     * CA certificate, client certificate, and private key for SSL validation. Required when
     * verifySSL is 'validate'.
     *
     * SSL Configuration details for DB2 connection. Provide CA certificate for server
     * validation, and optionally client certificate and key for mutual TLS authentication.
     *
     * SSL/TLS certificate configuration for client authentication. Provide CA certificate,
     * client certificate, and private key for mutual TLS authentication.
     *
     * SSL Configuration details. Provide the CA certificate to validate the Informix server
     * certificate. Paste the PEM content directly or upload the certificate file.
     *
     * SSL Configuration for OpenMetadata Server
     *
     * SSL Configuration for Prefect API connection.
     */
    sslConfig?: SSLConfigObject;
    /**
     * Supports Metadata Extraction.
     *
     * Spark metadata is pushed by the Spark Agent; pull-based metadata extraction is not
     * supported.
     */
    supportsMetadataExtraction?: boolean;
    /**
     * Generated Token to connect to OpenAPI Schema.
     *
     * token to connect to Qlik Cloud.
     *
     * Hex API token for authentication. Can be personal or workspace token.
     *
     * API token to authenticate with Rill.
     *
     * API token to authenticate with Omni.
     *
     * To Connect to Dagster Cloud
     *
     * Generated Token to connect to DBTCloud.
     *
     * Token to connect to Stitch api doc
     */
    token?: string;
    /**
     * REST API Type
     *
     * Service Type
     *
     * Custom dashboard service type
     *
     * Custom database service type
     *
     * Custom messaging service type
     *
     * Custom pipeline service type
     *
     * Custom Ml model service type
     *
     * Custom storage service type
     *
     * ElasticSearch Type
     *
     * OpenSearch Type
     *
     * Custom search service type
     *
     * Solr Type
     */
    type?: AirflowConnectionType;
    /**
     * Client SSL verification. Make sure to configure the SSLConfig if enabled.
     *
     * Boolean marking if we need to verify the SSL certs for Grafana. Default to True.
     *
     * Client SSL verification.
     *
     * Boolean marking if we need to verify the SSL certs for Rill. Default to True.
     *
     * Client SSL verification. Use 'no-ssl' for plain HTTP, 'ignore' to skip certificate
     * validation, 'validate' to verify against a CA certificate.
     *
     * Flag to verify SSL Certificate for OpenMetadata Server.
     *
     * Boolean marking if we need to verify the SSL certs for KafkaConnect REST API. True by
     * default.
     */
    verifySSL?: boolean | VerifySSL;
    /**
     * Regex exclude or include charts that matches the pattern.
     *
     * Regex to exclude or include charts that matches the pattern.
     */
    chartFilterPattern?: FilterPattern;
    /**
     * User's Client ID. This user should have privileges to read all the metadata in Looker.
     *
     * client_id for PowerBI.
     *
     * Client ID for DOMO
     *
     * client_id for Sigma.
     *
     * OAuth2 Client ID. Required when authType is OAuth2Credentials.
     *
     * Azure Application (client) ID for service principal authentication.
     *
     * Azure Application (client) ID for Service Principal authentication.
     *
     * Application (client) ID from Azure Active Directory
     */
    clientId?: string;
    /**
     * User's Client Secret.
     *
     * clientSecret for PowerBI.
     *
     * clientSecret for Sigma.
     *
     * Azure Application client secret for service principal authentication.
     *
     * Azure Application client secret for Service Principal authentication.
     *
     * Application (client) secret from Azure Active Directory
     */
    clientSecret?: string;
    /**
     * Regex to exclude or include dashboards that matches the pattern.
     */
    dashboardFilterPattern?: FilterPattern;
    /**
     * Regex exclude or include data models that matches the pattern.
     *
     * Regex to exclude or include data models (Omni topics) that matches the pattern.
     */
    dataModelFilterPattern?: FilterPattern;
    /**
     * Optional URL for human-facing Looker links when the API URL differs from the browser
     * URL.
     *
     * Qlik Sense Base URL, used for genrating dashboard & chat url
     */
    displayUrl?: string;
    /**
     * Credentials to extract the .lkml files from a repository. This is required to get all the
     * lineage and definitions.
     */
    gitCredentials?: Credentials | string;
    /**
     * URL to the Looker instance.
     *
     * Host and Port of the Metabase instance.
     *
     * Dashboard URL for PowerBI service.
     *
     * Dashboard URL for PowerBI Report Server.
     *
     * URL for the Redash instance
     *
     * URL for the superset instance.
     *
     * Tableau Server url.
     *
     * URL for the mode instance.
     *
     * URL for the Qlik instance.
     *
     * Address for your running Lightdash instance
     *
     * Host and Port of the MicroStrategy instance, without the Library path, such as
     * `https://host:port`.
     *
     * Host and Port of the Qlik Cloud instance.
     *
     * Sigma API url.
     *
     * ThoughtSpot instance URL. Example: https://my-company.thoughtspot.cloud
     *
     * URL to the Grafana instance.
     *
     * Hex API URL. For Hex.tech cloud, use https://app.hex.tech
     *
     * Host and Port of the Ssrs instance.
     *
     * URL of a Rill Developer runtime or Rill Cloud project endpoint.
     *
     * Base URL of the SAP S/4HANA instance (e.g. https://s4hana.example.com).
     *
     * URL of the Omni instance, e.g. `https://your-org.omniapp.co`. The `/api` path is added
     * automatically.
     *
     * BigQuery APIs URL.
     *
     * Host and port of the AzureSQL service.
     *
     * Host and port of the Clickhouse service.
     *
     * Complete ClickZetta instance and service host, with an optional port.
     *
     * Host and port of the Databricks service.
     *
     * Host and port of the Databend HTTP query service. The default self-hosted port is 8000.
     *
     * Host and port of the DB2 service.
     *
     * Host and port of the Druid service.
     *
     * Host and port of the Hive service.
     *
     * Host and port of the Impala service.
     *
     * Host and port of the MariaDB service.
     *
     * Host and port of the MSSQL service.
     *
     * Host and port of the MySQL service. For GCP CloudSQL, use the instance connection name in
     * the format 'project_id:region:instance_name'.
     *
     * Host and port of the SQLite service. Blank for in-memory database.
     *
     * Host and port of the Oracle service.
     *
     * Host and port of the source service.
     *
     * Host and port of the TimescaleDB service.
     *
     * Host and port of the Presto service.
     *
     * Host and port of the Redshift service.
     *
     * Host and port of the SingleStore service.
     *
     * Host and port of the Trino service.
     *
     * Host and port of the Vertica service.
     *
     * Host and port of the PinotDB Broker service.
     *
     * Host and port of the MongoDB service when using the `mongodb` connection scheme. Only
     * host when using the `mongodb+srv` scheme.
     *
     * Host and port of the Cassandra service when using the `cassandra` connection scheme. Only
     * host when using the `cassandra+srv` scheme.
     *
     * Host and port of the Doris service.
     *
     * Host and port of the StarRocks service.
     *
     * Host and port of the Teradata service.
     *
     * Host and Port of the SAP ERP instance.
     *
     * Host and port of the Azure Synapse service.
     *
     * Host and port of the Cockrooach service.
     *
     * ServiceNow instance URL (e.g., https://your-instance.service-now.com)
     *
     * Host and port of the Microsoft Fabric SQL endpoint (e.g.,
     * your-workspace.datawarehouse.fabric.microsoft.com:1433).
     *
     * Host and port of the Informix service.
     *
     * Host and port of the IOMETE service, e.g. dev.iomete.cloud:443
     *
     * Host and port of the QuestDB service (default PostgreSQL wire protocol port is 8812).
     *
     * Host and port of the SAP HANA instance underlying BW/4HANA, e.g. hana-host:30015.
     *
     * Host and port of the Neo4j server, e.g. `localhost:7687`. The port can be omitted to use
     * 7687.
     *
     * Host and port of the Cloudberry coordinator (default port 5432).
     *
     * Pub/Sub APIs URL. For local testing with the emulator, use http://localhost:8085.
     *
     * Host and port of the Amundsen Neo4j Connection. This expect a URI format like:
     * bolt://localhost:7687.
     *
     * OpenMetadata Server Config. Must include API end point ex: http://localhost:8585/api
     *
     * Host and port of the Atlas service.
     *
     * Host and port of the Alation service.
     *
     * Host and port of the Collibra service.
     *
     * Pipeline Service Management/UI URI.
     *
     * Pipeline Service Management/UI URL.
     *
     * Spline REST Server Host & Port.
     *
     * Prefect API base URL. Use https://api.prefect.cloud for Prefect Cloud, or your
     * self-hosted server's URL, e.g. http://localhost:4200.
     *
     * KafkaConnect Service Management/UI URI.
     *
     * Host and port of the Stitch API host
     *
     * MuleSoft Anypoint Platform URL. Use https://anypoint.mulesoft.com for US cloud,
     * https://eu1.anypoint.mulesoft.com for EU cloud, or your on-premises URL.
     *
     * Tableau Server URL.
     *
     * Base URL of the Lobster_data web interface, used to link each pipeline to its profile.
     * The exports only contain the server's local address, so no link is created without this
     * value.
     *
     * Host and port of the ElasticSearch service.
     *
     * Host and port of the OpenSearch service.
     *
     * Base URL of the Solr instance, e.g. `http://localhost:8983/solr`. For SolrCloud, point at
     * any node of the cluster.
     *
     * Apache Ranger Admin URL.
     */
    hostPort?: string;
    /**
     * Regex to exclude or include projects that matches the pattern.
     */
    projectFilterPattern?: FilterPattern;
    /**
     * API token to connect to Metabase. Use this instead of username/password for token-based
     * authentication.
     *
     * API key of the redash instance to access.
     *
     * The personal access token you can generate in the Lightdash app under the user settings
     *
     * Service Account Token to authenticate to the Grafana APIs. Use Service Account Tokens
     * (format: glsa_xxxx) for authentication. Legacy API Keys are no longer supported by
     * Grafana as of January 2025. Both self-hosted and Grafana Cloud are supported. Requires
     * Admin role for full metadata extraction.
     *
     * API key to authenticate with the SAP ERP APIs.
     *
     * Fivetran API Key.
     *
     * API Key for Snowplow Console API
     */
    apiKey?: string;
    /**
     * Password to connect to Metabase. Required for basic authentication.
     *
     * Password to connect to PowerBI report server.
     *
     * Password to connect to MicroStrategy.
     *
     * Password to connect to Ssrs.
     *
     * Password to connect to AzureSQL.
     *
     * Password to connect to Clickhouse.
     *
     * Password to connect to Databend.
     *
     * Password to connect to DB2.
     *
     * Password to connect to Druid.
     *
     * Password to connect to Hive.
     *
     * Password to connect to Impala.
     *
     * Password to connect to MariaDB.
     *
     * Password to connect to MSSQL.
     *
     * Password to connect to SQLite. Blank for in-memory database.
     *
     * Password to connect to Oracle.
     *
     * Password to connect to Presto.
     *
     * Password to connect to Salesforce.
     *
     * Password for BasicAuth authentication. Required when authType is BasicAuth.
     *
     * Password to connect to SingleStore.
     *
     * Password to connect to Snowflake.
     *
     * Password to connect to Vertica.
     *
     * password to connect to the PinotDB.
     *
     * Password to connect to MongoDB.
     *
     * Password to connect to Couchbase.
     *
     * Password to connect to Doris.
     *
     * Password to connect to StarRocks.
     *
     * Password to connect to SAS Viya
     *
     * Password to connect to Teradata.
     *
     * Password to connect to Azure Synapse.
     *
     * Password to connect to Exasol.
     *
     * Password
     *
     * Password to connect to ServiceNow.
     *
     * Password to connect to BurstIQ.
     *
     * Password to connect to Informix.
     *
     * Password to connect to IOMETE.
     *
     * Password for the HANA database user.
     *
     * Password to connect to Neo4j.
     *
     * password to connect to the Amundsen Neo4j Connection.
     *
     * password to connect  to the Atlas.
     *
     * Password to connect to the Collibra.
     *
     * Password to connect to Solr.
     */
    password?: string;
    /**
     * Username to connect to Metabase. Required for basic authentication.
     *
     * Username to connect to PowerBI report server.
     *
     * Username for Redash
     *
     * Username to connect to MicroStrategy. This user should have privileges to read all the
     * metadata in MicroStrategy.
     *
     * Username to connect to Ssrs.
     *
     * Username to connect to AzureSQL. This user should have privileges to read the metadata.
     *
     * Username to connect to Clickhouse. This user should have privileges to read all the
     * metadata in Clickhouse.
     *
     * Username to connect to ClickZetta.
     *
     * Username to connect to Databend. The user must be able to read system and
     * information_schema metadata.
     *
     * Username to connect to DB2. This user should have privileges to read all the metadata in
     * DB2.
     *
     * Username to connect to Druid. This user should have privileges to read all the metadata
     * in Druid.
     *
     * Username to connect to Hive. This user should have privileges to read all the metadata in
     * Hive.
     *
     * Username to connect to Impala. This user should have privileges to read all the metadata
     * in Impala.
     *
     * Username to connect to MariaDB. This user should have privileges to read all the metadata
     * in MariaDB.
     *
     * Username to connect to MSSQL. This user should have privileges to read all the metadata
     * in MsSQL.
     *
     * Username to connect to MySQL. This user should have privileges to read all the metadata
     * in Mysql.
     *
     * Username to connect to SQLite. Blank for in-memory database.
     *
     * Username to connect to Oracle. This user should have privileges to read all the metadata
     * in Oracle.
     *
     * Username to connect to Postgres. This user should have privileges to read all the
     * metadata in Postgres.
     *
     * Username to connect to TimescaleDB. This user should have privileges to read all the
     * metadata in TimescaleDB.
     *
     * Username to connect to Presto. This user should have privileges to read all the metadata
     * in Postgres.
     *
     * Username to connect to Redshift. This user should have privileges to read all the
     * metadata in Redshift.
     *
     * Username to connect to Salesforce. This user should have privileges to read all the
     * metadata in Salesforce.
     *
     * SAP SuccessFactors user login name. For BasicAuth: used as the credential username. For
     * OAuth2Credentials: used as the SAML NameID — the user on whose behalf the token is
     * requested. The user must exist in the SF system and be permitted to use the OAuth2
     * application.
     *
     * Username to connect to SingleStore. This user should have privileges to read all the
     * metadata in MySQL.
     *
     * Username to connect to Snowflake. This user should have privileges to read all the
     * metadata in Snowflake.
     *
     * Username to connect to Trino. This user should have privileges to read all the metadata
     * in Trino.
     *
     * Username to connect to Vertica. This user should have privileges to read all the metadata
     * in Vertica.
     *
     * username to connect to the PinotDB. This user should have privileges to read all the
     * metadata in PinotDB.
     *
     * Username to connect to MongoDB. This user should have privileges to read all the metadata
     * in MongoDB.
     *
     * Username to connect to Cassandra. This user should have privileges to read all the
     * metadata in Cassandra.
     *
     * Username to connect to Couchbase. This user should have privileges to read all the
     * metadata in Couchbase.
     *
     * Username to connect to Greenplum. This user should have privileges to read all the
     * metadata in Greenplum.
     *
     * Username to connect to Doris. This user should have privileges to read all the metadata
     * in Doris.
     *
     * Username to connect to StarRocks. This user should have privileges to read all the
     * metadata in StarRocks.
     *
     * Username to connect to SAS Viya.
     *
     * Username to connect to Teradata. This user should have privileges to read all the
     * metadata in Teradata.
     *
     * Username to connect to Azure Synapse. This user should have privileges to read all the
     * metadata in Azure Synapse.
     *
     * Username to connect to Exasol. This user should have privileges to read all the metadata
     * in Exasol.
     *
     * Username to connect to Cockroach. This user should have privileges to read all the
     * metadata in Cockroach.
     *
     * Username
     *
     * Username to connect to ServiceNow. This user should have read access to sys_db_object and
     * sys_dictionary tables.
     *
     * Username to connect to BurstIQ. This user should have privileges to read all the metadata
     * in BurstIQ LifeGraph.
     *
     * Username to connect to Informix. This user should have privileges to read all the
     * metadata in Informix.
     *
     * Username to connect to IOMETE.
     *
     * Username to connect to QuestDB.
     *
     * HANA database username with access to BW metadata tables.
     *
     * Username to connect to Neo4j. The user needs read access to the graph schema of the
     * database.
     *
     * Username to connect to Cloudberry. This user should have privileges to read all the
     * metadata in Cloudberry.
     *
     * username to connect to the Amundsen Neo4j Connection.
     *
     * username to connect  to the Atlas. This user should have privileges to read all the
     * metadata in Atlas.
     *
     * Username to connect to the Collibra. This user should have privileges to read all the
     * metadata in Collibra.
     *
     * Username to connect to Solr. This user should have privileges to read all the metadata in
     * Solr.
     */
    username?: string;
    /**
     * API URL to call powerbi rest apis to extract metadata. Default to
     * `https://api.powerbi.com`. You can provide youw own in case of different environment
     */
    apiURL?: string;
    /**
     * Authority URI for the PowerBI service.
     */
    authorityURI?: string;
    /**
     * Display Table Name from source instead of renamed table name for datamodel tables
     */
    displayTableNameFromSource?: boolean;
    /**
     * Ingest tables, columns and measures that are marked as hidden in Power BI.
     */
    includeHiddenFields?: boolean;
    /**
     * Entity Limit set here will be used to paginate the PowerBi APIs
     */
    pagination_entity_per_page?: number;
    /**
     * Source to get the .pbit files to extract lineage information
     */
    pbitFilesSource?: PowerBIPbitFilesSource;
    /**
     * PowerBI secrets.
     */
    scope?: string[];
    /**
     * Tenant ID for PowerBI.
     *
     * Azure Directory (tenant) ID for service principal authentication.
     *
     * Azure Directory (tenant) ID for Service Principal authentication.
     *
     * Directory (tenant) ID from Azure Active Directory
     */
    tenantId?: string;
    /**
     * Fetch the PowerBI metadata using admin APIs
     */
    useAdminApis?: boolean;
    /**
     * Web Portal Virtual Directory Name.
     */
    webPortalVirtualDirectory?: string;
    /**
     * Version of the Redash instance
     */
    redashVersion?: string;
    /**
     * Choose between API or database connection fetch metadata from superset.
     *
     * Choose between local file system path (object) or S3 bucket location (object) for Access
     * database files.
     *
     * Choose between Database connection or HDB User Store connection.
     *
     * Choose between mysql and postgres connection for alation database
     *
     * Choose between database connection or REST API connection to fetch metadata from
     * Airflow.
     *
     * Matillion Auth Configuration
     *
     * Where to read the Lobster profiles from: the location of the QuickReport and
     * ExportProfiles XML files, or a Lobster database. Every .xml file in an export location is
     * read, so it must hold only Lobster exports. The database is only read, so a login with
     * read access is enough. Run history is ingested only from the database.
     */
    connection?: SupersetConnectionClass | string;
    /**
     * Tableau API version. If not provided, the version will be used from the tableau server.
     *
     * Sigma API version.
     *
     * ThoughtSpot API version to use
     *
     * SAP SuccessFactors OData API version.
     *
     * OpenMetadata server API version to use.
     *
     * Airbyte API version.
     */
    apiVersion?: string;
    /**
     * Types of methods used to authenticate to the tableau instance
     *
     * Choose Basic Auth (username/password) for on-premise or OAuth 2.0 Client Credentials for
     * SAP S/4HANA Cloud.
     *
     * Choose the ClickZetta authentication configuration.
     *
     * Choose between different authentication types for Databricks.
     *
     * Choose Auth Config Type.
     *
     * Choose Auth Configuration Type.
     *
     * Choose how to authenticate with SAP SuccessFactors OData API.
     *
     * Choose between Dremio Cloud (SaaS) or Dremio Software (self-hosted) authentication.
     *
     * Credential the service principal uses to obtain Microsoft Entra ID access tokens for the
     * Fabric SQL endpoint.
     *
     * Password authentication for Cloudberry.
     *
     * NATS authentication method. Leave empty for anonymous authentication.
     *
     * Types of methods used to authenticate to the alation instance
     *
     * Choose between Prefect Cloud or a self-hosted Prefect Server.
     *
     * Authentication type to connect to Apache Ranger.
     *
     * Authentication method: username/password or SSH private key
     */
    authType?: AuthenticationType | NoConfigAuthenticationTypes;
    /**
     * Pagination limit used while querying the tableau metadata API for getting data sources
     *
     * Pagination limit used while querying the SAP ERP API for fetching the entities
     *
     * Pagination limit used when fetching Data 360 objects. The default value is 10, and the
     * valid range is 1-100
     *
     * Pagination limit used for Alation APIs pagination
     *
     * Pagination limit used when fetching Data 360 objects. The default value is 10, and the
     * valid range is 1-200
     */
    paginationLimit?: number;
    /**
     * Proxy URL for the tableau server. If not provided, the hostPort will be used. This is
     * used to generate the dashboard & Chart URL.
     */
    proxyURL?: string;
    /**
     * Tableau Site Name.
     *
     * SharePoint site name
     */
    siteName?: string;
    /**
     * Access Token for Mode Dashboard
     *
     * Access token to connect to DOMO
     */
    accessToken?: string;
    /**
     * Access Token Password for Mode Dashboard
     */
    accessTokenPassword?: string;
    /**
     * Filter query parameter for some of the Mode API calls
     */
    filterQueryParam?: string;
    /**
     * Mode Workspace Name
     */
    workspaceName?: string;
    /**
     * Additional options appended to the Databend SQLAlchemy connection URL. For a non-TLS HTTP
     * endpoint, such as the default self-hosted port 8000, set sslmode to disable. For a TLS
     * endpoint, set sslmode to enable.
     */
    connectionOptions?: { [key: string]: string };
    /**
     * Source Python Class Name to instantiated by the ingestion workflow
     */
    sourcePythonClass?: string;
    /**
     * API Host to connect to DOMO instance
     */
    apiHost?: string;
    /**
     * URL of your Domo instance, e.g., https://openmetadata.domo.com
     */
    instanceDomain?: string;
    /**
     * Secret Token to connect DOMO
     *
     * Secret token to connect to DOMO
     */
    secretToken?: string;
    /**
     * AWS Account ID
     */
    awsAccountId?: string;
    awsConfig?:    AWSCredentials;
    /**
     * The authentication method that the user uses to sign in.
     */
    identityType?: IdentityType;
    /**
     * The Amazon QuickSight namespace that contains the dashboard IDs in this request ( To be
     * provided when identityType is `ANONYMOUS` )
     */
    namespace?:    string;
    certificates?: QlikCertificatesBy;
    /**
     * User Directory.
     */
    userDirectory?: string;
    /**
     * User ID.
     */
    userId?: string;
    /**
     * Validate Host Name
     */
    validateHostName?: boolean;
    /**
     * The Project UUID for your Lightdash instance
     */
    projectUUID?: string;
    /**
     * Use if your Lightdash instance is behind a proxy like (Cloud IAP)
     */
    proxyAuthentication?: string;
    /**
     * The Space UUID for your Lightdash instance
     */
    spaceUUID?: string;
    /**
     * Path of the MicroStrategy Library web app on the server, such as `MicroStrategyLibrary`.
     * Change it only when the Library app is deployed under another name, for example
     * `MicroStrategyLibrary2`.
     */
    libraryPath?: string;
    /**
     * Login Mode for Microstrategy's REST API connection. You can authenticate with one of the
     * following authentication modes: `Standard (1)`, `Anonymous (8)`, `LDAP (16)`. Default
     * will be `Standard (1)`. If you're using demo account for Microstrategy, it will be needed
     * to authenticate through loginMode `8`.
     */
    loginMode?: string;
    /**
     * MicroStrategy Project Name
     *
     * Project name to create the refreshToken. Can be anything
     */
    projectName?: string;
    /**
     * Space types of Qlik Cloud to filter the dashboards ingested into the platform.
     */
    spaceTypes?: SpaceType[];
    /**
     * Ingest every workbook and data model in the Sigma organization. By default, Sigma's API
     * lists only the workbooks and data models that the owner of the client credentials can
     * access. When on, the connector adds Sigma's skipPermissionCheck=true parameter to the
     * workbook and data model listings, and excludeExplorations=true to the workbook listing so
     * that private custom views are not ingested. The client credentials must belong to a user
     * with the Admin account type: Sigma documents skipPermissionCheck as available only to
     * admins.
     */
    listAllAssets?: boolean;
    /**
     * ThoughtSpot authentication configuration
     *
     * Choose between Connected App (OAuth 2.0) or Basic Authentication.
     */
    authentication?: Authenticationation;
    /**
     * Org ID for multi-tenant ThoughtSpot instances. This is applicable for ThoughtSpot Cloud
     * only.
     */
    orgId?: string;
    /**
     * Page size for pagination in API requests. Default is 100.
     */
    pageSize?: number;
    /**
     * Whether to import Hex project categories as OpenMetadata tags
     *
     * Include Tags for Indexing
     *
     * Migrate Purview classifications and labels as tags under the classification set in
     * classificationName.
     */
    includeTags?: boolean;
    /**
     * Type of token to use for authentication
     */
    tokenType?: TokenType;
    /**
     * SAP client number (Mandant), typically a 3-digit string (e.g. '100').
     */
    clientNumber?: string;
    /**
     * Supports Lineage Extraction.
     */
    supportsLineageExtraction?: boolean;
    /**
     * Billing Project ID
     */
    billingProjectId?:    string;
    connectionArguments?: { [key: string]: any };
    /**
     * Cost per TiB for BigQuery usage
     */
    costPerTB?: number;
    /**
     * GCP Credentials
     *
     * Azure Credentials
     *
     * GCP Credentials for Google Drive API
     */
    credentials?: PurpleGCPCredentials;
    /**
     * Regex to only include/exclude databases that matches the pattern.
     *
     * Regex to only include or exclude matching databases.
     *
     * Regex to include or exclude Databend catalogs. Only the `default` catalog is currently
     * ingested.
     *
     * Regex to only include/exclude namespaces (sources/spaces) that match the pattern. In
     * Dremio Cloud, namespaces are mapped as databases.
     */
    databaseFilterPattern?: FilterPattern;
    /**
     * Option to include policy tags as part of column description.
     */
    includePolicyTags?: boolean;
    /**
     * Regex to only include/exclude schemas that matches the pattern.
     *
     * Regex to only include or exclude matching schemas.
     *
     * Regex to include or exclude Databend databases.
     *
     * Regex to only include/exclude schemas that matches the pattern. System schemas
     * (information_schema, _statistics_, sys) are excluded by default.
     *
     * Regex to include/exclude FHIR resource categories
     *
     * Regex to only include/exclude folders that match the pattern. In Dremio Cloud, folders
     * are mapped as schemas.
     *
     * Regex to only include/exclude IOMETE databases (e.g. 'default', 'finance_db') that match
     * the pattern. In IOMETE, a database corresponds to an OpenMetadata schema.
     *
     * Regex to only include/exclude InfoAreas that match the pattern.
     */
    schemaFilterPattern?: FilterPattern;
    /**
     * SQLAlchemy driver scheme options.
     *
     * Mongo connection scheme options.
     *
     * Couchbase driver scheme options.
     *
     * Neo4j driver URI scheme. Use `neo4j+s` for Neo4j Aura.
     */
    scheme?: AirflowConnectionScheme;
    /**
     * Regex to only include/exclude stored procedures that matches the pattern.
     */
    storedProcedureFilterPattern?:          FilterPattern;
    supportsAutoPartitionDetection?:        boolean;
    supportsDatabase?:                      boolean;
    supportsDataDiff?:                      boolean;
    supportsDBTExtraction?:                 boolean;
    supportsIncrementalMetadataExtraction?: boolean;
    supportsProfiler?:                      boolean;
    supportsQueryComment?:                  boolean;
    supportsSystemProfile?:                 boolean;
    /**
     * Supports Usage Extraction.
     */
    supportsUsageExtraction?: boolean;
    /**
     * Regex to only include/exclude tables that matches the pattern.
     *
     * Regex to only include or exclude matching tables.
     *
     * Regex to include or exclude tables and views.
     *
     * Regex to include/exclude FHIR resource types
     *
     * Regex to only include/exclude tables that match the pattern.
     *
     * Regex to only include/exclude dictionaries (tables) that matches the pattern.
     *
     * Regex to only include/exclude InfoProviders (ADSOs, CompositeProviders) that match the
     * pattern.
     */
    tableFilterPattern?: FilterPattern;
    /**
     * Taxonomy location used to fetch policy tags
     */
    taxonomyLocation?: string;
    /**
     * Project IDs used to fetch policy tags
     */
    taxonomyProjectID?: string[];
    /**
     * BigQuery location used for usage and profiler system metrics. Enter a multi-region such
     * as `us` or `eu`, or the name of a single region.
     */
    usageLocation?: string;
    /**
     * Catalog ID for Athena. For S3 Tables, use the format 's3tablescatalog/<bucket-name>'. For
     * cross-account Glue catalogs, use the AWS account ID. If not provided, defaults to the
     * caller's AWS account.
     */
    catalogId?: string;
    /**
     * Optional name to give to the database in OpenMetadata. If left blank, we will use default
     * as the database name.
     *
     * ClickZetta workspace to ingest.
     *
     * Optional name to give to the database in OpenMetadata. If left blank, the DuckDB catalog
     * name (the file name without its extension) is used.
     *
     * Optional name to give to the database in OpenMetadata. If left blank, the Glue Catalog ID
     * (your AWS account ID) is used. This only names the database in OpenMetadata, it does not
     * select which Glue database to ingest.
     *
     * Optional name to give to the database in OpenMetadata. If left blank, we will use 'epic'
     * as the database name.
     *
     * Neo4j database to extract metadata from. If left blank, the user's home database is used.
     */
    databaseName?: string;
    /**
     * S3 Staging Directory. Example: s3://postgres/input/
     */
    s3StagingDir?: string;
    /**
     * Athena workgroup that runs the ingestion queries and whose query history usage and
     * lineage read. When empty, queries run in the default workgroup and query history is read
     * from every enabled workgroup.
     */
    workgroup?: string;
    /**
     * This parameter determines the mode of authentication for connecting to AzureSQL using
     * ODBC. If 'Active Directory Password' is selected, you need to provide the password. If
     * 'Active Directory Integrated' is selected, password is not required as it uses the
     * logged-in user's credentials. This mode is useful for establishing secure and seamless
     * connections with AzureSQL.
     *
     * This parameter determines the mode of authentication for connecting to Azure Synapse
     * using ODBC. If 'Active Directory Password' is selected, you need to provide the password.
     * If 'Active Directory Integrated' is selected, password is not required as it uses the
     * logged-in user's credentials. If 'Active Directory Service Principal' is selected, you
     * need to provide clientId, clientSecret and tenantId. This mode is useful for establishing
     * secure and seamless connections with Azure Synapse.
     */
    authenticationMode?: any[] | boolean | number | null | AuthenticationModeObject | string;
    /**
     * Initial database to connect to. Metadata reading is restricted to this database unless
     * Ingest All Databases is enabled, in which case this database is used as the entry point
     * to discover and scan all databases.
     *
     * Database of the data source.
     *
     * Database of the data source. This is optional parameter, if you would like to restrict
     * the metadata reading to a single database. When left blank, OpenMetadata Ingestion
     * attempts to scan all the databases.
     *
     * Initial Redshift database to connect to. If you want to ingest all databases, set
     * ingestAllDatabases to true.
     *
     * Optional: Restrict metadata ingestion to a specific namespace (source/space). When left
     * blank, all namespaces will be ingested.
     *
     * Database of the data source. This is the name of your Fabric Warehouse or Lakehouse. This
     * is optional parameter, if you would like to restrict the metadata reading to a single
     * database. When left blank, OpenMetadata Ingestion attempts to scan all the databases.
     */
    database?: string;
    /**
     * SQLAlchemy driver for AzureSQL.
     *
     * ODBC driver version in case of pyodbc connection.
     */
    driver?: string;
    /**
     * Ingest data from all databases in Azuresql. You can use databaseFilterPattern on top of
     * this.
     *
     * Ingest data from all databases in Mssql. You can use databaseFilterPattern on top of
     * this.
     *
     * Ingest data from all databases in Postgres. You can use databaseFilterPattern on top of
     * this.
     *
     * Ingest data from all databases in TimescaleDB. You can use databaseFilterPattern on top
     * of this.
     *
     * Ingest data from all databases in Redshift. You can use databaseFilterPattern on top of
     * this.
     *
     * Ingest data from all databases in Greenplum. You can use databaseFilterPattern on top of
     * this.
     *
     * Ingest data from all databases in Azure Synapse. You can use databaseFilterPattern on top
     * of this.
     *
     * Ingest data from all databases (Warehouses and Lakehouses) in Microsoft Fabric. You can
     * use databaseFilterPattern on top of this.
     *
     * Ingest data from all databases in Informix. You can use databaseFilterPattern on top of
     * this.
     *
     * Ingest data from all databases in Cloudberry. You can use databaseFilterPattern on top of
     * this.
     */
    ingestAllDatabases?: boolean;
    /**
     * Database Schema of the data source. This is optional parameter, if you would like to
     * restrict the metadata reading to a single schema. When left blank, OpenMetadata Ingestion
     * attempts to scan all the schemas.
     *
     * Optional schema restriction. When omitted, OpenMetadata attempts to scan all schemas.
     *
     * Optional Databend database to ingest. It is also used as the initial database of the
     * connection. When omitted, the connection starts in the `default` database and all
     * accessible Databend databases are scanned as OpenMetadata schemas.
     *
     * Database Schema of the data source. This is optional parameter, if you would like to
     * restrict the metadata reading to a single schema.
     *
     * databaseSchema of the data source. This is optional parameter, if you would like to
     * restrict the metadata reading to a single databaseSchema. When left blank, OpenMetadata
     * Ingestion attempts to scan all the databaseSchema.
     *
     * Optional name to give to the schema in OpenMetadata. If left blank, we will use default
     * as the schema name
     *
     * IOMETE database to restrict metadata ingestion to (e.g. default, finance_db). This is an
     * optional parameter; if left blank, OpenMetadata attempts to scan all databases in the
     * catalog.
     */
    databaseSchema?: string;
    /**
     * Clickhouse SQL connection duration.
     */
    duration?: number;
    /**
     * Use HTTPS Protocol for connection with clickhouse
     */
    https?: boolean;
    /**
     * Path to key file for establishing secure connection
     */
    keyfile?: string;
    /**
     * Establish secure connection with clickhouse
     */
    secure?: boolean;
    /**
     * Protocol used to connect to ClickZetta.
     *
     * Protocol ( Connection Argument ) to connect to Presto.
     */
    protocol?: string;
    /**
     * Optional ClickZetta table or view used for usage and query-lineage extraction. Set this
     * to information_schema.job_history for workspace-local native history or
     * sys.information_schema.job_history for cross-workspace native history; the connector maps
     * their native columns and scopes them to the configured workspace and schema. Custom
     * tables or views must expose query_text, query_type, user_name, database_name,
     * schema_name, start_time, end_time, duration, aborted, and cost columns.
     *
     * Table name to fetch the query history.
     *
     * Table or view to read lineage and usage query history from, instead of Query Store or the
     * plan-cache DMVs. It must expose the columns database_name, query_text, start_time,
     * end_time, duration, schema_name, query_type, user_name and aborted.
     *
     * Table name to fetch the query history. When set, this overrides the default
     * 'mysql.general_log' (or 'mysql.slow_log' when 'useSlowLogs' is enabled). The custom table
     * must expose columns compatible with the selected log path.
     */
    queryHistoryTable?: string;
    /**
     * ClickZetta virtual cluster used for metadata extraction.
     */
    virtualCluster?: string;
    /**
     * Catalog of the data source(Example: hive_metastore). This is optional parameter, if you
     * would like to restrict the metadata reading to a single catalog. When left blank,
     * OpenMetadata Ingestion attempts to scan all the catalog.
     *
     * Presto catalog
     *
     * Catalog of the data source.
     *
     * Catalog of the data source (e.g. spark_catalog). This is an optional parameter; if left
     * blank, OpenMetadata uses default catalog.
     */
    catalog?: string;
    /**
     * The maximum amount of time (in seconds) to wait for a successful connection to the data
     * source. If the connection attempt takes longer than this timeout period, an error will be
     * returned.
     *
     * Connection timeout in seconds.
     *
     * Timeout in seconds for connecting to MCP servers
     */
    connectionTimeout?: number | number;
    /**
     * Databricks compute resources URL.
     */
    httpPath?: string;
    /**
     * Policy agent configuration for access control extraction.
     */
    policyAgentConfig?: PolicyAgentConfig;
    /**
     * CLI Driver version to connect to DB2. If not provided, the latest version will be used.
     */
    clidriverVersion?: string;
    /**
     * License to connect to DB2.
     */
    license?: string;
    /**
     * License file name to connect to DB2.
     */
    licenseFileName?: string;
    /**
     * SSL Mode to connect to Informix. Use 'disable' for no SSL, 'require' for encrypted SSL
     * without certificate verification, or 'verify-ca' to validate the server certificate
     * against the provided CA certificate.
     */
    sslMode?:                       SSLMode;
    supportsViewLineageExtraction?: boolean;
    /**
     * Path to the DuckDB database file, as seen from the machine running the ingestion.
     * OpenMetadata opens the file in read-only mode.
     */
    databaseFilePath?: string;
    /**
     * Authentication mode to connect to hive.
     *
     * Choose between Basic authentication (for self-hosted) or OAuth 2.0 client credentials
     * (for Airbyte Cloud)
     */
    auth?: Authentication | AuthEnum;
    /**
     * Authentication options to pass to Hive connector. These options are based on SQLAlchemy.
     *
     * Authentication options to pass to Impala connector. These options are based on SQLAlchemy.
     */
    authOptions?: string;
    /**
     * If authenticating with Kerberos specify the Kerberos service name
     */
    kerberosServiceName?: string;
    /**
     * Hive Metastore Connection Details
     */
    metastoreConnection?: HiveMetastoreConnectionDetails;
    /**
     * Enable SSL connection to Hive server. When enabled, SSL transport will be used for secure
     * communication.
     *
     * Establish secure connection with Impala
     */
    useSSL?: boolean;
    /**
     * Authentication mode to connect to Impala.
     */
    authMechanism?: AuthMechanismEnum;
    /**
     * Request SSL/TLS encryption for the MSSQL connection. Honoured directly by mssql+pyodbc.
     * mssql+pytds encrypts only when a CA certificate is supplied in SSL Configuration, and
     * logs a warning otherwise. mssql+pymssql takes no TLS settings at all - encryption is
     * decided by FreeTDS configuration.
     */
    encrypt?: boolean;
    /**
     * Discover SQL Server synonyms and record them as alternate names (aliases) on the table
     * they resolve to. Also enables alias resolution when building lineage.
     */
    includeSynonyms?: boolean;
    /**
     * Trust the server certificate without validation. Set to false in production to validate
     * server certificates against the certificate authority. On mssql+pytds the certificate
     * chain is always validated against the supplied CA certificate and only the host name
     * check is dropped.
     */
    trustServerCertificate?: boolean;
    /**
     * Use slow logs to extract lineage.
     */
    useSlowLogs?: boolean;
    /**
     * How to run the SQLite database. :memory: by default.
     */
    databaseMode?: string;
    /**
     * Ingest Oracle Global Temporary Tables (GTTs). GTTs have permanent definitions in the data
     * dictionary (DURATION is SYS$SESSION or SYS$TRANSACTION) but their data is session-scoped.
     * When enabled, GTTs are ingested with TableType=Local so they can be distinguished from
     * regular tables.
     */
    includeTemporaryTables?: boolean;
    /**
     * This directory will be used to set the LD_LIBRARY_PATH env variable. It is required if
     * you need to enable thick connection mode. By default, we bring instant client 19 and
     * point to /instantclient.
     */
    instantClientDirectory?: string;
    /**
     * Connect with oracle by either passing service name or database schema name.
     */
    oracleConnectionType?: OracleConnectionType;
    /**
     * Controls how Oracle identifier names (tables, columns, schemas) are stored in
     * OpenMetadata. When disabled (default), Oracle's UPPERCASE unquoted identifiers (e.g.
     * EMPLOYEES) are not guaranteed to be stored as-is — identifiers with the same letters but
     * different case (e.g. unquoted EMPLOYEES and quoted 'employees') will collide into the
     * same name. When enabled, names are stored exactly as Oracle persists them, which solves
     * same-name collisions between quoted and unquoted identifiers. WARNING: enabling this
     * after data has already been ingested with the default setting will change the stored
     * names of all existing tables, columns, schemas, and constraints — breaking attached tags,
     * descriptions, lineage, data quality tests, and any other metadata associated with those
     * entities. If you must switch, soft-delete all previously ingested entities before
     * re-ingesting.
     */
    preserveIdentifierCase?: boolean;
    /**
     * Use Oracle DBA_* tables instead of ALL_* tables for metadata ingestion. Requires DBA
     * privileges.
     */
    useDBATable?: boolean;
    /**
     * Custom OpenMetadata Classification name for Postgres policy tags.
     *
     * Custom OpenMetadata Classification name for TimescaleDB policy tags.
     */
    classificationName?: string;
    /**
     * Fully qualified name of the view or table to use for query logs. If not provided,
     * defaults to pg_stat_statements. Use this to configure a custom view (e.g.,
     * my_schema.custom_pg_stat_statements) when direct access to pg_stat_statements is
     * restricted.
     */
    queryStatementSource?: string;
    /**
     * Verify ( Connection Argument for SSL ) to connect to Presto.
     *
     * Verify ( Connection Argument for SSL ) to connect to Trino.
     */
    verify?: string;
    /**
     * Redshift cluster identifier. Leave empty for standard Redshift hostnames
     * (*.redshift.amazonaws.com) - it is derived automatically. Set this ONLY when using IAM
     * authentication through a PrivateLink/VPC endpoint (vpce-...) or a custom DNS name. Find
     * it in AWS Console -> Amazon Redshift -> Clusters ('Cluster identifier' column).
     */
    clusterIdentifier?: string;
    /**
     * Redshift Serverless workgroup name. Leave empty for standard Redshift Serverless
     * hostnames (*.redshift-serverless.amazonaws.com) - it is derived automatically. Set this
     * ONLY when using IAM authentication through a PrivateLink/VPC endpoint (vpce-...) or a
     * custom DNS name. Find it in AWS Console -> Amazon Redshift -> Redshift Serverless ->
     * Workgroups.
     */
    workgroupName?: string;
    /**
     * Salesforce Consumer Key (Client ID) for OAuth 2.0 authentication. This is obtained from
     * your Salesforce Connected App configuration. Required along with Consumer Secret for
     * OAuth authentication.
     *
     * Consumer key provided when you setup your Salesforce connected app
     */
    consumerKey?: string;
    /**
     * Salesforce Consumer Secret (Client Secret) for OAuth 2.0 authentication. This is obtained
     * from your Salesforce Connected App configuration. Required along with Consumer Key for
     * OAuth authentication.
     *
     * Consumer secret provided when you setup your Salesforce connected app
     */
    consumerSecret?: string;
    /**
     * Salesforce Organization ID is the unique identifier for your Salesforce identity
     *
     * Snowplow BDP Organization ID
     *
     * Anypoint Platform Organization ID. If not provided, the connector will use the user's
     * default organization.
     */
    organizationId?: string;
    /**
     * API version of the Salesforce instance
     */
    salesforceApiVersion?: string;
    /**
     * Domain of Salesforce instance
     *
     * Your org's My Domain, without `.salesforce.com`, e.g. `mycompany.my` for
     * `mycompany.my.salesforce.com`. The client-credentials flow works only on My Domain:
     * Salesforce rejects `login` and `test`.
     */
    salesforceDomain?: string;
    /**
     * Salesforce Security Token for username/password authentication.
     */
    securityToken?: string;
    /**
     * List of Salesforce Object Names to ingest. If specified, only these objects will be
     * fetched. Leave empty to fetch all objects (subject to tableFilterPattern).
     */
    sobjectNames?: string[];
    /**
     * SAP SuccessFactors OData API base URL. For example: https://api4.successfactors.com
     */
    baseUrl?: string;
    /**
     * SAP SuccessFactors Company ID (tenant identifier). Required for all API calls.
     */
    companyId?: string;
    /**
     * PEM-encoded RSA private key used to sign SAML assertions for OAuth2 SAML Bearer flow.
     * Required when authType is OAuth2Credentials.
     *
     * Connection to Snowflake instance via Private Key
     */
    privateKey?: string;
    /**
     * OAuth2 Token endpoint URL. Required when authType is OAuth2Credentials. For example:
     * https://api4.successfactors.com/oauth/token
     */
    tokenUrl?: string;
    /**
     * Number of days of ACCESS_HISTORY scanned per query when 'Use Access History for Lineage'
     * is enabled. The lineage time window is split into chunks of this many days to keep each
     * Snowflake query bounded and avoid client/server timeouts over long windows. Lower this
     * value if queries still time out on very busy accounts.
     */
    accessHistoryChunkSize?: number;
    /**
     * If the Snowflake URL is https://xyz1234.us-east-1.gcp.snowflakecomputing.com, then the
     * account is xyz1234.us-east-1.gcp
     *
     * Specifies an account string to override the default account string defined for the
     * database user. Accounts are used by the database for workload management and resource
     * usage monitoring.
     */
    account?: string;
    /**
     * Full name of the schema where the account usage data is stored.
     */
    accountUsageSchema?: string;
    /**
     * Keep the session alive for long-running scans.
     */
    clientSessionKeepAlive?: boolean;
    /**
     * Cost of credit for the Snowflake account.
     */
    creditCost?: number;
    /**
     * Ingest Snowflake semantic views as data assets.
     */
    includeSemanticViews?: boolean;
    /**
     * Ingest external and internal stages.
     */
    includeStages?: boolean;
    /**
     * Ingest Snowflake streams as data assets.
     */
    includeStreams?: boolean;
    /**
     * Read QUERY_HISTORY, ACCESS_HISTORY and DESCRIBE TRANSACTION during metadata ingestion to
     * collect verified source modification timestamps. Requires Snowflake Enterprise Edition or
     * higher and permission to read history and describe transactions. These reads can add
     * warehouse time and credit cost. Disabled by default; source creation timestamps are still
     * ingested. Independent of the useAccessHistory lineage setting.
     */
    includeTableUpdateHistory?: boolean;
    /**
     * Ingest transient tables alongside permanent ones.
     */
    includeTransientTables?: boolean;
    /**
     * Session query tag used to monitor usage on snowflake. To use a query tag snowflake user
     * should have enough privileges to alter the session.
     */
    queryTag?: string;
    /**
     * Snowflake Role.
     */
    role?: string;
    /**
     * Snowflake Passphrase Key used with Private Key
     */
    snowflakePrivatekeyPassphrase?: string;
    /**
     * Snowflake source host for the Snowflake account.
     */
    snowflakeSourceHost?: string;
    /**
     * Number of tables whose DML history is read from QUERY_HISTORY with a single query when
     * the profiler computes system metrics. Higher values issue fewer scans but hold more
     * history in memory at once.
     */
    systemMetricsBatchSize?: number;
    /**
     * Use Snowflake's ACCOUNT_USAGE.ACCESS_HISTORY view as the source of query lineage.
     * ACCESS_HISTORY provides Snowflake-computed table- and column-level lineage, including for
     * queries OpenMetadata cannot parse. Enabled by default; if the configured role cannot read
     * ACCESS_HISTORY, ingestion automatically falls back to the legacy query-log parser.
     */
    useAccessHistory?: boolean;
    /**
     * Snowflake warehouse.
     */
    warehouse?: string;
    /**
     * Proxies for the connection to Trino data source
     */
    proxies?: { [key: string]: string };
    /**
     * Pinot Controller Host and Port of the data source.
     */
    pinotControllerHost?: string;
    /**
     * Bucket Name of the data source.
     */
    bucketName?: string;
    /**
     * Available sources to fetch files.
     *
     * Available sources to fetch metadata.
     */
    configSource?: DataLakeConfigurationSource;
    /**
     * Escape character for CSV and TSV files. Defaults to backslash. Set to an empty string for
     * files that use doubled quotes and literal backslashes.
     */
    csvEscapeChar?: string;
    /**
     * Prefix of the data source.
     */
    prefix?: string;
    /**
     * Skip files in cold storage tiers (e.g., S3 Glacier, Azure Archive/Cool/Cold, GCS
     * Coldline/Archive). When enabled, only files in hot/standard storage tiers will be
     * processed.
     */
    skipColdStorage?: boolean;
    /**
     * Approved service names or absolute paths on the SAP host. Omit to discover services
     * through the SAP Gateway catalog.
     */
    services?: string[];
    /**
     * Couchbase connection Bucket options.
     */
    bucket?: string;
    /**
     * Hostname of the Couchbase service.
     */
    hostport?: string;
    /**
     * Ingest the measures of a Unity Catalog metric view as Metric entities, and the lineage
     * from the relations it reads.
     */
    includeMetricViews?: boolean;
    /**
     * Enable dataflow for ingestion
     */
    dataflows?: boolean;
    /**
     * Custom filter for dataflows
     */
    dataflowsCustomFilter?: { [key: string]: any } | string;
    /**
     * Enable datatables for ingestion
     */
    datatables?: boolean;
    /**
     * Custom filter for datatables
     */
    dataTablesCustomFilter?: { [key: string]: any } | string;
    /**
     * Enable report for ingestion
     */
    reports?: boolean;
    /**
     * Custom filter for reports
     */
    reportsCustomFilter?: { [key: string]: any } | string;
    /**
     * Hostname of SAS Viya deployment.
     */
    serverHost?: string;
    /**
     * Specifies additional data needed by a logon mechanism, such as a secure token,
     * Distinguished Name, or a domain/realm name. LOGDATA values are specific to each logon
     * mechanism. The entire value is protected as a secret, including non-secret names. Secret
     * references must resolve to the entire LOGDATA value.
     */
    logdata?: string;
    /**
     * Specifies the logon authentication method. Possible values are TD2 (the default), JWT,
     * LDAP, KRB5 for Kerberos, or TDNEGO
     */
    logmech?: Logmech;
    /**
     * Specifies the transaction mode for the connection
     */
    tmode?: TransactionMode;
    /**
     * Client SSL/TLS settings.
     */
    tls?: SSLTLSSettings;
    /**
     * HTTP Link for SSAS ACCESS
     */
    httpConnection?: string;
    /**
     * Base URL of the Epic FHIR server
     */
    fhirServerUrl?: string;
    /**
     * FHIR specification version (R4, STU3, DSTU2)
     */
    fhirVersion?: FHIRVersion;
    /**
     * If true, ServiceNow application scopes will be imported as database schemas. Otherwise, a
     * single default schema will be used.
     */
    includeScopes?: boolean;
    /**
     * If true, both admin and system tables (sys_* tables) will be fetched. If false, only
     * admin tables will be fetched.
     */
    includeSystemTables?: boolean;
    /**
     * BurstIQ customer name for API requests.
     */
    biqCustomerName?: string;
    /**
     * BurstIQ Secure Data Zone (SDZ) name for API requests.
     */
    biqSdzName?: string;
    /**
     * BurstIQ system wallet ID sent as the biq_system_wallet_id header. Required for profiler
     * data access.
     */
    biqSystemWalletId?: string;
    /**
     * BurstIQ Keycloak realm name (e.g., 'ems' from https://auth.burstiq.com/realms/ems).
     */
    realmName?: string;
    /**
     * Informix server name as defined in the sqlhosts file or INFORMIXSERVER environment
     * variable.
     */
    serverName?: string;
    /**
     * IOMETE lakehouse cluster name to connect to.
     */
    cluster?: string;
    /**
     * IOMETE data plane name.
     */
    dataPlane?: string;
    /**
     * Schema name in HANA where BW/4HANA ABAP metadata tables reside (e.g. SAPHANADB). Check
     * your system with: SELECT SCHEMA_NAME FROM SYS.TABLES WHERE TABLE_NAME = 'RSOADSO'.
     */
    abapSchema?: string;
    /**
     * Also ingest relationship types as tables in the `relationships` schema, with their
     * properties as columns.
     */
    includeRelationships?: boolean;
    /**
     * Regex to only include/exclude node and relationship properties (columns) that match the
     * pattern, e.g. properties written back by graph algorithms.
     */
    propertyFilterPattern?: FilterPattern;
    /**
     * basic.auth.user.info schema registry config property, Client HTTP credentials in the form
     * of username:password.
     */
    basicAuthUserInfo?: string;
    /**
     * Kafka bootstrap servers. add them in comma separated values ex: host1:9092,host2:9092
     *
     * Redpanda bootstrap servers. add them in comma separated values ex: host1:9092,host2:9092
     */
    bootstrapServers?: string;
    /**
     * Confluent Kafka Consumer Config. From
     * https://github.com/edenhill/librdkafka/blob/master/CONFIGURATION.md
     *
     * Confluent Redpanda Consumer Config
     */
    consumerConfig?: ConsumerConfig;
    /**
     * Consumer Config SSL Config. Configuration for enabling SSL for the Consumer Config
     * connection.
     */
    consumerConfigSSL?: DbtSSLConfigClass;
    /**
     * sasl.mechanism Consumer Config property
     */
    saslMechanism?: SaslMechanismType;
    /**
     * sasl.password consumer config property
     */
    saslPassword?: string;
    /**
     * sasl.username consumer config property
     */
    saslUsername?: string;
    /**
     * Confluent Kafka Schema Registry Config. From
     * https://docs.confluent.io/5.5.1/clients/confluent-kafka-python/index.html#confluent_kafka.schema_registry.SchemaRegistryClient
     *
     * Confluent Redpanda Schema Registry Config.
     */
    schemaRegistryConfig?: SchemaRegistryConfig;
    /**
     * Schema Registry SSL Config. Configuration for enabling SSL for the Schema Registry
     * connection.
     */
    schemaRegistrySSL?: DbtSSLConfigClass;
    /**
     * Schema Registry Topic Suffix Name. The suffix to be appended to the topic name to get
     * topic schema from registry.
     */
    schemaRegistryTopicSuffixName?: string;
    /**
     * Confluent Kafka Schema Registry URL.
     *
     * Confluent Redpanda Schema Registry URL.
     */
    schemaRegistryURL?: string;
    /**
     * security.protocol consumer config property
     */
    securityProtocol?: KafkaSecurityProtocol;
    /**
     * Regex to only fetch topics that matches the pattern.
     *
     * Regex to only fetch subjects/streams that match the pattern.
     */
    topicFilterPattern?: FilterPattern;
    /**
     * Additional NATS client configuration options. See https://nats-io.github.io/nats.py/
     */
    additionalConfig?: { [key: string]: any };
    /**
     * NATS server URLs as comma-separated values. Ex: nats://host1:4222,nats://host2:4222
     */
    natsServers?: string;
    /**
     * Name of the JetStream KV bucket where schemas are stored. Keys must match stream names.
     * Values should be Avro JSON, Protobuf (.proto) or JSON Schema text.
     */
    schemaKvBucket?: string;
    /**
     * TLS/SSL configuration for secure NATS connections.
     */
    tlsConfig?: DbtSSLConfigClass;
    /**
     * GCP credentials configuration for authenticating with Pub/Sub.
     */
    gcpConfig?: GcpConfigClass;
    /**
     * Include dead letter topics in metadata extraction.
     */
    includeDeadLetterTopics?: boolean;
    /**
     * Include subscription metadata for each topic.
     */
    includeSubscriptions?: boolean;
    /**
     * GCP Project ID where Pub/Sub topics are located. If not specified, will be read from
     * credentials.
     */
    projectId?: string;
    /**
     * Enable fetching schemas from Pub/Sub Schema Registry.
     */
    schemaRegistryEnabled?: boolean;
    /**
     * Connect to a Pub/Sub emulator rather than the production service.
     */
    useEmulator?: boolean;
    /**
     * Enable encryption for the Amundsen Neo4j Connection.
     */
    encrypted?: boolean;
    /**
     * Maximum connection lifetime for the Amundsen Neo4j Connection.
     */
    maxConnectionLifeTime?: number;
    /**
     * Enable SSL validation for the Amundsen Neo4j Connection.
     */
    validateSSL?: boolean;
    /**
     * Maximum number of events sent in a batch (Default 100).
     */
    batchSize?: number;
    /**
     * List of entities that you need to reindex
     */
    entities?:      string[];
    recreateIndex?: boolean;
    runMode?:       RunMode;
    /**
     * Recreate Indexes with updated Language
     */
    searchIndexMappingLanguage?: SearchIndexMappingLanguage;
    /**
     * OpenMetadata Server Authentication Provider.
     */
    authProvider?: AuthProvider;
    /**
     * Cluster name to differentiate OpenMetadata Server instance
     */
    clusterName?: string;
    /**
     * Configuration for Sink Component in the OpenMetadata Ingestion Framework.
     */
    elasticsSearch?: AirflowConnectionElasticsSearch;
    /**
     * Validate Openmetadata Server & Client Version.
     */
    enableVersionValidation?: boolean;
    extraHeaders?:            { [key: string]: string };
    /**
     * Force the overwriting of any entity during the ingestion.
     */
    forceEntityOverwriting?: boolean;
    /**
     * Include Dashboards for Indexing
     */
    includeDashboards?: boolean;
    /**
     * Include Database Services for Indexing
     */
    includeDatabaseServices?: boolean;
    /**
     * Include Glossary Terms for Indexing
     */
    includeGlossaryTerms?: boolean;
    /**
     * Include Messaging Services for Indexing
     */
    includeMessagingServices?: boolean;
    /**
     * Include MlModels for Indexing
     */
    includeMlModels?: boolean;
    /**
     * Include Pipelines for Indexing
     */
    includePipelines?: boolean;
    /**
     * Include Pipeline Services for Indexing
     */
    includePipelineServices?: boolean;
    /**
     * Include Tags for Policy
     */
    includePolicy?: boolean;
    /**
     * Include Tables for Indexing
     */
    includeTables?: boolean;
    /**
     * Include Teams for Indexing
     */
    includeTeams?: boolean;
    /**
     * Include Topics for Indexing
     */
    includeTopics?: boolean;
    /**
     * Include Users for Indexing
     */
    includeUsers?: boolean;
    /**
     * Limit the number of records for Indexing.
     */
    limitRecords?: number;
    /**
     * Secrets Manager Loader for the Pipeline Service Client.
     */
    secretsManagerLoader?: SecretsManagerClientLoader;
    /**
     * Secrets Manager Provider for OpenMetadata Server.
     */
    secretsManagerProvider?: SecretsManagerProvider;
    /**
     * OpenMetadata Client security configuration.
     */
    securityConfig?: OpenMetadataJWTClientConfig;
    /**
     * If set to true, when creating a service during the ingestion we will store its Service
     * Connection. Otherwise, the ingestion will create a bare service without connection
     * details.
     */
    storeServiceConnection?: boolean;
    /**
     * Flag to enable Data Insight Extraction
     */
    supportsDataInsightExtraction?: boolean;
    /**
     * Flag to enable ElasticSearch Reindexing Extraction
     */
    supportsElasticSearchReindexingExtraction?: boolean;
    /**
     * service type of the data source.
     */
    databaseServiceName?: string[];
    /**
     * Name of the Entity Type available in Atlas.
     */
    entity_type?: string;
    /**
     * service type of the messaging source
     *
     * Name of the Kafka Messaging Service associated with this Firehose Pipeline Service. e.g.
     * local_kafka
     *
     * Name of the Kafka Messaging Service associated with this KafkaConnect Pipeline Service.
     * e.g. local_kafka
     */
    messagingServiceName?: string[] | string;
    /**
     * Custom OpenMetadata Classification name for alation tags.
     */
    alationTagClassificationName?: string;
    /**
     * Specifies if hidden datasources should be included while ingesting.
     */
    includeHiddenDatasources?: boolean;
    /**
     * Specifies if undeployed datasources should be included while ingesting.
     */
    includeUndeployedDatasources?: boolean;
    /**
     * Specifies if Dashboards are to be ingested while running the ingestion job.
     */
    ingestDashboards?: boolean;
    /**
     * Specifies if Datasources are to be ingested while running the ingestion job.
     */
    ingestDatasources?: boolean;
    /**
     * Specifies if Domains are to be ingested while running the ingestion job.
     */
    ingestDomains?: boolean;
    /**
     * Specifies if Knowledge Articles are to be ingested while running the ingestion job.
     */
    ingestKnowledgeArticles?: boolean;
    /**
     * Specifies if Users and Groups are to be ingested while running the ingestion job.
     */
    ingestUsersAndGroups?: boolean;
    datasourceLinks?:      { [key: string]: string };
    /**
     * Regex to only include/exclude domains that match the pattern.
     */
    domainFilterPattern?: FilterPattern;
    /**
     * Enable enrichment of existing OpenMetadata assets with Collibra metadata (descriptions,
     * tags, owners). When enabled, the connector will match Collibra assets to OpenMetadata
     * entities and apply metadata without creating new assets.
     */
    enableEnrichment?: boolean;
    /**
     * Regex to only include/exclude glossaries that match the pattern.
     */
    glossaryFilterPattern?: FilterPattern;
    accountName?:           string;
    /**
     * Optional. Regular-expression rules for Purview asset types the connector does not match
     * on its own, or to override how it matches one. A rule for a Purview type replaces the
     * built-in matching for that type.
     */
    assetMappings?: AssetMapping[];
    /**
     * Azure Active Directory authority URI. Defaults to https://login.microsoftonline.com/
     */
    authorityUri?: string;
    /**
     * Optional Data Map endpoint override. Defaults to https://<accountName>.purview.azure.com.
     */
    dataMapEndpoint?: string;
    /**
     * Inventory and validate mappings without writing to OpenMetadata.
     */
    dryRun?:               boolean;
    enableClassicCatalog?: boolean;
    enableUnifiedCatalog?: boolean;
    /**
     * Maximum existing users plus teams indexed for deterministic SCIM identity resolution.
     */
    identityLimit?: number;
    /**
     * Migrate Purview custom attributes as custom properties on assets, glossaries, glossary
     * terms, domains and data products.
     */
    includeCustomProperties?: boolean;
    /**
     * Migrate Purview descriptions onto existing assets and their columns. Glossary terms,
     * domains and data products always keep their description, which OpenMetadata requires.
     */
    includeDescriptions?: boolean;
    /**
     * Migrate Purview glossaries and terms. When disabled, term assignments on assets are
     * skipped as well.
     */
    includeGlossaries?: boolean;
    /**
     * Use classic description when userDescription is absent. Disabled by default because scans
     * can populate description.
     */
    includeLegacyDescriptions?: boolean;
    /**
     * Migrate lineage curated in Purview, including column lineage, between existing assets.
     */
    includeLineage?: boolean;
    /**
     * Migrate Purview owner and expert contacts, matched to existing OpenMetadata users and
     * teams.
     */
    includeOwners?: boolean;
    maxRetries?:    number;
    /**
     * Replace existing curated descriptions when true. Existing owners and labels are retained
     * and merged.
     */
    overwriteMetadata?:     boolean;
    requestTimeoutSeconds?: number;
    /**
     * Optional. The OpenMetadata services holding the assets Purview describes, for example the
     * Azure SQL and Snowflake services. Each Purview asset is matched to the listed service its
     * source belongs to, read from the service's connection (host, account or workspace). Leave
     * empty to consider every service; assets whose source fits none, or several, are reported
     * and skipped.
     */
    targetServices?:         TargetService[];
    unifiedCatalogEndpoint?: string;
    /**
     * Pipeline Service Number Of Status
     *
     * Number of past flow run statuses to ingest per flow.
     *
     * Number of recent runs to fetch per flow or extract refresh.
     */
    numberOfStatus?: number;
    /**
     * Regex exclude pipelines.
     *
     * Regex to filter MuleSoft applications by name.
     *
     * Regex to only include/exclude pipelines that matches the pattern.
     *
     * Regex to only include/exclude Process Chains that match the pattern.
     *
     * Regex exclude or include pipelines that match the pattern.
     */
    pipelineFilterPattern?: FilterPattern;
    /**
     * Underlying database connection
     *
     * Optional. Underlying SSISDB connection. When omitted, the connector runs in file-only
     * mode and run history is not extracted.
     */
    databaseConnection?: Connection;
    /**
     * Underlying storage connection
     */
    packageConnection?: SSISProjectsLocationLocalPathS3BucketOrAzureBlobContainerS3Connection | string;
    /**
     * Fivetran API Secret.
     */
    apiSecret?: string;
    /**
     * Fivetran API Limit For Pagination.
     */
    limit?: number;
    /**
     * Destination schema holding the Fivetran Platform Connector log table, used to extract
     * per-phase run status. Leave empty to read the schema name from the Fivetran API.
     */
    logSchema?: string;
    /**
     * URL to the Dagster instance
     *
     * DBT cloud Access URL.
     *
     * SFTP server hostname or IP address
     */
    host?: string;
    /**
     * Number of leading segments to remove from asset key paths before resolving to tables. For
     * example, if your asset keys follow the pattern 'project/environment/schema/table' but you
     * only need 'schema/table', set this to 2.
     */
    stripAssetKeyPrefixLength?: number;
    /**
     * Connection Time Limit Between OM and Dagster Graphql API in second
     */
    timeout?: number;
    /**
     * We support username/password or client certificate authentication
     */
    nifiConfig?: NifiCredentialsConfiguration;
    /**
     * Number of days to look back when fetching lineage data from Databricks system tables
     * (system.access.table_lineage and system.access.column_lineage). Default is 90 days.
     */
    lineageLookBackDays?: number;
    /**
     * Spline UI Host & Port.
     */
    uiHostPort?: string;
    /**
     * Event broker configuration. Choose between Kafka, Kinesis and NATS.
     */
    brokerConfig?: BrokerConfiguration;
    /**
     * Map OpenLineage dataset namespaces (or prefixes) to OpenMetadata database service names.
     * Used when multiple services of the same type exist. Example: 'mysql://cluster-a:3306' ->
     * 'mysql-cluster-a'.
     */
    namespaceToServiceMapping?: { [key: string]: string };
    /**
     * We support username/password or No Authentication
     */
    KafkaConnectConfig?: UsernamePasswordAuthentication;
    /**
     * ID of your DBT cloud account
     */
    accountId?: string;
    /**
     * DBT cloud Metadata API URL.
     */
    discoveryAPI?: string;
    /**
     * List of IDs of your DBT cloud environments separated by comma `,`
     */
    environmentIds?: string[];
    /**
     * List of IDs of your DBT cloud jobs seperated by comma `,`
     */
    jobIds?: string[];
    /**
     * Number of runs to fetch from DBT cloud
     */
    numberOfRuns?: number;
    /**
     * List of IDs of your DBT cloud projects seperated by comma `,`
     */
    projectIds?: string[];
    /**
     * Number of days to look back when fetching lineage events from Matillion DPC OpenLineage
     * API.
     */
    lineageLookbackDays?: number;
    /**
     * The name of your azure data factory.
     */
    factory_name?: string;
    /**
     * The name of your resource group the data factory is associated with.
     */
    resource_group_name?: string;
    /**
     * Number of days in the past to filter pipeline runs.
     */
    run_filter_days?: number;
    /**
     * The azure subscription identifier.
     */
    subscription_id?: string;
    /**
     * Cloud provider where Snowplow is deployed
     */
    cloudProvider?: CloudProvider;
    /**
     * Path to pipeline configuration files for Community deployment
     */
    configPath?: string;
    /**
     * Snowplow Console URL for BDP deployment
     */
    consoleUrl?: string;
    /**
     * Snowplow deployment type (BDP for managed or Community for self-hosted)
     */
    deployment?: SnowplowDeployment;
    /**
     * Anypoint Platform Environment ID. If not provided, the connector will discover all
     * accessible environments.
     */
    environmentId?: string;
    /**
     * Microsoft Fabric REST API base URL. Change it only for a workspace with workspace-level
     * private link.
     */
    apiEndpoint?: string;
    /**
     * The Microsoft Fabric workspace ID where the pipelines are located.
     */
    workspaceId?: string;
    /**
     * Name of the Data 360 database service to use for lineage resolution
     */
    data360DbServiceName?: string;
    /**
     * Optional configuration to toggle the ingestion of Data Lake Object to Data Model Object
     * lineage for every dataspace. This walks all Data Model Objects in the configured Data 360
     * database service, so it is off by default.
     */
    includeBulkLineage?: boolean;
    /**
     * JSON object mapping a Data 360 connector or data source name to the OpenMetadata service
     * that holds it, used to resolve the upstream entity of a Data Stream. Example:
     * {"S3_Connector": "my-s3-service"}
     */
    serviceMapping?: string;
    /**
     * Ingest the extract refresh tasks of published data sources and workbooks as pipelines,
     * with their refresh jobs as pipeline status. Reading refresh job history requires a site
     * administrator.
     */
    includeExtractRefreshes?: boolean;
    /**
     * JSON object mapping a Lobster database alias to the OpenMetadata database service, or
     * service.database, that holds its tables. A profile's input SQL is then looked up there;
     * an alias that is not listed, or not found, is searched in every
     * lineageInformation.dbServiceNames service. Alias names match in any case. Example:
     * {"erp_alias": "erp_mssql.ERP"}
     */
    databaseAliasMap?: string;
    /**
     * Regex to only fetch MlModels with names matching the pattern.
     */
    mlModelFilterPattern?: FilterPattern;
    /**
     * Mlflow Model registry backend. E.g.,
     * mysql+pymysql://mlflow:password@localhost:3307/experiments. The entire URI is protected
     * as a secret, including URIs without credentials. Secret references must resolve to the
     * entire URI.
     */
    registryUri?: string;
    /**
     * Mlflow Experiment tracking URI. E.g., http://localhost:5000
     */
    trackingUri?: string;
    /**
     * location/region of google cloud project
     */
    location?: string;
    /**
     * Bucket Names of the data source.
     */
    bucketNames?: string[];
    /**
     * Console EndPoint URL for S3-compatible services
     */
    consoleEndpointURL?: string;
    /**
     * Regex to only fetch containers that matches the pattern.
     */
    containerFilterPattern?: FilterPattern;
    /**
     * Container Name of the data source.
     */
    containerName?: string;
    /**
     * Connection Timeout in Seconds
     *
     * Connection timeout in seconds when talking to the Solr instance.
     */
    connectionTimeoutSecs?: number;
    /**
     * Regex to only fetch search indexes that matches the pattern.
     */
    searchIndexFilterPattern?: FilterPattern;
    /**
     * Email to impersonate using domain-wide delegation
     */
    delegatedEmail?: string;
    /**
     * Regex to only include/exclude directories that matches the pattern.
     *
     * Regex to only include/exclude directories that match the pattern.
     */
    directoryFilterPattern?: FilterPattern;
    /**
     * Specific shared drive ID to connect to
     *
     * SharePoint drive (document library) ID. If not provided, every document library of the
     * site is ingested.
     */
    driveId?: string;
    /**
     * Regex to only include/exclude files that matches the pattern.
     *
     * Regex to only include/exclude files that match the pattern.
     */
    fileFilterPattern?: FilterPattern;
    /**
     * Extract metadata only for Google Sheets files
     */
    includeGoogleSheets?: boolean;
    /**
     * Include shared/team drives in metadata extraction
     */
    includeTeamDrives?: boolean;
    /**
     * Regex to only include/exclude spreadsheets that matches the pattern.
     */
    spreadsheetFilterPattern?: FilterPattern;
    /**
     * Regex to only include/exclude worksheets that matches the pattern.
     */
    worksheetFilterPattern?: FilterPattern;
    /**
     * SharePoint site URL
     */
    siteUrl?: string;
    /**
     * When enabled, extract sample data from structured files (CSV, TSV). This is disabled by
     * default to avoid performance overhead.
     */
    extractSampleData?: boolean;
    /**
     * SFTP server port number
     */
    port?: number;
    /**
     * List of root directories to scan for files and subdirectories. If not specified, defaults
     * to the user's home directory.
     */
    rootDirectories?: string[];
    /**
     * When enabled, only catalog structured data files (CSV, TSV) that can have schema
     * extracted. Non-structured files like images, PDFs, videos, etc. will be skipped.
     */
    structuredDataFilesOnly?: boolean;
    /**
     * Paths to MCP configuration files to scan for server definitions. Supports Claude Desktop
     * config, VS Code settings, etc.
     */
    configFilePaths?: string[];
    /**
     * How to discover MCP servers
     */
    discoveryMethod?: DiscoveryMethod;
    /**
     * Whether to fetch and catalog prompts from MCP servers
     */
    fetchPrompts?: boolean;
    /**
     * Whether to fetch and catalog resources from MCP servers
     */
    fetchResources?: boolean;
    /**
     * Whether to fetch and catalog tools from MCP servers
     */
    fetchTools?: boolean;
    /**
     * Timeout in seconds for MCP server initialization handshake
     */
    initializationTimeout?: number;
    /**
     * URL of MCP registry to query for server discovery (when discoveryMethod is Registry)
     */
    registryUrl?: string;
    /**
     * Regex to only fetch servers with names matching the pattern
     */
    serverFilterPattern?: FilterPattern;
    /**
     * List of MCP servers to connect to directly (when discoveryMethod is DirectConnection)
     */
    servers?: MCPServerConfig[];
    [property: string]: any;
}

/**
 * We support username/password or No Authentication
 *
 * username/password auth
 */
export interface UsernamePasswordAuthentication {
    /**
     * KafkaConnect password to authenticate to the API.
     */
    password?: string;
    /**
     * KafkaConnect user to authenticate to the API.
     */
    username?: string;
}

/**
 * Maps a Purview qualified name to an existing OpenMetadata asset. Captures from
 * qualifiedNamePattern and the service name are available to targetFqnTemplate.
 */
export interface AssetMapping {
    /**
     * Optional named regex group containing an existing column name. When set, only curated
     * column descriptions and labels are patched.
     */
    columnNameGroup?: string;
    /**
     * Purview Data Map entityType or Unified Catalog source.assetType.
     */
    purviewType: string;
    /**
     * Python regular expression matched against the complete Purview qualifiedName. Use Python
     * named groups such as (?P<database>...) for targetFqnTemplate values; the source validates
     * the pattern.
     */
    qualifiedNamePattern: string;
    /**
     * Existing OpenMetadata service name used by the target asset.
     */
    serviceName:  string;
    targetEntity: TargetEntity;
    /**
     * Existing asset FQN template, for example {service}.{database}.{schema}.{table}. Only used
     * for lookup, never for asset creation.
     */
    targetFqnTemplate: string;
}

export enum TargetEntity {
    APIEndpoint = "APIEndpoint",
    Chart = "Chart",
    Container = "Container",
    Dashboard = "Dashboard",
    DashboardDataModel = "DashboardDataModel",
    Database = "Database",
    DatabaseSchema = "DatabaseSchema",
    MlModel = "MlModel",
    Pipeline = "Pipeline",
    SearchIndex = "SearchIndex",
    StoredProcedure = "StoredProcedure",
    Table = "Table",
    Topic = "Topic",
}

/**
 * Choose between Basic authentication (for self-hosted) or OAuth 2.0 client credentials
 * (for Airbyte Cloud)
 *
 * Username and password authentication
 *
 * OAuth 2.0 client credentials authentication for Airbyte Cloud
 */
export interface Authentication {
    /**
     * Password to connect to Airbyte.
     */
    password?: string;
    /**
     * Username to connect to Airbyte.
     */
    username?: string;
    /**
     * Client ID for the application registered in Airbyte.
     */
    clientId?: string;
    /**
     * Client Secret for the application registered in Airbyte.
     */
    clientSecret?: string;
}

/**
 * Authentication mode to connect to hive.
 */
export enum AuthEnum {
    Basic = "BASIC",
    Custom = "CUSTOM",
    Gssapi = "GSSAPI",
    Jwt = "JWT",
    Kerberos = "KERBEROS",
    LDAP = "LDAP",
    None = "NONE",
    Nosasl = "NOSASL",
    Plain = "PLAIN",
}

/**
 * Authentication mode to connect to Impala.
 */
export enum AuthMechanismEnum {
    Gssapi = "GSSAPI",
    Jwt = "JWT",
    LDAP = "LDAP",
    Nosasl = "NOSASL",
    Plain = "PLAIN",
}

/**
 * Types of methods used to authenticate to the tableau instance
 *
 * Basic Auth Credentials
 *
 * Access Token Auth Credentials
 *
 * Tableau connected app (direct trust) credentials. OpenMetadata signs a short-lived JWT
 * with the secret and signs in as the given Tableau user.
 *
 * Choose Basic Auth (username/password) for on-premise or OAuth 2.0 Client Credentials for
 * SAP S/4HANA Cloud.
 *
 * Username and password credentials for SAP S/4HANA.
 *
 * OAuth 2.0 client credentials for SAP S/4HANA Cloud.
 *
 * Common Database Connection Config
 *
 * Password authentication for Cloudberry.
 *
 * Choose the ClickZetta authentication configuration.
 *
 * Choose Auth Config Type.
 *
 * Choose between different authentication types for Databricks.
 *
 * Personal Access Token authentication for Databricks.
 *
 * OAuth2 Machine-to-Machine authentication using Service Principal credentials for
 * Databricks.
 *
 * Azure Active Directory authentication for Azure Databricks workspaces using Service
 * Principal.
 *
 * IAM Auth Database Connection Config
 *
 * Azure Database Connection Config
 *
 * GCP CloudSQL Database Connection Config. Uses the Google Cloud SQL Python Connector.
 *
 * Choose Auth Configuration Type.
 *
 * Configuration for connecting to DataStax Astra DB in the cloud.
 *
 * Choose between Dremio Cloud (SaaS) or Dremio Software (self-hosted) authentication.
 *
 * Authentication configuration for Dremio Cloud using Personal Access Token (PAT). Dremio
 * Cloud is a fully managed SaaS platform.
 *
 * Authentication configuration for self-hosted Dremio Software using username and password.
 * Dremio Software is deployed on-premises or in your own cloud infrastructure.
 *
 * Credential the service principal uses to obtain Microsoft Entra ID access tokens for the
 * Fabric SQL endpoint.
 *
 * Authenticate the service principal with a client secret of its Microsoft Entra ID
 * application.
 *
 * Authenticate the service principal with an X.509 certificate registered on its Microsoft
 * Entra ID application.
 *
 * NATS authentication method. Leave empty for anonymous authentication.
 *
 * Username and password authentication for NATS.
 *
 * Token-based authentication for NATS.
 *
 * NKey seed authentication for NATS.
 *
 * ThoughtSpot authentication configuration
 *
 * Types of methods used to authenticate to the alation instance
 *
 * API Access Token Auth Credentials
 *
 * Choose between Prefect Cloud or a self-hosted Prefect Server.
 *
 * Authentication configuration for Prefect Cloud.
 *
 * Authentication configuration for a self-hosted Prefect Server. Leave Basic Auth String
 * empty if the server has no auth enabled.
 *
 * Basic Auth Configuration for ElasticSearch
 *
 * API Key Authentication for ElasticSearch
 *
 * AWS credentials configs.
 *
 * AWS credentials required to access the S3 file.
 *
 * AWS credentials for generating MWAA CLI token.
 *
 * AWS credentials configuration.
 *
 * Authentication type to connect to Apache Ranger.
 *
 * Configuration for connecting to Ranger Basic Auth.
 *
 * Authentication method: username/password or SSH private key
 *
 * Username and password authentication for SFTP
 *
 * SSH private key authentication for SFTP
 */
export interface AuthenticationType {
    /**
     * Password to access the service.
     *
     * Password to authenticate with SAP S/4HANA.
     *
     * Password to connect to source.
     *
     * Database user password. Leave empty if using IAM database authentication.
     *
     * Password for the Dremio Software user account.
     *
     * Password for NATS authentication.
     *
     * Elastic Search Password for Login
     *
     * Ranger password to authenticate to the API.
     *
     * SFTP password
     */
    password?: string;
    /**
     * Username to access the service.
     *
     * Tableau user to sign in as; ingestion runs with this user's permissions. On Tableau Cloud
     * this is the user's email address.
     *
     * Username to authenticate with SAP S/4HANA.
     *
     * Username for authenticating with Dremio Software. This user should have appropriate
     * permissions to access metadata.
     *
     * Username for NATS authentication.
     *
     * Elastic Search Username for Login
     *
     * Ranger user to authenticate to the API.
     *
     * SFTP username
     */
    username?: string;
    /**
     * Personal Access Token Name.
     */
    personalAccessTokenName?: string;
    /**
     * Personal Access Token Secret.
     */
    personalAccessTokenSecret?: string;
    /**
     * Client ID of the Tableau connected app.
     *
     * OAuth 2.0 client ID registered in SAP.
     *
     * Service Principal Application ID created in your Databricks Account Console for OAuth
     * Machine-to-Machine authentication.
     */
    clientId?: string;
    /**
     * ID of the connected app secret.
     */
    secretId?: string;
    /**
     * Value of the connected app secret.
     */
    secretValue?: string;
    /**
     * Authentication type identifier.
     */
    authType?: AuthType;
    /**
     * OAuth 2.0 client secret.
     *
     * OAuth Secret generated for the Service Principal in Databricks Account Console. Used for
     * secure OAuth2 authentication.
     *
     * Client secret value (not the secret ID) from the application's Certificates & secrets
     * page in Microsoft Entra ID.
     */
    clientSecret?: string;
    /**
     * OAuth 2.0 token endpoint URL (e.g. /sap/bc/security/oauth2/token).
     */
    tokenEndpoint?: string;
    /**
     * Generated Personal Access Token for Databricks workspace authentication. This token is
     * created from User Settings -> Developer -> Access Tokens in your Databricks workspace.
     *
     * Token for NATS authentication.
     */
    token?: string;
    /**
     * Azure Service Principal Application (client) ID registered in your Azure Active Directory.
     */
    azureClientId?: string;
    /**
     * Azure Service Principal client secret created in Azure AD for authentication.
     */
    azureClientSecret?: string;
    /**
     * Azure Active Directory Tenant ID where your Service Principal is registered.
     */
    azureTenantId?: string;
    awsConfig?:     AWSCredentials;
    azureConfig?:   AzureCredentials;
    /**
     * Use GCP IAM for database authentication instead of a password.
     */
    enableIamAuth?: boolean;
    /**
     * GCP credentials to use. If not provided, Application Default Credentials will be used.
     */
    gcpConfig?: GcpConfigClass;
    /**
     * JWT to connect to source.
     */
    jwt?: string;
    /**
     * Configuration for connecting to DataStax Astra DB in the cloud.
     */
    cloudConfig?: DataStaxAstraDBConfiguration;
    /**
     * Personal Access Token for authenticating with Dremio Cloud. Generate this token from your
     * Dremio Cloud account settings under Settings -> Personal Access Tokens.
     */
    personalAccessToken?: string;
    /**
     * Dremio Cloud Project ID (required). This unique identifier can be found in your Dremio
     * Cloud project URL or project settings.
     */
    projectId?: string;
    /**
     * Dremio Cloud region where your organization is hosted. Choose 'US' for United States
     * region or 'EU' for European region.
     */
    region?: CloudRegion;
    /**
     * URL to your self-hosted Dremio Software instance, including protocol and port (e.g.,
     * http://localhost:9047 or https://dremio.example.com:9047).
     */
    hostPort?: string;
    /**
     * The CA certificate that signed the certificate of the Dremio server. Used when Verify SSL
     * is 'validate'.
     */
    sslConfig?: DbtSSLConfigClass;
    /**
     * How the certificate of the Dremio server is checked when Host and Port is an https URL.
     * 'no-ssl' checks it against the trusted authorities of the system, 'ignore' does not check
     * it (self-signed certificate), 'validate' checks it against the CA Certificate of the SSL
     * Config.
     */
    verifySSL?: VerifySSL;
    /**
     * PEM-encoded X.509 certificate uploaded to the application's Certificates & secrets page
     * in Microsoft Entra ID. It may be followed by its issuing certificate chain.
     */
    certificate?: string;
    /**
     * PEM-encoded private key of the certificate, as PKCS#8 (`BEGIN PRIVATE KEY` or `BEGIN
     * ENCRYPTED PRIVATE KEY`) or PKCS#1 (`BEGIN RSA PRIVATE KEY`). A single PEM file holding
     * both the key and the certificate can be supplied in both fields.
     *
     * SSH private key content in PEM format. Supports RSA, Ed25519, ECDSA, and DSS keys.
     */
    privateKey?: string;
    /**
     * Passphrase of an encrypted private key. Leave empty when the private key is not
     * encrypted.
     *
     * Passphrase for the private key (if encrypted)
     */
    privateKeyPassphrase?: string;
    /**
     * NKey seed for NATS authentication.
     */
    nkeySeed?: string;
    /**
     * Access Token for the API
     */
    accessToken?: string;
    /**
     * Prefect Cloud Account ID. Found in the URL: app.prefect.cloud/account/{accountId}.
     */
    accountId?: string;
    /**
     * Prefect Cloud API key for authentication.
     *
     * Elastic Search API Key for API Authentication
     */
    apiKey?: string;
    /**
     * Prefect Cloud Workspace ID. Found in the URL after /workspaces/{workspaceId}.
     */
    workspaceId?: string;
    /**
     * Self-hosted Prefect Server Basic Auth credential (PREFECT_SERVER_API_AUTH_STRING), format
     * 'user:password'. Leave empty if the server has no auth enabled.
     */
    authString?: string;
    /**
     * Elastic Search API Key ID for API Authentication
     */
    apiKeyId?: string;
    /**
     * The Amazon Resource Name (ARN) of the role to assume. Required Field in case of Assume
     * Role
     */
    assumeRoleArn?: string;
    /**
     * An identifier for the assumed role session. Use the role session name to uniquely
     * identify a session when the same role is assumed by different principals or for different
     * reasons. Required Field in case of Assume Role
     */
    assumeRoleSessionName?: string;
    /**
     * The Amazon Resource Name (ARN) of the role to assume. Optional Field in case of Assume
     * Role
     */
    assumeRoleSourceIdentity?: string;
    /**
     * AWS Access key ID.
     */
    awsAccessKeyId?: string;
    /**
     * AWS Region
     */
    awsRegion?: string;
    /**
     * AWS Secret Access Key.
     */
    awsSecretAccessKey?: string;
    /**
     * AWS Session Token.
     */
    awsSessionToken?: string;
    /**
     * Enable AWS IAM authentication. When enabled, uses the default credential provider chain
     * (environment variables, instance profile, etc.). Defaults to false for backward
     * compatibility.
     */
    enabled?: boolean;
    /**
     * EndPoint URL for the AWS
     */
    endPointURL?: string;
    /**
     * The name of a profile to use with the boto session.
     */
    profileName?: string;
}

/**
 * Authentication type identifier.
 */
export enum AuthType {
    Basic = "basic",
    Oauth2 = "oauth2",
}

/**
 * AWS credentials configs.
 *
 * AWS credentials required to access the S3 file.
 *
 * AWS credentials for generating MWAA CLI token.
 *
 * AWS credentials configuration.
 */
export interface AWSCredentials {
    /**
     * The Amazon Resource Name (ARN) of the role to assume. Required Field in case of Assume
     * Role
     */
    assumeRoleArn?: string;
    /**
     * An identifier for the assumed role session. Use the role session name to uniquely
     * identify a session when the same role is assumed by different principals or for different
     * reasons. Required Field in case of Assume Role
     */
    assumeRoleSessionName?: string;
    /**
     * The Amazon Resource Name (ARN) of the role to assume. Optional Field in case of Assume
     * Role
     */
    assumeRoleSourceIdentity?: string;
    /**
     * AWS Access key ID.
     */
    awsAccessKeyId?: string;
    /**
     * AWS Region
     */
    awsRegion: string;
    /**
     * AWS Secret Access Key.
     */
    awsSecretAccessKey?: string;
    /**
     * AWS Session Token.
     */
    awsSessionToken?: string;
    /**
     * Enable AWS IAM authentication. When enabled, uses the default credential provider chain
     * (environment variables, instance profile, etc.). Defaults to false for backward
     * compatibility.
     */
    enabled?: boolean;
    /**
     * EndPoint URL for the AWS
     */
    endPointURL?: string;
    /**
     * The name of a profile to use with the boto session.
     */
    profileName?: string;
}

/**
 * Azure Cloud Credentials
 *
 * Azure Credentials
 *
 * Available sources to fetch metadata.
 */
export interface AzureCredentials {
    /**
     * Account Name of your storage account
     */
    accountName?: string;
    /**
     * Optional Microsoft Entra ID (Azure AD) authority host override (for example,
     * 'https://login.microsoftonline.us' for Azure US Government or
     * 'https://login.chinacloudapi.cn' for Azure China). Automatically inferred from
     * endpointSuffix when omitted.
     */
    authority?: string;
    /**
     * Your Service Principal App ID (Client ID)
     */
    clientId?: string;
    /**
     * Your Service Principal Password (Client Secret)
     */
    clientSecret?: string;
    /**
     * DNS suffix for Azure Storage endpoints. Use 'core.windows.net' for Azure Commercial
     * (default), 'core.usgovcloudapi.net' for Azure US Government, 'core.chinacloudapi.cn' for
     * Azure China, or a custom sovereign/private DNS suffix.
     */
    endpointSuffix?: string;
    /**
     * Scopes to get access token, for e.g. api://6dfX33ab-XXXX-49df-XXXX-3459eX817d3e/.default
     */
    scopes?: string;
    /**
     * Tenant ID of your Azure Subscription
     */
    tenantId?: string;
    /**
     * Key Vault Name
     */
    vaultName?: string;
}

/**
 * Configuration for connecting to DataStax Astra DB in the cloud.
 */
export interface DataStaxAstraDBConfiguration {
    /**
     * Timeout in seconds for establishing new connections to Cassandra.
     */
    connectTimeout?: number;
    /**
     * Timeout in seconds for individual Cassandra requests.
     */
    requestTimeout?: number;
    /**
     * File path to the Secure Connect Bundle (.zip) used for a secure connection to DataStax
     * Astra DB.
     */
    secureConnectBundle?: string;
    /**
     * The Astra DB application token used for authentication.
     */
    token?: string;
    [property: string]: any;
}

/**
 * GCP credentials configs.
 *
 * GCP credentials to use. If not provided, Application Default Credentials will be used.
 *
 * GCP Credentials
 *
 * GCP credentials configuration for authenticating with Pub/Sub.
 *
 * GCP credentials configuration.
 *
 * GCP Credentials for Google Drive API
 */
export interface GcpConfigClass {
    /**
     * We support two ways of authenticating to GCP i.e via GCP Credentials Values or GCP
     * Credentials Path
     */
    gcpConfig: GCPCredentialsConfiguration;
    /**
     * we enable the authenticated service account to impersonate another service account
     */
    gcpImpersonateServiceAccount?: GCPImpersonateServiceAccountValues;
}

/**
 * Dremio Cloud region where your organization is hosted. Choose 'US' for United States
 * region or 'EU' for European region.
 */
export enum CloudRegion {
    Eu = "EU",
    Us = "US",
}

/**
 * Choose how to authenticate with SAP SuccessFactors OData API.
 *
 * Authentication type to connect to SAP SuccessFactors.
 *
 * Database Authentication types not requiring config.
 */
export enum NoConfigAuthenticationTypes {
    BasicAuth = "BasicAuth",
    OAuth2 = "OAuth2",
    OAuth2Credentials = "OAuth2Credentials",
}

/**
 * ThoughtSpot authentication configuration
 *
 * Types of methods used to authenticate to the alation instance
 *
 * Basic Auth Credentials
 *
 * API Access Token Auth Credentials
 *
 * Choose between Connected App (OAuth 2.0) or Basic Authentication.
 *
 * OAuth 2.0 client credentials authentication for Airbyte Cloud
 */
export interface Authenticationation {
    /**
     * Password to access the service.
     */
    password?: string;
    /**
     * Username to access the service.
     */
    username?: string;
    /**
     * Access Token for the API
     */
    accessToken?: string;
    /**
     * Client ID for the application registered in Airbyte.
     */
    clientId?: string;
    /**
     * Client Secret for the application registered in Airbyte.
     */
    clientSecret?: string;
}

export interface AuthenticationModeObject {
    /**
     * Authentication from Connection String for AzureSQL.
     *
     * Authentication from Connection String for Azure Synapse.
     */
    authentication?: AuthenticationEnum;
    /**
     * Connection Timeout from Connection String for AzureSQL.
     *
     * Connection Timeout from Connection String for Azure Synapse.
     */
    connectionTimeout?: number;
    /**
     * Encrypt from Connection String for AzureSQL.
     *
     * Encrypt from Connection String for Azure Synapse.
     */
    encrypt?: boolean;
    /**
     * Trust Server Certificate from Connection String for AzureSQL.
     *
     * Trust Server Certificate from Connection String for Azure Synapse.
     */
    trustServerCertificate?: boolean;
    [property: string]: any;
}

/**
 * Authentication from Connection String for AzureSQL.
 *
 * Authentication from Connection String for Azure Synapse.
 */
export enum AuthenticationEnum {
    ActiveDirectoryIntegrated = "ActiveDirectoryIntegrated",
    ActiveDirectoryPassword = "ActiveDirectoryPassword",
    ActiveDirectoryServicePrincipal = "ActiveDirectoryServicePrincipal",
}

/**
 * Event broker configuration. Choose between Kafka, Kinesis and NATS.
 *
 * Kafka broker configuration for OpenLineage events.
 *
 * AWS Kinesis Data Streams configuration for OpenLineage events.
 *
 * NATS JetStream configuration for OpenLineage events.
 */
export interface BrokerConfiguration {
    /**
     * Kafka bootstrap servers URL.
     */
    brokersUrl?: string;
    /**
     * Kafka consumer group name.
     */
    consumerGroupName?: string;
    /**
     * Initial Kafka consumer offset.
     *
     * Initial Kinesis shard iterator type.
     *
     * Where a new durable consumer starts reading.
     */
    consumerOffsets?: InitialConsumerOffsets;
    /**
     * Max allowed wait time.
     *
     * Poll interval in seconds.
     *
     * Max allowed wait time for a single fetch, in seconds. Must be positive: the run ends once
     * it has waited out sessionTimeout, and a zero wait would never advance that.
     */
    poolTimeout?: number;
    /**
     * SASL Configuration details.
     */
    saslConfig?: SASLClientConfig;
    /**
     * Kafka security protocol config.
     */
    securityProtocol?: KafkaSecurityProtocol;
    /**
     * Max allowed inactivity time.
     *
     * Max inactivity timeout in seconds.
     *
     * Max allowed inactivity time before the run ends, in seconds.
     */
    sessionTimeout?: number;
    /**
     * SSL Configuration details.
     */
    sslConfig?: DbtSSLConfigClass;
    /**
     * Topic from where OpenLineage events will be pulled.
     */
    topicName?: string;
    /**
     * AWS credentials configuration.
     */
    awsConfig?: AWSCredentials;
    /**
     * Kinesis Data Stream name.
     *
     * JetStream stream holding the OpenLineage events.
     */
    streamName?: string;
    /**
     * How long JetStream waits for an acknowledgement before redelivering an event, in seconds.
     */
    ackWait?: number;
    /**
     * Additional NATS client configuration options. See https://nats-io.github.io/nats.py/
     */
    additionalConfig?: { [key: string]: any };
    /**
     * NATS authentication method. Leave empty for anonymous authentication.
     */
    authType?: BrokerConfigurationAuthenticationType;
    /**
     * Number of events fetched per request.
     */
    batchSize?: number;
    /**
     * Durable JetStream consumer name. Reusing it resumes where the previous run stopped.
     */
    durableConsumerName?: string;
    /**
     * How many times JetStream redelivers an event that is never acknowledged, before it gives
     * up. Keeps an event that ingestion cannot process from being retried on every run.
     */
    maxDeliver?: number;
    /**
     * NATS server URLs as comma-separated values. Ex: nats://host1:4222,nats://host2:4222
     */
    natsServers?: string;
    /**
     * Subject to consume from the stream. Defaults to all subjects of the stream.
     */
    subject?: string;
    /**
     * TLS/SSL configuration for secure NATS connections.
     */
    tlsConfig?: DbtSSLConfigClass;
}

/**
 * NATS authentication method. Leave empty for anonymous authentication.
 *
 * Username and password authentication for NATS.
 *
 * Token-based authentication for NATS.
 *
 * NKey seed authentication for NATS.
 *
 * Decentralized authentication with the contents of a NATS .creds file (user JWT and NKey
 * seed).
 */
export interface BrokerConfigurationAuthenticationType {
    /**
     * Password for NATS authentication.
     */
    password?: string;
    /**
     * Username for NATS authentication.
     */
    username?: string;
    /**
     * Token for NATS authentication.
     */
    token?: string;
    /**
     * NKey seed for NATS authentication.
     */
    nkeySeed?: string;
    /**
     * Contents of the .creds file, including the user JWT and the NKey seed.
     */
    credentials?: string;
}

/**
 * Initial Kafka consumer offset.
 *
 * Initial Kinesis shard iterator type.
 *
 * Where a new durable consumer starts reading.
 */
export enum InitialConsumerOffsets {
    All = "all",
    Earliest = "earliest",
    InitialConsumerOffsetsLATEST = "LATEST",
    Latest = "latest",
    New = "new",
    TrimHorizon = "TRIM_HORIZON",
}

/**
 * SASL Configuration details.
 *
 * SASL client configuration.
 */
export interface SASLClientConfig {
    /**
     * SASL security mechanism
     */
    saslMechanism?: SaslMechanismType;
    /**
     * The SASL authentication password.
     */
    saslPassword?: string;
    /**
     * The SASL authentication username.
     */
    saslUsername?: string;
}

/**
 * sasl.mechanism Consumer Config property
 *
 * SASL Mechanism consumer config property
 *
 * SASL security mechanism
 */
export enum SaslMechanismType {
    Gssapi = "GSSAPI",
    Oauthbearer = "OAUTHBEARER",
    Plain = "PLAIN",
    ScramSHA256 = "SCRAM-SHA-256",
    ScramSHA512 = "SCRAM-SHA-512",
}

/**
 * Kafka security protocol config.
 *
 * security.protocol consumer config property
 */
export enum KafkaSecurityProtocol {
    Plaintext = "PLAINTEXT",
    SSL = "SSL",
    SaslPlaintext = "SASL_PLAINTEXT",
    SaslSSL = "SASL_SSL",
}

/**
 * Qlik Authentication Certificate By Values
 *
 * Qlik Authentication Certificate File Path
 */
export interface QlikCertificatesBy {
    sslConfig?: DbtSSLConfigClass;
    /**
     * Client Certificate
     */
    clientCertificate?: string;
    /**
     * Client Key Certificate.
     */
    clientKeyCertificate?: string;
    /**
     * Root Certificate.
     */
    rootCertificate?: string;
    [property: string]: any;
}

/**
 * Cloud provider where Snowplow is deployed
 */
export enum CloudProvider {
    Aws = "AWS",
    Azure = "Azure",
    Gcp = "GCP",
}

/**
 * Available sources to fetch files.
 *
 * Local config source where no extra information needs to be sent.
 *
 * Azure Datalake Storage will ingest files in container
 *
 * DataLake GCS storage will ingest metadata of files
 *
 * DataLake S3 bucket will ingest metadata of files in bucket
 *
 * Azure Cloud Credentials
 *
 * Azure Credentials
 *
 * Available sources to fetch metadata.
 */
export interface DataLakeConfigurationSource {
    securityConfig?: DbtSecurityConfigClass;
    /**
     * Account Name of your storage account
     */
    accountName?: string;
    /**
     * Optional Microsoft Entra ID (Azure AD) authority host override (for example,
     * 'https://login.microsoftonline.us' for Azure US Government or
     * 'https://login.chinacloudapi.cn' for Azure China). Automatically inferred from
     * endpointSuffix when omitted.
     */
    authority?: string;
    /**
     * Your Service Principal App ID (Client ID)
     */
    clientId?: string;
    /**
     * Your Service Principal Password (Client Secret)
     */
    clientSecret?: string;
    /**
     * DNS suffix for Azure Storage endpoints. Use 'core.windows.net' for Azure Commercial
     * (default), 'core.usgovcloudapi.net' for Azure US Government, 'core.chinacloudapi.cn' for
     * Azure China, or a custom sovereign/private DNS suffix.
     */
    endpointSuffix?: string;
    /**
     * Scopes to get access token, for e.g. api://6dfX33ab-XXXX-49df-XXXX-3459eX817d3e/.default
     */
    scopes?: string;
    /**
     * Tenant ID of your Azure Subscription
     */
    tenantId?: string;
    /**
     * Key Vault Name
     */
    vaultName?: string;
}

/**
 * Choose between API or database connection fetch metadata from superset.
 *
 * Superset API Connection Config
 *
 * Postgres Database Connection Config
 *
 * Mysql Database Connection Config
 *
 * Choose between local file system path (object) or S3 bucket location (object) for Access
 * database files.
 *
 * Local filesystem path to a single Access database file or a directory containing Access
 * files.
 *
 * S3 Connection.
 *
 * Choose between Database connection or HDB User Store connection.
 *
 * Sap Hana Database SQL Connection Config
 *
 * Sap Hana Database HDB User Store Connection Config
 *
 * Choose between mysql and postgres connection for alation database
 *
 * Choose between database connection or REST API connection to fetch metadata from
 * Airflow.
 *
 * Airflow REST API Connection Config for connecting via REST API.
 *
 * Lineage Backend Connection Config
 *
 * SQLite Database Connection Config
 *
 * Matillion Auth Configuration
 *
 * Matillion ETL Auth Config.
 *
 * Matillion Data Productivity Cloud Auth Config.
 *
 * ADLS Connection.
 *
 * Mssql Database Connection Config
 *
 * Optional. Underlying SSISDB connection. When omitted, the connector runs in file-only
 * mode and run history is not extracted.
 */
export interface SupersetConnectionClass {
    /**
     * Password for Superset.
     *
     * Password to connect to Hana.
     *
     * Password to connect to SQLite. Blank for in-memory database.
     *
     * Password to connect to the Matillion.
     *
     * Password to connect to MSSQL.
     */
    password?: string;
    /**
     * Authentication provider for the Superset service. For basic user/password authentication,
     * the default value `db` can be used. This parameter is used internally to connect to
     * Superset's REST API.
     */
    provider?: Provider;
    /**
     * SSL Configuration details.
     *
     * SSL/TLS certificate configuration for client authentication. Provide CA certificate,
     * client certificate, and private key for mutual TLS authentication.
     */
    sslConfig?: SupersetConnectionSSLConfig;
    /**
     * Username for Superset.
     *
     * Username to connect to Postgres. This user should have privileges to read all the
     * metadata in Postgres.
     *
     * Username to connect to MySQL. This user should have privileges to read all the metadata
     * in Mysql.
     *
     * Username to connect to Hana. This user should have privileges to read all the metadata.
     *
     * Username to connect to SQLite. Blank for in-memory database.
     *
     * Username to connect to the Matillion. This user should have privileges to read all the
     * metadata in Matillion.
     *
     * Username to connect to MSSQL. This user should have privileges to read all the metadata
     * in MsSQL.
     */
    username?: string;
    /**
     * Whether to verify SSL certificates when connecting to the Airflow API.
     */
    verifySSL?: boolean | VerifySSL;
    /**
     * Choose Auth Config Type.
     */
    authType?: AuthTypeClass;
    /**
     * Custom OpenMetadata Classification name for Postgres policy tags.
     */
    classificationName?:  string;
    connectionArguments?: { [key: string]: any };
    connectionOptions?:   { [key: string]: string };
    /**
     * Initial database to connect to. Metadata reading is restricted to this database unless
     * Ingest All Databases is enabled, in which case this database is used as the entry point
     * to discover and scan all databases.
     *
     * Database of the data source.
     *
     * Database of the data source. This is optional parameter, if you would like to restrict
     * the metadata reading to a single database. When left blank, OpenMetadata Ingestion
     * attempts to scan all the databases.
     */
    database?: string;
    /**
     * Regex to only include/exclude databases that matches the pattern.
     */
    databaseFilterPattern?: FilterPattern;
    /**
     * Host and port of the source service.
     *
     * Host and port of the MySQL service. For GCP CloudSQL, use the instance connection name in
     * the format 'project_id:region:instance_name'.
     *
     * Host and port of the Hana service.
     *
     * Host and port of the SQLite service. Blank for in-memory database.
     *
     * Matillion Host
     *
     * Host and port of the MSSQL service.
     */
    hostPort?: string;
    /**
     * Ingest data from all databases in Postgres. You can use databaseFilterPattern on top of
     * this.
     *
     * Ingest data from all databases in Mssql. You can use databaseFilterPattern on top of this.
     */
    ingestAllDatabases?: boolean;
    /**
     * Fully qualified name of the view or table to use for query logs. If not provided,
     * defaults to pg_stat_statements. Use this to configure a custom view (e.g.,
     * my_schema.custom_pg_stat_statements) when direct access to pg_stat_statements is
     * restricted.
     */
    queryStatementSource?: string;
    /**
     * Regex to only include/exclude schemas that matches the pattern.
     */
    schemaFilterPattern?: FilterPattern;
    /**
     * SQLAlchemy driver scheme options.
     */
    scheme?:  SupersetConnectionScheme;
    sslMode?: SSLMode;
    /**
     * Regex to only include/exclude stored procedures that matches the pattern.
     */
    storedProcedureFilterPattern?:   FilterPattern;
    supportsAutoPartitionDetection?: boolean;
    supportsDatabase?:               boolean;
    supportsDataDiff?:               boolean;
    supportsDBTExtraction?:          boolean;
    supportsLineageExtraction?:      boolean;
    supportsMetadataExtraction?:     boolean;
    supportsProfiler?:               boolean;
    supportsQueryComment?:           boolean;
    supportsUsageExtraction?:        boolean;
    /**
     * Regex to only include/exclude tables that matches the pattern.
     */
    tableFilterPattern?: FilterPattern;
    /**
     * Service Type
     */
    type?: S3Type;
    /**
     * Optional name to give to the database in OpenMetadata. If left blank, we will use default
     * as the database name.
     */
    databaseName?: string;
    /**
     * Database Schema of the data source. This is optional parameter, if you would like to
     * restrict the metadata reading to a single schema. When left blank, OpenMetadata Ingestion
     * attempts to scan all the schemas.
     *
     * Database Schema of the data source. This is an optional parameter, if you would like to
     * restrict the metadata reading to a single schema. When left blank, OpenMetadata Ingestion
     * attempts to scan all the schemas.
     */
    databaseSchema?: string;
    /**
     * Table name to fetch the query history. When set, this overrides the default
     * 'mysql.general_log' (or 'mysql.slow_log' when 'useSlowLogs' is enabled). The custom table
     * must expose columns compatible with the selected log path.
     *
     * Table or view to read lineage and usage query history from, instead of Query Store or the
     * plan-cache DMVs. It must expose the columns database_name, query_text, start_time,
     * end_time, duration, schema_name, query_type, user_name and aborted.
     */
    queryHistoryTable?: string;
    /**
     * Use slow logs to extract lineage.
     */
    useSlowLogs?: boolean;
    /**
     * Absolute path to the .accdb or .mdb file, or a directory. Supports ~ expansion (e.g.
     * ~/data/sales.accdb). All .accdb and .mdb files found recursively in a directory will be
     * ingested.
     */
    localFilePath?: string;
    awsConfig?:     AWSCredentials;
    /**
     * Bucket Names of the data source.
     */
    bucketNames?: string[];
    /**
     * Console EndPoint URL for S3-compatible services
     */
    consoleEndpointURL?: string;
    /**
     * Regex to only fetch containers that matches the pattern.
     */
    containerFilterPattern?: FilterPattern;
    /**
     * HDB Store User Key generated from the command `hdbuserstore SET <KEY> <host:port>
     * <USERNAME> <PASSWORD>`
     */
    userKey?: string;
    /**
     * Airflow REST API version.
     */
    apiVersion?: APIVersion;
    /**
     * Choose an authentication method: Basic Auth (username/password), Access Token, GCP
     * Service Account (for Cloud Composer), or AWS Credentials (for MWAA).
     */
    authConfig?: AuthenticationConfiguration;
    /**
     * Regex exclude pipelines.
     */
    pipelineFilterPattern?: FilterPattern;
    /**
     * How to run the SQLite database. :memory: by default.
     */
    databaseMode?:                  string;
    supportsViewLineageExtraction?: boolean;
    /**
     * OAuth2 Client ID for Matillion DPC authentication.
     */
    clientId?: string;
    /**
     * OAuth2 Client Secret for Matillion DPC authentication.
     */
    clientSecret?: string;
    /**
     * Personal Access Token for Matillion DPC. Alternative to OAuth2 Client Credentials.
     */
    personalAccessToken?: string;
    /**
     * Matillion DPC region. Determines the API base URL.
     */
    region?: Region;
    /**
     * Container Name of the data source.
     */
    containerName?: string;
    /**
     * Azure Credentials
     */
    credentials?: AzureCredentials;
    /**
     * ODBC driver version in case of pyodbc connection.
     */
    driver?: string;
    /**
     * Request SSL/TLS encryption for the MSSQL connection. Honoured directly by mssql+pyodbc.
     * mssql+pytds encrypts only when a CA certificate is supplied in SSL Configuration, and
     * logs a warning otherwise. mssql+pymssql takes no TLS settings at all - encryption is
     * decided by FreeTDS configuration.
     */
    encrypt?: boolean;
    /**
     * Discover SQL Server synonyms and record them as alternate names (aliases) on the table
     * they resolve to. Also enables alias resolution when building lineage.
     */
    includeSynonyms?: boolean;
    /**
     * Trust the server certificate without validation. Set to false in production to validate
     * server certificates against the certificate authority. On mssql+pytds the certificate
     * chain is always validated against the supplied CA certificate and only the host name
     * check is dropped.
     */
    trustServerCertificate?: boolean;
}

/**
 * Airflow REST API version.
 *
 * Airflow REST API version. Use v1 for Airflow 2.x and v2 for Airflow 3.x. Auto will detect
 * the version automatically.
 */
export enum APIVersion {
    Auto = "auto",
    V1 = "v1",
    V2 = "v2",
}

/**
 * Choose an authentication method: Basic Auth (username/password), Access Token, GCP
 * Service Account (for Cloud Composer), or AWS Credentials (for MWAA).
 *
 * Username and password for Airflow API authentication.
 *
 * Static access token for Airflow API authentication.
 *
 * GCP credentials for Google Cloud Composer. Supports service account values, credentials
 * path, workload identity (external account), and ADC. Tokens are auto-refreshed at
 * runtime.
 *
 * AWS MWAA (Managed Workflows for Apache Airflow) authentication configuration.
 */
export interface AuthenticationConfiguration {
    /**
     * Password for basic authentication to the Airflow API.
     */
    password?: string;
    /**
     * Username for basic authentication to the Airflow API.
     */
    username?: string;
    /**
     * Static access token for Airflow API authentication.
     */
    token?: string;
    /**
     * GCP credentials configuration.
     */
    credentials?: GcpConfigClass;
    /**
     * MWAA credentials and environment configuration.
     */
    mwaaConfig?: MWAAConfiguration;
}

/**
 * MWAA credentials and environment configuration.
 */
export interface MWAAConfiguration {
    /**
     * AWS credentials for generating MWAA CLI token.
     */
    awsConfig: AWSCredentials;
    /**
     * The name of your MWAA environment.
     */
    mwaaEnvironmentName: string;
}

/**
 * Choose Auth Config Type.
 *
 * Common Database Connection Config
 *
 * Password authentication for Cloudberry.
 *
 * IAM Auth Database Connection Config
 *
 * Azure Database Connection Config
 *
 * GCP CloudSQL Database Connection Config. Uses the Google Cloud SQL Python Connector.
 */
export interface AuthTypeClass {
    /**
     * Password to connect to source.
     *
     * Database user password. Leave empty if using IAM database authentication.
     */
    password?:    string;
    awsConfig?:   AWSCredentials;
    azureConfig?: AzureCredentials;
    /**
     * Use GCP IAM for database authentication instead of a password.
     */
    enableIamAuth?: boolean;
    /**
     * GCP credentials to use. If not provided, Application Default Credentials will be used.
     */
    gcpConfig?: GcpConfigClass;
}

/**
 * Authentication provider for the Superset service. For basic user/password authentication,
 * the default value `db` can be used. This parameter is used internally to connect to
 * Superset's REST API.
 */
export enum Provider {
    DB = "db",
    LDAP = "ldap",
}

/**
 * Matillion DPC region. Determines the API base URL.
 */
export enum Region {
    Eu1 = "eu1",
    Us1 = "us1",
}

/**
 * SQLAlchemy driver scheme options.
 */
export enum SupersetConnectionScheme {
    MssqlPymssql = "mssql+pymssql",
    MssqlPyodbc = "mssql+pyodbc",
    MssqlPytds = "mssql+pytds",
    MysqlPymysql = "mysql+pymysql",
    PgspiderPsycopg2 = "pgspider+psycopg2",
    PostgresqlPsycopg2 = "postgresql+psycopg2",
    SqlitePysqlite = "sqlite+pysqlite",
}

/**
 * Client SSL configuration
 *
 * OpenMetadata Client configured to validate SSL certificates.
 *
 * SSL Configuration for OpenMetadata Server
 *
 * SSL Configuration details.
 *
 * CA certificate, client certificate, and private key for SSL validation. Required when
 * verifySSL is 'validate'.
 *
 * SSL Configuration details for DB2 connection. Provide CA certificate for server
 * validation, and optionally client certificate and key for mutual TLS authentication.
 *
 * SSL/TLS certificate configuration for client authentication. Provide CA certificate,
 * client certificate, and private key for mutual TLS authentication.
 *
 * The CA certificate that signed the certificate of the Dremio server. Used when Verify SSL
 * is 'validate'.
 *
 * SSL Configuration details. Provide the CA certificate to validate the Informix server
 * certificate. Paste the PEM content directly or upload the certificate file.
 *
 * Consumer Config SSL Config. Configuration for enabling SSL for the Consumer Config
 * connection.
 *
 * Schema Registry SSL Config. Configuration for enabling SSL for the Schema Registry
 * connection.
 *
 * TLS/SSL configuration for secure NATS connections.
 *
 * SSL Configuration for Prefect API connection.
 *
 * SSL certificate configuration for validating the server certificate when fetching dbt
 * artifacts.
 */
export interface SupersetConnectionSSLConfig {
    /**
     * The CA certificate used for SSL validation.
     */
    caCertificate?: string;
    /**
     * The SSL certificate used for client authentication.
     */
    sslCertificate?: string;
    /**
     * The private key associated with the SSL certificate.
     */
    sslKey?: string;
}

/**
 * SSL Mode to connect to database.
 *
 * SSL Mode to connect to Informix. Use 'disable' for no SSL, 'require' for encrypted SSL
 * without certificate verification, or 'verify-ca' to validate the server certificate
 * against the provided CA certificate.
 */
export enum SSLMode {
    Allow = "allow",
    Disable = "disable",
    Prefer = "prefer",
    Require = "require",
    VerifyCA = "verify-ca",
    VerifyFull = "verify-full",
}

/**
 * Service Type
 *
 * Service type.
 *
 * S3 service type
 *
 * ADLS service type
 */
export enum S3Type {
    Adls = "ADLS",
    Backend = "Backend",
    MatillionDPC = "MatillionDPC",
    MatillionETL = "MatillionETL",
    Mssql = "Mssql",
    Mysql = "Mysql",
    Postgres = "Postgres",
    RESTAPI = "RestAPI",
    S3 = "S3",
    SQLite = "SQLite",
}

/**
 * Confluent Kafka Consumer Config. From
 * https://github.com/edenhill/librdkafka/blob/master/CONFIGURATION.md
 *
 * Confluent Redpanda Consumer Config
 */
export interface ConsumerConfig {
    /**
     * Passphrase of the private key used to sign the OAUTHBEARER JWT assertion.
     */
    "sasl.oauthbearer.assertion.private.key.passphrase"?: string;
    /**
     * PEM private key used to sign the OAUTHBEARER JWT assertion.
     */
    "sasl.oauthbearer.assertion.private.key.pem"?: string;
    /**
     * Client secret for the OAUTHBEARER (OIDC) token request.
     */
    "sasl.oauthbearer.client.secret"?: string;
    /**
     * SASL/OAUTHBEARER configuration string, which can carry a client secret.
     */
    "sasl.oauthbearer.config"?: string;
    /**
     * SASL password.
     */
    "sasl.password"?: string;
    /**
     * Passphrase of the client's private key.
     */
    "ssl.key.password"?: string;
    /**
     * Client's private key as a PEM string.
     */
    "ssl.key.pem"?: string;
    /**
     * Password of the client keystore (PKCS#12).
     */
    "ssl.keystore.password"?: string;
    /**
     * Password of the truststore.
     */
    "ssl.truststore.password"?: string;
    [property: string]: any;
}

/**
 * GCP credentials configs.
 *
 * GCP credentials to use. If not provided, Application Default Credentials will be used.
 *
 * GCP Credentials
 *
 * GCP credentials configuration for authenticating with Pub/Sub.
 *
 * GCP credentials configuration.
 *
 * GCP Credentials for Google Drive API
 *
 * Azure Cloud Credentials
 *
 * Azure Credentials
 *
 * Available sources to fetch metadata.
 */
export interface PurpleGCPCredentials {
    /**
     * We support two ways of authenticating to GCP i.e via GCP Credentials Values or GCP
     * Credentials Path
     */
    gcpConfig?: GCPCredentialsConfiguration;
    /**
     * we enable the authenticated service account to impersonate another service account
     */
    gcpImpersonateServiceAccount?: GCPImpersonateServiceAccountValues;
    /**
     * Account Name of your storage account
     */
    accountName?: string;
    /**
     * Optional Microsoft Entra ID (Azure AD) authority host override (for example,
     * 'https://login.microsoftonline.us' for Azure US Government or
     * 'https://login.chinacloudapi.cn' for Azure China). Automatically inferred from
     * endpointSuffix when omitted.
     */
    authority?: string;
    /**
     * Your Service Principal App ID (Client ID)
     */
    clientId?: string;
    /**
     * Your Service Principal Password (Client Secret)
     */
    clientSecret?: string;
    /**
     * DNS suffix for Azure Storage endpoints. Use 'core.windows.net' for Azure Commercial
     * (default), 'core.usgovcloudapi.net' for Azure US Government, 'core.chinacloudapi.cn' for
     * Azure China, or a custom sovereign/private DNS suffix.
     */
    endpointSuffix?: string;
    /**
     * Scopes to get access token, for e.g. api://6dfX33ab-XXXX-49df-XXXX-3459eX817d3e/.default
     */
    scopes?: string;
    /**
     * Tenant ID of your Azure Subscription
     */
    tenantId?: string;
    /**
     * Key Vault Name
     */
    vaultName?: string;
}

/**
 * Underlying database connection
 *
 * Mssql Database Connection Config
 *
 * Optional. Underlying SSISDB connection. When omitted, the connector runs in file-only
 * mode and run history is not extracted.
 */
export interface Connection {
    connectionArguments?: { [key: string]: any };
    connectionOptions?:   { [key: string]: string };
    /**
     * Initial database to connect to. Metadata reading is restricted to this database unless
     * Ingest All Databases is enabled, in which case this database is used as the entry point
     * to discover and scan all databases.
     */
    database: string;
    /**
     * Regex to only include/exclude databases that matches the pattern.
     */
    databaseFilterPattern?: FilterPattern;
    /**
     * ODBC driver version in case of pyodbc connection.
     */
    driver?: string;
    /**
     * Request SSL/TLS encryption for the MSSQL connection. Honoured directly by mssql+pyodbc.
     * mssql+pytds encrypts only when a CA certificate is supplied in SSL Configuration, and
     * logs a warning otherwise. mssql+pymssql takes no TLS settings at all - encryption is
     * decided by FreeTDS configuration.
     */
    encrypt?: boolean;
    /**
     * Host and port of the MSSQL service.
     */
    hostPort?: string;
    /**
     * Discover SQL Server synonyms and record them as alternate names (aliases) on the table
     * they resolve to. Also enables alias resolution when building lineage.
     */
    includeSynonyms?: boolean;
    /**
     * Ingest data from all databases in Mssql. You can use databaseFilterPattern on top of this.
     */
    ingestAllDatabases?: boolean;
    /**
     * Password to connect to MSSQL.
     */
    password?: string;
    /**
     * Table or view to read lineage and usage query history from, instead of Query Store or the
     * plan-cache DMVs. It must expose the columns database_name, query_text, start_time,
     * end_time, duration, schema_name, query_type, user_name and aborted.
     */
    queryHistoryTable?: string;
    /**
     * Regex to only include/exclude schemas that matches the pattern.
     */
    schemaFilterPattern?: FilterPattern;
    /**
     * SQLAlchemy driver scheme options.
     */
    scheme?: MssqlScheme;
    /**
     * SSL/TLS certificate configuration for client authentication. Provide CA certificate,
     * client certificate, and private key for mutual TLS authentication.
     */
    sslConfig?: DbtSSLConfigClass;
    /**
     * Regex to only include/exclude stored procedures that matches the pattern.
     */
    storedProcedureFilterPattern?: FilterPattern;
    supportsDatabase?:             boolean;
    supportsDataDiff?:             boolean;
    supportsDBTExtraction?:        boolean;
    supportsLineageExtraction?:    boolean;
    supportsMetadataExtraction?:   boolean;
    supportsProfiler?:             boolean;
    supportsQueryComment?:         boolean;
    supportsUsageExtraction?:      boolean;
    /**
     * Regex to only include/exclude tables that matches the pattern.
     */
    tableFilterPattern?: FilterPattern;
    /**
     * Trust the server certificate without validation. Set to false in production to validate
     * server certificates against the certificate authority. On mssql+pytds the certificate
     * chain is always validated against the supplied CA certificate and only the host name
     * check is dropped.
     */
    trustServerCertificate?: boolean;
    /**
     * Service Type
     */
    type?: MssqlType;
    /**
     * Username to connect to MSSQL. This user should have privileges to read all the metadata
     * in MsSQL.
     */
    username?: string;
}

/**
 * SQLAlchemy driver scheme options.
 */
export enum MssqlScheme {
    MssqlPymssql = "mssql+pymssql",
    MssqlPyodbc = "mssql+pyodbc",
    MssqlPytds = "mssql+pytds",
}

/**
 * Service Type
 *
 * Service type.
 */
export enum MssqlType {
    Mssql = "Mssql",
}

/**
 * Snowplow deployment type (BDP for managed or Community for self-hosted)
 *
 * Snowplow deployment type
 */
export enum SnowplowDeployment {
    Bdp = "BDP",
    Community = "Community",
}

/**
 * How to discover MCP servers
 *
 * Method to discover MCP servers
 */
export enum DiscoveryMethod {
    ConfigFile = "ConfigFile",
    DirectConnection = "DirectConnection",
    Registry = "Registry",
}

/**
 * Configuration for Sink Component in the OpenMetadata Ingestion Framework.
 */
export interface AirflowConnectionElasticsSearch {
    config?: { [key: string]: any };
    /**
     * Type of sink component ex: metadata
     */
    type: string;
}

/**
 * FHIR specification version (R4, STU3, DSTU2)
 */
export enum FHIRVersion {
    Dstu2 = "DSTU2",
    R4 = "R4",
    Stu3 = "STU3",
}

/**
 * Do not set any credentials. Note that credentials are required to extract .lkml views and
 * their lineage.
 *
 * Credentials for a GitHub repository
 *
 * Credentials for a BitBucket repository
 *
 * Credentials for a Gitlab repository
 */
export interface Credentials {
    /**
     * GitHub instance URL. For GitHub.com, use https://github.com
     *
     * BitBucket instance URL. For BitBucket Cloud, use https://bitbucket.org
     *
     * Gitlab instance URL. For Gitlab.com, use https://gitlab.com
     */
    gitHostURL?:      string;
    repositoryName?:  string;
    repositoryOwner?: string;
    token?:           string;
    /**
     * Credentials Type
     */
    type?: NoGitCredentialsType;
    /**
     * Main production branch of the repository. E.g., `main`
     */
    branch?: string;
}

/**
 * Credentials Type
 *
 * GitHub Credentials type
 *
 * BitBucket Credentials type
 *
 * Gitlab Credentials type
 */
export enum NoGitCredentialsType {
    BitBucket = "BitBucket",
    GitHub = "GitHub",
    Gitlab = "Gitlab",
}

/**
 * The authentication method that the user uses to sign in.
 */
export enum IdentityType {
    Anonymous = "ANONYMOUS",
    Iam = "IAM",
    Quicksight = "QUICKSIGHT",
}

/**
 * Specifies the logon authentication method. Possible values are TD2 (the default), JWT,
 * LDAP, KRB5 for Kerberos, or TDNEGO
 */
export enum Logmech {
    Custom = "CUSTOM",
    Jwt = "JWT",
    Krb5 = "KRB5",
    LDAP = "LDAP",
    Td2 = "TD2",
    Tdnego = "TDNEGO",
}

/**
 * Hive Metastore Connection Details
 *
 * Postgres Database Connection Config
 *
 * Mysql Database Connection Config
 */
export interface HiveMetastoreConnectionDetails {
    /**
     * Choose Auth Config Type.
     */
    authType?: AuthTypeClass;
    /**
     * Custom OpenMetadata Classification name for Postgres policy tags.
     */
    classificationName?:  string;
    connectionArguments?: { [key: string]: any };
    connectionOptions?:   { [key: string]: string };
    /**
     * Initial database to connect to. Metadata reading is restricted to this database unless
     * Ingest All Databases is enabled, in which case this database is used as the entry point
     * to discover and scan all databases.
     */
    database?: string;
    /**
     * Regex to only include/exclude databases that matches the pattern.
     */
    databaseFilterPattern?: FilterPattern;
    /**
     * Host and port of the source service.
     *
     * Host and port of the MySQL service. For GCP CloudSQL, use the instance connection name in
     * the format 'project_id:region:instance_name'.
     */
    hostPort?: string;
    /**
     * Ingest data from all databases in Postgres. You can use databaseFilterPattern on top of
     * this.
     */
    ingestAllDatabases?: boolean;
    /**
     * Fully qualified name of the view or table to use for query logs. If not provided,
     * defaults to pg_stat_statements. Use this to configure a custom view (e.g.,
     * my_schema.custom_pg_stat_statements) when direct access to pg_stat_statements is
     * restricted.
     */
    queryStatementSource?: string;
    /**
     * Regex to only include/exclude schemas that matches the pattern.
     */
    schemaFilterPattern?: FilterPattern;
    /**
     * SQLAlchemy driver scheme options.
     */
    scheme?: HiveMetastoreConnectionDetailsScheme;
    /**
     * SSL Configuration details.
     */
    sslConfig?: DbtSSLConfigClass;
    sslMode?:   SSLMode;
    /**
     * Regex to only include/exclude stored procedures that matches the pattern.
     */
    storedProcedureFilterPattern?:   FilterPattern;
    supportsAutoPartitionDetection?: boolean;
    supportsDatabase?:               boolean;
    supportsDataDiff?:               boolean;
    supportsDBTExtraction?:          boolean;
    supportsLineageExtraction?:      boolean;
    supportsMetadataExtraction?:     boolean;
    supportsProfiler?:               boolean;
    supportsQueryComment?:           boolean;
    supportsUsageExtraction?:        boolean;
    /**
     * Regex to only include/exclude tables that matches the pattern.
     */
    tableFilterPattern?: FilterPattern;
    /**
     * Service Type
     */
    type?: HiveMetastoreConnectionDetailsType;
    /**
     * Username to connect to Postgres. This user should have privileges to read all the
     * metadata in Postgres.
     *
     * Username to connect to MySQL. This user should have privileges to read all the metadata
     * in Mysql.
     */
    username?: string;
    /**
     * Optional name to give to the database in OpenMetadata. If left blank, we will use default
     * as the database name.
     */
    databaseName?: string;
    /**
     * Database Schema of the data source. This is optional parameter, if you would like to
     * restrict the metadata reading to a single schema. When left blank, OpenMetadata Ingestion
     * attempts to scan all the schemas.
     */
    databaseSchema?: string;
    /**
     * Table name to fetch the query history. When set, this overrides the default
     * 'mysql.general_log' (or 'mysql.slow_log' when 'useSlowLogs' is enabled). The custom table
     * must expose columns compatible with the selected log path.
     */
    queryHistoryTable?: string;
    /**
     * Use slow logs to extract lineage.
     */
    useSlowLogs?: boolean;
}

/**
 * SQLAlchemy driver scheme options.
 */
export enum HiveMetastoreConnectionDetailsScheme {
    MysqlPymysql = "mysql+pymysql",
    PgspiderPsycopg2 = "pgspider+psycopg2",
    PostgresqlPsycopg2 = "postgresql+psycopg2",
}

/**
 * Service Type
 *
 * Service type.
 */
export enum HiveMetastoreConnectionDetailsType {
    Mysql = "Mysql",
    Postgres = "Postgres",
}

/**
 * We support username/password or client certificate authentication
 *
 * Configuration for connecting to Nifi Basic Auth.
 *
 * Configuration for connecting to Nifi Client Certificate Auth.
 */
export interface NifiCredentialsConfiguration {
    /**
     * Nifi password to authenticate to the API.
     */
    password?: string;
    /**
     * Nifi user to authenticate to the API.
     */
    username?: string;
    /**
     * Boolean marking if we need to verify the SSL certs for Nifi. False by default.
     */
    verifySSL?: boolean;
    /**
     * Path to the root CA certificate
     */
    certificateAuthorityPath?: string;
    /**
     * Path to the client certificate
     */
    clientCertificatePath?: string;
    /**
     * Path to the client key
     */
    clientkeyPath?: string;
}

/**
 * OpenAPI Schema source config. Provide exactly one of: a schema URL (openAPISchemaURL), a
 * local file path (openAPISchemaFilePath), or an S3 file (openAPISchemaS3URL with
 * awsCredentials).
 *
 * Open API Schema URL Connection Config
 *
 * Open API Schema File Path Connection Config
 *
 * Open API Schema S3 Connection Config
 */
export interface OpenAPISchemaConnection {
    /**
     * Open API Schema URL.
     */
    openAPISchemaURL?: string;
    /**
     * Path to a local OpenAPI schema file.
     */
    openAPISchemaFilePath?: string;
    /**
     * AWS credentials required to access the S3 file.
     */
    awsCredentials?: AWSCredentials;
    /**
     * S3 URL of the OpenAPI schema file (JSON or YAML). Example:
     * https://bucket-name.s3.amazonaws.com/path/to/openapi_schema.json
     */
    openAPISchemaS3URL?: string;
}

/**
 * Connect with oracle by either passing service name or database schema name.
 */
export interface OracleConnectionType {
    /**
     * databaseSchema of the data source. This is optional parameter, if you would like to
     * restrict the metadata reading to a single databaseSchema. When left blank, OpenMetadata
     * Ingestion attempts to scan all the databaseSchema.
     */
    databaseSchema?: string;
    /**
     * The Oracle Service name is the TNS alias that you give when you remotely connect to your
     * database.
     */
    oracleServiceName?: string;
    /**
     * Pass the full constructed TNS string, e.g.,
     * (DESCRIPTION=(ADDRESS_LIST=(ADDRESS=(PROTOCOL=TCP)(HOST=myhost)(PORT=1530)))(CONNECT_DATA=(SID=MYSERVICENAME))).
     */
    oracleTNSConnection?: string;
    [property: string]: any;
}

/**
 * S3 Connection.
 *
 * ADLS Connection.
 */
export interface SSISProjectsLocationLocalPathS3BucketOrAzureBlobContainerS3Connection {
    awsConfig?: AWSCredentials;
    /**
     * Bucket Names of the data source.
     */
    bucketNames?:         string[];
    connectionArguments?: { [key: string]: any };
    connectionOptions?:   { [key: string]: string };
    /**
     * Console EndPoint URL for S3-compatible services
     */
    consoleEndpointURL?: string;
    /**
     * Regex to only fetch containers that matches the pattern.
     */
    containerFilterPattern?:     FilterPattern;
    supportsMetadataExtraction?: boolean;
    supportsProfiler?:           boolean;
    /**
     * Service Type
     */
    type?: S3ConnectionType;
    /**
     * Container Name of the data source.
     */
    containerName?: string;
    /**
     * Azure Credentials
     */
    credentials?: AzureCredentials;
}

/**
 * Service Type
 *
 * S3 service type
 *
 * ADLS service type
 */
export enum S3ConnectionType {
    Adls = "ADLS",
    S3 = "S3",
}

/**
 * Source to get the .pbit files to extract lineage information
 *
 * Local config source where no extra information needs to be sent.
 *
 * Azure storage config for pbit files
 *
 * GCS storage config for pbit files
 *
 * S3 storage config for pbit files
 */
export interface PowerBIPbitFilesSource {
    /**
     * Directory path for the pbit files
     */
    path?: string;
    /**
     * pbit File Configuration type
     */
    pbitFileConfigType?: PbitFileConfigType;
    /**
     * Path of the folder where the .pbit files will be unzipped and datamodel schema will be
     * extracted
     */
    pbitFilesExtractDir?: string;
    prefixConfig?:        BucketDetails;
    securityConfig?:      DbtSecurityConfigClass;
}

/**
 * pbit File Configuration type
 */
export enum PbitFileConfigType {
    Azure = "azure",
    Gcs = "gcs",
    Local = "local",
    S3 = "s3",
}

/**
 * Details of the bucket where the .pbit files are stored
 */
export interface BucketDetails {
    /**
     * Name of the bucket where the .pbit files are stored
     */
    bucketName?: string;
    /**
     * Path of the folder where the .pbit files are stored
     */
    objectPrefix?: string;
}

/**
 * Policy agent configuration for access control extraction.
 */
export interface PolicyAgentConfig {
    /**
     * Enable policy agent extraction.
     */
    enabled?: boolean;
    /**
     * Supports column-level access policy extraction.
     */
    supportsColumnAccess?: boolean;
    /**
     * Supports full access policy extraction.
     */
    supportsFullAccess?: boolean;
    /**
     * Supports masked access policy extraction.
     */
    supportsMaskedAccess?: boolean;
}

/**
 * This schema publisher run modes.
 */
export enum RunMode {
    Batch = "batch",
    Stream = "stream",
}

/**
 * Confluent Kafka Schema Registry Config. From
 * https://docs.confluent.io/5.5.1/clients/confluent-kafka-python/index.html#confluent_kafka.schema_registry.SchemaRegistryClient
 *
 * Confluent Redpanda Schema Registry Config.
 */
export interface SchemaRegistryConfig {
    /**
     * Schema Registry credentials in the form of username:password.
     */
    "basic.auth.user.info"?: string;
    /**
     * Client secret for the Schema Registry OAuth token request.
     */
    "bearer.auth.client.secret"?: string;
    /**
     * Static bearer token for the Schema Registry.
     */
    "bearer.auth.token"?: string;
    [property: string]: any;
}

/**
 * SQLAlchemy driver scheme options.
 *
 * Mongo connection scheme options.
 *
 * Couchbase driver scheme options.
 *
 * Neo4j driver URI scheme. Use `neo4j+s` for Neo4j Aura.
 *
 * Neo4j driver URI scheme. `+s` encrypts with full certificate validation; `+ssc` encrypts
 * and accepts self-signed certificates.
 */
export enum AirflowConnectionScheme {
    AwsathenaREST = "awsathena+rest",
    Bigquery = "bigquery",
    Bolt = "bolt",
    BoltS = "bolt+s",
    BoltSsc = "bolt+ssc",
    ClickhouseHTTP = "clickhouse+http",
    ClickhouseNative = "clickhouse+native",
    Clickzetta = "clickzetta",
    CockroachdbPsycopg2 = "cockroachdb+psycopg2",
    Couchbase = "couchbase",
    Databend = "databend",
    Databricks = "databricks",
    Db2IBMDB = "db2+ibm_db",
    Doris = "doris",
    Druid = "druid",
    DruidHTTP = "druid+http",
    DruidHTTPS = "druid+https",
    Duckdb = "duckdb",
    ExaWebsocket = "exa+websocket",
    Hana = "hana",
    Hive = "hive",
    HiveHTTP = "hive+http",
    HiveHTTPS = "hive+https",
    Ibmi = "ibmi",
    Impala = "impala",
    Impala4 = "impala4",
    Informix = "informix",
    Mongodb = "mongodb",
    MongodbSrv = "mongodb+srv",
    MssqlPymssql = "mssql+pymssql",
    MssqlPyodbc = "mssql+pyodbc",
    MssqlPytds = "mssql+pytds",
    MysqlPymysql = "mysql+pymysql",
    Neo4J = "neo4j",
    Neo4JS = "neo4j+s",
    Neo4JSsc = "neo4j+ssc",
    OracleCxOracle = "oracle+cx_oracle",
    OracleOracledb = "oracle+oracledb",
    PgspiderPsycopg2 = "pgspider+psycopg2",
    Pinot = "pinot",
    PinotHTTP = "pinot+http",
    PinotHTTPS = "pinot+https",
    PostgresqlPsycopg2 = "postgresql+psycopg2",
    Presto = "presto",
    RedshiftPsycopg2 = "redshift+psycopg2",
    Snowflake = "snowflake",
    SqlitePysqlite = "sqlite+pysqlite",
    Teradatasql = "teradatasql",
    Trino = "trino",
    VerticaVerticaPython = "vertica+vertica_python",
}

/**
 * Configuration for a single MCP server to connect to directly
 */
export interface MCPServerConfig {
    /**
     * API key for authenticated MCP servers
     */
    apiKey?: string;
    /**
     * Deprecated: Stdio transport has been removed; run the server over HTTP and set 'url'
     * instead.
     */
    args?: string[];
    /**
     * Deprecated: Stdio transport has been removed; run the server over HTTP and set 'url'
     * instead.
     */
    command?: string;
    /**
     * Deprecated: Stdio transport has been removed; run the server over HTTP and set 'url'
     * instead.
     */
    env?: { [key: string]: string };
    /**
     * Name to assign to this MCP server
     */
    name:       string;
    transport?: TransportType;
    /**
     * URL for SSE or StreamableHTTP transport
     */
    url?: string;
    [property: string]: any;
}

/**
 * MCP transport protocol type
 */
export enum TransportType {
    SSE = "SSE",
    Stdio = "Stdio",
    StreamableHTTP = "StreamableHTTP",
}

export enum SpaceType {
    Data = "Data",
    Managed = "Managed",
    Personal = "Personal",
    Shared = "Shared",
}

/**
 * SSL Configuration for OpenMetadata Server
 *
 * Client SSL configuration
 *
 * SSL Configuration details.
 *
 * CA certificate, client certificate, and private key for SSL validation. Required when
 * verifySSL is 'validate'.
 *
 * SSL Configuration details for DB2 connection. Provide CA certificate for server
 * validation, and optionally client certificate and key for mutual TLS authentication.
 *
 * SSL/TLS certificate configuration for client authentication. Provide CA certificate,
 * client certificate, and private key for mutual TLS authentication.
 *
 * The CA certificate that signed the certificate of the Dremio server. Used when Verify SSL
 * is 'validate'.
 *
 * SSL Configuration details. Provide the CA certificate to validate the Informix server
 * certificate. Paste the PEM content directly or upload the certificate file.
 *
 * Consumer Config SSL Config. Configuration for enabling SSL for the Consumer Config
 * connection.
 *
 * Schema Registry SSL Config. Configuration for enabling SSL for the Schema Registry
 * connection.
 *
 * TLS/SSL configuration for secure NATS connections.
 *
 * SSL Configuration for Prefect API connection.
 *
 * SSL certificate configuration for validating the server certificate when fetching dbt
 * artifacts.
 *
 * OpenMetadata Client configured to validate SSL certificates.
 *
 * SSL Config
 */
export interface SSLConfigObject {
    /**
     * The CA certificate used for SSL validation.
     */
    caCertificate?: string;
    /**
     * The SSL certificate used for client authentication.
     */
    sslCertificate?: string;
    /**
     * The private key associated with the SSL certificate.
     */
    sslKey?: string;
    /**
     * SSL Certificates
     */
    certificates?: SSLCertificates;
    [property: string]: any;
}

/**
 * SSL Certificates
 *
 * SSL Certificates By Path
 *
 * SSL Certificates By Values
 */
export interface SSLCertificates {
    /**
     * CA Certificate Path
     */
    caCertPath?: string;
    /**
     * Client Certificate Path
     */
    clientCertPath?: string;
    /**
     * Private Key Path
     */
    privateKeyPath?: string;
    /**
     * CA Certificate Value
     */
    caCertValue?: string;
    /**
     * Client Certificate Value
     */
    clientCertValue?: string;
    /**
     * Private Key Value
     */
    privateKeyValue?: string;
    /**
     * Staging Directory Path
     */
    stagingDir?: string;
}

/**
 * An OpenMetadata service whose assets Purview describes.
 */
export interface TargetService {
    /**
     * Only when Purview names this source differently from the service's connection, for
     * example through a private endpoint or an alias. Copy it from the start of one of its
     * assets' fully qualified names in Purview, for example myserver.database.windows.net.
     */
    purviewServer?: string;
    /**
     * Name of the OpenMetadata service.
     */
    service: string;
}

/**
 * Client SSL/TLS settings.
 */
export enum SSLTLSSettings {
    DisableTLS = "disable-tls",
    IgnoreCertificate = "ignore-certificate",
    ValidateCertificate = "validate-certificate",
}

/**
 * Specifies the transaction mode for the connection
 */
export enum TransactionMode {
    ANSI = "ANSI",
    Default = "DEFAULT",
    Tera = "TERA",
}

/**
 * Type of token to use for authentication
 */
export enum TokenType {
    Personal = "personal",
    Workspace = "workspace",
}

/**
 * REST API Type
 *
 * REST API type
 *
 * Service Type
 *
 * Looker service type
 *
 * Metabase service type
 *
 * PowerBI service type
 *
 * PowerBIReportServer service type
 *
 * Redash service type
 *
 * Superset service type
 *
 * Tableau service type
 *
 * Mode service type
 *
 * Custom dashboard service type
 *
 * service type
 *
 * QuickSight service type
 *
 * Qlik sense service type
 *
 * Lightdash service type
 *
 * MicroStrategy service type
 *
 * Qlik Cloud service type
 *
 * Sigma service type
 *
 * ThoughtSpot service type
 *
 * Grafana service type
 *
 * Service type.
 *
 * SAP S/4HANA service type
 *
 * Custom database service type
 *
 * Kafka service type
 *
 * Redpanda service type
 *
 * Custom messaging service type
 *
 * Amundsen service type
 *
 * Metadata to Elastic Search type
 *
 * OpenMetadata service type
 *
 * Collibra service type
 *
 * Custom pipeline service type
 *
 * SAP BW/4HANA pipeline service type.
 *
 * Custom Ml model service type
 *
 * S3 service type
 *
 * ADLS service type
 *
 * Gcs service type
 *
 * Custom storage service type
 *
 * ElasticSearch Type
 *
 * ElasticSearch service type
 *
 * OpenSearch Type
 *
 * OpenSearch service type
 *
 * Custom search service type
 *
 * Solr Type
 *
 * Solr service type
 *
 * Apache Ranger service type
 *
 * Google Drive service type
 *
 * SharePoint service type
 *
 * SFTP service type
 *
 * Custom Drive service type
 *
 * Service type
 */
export enum AirflowConnectionType {
    Adls = "ADLS",
    Airbyte = "Airbyte",
    Airflow = "Airflow",
    Alation = "Alation",
    AlationSink = "AlationSink",
    Amundsen = "Amundsen",
    Athena = "Athena",
    Atlas = "Atlas",
    AzureSQL = "AzureSQL",
    BigQuery = "BigQuery",
    BigTable = "BigTable",
    BurstIQ = "BurstIQ",
    Cassandra = "Cassandra",
    Clickhouse = "Clickhouse",
    Clickzetta = "Clickzetta",
    Cloudberry = "Cloudberry",
    Cockroach = "Cockroach",
    Collibra = "Collibra",
    Couchbase = "Couchbase",
    CustomDashboard = "CustomDashboard",
    CustomDatabase = "CustomDatabase",
    CustomDrive = "CustomDrive",
    CustomMessaging = "CustomMessaging",
    CustomMlModel = "CustomMlModel",
    CustomPipeline = "CustomPipeline",
    CustomSearch = "CustomSearch",
    CustomStorage = "CustomStorage",
    DBTCloud = "DBTCloud",
    Dagster = "Dagster",
    Data360 = "Data360",
    Data360Pipeline = "Data360Pipeline",
    DataFactory = "DataFactory",
    Databend = "Databend",
    Databricks = "Databricks",
    DatabricksPipeline = "DatabricksPipeline",
    Datalake = "Datalake",
    Db2 = "Db2",
    DomoDashboard = "DomoDashboard",
    DomoDatabase = "DomoDatabase",
    DomoPipeline = "DomoPipeline",
    Doris = "Doris",
    Dremio = "Dremio",
    Druid = "Druid",
    DuckDB = "DuckDB",
    DynamoDB = "DynamoDB",
    ElasticSearch = "ElasticSearch",
    Epic = "Epic",
    Exasol = "Exasol",
    Fivetran = "Fivetran",
    Flink = "Flink",
    Gcs = "GCS",
    Glue = "Glue",
    GluePipeline = "GluePipeline",
    GoogleDrive = "GoogleDrive",
    Grafana = "Grafana",
    Greenplum = "Greenplum",
    Hex = "Hex",
    Hive = "Hive",
    Impala = "Impala",
    Informix = "Informix",
    Iomete = "Iomete",
    Kafka = "Kafka",
    KafkaConnect = "KafkaConnect",
    Kinesis = "Kinesis",
    KinesisFirehose = "KinesisFirehose",
    Lightdash = "Lightdash",
    Lobster = "Lobster",
    Looker = "Looker",
    MCP = "Mcp",
    MariaDB = "MariaDB",
    Matillion = "Matillion",
    Metabase = "Metabase",
    MetadataES = "MetadataES",
    MicroStrategy = "MicroStrategy",
    MicrosoftAccess = "MicrosoftAccess",
    MicrosoftFabric = "MicrosoftFabric",
    MicrosoftFabricPipeline = "MicrosoftFabricPipeline",
    Mlflow = "Mlflow",
    Mode = "Mode",
    MongoDB = "MongoDB",
    Mssql = "Mssql",
    Mulesoft = "Mulesoft",
    Mysql = "Mysql",
    Nats = "Nats",
    Neo4J = "Neo4j",
    Nifi = "Nifi",
    Omni = "Omni",
    OpenLineage = "OpenLineage",
    OpenMetadata = "OpenMetadata",
    OpenSearch = "OpenSearch",
    Oracle = "Oracle",
    PinotDB = "PinotDB",
    Postgres = "Postgres",
    PowerBI = "PowerBI",
    PowerBIReportServer = "PowerBIReportServer",
    Prefect = "Prefect",
    Presto = "Presto",
    PubSub = "PubSub",
    Purview = "Purview",
    QlikCloud = "QlikCloud",
    QlikSense = "QlikSense",
    QuestDB = "QuestDB",
    QuickSight = "QuickSight",
    REST = "Rest",
    Ranger = "Ranger",
    Redash = "Redash",
    Redpanda = "Redpanda",
    Redshift = "Redshift",
    Rill = "Rill",
    S3 = "S3",
    SAS = "SAS",
    SFTP = "Sftp",
    SQLite = "SQLite",
    SageMaker = "SageMaker",
    Salesforce = "Salesforce",
    SapBw4Hana = "SapBw4Hana",
    SapBw4HanaPipeline = "SapBw4HanaPipeline",
    SapERP = "SapErp",
    SapHana = "SapHana",
    SapS4Hana = "SapS4Hana",
    SapS4HanaApplication = "SapS4HanaApplication",
    SapSuccessFactors = "SapSuccessFactors",
    ServiceNow = "ServiceNow",
    SharePoint = "SharePoint",
    Sigma = "Sigma",
    SingleStore = "SingleStore",
    Sklearn = "Sklearn",
    Snowflake = "Snowflake",
    Snowplow = "Snowplow",
    Solr = "Solr",
    Spark = "Spark",
    Spline = "Spline",
    Ssas = "SSAS",
    Ssis = "SSIS",
    Ssrs = "Ssrs",
    StarRocks = "StarRocks",
    Stitch = "Stitch",
    Superset = "Superset",
    Synapse = "Synapse",
    Tableau = "Tableau",
    TableauPipeline = "TableauPipeline",
    Teradata = "Teradata",
    ThoughtSpot = "ThoughtSpot",
    Timescale = "Timescale",
    Trino = "Trino",
    UnityCatalog = "UnityCatalog",
    VertexAI = "VertexAI",
    Vertica = "Vertica",
    Wherescape = "Wherescape",
}

/**
 * BigQuery daily shard grouping. Omitted configuration remains disabled.
 *
 * Group native daily shard tables into stable logical families.
 */
export interface BigQueryShardedTables {
    /**
     * Group BigQuery daily shards into a stable logical table using the newest shard for
     * columns and execution.
     */
    enabled?: boolean;
}

/**
 * Global manifest source. When configured, entries here take precedence over any
 * bucket-level openmetadata.json and over defaultManifest for buckets whose containerName
 * matches.
 *
 * No manifest file available. Ingestion would look for bucket-level metadata file instead
 *
 * Storage Metadata Manifest file path config.
 *
 * Storage Metadata Manifest file HTTP path config.
 *
 * Storage Metadata Manifest file S3 path config.
 *
 * Storage Metadata Manifest file ADLS path config.
 *
 * Storage Metadata Manifest file GCS path config.
 */
export interface StorageMetadataConfigurationSource {
    /**
     * Storage Metadata manifest file path to extract locations to ingest from.
     */
    manifestFilePath?: string;
    /**
     * Storage Metadata manifest http file path to extract locations to ingest from.
     */
    manifestHttpPath?: string;
    prefixConfig?:     StorageMetadataBucketDetails;
    securityConfig?:   DbtSecurityConfigClass;
}

/**
 * Details of the bucket where the storage metadata manifest file is stored
 */
export interface StorageMetadataBucketDetails {
    /**
     * Name of the top level container where the storage metadata file is stored
     */
    containerName: string;
    /**
     * Path of the folder where the storage metadata file is stored. If the file is at the root,
     * you can keep it empty.
     */
    objectPrefix?: string;
}

/**
 * Pipeline type
 *
 * Database Source Config Metadata Pipeline type
 *
 * Database Source Config Usage Pipeline type
 *
 * Dashboard Source Config Metadata Pipeline type
 *
 * Messaging Source Config Metadata Pipeline type
 *
 * Messaging Service Auto Classification Pipeline type
 *
 * Profiler Source Config Pipeline type
 *
 * Pipeline Source Config Metadata Pipeline type
 *
 * MlModel Source Config Metadata Pipeline type
 *
 * Object Store Source Config Metadata Pipeline type
 *
 * Storage Service Auto Classification Pipeline type
 *
 * Drive Source Config Metadata Pipeline type
 *
 * Search Source Config Metadata Pipeline type
 *
 * DBT Config Pipeline type
 *
 * Pipeline Source Config For Application Pipeline type. Nothing is required.
 *
 * Api Source Config Metadata Pipeline type
 *
 * Reverse Ingestion Config Pipeline type
 *
 * MCP Source Config Metadata Pipeline type
 *
 * Policy Agent Pipeline type
 */
export enum ConfigType {
    APIMetadata = "ApiMetadata",
    Application = "Application",
    AutoClassification = "AutoClassification",
    DashboardMetadata = "DashboardMetadata",
    DataInsight = "dataInsight",
    DatabaseLineage = "DatabaseLineage",
    DatabaseMetadata = "DatabaseMetadata",
    DatabaseUsage = "DatabaseUsage",
    Dbt = "DBT",
    DriveMetadata = "DriveMetadata",
    MCPMetadata = "McpMetadata",
    MessagingMetadata = "MessagingMetadata",
    MetadataToElasticSearch = "MetadataToElasticSearch",
    MlModelMetadata = "MlModelMetadata",
    PipelineMetadata = "PipelineMetadata",
    PolicyAgent = "PolicyAgent",
    Profiler = "Profiler",
    ReverseIngestion = "ReverseIngestion",
    SearchMetadata = "SearchMetadata",
    StorageMetadata = "StorageMetadata",
    TestSuite = "TestSuite",
}
