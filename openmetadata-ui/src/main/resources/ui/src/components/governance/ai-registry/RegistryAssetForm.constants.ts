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
import { SearchIndex } from '../../../enums/search.enum';
import {
  ApplicationType,
  DevelopmentStage,
  Name as FrameworkName,
  RiskClassification,
  RiskLevel,
} from '../../../generated/api/ai/createAIApplication';
import {
  DeploymentType,
  ModelCapability,
  ModelType,
} from '../../../generated/api/ai/createLLMModel';
import {
  ServerType,
  TransportType,
} from '../../../generated/api/ai/createMcpServer';
import { TemplateType } from '../../../generated/api/ai/createPromptTemplate';
import type { RegistryAssetType } from '../../../rest/aiRegistryAPI';
import type { RegistryField } from './RegistryAssetForm.types';

export const EU_ASSESSMENT_PATH =
  'governanceMetadata.aiCompliance.complianceRecords';
export const CATALOG_INDICES = [
  SearchIndex.TABLE,
  SearchIndex.TOPIC,
  SearchIndex.CONTAINER,
  SearchIndex.DASHBOARD,
  SearchIndex.DATA_PRODUCT,
];
export const IDENTITY_FIELDS: RegistryField[] = [
  { path: 'name', label: 'name', required: true, immutable: true },
  { path: 'displayName', label: 'display-name' },
  { path: 'description', label: 'description', kind: 'paragraph' },
  {
    path: 'owners',
    label: 'owner-plural',
    kind: 'references',
    indices: [SearchIndex.USER, SearchIndex.TEAM],
  },
  {
    path: 'domains',
    label: 'domain-plural',
    kind: 'references',
    indices: [SearchIndex.DOMAIN],
    createAsFqn: true,
  },
  {
    path: 'dataProducts',
    label: 'data-product-plural',
    kind: 'references',
    indices: [SearchIndex.DATA_PRODUCT],
    createAsFqn: true,
  },
  {
    path: 'reviewers',
    label: 'reviewer-plural',
    kind: 'references',
    indices: [SearchIndex.USER, SearchIndex.TEAM],
  },
];

export const SKILL_GIT_FIELDS: RegistryField[] = [
  { path: 'source.repo', label: 'source-repository' },
  { path: 'source.path', label: 'repository-path' },
  { path: 'source.ref', label: 'source-revision' },
];

export const REGISTRY_CONFIGURATION: Record<
  RegistryAssetType,
  RegistryField[]
> = {
  aiApplication: [
    {
      path: 'applicationType',
      label: 'application-type',
      kind: 'choice',
      choices: Object.values(ApplicationType),
      required: true,
    },
    {
      path: 'framework.name',
      label: 'framework',
      kind: 'choice',
      choices: Object.values(FrameworkName),
    },
    {
      path: 'primaryModel',
      label: 'primary-model',
      kind: 'reference',
      indices: [SearchIndex.LLM_MODEL],
      createAsFqn: true,
    },
    {
      path: 'mcpServers',
      label: 'mcp-servers',
      kind: 'references',
      indices: [SearchIndex.MCP_SERVER],
    },
    {
      path: 'promptTemplates',
      label: 'prompt-templates',
      kind: 'references',
      indices: [SearchIndex.PROMPT_TEMPLATE],
    },
    {
      path: 'dataSources',
      label: 'data-sources',
      kind: 'references',
      indices: CATALOG_INDICES,
    },
    {
      path: 'developmentStage',
      label: 'stage',
      kind: 'choice',
      choices: Object.values(DevelopmentStage),
    },
    { path: 'deploymentUrl', label: 'deployment-url' },
    { path: 'sourceCode', label: 'source-code' },
    {
      path: 'governanceMetadata.dataClassification.accessesPII',
      label: 'accesses-pii',
      kind: 'boolean',
    },
    {
      path: 'governanceMetadata.dataClassification.accessesSensitiveData',
      label: 'accesses-sensitive-data',
      kind: 'boolean',
    },
    {
      path: 'governanceMetadata.dataClassification.dataCategories',
      label: 'data-categories-one-per-line',
      kind: 'lines',
    },
    {
      path: 'scopeAndDeployment.deploymentRegions',
      label: 'deployment-regions-one-per-line',
      kind: 'lines',
      euAssessment: true,
    },
    {
      path: 'scopeAndDeployment.affectedUserCount',
      label: 'affected-user-count',
      kind: 'integer',
      euAssessment: true,
    },
    {
      path: 'euAIAct.highRiskSystems',
      label: 'high-risk-categories',
      kind: 'flags',
      euAssessment: true,
      choices: [
        'criticalInfrastructure',
        'educationVocationalTraining',
        'employment',
        'essentialPrivateServices',
        'essentialPublicServices',
        'lawEnforcement',
        'migrationAsylumBorderControl',
        'administrationOfJustice',
      ],
    },
    {
      path: 'euAIAct.prohibitedPractices',
      label: 'prohibited-practices',
      kind: 'flags',
      euAssessment: true,
      choices: [
        'subliminalManipulativeTechniques',
        'exploitationOfVulnerabilities',
        'biometricCategorisation',
        'socialScoringSystem',
        'riskAssessmentCriminalOffences',
        'facialRecognitionDatabaseCreation',
        'emotionInferenceWorkplaceEducation',
        'realTimeBiometricIdentification',
      ],
    },
    {
      path: 'euAIAct.transparencyObligations',
      label: 'transparency-obligations',
      kind: 'flags',
      euAssessment: true,
      choices: [
        'usersInformed',
        'deepfakeLabeling',
        'emotionRecognitionDisclosure',
      ],
    },
    {
      path: 'euAIAct.riskClassification',
      label: 'eu-risk-classification',
      kind: 'choice',
      euAssessment: true,
      choices: Object.values(RiskClassification),
    },
    {
      path: 'euAIAct.riskRationale',
      label: 'risk-rationale',
      kind: 'paragraph',
      euAssessment: true,
    },
    {
      path: 'governanceMetadata.riskAssessment.riskLevel',
      label: 'risk-level',
      kind: 'choice',
      choices: Object.values(RiskLevel),
    },
  ],
  llmModel: [
    {
      path: 'service',
      label: 'llm-service',
      kind: 'reference',
      indices: [SearchIndex.LLM_SERVICE],
      required: true,
      immutable: true,
      createAsFqn: true,
    },
    { path: 'baseModel', label: 'base-model', required: true },
    {
      path: 'modelType',
      label: 'model-type',
      kind: 'choice',
      choices: Object.values(ModelType),
      defaultChoice: ModelType.BaseModel,
      required: true,
    },
    { path: 'modelProvider', label: 'provider' },
    { path: 'providerModelId', label: 'provider-model-id' },
    { path: 'modelVersion', label: 'version' },
    {
      path: 'capabilities',
      label: 'capabilities',
      kind: 'choices',
      choices: Object.values(ModelCapability),
    },
    {
      path: 'deploymentInfo.deploymentType',
      label: 'deployment-type',
      kind: 'choice',
      choices: Object.values(DeploymentType),
    },
    { path: 'deploymentInfo.region', label: 'region' },
    { path: 'deploymentInfo.endpoint', label: 'endpoint' },
    {
      path: 'modelSpecifications.contextWindow',
      label: 'context-window',
      kind: 'integer',
    },
  ],
  mcpServer: [
    {
      path: 'service',
      label: 'mcp-service',
      kind: 'reference',
      indices: [SearchIndex.MCP_SERVICE],
      required: true,
      immutable: true,
      createAsFqn: true,
    },
    {
      path: 'serverType',
      label: 'server-type',
      kind: 'choice',
      choices: Object.values(ServerType),
      required: true,
    },
    {
      path: 'transportType',
      label: 'transport-type',
      kind: 'choice',
      choices: Object.values(TransportType),
    },
    { path: 'protocolVersion', label: 'protocol-version' },
    { path: 'deploymentUrl', label: 'deployment-url' },
    { path: 'tools', label: 'tool-plural', kind: 'tools' },
  ],
  promptTemplate: [
    {
      path: 'templateType',
      label: 'template-type',
      kind: 'choice',
      choices: Object.values(TemplateType),
    },
    { path: 'templateVersion', label: 'version' },
    { path: 'systemPrompt', label: 'system-prompt', kind: 'paragraph' },
    {
      path: 'templateContent',
      label: 'template-content',
      kind: 'paragraph',
      required: true,
    },
  ],
  aiSkill: [
    {
      path: 'source.type',
      label: 'skill-source',
      kind: 'choice',
      choices: ['Managed', 'Git'],
      defaultChoice: 'Managed',
    },
    ...SKILL_GIT_FIELDS,
    { path: 'trigger', label: 'when-to-use', kind: 'paragraph' },
    {
      path: 'instructions',
      label: 'instructions',
      kind: 'paragraph',
      required: true,
    },
    { path: 'files', label: 'supporting-files', kind: 'files' },
    { path: 'runtime', label: 'runtime' },
    {
      path: 'allowedTools',
      label: 'allowed-tools-one-per-line',
      kind: 'lines',
    },
    {
      path: 'usedByAgents',
      label: 'used-by',
      kind: 'references',
      indices: [SearchIndex.AI_APPLICATION],
    },
    {
      path: 'dataSources',
      label: 'data-asset-plural',
      kind: 'references',
      indices: [SearchIndex.DATA_ASSET],
    },
    { path: 'source.license', label: 'license' },
  ],
};

export const CONFIGURATION_TITLES: Record<RegistryAssetType, string> = {
  aiApplication: 'configuration',
  aiSkill: 'source-and-usage',
  llmModel: 'provider-and-hosting',
  mcpServer: 'server-and-tools',
  promptTemplate: 'template',
};
export const REGISTRY_TYPE_LABELS: Record<RegistryAssetType | 'agent', string> =
  {
    aiApplication: 'application',
    agent: 'agent',
    llmModel: 'llm-model',
    mcpServer: 'mcp-server',
    promptTemplate: 'prompt-template',
    aiSkill: 'ai-skill',
  };
