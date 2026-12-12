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

import { MCPServer } from '../../../generated/entity/ai/mcpServer';
import { getEntityName } from '../../../utils/EntityNameUtils';
import { milliseconds, percentage } from './RegistryApplicationDetail.utils';
import {
  RegistryBlock,
  RegistrySection,
  usedBySection,
} from './RegistryDetail.types';

export function serverSections(asset: MCPServer): RegistrySection[] {
  const {
    serverInfo: info,
    connectionConfig: connection,
    usageMetrics: usage,
    dataAccessSummary: access,
  } = asset;
  const blocks: RegistryBlock[] = [
    {
      title: 'label.server',
      rows: [
        ['label.type', asset.serverType],
        ['label.transport-type', asset.transportType],
        ['label.protocol-version', asset.protocolVersion],
        ['label.endpoint', connection?.url ?? asset.deploymentUrl],
        ['label.name', info?.serverName],
        ['label.version', info?.serverVersion],
        ['label.provider', info?.vendor],
        ['label.repository-url', info?.repositoryUrl],
        ['label.documentation', info?.documentationUrl ?? asset.documentation],
        ['label.timeout', connection?.timeout],
        ['label.retry', connection?.retryAttempts],
      ],
    },
  ];
  if (access) {
    blocks.push({
      title: 'label.data-access',
      rows: [
        ['label.data-sources', access.dataSources],
        ['label.type', access.accessPatterns],
        ['label.sensitivity', access.sensitivityLevel],
      ],
    });
  }
  if (usage) {
    blocks.push({
      title: 'label.usage',
      rows: [
        ['label.count', usage.totalInvocations],
        ['label.success-rate', percentage(usage.successRate)],
        ['label.latency', milliseconds(usage.averageLatencyMs)],
        ['P95', milliseconds(usage.p95LatencyMs)],
        ['label.user-plural', usage.uniqueUsers],
      ],
    });
  }

  return [
    { id: 'server', label: 'label.server', blocks },
    {
      id: 'tools',
      label: 'label.tool-plural',
      count: asset.tools?.length,
      blocks: [
        {
          title: 'label.tool-plural',
          columns: [
            'label.tool',
            'label.description',
            'label.category',
            'label.risk-level',
            'label.usage',
          ],
          records:
            asset.tools?.map((tool) => [
              getEntityName(tool),
              tool.description,
              tool.toolCategory,
              tool.riskLevel,
              tool.usageCount,
            ]) ?? [],
        },
      ],
    },
    {
      id: 'resources',
      label: 'label.resource-plural',
      count: asset.resources?.length,
      blocks: [
        {
          title: 'label.resource-plural',
          columns: [
            'label.name',
            'label.type',
            'label.uri',
            'label.access',
            'label.asset',
          ],
          records:
            asset.resources?.map((r) => [
              getEntityName(r),
              r.resourceType,
              r.uri,
              r.accessLevel,
              r.sourceEntity ? [r.sourceEntity] : undefined,
            ]) ?? [],
        },
      ],
    },
    {
      id: 'prompts',
      label: 'label.prompt-plural',
      count: asset.prompts?.length,
      blocks: [
        {
          title: 'label.prompt-plural',
          columns: [
            'label.name',
            'label.description',
            'label.type',
            'label.argument-plural',
          ],
          records:
            asset.prompts?.map((p) => [
              getEntityName(p),
              p.description,
              p.promptType,
              p.arguments?.map((a) => a.name),
            ]) ?? [],
        },
      ],
    },
    { id: 'sessions', label: 'label.session-plural' },
    usedBySection(asset.usedByApplications),
    { id: 'lineage', label: 'label.lineage' },
  ];
}
