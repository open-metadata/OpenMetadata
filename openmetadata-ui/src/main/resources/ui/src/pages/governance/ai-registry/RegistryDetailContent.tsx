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

import {
  BadgeWithDot,
  Box,
  Table,
  TableCard,
  Typography,
} from '@openmetadata/ui-core-components';
import { Stars01 } from '@openmetadata/ui-core-components/icons';
import { startCase } from 'lodash';
import { useTranslation } from 'react-i18next';
import { useParams } from 'react-router-dom';
import ActivityFeedProvider from '../../../components/ActivityFeed/ActivityFeedProvider/ActivityFeedProvider';
import { ActivityFeedTab } from '../../../components/ActivityFeed/ActivityFeedTab/ActivityFeedTab.component';
import { ActivityFeedTabs } from '../../../components/ActivityFeed/ActivityFeedTab/ActivityFeedTab.interface';
import SomethingWentWrongPlaceholder from '../../../components/common/EmptyPlaceholder/SomethingWentWrongPlaceholder';
import Loader from '../../../components/common/Loader/Loader';
import {
  AIRegistryEntityType,
  AI_REGISTRY_ASSETS,
} from '../../../constants/aiRegistry.constants';
import { EntityTabs } from '../../../enums/entity.enum';
import { MCPServer } from '../../../generated/entity/ai/mcpServer';
import { useEntityDataContract } from '../../../hooks/governance/dataContract/useEntityDataContract';
import { RegistryAsset } from '../../../rest/aiRegistryAPI';
import { formatDateTime } from '../../../utils/date-time/DateTimeUtils';
import {
  getEntityName,
  getEntityNameLabel,
} from '../../../utils/EntityNameUtils';
import { RegistrySection } from './RegistryDetail.types';
import RegistryExecutionList from './RegistryExecutionList';
import RegistryLineage from './RegistryLineage';
import { REGISTRY_RISK_LEVELS } from './RegistryPresentation.constants';
import RegistrySkillFiles from './RegistrySkillFiles';
import { ReferenceCell, RegistrySpecification } from './RegistrySpecification';

function SectionBlocks({
  current,
  type,
}: {
  current: RegistrySection;
  type: AIRegistryEntityType;
}) {
  const { t } = useTranslation();
  if (current.references) {
    return (
      <TableCard.Root size="compact">
        <Table aria-label={t(current.label)}>
          <Table.Header>
            <Table.Head isRowHeader id="name" label={t('label.name')} />
            <Table.Head id="type" label={t('label.type')} />
            <Table.Head
              id="version"
              label={t(
                type === 'llmModel' ? 'label.version' : 'label.pinned-version'
              )}
            />
            <Table.Head id="calls" label={t('label.call-plural')} />
          </Table.Header>
          <Table.Body renderEmptyState={() => t('label.no-data')}>
            {current.references.map((ref) => {
              const assetType = AI_REGISTRY_ASSETS.find(
                ({ entityType }) => entityType === ref.type
              );

              return (
                <Table.Row id={ref.id} key={ref.id}>
                  <Table.Cell>
                    <ReferenceCell entity={ref} />
                  </Table.Cell>
                  <Table.Cell>
                    {assetType
                      ? t(assetType.labelKey)
                      : getEntityNameLabel(ref.type)}
                  </Table.Cell>
                  {/* Catalog references identify the consumer. They carry no pin or invocation count. */}
                  <Table.Cell>—</Table.Cell>
                  <Table.Cell>—</Table.Cell>
                </Table.Row>
              );
            })}
          </Table.Body>
        </Table>
      </TableCard.Root>
    );
  }
  if (current.blocks?.length) {
    return (
      <Box direction="col" gap={3}>
        {current.blocks.map((block) => (
          <RegistrySpecification block={block} key={block.title} />
        ))}
      </Box>
    );
  }

  return current.id === 'overview' ? null : (
    <RegistrySpecification block={{ title: current.label }} />
  );
}

function ToolTable({ tools = [] }: { tools: MCPServer['tools'] }) {
  const { t } = useTranslation();

  return (
    <TableCard.Root size="compact">
      <Table aria-label={t('label.tool-plural')}>
        <Table.Header>
          <Table.Head isRowHeader id="name" label={t('label.tool')} />
          <Table.Head id="description" label={t('label.description')} />
          <Table.Head id="category" label={t('label.category')} />
          <Table.Head id="risk" label={t('label.risk-level')} />
          <Table.Head id="calls" label={t('label.call-plural')} />
        </Table.Header>
        <Table.Body renderEmptyState={() => t('label.no-data')}>
          {tools.map((tool) => {
            const risk = tool.riskLevel && REGISTRY_RISK_LEVELS[tool.riskLevel];

            return (
              <Table.Row id={tool.name} key={tool.name}>
                <Table.Cell>
                  <Box align="center" className="tw:min-w-0" gap={3}>
                    <span
                      aria-hidden
                      className="tw:flex tw:size-9 tw:shrink-0 tw:items-center tw:justify-center tw:rounded-lg tw:border tw:border-secondary tw:text-utility-pink-700">
                      <Stars01 className="tw:size-5" />
                    </span>
                    <Typography
                      ellipsis
                      className="tw:text-primary"
                      size="text-sm"
                      weight="semibold">
                      {getEntityName(tool)}
                    </Typography>
                  </Box>
                </Table.Cell>
                <Table.Cell>{tool.description || '—'}</Table.Cell>
                <Table.Cell>
                  {tool.toolCategory
                    ? startCase(tool.toolCategory.replace(/Operation$/, ''))
                    : '—'}
                </Table.Cell>
                <Table.Cell>
                  {risk ? (
                    <BadgeWithDot
                      color={risk.color}
                      size="sm"
                      type="pill-color">
                      {t(risk.labelKey)}
                    </BadgeWithDot>
                  ) : (
                    '—'
                  )}
                </Table.Cell>
                <Table.Cell>
                  {tool.usageCount?.toLocaleString() ?? '—'}
                </Table.Cell>
              </Table.Row>
            );
          })}
        </Table.Body>
      </Table>
    </TableCard.Root>
  );
}

function RegistryContract({
  id,
  type,
}: {
  id: string;
  type: AIRegistryEntityType;
}) {
  const { data, isLoading, isError, refetch } = useEntityDataContract(id, type);
  if (isLoading) {
    return <Loader />;
  }
  if (isError) {
    return <SomethingWentWrongPlaceholder onReload={() => void refetch()} />;
  }

  return (
    <RegistrySpecification
      block={
        data
          ? {
              title: 'label.contract',
              rows: [
                ['label.name', getEntityName(data)],
                ['label.status', data.entityStatus],
                ['label.description', data.description],
                ['label.last-run-result', data.latestResult?.status],
                [
                  'label.last-run',
                  data.latestResult?.timestamp &&
                    formatDateTime(data.latestResult.timestamp),
                ],
                ['label.usage', data.termsOfUse?.content],
                ['label.test-case-plural', data.qualityExpectations],
                ['label.owner-plural', data.owners],
              ],
            }
          : { title: 'label.contract' }
      }
    />
  );
}

function assetSpecificTab(id: string, asset: RegistryAsset) {
  if (id === 'files' && 'instructions' in asset) {
    return <RegistrySkillFiles asset={asset} />;
  }
  if (id === 'tools' && 'serverType' in asset) {
    return <ToolTable tools={asset.tools} />;
  }

  return undefined;
}

export default function RegistryDetailContent({
  current,
  type,
  fqn,
  asset,
  onRefresh,
  historical,
}: {
  current: RegistrySection;
  type: AIRegistryEntityType;
  fqn: string;
  asset: RegistryAsset;
  onRefresh: () => void;
  historical: boolean;
}) {
  const params = useParams();
  const id = asset.id;
  if (current.id === EntityTabs.ACTIVITY_FEED) {
    return (
      <ActivityFeedProvider>
        <ActivityFeedTab
          entityType={type}
          owners={asset.owners}
          subTab={
            params.subTab === ActivityFeedTabs.TASKS
              ? ActivityFeedTabs.TASKS
              : ActivityFeedTabs.ALL
          }
          urlFqn={fqn}
          onFeedUpdate={onRefresh}
        />
      </ActivityFeedProvider>
    );
  }
  if (current.id === 'lineage') {
    return <RegistryLineage asset={asset} type={type} />;
  }
  if (
    ['runs', 'sessions'].includes(current.id) &&
    (type === 'aiApplication' || type === 'mcpServer')
  ) {
    return <RegistryExecutionList id={id} type={type} />;
  }
  const assetTab = assetSpecificTab(current.id, asset);
  if (assetTab) {
    return assetTab;
  }
  if (current.id === 'contract' && !historical) {
    return <RegistryContract id={id} type={type} />;
  }

  return <SectionBlocks current={current} type={type} />;
}
