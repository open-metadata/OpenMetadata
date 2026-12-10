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
 * Platform-wide configuration for LLM chat/completion providers. Generic - usable by any
 * feature that needs structured LLM completions.
 */
export interface LlmConfiguration {
    /**
     * Fully-qualified class name of the AiProvider implementation that backs Context Center
     * memory extraction and, when the provider supplies one, glossary-term derivation from
     * published memories. When unset (or the class is not on the classpath), the built-in
     * LLM-backed provider is used; it extracts memories but derives no glossary terms. Set this
     * to select an alternate backend (e.g. an agent platform).
     */
    aiProviderClass?: string;
    anthropic?:       Anthropic;
    bedrock?:         LlmConfigurationBedrock;
    /**
     * Vector embedding configuration for semantic search. Credentials are reused from the
     * sibling provider blocks (bedrock.awsConfig, openai.apiKey/endpoint,
     * google.apiKey/endpoint); this section selects the embedding provider and per-provider
     * embedding model. The embedding provider may differ from the chat completion provider.
     */
    embeddings?: Embeddings;
    /**
     * Whether LLM completion features are enabled.
     */
    enabled?: boolean;
    google?:  LlmConfigurationGoogle;
    /**
     * Maximum number of concurrent LLM completion requests.
     */
    maxConcurrentRequests?: number;
    /**
     * Whether Context Center memory extraction (deriving knowledge pills from uploaded files
     * and Knowledge Center articles) runs. Independent of `enabled`, which also gates
     * embeddings and other completion features: a deployment can keep LLM features on for
     * semantic search while leaving automatic extraction off. Extraction is unmetered in
     * OpenMetadata, so it is opt-in.
     */
    memoryExtractionEnabled?: boolean;
    openai?:                  LlmConfigurationOpenai;
    provider?:                LlmProvider;
}

export interface Anthropic {
    apiKey?:         string;
    baseUrl?:        string;
    maxTokens?:      number;
    modelId?:        string;
    temperature?:    number;
    timeoutSeconds?: number;
}

export interface LlmConfigurationBedrock {
    /**
     * AWS credentials configuration for Bedrock service.
     */
    awsConfig?:      AWSBaseConfig;
    maxTokens?:      number;
    modelId?:        string;
    temperature?:    number;
    timeoutSeconds?: number;
}

/**
 * AWS credentials configuration for Bedrock service.
 *
 * Base AWS configuration for authentication. Supports static credentials, IAM roles, and
 * default credential provider chain.
 */
export interface AWSBaseConfig {
    /**
     * AWS Access Key ID. Falls back to default credential provider chain if not set.
     */
    accessKeyId?: string;
    /**
     * ARN of IAM role to assume for cross-account access.
     */
    assumeRoleArn?: string;
    /**
     * External ID required by the target IAM role trust policy. Requires assumeRoleArn.
     */
    assumeRoleExternalId?: string;
    /**
     * Session name for assumed role.
     */
    assumeRoleSessionName?: string;
    /**
     * Enable AWS IAM authentication. When enabled, uses the default credential provider chain
     * (environment variables, instance profile, etc.). Defaults to false for backward
     * compatibility.
     */
    enabled?: boolean;
    /**
     * Custom endpoint URL for AWS-compatible services (MinIO, LocalStack).
     */
    endpointUrl?: string;
    /**
     * AWS Region (e.g., us-east-1). Required when AWS authentication is enabled.
     */
    region?: string;
    /**
     * AWS Secret Access Key. Falls back to default credential provider chain if not set.
     */
    secretAccessKey?: string;
    /**
     * AWS Session Token for temporary credentials.
     */
    sessionToken?: string;
}

/**
 * Vector embedding configuration for semantic search. Credentials are reused from the
 * sibling provider blocks (bedrock.awsConfig, openai.apiKey/endpoint,
 * google.apiKey/endpoint); this section selects the embedding provider and per-provider
 * embedding model. The embedding provider may differ from the chat completion provider.
 */
export interface Embeddings {
    bedrock?: EmbeddingsBedrock;
    djl?:     Djl;
    google?:  EmbeddingsGoogle;
    /**
     * Maximum number of concurrent embedding requests.
     */
    maxConcurrentRequests?: number;
    openai?:                EmbeddingsOpenai;
    /**
     * Embedding provider to use for semantic search vectors.
     */
    provider?: Provider;
}

export interface EmbeddingsBedrock {
    embeddingDimension?: number;
    embeddingModelId?:   string;
}

export interface Djl {
    embeddingModel?: string;
}

export interface EmbeddingsGoogle {
    embeddingDimension?: number;
    embeddingModelId?:   string;
}

export interface EmbeddingsOpenai {
    /**
     * Azure OpenAI deployment for embeddings. Setting it requires
     * llmConfiguration.openai.endpoint. When unset, uses the deploymentName from
     * llmConfiguration.openai.
     */
    deploymentName?:     string;
    embeddingDimension?: number;
    embeddingModelId?:   string;
}

/**
 * Embedding provider to use for semantic search vectors.
 */
export enum Provider {
    Bedrock = "bedrock",
    Djl = "djl",
    Google = "google",
    Openai = "openai",
}

export interface LlmConfigurationGoogle {
    apiKey?:         string;
    endpoint?:       string;
    maxTokens?:      number;
    modelId?:        string;
    temperature?:    number;
    timeoutSeconds?: number;
    /**
     * Google Cloud location for Vertex AI embedding requests.
     */
    vertexLocation?: string;
    /**
     * Google Cloud project for Vertex AI embedding requests. When set, Google embeddings use
     * Vertex AI with Application Default Credentials; chat continues to use the Gemini API.
     */
    vertexProject?: string;
}

export interface LlmConfigurationOpenai {
    apiKey?:         string;
    apiVersion?:     string;
    deploymentName?: string;
    endpoint?:       string;
    maxTokens?:      number;
    modelId?:        string;
    temperature?:    number;
    timeoutSeconds?: number;
}

/**
 * Supported LLM completion providers.
 */
export enum LlmProvider {
    Anthropic = "anthropic",
    AzureOpenAI = "azureOpenAI",
    Bedrock = "bedrock",
    Google = "google",
    Noop = "noop",
    Openai = "openai",
}
