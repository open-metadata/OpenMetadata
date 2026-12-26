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
  Button,
  ButtonUtility,
  Dropdown,
  Grid,
  Label,
  Select,
  Typography,
} from '@openmetadata/ui-core-components';
import { Edit01, Sort } from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import { groupBy, isEmpty, isUndefined, omit } from 'lodash';
import { EntityTags, TagFilterOptions } from 'Models';
import {
  Key,
  lazy,
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import {
  ENTITY_PATH,
  INITIAL_PAGING_VALUE,
  NO_DATA_PLACEHOLDER,
} from '../../../constants/constants';
import {
  COLUMN_CONSTRAINT_TYPE_OPTIONS,
  HIGHLIGHTED_ROW_SELECTOR,
  MISSING_DESCRIPTION_FILTER_VALUE,
  TABLE_SCROLL_VALUE,
} from '../../../constants/Table.constants';
import {
  COMMON_STATIC_TABLE_VISIBLE_COLUMNS,
  DEFAULT_SCHEMA_TABLE_VISIBLE_COLUMNS,
  TABLE_COLUMNS_KEYS,
} from '../../../constants/TableKeys.constants';
import { EntityType } from '../../../enums/entity.enum';
import { DefaultColumnOrder } from '../../../generated/api/configuration/appConfiguration';
import {
  Column,
  Constraint,
  Table as TableType,
} from '../../../generated/entity/data/table';
import { TestSummary } from '../../../generated/tests/testCase';
import { TagSource } from '../../../generated/type/schema';
import { TagLabel } from '../../../generated/type/tagLabel';
import { usePaging } from '../../../hooks/paging/usePaging';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { useEntityTypeCustomProperties } from '../../../hooks/useEntityTypeCustomProperties';
import { useFqn } from '../../../hooks/useFqn';
import { useFqnDeepLink } from '../../../hooks/useFqnDeepLink';
import { useSub } from '../../../hooks/usePubSub';
import { useScrollToElement } from '../../../hooks/useScrollToElement';
import { useTableFilters } from '../../../hooks/useTableFilters';
import { ColumnSortBy } from '../../../interface/table.interface';
import {
  getTableColumnsByFQN,
  searchTableColumnsByFQN,
  updateTableColumn,
} from '../../../rest/tableAPI';
import { getTestCaseExecutionSummary } from '../../../rest/testAPI';
import { Suggestion, SuggestionType } from '../../../types/taskSuggestion';
import { getLayoutGutter } from '../../../utils/common/layout.utils';
import { getBulkEditButton } from '../../../utils/EntityBulkEdit/EntityBulkEditUtils';
import { getFrequentlyJoinedColumns } from '../../../utils/EntityColumnUtils';
import {
  getColumnDisplayName,
  getEntityName,
  getReadableColumnName,
  hasDistinctDisplayName,
} from '../../../utils/EntityNameUtils';
import { getEntityBulkEditPath } from '../../../utils/EntityPureUtils';
import {
  highlightSearchArrayElement,
  highlightSearchText,
  renderHighlightedText,
} from '../../../utils/EntitySearchUtils';
import {
  toChildFieldSortBy,
  toTableSortOrder,
} from '../../../utils/EntitySortUtils';
import { getEntityColumnFQN } from '../../../utils/FeedUtilsPure';
import { getDerivedPermissionFlags } from '../../../utils/PermissionDerivation';
import { getEntityDetailsUrl } from '../../../utils/RouterUtils';
import { columnFilterIcon } from '../../../utils/TableColumn.util';
import {
  findColumnByEntityLink,
  getColumnPageForFqn,
  getExpandAllKeysToDepth,
  getHighlightedRowClassName,
  pruneEmptyChildren,
  updateColumnInNestedStructure,
} from '../../../utils/TablePureUtils';
import { getAllTags } from '../../../utils/TableTags/TableTags.utils';
import {
  getTableExpandableConfig,
  prepareConstraintIcon,
} from '../../../utils/TableUtils';
import { showErrorToast } from '../../../utils/ToastUtils';
import withSuspenseFallback from '../../AppRouter/withSuspenseFallback';
import CopyButton from '../../common/CopyButton/CopyButton';
import NoSearchResultsPlaceholder from '../../common/EmptyPlaceholder/NoSearchResultsPlaceholder';
import { EntityAttachmentProvider } from '../../common/EntityDescription/EntityAttachmentProvider/EntityAttachmentProvider';
import { PagingHandlerParams } from '../../common/NextPrevious/NextPrevious.interface';
import {
  ColumnsType,
  ExpandableConfig,
  TableProps,
} from '../../common/Table/Table.interface';
import Table from '../../common/Table/TableV2';
import TestCaseStatusSummaryIndicator from '../../common/TestCaseStatusSummaryIndicator/TestCaseStatusSummaryIndicator.component';
import { useGenericContext } from '../../Customization/GenericProvider/GenericContext';
import EntityNameModal from '../../Modals/EntityNameModal/EntityNameModal.component';
import { EntityName } from '../../Modals/EntityNameModal/EntityNameModal.interface';
import { ColumnFilter } from '../ColumnFilter/ColumnFilter.component';
import TableDescription from '../TableDescription/TableDescription.component';
import TableTags from '../TableTags/TableTags.component';
import { getCustomPropertyColumns } from './ColumnCustomPropertyCell.utils';
import { TableCellRendered } from './SchemaTable.interface';
import {
  getColumnFilterParams,
  getDataTypeFilterOptions,
  getLastPage,
  SchemaColumnFilter,
} from './SchemaTable.utils';
const ModalWithMarkdownEditor = withSuspenseFallback(
  lazy(() =>
    import('../../Modals/ModalWithMarkdownEditor/ModalWithMarkdownEditor').then(
      (m) => ({ default: m.ModalWithMarkdownEditor })
    )
  )
);

const NO_CONSTRAINT_KEY = 'none';

const SchemaTable = () => {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const [testCaseSummary, setTestCaseSummary] = useState<TestSummary>();
  const [expandedRowKeys, setExpandedRowKeys] = useState<string[]>([]);
  const [editColumn, setEditColumn] = useState<Column>();
  const defaultColumnOrder = useApplicationStore(
    (state) => state.appPreferences.defaultColumnOrder
  );
  // The tenant default only picks the starting order; the Sort menu still
  // changes it for this view without saving.
  const [sortBy, setSortBy] = useState<ColumnSortBy>(() =>
    defaultColumnOrder === DefaultColumnOrder.SourceOrder
      ? 'ordinalPosition'
      : 'name'
  );
  const [sortOrder, setSortOrder] = useState<'asc' | 'desc'>('asc');
  const [activeColumnFilter, setActiveColumnFilter] =
    useState<SchemaColumnFilter>({
      tags: [],
      glossaryTerms: [],
      missingDescription: false,
      dataTypes: [],
    });

  const {
    currentPage,
    pageSize,
    handlePageChange,
    handlePageSizeChange,
    showPagination,
    paging,
    handlePagingChange,
  } = usePaging();

  const { filters, setFilters } = useTableFilters({
    columnSearch: undefined as string | undefined,
  });

  const searchText = filters.columnSearch ?? '';

  const columnFilterParams = useMemo(
    () => getColumnFilterParams(activeColumnFilter),
    [activeColumnFilter]
  );
  const hasColumnFilter = !isEmpty(columnFilterParams);

  // Pagination state for columns
  const [tableColumns, setTableColumns] = useState<Column[]>([]);
  // Searching also resets to page 1, which can start a plain list fetch next
  // to the search; only the latest request may set the rows, or a slower
  // earlier response replaces the newer one.
  const latestColumnsRequest = useRef(0);
  const [columnsLoading, setColumnsLoading] = useState(true); // Start with loading state
  const [hasInitialLoad, setHasInitialLoad] = useState(false);
  const {
    entityFqn: tableFqn,
    columnFqn: columnPart,
    fqn,
  } = useFqn({ type: EntityType.TABLE });

  const [editColumnDisplayName, setEditColumnDisplayName] = useState<Column>();
  const [editConstraint, setEditConstraint] = useState<
    Constraint | undefined
  >();

  const {
    permissions: tablePermissions,
    data: table,
    openColumnDetailPanel,
    setDisplayedColumns,
  } = useGenericContext<TableType>();
  const syncedTableColumnsRef = useRef(table?.columns);

  useFqnDeepLink({
    data: table.columns || [],
    columnPart,
    fqn,
    setExpandedRowKeys: setExpandedRowKeys,
    openColumnDetailPanel,
  });

  const { testCaseCounts, joins, tableConstraints, deleted } = useMemo(
    () => ({
      testCaseCounts: testCaseSummary?.columnTestSummary ?? [],
      joins: table?.joins?.columnJoins ?? [],
      tableConstraints: table?.tableConstraints,
      deleted: table?.deleted,
    }),
    [testCaseSummary, table]
  );

  const testCountsByColumnFqn = useMemo(
    () =>
      new Map(
        testCaseCounts.map((count) => [
          getEntityColumnFQN(count.entityLink ?? ''),
          count,
        ])
      ),
    [testCaseCounts]
  );

  useScrollToElement(
    HIGHLIGHTED_ROW_SELECTOR,
    Boolean(fqn && tableColumns.length > 0 && !columnsLoading)
  );

  const getRowClassName = useCallback(
    (record: Column) => getHighlightedRowClassName(record, fqn),
    [fqn]
  );

  // Named-flag derivation (Task 8): `tablePermissions` is the raw OperationPermission read
  // off useGenericContext(). Every field below was a raw `(EditX || EditAll) && !deleted` OR
  // — kept under its original local name (consumed throughout this file) but now sourced from
  // the prioritized named flag, a documented explicit-deny-wins fix (Task 6 Finding 1 /
  // Task 8 Batch 2 precedent): an explicit `EditX: false` now wins over a bare
  // `EditAll: true` grant, where the old raw OR granted regardless.
  const {
    canEditTags: editTagsPermission,
    canEditGlossaryTerms: editGlossaryTermsPermission,
    canEditDescription: editDescriptionPermission,
    canEditDisplayName: editDisplayNamePermission,
    canEditCustomFields: editCustomFieldsPermission,
    canViewCustomFields,
    canEditAll,
  } = useMemo(
    () => getDerivedPermissionFlags(tablePermissions, deleted),
    [tablePermissions, deleted]
  );

  const { customProperties, error: entityTypeDetailError } =
    useEntityTypeCustomProperties(
      canViewCustomFields ? ENTITY_PATH.column : undefined
    );

  useEffect(() => {
    if (entityTypeDetailError) {
      showErrorToast(entityTypeDetailError as AxiosError);
    }
  }, [entityTypeDetailError]);

  const searchTableColumns = useCallback(
    async (
      searchQuery: string,
      page = 1,
      columnSortBy?: ColumnSortBy,
      columnSortOrder?: 'asc' | 'desc'
    ) => {
      // The customize page previews this table without a route FQN, so there
      // is nothing to fetch and the loader would otherwise never clear.
      if (!tableFqn) {
        setColumnsLoading(false);

        return;
      }

      const request = ++latestColumnsRequest.current;
      const isLatest = () => request === latestColumnsRequest.current;
      setColumnsLoading(true);
      try {
        const offset = (page - 1) * pageSize;
        const sortByParam = columnSortBy ?? sortBy;
        const sortOrderParam = columnSortOrder ?? sortOrder;

        const response = await searchTableColumnsByFQN(tableFqn, {
          q: searchQuery,
          limit: pageSize,
          offset: offset,
          fields: 'tags,customMetrics,extension',
          sortBy: toChildFieldSortBy(sortByParam),
          sortOrder: sortOrderParam,
          ...columnFilterParams,
        });
        if (!isLatest()) {
          return;
        }

        setTableColumns(pruneEmptyChildren(response.data) || []);
        handlePagingChange(response.paging);
        // A refetch after the matches shrank (e.g. the last ones were just
        // described) can land past the end: show the new last page instead.
        if (isEmpty(response.data) && page > 1) {
          handlePageChange(getLastPage(response.paging.total, pageSize));
        }
      } catch {
        if (!isLatest()) {
          return;
        }
        setTableColumns([]);
        handlePagingChange({
          offset: 1,
          limit: pageSize,
          total: 0,
        });
      } finally {
        if (isLatest()) {
          setColumnsLoading(false);
        }
      }
    },
    [
      tableFqn,
      pageSize,
      handlePagingChange,
      handlePageChange,
      sortBy,
      sortOrder,
      columnFilterParams,
    ]
  );

  const fetchTableColumns = useCallback(
    async (
      page = 1,
      columnSortBy?: ColumnSortBy,
      columnSortOrder?: 'asc' | 'desc'
    ) => {
      // The customize page previews this table without a route FQN, so there
      // is nothing to fetch and the loader would otherwise never clear.
      if (!tableFqn) {
        setColumnsLoading(false);

        return;
      }

      const request = ++latestColumnsRequest.current;
      const isLatest = () => request === latestColumnsRequest.current;
      setColumnsLoading(true);
      try {
        const offset = (page - 1) * pageSize;
        const sortByParam = columnSortBy ?? sortBy;
        const sortOrderParam = columnSortOrder ?? sortOrder;

        const response = await getTableColumnsByFQN(tableFqn, {
          limit: pageSize,
          offset: offset,
          fields: 'tags,customMetrics,extension',
          sortBy: toChildFieldSortBy(sortByParam),
          sortOrder: sortOrderParam,
        });
        if (!isLatest()) {
          return;
        }

        setTableColumns(pruneEmptyChildren(response.data) || []);
        handlePagingChange(response.paging);
      } catch {
        if (!isLatest()) {
          return;
        }
        setTableColumns([]);
        handlePagingChange({
          offset: 1,
          limit: pageSize,
          total: 0,
        });
      } finally {
        if (isLatest()) {
          setColumnsLoading(false);
        }
      }
    },
    [tableFqn, pageSize, handlePagingChange, sortBy, sortOrder]
  );

  const handleColumnsPageChange = useCallback(
    ({ currentPage }: PagingHandlerParams) => {
      handlePageChange(currentPage);
    },
    [handlePageChange]
  );

  const handleColumnFilterChange = useCallback<
    NonNullable<TableProps<Column>['onChange']>
  >(
    (_pagination, tableFilters) => {
      const tags = (tableFilters?.[TABLE_COLUMNS_KEYS.TAGS] as string[]) ?? [];
      const glossaryTerms =
        (tableFilters?.[TABLE_COLUMNS_KEYS.GLOSSARY] as string[]) ?? [];
      const descriptionFilter =
        (tableFilters?.[TABLE_COLUMNS_KEYS.DESCRIPTION] as string[]) ?? [];
      const dataTypes =
        (tableFilters?.[TABLE_COLUMNS_KEYS.DATA_TYPE_DISPLAY] as string[]) ??
        [];
      setActiveColumnFilter({
        tags,
        glossaryTerms,
        missingDescription: descriptionFilter.includes(
          MISSING_DESCRIPTION_FILTER_VALUE
        ),
        dataTypes,
      });
      handlePageChange(INITIAL_PAGING_VALUE, {
        cursorType: null,
        cursorValue: undefined,
      });
    },
    [handlePageChange]
  );

  const testSuiteId = table?.testSuite?.id;

  const fetchTestCaseSummary = async (id: string) => {
    try {
      const response = await getTestCaseExecutionSummary(id);
      setTestCaseSummary(response);
    } catch {
      setTestCaseSummary(undefined);
    }
  };

  // Without a test suite id the endpoint summarises every test suite, not
  // this table's.
  useEffect(() => {
    if (testSuiteId) {
      void fetchTestCaseSummary(testSuiteId);
    } else {
      setTestCaseSummary(undefined);
    }
  }, [testSuiteId]);

  useEffect(() => {
    if (searchText || hasColumnFilter) {
      void searchTableColumns(searchText, currentPage, sortBy, sortOrder);
    }
  }, [
    searchText,
    hasColumnFilter,
    currentPage,
    searchTableColumns,
    sortBy,
    sortOrder,
  ]);

  // A shared column link carries no page, so jump once to the page holding the
  // column; otherwise its highlighted row never renders and nothing scrolls.
  const deepLinkPage = useMemo(
    () =>
      columnPart && fqn
        ? getColumnPageForFqn(
            table?.columns ?? [],
            fqn,
            toChildFieldSortBy(sortBy),
            sortOrder,
            pageSize
          )
        : undefined,
    [columnPart, fqn, table?.columns, sortBy, sortOrder, pageSize]
  );
  const handledDeepLinkRef = useRef<string>();
  const pendingDeepLinkPageRef = useRef<number>();

  useEffect(() => {
    if (
      !deepLinkPage ||
      fqn === handledDeepLinkRef.current ||
      searchText ||
      hasColumnFilter
    ) {
      return;
    }
    handledDeepLinkRef.current = fqn;
    if (deepLinkPage !== currentPage) {
      pendingDeepLinkPageRef.current = deepLinkPage;
      handlePageChange(deepLinkPage);
    }
  }, [
    deepLinkPage,
    fqn,
    searchText,
    hasColumnFilter,
    currentPage,
    handlePageChange,
  ]);

  useEffect(() => {
    if (searchText || hasColumnFilter) {
      return;
    }
    // The page-1 fetch would race the deep-link page and, landing last, overwrite it.
    if (pendingDeepLinkPageRef.current !== undefined) {
      if (pendingDeepLinkPageRef.current !== currentPage) {
        return;
      }
      pendingDeepLinkPageRef.current = undefined;
    }
    void fetchTableColumns(currentPage, sortBy, sortOrder);
  }, [
    tableFqn,
    pageSize,
    currentPage,
    searchText,
    hasColumnFilter,
    fetchTableColumns,
    sortBy,
    sortOrder,
  ]);

  useEffect(() => {
    if (!isEmpty(tableColumns)) {
      setHasInitialLoad(true);
    }
  }, [tableColumns]);

  // With the missing-description filter on, a saved description drops that column
  // from the server's matches. Refetch the page so later pages keep their offsets
  // and the total stays right. Accepted suggestions reach this page through the
  // table columns sync below, so the suggestion handler does not refetch again.
  const refreshMissingDescriptionPage = useCallback(() => {
    if (activeColumnFilter.missingDescription) {
      void searchTableColumns(searchText, currentPage, sortBy, sortOrder);
    }
  }, [
    activeColumnFilter.missingDescription,
    searchTableColumns,
    searchText,
    currentPage,
    sortBy,
    sortOrder,
  ]);

  // Propagates column edits made elsewhere (e.g. the column detail panel writes to the
  // table query cache) into the loaded page. Reference equality so the first load (and
  // unchanged refetches) skip a second setTableColumns, which re-rendered the whole table.
  // Assumes every writer to the table query cache replaces the `columns` array; mutating
  // it in place and then calling setQueryData would be skipped here.
  useEffect(() => {
    if (
      !hasInitialLoad ||
      !table?.columns ||
      table.columns === syncedTableColumnsRef.current
    ) {
      return;
    }

    syncedTableColumnsRef.current = table.columns;

    const updatesByFqn = new Map(
      table.columns.map((col) => [col.fullyQualifiedName, col])
    );
    setTableColumns((prev) =>
      prev.map((col) => {
        const update = updatesByFqn.get(col.fullyQualifiedName);

        return update ? { ...col, ...pruneEmptyChildren([update])[0] } : col;
      })
    );
    refreshMissingDescriptionPage();
  }, [table?.columns, hasInitialLoad, refreshMissingDescriptionPage]);

  const updateDescriptionTagFromSuggestions = useCallback(
    (suggestion: Suggestion) => {
      setTableColumns((prev) => {
        if (!prev) {
          return prev;
        }

        const activeCol = findColumnByEntityLink(
          tableFqn ?? '',
          prev,
          suggestion.entityLink ?? ''
        );

        if (activeCol) {
          const update =
            suggestion.type === SuggestionType.SuggestDescription
              ? { description: suggestion.description }
              : { tags: suggestion.tagLabels };

          // Update the column in the nested structure
          const updatedColumns = updateColumnInNestedStructure(
            prev,
            activeCol.fullyQualifiedName ?? '',
            update
          );

          return updatedColumns;
        }

        return prev;
      });
    },
    []
  );

  useSub(
    'updateDetails',
    (suggestion: Suggestion) => {
      updateDescriptionTagFromSuggestions(suggestion);
    },
    []
  );

  const handleEditColumn = (column: Column): void => {
    setEditColumn(column);
  };
  const closeEditColumnModal = (): void => {
    setEditColumn(undefined);
  };

  const updateColumnDetails = useCallback(
    async (columnFqn: string, column: Partial<Column>, field: keyof Column) => {
      const response = await updateTableColumn(columnFqn, column);
      const cleanResponse = isEmpty(response.children)
        ? omit(response, 'children')
        : response;

      setTableColumns((prev) =>
        pruneEmptyChildren(
          updateColumnInNestedStructure(prev, columnFqn, cleanResponse, field)
        )
      );

      return response;
    },
    []
  );

  const handleEditColumnChange = async (columnDescription: string) => {
    if (!isUndefined(editColumn) && editColumn.fullyQualifiedName) {
      try {
        await updateColumnDetails(
          editColumn.fullyQualifiedName,
          {
            description: columnDescription,
          },
          'description'
        );
        refreshMissingDescriptionPage();
      } catch (error) {
        showErrorToast(error as AxiosError);
      } finally {
        setEditColumn(undefined);
      }
    } else {
      setEditColumn(undefined);
    }
  };

  const handleTagSelection = useCallback(
    async (selectedTags: EntityTags[], editColumnTag: Column) => {
      if (selectedTags && editColumnTag.fullyQualifiedName) {
        try {
          await updateColumnDetails(
            editColumnTag.fullyQualifiedName,
            {
              tags: selectedTags,
            },
            'tags'
          );
        } catch (error) {
          showErrorToast(error as AxiosError);
        }
      }
    },
    [updateColumnDetails]
  );

  const handleExtensionUpdate = useCallback(
    async (record: Column, updatedExtension: Column['extension']) => {
      if (!record.fullyQualifiedName) {
        return;
      }

      await updateColumnDetails(
        record.fullyQualifiedName,
        { extension: updatedExtension ?? {} },
        'extension'
      );
    },
    [updateColumnDetails]
  );

  const renderDataTypeDisplay: TableCellRendered<Column, 'dataTypeDisplay'> =
    useCallback(
      (dataTypeDisplay, record) => {
        const displayValue = isEmpty(dataTypeDisplay)
          ? record.dataType
          : dataTypeDisplay;

        if (isEmpty(displayValue)) {
          return NO_DATA_PLACEHOLDER;
        }

        return (
          <Typography
            as="p"
            className="cursor-pointer tw:mb-3.5! tw:text-primary"
            ellipsis={{ tooltip: displayValue, rows: 3 }}>
            {highlightSearchArrayElement(dataTypeDisplay, searchText)}
          </Typography>
        );
      },
      [searchText]
    );

  const renderDescription: TableCellRendered<Column, 'description'> =
    useCallback(
      (_, record, index) => {
        return (
          <>
            <TableDescription
              columnData={{
                fqn: record.fullyQualifiedName ?? '',
                field: highlightSearchText(record.description, searchText),
                record,
              }}
              entityFqn={tableFqn}
              entityType={EntityType.TABLE}
              hasEditPermission={editDescriptionPermission}
              index={index}
              isReadOnly={deleted}
              onClick={() => handleEditColumn(record)}
            />
            {getFrequentlyJoinedColumns(
              record?.name,
              joins,
              t('label.frequently-joined-column-plural')
            )}
          </>
        );
      },
      [searchText, tableFqn, editDescriptionPermission, deleted, joins, t]
    );
  const expandableConfig: ExpandableConfig<Column> = useMemo(
    () => ({
      ...getTableExpandableConfig<Column>(false, 'text-link-color'),
      rowExpandable: (record) => !isEmpty(record.children),
      expandedRowKeys,
      onExpand: (expanded, record) => {
        setExpandedRowKeys(
          expanded
            ? [...expandedRowKeys, record.fullyQualifiedName ?? '']
            : expandedRowKeys.filter((key) => key !== record.fullyQualifiedName)
        );
      },
    }),
    [expandedRowKeys]
  );

  const handleEditDisplayNameClick = useCallback((record: Column) => {
    setEditColumnDisplayName(record);
    setEditConstraint(record.constraint);
  }, []);

  const handleEditColumnData = async (data: EntityName) => {
    const { displayName } = data;
    if (
      !isUndefined(editColumnDisplayName) &&
      editColumnDisplayName.fullyQualifiedName
    ) {
      try {
        await updateColumnDetails(
          editColumnDisplayName.fullyQualifiedName,
          {
            displayName: displayName,
            ...(isEmpty(editConstraint)
              ? {
                  removeConstraint: true,
                }
              : { constraint: editConstraint }),
          } as Partial<Column>,
          'displayName'
        );
      } catch (error) {
        showErrorToast(error as AxiosError);
      } finally {
        setEditColumnDisplayName(undefined);
        setEditConstraint(undefined);
      }
    } else {
      setEditColumnDisplayName(undefined);
      setEditConstraint(undefined);
    }
  };

  const tagFilter = useMemo(() => {
    const tags = getAllTags([
      ...((table?.columns as Column[]) ?? []),
      ...tableColumns,
    ]);

    return groupBy(tags, (tag) => tag.source) as Record<
      TagSource,
      TagFilterOptions[]
    >;
  }, [table?.columns, tableColumns]);

  const handleColumnClick = useCallback(
    (column: Column, event: React.MouseEvent) => {
      const target = event.target as HTMLElement;
      const isExpandIcon = target.closest('.table-expand-icon') !== null;
      const isButton = target.closest('button') !== null;

      if (!isExpandIcon && !isButton) {
        openColumnDetailPanel(column);
      }
    },
    [openColumnDetailPanel]
  );

  const handleSortMenuClick = useCallback(
    (key: Key) => {
      const newSortBy = key as ColumnSortBy;
      if (newSortBy !== sortBy) {
        setSortBy(newSortBy);
        setSortOrder('asc'); // Reset to ascending when changing sort field
        handlePageChange(1);
      }
    },
    [sortBy, handlePageChange]
  );

  const handleColumnHeaderSortToggle = useCallback(() => {
    setSortOrder((prev) => (prev === 'asc' ? 'desc' : 'asc'));
    handlePageChange(1);
  }, [handlePageChange]);

  const handleHeaderSort = useCallback(
    (headerSortBy: ColumnSortBy) => {
      if (sortBy === headerSortBy) {
        handleColumnHeaderSortToggle();
      } else {
        handleSortMenuClick(headerSortBy);
      }
    },
    [sortBy, handleSortMenuClick, handleColumnHeaderSortToggle]
  );

  const handleTableChange = useCallback<
    NonNullable<TableProps<Column>['onChange']>
  >(
    (pagination, tableFilters, sorter, extra) => {
      if (extra.action === 'sort') {
        const { columnKey } = Array.isArray(sorter) ? sorter[0] : sorter;
        handleHeaderSort(
          columnKey === TABLE_COLUMNS_KEYS.DATA_TYPE_DISPLAY
            ? 'dataType'
            : 'name'
        );
      } else {
        handleColumnFilterChange(pagination, tableFilters, sorter, extra);
      }
    },
    [handleColumnFilterChange, handleHeaderSort]
  );

  const dataTypeFilterOptions = useMemo(
    () =>
      getDataTypeFilterOptions([...(table?.columns ?? []), ...tableColumns]),
    [table?.columns, tableColumns]
  );

  const renderDisplayName = useCallback(
    (name: Column['name'], record: Column) => {
      const readableName = getReadableColumnName(name);
      const showDisplayName = hasDistinctDisplayName({
        displayName: record.displayName,
        name: readableName,
      });
      const primaryLabelClassName =
        'm-b-0 d-block break-word cursor-pointer text-link-color';
      const nameLabel = (
        <Typography
          className={
            showDisplayName ? 'm-b-0 d-block break-word' : primaryLabelClassName
          }
          color={showDisplayName ? 'secondary' : undefined}
          data-testid="column-name"
          size={showDisplayName ? 'text-xs' : undefined}>
          {renderHighlightedText(highlightSearchText(readableName, searchText))}
        </Typography>
      );

      return (
        <div className="d-inline-flex flex-column hover-icon-group tw:max-w-full">
          <div className="d-inline-flex items-start gap-1 flex-column">
            <div className="d-inline-flex items-center">
              {prepareConstraintIcon({
                columnName: name,
                columnConstraint: record.constraint,
                tableConstraints,
              })}
              {showDisplayName ? (
                <Typography
                  className={primaryLabelClassName}
                  data-testid="column-display-name">
                  {renderHighlightedText(
                    highlightSearchText(getEntityName(record), searchText)
                  )}
                </Typography>
              ) : (
                nameLabel
              )}
            </div>
            <div className="d-flex items-center gap-2">
              {editDisplayNamePermission && (
                <ButtonUtility
                  className="hover-cell-icon"
                  data-testid="edit-displayName-button"
                  icon={Edit01}
                  size="xs"
                  tooltip={t('label.edit')}
                  onClick={() => handleEditDisplayNameClick(record)}
                />
              )}
              {record.fullyQualifiedName && (
                <CopyButton
                  className="hover-cell-icon"
                  isDisabled={!record.fullyQualifiedName}
                  size="xs"
                  testId="copy-column-link-button"
                  value={getEntityDetailsUrl(
                    EntityType.TABLE,
                    record.fullyQualifiedName ?? ''
                  )}
                />
              )}
            </div>
          </div>
          {showDisplayName ? nameLabel : null}
        </div>
      );
    },
    [tableConstraints, searchText, editDisplayNamePermission]
  );

  const renderDataQuality = useCallback(
    (_: string, record: Column) => (
      <TestCaseStatusSummaryIndicator
        testCaseStatusCounts={testCountsByColumnFqn.get(
          record.fullyQualifiedName ?? ''
        )}
      />
    ),
    [testCountsByColumnFqn]
  );

  const customPropertyColumns = useMemo(
    () =>
      getCustomPropertyColumns<Column>(customProperties, {
        canEdit: editCustomFieldsPermission,
        onExtensionUpdate: handleExtensionUpdate,
      }),
    [customProperties, editCustomFieldsPermission, handleExtensionUpdate]
  );

  const columns: ColumnsType<Column> = useMemo(
    () => [
      {
        title: t('label.name'),
        sorter: true,
        sortOrder: sortBy === 'name' ? toTableSortOrder(sortOrder) : null,
        dataIndex: TABLE_COLUMNS_KEYS.NAME,
        key: TABLE_COLUMNS_KEYS.NAME,
        width: 200,
        fixed: 'left',
        onCell: (record: Column) => ({
          onClick: (event) => handleColumnClick(record, event),
          'data-testid': 'column-name-cell',
        }),
        render: renderDisplayName,
      },
      {
        title: t('label.type'),
        sorter: true,
        sortOrder: sortBy === 'dataType' ? toTableSortOrder(sortOrder) : null,
        dataIndex: TABLE_COLUMNS_KEYS.DATA_TYPE_DISPLAY,
        key: TABLE_COLUMNS_KEYS.DATA_TYPE_DISPLAY,
        width: 150,
        render: renderDataTypeDisplay,
        filterIcon: columnFilterIcon,
        filters: dataTypeFilterOptions,
        filterDropdown: ColumnFilter,
        filteredValue: activeColumnFilter.dataTypes.length
          ? activeColumnFilter.dataTypes
          : null,
      },
      {
        title: t('label.description'),
        dataIndex: TABLE_COLUMNS_KEYS.DESCRIPTION,
        key: TABLE_COLUMNS_KEYS.DESCRIPTION,
        width: 300,
        render: renderDescription,
        filterIcon: columnFilterIcon,
        filters: [
          {
            text: t('label.no-description'),
            value: MISSING_DESCRIPTION_FILTER_VALUE,
            isDisplayLabel: true,
          },
        ],
        filterDropdown: ColumnFilter,
        filteredValue: activeColumnFilter.missingDescription
          ? [MISSING_DESCRIPTION_FILTER_VALUE]
          : null,
      },
      {
        title: t('label.tag-plural'),
        dataIndex: TABLE_COLUMNS_KEYS.TAGS,
        key: TABLE_COLUMNS_KEYS.TAGS,
        width: 230,
        filterIcon: columnFilterIcon,
        render: (tags: TagLabel[], record: Column, index: number) => (
          <TableTags<Column>
            entityFqn={tableFqn}
            entityType={EntityType.TABLE}
            handleTagSelection={handleTagSelection}
            hasTagEditAccess={editTagsPermission}
            index={index}
            isReadOnly={deleted}
            record={record}
            tags={tags}
            type={TagSource.Classification}
          />
        ),
        filters: tagFilter.Classification,
        filterDropdown: ColumnFilter,
        filteredValue: activeColumnFilter.tags.length
          ? activeColumnFilter.tags
          : null,
      },
      {
        title: t('label.glossary-term-plural'),
        dataIndex: TABLE_COLUMNS_KEYS.TAGS,
        key: TABLE_COLUMNS_KEYS.GLOSSARY,
        width: 230,
        filterIcon: columnFilterIcon,
        render: (tags: TagLabel[], record: Column, index: number) => (
          <TableTags<Column>
            entityFqn={tableFqn}
            entityType={EntityType.TABLE}
            handleTagSelection={handleTagSelection}
            hasTagEditAccess={editGlossaryTermsPermission}
            index={index}
            isReadOnly={deleted}
            record={record}
            tags={tags}
            type={TagSource.Glossary}
          />
        ),
        filters: tagFilter.Glossary,
        filterDropdown: ColumnFilter,
        filteredValue: activeColumnFilter.glossaryTerms.length
          ? activeColumnFilter.glossaryTerms
          : null,
      },
      {
        title: t('label.data-quality'),
        dataIndex: TABLE_COLUMNS_KEYS.DATA_QUALITY_TEST,
        key: TABLE_COLUMNS_KEYS.DATA_QUALITY_TEST,
        width: 120,
        render: renderDataQuality,
      },
      ...customPropertyColumns,
    ],
    [
      tableFqn,
      deleted,
      editTagsPermission,
      editGlossaryTermsPermission,
      handleTagSelection,
      renderDataTypeDisplay,
      renderDescription,
      renderDisplayName,
      renderDataQuality,
      tagFilter,
      activeColumnFilter,
      sortBy,
      sortOrder,
      dataTypeFilterOptions,
      customPropertyColumns,
    ]
  );

  const constraintOptionsTranslated = useMemo(
    () =>
      COLUMN_CONSTRAINT_TYPE_OPTIONS.map((option) => ({
        ...option,
        label: t(option.label),
      })),
    [t]
  );

  const additionalFieldsInEntityNameModal = (
    <div className="tw:flex tw:flex-col tw:gap-1.5">
      <Label>
        {t('label.entity-type-plural', {
          entity: t('label.constraint'),
        })}
      </Label>
      <Select
        aria-label={t('label.entity-type-plural', {
          entity: t('label.constraint'),
        })}
        data-testid="constraint-type-select"
        placeholder={t('label.select-entity', {
          entity: t('label.entity-type-plural', {
            entity: t('label.constraint'),
          }),
        })}
        value={editConstraint ?? null}
        onChange={(key) =>
          setEditConstraint(
            key === NO_CONSTRAINT_KEY ? undefined : (key as Constraint)
          )
        }>
        <Select.Item id={NO_CONSTRAINT_KEY} label={t('label.none')} />
        {constraintOptionsTranslated.map((option) => (
          <Select.Item
            id={option.value}
            key={option.value}
            label={option.label}
          />
        ))}
      </Select>
    </div>
  );

  const handleEditTable = () => {
    void navigate(getEntityBulkEditPath(EntityType.TABLE, tableFqn));
  };

  useEffect(() => {
    setExpandedRowKeys((prev) => {
      const depth = searchText || hasColumnFilter ? Number.MAX_SAFE_INTEGER : 1;
      const autoKeys = getExpandAllKeysToDepth(tableColumns ?? [], depth);

      return [...new Set([...autoKeys, ...prev])];
    });
  }, [tableColumns, searchText, hasColumnFilter]);

  // Sync displayed columns with GenericProvider for ColumnDetailPanel navigation
  useEffect(() => {
    setDisplayedColumns(tableColumns);
  }, [tableColumns, setDisplayedColumns]);

  const searchProps = useMemo(
    () => ({
      placeholder: t('message.find-in-table'),
      searchValue: searchText,
      onSearch: (value: string) => {
        setFilters({ columnSearch: value || undefined });
        handlePageChange(INITIAL_PAGING_VALUE, {
          cursorType: null,
          cursorValue: undefined,
        });
      },
    }),
    [searchText, handlePageChange, setFilters]
  );

  const paginationProps = useMemo(
    () => ({
      currentPage,
      showPagination,
      isLoading: columnsLoading,
      isNumberBased: Boolean(searchText || hasColumnFilter),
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
      hasColumnFilter,
      pageSize,
      paging,
      handleColumnsPageChange,
      handlePageSizeChange,
    ]
  );

  return (
    <Grid
      className="layout-row layout-grid"
      style={{ ...getLayoutGutter(0, 16) }}>
      <Grid.Item className="layout-column" id="schemaDetails" span={24}>
        <Table
          className="align-table-filter-left"
          columns={columns}
          customPaginationProps={paginationProps}
          data-testid="entity-table"
          dataSource={tableColumns}
          defaultVisibleColumns={DEFAULT_SCHEMA_TABLE_VISIBLE_COLUMNS}
          expandable={expandableConfig}
          extraTableFilters={
            <div className="d-flex items-center gap-4">
              <Dropdown.Root>
                <Button
                  color="tertiary"
                  data-testid="sort-dropdown"
                  iconLeading={Sort}
                  size="sm">
                  {t('label.sort')}
                </Button>
                <Dropdown.Popover className="tw:w-auto">
                  <Dropdown.Menu
                    aria-label={t('label.sort')}
                    selectedKeys={[sortBy]}
                    onAction={handleSortMenuClick}>
                    <Dropdown.Item
                      id="name"
                      textValue={t('label.alphabetical')}>
                      <Typography data-testid="sort-alphabetical">
                        {/* eslint-disable-next-line i18next/no-literal-string -- decorative sort-direction glyph */}
                        {t('label.alphabetical')} (A → Z)
                      </Typography>
                    </Dropdown.Item>
                    <Dropdown.Item
                      id="ordinalPosition"
                      textValue={t('label.original-order')}>
                      <Typography data-testid="sort-original-order">
                        {t('label.original-order')}
                      </Typography>
                    </Dropdown.Item>
                  </Dropdown.Menu>
                </Dropdown.Popover>
              </Dropdown.Root>
              {getBulkEditButton(canEditAll, handleEditTable)}
            </div>
          }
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
          scroll={TABLE_SCROLL_VALUE}
          searchProps={searchProps}
          size="middle"
          staticVisibleColumns={COMMON_STATIC_TABLE_VISIBLE_COLUMNS}
          onChange={handleTableChange}
        />
      </Grid.Item>
      {editColumn && (
        <EntityAttachmentProvider
          entityFqn={editColumn.fullyQualifiedName}
          entityType={EntityType.TABLE}>
          <ModalWithMarkdownEditor
            header={`${t('label.edit-entity', {
              entity: t('label.column'),
            })}: "${getColumnDisplayName(editColumn)}"`}
            placeholder={t('message.enter-column-description')}
            value={editColumn.description as string}
            visible={Boolean(editColumn)}
            onCancel={closeEditColumnModal}
            onSave={handleEditColumnChange}
          />
        </EntityAttachmentProvider>
      )}
      {editColumnDisplayName && (
        <EntityNameModal
          additionalFields={additionalFieldsInEntityNameModal}
          entity={editColumnDisplayName}
          title={`${t('label.edit-entity', {
            entity: t('label.column'),
          })}: "${getReadableColumnName(editColumnDisplayName?.name)}"`}
          visible={Boolean(editColumnDisplayName)}
          onCancel={() => setEditColumnDisplayName(undefined)}
          onSave={handleEditColumnData}
        />
      )}
    </Grid>
  );
};

export default SchemaTable;
