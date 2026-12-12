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
 * Microsoft Purview curated-metadata migration connection. Only governance objects and
 * curated fields on existing OpenMetadata assets are processed.
 */
export interface PurviewConnection {
    accountName: string;
    /**
     * Optional. Regular-expression rules for Purview asset types the connector does not match
     * on its own, or to override how it matches one. A rule for a Purview type replaces the
     * built-in matching for that type.
     */
    assetMappings?:      AssetMapping[];
    authorityUri?:       string;
    authType:            EntraServicePrincipalCredential;
    classificationName?: string;
    clientId:            string;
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
    /**
     * Migrate Purview classifications and labels as tags under the classification set in
     * classificationName.
     */
    includeTags?: boolean;
    maxRetries?:  number;
    /**
     * Replace existing curated descriptions when true. Existing owners and labels are retained
     * and merged.
     */
    overwriteMetadata?:          boolean;
    pageSize?:                   number;
    requestTimeoutSeconds?:      number;
    supportsMetadataExtraction?: boolean;
    /**
     * Optional. The OpenMetadata services holding the assets Purview describes, for example the
     * Azure SQL and Snowflake services. Each Purview asset is matched to the listed service its
     * source belongs to, read from the service's connection (host, account or workspace). Leave
     * empty to consider every service; assets whose source fits none, or several, are reported
     * and skipped.
     */
    targetServices?:         TargetService[];
    tenantId:                string;
    type?:                   PurviewType;
    unifiedCatalogEndpoint?: string;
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
 * Authenticate the service principal with a client secret of its Microsoft Entra ID
 * application.
 *
 * Authenticate the service principal with an X.509 certificate registered on its Microsoft
 * Entra ID application.
 */
export interface EntraServicePrincipalCredential {
    /**
     * Client secret value (not the secret ID) from the application's Certificates & secrets
     * page in Microsoft Entra ID.
     */
    clientSecret?: string;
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

export enum PurviewType {
    Purview = "Purview",
}
