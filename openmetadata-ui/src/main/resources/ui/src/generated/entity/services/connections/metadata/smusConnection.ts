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
 * Amazon SageMaker Unified Studio connection. Reads the business metadata of one SageMaker
 * Unified Studio domain and applies it to assets that already exist in OpenMetadata.
 */
export interface SmusConnection {
    awsConfig: AWSCredentials;
    /**
     * ID of the SageMaker Unified Studio domain to read, for example dzd_abc123def456. It is
     * shown on the domain's details page in the AWS console.
     */
    domainIdentifier: string;
    /**
     * Read SageMaker Unified Studio and report what would change, without writing to
     * OpenMetadata.
     */
    dryRun?: boolean;
    /**
     * Add lineage from the SageMaker Unified Studio lineage graph between assets that exist in
     * OpenMetadata, with column-level links when the lineage event carried them.
     */
    includeLineage?: boolean;
    /**
     * Replace existing descriptions with the ones from SageMaker Unified Studio, and replace an
     * entity's domain with its SageMaker Unified Studio domain. Without it, existing
     * descriptions and domains are kept. Display names are never written, because the default
     * bot policy does not allow it. Owners are added unless the entity is owned by a team, tags
     * are always added, and custom property values from SageMaker Unified Studio are always
     * written.
     */
    overwriteMetadata?: boolean;
    /**
     * Regex to only include/exclude the SageMaker Unified Studio projects, by name, whose
     * assets and data products are read. Domains and glossaries are always read.
     */
    projectFilterPattern?: FilterPattern;
    /**
     * Only enrich from assets published to the SageMaker Unified Studio catalog. Assets that
     * exist only in a project's inventory are skipped.
     */
    publishedOnly?:              boolean;
    supportsMetadataExtraction?: boolean;
    /**
     * Optional. Names of the OpenMetadata services that hold the assets this domain describes,
     * for example the Glue, Athena, Redshift, S3 and SageMaker services. Leave empty to
     * consider every service of those types. An asset that matches no table, container or
     * model, or more than one, is reported and skipped.
     */
    targetServices?: string[];
    /**
     * Service Type
     */
    type?: SmusType;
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
 * Regex to only include/exclude the SageMaker Unified Studio projects, by name, whose
 * assets and data products are read. Domains and glossaries are always read.
 *
 * Regex to only fetch entities that matches the pattern.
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
 * SageMaker Unified Studio service type
 */
export enum SmusType {
    Smus = "SMUS",
}
