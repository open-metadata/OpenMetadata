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

import type { AISkill } from '../../../generated/entity/ai/aiSkill';
import type { LlmModel } from '../../../generated/entity/ai/llmModel';
import type { PromptTemplate } from '../../../generated/entity/ai/promptTemplate';
import type { RegistryAsset } from '../../../rest/aiRegistryAPI';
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
      rows: [
        ['label.model-type', asset.modelType],
        ['label.base-model', asset.baseModel],
        ['label.provider', asset.modelProvider],
        ['label.provider-model-id', asset.providerModelId],
        ['label.version', asset.modelVersion],
        ['label.llm-service', asset.service ? [asset.service] : undefined],
        ['label.capabilities', asset.capabilities],
      ],
    },
  ];
  if (spec) {
    blocks.push({
      title: 'label.specification',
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
      rows: [
        ['label.deployment-type', deploy.deploymentType],
        ['label.region', deploy.region],
        ['availabilityZones', deploy.availabilityZones],
        ['label.endpoint', deploy.endpoint],
      ],
    });
  }
  if (cost) {
    blocks.push({ title: 'label.cost', rows: Object.entries(cost) });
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

function promptSections(asset: PromptTemplate): RegistrySection[] {
  const m = asset.metrics;
  const blocks: RegistryBlock[] = [
    {
      title: 'label.template',
      rows: [
        ['label.type', asset.templateType],
        ['label.version', asset.templateVersion],
        [
          'label.parent',
          asset.parentTemplate ? [asset.parentTemplate] : undefined,
        ],
        ['label.variable-plural', asset.variables?.length],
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
        'label.type',
        'label.required',
        'label.default',
        'label.description',
      ],
      records:
        asset.variables?.map((v) => [
          v.name,
          v.dataType,
          v.required == null ? undefined : String(v.required),
          v.defaultValue,
          v.description,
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

function skillFileBlocks(asset: AISkill): RegistryBlock[] {
  const files: RegistryBlock[] = (asset.files ?? []).map((file) => ({
    title: file.path,
    content: file.content,
    rows: [
      ['label.type', file.kind],
      ['label.size', file.sizeBytes],
    ],
  }));
  const manifest = files.find((file) => file.title === 'SKILL.md');

  if (asset.instructions) {
    if (manifest) {
      manifest.content = asset.instructions;
    } else {
      files.unshift({ title: 'SKILL.md', content: asset.instructions });
    }
  }

  return files;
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

function skillSections(
  asset: AISkill,
  metadataOnly: boolean
): RegistrySection[] {
  const { source } = asset;
  const consumers = asset.usedByAgents ?? [];
  const editable = source?.type !== 'Git';
  const location = skillSourceLocation(source);
  const files = metadataOnly ? [] : skillFileBlocks(asset);
  const rows: RegistryRow[] = [
    ['label.allowed-tools', asset.allowedTools],
    ['label.data-referenced', asset.dataSources ?? []],
    ['label.loaded-by', consumers],
    ['label.runtime', asset.runtime],
    ['label.source', location],
    ['label.source-revision', source?.ref],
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
  rows.push(['label.license', source?.license]);
  const blocks: RegistryBlock[] = [
    {
      title: 'label.skill-definition',
      subtitle: 'message.skill-definition-description',
      annotation: editable ? undefined : 'label.skill-source-git',
      rowEditors: editable
        ? {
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
