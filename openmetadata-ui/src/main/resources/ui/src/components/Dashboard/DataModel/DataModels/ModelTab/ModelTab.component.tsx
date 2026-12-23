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
import { Typography } from '@openmetadata/ui-core-components';
import { isEmpty, omit } from 'lodash';
import { EntityTags } from 'Models';
import { lazy, useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { INITIAL_PAGING_VALUE } from '../../../../../constants/constants';
import {
  COMMON_STATIC_TABLE_VISIBLE_COLUMNS,
  DEFAULT_DASHBOARD_DATA_MODEL_VISIBLE_COLUMNS,
  TABLE_COLUMNS_KEYS,
} from '../../../../../constants/TableKeys.constants';
import { EntityType, TabSpecificField } from '../../../../../enums/entity.enum';
import {
  Column,
  DashboardDataModel,
} from '../../../../../generated/entity/data/dashboardDataModel';
import { TagLabel, TagSource } from '../../../../../generated/type/tagLabel';
import { usePaging } from '../../../../../hooks/paging/usePaging';
import { useFqn } from '../../../../../hooks/useFqn';
import { useFqnDeepLink } from '../../../../../hooks/useFqnDeepLink';
import { useNameSort } from '../../../../../hooks/useNameSort';
import { useTagFilterState } from '../../../../../hooks/useTagFilterState';
import { FilterValue } from '../../../../../interface/table.interface';
import {
  getDataModelColumnsByFQN,
  searchDataModelColumnsByFQN,
  updateDataModelColumn,
} from '../../../../../rest/dataModelsAPI';
import {
  getColumnDisplayName,
  getReadableColumnName,
  hasDistinctDisplayName,
} from '../../../../../utils/EntityNameUtils';
import { DISPLAY_NAME_SORT_BY } from '../../../../../utils/EntitySortUtils';
import { getDerivedPermissionFlags } from '../../../../../utils/PermissionDerivation';
import { columnFilterIcon } from '../../../../../utils/TableColumn.util';
import {
  getHighlightedRowClassName,
  pruneEmptyChildren,
  updateColumnInNestedStructure,
} from '../../../../../utils/TablePureUtils';
import { getTagFilterOptions } from '../../../../../utils/TableTags/TableTags.utils';
import { getTableExpandableConfig } from '../../../../../utils/TableUtils';
import withSuspenseFallback from '../../../../AppRouter/withSuspenseFallback';
import DisplayName from '../../../../common/DisplayName/DisplayName';
import NoSearchResultsPlaceholder from '../../../../common/EmptyPlaceholder/NoSearchResultsPlaceholder';
import { EntityAttachmentProvider } from '../../../../common/EntityDescription/EntityAttachmentProvider/EntityAttachmentProvider';
import { PagingHandlerParams } from '../../../../common/NextPrevious/NextPrevious.interface';
import { ColumnsType } from '../../../../common/Table/Table.interface';
import Table from '../../../../common/Table/TableV2';
import { useGenericContext } from '../../../../Customization/GenericProvider/GenericContext';
import { ColumnFilter } from '../../../../Database/ColumnFilter/ColumnFilter.component';
import TableDescription from '../../../../Database/TableDescription/TableDescription.component';
import TableTags from '../../../../Database/TableTags/TableTags.component';
import {
  EntityName,
  EntityNameWithAdditionFields,
} from '../../../../Modals/EntityNameModal/EntityNameModal.interface';

const ModalWithMarkdownEditor = withSuspenseFallback(
  lazy(() =>
    import(
      '../../../../Modals/ModalWithMarkdownEditor/ModalWithMarkdownEditor'
    ).then((m) => ({ default: m.ModalWithMarkdownEditor }))
  )
);

const ModelTab = () => {
  const { t } = useTranslation();

  const [editColumnDescription, setEditColumnDescription] = useState<Column>();
  const [_expandedRowKeys, setExpandedRowKeys] = useState<string[]>([]);
  const [searchText, setSearchText] = useState('');
  const { openColumnDetailPanel, selectedColumn, setDisplayedColumns } =
    useGenericContext<DashboardDataModel>();

  const [paginatedColumns, setPaginatedColumns] = useState<Column[]>([]);
  const [columnsLoading, setColumnsLoading] = useState(true);

  const {
    currentPage,
    pageSize,
    handlePageChange,
    handlePageSizeChange,
    showPagination,
    paging,
    handlePagingChange,
  } = usePaging();

  const resetToFirstPage = useCallback(
    () => handlePageChange(INITIAL_PAGING_VALUE),
    [handlePageChange]
  );
  const { nameSort, nameColumnSortOrder, handleNameSortChange } =
    useNameSort(resetToFirstPage);
  // Without a Name sort the endpoint keeps the data model's stored column order.
  const columnSortParams = nameSort
    ? ({ sortBy: DISPLAY_NAME_SORT_BY, sortOrder: nameSort } as const)
    : {};
  const { tagFilterState, tagFilterParams, hasTagFilter, handleTableChange } =
    useTagFilterState();

  const { data: dataModel, permissions } =
    useGenericContext<DashboardDataModel>();
  const { fullyQualifiedName: entityFqn, deleted: isReadOnly } = dataModel;

  const { columnFqn: columnPart, fqn } = useFqn({
    type: EntityType.DASHBOARD_DATA_MODEL,
  });

  useFqnDeepLink({
    data: paginatedColumns,
    columnPart,
    fqn,
    setExpandedRowKeys: setExpandedRowKeys,
    openColumnDetailPanel,
    selectedColumn: selectedColumn as Column | null,
  });

  const getRowClassName = useCallback(
    (record: Column) => getHighlightedRowClassName(record, fqn),
    [fqn]
  );

  // Always use paginated columns, never dataModel.columns directly
  const data = paginatedColumns;

  const latestFetchId = useRef(0);

  // Function to fetch paginated columns or search results
  const fetchPaginatedColumns = useCallback(
    async (page = 1, searchQuery?: string) => {
      if (!entityFqn) {
        return;
      }
      const fetchId = ++latestFetchId.current;
      const isStale = () => fetchId !== latestFetchId.current;
      setColumnsLoading(true);
      try {
        const offset = (page - 1) * pageSize;

        // Use search API if there's a search query, otherwise use regular pagination
        const response =
          searchQuery || hasTagFilter
            ? await searchDataModelColumnsByFQN(entityFqn, {
                limit: pageSize,
                offset,
                fields: TabSpecificField.TAGS,
                q: searchQuery,
                ...tagFilterParams,
                ...columnSortParams,
              })
            : await getDataModelColumnsByFQN(entityFqn, {
                limit: pageSize,
                offset,
                fields: TabSpecificField.TAGS,
                ...columnSortParams,
              });

        if (isStale()) {
          return;
        }
        const data = pruneEmptyChildren(response.data) || [];
        setPaginatedColumns(data);
        handlePagingChange(response.paging);
      } catch {
        if (isStale()) {
          return;
        }
        setPaginatedColumns([]);
        handlePagingChange({
          offset: 1,
          limit: pageSize,
          total: 0,
        });
      } finally {
        if (!isStale()) {
          setColumnsLoading(false);
        }
      }
    },
    [
      entityFqn,
      pageSize,
      handlePagingChange,
      nameSort,
      hasTagFilter,
      tagFilterParams,
    ]
  );

  const handleColumnsPageChange = useCallback(
    ({ currentPage }: PagingHandlerParams) => {
      fetchPaginatedColumns(currentPage, searchText);

      handlePageChange(currentPage);
    },
    [paging, fetchPaginatedColumns, searchText, handlePageChange]
  );

  const { deleted } = useMemo(
    () => ({
      deleted: dataModel?.deleted,
    }),
    [dataModel]
  );
  // Consumer via useGenericContext() (Task 8 rule 2). Two derivations, not one: the old code
  // never gated description/tags/glossary-term edit on `deleted` (the columns that consume
  // them separately receive `isReadOnly={isReadOnly}` and handle the deleted case there), but
  // DID gate the display-name edit on it — folding all four into one `deleted`-gated
  // derivation would regress the first three on a soft-deleted data model.
  const ungatedFlags = useMemo(
    () => getDerivedPermissionFlags(permissions),
    [permissions]
  );
  const gatedFlags = useMemo(
    () => getDerivedPermissionFlags(permissions, Boolean(deleted)),
    [permissions, deleted]
  );
  const {
    hasEditDescriptionPermission,
    hasEditTagsPermission,
    hasEditGlossaryTermPermission,
    editDisplayNamePermission,
  } = useMemo(() => {
    return {
      hasEditDescriptionPermission: ungatedFlags.canEditDescription,
      hasEditTagsPermission: ungatedFlags.canEditTags,
      hasEditGlossaryTermPermission: ungatedFlags.canEditGlossaryTerms,
      editDisplayNamePermission: gatedFlags.canEditDisplayName,
    };
  }, [ungatedFlags, gatedFlags]);

  const tagFilter = useMemo(
    () => getTagFilterOptions([...(dataModel.columns ?? []), ...data]),
    [dataModel.columns, data]
  );

  useEffect(() => {
    if (entityFqn) {
      fetchPaginatedColumns(1, searchText || undefined);
    }
  }, [entityFqn, searchText, fetchPaginatedColumns, pageSize, dataModel]);

  // Sync displayed columns with GenericProvider for ColumnDetailPanel navigation
  useEffect(() => {
    setDisplayedColumns(paginatedColumns);
  }, [paginatedColumns, setDisplayedColumns]);

  const updateColumnDetails = async (
    columnFqn: string,
    column: Partial<Column>,
    field: keyof Column
  ) => {
    const response = await updateDataModelColumn(columnFqn, column);
    const cleanResponse = isEmpty(response.children)
      ? omit(response, 'children')
      : response;

    setPaginatedColumns((prev) =>
      updateColumnInNestedStructure(prev, columnFqn, cleanResponse, field)
    );

    return response;
  };

  const handleFieldTagsChange = useCallback(
    async (selectedTags: EntityTags[], editColumnTag: Column) => {
      if (editColumnTag.fullyQualifiedName) {
        await updateColumnDetails(
          editColumnTag.fullyQualifiedName,
          {
            tags: selectedTags,
          },
          'tags'
        );
      }
    },
    [updateColumnDetails]
  );

  const handleColumnDescriptionChange = useCallback(
    async (updatedDescription: string) => {
      if (editColumnDescription?.fullyQualifiedName) {
        await updateColumnDetails(
          editColumnDescription.fullyQualifiedName,
          {
            description: updatedDescription,
          },
          'description'
        );

        setEditColumnDescription(undefined);
      }
    },
    [updateColumnDetails, editColumnDescription]
  );

  const handleEditColumnData = async (
    data: EntityName,
    fullyQualifiedName?: string
  ) => {
    const { displayName } = data as EntityNameWithAdditionFields;

    if (!fullyQualifiedName) {
      return; // Early return if id is not provided
    }

    await updateColumnDetails(
      fullyQualifiedName,
      {
        displayName,
      },
      'displayName'
    );
  };

  const handleColumnClick = useCallback(
    (column: Column, event: React.MouseEvent) => {
      const target = event.target as HTMLElement;
      if (
        target.closest(
          'button, a, input, textarea, select, .table-expand-icon'
        ) !== null
      ) {
        return;
      }
      openColumnDetailPanel(column);
    },
    [openColumnDetailPanel]
  );

  const searchProps = useMemo(
    () => ({
      placeholder: t('message.find-in-table'),
      value: searchText,
      onSearch: (value: string) => {
        setSearchText(value);
        handlePageChange(1);
      },
      onClear: () => setSearchText(''),
    }),
    [searchText, handlePageChange, t]
  );

  const paginationProps = useMemo(
    () => ({
      currentPage,
      showPagination,
      isLoading: columnsLoading,
      isNumberBased: Boolean(searchText) || hasTagFilter,
      pageSize,
      paging,
      pagingHandler: handleColumnsPageChange,
      onShowSizeChange: handlePageSizeChange,
    }),
    [
      currentPage,
      showPagination,
      columnsLoading,
      searchText,
      hasTagFilter,
      pageSize,
      paging,
      handleColumnsPageChange,
      handlePageSizeChange,
    ]
  );
  const handleTagFilterChange = useCallback(
    (pagination: unknown, filters: Record<string, FilterValue | null>) => {
      handleTableChange(pagination, filters);
      handlePageChange(1);
    },
    [handleTableChange, handlePageChange]
  );

  const tableColumn: ColumnsType<Column> = useMemo(
    () => [
      {
        title: t('label.name'),
        dataIndex: TABLE_COLUMNS_KEYS.NAME,
        key: TABLE_COLUMNS_KEYS.NAME,
        width: 250,
        fixed: 'left',
        className: 'cursor-pointer text-link-color',
        sorter: true,
        sortOrder: nameColumnSortOrder,
        onCell: (record: Column) => ({
          onClick: (event: React.MouseEvent) =>
            handleColumnClick(record, event),
          'data-testid': 'column-name-cell',
        }),
        render: (_, record: Column) => {
          const { displayName } = record;
          const readableName = getReadableColumnName(record.name);

          return (
            <DisplayName
              displayName={displayName}
              entityName={record.name}
              entityType={EntityType.DASHBOARD_DATA_MODEL}
              hasEditPermission={editDisplayNamePermission}
              id={record.fullyQualifiedName ?? ''}
              name={readableName}
              parentEntityFqn={entityFqn}
              showName={hasDistinctDisplayName({
                displayName,
                name: readableName,
              })}
              onEditDisplayName={handleEditColumnData}
            />
          );
        },
      },
      {
        title: t('label.type'),
        dataIndex: TABLE_COLUMNS_KEYS.DATA_TYPE,
        key: TABLE_COLUMNS_KEYS.DATA_TYPE,
        width: 100,
        render: (dataType, record) => (
          <Typography className="tw:text-primary">
            {record.dataTypeDisplay || dataType}
          </Typography>
        ),
      },
      {
        title: t('label.description'),
        dataIndex: TABLE_COLUMNS_KEYS.DESCRIPTION,
        key: TABLE_COLUMNS_KEYS.DESCRIPTION,
        width: 350,
        render: (_, record, index) => (
          <TableDescription
            columnData={{
              fqn: record.fullyQualifiedName ?? '',
              field: record.description,
            }}
            entityFqn={entityFqn ?? ''}
            entityType={EntityType.DASHBOARD_DATA_MODEL}
            hasEditPermission={hasEditDescriptionPermission}
            index={index}
            isReadOnly={isReadOnly}
            onClick={() => setEditColumnDescription(record)}
          />
        ),
      },
      {
        title: t('label.tag-plural'),
        dataIndex: TABLE_COLUMNS_KEYS.TAGS,
        key: TABLE_COLUMNS_KEYS.TAGS,
        width: 250,
        filters: tagFilter.Classification,
        filterIcon: columnFilterIcon,
        filterDropdown: ColumnFilter,
        filteredValue: tagFilterState[TABLE_COLUMNS_KEYS.TAGS] ?? null,
        render: (tags: TagLabel[], record: Column, index: number) => (
          <TableTags<Column>
            entityFqn={entityFqn ?? ''}
            entityType={EntityType.DASHBOARD_DATA_MODEL}
            handleTagSelection={handleFieldTagsChange}
            hasTagEditAccess={hasEditTagsPermission}
            index={index}
            isReadOnly={isReadOnly}
            record={record}
            tags={tags}
            type={TagSource.Classification}
          />
        ),
      },
      {
        title: t('label.glossary-term-plural'),
        dataIndex: TABLE_COLUMNS_KEYS.TAGS,
        key: TABLE_COLUMNS_KEYS.GLOSSARY,
        width: 250,
        filterIcon: columnFilterIcon,
        filters: tagFilter.Glossary,
        filterDropdown: ColumnFilter,
        filteredValue: tagFilterState[TABLE_COLUMNS_KEYS.GLOSSARY] ?? null,
        render: (tags: TagLabel[], record: Column, index: number) => (
          <TableTags<Column>
            entityFqn={entityFqn ?? ''}
            entityType={EntityType.DASHBOARD_DATA_MODEL}
            handleTagSelection={handleFieldTagsChange}
            hasTagEditAccess={hasEditGlossaryTermPermission}
            index={index}
            isReadOnly={isReadOnly}
            record={record}
            tags={tags}
            type={TagSource.Glossary}
          />
        ),
      },
    ],
    [
      entityFqn,
      isReadOnly,
      tagFilter,
      tagFilterState,
      hasEditTagsPermission,
      hasEditGlossaryTermPermission,
      editColumnDescription,
      hasEditDescriptionPermission,
      handleFieldTagsChange,
      handleColumnClick,
      editDisplayNamePermission,
      handleEditColumnData,
      nameColumnSortOrder,
    ]
  );

  return (
    <>
      <Table
        className="p-t-xs align-table-filter-left"
        columns={tableColumn}
        customPaginationProps={paginationProps}
        data-testid="data-model-column-table"
        dataSource={data}
        defaultVisibleColumns={DEFAULT_DASHBOARD_DATA_MODEL_VISIBLE_COLUMNS}
        expandable={{
          ...getTableExpandableConfig<Column>(false, 'text-link-color'),
          rowExpandable: (record) => !isEmpty(record.children),
        }}
        loading={columnsLoading}
        locale={{
          emptyText: (
            <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
              <NoSearchResultsPlaceholder data-testid="search-error-placeholder" />
            </div>
          ),
        }}
        pagination={false}
        rowClassName={getRowClassName}
        rowKey="fullyQualifiedName"
        scroll={{ x: 1200 }}
        searchProps={searchProps}
        size="small"
        staticVisibleColumns={COMMON_STATIC_TABLE_VISIBLE_COLUMNS}
        onChange={(pagination, filters, sorter, extra) =>
          extra.action === 'sort'
            ? handleNameSortChange(pagination, filters, sorter, extra)
            : handleTagFilterChange(pagination, filters)
        }
      />

      {editColumnDescription && (
        <EntityAttachmentProvider
          entityFqn={editColumnDescription.fullyQualifiedName}
          entityType={EntityType.DASHBOARD_DATA_MODEL}>
          <ModalWithMarkdownEditor
            header={`${t('label.edit-entity', {
              entity: t('label.column'),
            })}: "${getColumnDisplayName(editColumnDescription)}"`}
            placeholder={t('label.enter-field-description', {
              field: t('label.column'),
            })}
            value={editColumnDescription.description || ''}
            visible={Boolean(editColumnDescription)}
            onCancel={() => setEditColumnDescription(undefined)}
            onSave={handleColumnDescriptionChange}
          />
        </EntityAttachmentProvider>
      )}
    </>
  );
};

export default ModelTab;
