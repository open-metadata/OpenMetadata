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

import { Box } from '@openmetadata/ui-core-components';
import { useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import NoDataPlaceholder from '../../../components/common/EmptyPlaceholder/NoDataPlaceholder';
import SomethingWentWrongPlaceholder from '../../../components/common/EmptyPlaceholder/SomethingWentWrongPlaceholder';
import Loader from '../../../components/common/Loader/Loader';
import { AgentExecution } from '../../../generated/entity/ai/agentExecution';
import { getRegistryExecutions } from '../../../rest/aiRegistryExecutionsAPI';
import { formatDateTime } from '../../../utils/date-time/DateTimeUtils';
import { milliseconds } from './RegistryApplicationDetail.utils';
import type { RegistryBlock, RegistryValue } from './RegistryDetail.types';
import { RegistrySpecification } from './RegistrySpecification';

interface RegistryExecutionListProps {
  type: 'aiApplication' | 'mcpServer';
  id: string;
}

function agentValues(entry: AgentExecution, duration?: number) {
  const metrics = entry.metrics;

  return [
    entry.agentVersion,
    milliseconds(duration ?? metrics?.totalLatencyMs),
    metrics?.totalTokens,
    metrics?.totalCost,
    metrics?.modelCallCount ?? entry.modelCalls?.length,
    metrics?.toolCallCount ?? entry.toolCalls?.length,
    metrics?.piiDataAccessed?.toString(),
  ];
}

function executionKey(entry: Pick<AgentExecution, 'id' | 'timestamp'>) {
  return entry.id ?? String(entry.timestamp);
}

function executionRow(
  entry: Awaited<ReturnType<typeof getRegistryExecutions>>[number]
): RegistryValue[] {
  const duration =
    entry.endTimestamp == null
      ? undefined
      : entry.endTimestamp - entry.timestamp;
  const common = [
    executionKey(entry),
    formatDateTime(entry.timestamp),
    entry.status,
    entry.executedBy,
    entry.environment,
  ];
  if ('agentId' in entry) {
    return [...common, ...agentValues(entry, duration)];
  }
  const metrics = entry.metrics;

  return [
    ...common,
    entry.serverVersion,
    milliseconds(entry.durationMs ?? duration),
    metrics?.totalResourceAccesses ?? entry.resourceAccesses?.length,
    metrics?.totalPromptUses ?? entry.promptUses?.length,
    metrics?.totalToolCalls ?? entry.toolCalls?.length,
    metrics?.piiDataAccessed?.toString(),
    metrics?.complianceViolations,
  ];
}

function executionBlocks(run: AgentExecution): RegistryBlock[] {
  return [
    {
      title: 'label.model-plural',
      columns: ['label.model', 'label.purpose', 'label.latency', 'label.cost'],
      records: run.modelCalls?.map((call) => [
        call.model && [call.model],
        call.purpose,
        milliseconds(call.latencyMs),
        call.cost,
      ]),
    },
    {
      title: 'label.tool-plural',
      columns: ['label.tool', 'label.latency', 'label.result', 'label.error'],
      records: run.toolCalls?.map((call) => [
        call.tool && [call.tool],
        milliseconds(call.latencyMs),
        call.result,
        call.errorMessage,
      ]),
    },
    {
      title: 'label.data-access',
      columns: [
        'label.asset',
        'label.access-type',
        'label.column-plural',
        'label.row-plural',
        'label.pii-uppercase',
      ],
      records: run.dataAccessed?.map((access) => [
        [access.dataSource],
        access.accessType,
        access.columns,
        access.recordCount,
        access.piiAccessed?.toString(),
      ]),
    },
    {
      title: 'label.validation',
      columns: [
        'label.name',
        'label.passed',
        'label.severity',
        'label.details',
      ],
      records: run.complianceChecks?.map((check) => [
        check.checkName,
        check.passed?.toString(),
        check.severity,
        check.details,
      ]),
    },
  ];
}

function ExecutionTable({
  data,
  type,
}: {
  data: Awaited<ReturnType<typeof getRegistryExecutions>>;
  type: RegistryExecutionListProps['type'];
}) {
  const { t } = useTranslation();
  const [selectedId, setSelectedId] = useState<string>();
  const selected =
    data.find((run) => executionKey(run) === selectedId) ?? data[0];
  const agent = type === 'aiApplication';
  const columns = [
    'label.id',
    'label.started',
    'label.status',
    'label.user',
    'label.environment',
    'label.version',
    'label.duration',
    ...(agent
      ? ['label.token-plural', 'label.cost', 'label.model-plural']
      : ['label.resource-plural', 'label.prompt-plural']),
    'label.tool-plural',
    'label.pii-uppercase',
    ...(!agent ? ['label.violation-plural'] : []),
  ];
  const records = data.map(executionRow);

  return (
    <Box className="tw:min-w-0" direction="col" gap={3}>
      <RegistrySpecification
        block={{
          title: agent ? 'label.recent-run-plural' : 'label.session-plural',
          columns,
          records,
        }}
        onSelectRecord={agent ? setSelectedId : undefined}
      />
      {'agentId' in selected && (
        <>
          <h2 className="tw:m-0 tw:text-md tw:font-semibold">
            {t('label.run-details')} · {executionKey(selected)}
          </h2>
          {executionBlocks(selected).map((block) => (
            <RegistrySpecification block={block} key={block.title} />
          ))}
        </>
      )}
    </Box>
  );
}

export default function RegistryExecutionList({
  type,
  id,
}: RegistryExecutionListProps) {
  const { data, isLoading, isError, refetch } = useQuery({
    queryKey: ['registry-executions', type, id],
    queryFn: ({ signal }) => getRegistryExecutions(type, id, signal),
  });
  if (isLoading) {
    return <Loader />;
  }
  if (isError || !data?.length) {
    return (
      <Box className="tw:relative tw:min-h-64">
        {isError ? (
          <SomethingWentWrongPlaceholder onReload={() => void refetch()} />
        ) : (
          <NoDataPlaceholder />
        )}
      </Box>
    );
  }

  return <ExecutionTable data={data} type={type} />;
}
