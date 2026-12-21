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

import { AIApplication } from '../../../generated/entity/ai/aiApplication';
import { formatDateTime } from '../../../utils/date-time/DateTimeUtils';
import { RegistryBlock, RegistrySection } from './RegistryDetail.types';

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
  const { performanceMetrics: m, qualityMetrics: q, safetyMetrics: s } = asset;
  const blocks: RegistryBlock[] = [];
  if (m) {
    blocks.push({
      title: 'label.performance',
      rows: [
        ['label.execution-plural', m.totalExecutions],
        ['label.success-rate', percentage(m.successRate)],
        ['label.latency', milliseconds(m.averageLatencyMs)],
        ['P95', milliseconds(m.p95LatencyMs)],
        ['P99', milliseconds(m.p99LatencyMs)],
        [
          'label.cost',
          m.totalCost == null
            ? undefined
            : [m.totalCost, m.currency].filter((v) => v != null).join(' '),
        ],
      ],
    });
  }
  if (q) {
    blocks.push({
      title: 'label.quality',
      rows: Object.entries(q).map(([key, value]) => [key, percentage(value)]),
    });
  }
  if (s) {
    blocks.push({
      title: 'label.safety',
      rows: [
        ['piiLeakageRate', percentage(s.piiLeakageRate)],
        ['harmfulContentRate', percentage(s.harmfulContentRate)],
        ['promptInjectionAttempts', s.promptInjectionAttempts],
        ['blockedRequests', s.blockedRequests],
      ],
    });
  }

  return blocks;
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
          rows: [
            ['label.application-type', asset.applicationType],
            ['label.stage', asset.developmentStage],
            [
              'label.framework',
              [
                [framework?.name, framework?.version].filter(Boolean).join(' '),
                framework?.language,
              ]
                .filter(Boolean)
                .join(' · '),
            ],
            ['label.source-code', asset.sourceCode],
            ['label.deployment', asset.deploymentUrl],
            ['label.documentation', asset.documentation],
            ['label.test-suite-plural', asset.testSuites],
            [
              'label.last-run',
              asset.performanceMetrics?.lastExecutionAt == null
                ? undefined
                : formatDateTime(asset.performanceMetrics.lastExecutionAt),
            ],
          ],
        },
        {
          title: 'label.model-plural',
          columns: ['label.model', 'label.purpose', 'label.parameter-plural'],
          records:
            asset.modelConfigurations?.map((c) => [
              [c.model],
              c.purpose,
              c.parameters && JSON.stringify(c.parameters),
            ]) ?? [],
          rows: asset.primaryModel
            ? [['label.primary-model', [asset.primaryModel]]]
            : undefined,
        },
        {
          title: 'label.related-asset-plural',
          rows: [
            ['label.prompt-templates', asset.promptTemplates],
            ['label.mcp-servers', asset.mcpServers],
            ['label.tool-plural', asset.tools],
            ['label.knowledge-base-plural', asset.knowledgeBases],
            ['label.data-sources', asset.dataSources],
            ['label.upstream', asset.upstreamApplications],
            ['label.downstream', asset.downstreamApplications],
          ],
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
