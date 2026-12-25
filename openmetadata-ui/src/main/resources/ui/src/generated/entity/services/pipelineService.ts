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
 * This schema defines the Pipeline Service entity, such as Airflow and Prefect.
 */
export interface PipelineService {
    /**
     * Change that lead to this version of the entity.
     */
    changeDescription?: ChangeDescription;
    connection?:        PipelineConnection;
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
     * Description of a pipeline service instance.
     */
    description?: string;
    /**
     * Display Name that identifies this pipeline service. It could be title or label from the
     * source services.
     */
    displayName?: string;
    /**
     * Domains the Pipeline service belongs to.
     */
    domains?: EntityReference[];
    /**
     * Status of the entity.
     */
    entityStatus?: EntityStatus;
    /**
     * Followers of this entity.
     */
    followers?: EntityReference[];
    /**
     * FullyQualifiedName same as `name`.
     */
    fullyQualifiedName?: string;
    /**
     * Link to the resource corresponding to this pipeline service.
     */
    href?: string;
    /**
     * Unique identifier of this pipeline service instance.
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
     * The ingestion agent responsible for executing the ingestion pipeline.
     */
    ingestionRunner?: EntityReference;
    /**
     * Name that identifies this pipeline service.
     */
    name: string;
    /**
     * Owners of this pipeline service.
     */
    owners?: EntityReference[];
    /**
     * References to pipelines deployed for this pipeline service to extract metadata
     */
    pipelines?: EntityReference[];
    /**
     * Deployment attributes of this service: environment, region and deployment. Set once here
     * rather than tagged onto every asset this service ingests.
     */
    serviceAttributes?: ServiceAttributes;
    /**
     * Type of pipeline service such as Airflow or Prefect...
     */
    serviceType: PipelineServiceType;
    style?:      Style;
    /**
     * Tags for this Pipeline Service.
     */
    tags?: TagLabel[];
    /**
     * Last test connection results for this service
     */
    testConnectionResult?: TestConnectionResult;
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
 * Pipeline Connection.
 */
export interface PipelineConnection {
    config?: any[] | boolean | number | null | AirflowConnectionObject | string;
}

/**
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
 * Databricks Connection Config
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
 * or an Azure Blob container, or from a Lobster database, which also holds the run history.
 */
export interface AirflowConnectionObject {
    /**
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
    connection?: AirflowConnectionClass | string;
    /**
     * Pipeline Service Management/UI URI.
     *
     * Pipeline Service Management/UI URL.
     *
     * Host and port of the Databricks service.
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
     * Host and port of the SAP HANA instance underlying BW/4HANA, e.g. hana-host:30015.
     *
     * Tableau Server URL.
     *
     * Base URL of the Lobster_data web interface, used to link each pipeline to its profile.
     * The exports only contain the server's local address, so no link is created without this
     * value.
     */
    hostPort?: string;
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
     * Spark metadata is pushed by the Spark Agent; pull-based metadata extraction is not
     * supported.
     */
    supportsMetadataExtraction?: boolean;
    /**
     * Service Type
     *
     * Custom pipeline service type
     */
    type?: PipelineServiceType;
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
    awsConfig?:         AWSCredentials;
    /**
     * Name of the Kafka Messaging Service associated with this Firehose Pipeline Service. e.g.
     * local_kafka
     *
     * Name of the Kafka Messaging Service associated with this KafkaConnect Pipeline Service.
     * e.g. local_kafka
     */
    messagingServiceName?: string;
    /**
     * Airbyte API version.
     *
     * Tableau API version. If not provided, the version will be used from the tableau server.
     */
    apiVersion?: string;
    /**
     * Choose between Basic authentication (for self-hosted) or OAuth 2.0 client credentials
     * (for Airbyte Cloud)
     */
    auth?: PurpleAuthentication;
    /**
     * Fivetran API Key.
     *
     * API Key for Snowplow Console API
     */
    apiKey?: string;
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
     * SSL Configuration for Prefect API connection.
     */
    sslConfig?: Config;
    /**
     * Client SSL verification. Make sure to configure the SSLConfig if enabled.
     *
     * Boolean marking if we need to verify the SSL certs for KafkaConnect REST API. True by
     * default.
     */
    verifySSL?: boolean | VerifySSL;
    /**
     * URL to the Dagster instance
     *
     * DBT cloud Access URL.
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
     * To Connect to Dagster Cloud
     *
     * Generated Token to connect to DBTCloud.
     *
     * Token to connect to Stitch api doc
     */
    token?: string;
    /**
     * We support username/password or client certificate authentication
     */
    nifiConfig?: NifiCredentialsConfiguration;
    /**
     * Access token to connect to DOMO
     */
    accessToken?: string;
    /**
     * API Host to connect to DOMO instance
     */
    apiHost?: string;
    /**
     * Client ID for DOMO
     *
     * Azure Application (client) ID for Service Principal authentication.
     */
    clientId?: string;
    /**
     * URL of your Domo instance, e.g., https://openmetadata.domo.com
     */
    instanceDomain?: string;
    /**
     * Secret token to connect to DOMO
     */
    secretToken?:       string;
    connectionOptions?: { [key: string]: string };
    /**
     * Source Python Class Name to instantiated by the ingestion workflow
     */
    sourcePythonClass?: string;
    /**
     * Choose between different authentication types for Databricks.
     *
     * Choose between Prefect Cloud or a self-hosted Prefect Server.
     *
     * Types of methods used to authenticate to the tableau instance
     */
    authType?:            Authentication;
    connectionArguments?: { [key: string]: any };
    /**
     * Connection timeout in seconds.
     */
    connectionTimeout?: number;
    /**
     * Databricks compute resources URL.
     */
    httpPath?: string;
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
     * Available sources to fetch metadata.
     */
    configSource?: AzureCredentials;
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
     * Snowplow BDP Organization ID
     *
     * Anypoint Platform Organization ID. If not provided, the connector will use the user's
     * default organization.
     */
    organizationId?: string;
    /**
     * Choose between Connected App (OAuth 2.0) or Basic Authentication.
     */
    authentication?: FluffyAuthentication;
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
     * Azure Active Directory authority URI. Defaults to https://login.microsoftonline.com/
     */
    authorityUri?: string;
    /**
     * Azure Application client secret for Service Principal authentication.
     */
    clientSecret?: string;
    /**
     * Azure Directory (tenant) ID for Service Principal authentication.
     */
    tenantId?: string;
    /**
     * The Microsoft Fabric workspace ID where the pipelines are located.
     */
    workspaceId?: string;
    /**
     * Consumer key provided when you setup your Salesforce connected app
     */
    consumerKey?: string;
    /**
     * Consumer secret provided when you setup your Salesforce connected app
     */
    consumerSecret?: string;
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
     * Pagination limit used when fetching Data 360 objects. The default value is 10, and the
     * valid range is 1-200
     */
    paginationLimit?: number;
    /**
     * API version of the Salesforce instance
     */
    salesforceApiVersion?: string;
    /**
     * Your org's My Domain, without `.salesforce.com`, e.g. `mycompany.my` for
     * `mycompany.my.salesforce.com`. The client-credentials flow works only on My Domain:
     * Salesforce rejects `login` and `test`.
     */
    salesforceDomain?: string;
    /**
     * JSON object mapping a Data 360 connector or data source name to the OpenMetadata service
     * that holds it, used to resolve the upstream entity of a Data Stream. Example:
     * {"S3_Connector": "my-s3-service"}
     */
    serviceMapping?: string;
    /**
     * Supports Lineage Extraction.
     */
    supportsLineageExtraction?: boolean;
    /**
     * Supports Usage Extraction.
     */
    supportsUsageExtraction?: boolean;
    /**
     * Schema name in HANA where BW/4HANA ABAP metadata tables reside (e.g. SAPHANADB). Check
     * your system with: SELECT SCHEMA_NAME FROM SYS.TABLES WHERE TABLE_NAME = 'RSOADSO'.
     */
    abapSchema?: string;
    /**
     * Password for the HANA database user.
     */
    password?: string;
    /**
     * HANA database username with access to BW metadata tables.
     */
    username?: string;
    /**
     * Ingest the extract refresh tasks of published data sources and workbooks as pipelines,
     * with their refresh jobs as pipeline status. Reading refresh job history requires a site
     * administrator.
     */
    includeExtractRefreshes?: boolean;
    /**
     * Tableau Site Name.
     */
    siteName?: string;
    /**
     * JSON object mapping a Lobster database alias to the OpenMetadata database service, or
     * service.database, that holds its tables. A profile's input SQL is then looked up there;
     * an alias that is not listed, or not found, is searched in every
     * lineageInformation.dbServiceNames service. Alias names match in any case. Example:
     * {"erp_alias": "erp_mssql.ERP"}
     */
    databaseAliasMap?: string;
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
 * Choose between Basic authentication (for self-hosted) or OAuth 2.0 client credentials
 * (for Airbyte Cloud)
 *
 * Username and password authentication
 *
 * OAuth 2.0 client credentials authentication for Airbyte Cloud
 */
export interface PurpleAuthentication {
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
 * Choose between Prefect Cloud or a self-hosted Prefect Server.
 *
 * Authentication configuration for Prefect Cloud.
 *
 * Authentication configuration for a self-hosted Prefect Server. Leave Basic Auth String
 * empty if the server has no auth enabled.
 *
 * Types of methods used to authenticate to the tableau instance
 *
 * Basic Auth Credentials
 *
 * Access Token Auth Credentials
 *
 * Tableau connected app (direct trust) credentials. OpenMetadata signs a short-lived JWT
 * with the secret and signs in as the given Tableau user.
 */
export interface Authentication {
    /**
     * Generated Personal Access Token for Databricks workspace authentication. This token is
     * created from User Settings -> Developer -> Access Tokens in your Databricks workspace.
     */
    token?: string;
    /**
     * Service Principal Application ID created in your Databricks Account Console for OAuth
     * Machine-to-Machine authentication.
     *
     * Client ID of the Tableau connected app.
     */
    clientId?: string;
    /**
     * OAuth Secret generated for the Service Principal in Databricks Account Console. Used for
     * secure OAuth2 authentication.
     */
    clientSecret?: string;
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
    /**
     * Prefect Cloud Account ID. Found in the URL: app.prefect.cloud/account/{accountId}.
     */
    accountId?: string;
    /**
     * Prefect Cloud API key for authentication.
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
     * Password to access the service.
     */
    password?: string;
    /**
     * Username to access the service.
     *
     * Tableau user to sign in as; ingestion runs with this user's permissions. On Tableau Cloud
     * this is the user's email address.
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
     * ID of the connected app secret.
     */
    secretId?: string;
    /**
     * Value of the connected app secret.
     */
    secretValue?: string;
}

/**
 * Choose between Connected App (OAuth 2.0) or Basic Authentication.
 *
 * Basic Auth Credentials
 *
 * OAuth 2.0 client credentials authentication for Airbyte Cloud
 */
export interface FluffyAuthentication {
    /**
     * Password to access the service.
     */
    password?: string;
    /**
     * Username to access the service.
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
 * AWS credentials for generating MWAA CLI token.
 *
 * AWS credentials configs.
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
    sslConfig?: Config;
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
    authType?: AuthenticationType;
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
    tlsConfig?: Config;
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
export interface AuthenticationType {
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
 * SASL security mechanism
 *
 * SASL Mechanism consumer config property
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
 */
export enum KafkaSecurityProtocol {
    Plaintext = "PLAINTEXT",
    SSL = "SSL",
    SaslPlaintext = "SASL_PLAINTEXT",
    SaslSSL = "SASL_SSL",
}

/**
 * SSL Configuration details.
 *
 * Client SSL configuration
 *
 * SSL/TLS certificate configuration for client authentication. Provide CA certificate,
 * client certificate, and private key for mutual TLS authentication.
 *
 * TLS/SSL configuration for secure NATS connections.
 *
 * SSL Configuration for Prefect API connection.
 *
 * OpenMetadata Client configured to validate SSL certificates.
 */
export interface Config {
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
 * Cloud provider where Snowplow is deployed
 */
export enum CloudProvider {
    Aws = "AWS",
    Azure = "Azure",
    Gcp = "GCP",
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
 * Choose between database connection or REST API connection to fetch metadata from
 * Airflow.
 *
 * Airflow REST API Connection Config for connecting via REST API.
 *
 * Lineage Backend Connection Config
 *
 * Mysql Database Connection Config
 *
 * Postgres Database Connection Config
 *
 * SQLite Database Connection Config
 *
 * Matillion Auth Configuration
 *
 * Matillion ETL Auth Config.
 *
 * Matillion Data Productivity Cloud Auth Config.
 *
 * S3 Connection.
 *
 * ADLS Connection.
 *
 * Mssql Database Connection Config
 *
 * Optional. Underlying SSISDB connection. When omitted, the connector runs in file-only
 * mode and run history is not extracted.
 */
export interface AirflowConnectionClass {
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
     * Service Type
     */
    type?: AirflowConnectionType;
    /**
     * Whether to verify SSL certificates when connecting to the Airflow API.
     */
    verifySSL?: boolean;
    /**
     * Regex exclude pipelines.
     */
    pipelineFilterPattern?: FilterPattern;
    /**
     * Choose Auth Config Type.
     */
    authType?:            AuthConfigurationType;
    connectionArguments?: { [key: string]: any };
    connectionOptions?:   { [key: string]: string };
    /**
     * Regex to only include/exclude databases that matches the pattern.
     */
    databaseFilterPattern?: FilterPattern;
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
     * Host and port of the MySQL service. For GCP CloudSQL, use the instance connection name in
     * the format 'project_id:region:instance_name'.
     *
     * Host and port of the source service.
     *
     * Host and port of the SQLite service. Blank for in-memory database.
     *
     * Matillion Host
     *
     * Host and port of the MSSQL service.
     */
    hostPort?: string;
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
     * Regex to only include/exclude schemas that matches the pattern.
     */
    schemaFilterPattern?: FilterPattern;
    /**
     * SQLAlchemy driver scheme options.
     */
    scheme?: AirflowConnectionScheme;
    /**
     * SSL Configuration details.
     *
     * SSL/TLS certificate configuration for client authentication. Provide CA certificate,
     * client certificate, and private key for mutual TLS authentication.
     */
    sslConfig?: Config;
    /**
     * Regex to only include/exclude stored procedures that matches the pattern.
     */
    storedProcedureFilterPattern?: FilterPattern;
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
     * Username to connect to MySQL. This user should have privileges to read all the metadata
     * in Mysql.
     *
     * Username to connect to Postgres. This user should have privileges to read all the
     * metadata in Postgres.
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
     * Use slow logs to extract lineage.
     */
    useSlowLogs?: boolean;
    /**
     * Custom OpenMetadata Classification name for Postgres policy tags.
     */
    classificationName?: string;
    /**
     * Initial database to connect to. Metadata reading is restricted to this database unless
     * Ingest All Databases is enabled, in which case this database is used as the entry point
     * to discover and scan all databases.
     *
     * Database of the data source. This is optional parameter, if you would like to restrict
     * the metadata reading to a single database. When left blank, OpenMetadata Ingestion
     * attempts to scan all the databases.
     */
    database?: string;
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
    queryStatementSource?:           string;
    sslMode?:                        SSLMode;
    supportsAutoPartitionDetection?: boolean;
    supportsDatabase?:               boolean;
    /**
     * How to run the SQLite database. :memory: by default.
     */
    databaseMode?: string;
    /**
     * Password to connect to SQLite. Blank for in-memory database.
     *
     * Password to connect to the Matillion.
     *
     * Password to connect to MSSQL.
     */
    password?:                      string;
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
    region?:    Region;
    awsConfig?: AWSCredentials;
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
    credentials?: GCPCredentials;
    /**
     * MWAA credentials and environment configuration.
     */
    mwaaConfig?: MWAAConfiguration;
}

/**
 * GCP credentials configuration.
 *
 * GCP credentials configs.
 *
 * GCP credentials to use. If not provided, Application Default Credentials will be used.
 */
export interface GCPCredentials {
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
 * IAM Auth Database Connection Config
 *
 * Azure Database Connection Config
 *
 * GCP CloudSQL Database Connection Config. Uses the Google Cloud SQL Python Connector.
 */
export interface AuthConfigurationType {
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
    gcpConfig?: GCPCredentials;
}

/**
 * Regex exclude pipelines.
 *
 * Regex to only fetch entities that matches the pattern.
 *
 * Regex to only include/exclude databases that matches the pattern.
 *
 * Regex to only include/exclude schemas that matches the pattern.
 *
 * Regex to only include/exclude stored procedures that matches the pattern.
 *
 * Regex to only include/exclude tables that matches the pattern.
 *
 * Regex to only fetch containers that matches the pattern.
 *
 * Regex to filter MuleSoft applications by name.
 *
 * Regex to only include/exclude pipelines that matches the pattern.
 *
 * Regex to only include/exclude Process Chains that match the pattern.
 *
 * Regex exclude or include pipelines that match the pattern.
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
 * Matillion DPC region. Determines the API base URL.
 */
export enum Region {
    Eu1 = "eu1",
    Us1 = "us1",
}

/**
 * SQLAlchemy driver scheme options.
 */
export enum AirflowConnectionScheme {
    MssqlPymssql = "mssql+pymssql",
    MssqlPyodbc = "mssql+pyodbc",
    MssqlPytds = "mssql+pytds",
    MysqlPymysql = "mysql+pymysql",
    PgspiderPsycopg2 = "pgspider+psycopg2",
    PostgresqlPsycopg2 = "postgresql+psycopg2",
    SqlitePysqlite = "sqlite+pysqlite",
}

/**
 * SSL Mode to connect to database.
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
export enum AirflowConnectionType {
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
    scheme?: DatabaseConnectionScheme;
    /**
     * SSL/TLS certificate configuration for client authentication. Provide CA certificate,
     * client certificate, and private key for mutual TLS authentication.
     */
    sslConfig?: Config;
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
export enum DatabaseConnectionScheme {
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
    type?: PurpleType;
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
export enum PurpleType {
    Adls = "ADLS",
    S3 = "S3",
}

/**
 * Service Type
 *
 * Service type.
 *
 * Custom pipeline service type
 *
 * SAP BW/4HANA pipeline service type.
 *
 * Type of pipeline service such as Airflow or Prefect...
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
    Lobster = "Lobster",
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
 * Client SSL verification. Make sure to configure the SSLConfig if enabled.
 */
export enum VerifySSL {
    Ignore = "ignore",
    NoSSL = "no-ssl",
    Validate = "validate",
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
 * The ingestion agent responsible for executing the ingestion pipeline.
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
 * Status of the entity.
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
 * Deployment attributes of this service: environment, region and deployment. Set once here
 * rather than tagged onto every asset this service ingests.
 *
 * Deployment attributes of a service, set once on the service rather than tagged onto each
 * asset it ingests. Policy conditions can match on them to control who sees a service's
 * assets.
 */
export interface ServiceAttributes {
    /**
     * Deployment or cluster identifier the source system belongs to, for example
     * `prod-cluster-01`.
     */
    deployment?:  string;
    environment?: Environment;
    /**
     * Geographic region the source system is hosted in, for example `us-east-1` or
     * `europe-west2`.
     */
    region?: string;
}

/**
 * Environment the source system runs in. A closed set so policies and filters can rely on
 * it; use tags on the service for anything outside it.
 */
export enum Environment {
    Development = "Development",
    Other = "Other",
    Production = "Production",
    QA = "QA",
    Sandbox = "Sandbox",
    Staging = "Staging",
    UAT = "UAT",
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
 * Last test connection results for this service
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
