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

import { Toggle, Typography } from '@openmetadata/ui-core-components';
import { Assets } from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import { compare, Operation } from 'fast-json-patch';
import { groupBy, uniqBy } from 'lodash';
import { EntityTags, TagFilterOptions } from 'Models';
import { lazy, useCallback, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { INITIAL_CHART_FILTERS } from '../../../constants/constants';
import {
  DEFAULT_DASHBOARD_CHART_VISIBLE_COLUMNS,
  TABLE_COLUMNS_KEYS,
} from '../../../constants/TableKeys.constants';
import { usePermissionProvider } from '../../../context/PermissionProvider/PermissionProvider';
import { EntityType } from '../../../enums/entity.enum';
import { ResourceEntity } from '../../../enums/permissions.enum';
import type { TagLabel } from '../../../generated/entity/data/chart';
import { TagSource } from '../../../generated/entity/data/chart';
import { Dashboard } from '../../../generated/entity/data/dashboard';
import { useColumnSearch } from '../../../hooks/useColumnSearch';
import { useTableFilters } from '../../../hooks/useTableFilters';
import { useTreeTagFilter } from '../../../hooks/useTreeTagFilter';
import { updateChart } from '../../../rest/chartAPI';
import { fetchCharts } from '../../../utils/DashboardDetailsUtils';
import { getEntityName } from '../../../utils/EntityNameUtils';
import {
  highlightSearchText,
  renderHighlightedText,
} from '../../../utils/EntitySearchUtils';
import { columnSorter } from '../../../utils/EntitySortUtils';
import { getDerivedPermissionFlags } from '../../../utils/PermissionDerivation';
import { DEFAULT_ENTITY_PERMISSION } from '../../../utils/PermissionsUtils';
import { getChartDetailsPath } from '../../../utils/RouterUtils';
import { columnFilterIcon } from '../../../utils/TableColumn.util';
import { getAllTags } from '../../../utils/TableTags/TableTags.utils';
import { createTagObject } from '../../../utils/TagsPureUtils';
import { showErrorToast } from '../../../utils/ToastUtils';
import withSuspenseFallback from '../../AppRouter/withSuspenseFallback';
import NoDataPlaceholder from '../../common/EmptyPlaceholder/NoDataPlaceholder';
import NoSearchResultsPlaceholder from '../../common/EmptyPlaceholder/NoSearchResultsPlaceholder';
import { EntityAttachmentProvider } from '../../common/EntityDescription/EntityAttachmentProvider/EntityAttachmentProvider';
import { ColumnsType } from '../../common/Table/Table.interface';
import Table from '../../common/Table/TableV2';
import { useGenericContext } from '../../Customization/GenericProvider/GenericContext';
import { ColumnFilter } from '../../Database/ColumnFilter/ColumnFilter.component';
import TableDescription from '../../Database/TableDescription/TableDescription.component';
import TableTags from '../../Database/TableTags/TableTags.component';
import {
  ChartsPermissions,
  ChartType,
} from '../DashboardDetails/DashboardDetails.interface';
const ModalWithMarkdownEditor = withSuspenseFallback(
  lazy(() =>
    import('../../Modals/ModalWithMarkdownEditor/ModalWithMarkdownEditor').then(
      (m) => ({ default: m.ModalWithMarkdownEditor })
    )
  )
);

export const DashboardChartTable = ({
  isCustomizationPage = false,
}: {
  isCustomizationPage?: boolean;
}) => {
  const { t } = useTranslation();
  const { getEntityPermission } = usePermissionProvider();
  const { onThreadLinkSelect } = useGenericContext<Dashboard>();

  const { data: dashboardDetails } = useGenericContext<Dashboard>();
  const { charts: listChartIds } = dashboardDetails ?? {};

  const [chartsPermissionsArray, setChartsPermissionsArray] = useState<
    Array<ChartsPermissions>
  >([]);

  const [charts, setCharts] = useState<ChartType[]>([]);
  const [isChartsLoading, setIsChartsLoading] = useState<boolean>(true);
  const [editChart, setEditChart] = useState<ChartType>();
  const { filters: chartFilters, setFilters } = useTableFilters(
    INITIAL_CHART_FILTERS
  );

  const fetchChartPermissions = useCallback(async (id: string) => {
    try {
      const chartPermission = await getEntityPermission(
        ResourceEntity.CHART,
        id
      );

      return chartPermission;
    } catch {
      return DEFAULT_ENTITY_PERMISSION;
    }
  }, []);

  const getAllChartsPermissions = useCallback(
    async (charts: ChartType[]) => {
      const permissionsArray: Array<ChartsPermissions> = [];
      try {
        await Promise.all(
          charts.map(async (chart) => {
            const chartPermissions = await fetchChartPermissions(chart.id);
            permissionsArray.push({
              id: chart.id,
              permissions: chartPermissions,
            });
          })
        );

        setChartsPermissionsArray(permissionsArray);
      } catch {
        showErrorToast(
          t('server.fetch-entity-permissions-error', {
            entity: t('label.chart'),
          })
        );
      }
    },
    [dashboardDetails]
  );

  useEffect(() => {
    if (charts) {
      getAllChartsPermissions(charts);
    }
  }, [charts]);

  const initializeCharts = useCallback(async () => {
    try {
      setIsChartsLoading(true);
      const res = await fetchCharts(
        listChartIds,
        chartFilters.showDeletedCharts
      );
      setCharts(res);
    } catch (error) {
      showErrorToast(
        error as AxiosError,
        t('server.entity-fetch-error', {
          entity: t('label.chart-plural'),
        })
      );
    } finally {
      setIsChartsLoading(false);
    }
  }, [listChartIds, chartFilters.showDeletedCharts]);

  const handleUpdateChart = (chart: ChartType) => {
    setEditChart(chart);
  };

  const closeEditChartModal = (): void => {
    setEditChart(undefined);
  };

  // Match by id, not row position: the table's sort and tag filter reorder
  // rows, so a row index does not point into `charts`.
  const chartDescriptionUpdateHandler = async (
    chartId: string,
    patch: Array<Operation>
  ) => {
    try {
      const response = await updateChart(chartId, patch);
      setCharts((prevCharts) =>
        prevCharts.map((chart) => (chart.id === chartId ? response : chart))
      );
    } catch (error) {
      showErrorToast(error as AxiosError);
    }
  };

  const onChartUpdate = async (chartDescription: string) => {
    if (editChart) {
      const updatedChart = {
        ...editChart,
        description: chartDescription,
      };
      const jsonPatch = compare(editChart, updatedChart);

      try {
        await chartDescriptionUpdateHandler(editChart.id, jsonPatch);
      } catch (error) {
        showErrorToast(error as AxiosError);
      } finally {
        setEditChart(undefined);
      }
    } else {
      setEditChart(undefined);
    }
  };

  const tagFilter = useMemo(() => {
    const tags = getAllTags(charts);

    return groupBy(uniqBy(tags, 'value'), (tag) => tag.source) as Record<
      TagSource,
      TagFilterOptions[]
    >;
  }, [charts]);

  // Per-row bulk permission fetch (getAllChartsPermissions, above) intentionally left
  // untouched — Task 8 documented-deferral precedent (DataQualityTab.tsx, Batch 3): out of
  // scope for this batch. Only the three flagged raw reads convert, via one shared lookup +
  // derivation. No `deleted` argument: the old expressions never gated on
  // dashboardDetails?.deleted — that's passed to the consuming TableDescription/TableTags as
  // a separate `isReadOnly` prop instead. A chart not yet present in chartsPermissionsArray
  // falls back to DEFAULT_ENTITY_PERMISSION (all-false), reproducing the old
  // `!isUndefined(permissionsObject) && ...` guard exactly.
  const getChartPermissionFlags = useCallback(
    (record: ChartType) => {
      const permissionsObject = chartsPermissionsArray?.find(
        (chart) => chart.id === record.id
      )?.permissions;

      return getDerivedPermissionFlags(
        permissionsObject ?? DEFAULT_ENTITY_PERMISSION
      );
    },
    [chartsPermissionsArray]
  );

  const hasEditTagAccess = (record: ChartType) =>
    getChartPermissionFlags(record).canEditTags;

  const hasEditGlossaryTermAccess = (record: ChartType) =>
    getChartPermissionFlags(record).canEditGlossaryTerms;

  const chartTagUpdateHandler = async (
    chartId: string,
    patch: Array<Operation>
  ) => {
    try {
      const res = await updateChart(chartId, patch);

      setCharts((prevCharts) => {
        return [...prevCharts].map((chart) =>
          chart.id === chartId ? res : chart
        );
      });
    } catch (error) {
      showErrorToast(
        error as AxiosError,
        t('server.entity-updating-error', {
          entity: t('label.chart-plural'),
        })
      );
    }
  };

  const handleChartTagSelection = async (
    selectedTags: Array<EntityTags>,
    editColumnTag: ChartType
  ) => {
    if (selectedTags && editColumnTag) {
      const prevTags = editColumnTag.tags?.filter((tag) =>
        selectedTags.some((selectedTag) => selectedTag.tagFQN === tag.tagFQN)
      );
      const newTags = createTagObject(
        selectedTags.filter(
          (selectedTag) =>
            !editColumnTag.tags?.some(
              (tag) => tag.tagFQN === selectedTag.tagFQN
            )
        )
      );

      const updatedChart = {
        ...editColumnTag,
        tags: [...(prevTags as TagLabel[]), ...newTags],
      };
      const jsonPatch = compare(editColumnTag, updatedChart);
      await chartTagUpdateHandler(editColumnTag.id, jsonPatch);
    }
  };

  const handleShowDeletedCharts = useCallback(
    (value: boolean) => {
      setFilters({ showDeletedCharts: value });
    },
    [setFilters, chartFilters]
  );

  const { tagFilterState, filteredData, handleTableChange } =
    useTreeTagFilter(charts);
  const { searchText, searchedData, searchProps } =
    useColumnSearch(filteredData);

  const tableColumn: ColumnsType<ChartType> = useMemo(
    () => [
      {
        title: t('label.chart-entity', {
          entity: t('label.name'),
        }),
        dataIndex: TABLE_COLUMNS_KEYS.CHART_NAME,
        key: TABLE_COLUMNS_KEYS.CHART_NAME,
        width: 220,
        fixed: 'left',
        sorter: columnSorter,
        render: (_, record) => {
          const chartName = getEntityName(record);

          return (
            <div className="d-flex items-center">
              <Link to={getChartDetailsPath(record?.fullyQualifiedName ?? '')}>
                <span className="break-all">
                  {renderHighlightedText(
                    highlightSearchText(chartName, searchText)
                  )}
                </span>
              </Link>
            </div>
          );
        },
      },
      {
        title: t('label.chart-entity', {
          entity: t('label.type'),
        }),
        dataIndex: TABLE_COLUMNS_KEYS.CHART_TYPE,
        key: TABLE_COLUMNS_KEYS.CHART_TYPE,
        width: 120,
      },
      {
        title: t('label.description'),
        dataIndex: TABLE_COLUMNS_KEYS.DESCRIPTION,
        key: TABLE_COLUMNS_KEYS.DESCRIPTION,
        width: 350,
        render: (_, record, index) => {
          const editDescriptionPermissions =
            getChartPermissionFlags(record).canEditDescription;

          return (
            <TableDescription
              columnData={{
                fqn: record.fullyQualifiedName ?? '',
                field: highlightSearchText(record.description, searchText),
              }}
              entityFqn={dashboardDetails?.fullyQualifiedName ?? ''}
              entityType={EntityType.DASHBOARD}
              hasEditPermission={editDescriptionPermissions}
              index={index}
              isReadOnly={dashboardDetails?.deleted}
              onClick={() => handleUpdateChart(record)}
            />
          );
        },
      },
      {
        title: t('label.tag-plural'),
        dataIndex: TABLE_COLUMNS_KEYS.TAGS,
        key: TABLE_COLUMNS_KEYS.TAGS,
        width: 300,
        filterIcon: columnFilterIcon,
        render: (tags: TagLabel[], record: ChartType, index: number) => {
          return (
            <TableTags<ChartType>
              entityFqn={dashboardDetails?.fullyQualifiedName ?? ''}
              entityType={EntityType.DASHBOARD}
              handleTagSelection={handleChartTagSelection}
              hasTagEditAccess={hasEditTagAccess(record)}
              index={index}
              isReadOnly={dashboardDetails?.deleted}
              record={record}
              tags={tags}
              type={TagSource.Classification}
            />
          );
        },
        filters: tagFilter.Classification,
        filterDropdown: ColumnFilter,
        filteredValue: tagFilterState[TABLE_COLUMNS_KEYS.TAGS] ?? null,
      },
      {
        title: t('label.glossary-term-plural'),
        dataIndex: TABLE_COLUMNS_KEYS.TAGS,
        key: TABLE_COLUMNS_KEYS.GLOSSARY,
        width: 300,
        filterIcon: columnFilterIcon,
        render: (tags: TagLabel[], record: ChartType, index: number) => (
          <TableTags<ChartType>
            entityFqn={dashboardDetails?.fullyQualifiedName ?? ''}
            entityType={EntityType.DASHBOARD}
            handleTagSelection={handleChartTagSelection}
            hasTagEditAccess={hasEditGlossaryTermAccess(record)}
            index={index}
            isReadOnly={dashboardDetails?.deleted}
            record={record}
            tags={tags}
            type={TagSource.Glossary}
          />
        ),
        filters: tagFilter.Glossary,
        filterDropdown: ColumnFilter,
        filteredValue: tagFilterState[TABLE_COLUMNS_KEYS.GLOSSARY] ?? null,
      },
    ],
    [
      dashboardDetails?.deleted,
      chartsPermissionsArray,
      onThreadLinkSelect,
      hasEditTagAccess,
      handleUpdateChart,
      handleChartTagSelection,
      charts,
      searchText,
      tagFilterState,
    ]
  );

  useEffect(() => {
    if (isCustomizationPage) {
      setCharts(listChartIds as unknown as ChartType[]);
      setIsChartsLoading(false);

      return;
    }

    initializeCharts();
  }, [listChartIds, isCustomizationPage, initializeCharts]);

  useEffect(() => {
    const newShowDeletedValue =
      chartFilters.showDeletedCharts ?? dashboardDetails?.deleted;
    // Only update if the value actually changed to prevent unnecessary navigation
    if (chartFilters.showDeletedCharts !== newShowDeletedValue) {
      setFilters({
        showDeletedCharts: newShowDeletedValue,
      });
    }
  }, [dashboardDetails?.deleted, chartFilters.showDeletedCharts, setFilters]);

  return (
    <>
      <Table
        className="align-table-filter-left"
        columns={tableColumn}
        data-testid="charts-table"
        dataSource={searchedData}
        defaultVisibleColumns={DEFAULT_DASHBOARD_CHART_VISIBLE_COLUMNS}
        extraTableFilters={
          <span className="tw:inline-flex tw:items-center">
            <Toggle
              data-testid="show-deleted"
              isSelected={chartFilters.showDeletedCharts}
              size="sm"
              onChange={handleShowDeletedCharts}
            />
            <Typography className="m-l-xs">{t('label.deleted')}</Typography>
          </span>
        }
        loading={isChartsLoading}
        locale={{
          emptyText: searchText ? (
            <div className="tw:relative tw:min-h-70">
              <NoSearchResultsPlaceholder data-testid="search-error-placeholder" />
            </div>
          ) : (
            <div
              className="tw:relative tw:min-h-70"
              data-testid="no-data-placeholder">
              <NoDataPlaceholder
                icon={<Assets />}
                title={t('message.no-entity-data-available', {
                  entity: t('label.chart-plural'),
                })}
              />
            </div>
          ),
        }}
        pagination={false}
        rowKey="fullyQualifiedName"
        scroll={{ x: 1200 }}
        searchProps={searchProps}
        size="small"
        staticVisibleColumns={[TABLE_COLUMNS_KEYS.CHART_NAME]}
        onChange={handleTableChange}
      />
      {editChart && (
        <EntityAttachmentProvider
          entityFqn={editChart.fullyQualifiedName}
          entityType={EntityType.CHART}>
          <ModalWithMarkdownEditor
            draftTarget={{
              entityType: EntityType.CHART,
              entityFqn: editChart.fullyQualifiedName ?? '',
            }}
            header={t('label.edit-chart-name', {
              name: getEntityName(editChart),
            })}
            placeholder={t('label.enter-field-description', {
              field: t('label.chart'),
            })}
            value={editChart.description ?? ''}
            visible={Boolean(editChart)}
            onCancel={closeEditChartModal}
            onSave={onChartUpdate}
          />
        </EntityAttachmentProvider>
      )}
    </>
  );
};
