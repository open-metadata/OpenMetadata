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
  Badge,
  Box,
  ButtonUtility,
  Owner,
  Typography,
} from '@openmetadata/ui-core-components';
import { Dataflow03 } from '@openmetadata/ui-core-components/icons';
import { useMemo, type Key } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import {
  LIST_PAGE_SIZE_OPTIONS,
  NO_DATA,
  PAGE_SIZE_BASE,
} from '../../../constants/constants';
import { LineageDirection } from '../../../generated/api/lineage/lineageQuery';
import type { EntityReference } from '../../../generated/type/entityReference';
import { getEntityLinkFromType } from '../../../utils/EntityLinkUtils';
import { getEntityName } from '../../../utils/EntityNameUtils';
import entityUtilClassBase from '../../../utils/EntityUtilClassBase';
import { DomainLabel } from '../../common/DomainLabel/DomainLabel.component';
import NoDataPlaceholder from '../../common/EmptyPlaceholder/NoDataPlaceholder';
import type { PagingHandlerParams } from '../../common/NextPrevious/NextPrevious.interface';
import EntityPopOverCard from '../../common/PopOverCard/EntityPopOverCard';
import type { ColumnsType } from '../../common/Table/Table.interface';
import TableV2 from '../../common/Table/TableV2';
import TierTag from '../../common/TierTag';
import { EImpactLevel } from '../../LineageTable/LineageTable.interface';
import {
  getConsequenceLabels,
  getResultLabels,
  RESULT_COLORS,
} from './ImpactAnalysis.constants';
import type {
  ImpactAnswer,
  ImpactedAssetDocument,
  ImpactOptions,
  ImpactRow,
  ImpactTableRow,
} from './ImpactAnalysis.types';
import {
  getColumnName,
  getShortColumnName,
  getTableRows,
} from './ImpactAnalysis.utils';

const ALWAYS_VISIBLE = ['name', 'column'];
const VISIBLE_BY_DEFAULT = [
  'type',
  'depth',
  'result',
  'from',
  'owners',
  'domains',
  'tier',
  'why',
];

interface ImpactTableProps {
  answer?: ImpactAnswer;
  isLoading: boolean;
  options: ImpactOptions;
  search: string;
  selected: ImpactTableRow[];
  paging: {
    currentPage: number;
    pageSize: number;
    handlePageChange: (page: number) => void;
    handlePageSizeChange: (size: number) => void;
  };
  onSelect: (rows: ImpactTableRow[]) => void;
  onExplain: (row: ImpactRow) => void;
}

const ImpactTable = ({
  answer,
  isLoading,
  options,
  search,
  selected,
  paging,
  onSelect,
  onExplain,
}: ImpactTableProps) => {
  const { t } = useTranslation();
  const isColumnLevel = options.level === EImpactLevel.ColumnLevel;
  const rows = useMemo(
    () => getTableRows(answer?.data ?? [], options.level, search),
    [answer?.data, options.level, search]
  );
  const columns = useMemo<ColumnsType<ImpactTableRow>>(() => {
    const resultLabels = getResultLabels(t);
    const consequenceLabels = getConsequenceLabels(t);
    const columnParts: ColumnsType<ImpactTableRow> = [
      {
        title: t('label.impacted-column-plural'),
        dataIndex: 'column',
        key: 'column',
        render: (_: unknown, { asset, column }: ImpactTableRow) =>
          column
            ? getColumnName(column.name, asset.fullyQualifiedName)
            : NO_DATA,
      },
      {
        title: t('label.source-column-plural'),
        dataIndex: 'column',
        key: 'from',
        render: (_: unknown, { column }: ImpactTableRow) => (
          <Box direction="col">
            {(column?.from ?? []).map((from) => (
              <Typography key={from} size="text-sm" title={from}>
                {getShortColumnName(from)}
              </Typography>
            ))}
            {column?.function ? (
              <Typography className="tw:text-tertiary" size="text-xs">
                {column.function}
              </Typography>
            ) : null}
          </Box>
        ),
      },
    ];

    return [
      {
        title: t('label.name'),
        dataIndex: 'asset',
        key: 'name',
        render: (asset: ImpactedAssetDocument) => (
          <EntityPopOverCard
            entityFQN={asset.fullyQualifiedName}
            entityType={asset.entityType}>
            <Link
              data-testid={`impact-asset-${asset.name}`}
              to={getEntityLinkFromType(
                asset.fullyQualifiedName,
                asset.entityType
              )}>
              {getEntityName(asset)}
            </Link>
          </EntityPopOverCard>
        ),
      },
      ...(isColumnLevel ? columnParts : []),
      {
        title: t('label.type'),
        dataIndex: ['asset', 'entityType'],
        key: 'type',
        render: (type: string) =>
          entityUtilClassBase.getFormattedEntityType(type),
      },
      {
        title: t('label.depth'),
        dataIndex: 'depth',
        key: 'depth',
        render: (_: unknown, { column, depth }: ImpactTableRow) =>
          column?.depth ?? depth,
      },
      {
        title: t('label.result'),
        dataIndex: 'result',
        key: 'result',
        render: (_: unknown, { result, consequence }: ImpactTableRow) => (
          <Badge color={RESULT_COLORS[result]} size="sm">
            {consequence
              ? consequenceLabels[consequence]
              : resultLabels[result]}
          </Badge>
        ),
      },
      {
        title: t('label.owner-plural'),
        dataIndex: ['asset', 'owners'],
        key: 'owners',
        render: (owners?: EntityReference[]) => (
          <Owner
            isCompactView={false}
            labelVariant="cell"
            owners={owners}
            showLabel={false}
          />
        ),
      },
      {
        title: t('label.domain-plural'),
        dataIndex: ['asset', 'domains'],
        key: 'domains',
        render: (domains: EntityReference[], { asset }: ImpactTableRow) => (
          <DomainLabel
            multiple
            domains={domains}
            entityFqn=""
            entityId=""
            entityType={asset.entityType}
            showDomainHeading={false}
          />
        ),
      },
      {
        title: t('label.tier'),
        dataIndex: ['asset', 'tier'],
        key: 'tier',
        render: (tier?: ImpactedAssetDocument['tier']) =>
          tier ? <TierTag tier={tier} /> : NO_DATA,
      },
      {
        title: t('label.tag-plural'),
        dataIndex: ['asset', 'tags'],
        key: 'tags',
        render: (tags: ImpactedAssetDocument['tags'] = []) =>
          tags.length > 0
            ? tags.map(({ tagFQN }) => tagFQN).join(', ')
            : NO_DATA,
      },
      {
        title: t('label.impact-assets-behind'),
        dataIndex: 'furtherAssets',
        key: 'furtherAssets',
        render: (assets?: number) => assets?.toLocaleString() ?? NO_DATA,
      },
      {
        title: '',
        dataIndex: 'key',
        key: 'why',
        render: (_: unknown, row: ImpactTableRow) => (
          <ButtonUtility
            color="tertiary"
            data-testid={`impact-why-${row.asset.name}`}
            icon={Dataflow03}
            size="sm"
            tooltip={t('label.impact-why')}
            onClick={() => onExplain(row)}
          />
        ),
      },
    ];
  }, [t, isColumnLevel, onExplain]);

  return (
    <TableV2
      cellClassName="tw:p-2 tw:align-middle"
      columns={columns}
      containerClassName="tw:rounded-xl"
      customPaginationProps={{
        paging: { total: answer?.total ?? 0 },
        currentPage: paging.currentPage,
        pageSize: paging.pageSize,
        isNumberBased: true,
        showPagination: (answer?.total ?? 0) > PAGE_SIZE_BASE,
        onShowSizeChange: paging.handlePageSizeChange,
        pagesizeOptions: LIST_PAGE_SIZE_OPTIONS,
        pagingHandler: ({ currentPage }: PagingHandlerParams) =>
          paging.handlePageChange(currentPage),
      }}
      data-testid="impact-table"
      dataSource={rows}
      defaultVisibleColumns={VISIBLE_BY_DEFAULT}
      entityType={isColumnLevel ? 'impact_of_columns' : 'impact_of_assets'}
      key={`${options.level}-${options.direction}`}
      loading={isLoading}
      locale={{
        emptyText: (
          <div className="tw:relative tw:min-h-60 tw:w-full tw:rounded-xl tw:bg-surface">
            <NoDataPlaceholder
              data-testid="no-data-placeholder"
              description={
                options.direction === LineageDirection.Downstream
                  ? t('message.impact-nothing-downstream')
                  : t('message.impact-nothing-upstream')
              }
            />
          </div>
        ),
      }}
      pagination={false}
      rowKey="key"
      rowSelection={{
        type: 'checkbox',
        selectedRowKeys: selected.map(({ key }) => key),
        onChange: (_: Key[], chosen: ImpactTableRow[]) => onSelect(chosen),
      }}
      staticVisibleColumns={ALWAYS_VISIBLE}
      // No column carries a width: a fixed layout would split the table into
      // equal shares, however short a depth and however long a name is.
      tableLayout="auto"
    />
  );
};

export default ImpactTable;
