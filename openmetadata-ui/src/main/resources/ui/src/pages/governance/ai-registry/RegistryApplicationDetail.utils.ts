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

import { capitalize, lowerCase } from 'lodash';
import {
  AIApplication,
  Purpose,
} from '../../../generated/entity/ai/aiApplication';
import { EntityReference } from '../../../generated/type/entityReference';
import { formatDateTime } from '../../../utils/date-time/DateTimeUtils';
import {
  RegistryBlock,
  RegistryRow,
  RegistrySection,
  RegistryValue,
} from './RegistryDetail.types';

export function money(value?: number, currency = 'USD') {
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

export const percentage = (ratio?: number) =>
  ratio == null
    ? undefined
    : ratio.toLocaleString(undefined, {
        style: 'percent',
        maximumFractionDigits: 2,
      });
export const milliseconds = (value?: number) =>
  value == null ? undefined : `${value.toLocaleString()} ms`;

function performanceBlocks(asset: AIApplication): RegistryBlock[] {
  const {
    performanceMetrics: m = {},
    qualityMetrics: q = {},
    safetyMetrics: s = {},
  } = asset;
  const count = (value?: number) => value?.toLocaleString();

  return [
    {
      title: 'label.performance',
      layout: 'metrics',
      rows: [
        ['label.run-plural', count(m.totalExecutions)],
        ['label.success-rate', percentage(m.successRate)],
        ['label.average-response-time', milliseconds(m.averageLatencyMs)],
        ['label.slowest-5-percent-p95', milliseconds(m.p95LatencyMs)],
        ['label.slowest-1-percent-p99', milliseconds(m.p99LatencyMs)],
        ['label.total-cost', money(m.totalCost, m.currency)],
      ],
    },
    {
      title: 'label.quality',
      layout: 'metrics',
      rows: [
        ['label.answer-relevancy', percentage(q.answerRelevancy)],
        ['label.context-precision', percentage(q.contextPrecision)],
        ['label.faithfulness', percentage(q.faithfulness)],
        ['label.hallucination-rate', percentage(q.hallucinationRate)],
      ],
    },
    {
      title: 'label.safety',
      layout: 'metrics',
      rows: [
        ['label.pii-leakage-rate', percentage(s.piiLeakageRate)],
        ['label.harmful-content-rate', percentage(s.harmfulContentRate)],
        [
          'label.prompt-injection-attempt-plural',
          count(s.promptInjectionAttempts),
        ],
        ['label.blocked-request-plural', count(s.blockedRequests)],
      ],
    },
  ];
}

const titleCase = (key: string) => capitalize(lowerCase(key));

function modelRecords(asset: AIApplication): RegistryValue[][] {
  const models = asset.modelConfigurations?.length
    ? asset.modelConfigurations
    : [];
  if (!models.length && asset.primaryModel) {
    models.push({ model: asset.primaryModel, purpose: Purpose.Primary });
  }

  return models.map((c) => [
    [c.model],
    titleCase(c.purpose),
    Object.entries(c.parameters ?? {}).map(
      ([key, value]) =>
        `${titleCase(key)} ${
          typeof value === 'number' ? value.toLocaleString() : value
        }`
    ),
  ]);
}

function relatedRows(asset: AIApplication): RegistryRow[] {
  const rows: [string, EntityReference[] | undefined][] = [
    ['label.prompt-templates', asset.promptTemplates],
    ['label.mcp-servers', asset.mcpServers],
    ['label.tool-plural', asset.tools],
    ['label.knowledge-base-plural', asset.knowledgeBases],
    ['label.data-sources', asset.dataSources],
    ['label.upstream', asset.upstreamApplications],
    ['label.downstream', asset.downstreamApplications],
  ];

  return rows.map(([label, value]) => [label, value ?? []]);
}

export function applicationSections(asset: AIApplication): RegistrySection[] {
  const { framework } = asset;

  return [
    {
      id: 'configuration',
      label: 'label.configuration',
      blocks: [
        {
          title: 'label.application',
          layout: 'fields',
          rowEditors: {
            'label.application-type': 'applicationType',
            'label.framework': 'framework.name',
            'label.source-code': 'sourceCode',
            'label.deployment': 'deploymentUrl',
          },
          rows: [
            ['label.application-type', asset.applicationType],
            [
              'label.framework',
              [
                [framework?.name, framework?.version].filter(Boolean).join(' '),
                framework?.language,
              ]
                .filter(Boolean)
                .join(' · '),
            ],
            [
              'label.last-run',
              asset.performanceMetrics?.lastExecutionAt == null
                ? undefined
                : formatDateTime(asset.performanceMetrics.lastExecutionAt),
            ],
            ['label.source-code', asset.sourceCode],
            ['label.deployment', asset.deploymentUrl],
            ['label.documentation', asset.documentation],
            ['label.test-suite-plural', asset.testSuites ?? []],
          ],
        },
        {
          title: 'label.model-plural',
          columns: ['label.model', 'label.purpose', 'label.parameter-plural'],
          records: modelRecords(asset),
        },
        {
          title: 'label.related-asset-plural',
          layout: 'fields',
          showTotal: true,
          rowEditors: {
            'label.prompt-templates': 'promptTemplates',
            'label.mcp-servers': 'mcpServers',
            'label.data-sources': 'dataSources',
          },
          rows: relatedRows(asset),
        },
      ],
    },
    { id: 'runs', label: 'label.run-plural' },
    {
      id: 'performance',
      label: 'label.performance',
      blocks: performanceBlocks(asset),
    },
    { id: 'lineage', label: 'label.lineage' },
    {
      id: 'contract',
      label: 'label.contract',
      references: asset.dataContract ? [asset.dataContract] : [],
    },
  ];
}
