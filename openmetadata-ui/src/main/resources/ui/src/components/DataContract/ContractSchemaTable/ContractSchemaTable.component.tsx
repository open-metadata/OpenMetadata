/*
 *  Copyright 2025 Collate.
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
import { Badge, Box, Grid, Typography } from '@openmetadata/ui-core-components';
import { getLayoutGutter } from '../../../utils/common/layout.utils';

import { CheckCircle02, XCircle } from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import { useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { NO_DATA_PLACEHOLDER } from '../../../constants/constants';
import { EntityType } from '../../../enums/entity.enum';
import { Column } from '../../../generated/entity/data/table';
import { SchemaValidation } from '../../../generated/entity/datacontract/dataContractResult';
import { usePageSizeState } from '../../../hooks/paging/usePageSizeState';
import { getContractStatusType } from '../../../utils/DataContract/DataContractUtils';
import {
  ContractSchemaDiffRow,
  getContractSchemaDiffRows,
} from '../../../utils/DataContract/DataContractVersionUtils';
import { useRequiredParams } from '../../../utils/useRequiredParams';
import StatusBadgeV2 from '../../common/StatusBadge/StatusBadgeV2.component';
import {
  ColumnsType,
  ColumnType,
  TablePaginationConfig,
} from '../../common/Table/Table.interface';
import Table from '../../common/Table/TableV2';
import ContractDiffText from '../../data-contract/ContractDiffText/ContractDiffText';

const ContractSchemaTable: React.FC<{
  schemaDetail: Column[];
  contractStatus?: string;
  latestSchemaValidationResult?: SchemaValidation;
  /**
   * The columns of the version this one is compared with (`[]` when it had none). Set only on
   * the version page; it marks what changed between the two.
   */
  previousSchema?: Column[];
  /** Type of the contract's entity, for routes without an `entityType` param. */
  entityType?: string;
}> = ({
  schemaDetail,
  contractStatus,
  latestSchemaValidationResult,
  previousSchema,
  entityType: entityTypeProp,
}) => {
  const { t } = useTranslation();
  const { entityType: entityTypeParam } = useRequiredParams<{
    entityType: EntityType;
  }>();
  const entityType = entityTypeProp ?? entityTypeParam;

  const dataSource = useMemo(
    () => getContractSchemaDiffRows(schemaDetail, previousSchema),
    [schemaDetail, previousSchema]
  );
  const [pageSize] = usePageSizeState();

  const tablePaginationProps: TablePaginationConfig = useMemo(
    () => ({
      size: 'default',
      pageSize,
    }),
    [pageSize]
  );

  const schemaColumns: ColumnsType<ContractSchemaDiffRow> = useMemo(
    () => [
      {
        title: t('label.name'),
        dataIndex: 'name',
        key: 'name',
        render: (name: string, record: ContractSchemaDiffRow) => (
          <Typography className="text-primary">
            <ContractDiffText status={record.diffStatus} value={name} />
          </Typography>
        ),
      },
      {
        title: t('label.type'),
        dataIndex: 'dataType',
        key: 'dataType',
        render: (type: string, record: ContractSchemaDiffRow) => (
          <Badge
            bordered={false}
            className="tw:mr-2 tw:inline-flex tw:max-w-full tw:whitespace-normal tw:font-medium"
            color="purple"
            size="sm"
            type="color">
            <ContractDiffText
              previousValue={record.previousColumn?.dataType}
              status={record.diffStatus}
              value={type}
            />
          </Badge>
        ),
      },
      ...(entityType === EntityType.TABLE
        ? [
            {
              title: t('label.constraint-plural'),
              dataIndex: 'constraint',
              key: 'constraint',
              render: (constraint: string, record: ContractSchemaDiffRow) => (
                <div>
                  {constraint || record.previousColumn?.constraint ? (
                    <Badge
                      bordered={false}
                      className="tw:mr-2 tw:inline-flex tw:max-w-full tw:whitespace-normal tw:font-medium"
                      color="blue"
                      size="sm"
                      type="color">
                      <ContractDiffText
                        previousValue={
                          record.previousColumn
                            ? record.previousColumn.constraint ?? ''
                            : undefined
                        }
                        status={record.diffStatus}
                        value={constraint ?? ''}
                      />
                    </Badge>
                  ) : (
                    <Typography data-testid="no-constraints">
                      {NO_DATA_PLACEHOLDER}
                    </Typography>
                  )}
                </div>
              ),
            },
          ]
        : []),
      ...(latestSchemaValidationResult
        ? [
            {
              title: t('label.column-status'),
              dataIndex: 'name',
              key: 'columnStatus',
              align: 'center',
              render: (name: string) => {
                const isColumnFailed =
                  latestSchemaValidationResult?.failedFields?.includes(name);
                const iconClass = isColumnFailed ? 'failed' : 'success';

                const StatusIcon = isColumnFailed ? XCircle : CheckCircle02;

                return (
                  <StatusIcon
                    className={classNames(
                      'column-status-icon tw:text-md',
                      iconClass,
                      isColumnFailed
                        ? 'tw:text-utility-error-600'
                        : 'tw:text-utility-success-700'
                    )}
                    data-testid={`schema-column-${name}-${iconClass}`}
                    size={16}
                  />
                );
              },
            } as ColumnType<ContractSchemaDiffRow>,
          ]
        : []),
    ],
    [entityType, latestSchemaValidationResult]
  );

  return (
    <Grid
      className="layout-row layout-grid contract-schema-component-container"
      style={{ ...getLayoutGutter(20) }}>
      <Grid.Item className="layout-column" span={12}>
        <Table
          columns={schemaColumns}
          dataSource={dataSource}
          pagination={tablePaginationProps}
          rowKey="name"
          size="small"
        />
      </Grid.Item>
      <Grid.Item className="layout-column d-flex justify-end" span={12}>
        {contractStatus && (
          <Box
            align="center"
            className="contract-status-container tw:self-start"
            gap={3}>
            <Typography
              className="contract-status-label tw:text-secondary"
              size="text-sm"
              weight="medium">{`${t('label.entity-status', {
              entity: t('label.schema'),
            })} :`}</Typography>
            <StatusBadgeV2
              dataTestId="contract-status-card-item-schema-status"
              label={contractStatus}
              status={getContractStatusType(contractStatus)}
            />
          </Box>
        )}
      </Grid.Item>
    </Grid>
  );
};

export default ContractSchemaTable;
