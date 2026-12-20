/*
 *  Copyright 2022 Collate.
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
  ButtonUtility,
  Tooltip,
  Typography,
} from '@openmetadata/ui-core-components';
import { Edit01, Trash01 } from '@openmetadata/ui-core-components/icons';

import { isUndefined } from 'lodash';
import { useCallback, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link, useNavigate } from 'react-router-dom';
import DeleteModal from '../../components/common/DeleteModal/DeleteModal';
import PermissionPlaceholder from '../../components/common/EmptyPlaceholder/PermissionPlaceholder';
import { PagingHandlerParams } from '../../components/common/NextPrevious/NextPrevious.interface';
import { ColumnsType } from '../../components/common/Table/Table.interface';
import Table from '../../components/common/Table/TableV2';
import { EmptyGraphPlaceholder } from '../../components/DataInsight/EmptyGraphPlaceholder';
import { INITIAL_PAGING_VALUE, pagingObject } from '../../constants/constants';
import { usePermissionProvider } from '../../context/PermissionProvider/PermissionProvider';
import { EntityType, TabSpecificField } from '../../enums/entity.enum';
import { ResourceEntity } from '../../enums/permissions.enum';
import { Kpi, KpiTargetType } from '../../generated/dataInsight/kpi/kpi';
import { Operation } from '../../generated/entity/policies/policy';
import { Paging } from '../../generated/type/paging';
import { useSavedPageSize } from '../../hooks/paging/useSavedPageSize';
import { useBulkEntityPermissions } from '../../hooks/useEntityPermissions/useBulkEntityPermissions';
import { getListKPIs } from '../../rest/KpiAPI';
import { formatDateTime } from '../../utils/date-time/DateTimeUtils';
import { hardDeleteEntity } from '../../utils/DeleteWidget/DeleteWidgetUtils';
import { getEntityName } from '../../utils/EntityNameUtils';
import { shouldShowPager } from '../../utils/PaginationUtils';
import { checkPermission } from '../../utils/PermissionsUtils';
import { getKpiPath } from '../../utils/RouterUtils';
import { descriptionTableObject } from '../../utils/TableColumn.util';

const KPIList = () => {
  const navigate = useNavigate();
  const { savedPageSize: kpiPageSize } = useSavedPageSize();
  const { t } = useTranslation();
  const { permissions } = usePermissionProvider();
  const viewKPIPermission = useMemo(
    () => checkPermission(Operation.ViewAll, ResourceEntity.KPI, permissions),
    [permissions]
  );
  const [kpiList, setKpiList] = useState<Array<Kpi>>([]);
  const [isLoading, setIsLoading] = useState(false);
  const [kpiPage, setKpiPage] = useState(INITIAL_PAGING_VALUE);
  const [kpiPaging, setKpiPaging] = useState<Paging>(pagingObject);
  const [selectedKpi, setSelectedKpi] = useState<Kpi>();
  const [isDeleting, setIsDeleting] = useState(false);
  const { flagsByFqn } = useBulkEntityPermissions(
    ResourceEntity.KPI,
    kpiList.map((kpi) => kpi.fullyQualifiedName ?? '')
  );

  const fetchKpiList = useCallback(
    async (param?: Record<string, string>) => {
      try {
        setIsLoading(true);
        const response = await getListKPIs({
          fields: [
            TabSpecificField.START_DATE,
            TabSpecificField.END_DATE,
            TabSpecificField.TARGET_VALUE,
            TabSpecificField.DATA_INSIGHT_CHART,
            TabSpecificField.METRIC_TYPE,
          ],
          limit: kpiPageSize,
          before: param && param.before,
          after: param && param.after,
        });
        setKpiList(response.data);
        setKpiPaging(response.paging);
      } catch {
        setKpiList([]);
        setKpiPaging(pagingObject);
      } finally {
        setIsLoading(false);
      }
    },
    [kpiPageSize]
  );

  const columns = useMemo(() => {
    const col: ColumnsType<Kpi> = [
      {
        title: t('label.name'),
        dataIndex: 'name',
        key: 'name',
        render: (name: string, record) => (
          <Link to={getKpiPath(name)}>{getEntityName(record)}</Link>
        ),
      },
      ...descriptionTableObject<Kpi>({ width: 300 }),
      {
        title: t('label.start-entity', { entity: t('label.date') }),
        dataIndex: 'startDate',
        key: 'startDate',
        render: (startDate: number) => (
          <Typography className="tw:text-primary">
            {formatDateTime(startDate)}
          </Typography>
        ),
      },
      {
        title: t('label.end-date'),
        dataIndex: 'endDate',
        key: 'endDate',
        render: (endDate: number) => (
          <Typography className="tw:text-primary">
            {formatDateTime(endDate)}
          </Typography>
        ),
      },
      {
        title: t('label.target'),
        dataIndex: 'targetValue',
        key: 'targetValue',
        render: (value: Kpi['targetValue'], record: Kpi) => {
          const isPercentageMetric =
            record.metricType === KpiTargetType.Percentage;
          const targetValue = isPercentageMetric ? `${+value}%` : value;

          return (
            <Typography className="tw:text-primary">{targetValue}</Typography>
          );
        },
      },
      {
        title: t('label.metric-type'),
        dataIndex: 'metricType',
        key: 'metricType',
        render: (metricType: KpiTargetType) => (
          <Typography className="tw:text-primary">{metricType}</Typography>
        ),
      },
      {
        title: t('label.action-plural'),
        dataIndex: 'actions',
        width: '80px',
        key: 'actions',
        render: (_, record) => {
          const flags = flagsByFqn[record.fullyQualifiedName ?? ''];
          const canEditAll = Boolean(flags?.canEditAll);
          const canDelete = Boolean(flags?.canDelete);

          return (
            <div className="d-flex items-center">
              <Tooltip
                arrow
                placement="left"
                title={
                  canEditAll
                    ? t('label.edit')
                    : t('message.no-permission-for-action')
                }>
                <ButtonUtility
                  data-testid={`edit-action-${getEntityName(record)}`}
                  icon={Edit01}
                  isDisabled={!canEditAll}
                  size="lg"
                  onClick={() => navigate(getKpiPath(record.name))}
                />
              </Tooltip>
              <Tooltip
                arrow
                placement="left"
                title={
                  canDelete
                    ? t('label.delete')
                    : t('message.no-permission-for-action')
                }>
                <ButtonUtility
                  data-testid={`delete-action-${getEntityName(record)}`}
                  icon={Trash01}
                  isDisabled={!canDelete}
                  size="lg"
                  onClick={() => setSelectedKpi(record)}
                />
              </Tooltip>
            </div>
          );
        },
      },
    ];

    return col;
  }, [kpiList, flagsByFqn]);

  const kpiPagingHandler = ({
    cursorType,
    currentPage,
  }: PagingHandlerParams) => {
    if (cursorType) {
      setKpiPage(currentPage);
      fetchKpiList({
        [cursorType]: kpiPaging[cursorType as keyof Paging] as string,
      });
    }
  };

  useEffect(() => {
    setKpiPage(INITIAL_PAGING_VALUE);
    fetchKpiList();
  }, [fetchKpiList]);

  const handleAfterDeleteAction = useCallback(() => {
    fetchKpiList();
  }, [fetchKpiList]);

  const handleKpiDelete = useCallback(async () => {
    setIsDeleting(true);
    const isSuccess = await hardDeleteEntity(
      getEntityName(selectedKpi),
      selectedKpi?.id ?? '',
      EntityType.KPI
    );
    if (isSuccess) {
      handleAfterDeleteAction();
    }
    setSelectedKpi(undefined);
    setIsDeleting(false);
  }, [selectedKpi, handleAfterDeleteAction]);

  const noDataPlaceHolder = useMemo(
    () =>
      viewKPIPermission ? (
        <EmptyGraphPlaceholder />
      ) : (
        <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
          <PermissionPlaceholder
            data-testid="permission-error-placeholder"
            permissionValue={t('label.view-entity', {
              entity: t('label.kpi-uppercase'),
            })}
          />
        </div>
      ),
    [viewKPIPermission]
  );

  return (
    <>
      <Table
        columns={columns}
        containerClassName="kpi-table"
        customPaginationProps={{
          currentPage: kpiPage,
          isLoading,
          showPagination: shouldShowPager(kpiList),
          pageSize: kpiPageSize,
          paging: kpiPaging,
          pagingHandler: kpiPagingHandler,
        }}
        data-testid="kpi-table"
        dataSource={kpiList}
        loading={isLoading}
        locale={{
          emptyText: noDataPlaceHolder,
        }}
        pagination={false}
        rowKey="name"
        size="small"
        tableLayout="auto"
      />

      {selectedKpi && (
        <DeleteModal
          entityTitle={getEntityName(selectedKpi)}
          isDeleting={isDeleting}
          message={t('message.permanently-delete-common-message', {
            entity: getEntityName(selectedKpi)?.toLowerCase?.() ?? '',
          })}
          open={!isUndefined(selectedKpi)}
          onCancel={() => setSelectedKpi(undefined)}
          onDelete={handleKpiDelete}
        />
      )}
    </>
  );
};

export default KPIList;
