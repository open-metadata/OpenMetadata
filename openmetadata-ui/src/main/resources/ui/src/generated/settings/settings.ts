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
 * This schema defines the Settings. A Settings represents a generic Setting.
 */
export interface Settings {
    /**
     * Unique identifier that identifies an entity instance.
     */
    config_type:   SettingType;
    config_value?: PipelineServiceClientConfiguration;
    [property: string]: any;
}

/**
 * Unique identifier that identifies an entity instance.
 *
 * This schema defines all possible filters enum in OpenMetadata.
 */
export enum SettingType {
    AirflowConfiguration = "airflowConfiguration",
    AppConfiguration = "appConfiguration",
    AssetCertificationSettings = "assetCertificationSettings",
    AuthenticationConfiguration = "authenticationConfiguration",
    AuthorizerConfiguration = "authorizerConfiguration",
    ContextHealthSettings = "contextHealthSettings",
    CustomUIThemePreference = "customUiThemePreference",
    Elasticsearch = "elasticsearch",
    EmailConfiguration = "emailConfiguration",
    EntityRulesSettings = "entityRulesSettings",
    EventHandlerConfiguration = "eventHandlerConfiguration",
    FernetConfiguration = "fernetConfiguration",
    GlossarySettings = "glossarySettings",
    GlossaryTermRelationSettings = "glossaryTermRelationSettings",
    JwtTokenConfiguration = "jwtTokenConfiguration",
    LineageSettings = "lineageSettings",
    LoginConfiguration = "loginConfiguration",
    MCPConfiguration = "mcpConfiguration",
    OpenLineageSettings = "openLineageSettings",
    OpenMetadataBaseURLConfiguration = "openMetadataBaseUrlConfiguration",
    ProfilerConfiguration = "profilerConfiguration",
    RbacPreferences = "rbacPreferences",
    SandboxModeEnabled = "sandboxModeEnabled",
    ScimConfiguration = "scimConfiguration",
    SearchSettings = "searchSettings",
    SecretsManagerConfiguration = "secretsManagerConfiguration",
    SecurityConfiguration = "securityConfiguration",
    SlackAppConfiguration = "slackAppConfiguration",
    SlackBot = "slackBot",
    SlackChat = "slackChat",
    SlackEventPublishers = "slackEventPublishers",
    SlackInstaller = "slackInstaller",
    SlackState = "slackState",
    SparqlQuerySettings = "sparqlQuerySettings",
    StartupChecksums = "startupChecksums",
    TeamsAppConfiguration = "teamsAppConfiguration",
    WorkflowSettings = "workflowSettings",
}

/**
 * This schema defines the Pipeline Service Client Configuration
 *
 * This schema defines the Authentication Configuration.
 *
 * Authentication configuration
 *
 * This schema defines the Authorization Configuration.
 *
 * Authorization configuration
 *
 * This schema defines the Elastic Search Configuration.
 *
 * This schema defines the Event Handler Configuration.
 *
 * This schema defines the Fernet Configuration.
 *
 * This schema defines the JWT Configuration.
 *
 * This schema defines the SSL Config.
 *
 * This schema defines the SMTP Settings for sending Email
 *
 * This schema defines the OpenMetadata base URL configuration
 *
 * This schema defines the Slack App Information
 *
 * This schema defines the Microsoft Teams App configuration
 *
 * This schema defines the profiler configuration. It is used to configure globally the
 * metrics to compute for specific data types.
 *
 * This schema defines the Asset Certification Settings.
 *
 * This schema defines the Lineage Settings.
 *
 * This schema defines the Workflow Settings.
 *
 * Complete security configuration including authentication and authorization
 *
 * Settings for OpenLineage HTTP API integration. Configure how OpenMetadata receives and
 * processes lineage events from external systems like Spark, Airflow, and Flink.
 *
 * This schema defines the Model Context Protocol (MCP) Server configuration
 *
 * This schema defines the Glossary Term Relation Settings for configuring typed semantic
 * relations between glossary terms.
 *
 * Catalog-wide preferences for glossary terms.
 *
 * Administrator-managed SPARQL query templates available across the installation.
 *
 * App-wide UI configuration. It exists both in the server configuration (yaml/env) and in
 * the database, and configSource.app (APP_CONFIG_SOURCE, default DB) decides which one
 * wins. In DB mode the stored value wins, and the server configuration only fills values
 * the stored setting lacks.
 *
 * Fingerprints of bundled resources successfully applied during server startup.
 *
 * Where roles and policies are enforced when metadata is returned, so users and bots
 * receive only the assets they can view.
 *
 * Context Health settings (a Collate feature), read and written by admins through
 * `/v1/system/settings` with config type `contextHealthSettings`. Rules have their own
 * endpoints and are not part of the settings.
 */
export interface PipelineServiceClientConfiguration {
    /**
     * External API root to interact with the Pipeline Service Client
     */
    apiEndpoint?: string;
    /**
     * Auth Provider Configuration.
     */
    authConfig?: AuthConfiguration;
    /**
     * Auth Provider with which OpenMetadata service configured with.
     */
    authProvider?: AuthProvider;
    /**
     * Class Name for the Pipeline Service Client.
     *
     * Class Name for authorizer.
     */
    className?: string;
    /**
     * Flags if the ingestion from the OpenMetadata UI is enabled. If ingesting externally, we
     * can set this value to false to not check the Pipeline Service Client component health.
     *
     * Is Task Notification Enabled?
     *
     * Enable or disable the OpenLineage HTTP API endpoint.
     *
     * Enable or disable the MCP server
     */
    enabled?: boolean;
    /**
     * Interval in seconds that the server will use to check the /status of the
     * pipelineServiceClient and flag any errors in a Prometheus metric
     * `pipelineServiceClientStatus.counter`.
     */
    healthCheckInterval?: number;
    /**
     * Pipeline Service Client host IP that will be used to connect to the sources.
     */
    hostIp?: string;
    /**
     * Enable or disable the API that fetches the public IP running the ingestion process.
     */
    ingestionIpInfoEnabled?: boolean;
    /**
     * Configuration for pipeline log storage. If not specified, uses default log storage
     * through the pipeline service client.
     */
    logStorageConfiguration?: LogStorageConfiguration;
    /**
     * Metadata api endpoint, e.g., `http://localhost:8585/api`
     */
    metadataApiEndpoint?: string;
    /**
     * Additional parameters to initialize the PipelineServiceClient.
     */
    parameters?: { [key: string]: any };
    /**
     * How long a `queued` pipeline status recorded when triggering a run stays visible before
     * it is treated as stale and hidden. Covers runs that the orchestrator accepted but never
     * started.
     */
    queuedStatusTimeoutSeconds?: number;
    secretsManagerLoader?:       SecretsManagerClientLoader;
    /**
     * OpenMetadata Client SSL configuration. This SSL information is about the OpenMetadata
     * server. It will be picked up from the pipelineServiceClient to use/ignore SSL when
     * connecting to the OpenMetadata server.
     */
    sslConfig?: Config;
    /**
     * Client SSL verification policy when connecting to the OpenMetadata server: no-ssl,
     * ignore, validate.
     */
    verifySSL?: VerifySSL;
    /**
     * Additional redirect URIs allowed for the login flow, beyond the callback URL and the
     * server's own callbacks. Each entry must exactly match the requested redirect URI (scheme,
     * host, port, path, query). Use this to allow browser-extension login redirects such as
     * 'https://<extension-id>.chromiumapp.org/<path>'.
     */
    additionalTrustedRedirectUris?: string[];
    /**
     * Authentication Authority
     */
    authority?: string;
    /**
     * Callback URL
     */
    callbackUrl?: string;
    /**
     * Client ID
     *
     * Client Id of the Application
     */
    clientId?: string;
    /**
     * Client Type
     */
    clientType?: ClientType;
    /**
     * JWT claim name containing the user's display name. Used only when emailClaim is
     * configured.
     */
    displayNameClaim?: string;
    /**
     * JWT claim name containing the user's email address. When omitted, OpenMetadata continues
     * using the legacy jwtPrincipalClaims flow for backward compatibility.
     */
    emailClaim?: string;
    /**
     * Enable automatic redirect from the sign-in page to the configured SSO provider.
     */
    enableAutoRedirect?: boolean;
    /**
     * Enable Self Sign Up
     */
    enableSelfSignup?: boolean;
    /**
     * Force secure flag on session cookies even when not using HTTPS directly. Enable this when
     * running behind a proxy/load balancer that handles SSL termination.
     */
    forceSecureSessionCookie?: boolean;
    /**
     * [DEPRECATED: Use 'emailClaim' instead] Use this claim from the JWT to identify the
     * principal/subject of the token. Defaults are sub, email, preferred_username, name, upn,
     * email_verified
     */
    jwtPrincipalClaims?: string[];
    /**
     * [DEPRECATED: Use 'emailClaim' and 'displayNameClaim' instead] Use these claims from the
     * JWT to identify the principal/subject and extract email. Format:
     * 'username:claim_name,email:claim_name'
     */
    jwtPrincipalClaimsMapping?: string[];
    /**
     * JWT claim name that contains team/department information. For SAML SSO, this is the
     * attribute name (e.g., 'department') from the SAML assertion. For JWT, this is the claim
     * name in the JWT token. The value from this claim will be used to automatically assign
     * users to matching teams in OpenMetadata during login.
     */
    jwtTeamClaimMapping?: string;
    /**
     * LDAP Configuration in case the Provider is LDAP
     */
    ldapConfiguration?: LDAPConfiguration;
    /**
     * Maximum number of active authenticated sessions allowed per user. When the limit is
     * exceeded, the least recently used active sessions are revoked. If unset, OpenMetadata
     * uses the default of 5.
     */
    maxActiveSessionsPerUser?: number;
    /**
     * Oidc Configuration for Confidential Client Type
     */
    oidcConfiguration?: OidcClientConfig;
    provider?:          AuthProvider;
    /**
     * Custom OIDC Authentication Provider Name
     */
    providerName?: string;
    /**
     * List of Public Key URLs
     */
    publicKeyUrls?: string[];
    /**
     * This is used by auth provider provide response as either id_token or code.
     */
    responseType?: ResponseType;
    /**
     * Saml Configuration that is applicable only when the provider is Saml
     */
    samlConfiguration?: SamlSSOClientConfig;
    /**
     * Validity for the authenticated session across all auth providers. Minimum is 3600
     * seconds. If unset, OpenMetadata falls back to the legacy OIDC-specific sessionExpiry when
     * present, then to the default 604800-second expiry.
     */
    sessionExpiry?: number;
    /**
     * Token Validation Algorithm to use.
     */
    tokenValidationAlgorithm?: TokenValidationAlgorithm;
    /**
     * List of email addresses that should be granted admin privileges. Preferred over
     * adminPrincipals.
     */
    adminEmails?: string[];
    /**
     * [DEPRECATED: Use 'adminEmails' instead] List of unique admin principals.
     */
    adminPrincipals?: string[];
    /**
     * [DEPRECATED: Use 'allowedEmailDomains' instead] Allowed Domains to access.
     */
    allowedDomains?: string[];
    /**
     * List of email domains allowed to authenticate. If empty, all domains are allowed.
     */
    allowedEmailDomains?: string[];
    /**
     * List of unique email domains that are allowed to signup on the platforms
     */
    allowedEmailRegistrationDomains?: string[];
    /**
     * Email domain used for system-created bots (e.g., ingestion-bot@{botDomain}).
     */
    botDomain?: string;
    /**
     * [DEPRECATED] List of unique bot principals.
     */
    botPrincipals?: string[];
    /**
     * Filter for the request authorization.
     */
    containerRequestFilter?: string;
    /**
     * Default role assigned to new OAuth users during self-signup. If not specified, users will
     * be created without roles.
     */
    defaultOAuthRole?: string;
    /**
     * Deprecated — has no effect (ADR:2026-10-26-push-feed-handshakes-always-authenticate).
     * Socket handshakes are always authenticated under every configuration.
     */
    enableSecureSocketConnection?: boolean;
    /**
     * [DEPRECATED: Use 'allowedEmailDomains' instead] Enable Enforce Principal Domain.
     */
    enforcePrincipalDomain?: boolean;
    /**
     * [DEPRECATED: Use 'botDomain' for bots, 'allowedEmailDomains' for domain restrictions]
     * Domain to use for constructing email addresses.
     */
    principalDomain?: string;
    /**
     * List of unique principals used as test users. **NOTE THIS IS ONLY FOR TEST SETUP AND NOT
     * TO BE USED IN PRODUCTION SETUP**
     */
    testPrincipals?: string[];
    /**
     * Use Roles from Provider
     */
    useRolesFromProvider?: boolean;
    /**
     * AWS IAM authentication configuration for OpenSearch. IAM auth must be explicitly enabled.
     * When enabled, uses standard AWS environment variables or configured credentials.
     */
    aws?: Aws;
    /**
     * Batch Size for Requests
     */
    batchSize?: number;
    /**
     * Alias for search indexes to provide segregation of indexes.
     */
    clusterAlias?: string;
    /**
     * Maximum time in seconds to wait for a connection from the HTTP connection pool
     */
    connectionRequestTimeoutSecs?: number;
    /**
     * Connection Timeout in Seconds
     */
    connectionTimeoutSecs?: number;
    /**
     * Elastic Search Host. Supports single host or comma-separated list for multiple hosts
     * (e.g., 'localhost' or 'es-node1:9200,es-node2:9200,es-node3:9200').
     */
    host?: string;
    /**
     * Keep Alive Timeout in Seconds
     */
    keepAliveTimeoutSecs?: number;
    /**
     * Maximum connections per host/route in the connection pool. Keep this below maxConnTotal
     * for multi-host clusters so one slow host cannot consume the entire pool; single-host
     * deployments can raise it up to maxConnTotal.
     */
    maxConnPerRoute?: number;
    /**
     * Maximum total connections in the connection pool across all hosts
     */
    maxConnTotal?: number;
    /**
     * Configuration for natural language search capabilities
     */
    naturalLanguageSearch?: NaturalLanguageSearch;
    /**
     * Elastic Search Password for Login
     *
     * Smtp Server Password
     */
    password?: string;
    /**
     * Payload size in bytes depending on elasticsearch config
     */
    payLoadSize?: number;
    /**
     * Elastic Search port. Used when host does not include port. Ignored when using
     * comma-separated hosts with ports.
     */
    port?: number;
    /**
     * Enable gzip compression for HTTP request bodies sent to Elasticsearch.
     */
    requestCompressionEnabled?: boolean;
    /**
     * Http/Https connection scheme
     */
    scheme?: string;
    /**
     * Index factory name
     */
    searchIndexFactoryClassName?: string;
    /**
     * Limits applied while building search documents so that field values can never be rejected
     * by Elasticsearch/OpenSearch. Values default to the documented engine defaults; override
     * to tune without changing infrastructure settings.
     */
    searchIndexingLimits?:       SearchIndexingLimits;
    searchIndexMappingLanguage?: SearchIndexMappingLanguage;
    /**
     * This enum defines the search Type elastic/open search.
     */
    searchType?: SearchType;
    /**
     * Socket Timeout in Seconds
     */
    socketTimeoutSecs?: number;
    /**
     * Truststore Password
     */
    truststorePassword?: string;
    /**
     * Truststore Path
     */
    truststorePath?: string;
    /**
     * Elastic Search Username for Login
     *
     * Smtp Server Username
     */
    username?: string;
    /**
     * Event Handler Class Names
     */
    eventHandlerClassNames?: string[];
    /**
     * Fernet Key
     */
    fernetKey?: string;
    /**
     * JWT Issuer
     */
    jwtissuer?: string;
    /**
     * Key ID
     */
    keyId?: string;
    /**
     * Algorithm-neutral alias for Private Key File Path (PKCS#8 DER; supports RSA and ML-DSA
     * keys). Takes precedence over rsaprivateKeyFilePath when set.
     */
    privateKeyFilePath?: string;
    /**
     * Algorithm-neutral alias for Public Key File Path (X.509 DER; supports RSA and ML-DSA
     * keys). Takes precedence over rsapublicKeyFilePath when set.
     */
    publicKeyFilePath?: string;
    /**
     * Private Key File Path (PKCS#8 DER; supports RSA and ML-DSA keys)
     */
    rsaprivateKeyFilePath?: string;
    /**
     * Public Key File Path (X.509 DER; supports RSA and ML-DSA keys)
     */
    rsapublicKeyFilePath?: string;
    /**
     * Emailing Entity
     */
    emailingEntity?: string;
    /**
     * If this is enable password will details will be shared on mail
     */
    enableSmtpServer?: boolean;
    /**
     * Mail of the sender
     */
    senderMail?: string;
    /**
     * Smtp Server Endpoint
     */
    serverEndpoint?: string;
    /**
     * Smtp Server Port
     */
    serverPort?: number;
    /**
     * Support Url
     */
    supportUrl?:             string;
    templatePath?:           string;
    templates?:              Templates;
    transportationStrategy?: TransportationStrategy;
    /**
     * OpenMetadata Server Endpoint
     */
    openMetadataUrl?: string;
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
    userToken?: string;
    /**
     * Azure AD Application (Client) ID for the Teams bot
     */
    microsoftAppId?: string;
    /**
     * Azure AD Client Secret for the Teams bot
     */
    microsoftAppPassword?: string;
    /**
     * Azure AD Tenant ID (optional, for single-tenant bots). Use 'common' for multi-tenant.
     */
    microsoftAppTenantId?: string;
    metricConfiguration?:  MetricConfigurationDefinition[];
    /**
     * Whether to enable sample data collection at the platform level. This setting will
     * override the source configuration.
     */
    sampleDataConfig?: SampleDataIngestionConfig;
    /**
     * Configurations of allowed searchable fields for each entity type
     */
    allowedFields?: AllowedSearchFields[];
    /**
     * Configurations of allowed field value boost fields for each entity type
     */
    allowedFieldValueBoosts?: AllowedFieldValueBoostFields[];
    /**
     * List of per-asset search configurations that override the global settings.
     */
    assetTypeConfigurations?: AssetTypeConfiguration[];
    /**
     * Fallback configuration for any entity/asset not matched in assetTypeConfigurations.
     */
    defaultConfiguration?: AssetTypeConfiguration;
    globalSettings?:       GlobalSettings;
    /**
     * Configuration for Natural Language Query capabilities
     */
    nlqConfiguration?: NlqConfiguration;
    /**
     * Classification that can be used for certifications.
     */
    allowedClassification?: string;
    /**
     * ISO 8601 duration for the validity period.
     */
    validityPeriod?: string;
    /**
     * Architecture layers in order, from the layer data enters to the last one.
     */
    architectureLayers?: ArchitectureLayer[];
    /**
     * DownStream Depth for Lineage.
     */
    downstreamDepth?: number;
    /**
     * Performance configuration for lineage graph builder.
     */
    graphPerformanceConfig?: GraphPerformanceConfig;
    /**
     * Lineage Layer.
     */
    lineageLayer?: LineageLayer;
    /**
     * Pipeline View Mode for Lineage.
     */
    pipelineViewMode?: PipelineViewMode;
    /**
     * Upstream Depth for Lineage.
     */
    upstreamDepth?: number;
    /**
     * Used to set up the Workflow Executor Settings.
     */
    executorConfiguration?: ExecutorConfiguration;
    /**
     * Used to set up the History CleanUp Settings.
     */
    historyCleanUpConfiguration?: HistoryCleanUpConfiguration;
    /**
     * Settings for the Policy Agent batch coordinator that clubs concurrent Data Access Request
     * grants into a single ingestion run per pipeline.
     */
    policyAgentConfiguration?: PolicyAgentConfiguration;
    /**
     * Used to set up the History CleanUp Settings.
     */
    runTimeCleanUpConfiguration?: RunTimeCleanUpConfiguration;
    /**
     * Semantics rules defined in the data contract.
     */
    entitySemantics?: SemanticsRule[];
    /**
     * Authentication configuration
     */
    authenticationConfiguration?: AuthenticationConfiguration;
    /**
     * Authorization configuration
     */
    authorizerConfiguration?: AuthorizerConfiguration;
    /**
     * Create a Table that an OpenLineage event references but OpenMetadata lacks, along with
     * its missing Database and Database Schema, when the dataset namespace maps to a Database
     * Service through namespaceToServiceMapping and the event carries the table's columns in
     * its schema facet. Pipelines are never created.
     */
    autoCreateEntities?: boolean;
    /**
     * Name of the Pipeline Service searched for the Pipeline of an OpenLineage job, named
     * '<namespace>-<job name>'. Pipelines are never created from OpenLineage events; a job
     * without one is reported in the response and its edges carry no pipeline.
     */
    defaultPipelineService?: string;
    /**
     * List of OpenLineage event types to process. Only events matching these types will create
     * lineage. Default is to only process COMPLETE events.
     */
    eventTypeFilter?: EventTypeFilter[];
    /**
     * Mapping of OpenLineage dataset namespaces to OpenMetadata Database Service names, matched
     * exactly and then by the longest namespace prefix. Used to resolve dataset references to
     * existing tables, and the only way a missing table can be created (see
     * autoCreateEntities). Example: 'postgresql://prod-db:5432' -> 'prod-postgres'
     */
    namespaceToServiceMapping?: { [key: string]: string };
    /**
     * Set how owners from OpenLineage job ownership facets update Pipeline owners. In replace
     * mode, resolved owners from the current event replace existing owners. In append mode,
     * resolved owners are appended to active existing Pipeline owners.
     */
    ownershipUpdateMode?: OwnershipUpdateMode;
    /**
     * Resolve a dataset named catalog.schema.table only to a table in the database it names.
     * When false, a dataset whose named database holds no such table may still match a table
     * with the same schema and name in another database, as long as no other dataset of the
     * same event resolved to that table. Turn this on when several catalogs hold tables with
     * the same schema and table names, and each producer's catalog name matches the database
     * it was ingested as. See
     * ADR:2026-12-11-openlineage-three-part-names-never-fall-back-onto-another-dataset-of-their-event.
     */
    restrictMatchToNamedDatabase?: boolean;
    /**
     * Browser origins allowed to call the MCP server, matched exactly (for example
     * https://app.example.com). They get CORS headers, and a request to /mcp from any other
     * origin is refused with 403. The server's own origin is always allowed, and an entry of *
     * lets any origin through that check. Requests without an Origin header, from desktop and
     * server-side clients, are not affected.
     */
    allowedOrigins?: string[];
    /**
     * Exact HTTPS redirect host allowlist, case-insensitive. Empty allows any HTTPS host. No
     * wildcards or suffix matching. Loopback and native redirects are controlled separately.
     * Applies to new registration and new authorization flows.
     */
    allowedRedirectHosts?: string[];
    /**
     * Allow HTTP or HTTPS loopback callbacks for desktop clients.
     */
    allowLoopbackRedirects?: boolean;
    /**
     * Allow private-use URI scheme callbacks for native clients. Disable to require HTTPS or
     * enabled loopback callbacks.
     */
    allowNativeRedirects?: boolean;
    /**
     * Base URL for MCP OAuth endpoints. Used for OAuth metadata (issuer, endpoints). If not
     * set, falls back to system settings. For clustered deployments, set this to the
     * external-facing URL.
     */
    baseUrl?: string;
    /**
     * [DEPRECATED: ignored, to be removed in a later release] Calls to the SSO identity
     * provider use fixed timeouts: 5000 ms to connect and 5000 ms to read.
     */
    connectTimeout?: number;
    /**
     * Names of MCP tools to turn off for every user, admins included. A change applies right
     * away to tool calls and to the next tools/list, on each server as it reloads the setting;
     * an MCP client that already listed the tools sees the change when it lists them again. A
     * name that matches no tool is ignored.
     */
    disabledTools?: string[];
    /**
     * Allow anonymous OAuth client registration. Disabling it stops new registrations but
     * preserves existing clients and grants.
     */
    dynamicClientRegistrationEnabled?: boolean;
    /**
     * Distribution-specific MCP settings ignored by OpenMetadata.
     */
    extensions?: { [key: string]: any };
    /**
     * Largest MCP tool response, in characters. Tools return fewer items to stay under it, so
     * it bounds how much of the MCP client's context one call can use. A saved change applies
     * right away on the server that handled the save; other servers in a cluster pick it up on
     * restart.
     */
    maxResponseChars?: number;
    /**
     * Name of the MCP server, reported to clients in initialize. Applies after a restart.
     */
    mcpServerName?: string;
    /**
     * Version of the MCP server, reported to clients in initialize. Applies after a restart.
     */
    mcpServerVersion?: string;
    /**
     * Allowlist of MCP tool names this server offers. An empty list offers every registered
     * tool. Disabled tools and read-only mode still apply. Distributions may define additional
     * values.
     */
    offeredTools?: string[];
    /**
     * Deprecated and ignored. Add the origin to allowedOrigins instead.
     */
    originHeaderUri?: string;
    /**
     * Deprecated and ignored. Every MCP request that carries an Origin header is checked
     * against allowedOrigins and the server's own origin.
     */
    originValidationEnabled?: boolean;
    /**
     * Base path for MCP endpoints
     */
    path?: string;
    /**
     * Expose only the MCP tools that do not change metadata (annotated readOnlyHint), for every
     * user including admins. A change applies right away to tool calls and to the next
     * tools/list, on each server as it reloads the setting; an MCP client that already listed
     * the tools sees the change when it lists them again.
     */
    readOnly?: boolean;
    /**
     * [DEPRECATED: ignored, to be removed in a later release] Calls to the SSO identity
     * provider use fixed timeouts: 5000 ms to connect and 5000 ms to read.
     */
    readTimeout?: number;
    /**
     * Most MCP tool calls one user can make in a minute on one server. A call over the limit
     * gets a tool error that says when to retry. Set 0 for no limit. Each server counts its own
     * calls. A change applies right away, on each server as it reloads the setting.
     */
    toolCallsPerMinute?: number;
    /**
     * List of configured glossary term relation types.
     */
    relationTypes?: GlossaryTermRelationType[];
    /**
     * Apply classification tags from glossary terms to their associated assets. Changes to
     * existing search results require reindexing.
     */
    enableTagPropagation?: boolean;
    /**
     * Installation query templates visible to SPARQL console users.
     */
    queryTemplates?: SavedSparqlQuery[];
    /**
     * Tenant-wide 'first impression' app-mode default. Seeds the app mode for users who have
     * not chosen one; user preference and persona-level app mode still win over this default.
     * Null means no tenant default is configured.
     */
    defaultAppMode?: DefaultAppMode | null;
    /**
     * Tenant-wide default order of columns in table schema views. Users can still change the
     * order per page from the Sort menu; that choice is not saved. Null means no tenant default
     * is configured, and columns are ordered alphabetically.
     */
    defaultColumnOrder?: DefaultColumnOrder | null;
    /**
     * Tenant-wide default time format for UI display.
     */
    defaultTimeFormat?: DefaultTimeFormat;
    /**
     * Reusable units and initial selections for the metric creation form.
     */
    metricSettings?: MetricSettings;
    /**
     * Timestamp when the fingerprints were last persisted.
     */
    appliedAt?: number;
    /**
     * Fingerprint of the search index templates.
     */
    searchTemplateFingerprint?: string;
    /**
     * Fingerprint of the bundled seed data and type schemas.
     */
    seedDataFingerprint?: string;
    /**
     * Server version that produced these fingerprints.
     */
    serverVersion?: string;
    /**
     * One toggle per surface that returns metadata. A surface left out is not enforced.
     */
    policyEnforcement?: PolicyEnforcement;
    /**
     * Settings for finding and judging conflicting definitions.
     */
    conflicts?: Conflicts;
    /**
     * Minimum evidence before a fix is proposed.
     */
    fixThresholds?: FixThresholds;
    /**
     * Who sees sample questions.
     */
    privacy?: Privacy;
    /**
     * Cron schedule of the analysis run.
     */
    schedule?: string;
    /**
     * Toggleable signals and their thresholds; see `GET /v1/contextHealth/signals` for limits.
     */
    signals?: SignalSetting[];
    /**
     * Surfaces left out of the analysis.
     */
    surfaces?: Surfaces;
    /**
     * Ranking weights.
     */
    weights?: Weights;
}

export interface AllowedFieldValueBoostFields {
    /**
     * Entity type this field value boost configuration applies to
     */
    entityType: string;
    fields:     AllowedFieldValueBoostField[];
}

export interface AllowedFieldValueBoostField {
    /**
     * Detailed explanation of what this numeric field represents and how it can be used for
     * boosting relevance
     */
    description: string;
    /**
     * Field name that can be used in fieldValueBoosts
     */
    name: string;
}

export interface AllowedSearchFields {
    /**
     * Entity type this field configuration applies to
     */
    entityType: string;
    fields:     AllowedFieldField[];
}

export interface AllowedFieldField {
    /**
     * Detailed explanation of what this field represents and how it affects search behavior
     */
    description: string;
    /**
     * Whether this field may be enabled for search highlighting. Server-derived from the index
     * mapping, not configured: false when the field is mapped flattened/flat_object (no
     * analyzer, fails the highlight phase) or enabled:false (not indexed, can never match). The
     * UI only offers the highlight toggle where this is true. Defaults to false.
     */
    highlight?: boolean;
    /**
     * Field name that can be used in searchFields
     */
    name: string;
}

/**
 * An architecture layer, such as bronze, silver or gold. An asset belongs to the first
 * layer, in layer order, that matches it: one of the layer's patterns matches its fully
 * qualified name, or one of its tags is among the layer's tags. A layer sets patterns, tags
 * or both. See
 * ADR:2026-12-02-lineage-architecture-layers-are-ordered-groups-matched-by-fqn-or-tag.
 */
export interface ArchitectureLayer {
    /**
     * Colour of the layer on the lineage canvas, as #rrggbb.
     */
    color?: string;
    /**
     * Glob patterns matched against an asset's whole fully qualified name, ignoring case. `*`
     * matches any run of characters, dots included; `?` matches one character.
     */
    fqnPatterns?: string[];
    /**
     * Name of the layer, unique among the layers.
     */
    name: string;
    /**
     * Fully qualified names of tags, such as `dbtTags.layer_raw`. An asset with any of them
     * belongs to the layer.
     */
    tags?: string[];
}

/**
 * Fallback configuration for any entity/asset not matched in assetTypeConfigurations.
 */
export interface AssetTypeConfiguration {
    /**
     * Catch-all for any advanced or asset-specific search settings.
     */
    additionalSettings?: { [key: string]: any };
    /**
     * List of additional aggregations for this asset type.
     */
    aggregations?: Aggregation[];
    /**
     * Name or type of the asset to which this configuration applies.
     */
    assetType: string;
    /**
     * How the function score is combined with the main query score.
     */
    boostMode?: BoostMode;
    /**
     * List of numeric field-based boosts that apply only to this asset.
     */
    fieldValueBoosts?: FieldValueBoost[];
    /**
     * Which fields to highlight for this asset.
     */
    highlightFields?: string[];
    /**
     * Multipliers applied to different match types to control their relative importance.
     */
    matchTypeBoostMultipliers?: MatchTypeBoostMultipliers;
    /**
     * High-level ranking algorithm for this asset. Defines lexical ranking stages first, then
     * bounded metadata signals.
     */
    ranking?: RankingConfiguration;
    /**
     * How to combine function scores if multiple boosts are applied.
     */
    scoreMode?: ScoreMode;
    /**
     * Which fields to search for this asset, with their boost values.
     */
    searchFields?: FieldBoost[];
    /**
     * List of field=value term-boost rules that apply only to this asset.
     */
    termBoosts?: TermBoost[];
}

export interface Aggregation {
    /**
     * The field on which this aggregation is performed.
     */
    field?: string;
    /**
     * A descriptive name for the aggregation.
     */
    name: string;
    /**
     * Optional script to apply on the terms aggregation.
     */
    script?: string;
    /**
     * The type of aggregation to perform.
     */
    type: AggregationType;
}

/**
 * The type of aggregation to perform.
 */
export enum AggregationType {
    Avg = "avg",
    DateHistogram = "date_histogram",
    Filters = "filters",
    Histogram = "histogram",
    Max = "max",
    Min = "min",
    Missing = "missing",
    Nested = "nested",
    Range = "range",
    ReverseNested = "reverse_nested",
    Stats = "stats",
    Sum = "sum",
    Terms = "terms",
    TopHits = "top_hits",
}

/**
 * How the function score is combined with the main query score.
 *
 * How metadata signals combine with the lexical score.
 */
export enum BoostMode {
    Avg = "avg",
    Max = "max",
    Min = "min",
    Multiply = "multiply",
    Replace = "replace",
    Sum = "sum",
}

export interface FieldValueBoost {
    /**
     * Conditional logic (e.g., range constraints) to apply the boost only for certain values.
     */
    condition?: Condition;
    /**
     * Multiplier factor for the field value.
     */
    factor: number;
    /**
     * Numeric field name whose value will affect the score.
     */
    field: string;
    /**
     * Value to use if the field is missing on a document.
     */
    missing?: number;
    /**
     * Optional mathematical transformation to apply to the field value.
     */
    modifier?: Modifier;
}

/**
 * Conditional logic (e.g., range constraints) to apply the boost only for certain values.
 */
export interface Condition {
    range?: Range;
}

export interface Range {
    gt?:  number;
    gte?: number;
    lt?:  number;
    lte?: number;
}

/**
 * Optional mathematical transformation to apply to the field value.
 */
export enum Modifier {
    Ln = "ln",
    Ln1P = "ln1p",
    Ln2P = "ln2p",
    Log = "log",
    Log1P = "log1p",
    Log2P = "log2p",
    None = "none",
    Reciprocal = "reciprocal",
    Sqrt = "sqrt",
    Square = "square",
}

/**
 * Multipliers applied to different match types to control their relative importance.
 */
export interface MatchTypeBoostMultipliers {
    /**
     * Multiplier for exact match queries (term queries on .keyword fields)
     */
    exactMatchMultiplier?: number;
    /**
     * Multiplier for fuzzy match queries
     */
    fuzzyMatchMultiplier?: number;
    /**
     * Multiplier for phrase match queries
     */
    phraseMatchMultiplier?: number;
}

/**
 * High-level ranking algorithm for this asset. Defines lexical ranking stages first, then
 * bounded metadata signals.
 */
export interface RankingConfiguration {
    /**
     * Human-readable ranking algorithm identifier.
     */
    algorithm?: string;
    /**
     * DisMax tie breaker used between ranking stages. Keep low so broad context matches do not
     * overpower stronger name stages.
     */
    disMaxTieBreaker?: number;
    /**
     * Whether to use staged ranking for this asset. When disabled, legacy searchFields scoring
     * is used.
     */
    enabled?: boolean;
    /**
     * Bounded metadata signals used after lexical relevance.
     */
    signals?: RankingSignals;
    /**
     * Ordered lexical ranking stages. Earlier stages should represent stronger relevance
     * signals.
     */
    stages?: RankingStage[];
    /**
     * Language-neutral query words ignored by token-coverage ranking stages. These are unioned
     * with stopWordsByLanguage.
     */
    stopWords?: string[];
    /**
     * Language-keyed query words ignored by token-coverage ranking stages. Keys should match
     * search index mapping languages such as en, ru, zh, jp, or ja. Values are whole query
     * tokens only; language analyzers still perform the actual index/query tokenization.
     */
    stopWordsByLanguage?: { [key: string]: string[] };
}

/**
 * Bounded metadata signals used after lexical relevance.
 */
export interface RankingSignals {
    /**
     * How metadata signals combine with the lexical score.
     */
    boostMode?: BoostMode;
    /**
     * Metadata fields expected to contribute to signal scoring.
     */
    fields?: string[];
    /**
     * Maximum signal score added to lexical relevance. Keeps Tier and Usage as tie-breakers.
     */
    maxBoost?: number;
    /**
     * Human-readable explanation of how metadata signals should affect ranking.
     */
    purpose?: string;
    /**
     * How to combine metadata signal functions.
     */
    scoreMode?: ScoreMode;
}

/**
 * How to combine metadata signal functions.
 *
 * How to combine function scores if multiple boosts are applied.
 */
export enum ScoreMode {
    Avg = "avg",
    First = "first",
    Max = "max",
    Min = "min",
    Multiply = "multiply",
    Sum = "sum",
}

export interface RankingStage {
    /**
     * Fields queried by this stage.
     */
    fields: string[];
    /**
     * Query strategy for this ranking stage.
     */
    matchType?: StageMatchType;
    /**
     * Minimum significant-token coverage for tokenCoverage or fuzzy stages.
     */
    minimumShouldMatch?: string;
    /**
     * Stable stage name used in ranking debug output.
     */
    name: string;
    /**
     * Human-readable explanation of what this ranking stage is intended to do.
     */
    purpose?: string;
    /**
     * Stage-level score band. Higher stages should use materially higher weights than later
     * stages.
     */
    weight?: number;
}

/**
 * Query strategy for this ranking stage.
 */
export enum StageMatchType {
    Exact = "exact",
    Fuzzy = "fuzzy",
    Phrase = "phrase",
    Prefix = "prefix",
    Standard = "standard",
    TokenCoverage = "tokenCoverage",
}

export interface FieldBoost {
    /**
     * Relative boost factor for the above field.
     */
    boost?: number;
    /**
     * Field name to search/boost.
     */
    field: string;
    /**
     * Type of matching to use for this field. 'exact' uses term query for .keyword fields,
     * 'phrase' uses match_phrase, 'fuzzy' allows fuzzy matching, 'standard' uses the default
     * behavior.
     */
    matchType?: SearchFieldMatchType;
}

/**
 * Type of matching to use for this field. 'exact' uses term query for .keyword fields,
 * 'phrase' uses match_phrase, 'fuzzy' allows fuzzy matching, 'standard' uses the default
 * behavior.
 */
export enum SearchFieldMatchType {
    Exact = "exact",
    Fuzzy = "fuzzy",
    Phrase = "phrase",
    Standard = "standard",
}

export interface TermBoost {
    /**
     * Numeric boost factor to apply if a document has field==value.
     */
    boost: number;
    /**
     * The keyword field to match, e.g. tier.tagFQN, tags.tagFQN, certification.tagLabel.tagFQN,
     * etc.
     */
    field: string;
    /**
     * The exact keyword value to match in the above field.
     */
    value: string;
}

/**
 * Auth Provider Configuration.
 *
 * This schema defines the Auth Config.
 */
export interface AuthConfiguration {
    /**
     * Auth0 SSO Configuration
     */
    auth0?: Auth0SSOClientConfig;
    /**
     * Azure SSO Configuration
     */
    azure?: AzureSSOClientConfig;
    /**
     * Custom OIDC SSO Configuration
     */
    customOidc?: CustomOIDCSSOClientConfig;
    /**
     * Google SSO Configuration
     */
    google?: GoogleSSOClientConfig;
    /**
     * Okta SSO Configuration
     */
    okta?: OktaSSOClientConfig;
    /**
     * OpenMetadata SSO Configuration
     */
    openmetadata?: OpenMetadataJWTClientConfig;
}

/**
 * Auth0 SSO Configuration
 *
 * Auth0 SSO client security configs.
 */
export interface Auth0SSOClientConfig {
    /**
     * Auth0 Client ID.
     */
    clientId: string;
    /**
     * Auth0 Domain.
     */
    domain: string;
    /**
     * Auth0 Client Secret Key.
     */
    secretKey: string;
}

/**
 * Azure SSO Configuration
 *
 * Azure SSO Client security config to connect to OpenMetadata.
 */
export interface AzureSSOClientConfig {
    /**
     * Azure SSO Authority
     */
    authority: string;
    /**
     * Azure Client ID.
     */
    clientId: string;
    /**
     * Azure SSO client secret key
     */
    clientSecret: string;
    /**
     * Azure Client ID.
     */
    scopes: string[];
}

/**
 * Custom OIDC SSO Configuration
 *
 * Custom OIDC SSO client security configs.
 */
export interface CustomOIDCSSOClientConfig {
    /**
     * Custom OIDC Client ID.
     */
    clientId: string;
    /**
     * Custom OIDC Client Secret Key.
     */
    secretKey: string;
    /**
     * Custom OIDC token endpoint.
     */
    tokenEndpoint: string;
}

/**
 * Google SSO Configuration
 *
 * Google SSO client security configs.
 */
export interface GoogleSSOClientConfig {
    /**
     * Google SSO audience URL
     */
    audience?: string;
    /**
     * Google SSO client secret key path or contents.
     */
    secretKey: string;
}

/**
 * Okta SSO Configuration
 *
 * Okta SSO client security configs.
 */
export interface OktaSSOClientConfig {
    /**
     * Okta Client ID.
     */
    clientId: string;
    /**
     * Okta Service account Email.
     */
    email: string;
    /**
     * Okta org url.
     */
    orgURL: string;
    /**
     * Okta Private Key.
     */
    privateKey: string;
    /**
     * Okta client scopes.
     */
    scopes?: string[];
}

/**
 * OpenMetadata SSO Configuration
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
 * Auth Provider with which OpenMetadata service configured with.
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
 * This schema defines the Authentication Configuration.
 *
 * Authentication configuration
 */
export interface AuthenticationConfiguration {
    /**
     * Additional redirect URIs allowed for the login flow, beyond the callback URL and the
     * server's own callbacks. Each entry must exactly match the requested redirect URI (scheme,
     * host, port, path, query). Use this to allow browser-extension login redirects such as
     * 'https://<extension-id>.chromiumapp.org/<path>'.
     */
    additionalTrustedRedirectUris?: string[];
    /**
     * Authentication Authority
     */
    authority?: string;
    /**
     * Callback URL
     */
    callbackUrl?: string;
    /**
     * Client ID
     */
    clientId?: string;
    /**
     * Client Type
     */
    clientType?: ClientType;
    /**
     * JWT claim name containing the user's display name. Used only when emailClaim is
     * configured.
     */
    displayNameClaim?: string;
    /**
     * JWT claim name containing the user's email address. When omitted, OpenMetadata continues
     * using the legacy jwtPrincipalClaims flow for backward compatibility.
     */
    emailClaim?: string;
    /**
     * Enable automatic redirect from the sign-in page to the configured SSO provider.
     */
    enableAutoRedirect?: boolean;
    /**
     * Enable Self Sign Up
     */
    enableSelfSignup?: boolean;
    /**
     * Force secure flag on session cookies even when not using HTTPS directly. Enable this when
     * running behind a proxy/load balancer that handles SSL termination.
     */
    forceSecureSessionCookie?: boolean;
    /**
     * [DEPRECATED: Use 'emailClaim' instead] Use this claim from the JWT to identify the
     * principal/subject of the token. Defaults are sub, email, preferred_username, name, upn,
     * email_verified
     */
    jwtPrincipalClaims?: string[];
    /**
     * [DEPRECATED: Use 'emailClaim' and 'displayNameClaim' instead] Use these claims from the
     * JWT to identify the principal/subject and extract email. Format:
     * 'username:claim_name,email:claim_name'
     */
    jwtPrincipalClaimsMapping?: string[];
    /**
     * JWT claim name that contains team/department information. For SAML SSO, this is the
     * attribute name (e.g., 'department') from the SAML assertion. For JWT, this is the claim
     * name in the JWT token. The value from this claim will be used to automatically assign
     * users to matching teams in OpenMetadata during login.
     */
    jwtTeamClaimMapping?: string;
    /**
     * LDAP Configuration in case the Provider is LDAP
     */
    ldapConfiguration?: LDAPConfiguration;
    /**
     * Maximum number of active authenticated sessions allowed per user. When the limit is
     * exceeded, the least recently used active sessions are revoked. If unset, OpenMetadata
     * uses the default of 5.
     */
    maxActiveSessionsPerUser?: number;
    /**
     * Oidc Configuration for Confidential Client Type
     */
    oidcConfiguration?: OidcClientConfig;
    provider:           AuthProvider;
    /**
     * Custom OIDC Authentication Provider Name
     */
    providerName: string;
    /**
     * List of Public Key URLs
     */
    publicKeyUrls?: string[];
    /**
     * This is used by auth provider provide response as either id_token or code.
     */
    responseType?: ResponseType;
    /**
     * Saml Configuration that is applicable only when the provider is Saml
     */
    samlConfiguration?: SamlSSOClientConfig;
    /**
     * Validity for the authenticated session across all auth providers. Minimum is 3600
     * seconds. If unset, OpenMetadata falls back to the legacy OIDC-specific sessionExpiry when
     * present, then to the default 604800-second expiry.
     */
    sessionExpiry?: number;
    /**
     * Token Validation Algorithm to use.
     */
    tokenValidationAlgorithm?: TokenValidationAlgorithm;
}

/**
 * Client Type
 */
export enum ClientType {
    Confidential = "confidential",
    Public = "public",
}

/**
 * LDAP Configuration in case the Provider is LDAP
 *
 * LDAP Configuration
 */
export interface LDAPConfiguration {
    /**
     * All attribute name
     */
    allAttributeName?: string;
    /**
     * Roles should be reassign every time user login
     */
    authReassignRoles?: string[];
    /**
     * Json string of roles mapping between LDAP roles and Ranger roles
     */
    authRolesMapping?: string;
    /**
     * Password for LDAP Admin
     */
    dnAdminPassword: string;
    /**
     * Distinguished Admin name with search capabilities
     */
    dnAdminPrincipal: string;
    /**
     * Group Name attribute name
     */
    groupAttributeName?: string;
    /**
     * Group attribute value
     */
    groupAttributeValue?: string;
    /**
     * Group base distinguished name
     */
    groupBaseDN?: string;
    /**
     * Group Member Name attribute name
     */
    groupMemberAttributeName?: string;
    /**
     * LDAP server address without scheme(Example :- localhost)
     */
    host: string;
    /**
     * If enable need to give full dn to login
     */
    isFullDn?: boolean;
    /**
     * Email attribute name
     */
    mailAttributeName: string;
    /**
     * No of connection to create the pool with
     */
    maxPoolSize?: number;
    /**
     * Port of the server
     */
    port: number;
    /**
     * Enable transitive group membership resolution for Active Directory nested groups using
     * LDAP_MATCHING_RULE_IN_CHAIN.
     */
    recursiveGroupMembership?: boolean;
    /**
     * Admin role name
     */
    roleAdminName?: string;
    /**
     * LDAPS (secure LDAP) or LDAP
     */
    sslEnabled?: boolean;
    /**
     * Truststore Configuration
     */
    trustStoreConfig?: TruststoreConfig;
    /**
     * Truststore Type e.g. TrustAll, HostName, JVMDefault, CustomTrustStore.
     */
    truststoreConfigType?: TruststoreConfigType;
    /**
     * Truststore format e.g. PKCS12, JKS.
     */
    truststoreFormat?: string;
    /**
     * User base distinguished name
     */
    userBaseDN: string;
    /**
     * User Name attribute name
     */
    usernameAttributeName?: string;
}

/**
 * Truststore Configuration
 */
export interface TruststoreConfig {
    /**
     * CustomTrust Configuration
     */
    customTrustManagerConfig?: CustomTrustManagerConfig;
    /**
     * HostName Configuration
     */
    hostNameConfig?: HostNameConfig;
    /**
     * JVMDefault Configuration
     */
    jvmDefaultConfig?: JVMDefaultConfig;
    /**
     * TrustAll Configuration
     */
    trustAllConfig?: TrustAllConfig;
}

/**
 * CustomTrust Configuration
 */
export interface CustomTrustManagerConfig {
    /**
     * Examine validity dates of certificate
     */
    examineValidityDates?: boolean;
    /**
     * Truststore file format
     */
    trustStoreFileFormat?: string;
    /**
     * Truststore file password
     */
    trustStoreFilePassword?: string;
    /**
     * Truststore file path
     */
    trustStoreFilePath?: string;
    /**
     * list of host names to verify
     */
    verifyHostname?: boolean;
}

/**
 * HostName Configuration
 */
export interface HostNameConfig {
    /**
     * list of acceptable host names
     */
    acceptableHostNames?: string[];
    /**
     * Allow wildcards
     */
    allowWildCards?: boolean;
}

/**
 * JVMDefault Configuration
 */
export interface JVMDefaultConfig {
    /**
     * list of host names to verify
     */
    verifyHostname?: boolean;
}

/**
 * TrustAll Configuration
 */
export interface TrustAllConfig {
    /**
     * Examine validity dates of certificate
     */
    examineValidityDates?: boolean;
}

/**
 * Truststore Type e.g. TrustAll, HostName, JVMDefault, CustomTrustStore.
 */
export enum TruststoreConfigType {
    CustomTrustStore = "CustomTrustStore",
    HostName = "HostName",
    JVMDefault = "JVMDefault",
    TrustAll = "TrustAll",
}

/**
 * Oidc Configuration for Confidential Client Type
 *
 * Oidc client security configs.
 */
export interface OidcClientConfig {
    /**
     * Callback Url.
     */
    callbackUrl?: string;
    /**
     * Client Authentication Method.
     */
    clientAuthenticationMethod?: ClientAuthenticationMethod;
    /**
     * Custom Params.
     */
    customParams?: { [key: string]: any };
    /**
     * Disable PKCE.
     */
    disablePkce?: boolean;
    /**
     * Discovery Uri for the Client.
     */
    discoveryUri: string;
    /**
     * [DEPRECATED: ignored] Confidential OIDC sessions always end with the identity provider's:
     * each refresh redeems the provider's refresh token for the browser's next ID token, and a
     * refresh token the provider rejects ends the OpenMetadata session too.
     */
    endSessionWithProvider?: boolean;
    /**
     * Client ID.
     */
    id: string;
    /**
     * OIDC max_age authentication request parameter: the maximum time in seconds since the user
     * last actively authenticated at the identity provider. Leave empty so the identity
     * provider can reuse its own session; '0' is treated as unset. To force re-authentication
     * on every login, set prompt to 'login' instead.
     */
    maxAge?: string;
    /**
     * Max Clock Skew
     */
    maxClockSkew?: string;
    /**
     * Preferred Jws Algorithm.
     */
    preferredJwsAlgorithm?: string;
    /**
     * OIDC prompt authentication request parameter (for example 'login', 'consent' or
     * 'select_account'). Leaving it empty is recommended: OpenMetadata sends prompt=none on its
     * own when it re-authenticates a user silently.
     */
    prompt?: string;
    /**
     * Auth0 Client Secret Key.
     */
    responseType?: string;
    /**
     * Oidc Request Scopes.
     */
    scope?: string;
    /**
     * Client Secret.
     */
    secret: string;
    /**
     * Server Url.
     */
    serverUrl?: string;
    /**
     * Validity for the Session in case of confidential clients
     */
    sessionExpiry?: number;
    /**
     * Tenant in case of Azure.
     */
    tenant: string;
    /**
     * [DEPRECATED: ignored] OpenMetadata no longer issues its own token after OIDC
     * authentication: the browser presents the identity provider's ID token, whose lifetime the
     * provider sets.
     */
    tokenValidity?: number;
    /**
     * IDP type (Example Google,Azure).
     */
    type?: string;
    /**
     * Use Nonce.
     */
    useNonce?: string;
}

/**
 * Client Authentication Method.
 */
export enum ClientAuthenticationMethod {
    ClientSecretBasic = "client_secret_basic",
    ClientSecretJwt = "client_secret_jwt",
    ClientSecretPost = "client_secret_post",
    PrivateKeyJwt = "private_key_jwt",
}

/**
 * This is used by auth provider provide response as either id_token or code.
 *
 * Response Type
 */
export enum ResponseType {
    Code = "code",
    IDToken = "id_token",
}

/**
 * Saml Configuration that is applicable only when the provider is Saml
 *
 * SAML SSO client security configs.
 */
export interface SamlSSOClientConfig {
    /**
     * Get logs from the Library in debug mode
     */
    debugMode?: boolean;
    idp:        Idp;
    /**
     * Ordered list of SAML attribute names to check for display name. First available attribute
     * wins. Defaults to common OIDC/SAML attribute names.
     */
    samlDisplayNameAttributes?: string[];
    security?:                  Security;
    sp:                         SP;
}

/**
 * This schema defines defines the identity provider config.
 */
export interface Idp {
    /**
     * Authority URL (deprecated, use entityId instead).
     */
    authorityUrl?: string;
    /**
     * Identity Provider Entity ID usually same as the SSO login URL.
     */
    entityId: string;
    /**
     * IdP signing certificate(s): a PEM certificate or concatenated PEM bundle; a single base64
     * DER certificate is also accepted. Saving requires at least one currently valid
     * certificate. At runtime every configured certificate is trusted, including expired and
     * future rollover ones, so remove a retired key explicitly.
     */
    idpX509Certificate?: string;
    /**
     * Name ID format for SAML assertions
     */
    nameId?: string;
    /**
     * SSO Login URL.
     */
    ssoLoginUrl: string;
}

/**
 * This schema defines defines the security config for SAML.
 */
export interface Security {
    /**
     * KeyStore Alias
     */
    keyStoreAlias?: string;
    /**
     * KeyStore File Path
     */
    keyStoreFilePath?: string;
    /**
     * KeyStore Password
     */
    keyStorePassword?: string;
    /**
     * Encrypt Name Id while sending requests from SP.
     */
    sendEncryptedNameId?: boolean;
    /**
     * Sign the Authn Request while sending.
     */
    sendSignedAuthRequest?: boolean;
    /**
     * Want the Metadata of this SP to be signed.
     */
    signSpMetadata?: boolean;
    /**
     * Enable strict SAML protocol checks and the Want Messages Signed / Want Assertions Signed
     * policies. Require Encrypted Assertions applies independently of strict mode.
     */
    strictMode?: boolean;
    /**
     * Lifetime in seconds of the OpenMetadata JWT issued after SAML authentication.
     */
    tokenValidity?: number;
    /**
     * In case of strict mode whether to validate XML format.
     */
    validateXml?: boolean;
    /**
     * Reject plaintext assertions even when Strict Mode is off. Optional and disabled by
     * default. Requires an SP private key and matching certificate; configure token encryption
     * at the IdP too. Providing an SP key alone does not require encryption.
     */
    wantAssertionEncrypted?: boolean;
    /**
     * SP requires the assertions received to be signed.
     */
    wantAssertionsSigned?: boolean;
    /**
     * SP requires the messages received to be signed.
     */
    wantMessagesSigned?: boolean;
}

/**
 * This schema defines defines the identity provider config.
 */
export interface SP {
    /**
     * Assertion Consumer URL.
     */
    acs: string;
    /**
     * Service Provider Entity ID usually same as the SSO login URL.
     */
    callback: string;
    /**
     * Service Provider Entity ID.
     */
    entityId: string;
    /**
     * Sp Private Key for Signing and Encryption Only
     */
    spPrivateKey?: string;
    /**
     * X509 Certificate
     */
    spX509Certificate?: string;
}

/**
 * Token Validation Algorithm to use.
 */
export enum TokenValidationAlgorithm {
    Es256 = "ES256",
    Es384 = "ES384",
    Es512 = "ES512",
    Rs256 = "RS256",
    Rs384 = "RS384",
    Rs512 = "RS512",
}

/**
 * This schema defines the Authorization Configuration.
 *
 * Authorization configuration
 */
export interface AuthorizerConfiguration {
    /**
     * List of email addresses that should be granted admin privileges. Preferred over
     * adminPrincipals.
     */
    adminEmails?: string[];
    /**
     * [DEPRECATED: Use 'adminEmails' instead] List of unique admin principals.
     */
    adminPrincipals?: string[];
    /**
     * [DEPRECATED: Use 'allowedEmailDomains' instead] Allowed Domains to access.
     */
    allowedDomains?: string[];
    /**
     * List of email domains allowed to authenticate. If empty, all domains are allowed.
     */
    allowedEmailDomains?: string[];
    /**
     * List of unique email domains that are allowed to signup on the platforms
     */
    allowedEmailRegistrationDomains?: string[];
    /**
     * Email domain used for system-created bots (e.g., ingestion-bot@{botDomain}).
     */
    botDomain?: string;
    /**
     * [DEPRECATED] List of unique bot principals.
     */
    botPrincipals?: string[];
    /**
     * Class Name for authorizer.
     */
    className: string;
    /**
     * Filter for the request authorization.
     */
    containerRequestFilter: string;
    /**
     * Default role assigned to new OAuth users during self-signup. If not specified, users will
     * be created without roles.
     */
    defaultOAuthRole?: string;
    /**
     * Deprecated — has no effect (ADR:2026-10-26-push-feed-handshakes-always-authenticate).
     * Socket handshakes are always authenticated under every configuration.
     */
    enableSecureSocketConnection: boolean;
    /**
     * [DEPRECATED: Use 'allowedEmailDomains' instead] Enable Enforce Principal Domain.
     */
    enforcePrincipalDomain?: boolean;
    /**
     * [DEPRECATED: Use 'botDomain' for bots, 'allowedEmailDomains' for domain restrictions]
     * Domain to use for constructing email addresses.
     */
    principalDomain?: string;
    /**
     * List of unique principals used as test users. **NOTE THIS IS ONLY FOR TEST SETUP AND NOT
     * TO BE USED IN PRODUCTION SETUP**
     */
    testPrincipals?: string[];
    /**
     * Use Roles from Provider
     */
    useRolesFromProvider?: boolean;
}

/**
 * AWS IAM authentication configuration for OpenSearch. IAM auth must be explicitly enabled.
 * When enabled, uses standard AWS environment variables or configured credentials.
 */
export interface Aws {
    /**
     * Enable AWS IAM authentication for OpenSearch. When enabled, requires region to be
     * configured. Defaults to false for backward compatibility.
     */
    enabled?: boolean;
    /**
     * AWS service name for signing (es for Elasticsearch/OpenSearch, aoss for OpenSearch
     * Serverless)
     */
    serviceName?: string;
    [property: string]: any;
}

/**
 * Settings for finding and judging conflicting definitions.
 */
export interface Conflicts {
    /**
     * Maximum new definition pairs the conflict judge assesses per analysis run. Pairs over the
     * cap wait for later runs, and 0 turns judging off.
     */
    maxJudgedPerRun?: number;
    /**
     * Maximum changed definitions the look-alike search reads per analysis run. Remaining
     * definitions are searched in later runs, and 0 turns look-alike search off.
     */
    maxSearchedPerRun?: number;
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

export enum DefaultAppMode {
    AI = "ai",
    Classic = "classic",
}

export enum DefaultColumnOrder {
    Alphabetical = "alphabetical",
    SourceOrder = "sourceOrder",
}

/**
 * Tenant-wide default time format for UI display.
 */
export enum DefaultTimeFormat {
    The12H = "12h",
    The24H = "24h",
}

/**
 * Semantics rule defined in the data contract.
 */
export interface SemanticsRule {
    /**
     * Description of the semantics rule.
     */
    description: string;
    /**
     * Indicates if the semantics rule is enabled.
     */
    enabled: boolean;
    /**
     * Type of the entity to which this semantics rule applies.
     */
    entityType?: string;
    /**
     * List of entities to ignore for this semantics rule.
     */
    ignoredEntities?: string[];
    /**
     * Whether this rule was inherited from a Data Product.
     */
    inherited?: boolean;
    /**
     * JSON Tree to represents rule in UI.
     */
    jsonTree?: string;
    /**
     * Name of the semantics rule.
     */
    name:      string;
    provider?: ProviderType;
    /**
     * Definition of the semantics rule.
     */
    rule: string;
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

export enum EventTypeFilter {
    Abort = "ABORT",
    Complete = "COMPLETE",
    Fail = "FAIL",
    Other = "OTHER",
    Running = "RUNNING",
    Start = "START",
}

/**
 * Used to set up the Workflow Executor Settings.
 */
export interface ExecutorConfiguration {
    /**
     * The interval in milliseconds to acquire async jobs. Default: 1 second. Keep this low so
     * user-facing workflow tasks (e.g. Glossary Term approval) appear within seconds of the
     * triggering entity change instead of waiting a full polling cycle.
     */
    asyncJobAcquisitionInterval?: number;
    /**
     * Default worker Pool Size. The Workflow Executor by default has this amount of workers.
     */
    corePoolSize?: number;
    /**
     * The amount of time a Job gets locked before being retried. Default: 15 Days. This avoids
     * jobs that takes too long to run being retried while running.
     */
    jobLockTimeInMillis?: number;
    /**
     * Maximum worker Pool Size. The Workflow Executor could grow up to this number of workers.
     */
    maxPoolSize?: number;
    /**
     * Amount of Tasks that can be queued to be picked up by the Workflow Executor.
     */
    queueSize?: number;
    /**
     * The amount of Tasks that the Workflow Executor is able to pick up each time it looks for
     * more.
     */
    tasksDuePerAcquisition?: number;
    /**
     * The interval in milliseconds to acquire timer jobs. Default: 5 seconds. Timer jobs
     * (due-date escalations, etc.) are less latency-sensitive than async jobs but still benefit
     * from quick pickup.
     */
    timerJobAcquisitionInterval?: number;
}

/**
 * Minimum evidence before a fix is proposed.
 */
export interface FixThresholds {
    /**
     * Conversations.
     */
    minConversations?: number;
    /**
     * Distinct users.
     */
    minUsers?: number;
}

export interface GlobalSettings {
    /**
     * List of global aggregations to include in the search query.
     */
    aggregations?: Aggregation[];
    /**
     * Deprecated and ignored. Search enforcement moved to
     * rbacPreferences.policyEnforcement.search (/api/v1/rbac/preferences). Kept only so search
     * settings stored before the move still deserialize.
     */
    enableAccessControl?: boolean;
    /**
     * Index table columns as standalone search documents in the column search index. Disabling
     * it stops column indexing and deletes the column search index; enabling it creates the
     * index again, and a reindex of tables fills it.
     */
    enableColumnIndexing?: boolean;
    /**
     * Optional list of numeric field-based boosts applied globally.
     */
    fieldValueBoosts?: FieldValueBoost[];
    /**
     * Which fields to highlight by default.
     */
    highlightFields?: string[];
    /**
     * Weight for BM25 keyword search in hybrid search (0.0-1.0)
     */
    keywordWeight?:     number;
    maxAggregateSize?:  number;
    maxAnalyzedOffset?: number;
    maxResultHits?:     number;
    /**
     * Weight for semantic vector search in hybrid search (0.0-1.0)
     */
    semanticWeight?: number;
    /**
     * List of field=value term-boost rules that apply only to this asset.
     */
    termBoosts?: TermBoost[];
}

/**
 * Performance configuration for lineage graph builder.
 *
 * Configuration for lineage graph performance and scalability
 */
export interface GraphPerformanceConfig {
    /**
     * Cache time-to-live in seconds
     */
    cacheTTLSeconds?: number;
    /**
     * Enable caching for small/medium graphs
     */
    enableCaching?: boolean;
    /**
     * Enable progress tracking for long-running queries
     */
    enableProgressTracking?: boolean;
    /**
     * Batch size for fetching large graph nodes
     */
    largeGraphBatchSize?: number;
    /**
     * Maximum number of graphs to cache
     */
    maxCachedGraphs?: number;
    /**
     * Maximum nodes to keep in memory before switching to streaming
     */
    maxInMemoryNodes?: number;
    /**
     * Batch size for fetching medium graph nodes
     */
    mediumGraphBatchSize?: number;
    /**
     * Node count threshold for medium graphs (optimized batching)
     */
    mediumGraphThreshold?: number;
    /**
     * Report progress every N nodes processed
     */
    progressReportInterval?: number;
    /**
     * Scroll context timeout in minutes
     */
    scrollTimeoutMinutes?: number;
    /**
     * Batch size for fetching small graph nodes from search backend
     */
    smallGraphBatchSize?: number;
    /**
     * Node count threshold for small graphs (eligible for caching)
     */
    smallGraphThreshold?: number;
    /**
     * Batch size for streaming very large graphs
     */
    streamingBatchSize?: number;
    /**
     * Use Elasticsearch/OpenSearch scroll API for large result sets
     */
    useScrollForLargeGraphs?: boolean;
}

/**
 * Used to set up the History CleanUp Settings.
 */
export interface HistoryCleanUpConfiguration {
    /**
     * Batch size used when cleaning up Flowable History data
     */
    batchSize?: number;
    /**
     * Cleans the Workflow Task that were finished, after given number of days.
     */
    cleanAfterNumberOfDays?: number;
    /**
     * Cron expression used by Flowable's history cleaning job
     * (setHistoryCleaningTimeCycleConfig). For example: '0 0 1 * * ?' runs daily at 01:00, '0 *
     * * ? * *' runs every minute (testing only).
     */
    timeCycleConfig?: string;
}

/**
 * Lineage Layer.
 *
 * Lineage Layers
 */
export enum LineageLayer {
    ArchitectureLayer = "ArchitectureLayer",
    ColumnLevelLineage = "ColumnLevelLineage",
    DataObservability = "DataObservability",
    EntityLineage = "EntityLineage",
}

/**
 * Configuration for pipeline log storage. If not specified, uses default log storage
 * through the pipeline service client.
 *
 * Configuration for pipeline log storage
 */
export interface LogStorageConfiguration {
    /**
     * AWS credentials configuration
     */
    awsConfig?: AWSCredentials;
    /**
     * S3 bucket name for storing logs (required for S3 type)
     */
    bucketName?: string;
    /**
     * How often the sweeper wakes up to check for abandoned streams
     */
    cleanupIntervalMinutes?: number;
    /**
     * Triggers an out-of-band flush when pendingFlush exceeds this size
     */
    earlyFlushWatermarkBytes?: number;
    /**
     * Deprecated and ignored. Pipelines store their logs in S3 whenever the type is s3
     * (ADR:2026-11-10-s3-log-storage-drives-streamable-logs).
     */
    enabled?: boolean;
    /**
     * Enable server-side encryption for S3 objects
     */
    enableServerSideEncryption?: boolean;
    /**
     * Number of days after which logs are automatically deleted (0 means no expiration)
     */
    expirationDays?: number;
    /**
     * KMS Key ID for server-side encryption (if applicable)
     */
    kmsKeyId?: string;
    /**
     * Maximum number of concurrent log streams allowed
     */
    maxConcurrentStreams?: number;
    /**
     * Periodic cadence for flushing pendingFlush to partial.txt
     */
    partialFlushIntervalMinutes?: number;
    /**
     * Emit an alerting metric after this many consecutive failed flushes for a stream
     */
    pendingFlushAlertAfterFailures?: number;
    /**
     * S3 key prefix for organizing logs
     */
    prefix?: string;
    /**
     * Server-side encryption algorithm (if applicable)
     */
    sseAlgorithm?: SSEAlgorithm;
    /**
     * S3 storage class for log objects
     */
    storageClass?: StorageClass;
    /**
     * Idle threshold in minutes before the abandoned-run sweeper finalizes a stream
     */
    streamTimeoutMinutes?: number;
    /**
     * Type of log storage implementation
     */
    type: LogStorageConfigurationType;
}

/**
 * AWS credentials configuration
 *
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
 * Server-side encryption algorithm (if applicable)
 */
export enum SSEAlgorithm {
    Aes256 = "AES256",
    AwsKms = "aws:kms",
}

/**
 * S3 storage class for log objects
 */
export enum StorageClass {
    DeepArchive = "DEEP_ARCHIVE",
    Glacier = "GLACIER",
    IntelligentTiering = "INTELLIGENT_TIERING",
    OnezoneIa = "ONEZONE_IA",
    Standard = "STANDARD",
    StandardIa = "STANDARD_IA",
}

/**
 * Type of log storage implementation
 */
export enum LogStorageConfigurationType {
    Default = "default",
    S3 = "s3",
}

/**
 * This schema defines the parameters that can be passed for a Test Case.
 */
export interface MetricConfigurationDefinition {
    dataType?: DataType;
    /**
     * If true, the metric will not be computed for the data type.
     */
    disabled?: boolean;
    metrics?:  MetricType[];
}

/**
 * This enum defines the type of data stored in a column.
 */
export enum DataType {
    AggState = "AGG_STATE",
    Aggregatefunction = "AGGREGATEFUNCTION",
    Array = "ARRAY",
    Bigint = "BIGINT",
    Binary = "BINARY",
    Bit = "BIT",
    Bitmap = "BITMAP",
    Blob = "BLOB",
    Boolean = "BOOLEAN",
    Bytea = "BYTEA",
    Byteint = "BYTEINT",
    Bytes = "BYTES",
    CIDR = "CIDR",
    Char = "CHAR",
    Clob = "CLOB",
    Date = "DATE",
    Datetime = "DATETIME",
    Datetimerange = "DATETIMERANGE",
    Decimal = "DECIMAL",
    Double = "DOUBLE",
    Enum = "ENUM",
    Error = "ERROR",
    Fixed = "FIXED",
    Float = "FLOAT",
    Geography = "GEOGRAPHY",
    Geometry = "GEOMETRY",
    Heirarchy = "HEIRARCHY",
    Hierarchyid = "HIERARCHYID",
    Hll = "HLL",
    Hllsketch = "HLLSKETCH",
    Image = "IMAGE",
    Inet = "INET",
    Int = "INT",
    Interval = "INTERVAL",
    Ipv4 = "IPV4",
    Ipv6 = "IPV6",
    JSON = "JSON",
    Kpi = "KPI",
    Largeint = "LARGEINT",
    Long = "LONG",
    Longblob = "LONGBLOB",
    Lowcardinality = "LOWCARDINALITY",
    Macaddr = "MACADDR",
    Map = "MAP",
    Measure = "MEASURE",
    MeasureHidden = "MEASURE HIDDEN",
    MeasureVisible = "MEASURE VISIBLE",
    Mediumblob = "MEDIUMBLOB",
    Mediumtext = "MEDIUMTEXT",
    Money = "MONEY",
    Ntext = "NTEXT",
    Null = "NULL",
    Number = "NUMBER",
    Numeric = "NUMERIC",
    PGLsn = "PG_LSN",
    PGSnapshot = "PG_SNAPSHOT",
    Point = "POINT",
    Polygon = "POLYGON",
    QuantileState = "QUANTILE_STATE",
    Record = "RECORD",
    Rowid = "ROWID",
    Set = "SET",
    Smallint = "SMALLINT",
    Spatial = "SPATIAL",
    String = "STRING",
    Struct = "STRUCT",
    Super = "SUPER",
    Table = "TABLE",
    Text = "TEXT",
    Time = "TIME",
    Timestamp = "TIMESTAMP",
    Timestampz = "TIMESTAMPZ",
    Tinyint = "TINYINT",
    Tsquery = "TSQUERY",
    Tsvector = "TSVECTOR",
    Tuple = "TUPLE",
    TxidSnapshot = "TXID_SNAPSHOT",
    UUID = "UUID",
    Uint = "UINT",
    Union = "UNION",
    Unknown = "UNKNOWN",
    Varbinary = "VARBINARY",
    Varchar = "VARCHAR",
    Variant = "VARIANT",
    XML = "XML",
    Year = "YEAR",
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
 * Reusable units and initial selections for the metric creation form.
 */
export interface MetricSettings {
    /**
     * Additional measurement units stored on metrics as OTHER with a custom unit.
     */
    customUnits?:        string[];
    defaultGranularity?: MetricGranularity;
    defaultType?:        DefaultTypeEnum;
    /**
     * A built-in measurement unit code or a reusable unit name.
     */
    defaultUnit?: string;
}

/**
 * This schema defines the type of Metric's granularity.
 */
export enum MetricGranularity {
    Day = "DAY",
    Hour = "HOUR",
    Minute = "MINUTE",
    Month = "MONTH",
    Quarter = "QUARTER",
    Second = "SECOND",
    Week = "WEEK",
    Year = "YEAR",
}

/**
 * This schema defines the type of Metric.
 */
export enum DefaultTypeEnum {
    Average = "AVERAGE",
    Conversion = "CONVERSION",
    Count = "COUNT",
    Cumulative = "CUMULATIVE",
    Derived = "DERIVED",
    Max = "MAX",
    Median = "MEDIAN",
    Min = "MIN",
    Mode = "MODE",
    Other = "OTHER",
    Percentage = "PERCENTAGE",
    Ratio = "RATIO",
    Simple = "SIMPLE",
    StandardDeviation = "STANDARD_DEVIATION",
    Sum = "SUM",
    Variance = "VARIANCE",
}

/**
 * Configuration for natural language search capabilities
 */
export interface NaturalLanguageSearch {
    /**
     * Enable or disable natural language search
     */
    enabled?: boolean;
    /**
     * NLQ filter extractor cache and prompt tuning.
     */
    filterExtractor?: FilterExtractor;
    /**
     * Hybrid search runtime tuning combining BM25 keyword and KNN semantic queries.
     */
    hybridSearch?: HybridSearch;
    /**
     * Weight for BM25 keyword search results in hybrid search (0.0-1.0)
     */
    keywordWeight?: number;
    /**
     * Multiplier applied to k when computing num_candidates for Elasticsearch kNN vector
     * search. num_candidates = max(k * multiplier, 100), clamped to Elasticsearch's engine
     * maximum of 10,000. Higher values improve recall at the cost of latency. Defaults to 2.
     */
    knnNumCandidatesMultiplier?: number;
    /**
     * Fully qualified class name of the NLQService implementation to use
     */
    providerClass?: string;
    /**
     * Enable or disable semantic search using vector embeddings
     */
    semanticSearchEnabled?: boolean;
    /**
     * Weight for semantic vector search results in hybrid search (0.0-1.0)
     */
    semanticWeight?: number;
}

/**
 * NLQ filter extractor cache and prompt tuning.
 */
export interface FilterExtractor {
    /**
     * Cache TTL in minutes for NLQ filter extraction results.
     */
    cacheExpiryMinutes?: number;
    /**
     * Max number of entries in the NLQ filter extraction result cache.
     */
    cacheMaxSize?: number;
    /**
     * Max sample values shown per filter category in the system prompt.
     */
    maxSampleValues?: number;
    /**
     * Maximum tokens the model may generate for NLQ filter extraction.
     */
    maxTokens?: number;
    /**
     * Optional model override for NLQ filter extraction. Leave empty to use the model from
     * llmConfiguration.
     */
    modelId?: string;
    /**
     * Sampling temperature for NLQ filter extraction.
     */
    temperature?: number;
    /**
     * Per-call timeout in seconds for NLQ filter extraction completion.
     */
    timeoutSeconds?: number;
}

/**
 * Hybrid search runtime tuning combining BM25 keyword and KNN semantic queries.
 */
export interface HybridSearch {
    /**
     * Highlight fragment size (characters) for hybrid search hits.
     */
    fragmentSize?: number;
    /**
     * Maximum number of query terms forwarded to the shard-fair keyword sub-query.
     */
    maxQueryTerms?: number;
    /**
     * Number of documents each leg of a hybrid search retrieves before the legs are fused.
     */
    paginationDepth?: number;
    /**
     * Ignored. Hybrid search no longer uses an OpenSearch search pipeline; the key is kept so
     * that configuration files that still set it keep loading.
     */
    searchPipeline?: string;
    /**
     * Minimum score threshold for the semantic (KNN) sub-query results.
     */
    semanticScoreThreshold?: number;
}

/**
 * Configuration for Natural Language Query capabilities
 */
export interface NlqConfiguration {
    entitySpecificInstructions?: EntitySpecificInstruction[];
    examples?:                   QueryExample[];
    /**
     * Guidelines for querying custom properties in extension fields
     */
    extensionFieldGuidelines?: ExtensionFieldGuidelines;
    globalInstructions?:       PromptSection[];
    /**
     * Configuration for including Elasticsearch mapping information in prompts
     */
    mappingConfiguration?: MappingConfiguration;
    /**
     * Base prompt template for the NLQ system. Use {{INSTRUCTIONS}} where entity-specific
     * instructions should appear.
     */
    promptTemplate?: string;
    [property: string]: any;
}

export interface EntitySpecificInstruction {
    /**
     * Entity type this instruction applies to (e.g., 'table', 'dashboard')
     */
    entityType: string;
    sections:   PromptSection[];
    [property: string]: any;
}

export interface PromptSection {
    /**
     * The content for this section of the prompt
     */
    content: string;
    /**
     * Display order for this section (lower numbers appear first)
     */
    order?: number;
    /**
     * Section name (e.g., 'CRITICAL FIELD CORRECTIONS', 'QUERY PATTERNS')
     */
    section: string;
    [property: string]: any;
}

export interface QueryExample {
    /**
     * Human-readable description of the example query
     */
    description?: string;
    /**
     * Entity types this example applies to (empty array = all types)
     */
    entityTypes?: string[];
    /**
     * The corresponding Elasticsearch query
     */
    esQuery: string;
    /**
     * Natural language query example
     */
    query: string;
    [property: string]: any;
}

/**
 * Guidelines for querying custom properties in extension fields
 */
export interface ExtensionFieldGuidelines {
    examples?: QueryExample[];
    /**
     * Title for the extension field guidelines section
     */
    header:   string;
    sections: GuidelineSection[];
    [property: string]: any;
}

export interface GuidelineSection {
    guidelines: string[];
    /**
     * Section title (e.g., 'For EntityReference type custom properties')
     */
    title: string;
    [property: string]: any;
}

/**
 * Configuration for including Elasticsearch mapping information in prompts
 */
export interface MappingConfiguration {
    /**
     * Specific guidance for interpreting field patterns in the mapping
     */
    fieldInterpretations?: FieldInterpretation[];
    /**
     * Whether to include mapping information in the prompts
     */
    includeMappings?: boolean;
    mappingSection?:  TitleSection;
    [property: string]: any;
}

export interface FieldInterpretation {
    /**
     * How to interpret and query this field pattern
     */
    explanation: string;
    /**
     * Field pattern to match (e.g., 'tags.tagFQN')
     */
    pattern: string;
    [property: string]: any;
}

export interface TitleSection {
    /**
     * Description text for the section
     */
    description?: string;
    /**
     * Position of this section in the prompt (lower numbers appear first)
     */
    order?: number;
    /**
     * Title for the section
     */
    title?: string;
    [property: string]: any;
}

/**
 * Set how owners from OpenLineage job ownership facets update Pipeline owners. In replace
 * mode, resolved owners from the current event replace existing owners. In append mode,
 * resolved owners are appended to active existing Pipeline owners.
 */
export enum OwnershipUpdateMode {
    Append = "append",
    Replace = "replace",
}

/**
 * Pipeline View Mode for Lineage.
 *
 * Determines the view mode for pipelines in lineage.
 */
export enum PipelineViewMode {
    Edge = "Edge",
    Node = "Node",
}

/**
 * Settings for the Policy Agent batch coordinator that clubs concurrent Data Access Request
 * grants into a single ingestion run per pipeline.
 */
export interface PolicyAgentConfiguration {
    /**
     * Maximum number of policies clubbed into a single Policy Agent ingestion run. Pending
     * requests beyond this are picked up by the next window.
     */
    batchMaxSize?: number;
    /**
     * The batch window: how often (in seconds) the scheduler triggers the Policy Agent
     * coordinator to drain accumulated grant requests and fire one clubbed ingestion run per
     * pipeline. Typically 60-300 (1-5 minutes). All Data Access Requests that arrive within a
     * window are clubbed into the next run. Lower = lower latency but more Argo runs; higher =
     * fewer runs, more clubbing.
     */
    batchWindowSeconds?: number;
    /**
     * Size of the worker pool that runs clubbed Policy Agent batches. Each in-flight batch (one
     * per distinct pipeline) holds one worker while it polls its run to completion, so this
     * bounds how many distinct services can provision concurrently. Raise it for deployments
     * with many services receiving Data Access Requests at once.
     */
    batchWorkerThreads?: number;
    /**
     * Interval (seconds) at which the batch coordinator polls a Policy Agent ingestion run for
     * completion. The Data Access Request workflow node itself does not poll — it is signalled
     * (pushed) when the run finishes, with a safety timer as the fallback.
     */
    pollingIntervalSeconds?: number;
}

/**
 * One toggle per surface that returns metadata. A surface left out is not enforced.
 */
export interface PolicyEnforcement {
    /**
     * Hide knowledge graph nodes and relationships the caller is not allowed to view, by
     * pushing the caller's policies down to Fuseki.
     */
    knowledgeGraph?: PolicyEnforcementToggle;
    /**
     * Filter list endpoints (GET /api/v1/tables, /dashboards, ...) in SQL compiled from the
     * caller's policies. When off, each listed row is checked one at a time after the query.
     */
    listApis?: PolicyEnforcementToggle;
    /**
     * Filter search results, autocomplete and Explore by the caller's roles and policies
     * (/api/v1/search/query, /api/v1/search/suggest).
     */
    search?: PolicyEnforcementToggle;
}

/**
 * Hide knowledge graph nodes and relationships the caller is not allowed to view, by
 * pushing the caller's policies down to Fuseki.
 *
 * Whether roles and policies are enforced on one surface.
 *
 * Filter list endpoints (GET /api/v1/tables, /dashboards, ...) in SQL compiled from the
 * caller's policies. When off, each listed row is checked one at a time after the query.
 *
 * Filter search results, autocomplete and Explore by the caller's roles and policies
 * (/api/v1/search/query, /api/v1/search/suggest).
 */
export interface PolicyEnforcementToggle {
    /**
     * Enforce the caller's roles and policies on this surface.
     */
    enabled: boolean;
}

/**
 * Who sees sample questions.
 */
export interface Privacy {
    /**
     * Who sees sample questions.
     */
    sampleVisibility?: SampleVisibility;
}

/**
 * Who sees sample questions.
 */
export enum SampleVisibility {
    Admins = "ADMINS",
    Nobody = "NOBODY",
}

/**
 * A SPARQL query saved by a user or curated as an installation query template.
 */
export interface SavedSparqlQuery {
    /**
     * Preferred result serialization.
     */
    format: Format;
    /**
     * Stable identifier for the saved query.
     */
    id: string;
    /**
     * Preferred inference level.
     */
    inference: Inference;
    /**
     * Display name for the saved query.
     */
    name: string;
    /**
     * Ontology the query was saved in. Ontology Studio lists a query only in its own ontology;
     * absent for a query saved outside one.
     */
    ontologyId?: string;
    /**
     * SPARQL query body.
     */
    query: string;
    /**
     * Time the query was last saved, in Unix epoch milliseconds.
     */
    savedAt: number;
}

/**
 * Preferred result serialization.
 */
export enum Format {
    CSV = "csv",
    JSON = "json",
    Jsonld = "jsonld",
    Ntriples = "ntriples",
    Rdfxml = "rdfxml",
    Tsv = "tsv",
    Turtle = "turtle",
    XML = "xml",
}

/**
 * Preferred inference level.
 */
export enum Inference {
    Custom = "custom",
    None = "none",
    Owl = "owl",
    Rdfs = "rdfs",
}

/**
 * Definition of a glossary term relation type.
 */
export interface GlossaryTermRelationType {
    /**
     * Preset cardinality for this relation type. CUSTOM lets you set explicit source/target
     * maxima.
     */
    cardinality?: RelationCardinality;
    /**
     * Category of the relation.
     */
    category: RelationCategory;
    /**
     * Hex color code for visualizing this relation type in graphs (e.g., '#1890ff').
     */
    color?: string;
    /**
     * Description of what this relation type represents.
     */
    description?: string;
    /**
     * Display name for the relation type.
     */
    displayName: string;
    /**
     * Glossary term FQNs (or external class IRIs) a source term must be typed as for this
     * relation. Empty means unconstrained. Stored for RDF round-trip and optional validation;
     * not enforced by default.
     */
    domain?: string[];
    /**
     * Name of the inverse relation type (e.g., 'narrower' for 'broader'). Null for symmetric
     * relations.
     */
    inverseRelation?: string;
    /**
     * Whether the relation is asymmetric (A relates B implies B does not relate A).
     */
    isAsymmetric?: boolean;
    /**
     * Whether relations can be created between terms in different glossaries.
     */
    isCrossGlossaryAllowed?: boolean;
    /**
     * Whether the relation is functional (a source term has at most one target).
     */
    isFunctional?: boolean;
    /**
     * Whether the relation is inverse-functional (a target term has at most one source).
     */
    isInverseFunctional?: boolean;
    /**
     * Whether the relation is irreflexive (no term relates to itself).
     */
    isIrreflexive?: boolean;
    /**
     * Whether the relation is reflexive (every term relates to itself).
     */
    isReflexive?: boolean;
    /**
     * Whether the relation is symmetric (A relates B implies B relates A).
     */
    isSymmetric?: boolean;
    /**
     * Whether this is a system-defined relation type (cannot be deleted).
     */
    isSystemDefined?: boolean;
    /**
     * Whether the relation is transitive (A relates B, B relates C implies A relates C).
     */
    isTransitive?: boolean;
    /**
     * Unique name of the relation type (e.g., 'broader', 'synonym').
     */
    name: string;
    /**
     * Glossary term FQNs (or external class IRIs) a target term must be typed as for this
     * relation. Empty means unconstrained. Stored for RDF round-trip and optional validation;
     * not enforced by default.
     */
    range?: string[];
    /**
     * RDF predicate URI for this relation (e.g., 'skos:broader').
     */
    rdfPredicate?: string;
    /**
     * Maximum number of relations of this type that can originate from a term. Null means
     * unbounded.
     */
    sourceMax?: number | null;
    /**
     * Maximum number of relations of this type that can target a term. Null means unbounded.
     */
    targetMax?: number | null;
}

/**
 * Preset cardinality for this relation type. CUSTOM lets you set explicit source/target
 * maxima.
 *
 * Preset cardinality for term-to-term relations.
 */
export enum RelationCardinality {
    Custom = "CUSTOM",
    ManyToMany = "MANY_TO_MANY",
    ManyToOne = "MANY_TO_ONE",
    OneToMany = "ONE_TO_MANY",
    OneToOne = "ONE_TO_ONE",
}

/**
 * Category of the relation.
 *
 * Category of the relation type.
 */
export enum RelationCategory {
    Associative = "associative",
    Equivalence = "equivalence",
    Hierarchical = "hierarchical",
}

/**
 * Used to set up the History CleanUp Settings.
 */
export interface RunTimeCleanUpConfiguration {
    /**
     * Batch size used when cleaning up Flowable Run Time data
     */
    batchSize?: number;
}

/**
 * Whether to enable sample data collection at the platform level. This setting will
 * override the source configuration.
 *
 * Define the configuration for sample data ingestion at the platform level. This
 * configuration will override the source-level configuration for sample data collection.
 */
export interface SampleDataIngestionConfig {
    /**
     * Allows OpenMetadata to read the sample data. This setting won't save the sample data but
     * sample data will temporarily be brought in OpenMetadata infrastructure for processing. If
     * reading is disabled but storing is enabled, reading will be enabled by default.
     */
    readSampleData?: boolean;
    /**
     * Allows OpenMetadata to store the sample data. This setting will override the source
     * configuration.
     */
    storeSampleData?: boolean;
}

/**
 * This schema defines the language options available for search index mappings.
 */
export enum SearchIndexMappingLanguage {
    En = "EN",
    Jp = "JP",
    Ko = "KO",
    Ru = "RU",
    Zh = "ZH",
}

/**
 * Limits applied while building search documents so that field values can never be rejected
 * by Elasticsearch/OpenSearch. Values default to the documented engine defaults; override
 * to tune without changing infrastructure settings.
 */
export interface SearchIndexingLimits {
    /**
     * Enable injecting ignore_above / ignore_malformed and index.mapping.*.limit guardrails
     * into index mappings at creation time so documents cannot be rejected. When false,
     * mappings are created as-is.
     */
    enableMappingHardening?: boolean;
    /**
     * Maximum UTF-8 byte length of a single keyword term. ignore_above is set to a byte-safe
     * character count derived from this (value/4). The hard Lucene limit is 32766 bytes.
     */
    keywordMaxBytes?: number;
    /**
     * Maximum object/column nesting depth. Mirrors index.mapping.depth.limit.
     */
    mappingDepthLimit?: number;
    /**
     * Maximum number of flattened columns or schema fields indexed for a single data asset.
     * Items beyond this are dropped from the search document.
     */
    maxColumns?: number;
    /**
     * Maximum number of nested-type objects allowed in a single document before
     * Elasticsearch/OpenSearch rejects it (the engine rejects rather than truncates). Mirrors
     * index.mapping.nested_objects.limit.
     */
    nestedObjectsLimit?: number;
    /**
     * Maximum total fields per index. Mirrors index.mapping.total_fields.limit.
     */
    totalFieldsLimit?: number;
}

/**
 * This enum defines the search Type elastic/open search.
 */
export enum SearchType {
    Elasticsearch = "elasticsearch",
    Opensearch = "opensearch",
}

/**
 * OpenMetadata Secrets Manager Client Loader. Lets the client know how the Secrets Manager
 * Credentials should be loaded from the environment.
 */
export enum SecretsManagerClientLoader {
    Airflow = "airflow",
    Env = "env",
    Noop = "noop",
}

/**
 * One toggleable signal.
 */
export interface SignalSetting {
    /**
     * The signal code. Collate defines the codes and the server rejects unknown ones.
     */
    code: string;
    /**
     * Whether it is on.
     */
    enabled: boolean;
    /**
     * The threshold, for signals that have one.
     */
    threshold?: number | null;
}

/**
 * OpenMetadata Client SSL configuration. This SSL information is about the OpenMetadata
 * server. It will be picked up from the pipelineServiceClient to use/ignore SSL when
 * connecting to the OpenMetadata server.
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
 * Surfaces left out of the analysis.
 */
export interface Surfaces {
    /**
     * Excluded surfaces.
     */
    excluded?: string[];
}

export enum Templates {
    Collate = "collate",
    Openmetadata = "openmetadata",
}

export enum TransportationStrategy {
    SMTP = "SMTP",
    SMTPTLS = "SMTP_TLS",
    Smtps = "SMTPS",
}

/**
 * Client SSL verification policy when connecting to the OpenMetadata server: no-ssl,
 * ignore, validate.
 *
 * Client SSL verification. Make sure to configure the SSLConfig if enabled.
 */
export enum VerifySSL {
    Ignore = "ignore",
    NoSSL = "no-ssl",
    Validate = "validate",
}

/**
 * Ranking weights.
 *
 * Ranking weights. The ranking uses users, accuracy, readiness and effort; tokens and speed
 * stay 0 and hidden until those figures exist.
 */
export interface Weights {
    /**
     * Weight of accuracy gain.
     */
    accuracy?: number;
    /**
     * Weight of effort.
     */
    effort?: number;
    /**
     * Weight of readiness gain.
     */
    readiness?: number;
    /**
     * Weight of speed. Not used in v1.
     */
    speed?: number;
    /**
     * Weight of token savings. Not used in v1.
     */
    tokens?: number;
    /**
     * Weight of users helped.
     */
    users?: number;
}
