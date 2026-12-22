/*
 *  Copyright 2023 Collate.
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
import { Assets, NoSearch } from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import { isEmpty } from 'lodash';
import QueryString from 'qs';
import { useCallback, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import {
  INITIAL_PAGING_VALUE,
  PAGE_SIZE_BASE,
  pagingObject,
} from '../../../../constants/constants';
import { TABLE_SCROLL_VALUE } from '../../../../constants/Table.constants';
import {
  COMMON_STATIC_TABLE_VISIBLE_COLUMNS,
  DEFAULT_DATA_MODEL_TYPE_VISIBLE_COLUMNS,
  TABLE_COLUMNS_KEYS,
} from '../../../../constants/TableKeys.constants';
import { EntityType } from '../../../../enums/entity.enum';
import { SearchIndex } from '../../../../enums/search.enum';
import { Include } from '../../../../generated/type/include';
import { Paging } from '../../../../generated/type/paging';
import { usePaging } from '../../../../hooks/paging/usePaging';
import useCustomLocation from '../../../../hooks/useCustomLocation/useCustomLocation';
import { useFqn } from '../../../../hooks/useFqn';
import { useNameSort } from '../../../../hooks/useNameSort';
import { useTableFilters } from '../../../../hooks/useTableFilters';
import { ServicePageData } from '../../../../interface/platform/service.interface';
import { getDataModels } from '../../../../rest/dashboardAPI';
import { searchQuery } from '../../../../rest/searchAPI';
import { buildSchemaQueryFilter } from '../../../../utils/DatabaseSchemaDetailsUtils';
import { commonTableFields } from '../../../../utils/DatasetDetailsUtils';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import {
  highlightSearchText,
  renderHighlightedText,
} from '../../../../utils/EntitySearchUtils';
import {
  DATA_MODEL_SORT_URL_KEY,
  DISPLAY_NAME_SORT_FIELD,
  getNameSortParams,
  toPageableTotal,
} from '../../../../utils/EntitySortUtils';
import { getEntityDetailsPath } from '../../../../utils/RouterUtils';
import {
  dataProductTableObject,
  descriptionTableObject,
  domainTableObject,
  ownerTableObject,
  tagTableObject,
} from '../../../../utils/TableColumn.util';
import { showErrorToast } from '../../../../utils/ToastUtils';
import NoDataPlaceholder from '../../../common/EmptyPlaceholder/NoDataPlaceholder';
import NoSearchResultsPlaceholder from '../../../common/EmptyPlaceholder/NoSearchResultsPlaceholder';
import { NextPreviousProps } from '../../../common/NextPrevious/NextPrevious.interface';
import { ColumnsType } from '../../../common/Table/Table.interface';
import Table from '../../../common/Table/TableV2';
import { DataModelTableProps } from './DataModelDetails.interface';

const DataModelTable = ({
  showDeleted,
  handleShowDeleted,
}: DataModelTableProps) => {
  const { t } = useTranslation();
  const location = useCustomLocation();
  const { fqn } = useFqn();
  const [dataModels, setDataModels] = useState<Array<ServicePageData>>();
  const {
    currentPage,
    pageSize,
    paging,
    pagingCursor,
    handlePageChange,
    handlePageSizeChange,
    handlePagingChange,
    showPagination,
  } = usePaging();
  const [isLoading, setIsLoading] = useState(true);
  const { setFilters } = useTableFilters({});

  const searchValue = useMemo(() => {
    const param = location.search;
    const searchData = QueryString.parse(
      param.startsWith('?') ? param.substring(1) : param
    );

    return searchData.dataModel as string | undefined;
  }, [location.search]);

  const resetToFirstPage = useCallback(
    () =>
      handlePageChange(INITIAL_PAGING_VALUE, {
        cursorType: null,
        cursorValue: undefined,
      }),
    [handlePageChange]
  );
  const { nameSort, nameColumnSortOrder, handleNameSortChange } = useNameSort(
    resetToFirstPage,
    DATA_MODEL_SORT_URL_KEY
  );

  const searchDataModels = useCallback(
    async (searchValue: string, pageNumber = INITIAL_PAGING_VALUE) => {
      setIsLoading(true);
      try {
        const response = await searchQuery({
          query: '',
          pageNumber,
          pageSize: pageSize,
          queryFilter: buildSchemaQueryFilter(
            'service.fullyQualifiedName.keyword',
            fqn,
            searchValue
          ),
          searchIndex: SearchIndex.DASHBOARD_DATA_MODEL,
          includeDeleted: showDeleted,
          trackTotalHits: true,
          sortField: nameSort ? DISPLAY_NAME_SORT_FIELD : undefined,
          sortOrder: nameSort,
        });
        const data = response.hits.hits.map((model) => model._source);
        const total = toPageableTotal(response.hits.total.value);
        setDataModels(data);
        handlePagingChange({ total });
      } catch (error) {
        showErrorToast(error as AxiosError);
      } finally {
        setIsLoading(false);
      }
    },
    [fqn, showDeleted, handlePagingChange, nameSort]
  );

  const tableColumn: ColumnsType<ServicePageData> = useMemo(
    () => [
      {
        title: t('label.name'),
        dataIndex: TABLE_COLUMNS_KEYS.NAME,
        key: TABLE_COLUMNS_KEYS.NAME,
        width: 300,
        sorter: true,
        sortOrder: nameColumnSortOrder,
        render: (_, record: ServicePageData) => {
          const dataModelDisplayName = getEntityName(record);

          return (
            <div className="d-inline-flex w-max-90">
              <Link
                className="break-word"
                data-testid={`data-model-${dataModelDisplayName}`}
                to={getEntityDetailsPath(
                  EntityType.DASHBOARD_DATA_MODEL,
                  record.fullyQualifiedName || ''
                )}>
                {renderHighlightedText(
                  highlightSearchText(dataModelDisplayName, searchValue)
                )}
              </Link>
            </div>
          );
        },
      },
      ...descriptionTableObject<ServicePageData>({ width: 400 }),
      {
        title: t('label.data-model-type'),
        dataIndex: TABLE_COLUMNS_KEYS.DATA_MODEL_TYPE,
        key: TABLE_COLUMNS_KEYS.DATA_MODEL_TYPE,
        width: 200,
      },
      ...ownerTableObject<ServicePageData>(),
      ...domainTableObject<ServicePageData>(),
      ...dataProductTableObject<ServicePageData>(),
      ...tagTableObject<ServicePageData>(),
    ],
    [searchValue, t, nameColumnSortOrder]
  );

  const fetchDashboardsDataModel = useCallback(
    async (pagingData?: Partial<Paging>) => {
      try {
        setIsLoading(true);
        const { data, paging: resPaging } = await getDataModels({
          service: fqn,
          limit: pageSize,
          include: showDeleted ? Include.Deleted : Include.NonDeleted,
          fields: commonTableFields,
          ...pagingData,
          ...getNameSortParams(nameSort),
        });
        setDataModels(data);
        handlePagingChange(resPaging);
      } catch (error) {
        showErrorToast(error as AxiosError);
        setDataModels([]);
        handlePagingChange(pagingObject);
      } finally {
        setIsLoading(false);
      }
    },
    [fqn, pageSize, showDeleted, nameSort]
  );

  const handleDataModelPageChange = useCallback<
    NextPreviousProps['pagingHandler']
  >(
    ({ cursorType, currentPage }) => {
      if (searchValue) {
        handlePageChange(currentPage);
      } else if (cursorType) {
        handlePageChange(
          currentPage,
          { cursorType, cursorValue: paging[cursorType] },
          pageSize
        );
      }
    },
    [searchValue, handlePageChange, paging, pageSize]
  );

  const onDataModelSearch = useCallback(
    (value: string) => {
      setFilters({ dataModel: isEmpty(value) ? undefined : value });
      handlePageChange(INITIAL_PAGING_VALUE, {
        cursorType: null,
        cursorValue: undefined,
      });
    },
    [setFilters, handlePageChange]
  );

  const handleShowDeletedChange = (checked: boolean) => {
    handleShowDeleted(checked);
    handlePageChange(
      INITIAL_PAGING_VALUE,
      { cursorType: null, cursorValue: undefined },
      PAGE_SIZE_BASE
    );
  };

  useEffect(() => {
    if (searchValue) {
      searchDataModels(searchValue, currentPage);
    }
  }, [searchValue, nameSort, currentPage, showDeleted]);

  useEffect(() => {
    if (searchValue) {
      return;
    }
    const { cursorType, cursorValue } = pagingCursor ?? {};

    if (cursorType && cursorValue) {
      fetchDashboardsDataModel({ [cursorType]: cursorValue });
    } else {
      fetchDashboardsDataModel();
    }
  }, [pageSize, showDeleted, pagingCursor, searchValue, nameSort]);

  const searchProps = useMemo(
    () => ({
      placeholder: t('label.search-for-type', {
        type: t('label.data-model'),
      }),
      typingInterval: 500,
      searchValue: searchValue,
      onSearch: onDataModelSearch,
    }),
    [onDataModelSearch, searchValue, t]
  );

  return (
    <Table
      columns={tableColumn}
      customPaginationProps={{
        currentPage,
        isLoading,
        isNumberBased: Boolean(searchValue),
        pageSize,
        paging,
        pagingHandler: handleDataModelPageChange,
        onShowSizeChange: handlePageSizeChange,
        showPagination,
      }}
      data-testid="data-models-table"
      dataSource={dataModels}
      defaultVisibleColumns={DEFAULT_DATA_MODEL_TYPE_VISIBLE_COLUMNS}
      entityType="dashboardDataModelTable"
      extraTableFilters={
        <span className="tw:inline-flex tw:items-center">
          <Toggle
            data-testid="show-deleted"
            isSelected={showDeleted}
            size="sm"
            onChange={handleShowDeletedChange}
          />
          <Typography className="m-l-xs">{t('label.deleted')}</Typography>
        </span>
      }
      loading={isLoading}
      locale={{
        emptyText: (
          <div className="tw:relative tw:min-h-70">
            {searchValue ? (
              <NoSearchResultsPlaceholder
                description={t('message.check-spelling-or-try-shorter-term')}
                icon={<NoSearch />}
                title={t('label.no-matching-result-plural')}
              />
            ) : (
              <NoDataPlaceholder
                icon={<Assets />}
                title={t('message.no-entity-data-available', {
                  entity: t('label.data-model-plural'),
                })}
              />
            )}
          </div>
        ),
      }}
      pagination={false}
      rowKey="id"
      scroll={TABLE_SCROLL_VALUE}
      searchProps={searchProps}
      size="small"
      staticVisibleColumns={COMMON_STATIC_TABLE_VISIBLE_COLUMNS}
      onChange={handleNameSortChange}
    />
  );
};

export default DataModelTable;
