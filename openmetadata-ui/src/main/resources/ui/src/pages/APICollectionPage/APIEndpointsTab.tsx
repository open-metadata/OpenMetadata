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
import NoDataPlaceholder from '../../components/common/EmptyPlaceholder/NoDataPlaceholder';
import NoSearchResultsPlaceholder from '../../components/common/EmptyPlaceholder/NoSearchResultsPlaceholder';
import { PagingHandlerParams } from '../../components/common/NextPrevious/NextPrevious.interface';
import { ColumnsType } from '../../components/common/Table/Table.interface';
import TableV2 from '../../components/common/Table/TableV2';
import { useGenericContext } from '../../components/Customization/GenericProvider/GenericContext';
import { API_COLLECTION_API_ENDPOINTS } from '../../constants/APICollection.constants';
import { INITIAL_PAGING_VALUE, NO_DATA } from '../../constants/constants';
import {
  COMMON_STATIC_TABLE_VISIBLE_COLUMNS,
  DEFAULT_API_ENDPOINT_TAB_VISIBLE_COLUMNS,
  TABLE_COLUMNS_KEYS,
} from '../../constants/TableKeys.constants';
import { EntityType, TabSpecificField } from '../../enums/entity.enum';
import { SearchIndex } from '../../enums/search.enum';
import { APICollection } from '../../generated/entity/data/apiCollection';
import { APIEndpoint } from '../../generated/entity/data/apiEndpoint';
import { Include } from '../../generated/type/include';
import { usePaging } from '../../hooks/paging/usePaging';
import useCustomLocation from '../../hooks/useCustomLocation/useCustomLocation';
import { useFqn } from '../../hooks/useFqn';
import { useNameSort } from '../../hooks/useNameSort';
import { useTableFilters } from '../../hooks/useTableFilters';
import {
  getApiEndPoints,
  GetApiEndPointsType,
} from '../../rest/apiEndpointsAPI';
import { searchQuery } from '../../rest/searchAPI';
import { buildSchemaQueryFilter } from '../../utils/DatabaseSchemaDetailsUtils';
import { getEntityName } from '../../utils/EntityNameUtils';
import {
  highlightSearchText,
  renderHighlightedText,
} from '../../utils/EntitySearchUtils';
import {
  DISPLAY_NAME_SORT_FIELD,
  getNameSortParams,
  toPageableTotal,
} from '../../utils/EntitySortUtils';
import entityUtilClassBase from '../../utils/EntityUtilClassBase';
import { descriptionTableObject } from '../../utils/TableColumn.util';
import { showErrorToast } from '../../utils/ToastUtils';

interface APIEndpointsTabProps {
  isVersionView?: boolean;
  isCustomizationPage?: boolean;
}

function APIEndpointsTab({
  isVersionView = false,
  isCustomizationPage = false,
}: Readonly<APIEndpointsTabProps>) {
  const { t } = useTranslation();
  const location = useCustomLocation();
  const { fqn: decodedAPICollectionFQN } = useFqn();
  const { data: apiCollection } = useGenericContext<APICollection>();
  const [apiEndpoints, setAPIEndpoints] = useState<APIEndpoint[]>([]);
  const [apiEndpointsLoading, setAPIEndpointsLoading] =
    useState<boolean>(false);
  const {
    paging,
    handlePageChange,
    currentPage,
    showPagination,
    pageSize,
    handlePagingChange,
    handlePageSizeChange,
    pagingCursor,
  } = usePaging();
  const { filters, setFilters } = useTableFilters({
    showDeletedEndpoints: false,
  });

  const searchValue = useMemo(() => {
    const param = location.search;
    const searchData = QueryString.parse(
      param.startsWith('?') ? param.substring(1) : param
    );

    return searchData.endpoint as string | undefined;
  }, [location.search]);

  const resetToFirstPage = useCallback(
    () =>
      handlePageChange(INITIAL_PAGING_VALUE, {
        cursorType: null,
        cursorValue: undefined,
      }),
    [handlePageChange]
  );
  const { nameSort, nameColumnSortOrder, handleNameSortChange } =
    useNameSort(resetToFirstPage);

  const searchAPIEndpoints = useCallback(
    async (searchValue: string, pageNumber = INITIAL_PAGING_VALUE) => {
      setAPIEndpointsLoading(true);
      try {
        const response = await searchQuery({
          query: '',
          pageNumber,
          pageSize: pageSize,
          queryFilter: buildSchemaQueryFilter(
            'apiCollection.fullyQualifiedName',
            decodedAPICollectionFQN,
            searchValue
          ),
          searchIndex: SearchIndex.API_ENDPOINT,
          includeDeleted: filters.showDeletedEndpoints,
          trackTotalHits: true,
          sortField: nameSort ? DISPLAY_NAME_SORT_FIELD : undefined,
          sortOrder: nameSort,
        });
        const data = response.hits.hits.map((endpoint) => endpoint._source);
        const total = toPageableTotal(response.hits.total.value);
        setAPIEndpoints(data);
        handlePagingChange({ total });
      } catch (error) {
        showErrorToast(error as AxiosError);
      } finally {
        setAPIEndpointsLoading(false);
      }
    },
    [
      decodedAPICollectionFQN,
      filters.showDeletedEndpoints,
      handlePagingChange,
      nameSort,
    ]
  );

  const getAPICollectionEndpoints = useCallback(
    async (params?: Pick<GetApiEndPointsType, 'paging'>) => {
      if (!apiCollection) {
        return;
      } else if (isCustomizationPage) {
        setAPIEndpoints(API_COLLECTION_API_ENDPOINTS);

        return;
      }

      setAPIEndpointsLoading(true);
      try {
        const res = await getApiEndPoints({
          ...params,
          paging: { ...params?.paging, ...getNameSortParams(nameSort) },
          fields: TabSpecificField.OWNERS,
          apiCollection: decodedAPICollectionFQN,
          service: apiCollection?.service?.fullyQualifiedName ?? '',
          include: filters.showDeletedEndpoints
            ? Include.Deleted
            : Include.NonDeleted,
        });
        setAPIEndpoints(res.data);
        handlePagingChange(res.paging);
      } catch (err) {
        showErrorToast(err as AxiosError);
      } finally {
        setAPIEndpointsLoading(false);
      }
    },
    [
      decodedAPICollectionFQN,
      filters.showDeletedEndpoints,
      apiCollection,
      nameSort,
    ]
  );

  const tableColumn: ColumnsType<APIEndpoint> = useMemo(
    () => [
      {
        title: t('label.name'),
        dataIndex: TABLE_COLUMNS_KEYS.NAME,
        key: TABLE_COLUMNS_KEYS.NAME,
        width: 400,
        sorter: true,
        sortOrder: nameColumnSortOrder,
        render: (_, record: APIEndpoint) => {
          return (
            <div className="d-inline-flex w-max-90">
              <Link
                className="break-word"
                data-testid={record.name}
                to={entityUtilClassBase.getEntityLink(
                  EntityType.API_ENDPOINT,
                  record.fullyQualifiedName as string
                )}>
                {renderHighlightedText(
                  highlightSearchText(getEntityName(record), searchValue)
                )}
              </Link>
            </div>
          );
        },
      },
      {
        title: t('label.request-method'),
        dataIndex: TABLE_COLUMNS_KEYS.REQUEST_METHOD,
        key: TABLE_COLUMNS_KEYS.REQUEST_METHOD,

        render: (requestMethod: APIEndpoint['requestMethod']) => {
          return (
            <Typography className="tw:text-primary">
              {requestMethod ?? NO_DATA}
            </Typography>
          );
        },
      },
      ...descriptionTableObject<APIEndpoint>(),
    ],
    [searchValue, t, nameColumnSortOrder]
  );

  const handleEndpointsPagination = useCallback(
    ({ cursorType, currentPage }: PagingHandlerParams) => {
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
    [paging, handlePageChange, searchValue, pageSize]
  );

  const onEndpointSearch = useCallback(
    (value: string) => {
      setFilters({ endpoint: isEmpty(value) ? undefined : value });
      handlePageChange(INITIAL_PAGING_VALUE, {
        cursorType: null,
        cursorValue: undefined,
      });
    },
    [setFilters, handlePageChange]
  );

  const handleDeleteAction = () => {
    setFilters({
      ...filters,
      showDeletedEndpoints: !filters.showDeletedEndpoints,
    });
    handlePageChange(INITIAL_PAGING_VALUE, {
      cursorType: null,
      cursorValue: undefined,
    });
  };

  useEffect(() => {
    if (searchValue) {
      searchAPIEndpoints(searchValue, currentPage);
    }
  }, [searchValue, nameSort, currentPage, filters.showDeletedEndpoints]);

  useEffect(() => {
    if (searchValue) {
      return;
    }
    const { cursorType, cursorValue } = pagingCursor ?? {};

    if (cursorType && cursorValue) {
      getAPICollectionEndpoints({
        paging: { [cursorType]: cursorValue, limit: pageSize },
      });
    } else {
      getAPICollectionEndpoints({ paging: { limit: pageSize } });
    }
  }, [
    apiCollection,
    pageSize,
    pagingCursor,
    searchValue,
    nameSort,
    filters.showDeletedEndpoints,
  ]);

  const searchProps = useMemo(
    () => ({
      placeholder: t('label.search-for-type', {
        type: t('label.api-endpoint'),
      }),
      typingInterval: 500,
      searchValue: searchValue,
      onSearch: onEndpointSearch,
    }),
    [onEndpointSearch, searchValue, t]
  );

  return (
    <TableV2
      columns={tableColumn}
      customPaginationProps={{
        currentPage,
        isLoading: apiEndpointsLoading,
        showPagination,
        isNumberBased: Boolean(searchValue),
        pageSize,
        paging,
        pagingHandler: handleEndpointsPagination,
        onShowSizeChange: handlePageSizeChange,
      }}
      data-testid="databaseSchema-tables"
      dataSource={apiEndpoints}
      defaultVisibleColumns={DEFAULT_API_ENDPOINT_TAB_VISIBLE_COLUMNS}
      extraTableFilters={
        !isVersionView && (
          <span className="tw:inline-flex tw:items-center">
            <Toggle
              data-testid="show-deleted"
              isSelected={filters.showDeletedEndpoints}
              onChange={handleDeleteAction}
            />
            <Typography className="m-l-xs">{t('label.deleted')}</Typography>{' '}
          </span>
        )
      }
      loading={apiEndpointsLoading}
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
                  entity: t('label.api-endpoint-plural'),
                })}
              />
            )}
          </div>
        ),
      }}
      pagination={false}
      rowKey="id"
      searchProps={searchProps}
      size="small"
      staticVisibleColumns={COMMON_STATIC_TABLE_VISIBLE_COLUMNS}
      onChange={handleNameSortChange}
    />
  );
}

export default APIEndpointsTab;
