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

import { ApplicationType } from '../../../generated/entity/ai/aiApplication';
import { Type } from '../../../generated/entity/ai/aiSkill';
import { ModelType } from '../../../generated/entity/ai/llmModel';
import { ServerType } from '../../../generated/entity/ai/mcpServer';
import { getRegistrySections } from './RegistryDetail.utils';

describe('registry technical details', () => {
  it('shows skill relationships in the definition and Used By, even for older empty packages', () => {
    const skill = {
      id: 'skill',
      name: 'Forecast',
      instructions: '# Guide',
      source: { type: Type.Git },
      files: [
        { path: 'references/guide.md', kind: 'Reference', content: 'Use UTC.' },
      ],
    };
    const agent = {
      id: 'agent',
      type: 'aiApplication',
      fullyQualifiedName: 'Ops.Agent',
    };
    const table = {
      id: 'table',
      type: 'table',
      fullyQualifiedName: 'db.sales',
    };
    const sections = getRegistrySections({
      ...skill,
      dataSources: [table],
      usedByAgents: [agent],
    });

    expect(sections.map((s) => s.id)).toEqual([
      'definition',
      'files',
      'used-by',
    ]);
    expect(sections[0].blocks?.[0].rows).toEqual(
      expect.arrayContaining([
        ['label.data-referenced', [table]],
        ['label.loaded-by', [agent]],
      ])
    );
    expect(sections[1].count).toBe(2);
    expect(sections[1].blocks?.[0]).toMatchObject({
      title: 'SKILL.md',
      content: '# Guide',
    });
    expect(sections[1].blocks?.[1]).toMatchObject({
      title: 'references/guide.md',
      content: 'Use UTC.',
    });
    expect(
      sections[0].blocks?.find((block) => block.title === 'label.instructions')
        ?.content
    ).toBe('# Guide');
    expect(sections[2].references).toEqual([agent]);
    expect(getRegistrySections(skill)[2].references).toEqual([]);
  });

  it('counts an explicitly listed manifest once and joins the recorded Git location', () => {
    const skill = {
      id: 'skill',
      name: 'analyst',
      instructions: '# Current guide',
      source: {
        type: Type.Git,
        repo: 'git@example.com:acme/skills/',
        path: '/analyst/',
        ref: 'v2.3',
      },
      files: [{ path: 'SKILL.md', kind: 'Instructions' }],
    };
    const [definition, files] = getRegistrySections(skill);

    expect(files.count).toBe(1);
    expect(files.blocks?.[0]?.content).toBe('# Current guide');
    expect(definition.blocks?.[0]?.rows).toContainEqual([
      'label.source',
      'git@example.com:acme/skills/analyst/',
    ]);
    expect(definition.blocks?.[0]?.rows).toContainEqual([
      'label.source-revision',
      'v2.3',
    ]);

    const [masked] = getRegistrySections(skill, true);

    expect(masked.blocks?.[0]?.rows?.map(([label]) => label)).not.toContain(
      'label.file-plural'
    );
  });

  it('keeps Runs, Performance and Contract discoverable with no measurements or agreement', () => {
    const asset = {
      id: 'agent',
      name: 'Assistant',
      modelConfigurations: [],
      applicationType: ApplicationType.Agent,
    };
    const sections = getRegistrySections(asset);

    expect(sections.map((s) => s.id)).toEqual([
      'configuration',
      'runs',
      'performance',
      'lineage',
      'contract',
    ]);

    const measured = getRegistrySections({
      ...asset,
      performanceMetrics: { successRate: 0, totalExecutions: 0 },
    });

    expect(measured[2].blocks?.[0].rows).toContainEqual([
      'label.success-rate',
      '0%',
    ]);

    const oddCurrency = getRegistrySections({
      ...asset,
      performanceMetrics: { totalCost: 12, currency: 'dollars' },
    });

    expect(oddCurrency[2].blocks?.[0].rows).toContainEqual([
      'label.total-cost',
      '12 dollars',
    ]);
  });

  it('shows a model’s training data and server inventory on their corresponding tabs', () => {
    const table = {
      id: 'data',
      type: 'table',
      fullyQualifiedName: 'warehouse.orders',
    };
    const model = getRegistrySections({
      id: 'model',
      name: 'private-model',
      baseModel: 'gpt-4o-mini',
      modelType: ModelType.FineTuned,
      trainingMetadata: { trainingDatasets: [table] },
    });

    expect(model.map((s) => s.id)).toEqual([
      'model',
      'training',
      'used-by',
      'lineage',
      'contract',
    ]);
    expect(model[1].blocks?.[0].rows).toContainEqual([
      'trainingDatasets',
      [table],
    ]);

    const server = getRegistrySections({
      id: 'server',
      name: 'warehouse-mcp',
      serverType: ServerType.Database,
      tools: [
        { name: 'query', description: 'Query the warehouse', usageCount: 0 },
      ],
    });

    expect(server.map((s) => s.id)).toEqual([
      'server',
      'tools',
      'resources',
      'prompts',
      'sessions',
      'used-by',
      'lineage',
    ]);
    expect(server[1].blocks?.[0].records?.[0]).toEqual([
      'query',
      'Query the warehouse',
      undefined,
      undefined,
      0,
    ]);
  });

  it('keeps the system prompt and template on the same tab in separate blocks', () => {
    const sections = getRegistrySections({
      id: 'p',
      name: 'Prompt',
      templateContent: '{{report}}',
      systemPrompt: 'Summarize.',
    });

    expect(sections.map((s) => s.id)).toEqual(['template', 'used-by']);
    expect(sections[0].blocks?.map((b) => b.content)).toEqual(
      expect.arrayContaining(['Summarize.', '{{report}}'])
    );
  });
});
