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
import { compare } from 'fast-json-patch';
import { isEmpty } from 'lodash';
import QueryString from 'qs';
import { useCallback, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import DisplayName from '../../components/common/DisplayName/DisplayName';
import NoDataPlaceholder from '../../components/common/EmptyPlaceholder/NoDataPlaceholder';
import NoSearchResultsPlaceholder from '../../components/common/EmptyPlaceholder/NoSearchResultsPlaceholder';
import { PagingHandlerParams } from '../../components/common/NextPrevious/NextPrevious.interface';
import { ColumnsType } from '../../components/common/Table/Table.interface';
import TableAntd from '../../components/common/Table/TableV2';
import { useGenericContext } from '../../components/Customization/GenericProvider/GenericContext';
import { EntityName } from '../../components/Modals/EntityNameModal/EntityNameModal.interface';
import {
  INITIAL_PAGING_VALUE,
  INITIAL_TABLE_FILTERS,
} from '../../constants/constants';
import { DUMMY_DATABASE_SCHEMA_TABLES_DETAILS } from '../../constants/Database.constants';
import { TABLE_SCROLL_VALUE } from '../../constants/Table.constants';
import {
  COMMON_STATIC_TABLE_VISIBLE_COLUMNS,
  DEFAULT_DATABASE_SCHEMA_TABLE_VISIBLE_COLUMNS,
} from '../../constants/TableKeys.constants';
import { usePermissionProvider } from '../../context/PermissionProvider/PermissionProvider';
import { EntityType } from '../../enums/entity.enum';
import { SearchIndex } from '../../enums/search.enum';
import { DatabaseSchema } from '../../generated/entity/data/databaseSchema';
import { Table } from '../../generated/entity/data/table';
import { Include } from '../../generated/type/include';
import { usePaging } from '../../hooks/paging/usePaging';
import { useFqn } from '../../hooks/useFqn';
import { useNameSort } from '../../hooks/useNameSort';
import { useTableFilters } from '../../hooks/useTableFilters';
import { searchQuery } from '../../rest/searchAPI';
import {
  getTableList,
  patchTableDetails,
  TableListParams,
} from '../../rest/tableAPI';
import { buildSchemaQueryFilter } from '../../utils/DatabaseSchemaDetailsUtils';
import { commonTableFields } from '../../utils/DatasetDetailsUtils';
import { getBulkEditButton } from '../../utils/EntityBulkEdit/EntityBulkEditUtils';
import { getEntityBulkEditPath } from '../../utils/EntityPureUtils';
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
import { getDerivedPermissionFlags } from '../../utils/PermissionDerivation';
import {
  certificationTableObject,
  dataProductTableObject,
  descriptionTableObject,
  domainTableObject,
  ownerTableObject,
  tagTableObject,
  tierTableObject,
} from '../../utils/TableColumn.util';
import { showErrorToast } from '../../utils/ToastUtils';

interface SchemaTablesTabProps {
  isVersionView?: boolean;
  isCustomizationPage?: boolean;
}

function SchemaTablesTab({
  isVersionView = false,
  isCustomizationPage = false,
}: Readonly<SchemaTablesTabProps>) {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const [tableData, setTableData] = useState<Array<Table>>([]);
  const [tableDataLoading, setTableDataLoading] = useState<boolean>(true);
  const { permissions } = usePermissionProvider();
  const { fqn: decodedDatabaseSchemaFQN } = useFqn();
  const { data: databaseSchemaDetails, permissions: databaseSchemaPermission } =
    useGenericContext<DatabaseSchema>();
  const { filters: tableFilters, setFilters } = useTableFilters(
    INITIAL_TABLE_FILTERS
  );
  const { showDeletedTables: showDeletedSchemas } = tableFilters;

  const {
    paging,
    pageSize,
    showPagination,
    handlePagingChange,
    currentPage,
    handlePageSizeChange,
    handlePageChange,
    pagingCursor,
  } = usePaging();

  const allowEditDisplayNamePermission = useMemo(() => {
    return (
      !isVersionView &&
      getDerivedPermissionFlags(permissions.table).canEditDisplayName
    );
  }, [permissions, isVersionView]);

  // Resource-level permission (usePermissionProvider().permissions.table, itself
  // OperationPermission-shaped) run through getDerivedPermissionFlags per the Batch 8
  // ContextCenter-trio precedent — the fetch stays untouched (still a plain object off the
  // provider), only the raw `.EditAll` read is replaced. Deleted-gated: the old raw
  // expression explicitly ANDed `!databaseSchemaDetails.deleted`.
  const canBulkEditTables = useMemo(
    () =>
      getDerivedPermissionFlags(
        permissions.table,
        databaseSchemaDetails.deleted
      ).canEditAll,
    [permissions.table, databaseSchemaDetails.deleted]
  );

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

  const { viewDatabaseSchemaPermission } = useMemo(
    () => ({
      viewDatabaseSchemaPermission: getDerivedPermissionFlags(
        databaseSchemaPermission
      ).canViewBasic,
    }),
    [databaseSchemaPermission]
  );

  const searchSchema = useCallback(
    async (searchValue: string, pageNumber = INITIAL_PAGING_VALUE) => {
      setTableDataLoading(true);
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
          searchIndex: SearchIndex.TABLE,
          includeDeleted: showDeletedSchemas,
          trackTotalHits: true,
          sortField: nameSort ? DISPLAY_NAME_SORT_FIELD : undefined,
          sortOrder: nameSort,
        });
        const data = response.hits.hits.map((schema) => schema._source);
        const total = toPageableTotal(response.hits.total.value);
        setTableData(data);
        handlePagingChange({ total });
      } catch (error) {
        showErrorToast(error as AxiosError);
      } finally {
        setTableDataLoading(false);
      }
    },
    [decodedDatabaseSchemaFQN, showDeletedSchemas, handlePagingChange, nameSort]
  );

  const handleDisplayNameUpdate = useCallback(
    async (data: EntityName, id?: string) => {
      try {
        const tableDetails = tableData.find((table) => table.id === id);
        if (!tableDetails) {
          return;
        }
        const updatedData = {
          ...tableDetails,
          displayName: data.displayName,
        };
        const jsonPatch = compare(tableDetails, updatedData);
        const response = await patchTableDetails(tableDetails.id, jsonPatch);

        setTableData((prevData) =>
          prevData.map((table) => (table.id === id ? response : table))
        );
      } catch (error) {
        showErrorToast(error as AxiosError);
      }
    },
    [tableData]
  );

  const handleShowDeletedTables = (value: boolean) => {
    setFilters({ showDeletedTables: value });
    handlePageChange(INITIAL_PAGING_VALUE, {
      cursorType: null,
      cursorValue: undefined,
    });
  };

  const getSchemaTables = useCallback(
    async (params?: TableListParams) => {
      setTableDataLoading(true);
      try {
        const res = await getTableList({
          ...params,
          fields: commonTableFields,
          databaseSchema: decodedDatabaseSchemaFQN,
          limit: pageSize,
          include: showDeletedSchemas ? Include.Deleted : Include.NonDeleted,
          ...getNameSortParams(nameSort),
        });
        setTableData(res.data);
        handlePagingChange(res.paging);
      } catch (err) {
        showErrorToast(err as AxiosError);
      } finally {
        setTableDataLoading(false);
      }
    },
    [decodedDatabaseSchemaFQN, showDeletedSchemas, pageSize, nameSort]
  );

  const onSchemaSearch = useCallback(
    (value: string) => {
      setFilters({ schema: isEmpty(value) ? undefined : value });
      handlePageChange(INITIAL_PAGING_VALUE, {
        cursorType: null,
        cursorValue: undefined,
      });
    },
    [setFilters, handlePageChange]
  );

  const tablePaginationHandler = useCallback(
    ({ cursorType, currentPage }: PagingHandlerParams) => {
      if (searchValue) {
        handlePageChange(currentPage);
      } else if (cursorType) {
        handlePageChange(
          currentPage,
          {
            cursorType: cursorType,
            cursorValue: paging[cursorType],
          },
          pageSize
        );
      }
    },
    [paging, handlePageChange, searchValue]
  );

  const tableColumn: ColumnsType<Table> = useMemo(
    () => [
      {
        title: t('label.name'),
        dataIndex: 'name',
        key: 'name',
        width: 300,
        sorter: true,
        sortOrder: nameColumnSortOrder,
        render: (_, record: Table) => {
          return (
            <DisplayName
              displayName={renderHighlightedText(
                highlightSearchText(record.displayName, searchValue)
              )}
              entityDisplayName={record.displayName}
              entityName={record.name}
              hasEditPermission={allowEditDisplayNamePermission}
              id={record.id}
              key={record.id}
              link={entityUtilClassBase.getEntityLink(
                EntityType.TABLE,
                record.fullyQualifiedName as string
              )}
              name={renderHighlightedText(
                highlightSearchText(record.name, searchValue)
              )}
              onEditDisplayName={handleDisplayNameUpdate}
            />
          );
        },
      },
      ...descriptionTableObject<Table>({ width: 400 }),
      ...ownerTableObject<Table>(),
      ...domainTableObject<Table>(),
      ...dataProductTableObject<Table>(),
      ...tagTableObject<Table>(),
      ...tierTableObject<Table>(),
      ...certificationTableObject<Table>(),
    ],
    [
      handleDisplayNameUpdate,
      allowEditDisplayNamePermission,
      nameColumnSortOrder,
    ]
  );

  const handleEditTable = () => {
    navigate({
      pathname: getEntityBulkEditPath(
        EntityType.DATABASE_SCHEMA,
        decodedDatabaseSchemaFQN
      ),
    });
  };

  useEffect(() => {
    if (searchValue) {
      searchSchema(searchValue, currentPage);
    }
  }, [searchValue, nameSort, currentPage, showDeletedSchemas]);

  useEffect(() => {
    if (searchValue) {
      return;
    }
    if (isCustomizationPage) {
      setTableData(DUMMY_DATABASE_SCHEMA_TABLES_DETAILS);
      setTableDataLoading(false);

      return;
    }
    if (viewDatabaseSchemaPermission && decodedDatabaseSchemaFQN) {
      if (pagingCursor?.cursorType && pagingCursor?.cursorValue) {
        getSchemaTables({
          [pagingCursor.cursorType]: pagingCursor.cursorValue,
        });
      } else {
        getSchemaTables({ limit: pageSize });
      }
    }
  }, [
    showDeletedSchemas,
    decodedDatabaseSchemaFQN,
    viewDatabaseSchemaPermission,
    pageSize,
    isCustomizationPage,
    pagingCursor,
    searchValue,
    nameSort,
  ]);

  useEffect(() => {
    setFilters({
      showDeletedTables: showDeletedSchemas ?? databaseSchemaDetails.deleted,
    });
  }, [databaseSchemaDetails.deleted, showDeletedSchemas]);

  const searchProps = useMemo(
    () => ({
      placeholder: t('label.search-for-type', {
        type: t('label.table'),
      }),
      searchValue: searchValue,
      typingInterval: 500,
      onSearch: onSchemaSearch,
    }),
    [t, onSchemaSearch]
  );

  return (
    <TableAntd
      columns={tableColumn}
      customPaginationProps={{
        showPagination,
        currentPage,
        isLoading: tableDataLoading,
        pageSize,
        paging,
        isNumberBased: Boolean(searchValue),
        pagingHandler: tablePaginationHandler,
        onShowSizeChange: handlePageSizeChange,
      }}
      data-testid="databaseSchema-tables"
      dataSource={tableData}
      defaultVisibleColumns={DEFAULT_DATABASE_SCHEMA_TABLE_VISIBLE_COLUMNS}
      extraTableFilters={
        !isVersionView && (
          <>
            <span className="tw:inline-flex tw:items-center">
              <Toggle
                data-testid="show-deleted"
                isSelected={showDeletedSchemas}
                onChange={handleShowDeletedTables}
              />
              <Typography className="m-l-xs">{t('label.deleted')}</Typography>
            </span>

            {getBulkEditButton(canBulkEditTables, handleEditTable)}
          </>
        )
      }
      loading={tableDataLoading}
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
                  entity: t('label.table-plural'),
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
}

export default SchemaTablesTab;
