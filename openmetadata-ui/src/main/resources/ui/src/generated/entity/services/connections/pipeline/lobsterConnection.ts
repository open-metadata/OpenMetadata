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
 * Lobster Connection Config. Reads the Lobster_data profiles either from the exports
 * Lobster writes (QuickReport and per-profile XML exports) in a local folder, an S3 bucket
 * or an Azure Blob container, or from a Lobster database, which also holds the run history.
 */
export interface LobsterConnection {
    /**
     * Where to read the Lobster profiles from: the location of the QuickReport and
     * ExportProfiles XML files, or a Lobster database. Every .xml file in an export location is
     * read, so it must hold only Lobster exports. The database is only read, so a login with
     * read access is enough. Run history is ingested only from the database.
     */
    connection: Connection | string;
    /**
     * JSON object mapping a Lobster database alias to the OpenMetadata database service, or
     * service.database, that holds its tables. A profile's input SQL is then looked up there;
     * an alias that is not listed, or not found, is searched in every
     * lineageInformation.dbServiceNames service. Alias names match in any case. Example:
     * {"erp_alias": "erp_mssql.ERP"}
     */
    databaseAliasMap?: string;
    /**
     * Base URL of the Lobster_data web interface, used to link each pipeline to its profile.
     * The exports only contain the server's local address, so no link is created without this
     * value.
     */
    hostPort?: string;
    /**
     * Regex exclude pipelines.
     */
    pipelineFilterPattern?:      FilterPattern;
    supportsMetadataExtraction?: boolean;
    /**
     * Service Type
     */
    type?: LobsterType;
}

/**
 * S3 Connection.
 *
 * ADLS Connection.
 *
 * Mssql Database Connection Config
 */
export interface Connection {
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
    type?: Type;
    /**
     * Container Name of the data source.
     */
    containerName?: string;
    /**
     * Azure Credentials
     */
    credentials?: AzureCredentials;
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
    sslConfig?: Config;
    /**
     * Regex to only include/exclude stored procedures that matches the pattern.
     */
    storedProcedureFilterPattern?: FilterPattern;
    supportsDatabase?:             boolean;
    supportsDataDiff?:             boolean;
    supportsDBTExtraction?:        boolean;
    supportsLineageExtraction?:    boolean;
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
     * Username to connect to MSSQL. This user should have privileges to read all the metadata
     * in MsSQL.
     */
    username?: string;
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
 * Regex to only fetch containers that matches the pattern.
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
 * Regex exclude pipelines.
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
 * Azure Credentials
 *
 * Azure Cloud Credentials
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
 * SQLAlchemy driver scheme options.
 */
export enum MssqlScheme {
    MssqlPymssql = "mssql+pymssql",
    MssqlPyodbc = "mssql+pyodbc",
    MssqlPytds = "mssql+pytds",
}

/**
 * SSL/TLS certificate configuration for client authentication. Provide CA certificate,
 * client certificate, and private key for mutual TLS authentication.
 *
 * Client SSL configuration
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
 * Service Type
 *
 * S3 service type
 *
 * ADLS service type
 *
 * Service type.
 */
export enum Type {
    Adls = "ADLS",
    Mssql = "Mssql",
    S3 = "S3",
}

/**
 * Service Type
 *
 * Service type.
 */
export enum LobsterType {
    Lobster = "Lobster",
}
