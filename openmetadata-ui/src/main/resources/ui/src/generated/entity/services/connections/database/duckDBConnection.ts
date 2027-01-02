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
 * DuckDB Connection Config
 */
export interface DuckDBConnection {
    /**
     * Catalogs to ATTACH to the connection: other DuckDB files or Iceberg REST catalogs. Each
     * one is ingested as its own database, named after its alias. With attached catalogs, a
     * Database File Path of `:memory:` is not ingested.
     */
    attachedCatalogs?:    AttachedCatalog[];
    connectionArguments?: { [key: string]: any };
    connectionOptions?:   { [key: string]: string };
    /**
     * Database to work on: the name of the database file's database or the alias of an attached
     * catalog. This is optional parameter, if you would like to restrict the metadata reading
     * to a single database. When left blank, OpenMetadata Ingestion attempts to scan the
     * database file and every attached catalog.
     */
    database?: string;
    /**
     * Path to the DuckDB database file, as seen from the machine running the ingestion.
     * OpenMetadata opens the file in read-only mode.
     */
    databaseFilePath: string;
    /**
     * Regex to only include/exclude databases that matches the pattern.
     */
    databaseFilterPattern?: FilterPattern;
    /**
     * Optional name to give to the database in OpenMetadata. If left blank, the DuckDB catalog
     * name (the file name without its extension) is used.
     */
    databaseName?: string;
    /**
     * Database Schema of the data source. This is optional parameter, if you would like to
     * restrict the metadata reading to a single schema.
     */
    databaseSchema?: string;
    /**
     * Regex to only include/exclude schemas that matches the pattern.
     */
    schemaFilterPattern?: FilterPattern;
    /**
     * SQLAlchemy driver scheme options.
     */
    scheme?:                        DuckDBScheme;
    supportsDatabase?:              boolean;
    supportsDBTExtraction?:         boolean;
    supportsLineageExtraction?:     boolean;
    supportsMetadataExtraction?:    boolean;
    supportsProfiler?:              boolean;
    supportsQueryComment?:          boolean;
    supportsUsageExtraction?:       boolean;
    supportsViewLineageExtraction?: boolean;
    /**
     * Regex to only include/exclude tables that matches the pattern.
     */
    tableFilterPattern?: FilterPattern;
    /**
     * Service Type
     */
    type?: DuckDBType;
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
export enum DuckDBScheme {
    Duckdb = "duckdb",
}

/**
 * Service Type
 *
 * Service type.
 */
export enum DuckDBType {
    DuckDB = "DuckDB",
}
