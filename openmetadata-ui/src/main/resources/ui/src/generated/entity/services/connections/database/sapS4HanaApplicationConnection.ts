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
 * Logical business entities exposed by SAP S/4HANA OData services over HTTPS.
 */
export interface SapS4HanaApplicationConnection {
    /**
     * Choose Basic Auth (username/password) for on-premise or OAuth 2.0 Client Credentials for
     * SAP S/4HANA Cloud.
     */
    authType: AuthenticationType;
    /**
     * SAP client number (Mandant), typically a 3-digit string (e.g. '100').
     */
    clientNumber?: string;
    /**
     * Base URL of the SAP S/4HANA instance (e.g. https://s4hana.example.com).
     */
    hostPort: string;
    /**
     * Approved service names or absolute paths on the SAP host. Omit to discover services
     * through the SAP Gateway catalog.
     */
    services?:                   string[];
    supportsMetadataExtraction?: boolean;
    /**
     * Service Type
     */
    type?: SapS4HanaApplicationType;
}

/**
 * Choose Basic Auth (username/password) for on-premise or OAuth 2.0 Client Credentials for
 * SAP S/4HANA Cloud.
 *
 * Username and password credentials for SAP S/4HANA.
 *
 * OAuth 2.0 client credentials for SAP S/4HANA Cloud.
 */
export interface AuthenticationType {
    /**
     * Authentication type identifier.
     */
    authType?: AuthType;
    /**
     * Password to authenticate with SAP S/4HANA.
     */
    password?: string;
    /**
     * Username to authenticate with SAP S/4HANA.
     */
    username?: string;
    /**
     * OAuth 2.0 client ID registered in SAP.
     */
    clientId?: string;
    /**
     * OAuth 2.0 client secret.
     */
    clientSecret?: string;
    /**
     * OAuth 2.0 token endpoint URL (e.g. /sap/bc/security/oauth2/token).
     */
    tokenEndpoint?: string;
}

/**
 * Authentication type identifier.
 */
export enum AuthType {
    Basic = "basic",
    Oauth2 = "oauth2",
}

/**
 * Service Type
 *
 * SAP S/4HANA service type
 */
export enum SapS4HanaApplicationType {
    SapS4HanaApplication = "SapS4HanaApplication",
}
