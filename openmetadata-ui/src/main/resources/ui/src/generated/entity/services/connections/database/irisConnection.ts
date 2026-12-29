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
 * InterSystems IRIS Connection Config
 */
export interface IrisConnection {
    /**
     * Authentication to the InterSystems IRIS superserver. Basic authentication (username and
     * password) is the only option.
     */
    authType?:            AuthConfigurationType;
    connectionArguments?: { [key: string]: any };
    connectionOptions?:   { [key: string]: string };
    /**
     * Regex to only include/exclude databases that matches the pattern.
     */
    databaseFilterPattern?: FilterPattern;
    /**
     * Host and superserver port of the InterSystems IRIS instance, as host:port (default port
     * 1972).
     */
    hostPort: string;
    /**
     * IRIS Namespace to connect to. One service connects to exactly one Namespace, and it
     * becomes the Database name in OpenMetadata.
     */
    namespace: string;
    /**
     * Regex to only include/exclude schemas that matches the pattern.
     */
    schemaFilterPattern?: FilterPattern;
    /**
     * SQLAlchemy driver scheme options.
     */
    scheme?: IrisScheme;
    /**
     * TLS to the InterSystems IRIS superserver. A CA certificate makes the connector verify the
     * server's chain and host name; add a client certificate and key for client authentication.
     * Leave empty to connect without TLS.
     */
    sslConfig?:                  Config;
    supportsDBTExtraction?:      boolean;
    supportsLineageExtraction?:  boolean;
    supportsMetadataExtraction?: boolean;
    supportsProfiler?:           boolean;
    supportsQueryComment?:       boolean;
    /**
     * Regex to only include/exclude tables that matches the pattern.
     */
    tableFilterPattern?: FilterPattern;
    /**
     * Service Type
     */
    type?: IrisType;
    /**
     * Username to connect to InterSystems IRIS. A login with SELECT on the target schemas is
     * enough.
     */
    username: string;
}

/**
 * Authentication to the InterSystems IRIS superserver. Basic authentication (username and
 * password) is the only option.
 *
 * Common Database Connection Config
 */
export interface AuthConfigurationType {
    /**
     * Password to connect to source.
     */
    password?: string;
}

/**
 * Regex to only include/exclude databases that matches the pattern.
 *
 * Regex to only fetch entities that matches the pattern.
 *
 * Regex to only include/exclude schemas that matches the pattern.
 *
 * Regex to only include/exclude tables that matches the pattern.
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
 * SQLAlchemy driver scheme options.
 */
export enum IrisScheme {
    Iris = "iris",
}

/**
 * TLS to the InterSystems IRIS superserver. A CA certificate makes the connector verify the
 * server's chain and host name; add a client certificate and key for client authentication.
 * Leave empty to connect without TLS.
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
export enum IrisType {
    Iris = "Iris",
}
