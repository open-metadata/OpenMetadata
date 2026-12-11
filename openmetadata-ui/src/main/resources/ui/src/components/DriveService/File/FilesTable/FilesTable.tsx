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
import { Assets, NoSearch } from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import { isEmpty } from 'lodash';
import QueryString from 'qs';
import { useCallback, useEffect, useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { INITIAL_PAGING_VALUE } from '../../../../constants/constants';
import { TABLE_SCROLL_VALUE } from '../../../../constants/Table.constants';
import {
  COMMON_STATIC_TABLE_VISIBLE_COLUMNS,
  DEFAULT_SERVICE_TAB_VISIBLE_COLUMNS,
  TABLE_COLUMNS_KEYS,
} from '../../../../constants/TableKeys.constants';
import { EntityType } from '../../../../enums/entity.enum';
import { SearchIndex } from '../../../../enums/search.enum';
import { File } from '../../../../generated/entity/data/file';
import useCustomLocation from '../../../../hooks/useCustomLocation/useCustomLocation';
import { useNameSort } from '../../../../hooks/useNameSort';
import { useTableFilters } from '../../../../hooks/useTableFilters';
import { searchQuery } from '../../../../rest/searchAPI';
import { buildSchemaQueryFilter } from '../../../../utils/DatabaseSchemaDetailsUtils';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import {
  highlightSearchText,
  renderHighlightedText,
} from '../../../../utils/EntitySearchUtils';
import {
  DISPLAY_NAME_SORT_FIELD,
  FILE_SORT_URL_KEY,
} from '../../../../utils/EntitySortUtils';
import { getEntityDetailsPath } from '../../../../utils/RouterUtils';
import {
  descriptionTableObject,
  tagTableObject,
} from '../../../../utils/TableColumn.util';
import { showErrorToast } from '../../../../utils/ToastUtils';
import NoDataPlaceholder from '../../../common/EmptyPlaceholder/NoDataPlaceholder';
import NoSearchResultsPlaceholder from '../../../common/EmptyPlaceholder/NoSearchResultsPlaceholder';
import { ColumnsType } from '../../../common/Table/Table.interface';
import Table from '../../../common/Table/TableV2';
import { FilesTableProps } from './FilesTable.interface';

function FilesTable({
  showDeleted,
  handleShowDeleted,
  paging,
  handlePageChange,
  files,
  isLoading,
  setFiles,
  setIsLoading,
  serviceFqn,
}: Readonly<FilesTableProps>) {
  const { t } = useTranslation();
  const location = useCustomLocation();
  const { setFilters } = useTableFilters({});

  const searchValue = useMemo(() => {
    const param = location.search;
    const searchData = QueryString.parse(
      param.startsWith('?') ? param.substring(1) : param
    );

    return searchData.file as string | undefined;
  }, [location.search]);

  const resetToFirstPage = useCallback(
    () =>
      paging.handlePageChange(INITIAL_PAGING_VALUE, {
        cursorType: null,
        cursorValue: undefined,
      }),
    [paging.handlePageChange]
  );
  const { nameSort, nameColumnSortOrder, handleNameSortChange } = useNameSort(
    resetToFirstPage,
    FILE_SORT_URL_KEY
  );
  const isSearchPaged = Boolean(searchValue || nameSort);

  const searchFiles = useCallback(
    async (searchValue: string, pageNumber = INITIAL_PAGING_VALUE) => {
      setIsLoading(true);
      try {
        const response = await searchQuery({
          query: '',
          pageNumber,
          pageSize: paging.pageSize,
          queryFilter: buildSchemaQueryFilter(
            'service.fullyQualifiedName.keyword',
            serviceFqn,
            searchValue,
            // A sort keeps the REST list's files outside any directory (root=true); a keyword
            // search spans the whole service.
            searchValue ? undefined : 'directory'
          ),
          searchIndex: SearchIndex.FILE,
          includeDeleted: showDeleted,
          trackTotalHits: true,
          sortField: nameSort ? DISPLAY_NAME_SORT_FIELD : undefined,
          sortOrder: nameSort,
        });
        const data = response.hits.hits.map((file) => file._source);
        const total = response.hits.total.value;
        setFiles(data);
        paging.handlePagingChange({ total });
      } catch (error) {
        showErrorToast(error as AxiosError);
      } finally {
        setIsLoading(false);
      }
    },
    [serviceFqn, showDeleted, paging, setFiles, setIsLoading, nameSort]
  );

  const onFileSearch = useCallback(
    (value: string) => {
      setFilters({ file: isEmpty(value) ? undefined : value });
      paging.handlePageChange(INITIAL_PAGING_VALUE, {
        cursorType: null,
        cursorValue: undefined,
      });
    },
    [paging]
  );

  const tableColumn: ColumnsType<File> = useMemo(
    () => [
      {
        title: t('label.name'),
        dataIndex: TABLE_COLUMNS_KEYS.NAME,
        key: TABLE_COLUMNS_KEYS.NAME,
        width: 300,
        sorter: true,
        sortOrder: nameColumnSortOrder,
        render: (_, record: File) => {
          const fileDisplayName = getEntityName(record);

          return (
            <div className="d-inline-flex w-max-90">
              <Link
                className="break-word"
                data-testid={`file-${fileDisplayName}`}
                to={getEntityDetailsPath(
                  EntityType.FILE,
                  record.fullyQualifiedName || ''
                )}>
                {renderHighlightedText(
                  highlightSearchText(fileDisplayName, searchValue)
                )}
              </Link>
            </div>
          );
        },
      },
      ...descriptionTableObject<File>({ width: 400 }),
      ...tagTableObject<File>(),
    ],
    [searchValue, t, nameColumnSortOrder]
  );

  const handleShowDeletedChange = (checked: boolean) => {
    handleShowDeleted(checked);
    paging.handlePageChange(INITIAL_PAGING_VALUE, {
      cursorType: null,
      cursorValue: undefined,
    });
  };

  const searchProps = useMemo(
    () => ({
      placeholder: t('label.search-for-type', {
        type: t('label.file'),
      }),
      typingInterval: 500,
      searchValue: searchValue,
      onSearch: onFileSearch,
    }),
    [onFileSearch, searchValue, t]
  );

  useEffect(() => {
    if (isSearchPaged) {
      searchFiles(searchValue ?? '', paging.currentPage);
    }
  }, [
    searchValue,
    nameSort,
    paging?.currentPage,
    paging?.pageSize,
    showDeleted,
  ]);

  return (
    <Table
      columns={tableColumn}
      customPaginationProps={{
        currentPage: paging.currentPage,
        isLoading,
        isNumberBased: isSearchPaged,
        pageSize: paging.pageSize,
        paging: paging.paging,
        pagingHandler: handlePageChange,
        onShowSizeChange: paging.handlePageSizeChange,
        showPagination: paging.showPagination,
      }}
      data-testid="data-models-table"
      dataSource={files}
      defaultVisibleColumns={DEFAULT_SERVICE_TAB_VISIBLE_COLUMNS}
      entityType="driveFilesTable"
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
                  entity: t('label.file-plural'),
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

export default FilesTable;
