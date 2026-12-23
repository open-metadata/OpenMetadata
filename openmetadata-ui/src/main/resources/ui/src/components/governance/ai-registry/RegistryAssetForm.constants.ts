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
import type { BadgeColors } from '@openmetadata/ui-core-components';
import {
  CpuChip01,
  MessageTextSquare01,
  MlModel,
  Server01,
  Sparkle,
  Stars01,
} from '@openmetadata/ui-core-components/icons';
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
const URL_PLACEHOLDER = 'message.registry-url-placeholder';

// The ID is made from the name on create and never changes, so only the name is shown.
export const IDENTITY_FIELDS: RegistryField[] = [
  { path: 'name', label: 'name', required: true, immutable: true },
  {
    path: 'displayName',
    label: 'name',
    required: true,
    half: true,
    placeholder: 'message.registry-name-placeholder',
  },
  {
    path: 'description',
    label: 'description',
    kind: 'paragraph',
    placeholder: 'message.registry-description-placeholder',
  },
  {
    path: 'owners',
    label: 'owner-plural',
    kind: 'references',
    indices: [SearchIndex.USER, SearchIndex.TEAM],
    placeholder: 'label.search-people-and-teams',
  },
  {
    path: 'domains',
    label: 'domain-plural',
    kind: 'references',
    indices: [SearchIndex.DOMAIN],
    createAsFqn: true,
    half: true,
  },
  {
    path: 'dataProducts',
    label: 'data-product-plural',
    kind: 'references',
    indices: [SearchIndex.DATA_PRODUCT],
    createAsFqn: true,
    half: true,
  },
  {
    path: 'reviewers',
    label: 'reviewer-plural',
    kind: 'references',
    indices: [SearchIndex.USER, SearchIndex.TEAM],
    hint: 'message.registry-reviewers-hint',
    placeholder: 'label.search-people-and-teams',
  },
];

export const SKILL_GIT_FIELDS: RegistryField[] = [
  {
    path: 'source.repo',
    label: 'repository',
    placeholder: URL_PLACEHOLDER,
  },
  { path: 'source.path', label: 'folder', half: true },
  { path: 'source.ref', label: 'source-revision', half: true },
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
      path: 'primaryModel',
      label: 'primary-model',
      kind: 'reference',
      indices: [SearchIndex.LLM_MODEL],
      createAsFqn: true,
      half: true,
    },
    {
      path: 'framework.name',
      label: 'framework',
      kind: 'choice',
      choices: Object.values(FrameworkName),
      half: true,
    },
    {
      path: 'mcpServers',
      label: 'mcp-servers',
      kind: 'references',
      indices: [SearchIndex.MCP_SERVER],
      half: true,
    },
    {
      path: 'promptTemplates',
      label: 'prompt-templates',
      kind: 'references',
      indices: [SearchIndex.PROMPT_TEMPLATE],
      half: true,
    },
    {
      path: 'dataSources',
      label: 'data-sources',
      kind: 'references',
      indices: CATALOG_INDICES,
      half: true,
    },
    {
      path: 'developmentStage',
      label: 'stage',
      kind: 'choice',
      choices: Object.values(DevelopmentStage),
      half: true,
    },
    {
      path: 'deploymentUrl',
      label: 'deployment-url',
      half: true,
      placeholder: URL_PLACEHOLDER,
    },
    {
      path: 'sourceCode',
      label: 'source-code',
      half: true,
      placeholder: URL_PLACEHOLDER,
    },
    {
      path: 'scopeAndDeployment.deploymentRegions',
      label: 'deployment-regions',
      kind: 'lines',
      euAssessment: true,
    },
    {
      path: 'governanceMetadata.dataClassification.accessesPII',
      label: 'uses-personal-data-pii',
      kind: 'boolean',
      half: true,
      hint: 'message.registry-pii-hint',
    },
    {
      path: 'governanceMetadata.dataClassification.accessesSensitiveData',
      label: 'uses-sensitive-data',
      kind: 'boolean',
      half: true,
      hint: 'message.registry-sensitive-data-hint',
    },
    {
      path: 'governanceMetadata.dataClassification.dataCategories',
      label: 'data-categories',
      kind: 'lines',
    },
    {
      path: 'governanceMetadata.riskAssessment.riskLevel',
      label: 'risk-level',
      kind: 'choice',
      segments: true,
      choices: [
        RiskLevel.Low,
        RiskLevel.Medium,
        RiskLevel.High,
        RiskLevel.Critical,
      ],
    },
    {
      path: 'euAIAct.riskClassification',
      label: 'eu-ai-act-class',
      kind: 'choice',
      segments: true,
      euAssessment: true,
      choices: [
        RiskClassification.Minimal,
        RiskClassification.Limited,
        RiskClassification.High,
        RiskClassification.Unacceptable,
      ],
    },
    {
      path: 'euAIAct.riskRationale',
      label: 'why-this-risk-level',
      kind: 'paragraph',
      euAssessment: true,
      placeholder: 'message.registry-risk-rationale-placeholder',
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
      path: 'scopeAndDeployment.affectedUserCount',
      label: 'people-affected-estimate',
      kind: 'integer',
      euAssessment: true,
      half: true,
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
      half: true,
    },
    { path: 'modelProvider', label: 'provider', half: true },
    { path: 'baseModel', label: 'base-model', required: true, half: true },
    {
      path: 'modelType',
      label: 'model-type',
      kind: 'choice',
      choices: Object.values(ModelType),
      defaultChoice: ModelType.BaseModel,
      required: true,
      half: true,
    },
    {
      path: 'capabilities',
      label: 'capabilities',
      kind: 'choices',
      choices: Object.values(ModelCapability),
    },
    {
      path: 'modelSpecifications.contextWindow',
      label: 'context-window-tokens',
      kind: 'integer',
      half: true,
    },
    {
      path: 'deploymentInfo.deploymentType',
      label: 'deployment-type',
      kind: 'choice',
      segments: true,
      choices: Object.values(DeploymentType),
    },
    { path: 'deploymentInfo.region', label: 'region', half: true },
    {
      path: 'deploymentInfo.endpoint',
      label: 'endpoint',
      half: true,
      placeholder: URL_PLACEHOLDER,
    },
    { path: 'providerModelId', label: 'provider-model-id', half: true },
    { path: 'modelVersion', label: 'version', half: true },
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
      half: true,
    },
    {
      path: 'serverType',
      label: 'server-type',
      kind: 'choice',
      choices: Object.values(ServerType),
      required: true,
      half: true,
    },
    {
      path: 'transportType',
      label: 'transport-type',
      kind: 'choice',
      segments: true,
      choices: [
        TransportType.StreamableHTTP,
        TransportType.SSE,
        TransportType.Stdio,
      ],
    },
    {
      path: 'deploymentUrl',
      label: 'deployment-url',
      half: true,
      placeholder: URL_PLACEHOLDER,
    },
    { path: 'protocolVersion', label: 'protocol-version', half: true },
    { path: 'tools', label: 'tool-plural', kind: 'tools' },
  ],
  promptTemplate: [
    {
      path: 'templateContent',
      label: 'prompt',
      kind: 'paragraph',
      code: true,
      required: true,
      placeholder: 'message.registry-prompt-placeholder',
    },
    { path: 'variables', label: 'variables-in-this-prompt', kind: 'variables' },
    {
      path: 'templateType',
      label: 'template-type',
      kind: 'choice',
      choices: Object.values(TemplateType),
      half: true,
    },
    { path: 'templateVersion', label: 'version', half: true },
    {
      path: 'systemPrompt',
      label: 'system-prompt',
      kind: 'paragraph',
      code: true,
    },
  ],
  aiSkill: [
    {
      path: 'source.type',
      label: 'where-is-the-skill',
      kind: 'choice',
      choices: ['Managed', 'Git'],
      defaultChoice: 'Managed',
    },
    ...SKILL_GIT_FIELDS,
    { path: 'trigger', label: 'when-should-an-agent-use-it' },
    {
      path: 'instructions',
      label: 'instructions',
      kind: 'paragraph',
      code: true,
      required: true,
    },
    { path: 'files', label: 'supporting-files', kind: 'files' },
    { path: 'runtime', label: 'runtime', half: true },
    { path: 'source.license', label: 'license', half: true },
    { path: 'allowedTools', label: 'allowed-tools', kind: 'lines' },
    {
      path: 'usedByAgents',
      label: 'used-by',
      kind: 'references',
      indices: [SearchIndex.AI_APPLICATION],
      half: true,
    },
    {
      path: 'dataSources',
      label: 'data-asset-plural',
      kind: 'references',
      indices: [SearchIndex.DATA_ASSET],
      half: true,
    },
  ],
};

type StepLayout = {
  label: string;
  paths: string[];
  more?: { label: string; paths: string[] };
};

// Which fields each step shows, in order; Basics and Review are shared by every type.
export const REGISTRY_STEP_LAYOUT: Record<RegistryAssetType, StepLayout[]> = {
  aiApplication: [
    {
      label: 'setup',
      paths: [
        'primaryModel',
        'framework.name',
        'mcpServers',
        'promptTemplates',
        'dataSources',
        'developmentStage',
      ],
      more: {
        label: 'deployment',
        paths: [
          'deploymentUrl',
          'sourceCode',
          'scopeAndDeployment.deploymentRegions',
        ],
      },
    },
    {
      label: 'data-and-risk',
      paths: [
        'governanceMetadata.dataClassification.accessesPII',
        'governanceMetadata.dataClassification.accessesSensitiveData',
        'governanceMetadata.dataClassification.dataCategories',
        'governanceMetadata.riskAssessment.riskLevel',
        'euAIAct.riskClassification',
        'euAIAct.riskRationale',
      ],
      more: {
        label: 'eu-ai-act-details',
        paths: [
          'euAIAct.highRiskSystems',
          'euAIAct.prohibitedPractices',
          'euAIAct.transparencyObligations',
          'scopeAndDeployment.affectedUserCount',
        ],
      },
    },
  ],
  llmModel: [
    {
      label: 'model',
      paths: [
        'service',
        'modelProvider',
        'baseModel',
        'modelType',
        'capabilities',
        'modelSpecifications.contextWindow',
      ],
      more: {
        label: 'hosting-and-version',
        paths: [
          'deploymentInfo.deploymentType',
          'deploymentInfo.region',
          'deploymentInfo.endpoint',
          'providerModelId',
          'modelVersion',
        ],
      },
    },
  ],
  mcpServer: [
    {
      label: 'server-and-tools',
      paths: [
        'service',
        'serverType',
        'transportType',
        'deploymentUrl',
        'protocolVersion',
        'tools',
      ],
    },
  ],
  promptTemplate: [
    {
      label: 'prompt',
      paths: [
        'templateContent',
        'variables',
        'templateType',
        'templateVersion',
      ],
      more: { label: 'system-prompt', paths: ['systemPrompt'] },
    },
  ],
  aiSkill: [
    {
      label: 'skill',
      paths: [
        'source.type',
        'source.repo',
        'source.path',
        'source.ref',
        'trigger',
        'instructions',
        'files',
      ],
      more: {
        label: 'more-details',
        paths: [
          'runtime',
          'source.license',
          'allowedTools',
          'usedByAgents',
          'dataSources',
        ],
      },
    },
  ],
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

// One icon and colour per asset type, shared by the list, detail page and the add dialog.
export const REGISTRY_TYPE_STYLES = {
  aiApplication: {
    icon: CpuChip01,
    className: 'tw:bg-utility-brand-50 tw:text-utility-brand-600',
    badgeColor: 'brand',
  },
  agent: {
    icon: Sparkle,
    className: 'tw:bg-utility-orange-50 tw:text-utility-orange-700',
    badgeColor: 'orange',
  },
  llmModel: {
    icon: MlModel,
    className: 'tw:bg-utility-purple-50 tw:text-utility-purple-700',
    badgeColor: 'purple',
  },
  mcpServer: {
    icon: Server01,
    className: 'tw:bg-utility-success-50 tw:text-utility-success-700',
    badgeColor: 'success',
  },
  promptTemplate: {
    icon: MessageTextSquare01,
    className: 'tw:bg-utility-purple-50 tw:text-utility-purple-700',
    badgeColor: 'purple',
  },
  aiSkill: {
    icon: Stars01,
    className: 'tw:bg-utility-pink-50 tw:text-utility-pink-700',
    badgeColor: 'pink',
  },
} satisfies Record<
  RegistryAssetType | 'agent',
  { icon: typeof CpuChip01; className: string; badgeColor: BadgeColors }
>;
