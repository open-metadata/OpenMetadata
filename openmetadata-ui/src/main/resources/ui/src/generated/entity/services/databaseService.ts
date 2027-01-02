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
 * This schema defines the `Database Service` is a service such as MySQL, BigQuery,
 * Redshift, Postgres, or Snowflake. Alternative terms such as Database Cluster, Database
 * Server instance are also used for database service.
 */
export interface DatabaseService {
    /**
     * Change that lead to this version of the entity.
     */
    changeDescription?: ChangeDescription;
    connection?:        DatabaseConnection;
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
     * Description of a database service instance.
     */
    description?: string;
    /**
     * Display Name that identifies this database service.
     */
    displayName?: string;
    /**
     * Domains the Database service belongs to.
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
     * Link to the resource corresponding to this database service.
     */
    href?: string;
    /**
     * Unique identifier of this database service instance.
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
     * Name that identifies this database service.
     */
    name: string;
    /**
     * Owners of this database service.
     */
    owners?: EntityReference[];
    /**
     * References to pipelines deployed for this database service to extract metadata, usage,
     * lineage etc..
     */
    pipelines?: EntityReference[];
    /**
     * Deployment attributes of this service: environment, region and deployment. Set once here
     * rather than tagged onto every asset this service ingests.
     */
    serviceAttributes?: ServiceAttributes;
    /**
     * Type of database service such as MySQL, BigQuery, Snowflake, Redshift, Postgres...
     */
    serviceType: DatabaseServiceType;
    style?:      Style;
    /**
     * Tags for this Database Service.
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
 * Database Connection.
 */
export interface DatabaseConnection {
    config?: Connection;
}

/**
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
 */
export interface Connection {
    /**
     * Billing Project ID
     */
    billingProjectId?:    string;
    connectionArguments?: { [key: string]: any };
    /**
     * Additional options appended to the Databend SQLAlchemy connection URL. For a non-TLS HTTP
     * endpoint, such as the default self-hosted port 8000, set sslmode to disable. For a TLS
     * endpoint, set sslmode to enable.
     */
    connectionOptions?: { [key: string]: string };
    /**
     * Cost per TiB for BigQuery usage
     */
    costPerTB?: number;
    /**
     * GCP Credentials
     */
    credentials?: GCPCredentials;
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
     * Base URL of the SAP S/4HANA instance (e.g. https://s4hana.example.com).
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
     */
    hostPort?: string;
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
    scheme?: ConfigScheme;
    /**
     * Regex to only include/exclude stored procedures that matches the pattern.
     */
    storedProcedureFilterPattern?:          FilterPattern;
    supportsAutoPartitionDetection?:        boolean;
    supportsDatabase?:                      boolean;
    supportsDataDiff?:                      boolean;
    supportsDBTExtraction?:                 boolean;
    supportsIncrementalMetadataExtraction?: boolean;
    /**
     * Supports Lineage Extraction.
     */
    supportsLineageExtraction?:  boolean;
    supportsMetadataExtraction?: boolean;
    supportsProfiler?:           boolean;
    supportsQueryComment?:       boolean;
    supportsSystemProfile?:      boolean;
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
     * Service Type
     *
     * Custom database service type
     */
    type?: ConfigType;
    /**
     * BigQuery location used for usage and profiler system metrics. Enter a multi-region such
     * as `us` or `eu`, or the name of a single region.
     */
    usageLocation?: string;
    awsConfig?:     AWSCredentials;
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
     * Database to work on: the name of the database file's database or the alias of an attached
     * catalog. This is optional parameter, if you would like to restrict the metadata reading
     * to a single database. When left blank, OpenMetadata Ingestion attempts to scan the
     * database file and every attached catalog.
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
     */
    password?: string;
    /**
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
     */
    username?: string;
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
     * Choose Basic Auth (username/password) for on-premise or OAuth 2.0 Client Credentials for
     * SAP S/4HANA Cloud.
     *
     * Choose between Dremio Cloud (SaaS) or Dremio Software (self-hosted) authentication.
     *
     * Credential the service principal uses to obtain Microsoft Entra ID access tokens for the
     * Fabric SQL endpoint.
     *
     * Password authentication for Cloudberry.
     */
    authType?: AuthenticationType | NoConfigAuthenticationTypes;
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
     */
    connectionTimeout?: number;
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
     * SSL Configuration details for DB2 connection. Provide CA certificate for server
     * validation, and optionally client certificate and key for mutual TLS authentication.
     *
     * SSL Configuration details.
     *
     * SSL/TLS certificate configuration for client authentication. Provide CA certificate,
     * client certificate, and private key for mutual TLS authentication.
     *
     * SSL Configuration details. Provide the CA certificate to validate the Informix server
     * certificate. Paste the PEM content directly or upload the certificate file.
     */
    sslConfig?: Config;
    /**
     * SSL Mode to connect to Informix. Use 'disable' for no SSL, 'require' for encrypted SSL
     * without certificate verification, or 'verify-ca' to validate the server certificate
     * against the provided CA certificate.
     */
    sslMode?:                       SSLMode;
    supportsViewLineageExtraction?: boolean;
    /**
     * Catalogs to ATTACH to the connection: other DuckDB files or Iceberg REST catalogs. Each
     * one is ingested as its own database, named after its alias. With attached catalogs, a
     * Database File Path of `:memory:` is not ingested.
     */
    attachedCatalogs?: AttachedCatalog[];
    /**
     * Path to the DuckDB database file, as seen from the machine running the ingestion.
     * OpenMetadata opens the file in read-only mode.
     */
    databaseFilePath?: string;
    /**
     * Authentication mode to connect to hive.
     */
    auth?: AuthEnum;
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
     * Choose between local file system path (object) or S3 bucket location (object) for Access
     * database files.
     *
     * Choose between Database connection or HDB User Store connection.
     */
    connection?: AccessDatabaseLocationLocalPathOrS3;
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
     * SAP SuccessFactors OData API version.
     */
    apiVersion?: string;
    /**
     * SAP SuccessFactors OData API base URL. For example: https://api4.successfactors.com
     */
    baseUrl?: string;
    /**
     * OAuth2 Client ID. Required when authType is OAuth2Credentials.
     *
     * Client ID for DOMO
     *
     * Azure Application (client) ID for service principal authentication.
     *
     * Azure Application (client) ID for Service Principal authentication.
     */
    clientId?: string;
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
     * Client SSL verification.
     */
    verifySSL?: VerifySSL;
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
     * Access token to connect to DOMO
     */
    accessToken?: string;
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
     */
    secretToken?: string;
    /**
     * Source Python Class Name to instantiated by the ingestion workflow
     */
    sourcePythonClass?: string;
    /**
     * SAP client number (Mandant), typically a 3-digit string (e.g. '100').
     */
    clientNumber?: string;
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
     * API key to authenticate with the SAP ERP APIs.
     */
    apiKey?: string;
    /**
     * Pagination limit used while querying the SAP ERP API for fetching the entities
     *
     * Pagination limit used when fetching Data 360 objects. The default value is 10, and the
     * valid range is 1-100
     */
    paginationLimit?: number;
    /**
     * Azure Application client secret for service principal authentication.
     */
    clientSecret?: string;
    /**
     * Azure Directory (tenant) ID for service principal authentication.
     *
     * Azure Directory (tenant) ID for Service Principal authentication.
     */
    tenantId?: string;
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
    [property: string]: any;
}

/**
 * A catalog to ATTACH to the DuckDB connection. OpenMetadata attaches it read-only and
 * ingests it as a database named after its alias.
 */
export interface AttachedCatalog {
    /**
     * Name the catalog is attached under. It becomes the name of the database in OpenMetadata.
     */
    alias: string;
    /**
     * DuckDB for another DuckDB database file, Iceberg for an Iceberg REST catalog.
     */
    catalogType?: AttachedCatalogType;
    /**
     * URL of the Iceberg REST catalog. Required for the Iceberg type.
     */
    endpoint?: string;
    /**
     * OAuth2 client ID for the Iceberg REST catalog. Leave blank for a catalog that needs no
     * authorization.
     */
    oauth2ClientId?: string;
    /**
     * OAuth2 client secret for the Iceberg REST catalog.
     */
    oauth2ClientSecret?: string;
    /**
     * Scope requested with the token.
     */
    oauth2Scope?: string;
    /**
     * Token endpoint the client credentials are exchanged at.
     */
    oauth2ServerUri?: string;
    /**
     * What to attach: the path of the DuckDB file as seen from the machine running the
     * ingestion, or the warehouse name of the Iceberg REST catalog.
     */
    path: string;
}

/**
 * DuckDB for another DuckDB database file, Iceberg for an Iceberg REST catalog.
 *
 * What kind of catalog is attached.
 */
export enum AttachedCatalogType {
    DuckDB = "DuckDB",
    Iceberg = "Iceberg",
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
 * Choose the ClickZetta authentication configuration.
 *
 * Choose Auth Config Type.
 *
 * Common Database Connection Config
 *
 * Password authentication for Cloudberry.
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
 * Choose Basic Auth (username/password) for on-premise or OAuth 2.0 Client Credentials for
 * SAP S/4HANA Cloud.
 *
 * Username and password credentials for SAP S/4HANA.
 *
 * OAuth 2.0 client credentials for SAP S/4HANA Cloud.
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
 */
export interface AuthenticationType {
    /**
     * Password to connect to source.
     *
     * Database user password. Leave empty if using IAM database authentication.
     *
     * Password to authenticate with SAP S/4HANA.
     *
     * Password for the Dremio Software user account.
     */
    password?: string;
    /**
     * Generated Personal Access Token for Databricks workspace authentication. This token is
     * created from User Settings -> Developer -> Access Tokens in your Databricks workspace.
     */
    token?: string;
    /**
     * Service Principal Application ID created in your Databricks Account Console for OAuth
     * Machine-to-Machine authentication.
     *
     * OAuth 2.0 client ID registered in SAP.
     */
    clientId?: string;
    /**
     * OAuth Secret generated for the Service Principal in Databricks Account Console. Used for
     * secure OAuth2 authentication.
     *
     * OAuth 2.0 client secret.
     *
     * Client secret value (not the secret ID) from the application's Certificates & secrets
     * page in Microsoft Entra ID.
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
    awsConfig?:     AWSCredentials;
    azureConfig?:   AzureCredentials;
    /**
     * Use GCP IAM for database authentication instead of a password.
     */
    enableIamAuth?: boolean;
    /**
     * GCP credentials to use. If not provided, Application Default Credentials will be used.
     */
    gcpConfig?: GCPCredentials;
    /**
     * JWT to connect to source.
     */
    jwt?: string;
    /**
     * Authentication type identifier.
     */
    authType?: AuthType;
    /**
     * Username to authenticate with SAP S/4HANA.
     *
     * Username for authenticating with Dremio Software. This user should have appropriate
     * permissions to access metadata.
     */
    username?: string;
    /**
     * OAuth 2.0 token endpoint URL (e.g. /sap/bc/security/oauth2/token).
     */
    tokenEndpoint?: string;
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
    sslConfig?: Config;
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
     */
    privateKey?: string;
    /**
     * Passphrase of an encrypted private key. Leave empty when the private key is not encrypted.
     */
    privateKeyPassphrase?: string;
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
 */
export interface AzureCredentials {
    /**
     * Account Name of your storage account
     */
    accountName?: string;
    /**
     * Your Service Principal App ID (Client ID)
     */
    clientId?: string;
    /**
     * Your Service Principal Password (Client Secret)
     */
    clientSecret?: string;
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
 * GCP Credentials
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
 * Dremio Cloud region where your organization is hosted. Choose 'US' for United States
 * region or 'EU' for European region.
 */
export enum CloudRegion {
    Eu = "EU",
    Us = "US",
}

/**
 * SSL Configuration details for DB2 connection. Provide CA certificate for server
 * validation, and optionally client certificate and key for mutual TLS authentication.
 *
 * Client SSL configuration
 *
 * SSL Configuration details.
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
 * Client SSL verification.
 *
 * Client SSL verification. Make sure to configure the SSLConfig if enabled.
 *
 * How the certificate of the Dremio server is checked when Host and Port is an https URL.
 * 'no-ssl' checks it against the trusted authorities of the system, 'ignore' does not check
 * it (self-signed certificate), 'validate' checks it against the CA Certificate of the SSL
 * Config.
 */
export enum VerifySSL {
    Ignore = "ignore",
    NoSSL = "no-ssl",
    Validate = "validate",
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

export interface AuthenticationModeObject {
    /**
     * Authentication from Connection String for AzureSQL.
     *
     * Authentication from Connection String for Azure Synapse.
     */
    authentication?: Authentication;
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
export enum Authentication {
    ActiveDirectoryIntegrated = "ActiveDirectoryIntegrated",
    ActiveDirectoryPassword = "ActiveDirectoryPassword",
    ActiveDirectoryServicePrincipal = "ActiveDirectoryServicePrincipal",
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
 */
export interface DataLakeConfigurationSource {
    securityConfig?: Credentials;
}

/**
 * Azure Cloud Credentials
 *
 * GCP Credentials
 *
 * GCP credentials configs.
 *
 * GCP credentials to use. If not provided, Application Default Credentials will be used.
 *
 * AWS credentials configs.
 */
export interface Credentials {
    /**
     * Account Name of your storage account
     */
    accountName?: string;
    /**
     * Your Service Principal App ID (Client ID)
     */
    clientId?: string;
    /**
     * Your Service Principal Password (Client Secret)
     */
    clientSecret?: string;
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
 */
export interface AccessDatabaseLocationLocalPathOrS3 {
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
    type?: S3Type;
    /**
     * Database of the data source.
     */
    database?: string;
    /**
     * Database Schema of the data source. This is an optional parameter, if you would like to
     * restrict the metadata reading to a single schema. When left blank, OpenMetadata Ingestion
     * attempts to scan all the schemas.
     */
    databaseSchema?: string;
    /**
     * Host and port of the Hana service.
     */
    hostPort?: string;
    /**
     * Password to connect to Hana.
     */
    password?: string;
    /**
     * Username to connect to Hana. This user should have privileges to read all the metadata.
     */
    username?: string;
    /**
     * HDB Store User Key generated from the command `hdbuserstore SET <KEY> <host:port>
     * <USERNAME> <PASSWORD>`
     */
    userKey?: string;
}

/**
 * Regex to only include/exclude databases that matches the pattern.
 *
 * Regex to only fetch entities that matches the pattern.
 *
 * Regex to only include/exclude schemas that matches the pattern.
 *
 * Regex to only include/exclude stored procedures that matches the pattern.
 *
 * Regex to only include/exclude tables that matches the pattern.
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
 * Regex to only fetch containers that matches the pattern.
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
 * Service Type
 *
 * S3 service type
 */
export enum S3Type {
    S3 = "S3",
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
    sslConfig?: Config;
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
    gcpConfig?: GCPCredentials;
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
 */
export enum HiveMetastoreConnectionDetailsType {
    Mysql = "Mysql",
    Postgres = "Postgres",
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
export enum ConfigScheme {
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
 * Service Type
 *
 * Service type.
 *
 * service type
 *
 * Custom database service type
 *
 * SAP S/4HANA service type
 */
export enum ConfigType {
    Athena = "Athena",
    AzureSQL = "AzureSQL",
    BigQuery = "BigQuery",
    BigTable = "BigTable",
    BurstIQ = "BurstIQ",
    Cassandra = "Cassandra",
    Clickhouse = "Clickhouse",
    Clickzetta = "Clickzetta",
    Cloudberry = "Cloudberry",
    Cockroach = "Cockroach",
    Couchbase = "Couchbase",
    CustomDatabase = "CustomDatabase",
    Data360 = "Data360",
    Databend = "Databend",
    Databricks = "Databricks",
    Datalake = "Datalake",
    Db2 = "Db2",
    DomoDatabase = "DomoDatabase",
    Doris = "Doris",
    Dremio = "Dremio",
    Druid = "Druid",
    DuckDB = "DuckDB",
    DynamoDB = "DynamoDB",
    Epic = "Epic",
    Exasol = "Exasol",
    Glue = "Glue",
    Greenplum = "Greenplum",
    Hive = "Hive",
    Impala = "Impala",
    Informix = "Informix",
    Iomete = "Iomete",
    MariaDB = "MariaDB",
    MicrosoftAccess = "MicrosoftAccess",
    MicrosoftFabric = "MicrosoftFabric",
    MongoDB = "MongoDB",
    Mssql = "Mssql",
    Mysql = "Mysql",
    Neo4J = "Neo4j",
    Oracle = "Oracle",
    PinotDB = "PinotDB",
    Postgres = "Postgres",
    Presto = "Presto",
    QuestDB = "QuestDB",
    Redshift = "Redshift",
    SAS = "SAS",
    SQLite = "SQLite",
    Salesforce = "Salesforce",
    SapBw4Hana = "SapBw4Hana",
    SapERP = "SapErp",
    SapHana = "SapHana",
    SapS4HanaApplication = "SapS4HanaApplication",
    SapSuccessFactors = "SapSuccessFactors",
    ServiceNow = "ServiceNow",
    SingleStore = "SingleStore",
    Snowflake = "Snowflake",
    Ssas = "SSAS",
    StarRocks = "StarRocks",
    Synapse = "Synapse",
    Teradata = "Teradata",
    Timescale = "Timescale",
    Trino = "Trino",
    UnityCatalog = "UnityCatalog",
    Vertica = "Vertica",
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
 * Type of database service such as MySQL, BigQuery, Snowflake, Redshift, Postgres...
 */
export enum DatabaseServiceType {
    Athena = "Athena",
    AzureSQL = "AzureSQL",
    BigQuery = "BigQuery",
    BigTable = "BigTable",
    BurstIQ = "BurstIQ",
    Cassandra = "Cassandra",
    Clickhouse = "Clickhouse",
    Clickzetta = "Clickzetta",
    Cloudberry = "Cloudberry",
    Cockroach = "Cockroach",
    Couchbase = "Couchbase",
    CustomDatabase = "CustomDatabase",
    Data360 = "Data360",
    Databend = "Databend",
    Databricks = "Databricks",
    Datalake = "Datalake",
    Db2 = "Db2",
    Dbt = "Dbt",
    DomoDatabase = "DomoDatabase",
    Doris = "Doris",
    Dremio = "Dremio",
    Druid = "Druid",
    DuckDB = "DuckDB",
    DynamoDB = "DynamoDB",
    Epic = "Epic",
    Exasol = "Exasol",
    Glue = "Glue",
    Greenplum = "Greenplum",
    Hive = "Hive",
    Impala = "Impala",
    Informix = "Informix",
    Iomete = "Iomete",
    MariaDB = "MariaDB",
    MicrosoftAccess = "MicrosoftAccess",
    MicrosoftFabric = "MicrosoftFabric",
    MongoDB = "MongoDB",
    Mssql = "Mssql",
    Mysql = "Mysql",
    Neo4J = "Neo4j",
    Oracle = "Oracle",
    PinotDB = "PinotDB",
    Postgres = "Postgres",
    Presto = "Presto",
    QueryLog = "QueryLog",
    QuestDB = "QuestDB",
    Redshift = "Redshift",
    SAS = "SAS",
    SQLite = "SQLite",
    Salesforce = "Salesforce",
    SapBw4Hana = "SapBw4Hana",
    SapERP = "SapErp",
    SapHana = "SapHana",
    SapS4HanaApplication = "SapS4HanaApplication",
    SapSuccessFactors = "SapSuccessFactors",
    ServiceNow = "ServiceNow",
    SingleStore = "SingleStore",
    Snowflake = "Snowflake",
    Ssas = "SSAS",
    StarRocks = "StarRocks",
    Synapse = "Synapse",
    Teradata = "Teradata",
    Timescale = "Timescale",
    Trino = "Trino",
    UnityCatalog = "UnityCatalog",
    Vertica = "Vertica",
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
