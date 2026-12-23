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

import type {
  AISkill,
  AISkillFile,
} from '../../../generated/entity/ai/aiSkill';
import type { LlmModel } from '../../../generated/entity/ai/llmModel';
import type { PromptTemplate } from '../../../generated/entity/ai/promptTemplate';
import type { RegistryAsset } from '../../../rest/aiRegistryAPI';
import { t } from '../../../utils/i18next/LocalUtil';
import {
  applicationSections,
  milliseconds,
  percentage,
} from './RegistryApplicationDetail.utils';
import {
  RegistryBlock,
  RegistryRow,
  RegistrySection,
  usedBySection,
} from './RegistryDetail.types';
import { serverSections } from './RegistryServerDetail.utils';

function money(value?: number, currency = 'USD') {
  if (value == null) {
    return undefined;
  }
  try {
    return value.toLocaleString(undefined, {
      style: 'currency',
      currency,
      maximumFractionDigits: 4,
    });
  } catch {
    // An unknown currency code throws a RangeError.
    return `${value.toLocaleString()} ${currency}`;
  }
}

function modelSections(asset: LlmModel): RegistrySection[] {
  const {
    modelSpecifications: spec,
    deploymentInfo: deploy,
    costMetrics: cost,
    trainingMetadata: training,
  } = asset;
  const blocks: RegistryBlock[] = [
    {
      title: 'label.model-details',
      layout: 'fields',
      rowEditors: {
        'label.model-type': 'modelType',
        'label.base-model': 'baseModel',
        'label.provider': 'modelProvider',
        'label.provider-model-id': 'providerModelId',
        'label.version': 'modelVersion',
        'label.capabilities': 'capabilities',
      },
      rows: [
        ['label.model-type', asset.modelType],
        ['label.base-model', asset.baseModel],
        ['label.provider', asset.modelProvider],
        ['label.provider-model-id', asset.providerModelId],
        ['label.version', asset.modelVersion],
        ['label.llm-service', asset.service ? [asset.service] : undefined],
        ['label.capabilities', asset.capabilities ?? []],
      ],
    },
  ];
  if (spec) {
    blocks.push({
      title: 'label.specification',
      layout: 'fields',
      rows: [
        ['label.context-window', spec.contextWindow],
        ['maxOutputTokens', spec.maxOutputTokens],
        ['label.parameter-plural', spec.parametersCount],
        ['architecture', spec.architecture],
        ['quantization', spec.quantization],
      ],
    });
  }
  if (deploy) {
    blocks.push({
      title: 'label.deployment',
      layout: 'fields',
      rowEditors: {
        'label.deployment-type': 'deploymentInfo.deploymentType',
        'label.region': 'deploymentInfo.region',
        'label.endpoint': 'deploymentInfo.endpoint',
      },
      rows: [
        ['label.deployment-type', deploy.deploymentType],
        ['label.region', deploy.region],
        ['label.availability-zone-plural', deploy.availabilityZones ?? []],
        ['label.endpoint', deploy.endpoint],
      ],
    });
  }
  if (cost) {
    blocks.push({
      title: 'label.cost',
      layout: 'metrics',
      rows: [
        [
          'label.input-cost-per-1k-tokens',
          money(cost.inputCostPer1kTokens, cost.currency),
        ],
        [
          'label.output-cost-per-1k-tokens',
          money(cost.outputCostPer1kTokens, cost.currency),
        ],
        [
          'label.estimated-tokens-per-month',
          cost.estimatedMonthlyUsage?.toLocaleString(),
        ],
        [
          'label.estimated-cost-per-month',
          money(cost.estimatedMonthlyCost, cost.currency),
        ],
      ],
    });
  }
  const sections: RegistrySection[] = [
    { id: 'model', label: 'label.model-details', blocks },
  ];
  if (training) {
    sections.push({
      id: 'training',
      label: 'label.model-training',
      blocks: [
        {
          title: 'label.model-training',
          rows: [
            ['label.base-model', training.baseModel],
            ['label.type', training.trainingType],
            ['label.author', training.trainedBy],
            ['label.job-lowercase', training.trainingJobId],
            ['trainingDatasets', training.trainingDatasets],
            ['validationDatasets', training.validationDatasets],
            [
              'hyperparameters',
              training.hyperparameters &&
                JSON.stringify(training.hyperparameters),
            ],
          ],
        },
      ],
    });
  }

  return [
    ...sections,
    usedBySection(asset.usedByAgents),
    { id: 'lineage', label: 'label.lineage' },
    {
      id: 'contract',
      label: 'label.contract',
      references: asset.dataContract ? [asset.dataContract] : [],
    },
  ];
}

function requiredLabel(required?: boolean) {
  if (required == null) {
    return undefined;
  }

  return t(required ? 'label.yes' : 'label.no');
}

function promptSections(asset: PromptTemplate): RegistrySection[] {
  const m = asset.metrics;
  const blocks: RegistryBlock[] = [
    {
      title: 'label.template',
      layout: 'fields',
      rowEditors: {
        'label.template-type': 'templateType',
        'label.version': 'templateVersion',
      },
      rows: [
        ['label.template-type', asset.templateType],
        ['label.version', asset.templateVersion],
        ['label.parent', asset.parentTemplate ? [asset.parentTemplate] : []],
      ],
    },
    {
      title: 'label.system-prompt',
      content: asset.systemPrompt,
      editField: 'systemPrompt',
    },
    {
      title: 'label.template-content',
      content: asset.templateContent,
      editField: 'templateContent',
    },
    {
      title: 'label.variable-plural',
      columns: [
        'label.name',
        'label.description',
        'label.required',
        'label.default',
      ],
      records:
        asset.variables?.map((v) => [
          v.name,
          v.description,
          requiredLabel(v.required),
          v.defaultValue,
        ]) ?? [],
    },
  ];
  if (asset.examples?.length) {
    blocks.push({
      title: 'label.example-plural',
      columns: ['label.name', 'label.variable-plural', 'label.output'],
      records: asset.examples.map((v) => [
        v.name,
        v.variables && JSON.stringify(v.variables),
        v.expectedOutput,
      ]),
    });
  }
  if (m) {
    blocks.push({
      title: 'label.usage',
      rows: [
        ['label.count', m.usageCount],
        ['label.token-plural', m.averageTokens],
        ['label.latency', milliseconds(m.averageLatencyMs)],
        ['label.success-rate', percentage(m.successRate)],
      ],
    });
  }

  return [
    { id: 'template', label: 'label.template', blocks },
    usedBySection(asset.usedByAgents),
  ];
}

export function getSkillFiles(asset: AISkill): AISkillFile[] {
  const files = [...(asset.files ?? [])];
  const manifest = files.findIndex((file) => file.path === 'SKILL.md');
  if (asset.instructions) {
    const entry = {
      ...files[manifest],
      path: 'SKILL.md',
      kind: files[manifest]?.kind ?? 'Instructions',
      content: asset.instructions,
    };
    if (manifest >= 0) {
      files[manifest] = entry;
    } else {
      files.unshift(entry);
    }
  }

  return files;
}

function skillFileBlocks(asset: AISkill): RegistryBlock[] {
  return getSkillFiles(asset).map((file) => ({
    title: file.path,
    content: file.content,
  }));
}

function skillSourceLocation(source: AISkill['source']) {
  if (source?.repo && source.path) {
    return `${source.repo.replace(/\/+$/, '')}/${source.path.replace(
      /^\/+/,
      ''
    )}`;
  }

  return source?.repo || source?.path || source?.type;
}

function skillDefinitionRows(
  asset: AISkill,
  files: RegistryBlock[],
  metadataOnly: boolean
): RegistryRow[] {
  const { source } = asset;
  const rows: RegistryRow[] = [
    ['label.runtime', asset.runtime],
    ['label.license', source?.license],
  ];
  if (!metadataOnly) {
    rows.push([
      'label.file-plural',
      {
        fileCount: files.length,
        entryFile: files.find((file) => file.title === 'SKILL.md')?.title,
      },
    ]);
  }
  rows.push(
    ['label.source-revision', source?.ref],
    ['label.source', skillSourceLocation(source)],
    ['label.allowed-tools', asset.allowedTools ?? []],
    ['label.data-referenced', asset.dataSources ?? []],
    ['label.loaded-by', asset.usedByAgents ?? []]
  );

  return rows;
}

function skillSections(
  asset: AISkill,
  metadataOnly: boolean
): RegistrySection[] {
  const { source } = asset;
  const consumers = asset.usedByAgents ?? [];
  const editable = source?.type !== 'Git';
  const files = metadataOnly ? [] : skillFileBlocks(asset);
  const rows = skillDefinitionRows(asset, files, metadataOnly);
  const blocks: RegistryBlock[] = [
    {
      title: 'label.skill-definition',
      subtitle: 'message.skill-definition-description',
      annotation: editable ? undefined : 'label.skill-source-git',
      layout: 'fields',
      rowEditors: editable
        ? {
            'label.license': 'source.license',
            'label.loaded-by': 'usedByAgents',
            'label.data-referenced': 'dataSources',
            'label.runtime': 'runtime',
            'label.allowed-tools': 'allowedTools',
          }
        : undefined,
      rows,
    },
    {
      title: 'label.when-to-use',
      content: asset.trigger,
      editField: editable ? 'trigger' : undefined,
    },
  ];
  const sections: RegistrySection[] = [
    { id: 'definition', label: 'label.skill-definition', blocks },
  ];
  if (!metadataOnly) {
    blocks.push({
      title: 'label.instructions',
      content: asset.instructions,
      editField: editable ? 'instructions' : undefined,
    });
    sections.push({
      id: 'files',
      label: 'label.file-plural',
      count: files.length,
      blocks: files,
    });
  }

  return [...sections, usedBySection(consumers)];
}

export function getRegistrySections(
  asset: RegistryAsset,
  metadataOnly = false
): RegistrySection[] {
  if (metadataOnly && !('instructions' in asset)) {
    return [{ id: 'overview', label: 'label.overview' }];
  }
  if ('applicationType' in asset) {
    return applicationSections(asset);
  }
  if ('baseModel' in asset) {
    return modelSections(asset);
  }
  if ('serverType' in asset) {
    return serverSections(asset);
  }
  if ('templateContent' in asset) {
    return promptSections(asset);
  }

  return skillSections(asset, metadataOnly);
}
