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
import DisplayName from '../../components/common/DisplayName/DisplayName';
import NoDataPlaceholder from '../../components/common/EmptyPlaceholder/NoDataPlaceholder';
import NoSearchResultsPlaceholder from '../../components/common/EmptyPlaceholder/NoSearchResultsPlaceholder';
import { PagingHandlerParams } from '../../components/common/NextPrevious/NextPrevious.interface';
import { ColumnsType } from '../../components/common/Table/Table.interface';
import Table from '../../components/common/Table/TableV2';
import {
  INITIAL_PAGING_VALUE,
  INITIAL_TABLE_FILTERS,
} from '../../constants/constants';
import { EntityType } from '../../enums/entity.enum';
import { SearchIndex } from '../../enums/search.enum';
import { Include } from '../../generated/type/include';
import { Paging } from '../../generated/type/paging';
import { usePaging } from '../../hooks/paging/usePaging';
import { useFqn } from '../../hooks/useFqn';
import { useNameSort } from '../../hooks/useNameSort';
import { useTableFilters } from '../../hooks/useTableFilters';
import { ServicePageData } from '../../interface/platform/service.interface';
import { searchQuery } from '../../rest/searchAPI';
import { getStoredProceduresList } from '../../rest/storedProceduresAPI';
import { buildSchemaQueryFilter } from '../../utils/DatabaseSchemaDetailsUtils';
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

const StoredProcedureTab = () => {
  const { t } = useTranslation();
  const {
    currentPage,
    handlePageChange,
    pageSize,
    handlePageSizeChange,
    paging,
    handlePagingChange,
    showPagination,
    pagingCursor,
  } = usePaging();

  const [storedProcedure, setStoredProcedure] = useState<ServicePageData[]>([]);
  const [isLoading, setIsLoading] = useState(true);
  const { fqn: decodedDatabaseSchemaFQN } = useFqn();

  const { filters: tableFilters, setFilters } = useTableFilters(
    INITIAL_TABLE_FILTERS
  );
  const { showDeletedTables: showDeletedStoredProcedures } = tableFilters;

  const searchValue = useMemo(() => {
    const param = location.search;
    const searchData = QueryString.parse(
      param.startsWith('?') ? param.substring(1) : param
    );

    return searchData.schema as string | undefined;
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

  const searchStoredProcedure = useCallback(
    async (searchValue: string, pageNumber = INITIAL_PAGING_VALUE) => {
      setIsLoading(true);
      try {
        const response = await searchQuery({
          query: '',
          pageNumber,
          pageSize: pageSize,
          queryFilter: buildSchemaQueryFilter(
            'databaseSchema.fullyQualifiedName.keyword',
            decodedDatabaseSchemaFQN,
            searchValue
          ),
          searchIndex: SearchIndex.STORED_PROCEDURE,
          includeDeleted: showDeletedStoredProcedures,
          trackTotalHits: true,
          sortField: nameSort ? DISPLAY_NAME_SORT_FIELD : undefined,
          sortOrder: nameSort,
        });
        const data = response.hits.hits.map((schema) => schema._source);
        const total = toPageableTotal(response.hits.total.value);
        setStoredProcedure(data);
        handlePagingChange({ total });
      } catch (error) {
        showErrorToast(error as AxiosError);
      } finally {
        setIsLoading(false);
      }
    },
    [
      decodedDatabaseSchemaFQN,
      showDeletedStoredProcedures,
      handlePagingChange,
      nameSort,
    ]
  );

  const fetchStoreProcedureDetails = useCallback(
    async (params?: Partial<Paging>) => {
      try {
        setIsLoading(true);
        const { data, paging } = await getStoredProceduresList({
          databaseSchema: decodedDatabaseSchemaFQN,
          include: showDeletedStoredProcedures
            ? Include.Deleted
            : Include.NonDeleted,
          ...params,
          limit: pageSize,
          ...getNameSortParams(nameSort),
        });
        setStoredProcedure(data);
        handlePagingChange(paging);
      } catch (error) {
        showErrorToast(error as AxiosError);
      } finally {
        setIsLoading(false);
      }
    },
    [
      decodedDatabaseSchemaFQN,
      pageSize,
      showDeletedStoredProcedures,
      handlePagingChange,
      nameSort,
    ]
  );

  const storedProcedurePagingHandler = useCallback(
    async ({ cursorType, currentPage }: PagingHandlerParams) => {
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
    [paging, handlePageChange, searchValue]
  );

  const handleShowDeletedStoredProcedures = (value: boolean) => {
    setFilters({ showDeletedTables: value });
    handlePageChange(INITIAL_PAGING_VALUE, {
      cursorType: null,
      cursorValue: undefined,
    });
  };

  const tableColumn: ColumnsType<ServicePageData> = useMemo(
    () => [
      {
        title: t('label.name'),
        dataIndex: 'name',
        key: 'name',
        width: 350,
        sorter: true,
        sortOrder: nameColumnSortOrder,
        render: (_, record) => (
          <DisplayName
            displayName={renderHighlightedText(
              highlightSearchText(record.displayName, searchValue)
            )}
            id={record.id ?? ''}
            key={record.id}
            link={entityUtilClassBase.getEntityLink(
              EntityType.STORED_PROCEDURE,
              record.fullyQualifiedName ?? ''
            )}
            name={renderHighlightedText(
              highlightSearchText(record.name, searchValue)
            )}
          />
        ),
      },
      ...descriptionTableObject<ServicePageData>(),
    ],
    [searchValue, nameColumnSortOrder]
  );

  const onStoredProcedureSearch = useCallback(
    (value: string) => {
      setFilters({ schema: isEmpty(value) ? undefined : value });
      handlePageChange(INITIAL_PAGING_VALUE, {
        cursorType: null,
        cursorValue: undefined,
      });
    },
    [setFilters, handlePageChange]
  );

  useEffect(() => {
    if (searchValue) {
      searchStoredProcedure(searchValue, currentPage);
    }
  }, [searchValue, nameSort, currentPage, showDeletedStoredProcedures]);

  useEffect(() => {
    if (searchValue) {
      return;
    }
    const { cursorType, cursorValue } = pagingCursor ?? {};

    if (cursorType && cursorValue) {
      fetchStoreProcedureDetails({ [cursorType]: cursorValue });
    } else {
      fetchStoreProcedureDetails();
    }
  }, [
    showDeletedStoredProcedures,
    pageSize,
    pagingCursor,
    searchValue,
    nameSort,
  ]);

  const paginationProps = useMemo(
    () => ({
      currentPage,
      isLoading,
      showPagination,
      pageSize,
      paging,
      isNumberBased: Boolean(searchValue),
      pagingHandler: storedProcedurePagingHandler,
      onShowSizeChange: handlePageSizeChange,
    }),
    [
      currentPage,
      isLoading,
      showPagination,
      pageSize,
      paging,
      searchValue,
      storedProcedurePagingHandler,
      handlePageSizeChange,
    ]
  );

  const searchProps = useMemo(
    () => ({
      placeholder: t('label.search-for-type', {
        type: t('label.stored-procedure'),
      }),
      typingInterval: 500,
      searchValue: searchValue,
      onSearch: onStoredProcedureSearch,
    }),
    [onStoredProcedureSearch]
  );

  return (
    <Table
      columns={tableColumn}
      customPaginationProps={paginationProps}
      data-testid="stored-procedure-table"
      dataSource={storedProcedure}
      extraTableFilters={
        <span className="tw:inline-flex tw:items-center">
          <Toggle
            data-testid="show-deleted-stored-procedure"
            isSelected={showDeletedStoredProcedures}
            onChange={handleShowDeletedStoredProcedures}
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
                  entity: t('label.stored-procedure-plural'),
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
      onChange={handleNameSortChange}
    />
  );
};

export default StoredProcedureTab;
