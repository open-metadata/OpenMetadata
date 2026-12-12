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
 * Pinecone Connection Config
 */
export interface PineconeConnection {
    /**
     * Pinecone API key. Keys belong to a single project; read access to its indexes is enough.
     */
    apiKey: string;
    /**
     * Name of the Pinecone project the API key belongs to, shown as the database. Indexes
     * become schemas and namespaces become tables. Defaults to `default`.
     */
    databaseName?: string;
    /**
     * Pinecone control plane URL. Only change it to go through a proxy.
     */
    hostPort?: string;
    /**
     * Records read per namespace to collect source URIs for lineage. A namespace with more
     * records gets partial lineage. Reading records consumes Pinecone read units.
     */
    lineageRecordLimit?: number;
    /**
     * Records fetched per namespace to infer its metadata fields as columns. Fetching records
     * consumes Pinecone read units.
     */
    sampleSize?: number;
    /**
     * Regex to only include/exclude indexes that match the pattern.
     */
    schemaFilterPattern?: FilterPattern;
    /**
     * Metadata field holding the URI of the file each record was embedded from, such as
     * `source_uri` holding `s3://bucket/docs/policy.pdf`. When set, lineage is drawn from the
     * storage containers holding those files to the namespace. Ingest the storage service first
     * so the containers exist.
     */
    sourceUriField?: string;
    /**
     * SSL Configuration details.
     */
    sslConfig?:                  Config;
    supportsMetadataExtraction?: boolean;
    supportsProfiler?:           boolean;
    /**
     * Regex to only include/exclude namespaces that match the pattern.
     */
    tableFilterPattern?: FilterPattern;
    /**
     * Service Type
     */
    type?: PineconeType;
    /**
     * Read index data through the project's private endpoints (AWS PrivateLink, Google Private
     * Service Connect or Azure Private Link) instead of the public internet. Turn it on when
     * the project only accepts private traffic. The ingestion must run where the private
     * endpoint hosts resolve, and still reaches the API URL to list the indexes.
     */
    usePrivateEndpoints?: boolean;
    /**
     * Client SSL verification.
     */
    verifySSL?: VerifySSL;
}

/**
 * Regex to only include/exclude indexes that match the pattern.
 *
 * Regex to only fetch entities that matches the pattern.
 *
 * Regex to only include/exclude namespaces that match the pattern.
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
 * SSL Configuration details.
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
 * Service type.
 */
export enum PineconeType {
    Pinecone = "Pinecone",
}

/**
 * Client SSL verification.
 *
 * Client SSL verification. Make sure to configure the SSLConfig if enabled.
 */
export enum VerifySSL {
    Ignore = "ignore",
    NoSSL = "no-ssl",
    Validate = "validate",
}
