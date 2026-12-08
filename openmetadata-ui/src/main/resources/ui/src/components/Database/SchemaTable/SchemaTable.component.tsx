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
import {
  ChevronCollapseVertical,
  Edit01,
  Sort,
} from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import classNames from 'classnames';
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
import { Type } from '../../../generated/entity/type';
import { TestSummary } from '../../../generated/tests/testCase';
import { CustomProperty } from '../../../generated/type/customProperty';
import { TagSource } from '../../../generated/type/schema';
import { TagLabel } from '../../../generated/type/tagLabel';
import { usePaging } from '../../../hooks/paging/usePaging';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { useFqn } from '../../../hooks/useFqn';
import { useFqnDeepLink } from '../../../hooks/useFqnDeepLink';
import { useSub } from '../../../hooks/usePubSub';
import { useScrollToElement } from '../../../hooks/useScrollToElement';
import { useTableFilters } from '../../../hooks/useTableFilters';
import { getTypeByFQN } from '../../../rest/metadataTypeAPI';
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
import { getEntityName } from '../../../utils/EntityNameUtils';
import { getEntityBulkEditPath } from '../../../utils/EntityPureUtils';
import {
  highlightSearchArrayElement,
  highlightSearchText,
  renderHighlightedText,
} from '../../../utils/EntitySearchUtils';
import { toChildFieldSortBy } from '../../../utils/EntitySortUtils';
import { getEntityColumnFQN } from '../../../utils/FeedUtilsPure';
import { getDerivedPermissionFlags } from '../../../utils/PermissionDerivation';
import { getEntityDetailsUrl } from '../../../utils/RouterUtils';
import { columnFilterIcon } from '../../../utils/TableColumn.util';
import {
  findColumnByEntityLink,
  getColumnPageForFqn,
  getCustomPropertyColumnKey,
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
import { ColumnCustomPropertyCell } from './ColumnCustomPropertyCell';
import { TableCellRendered } from './SchemaTable.interface';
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
  const [sortBy, setSortBy] = useState<'name' | 'ordinalPosition'>(() =>
    defaultColumnOrder === DefaultColumnOrder.SourceOrder
      ? 'ordinalPosition'
      : 'name'
  );
  const [sortOrder, setSortOrder] = useState<'asc' | 'desc'>('asc');
  const [activeTagFilter, setActiveTagFilter] = useState<{
    tags: string[];
    glossaryTerms: string[];
  }>({ tags: [], glossaryTerms: [] });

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

  const tagsParam = activeTagFilter.tags.join(',');
  const glossaryTermsParam = activeTagFilter.glossaryTerms.join(',');
  const hasTagFilter = Boolean(tagsParam || glossaryTermsParam);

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
  const [columnTypeDetail, setColumnTypeDetail] = useState<Type>();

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

  useEffect(() => {
    if (!canViewCustomFields) {
      setColumnTypeDetail(undefined);

      return;
    }

    let cancelled = false;

    const fetchColumnTypeDetail = async () => {
      try {
        const res = await getTypeByFQN(ENTITY_PATH.column);
        if (!cancelled) {
          setColumnTypeDetail(res);
        }
      } catch (error) {
        if (!cancelled) {
          setColumnTypeDetail(undefined);
          showErrorToast(error as AxiosError);
        }
      }
    };

    void fetchColumnTypeDetail();

    return () => {
      cancelled = true;
    };
  }, [canViewCustomFields]);

  const searchTableColumns = useCallback(
    async (
      searchQuery: string,
      page = 1,
      columnSortBy?: 'name' | 'ordinalPosition',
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
          ...(tagsParam ? { tags: tagsParam } : {}),
          ...(glossaryTermsParam ? { glossaryTerms: glossaryTermsParam } : {}),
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
    [
      tableFqn,
      pageSize,
      handlePagingChange,
      sortBy,
      sortOrder,
      tagsParam,
      glossaryTermsParam,
    ]
  );

  const fetchTableColumns = useCallback(
    async (
      page = 1,
      columnSortBy?: 'name' | 'ordinalPosition',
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
      setActiveTagFilter({ tags, glossaryTerms });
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
    if (searchText || hasTagFilter) {
      void searchTableColumns(searchText, currentPage, sortBy, sortOrder);
    }
  }, [
    searchText,
    hasTagFilter,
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
      hasTagFilter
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
    hasTagFilter,
    currentPage,
    handlePageChange,
  ]);

  useEffect(() => {
    if (searchText || hasTagFilter) {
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
    hasTagFilter,
    fetchTableColumns,
    sortBy,
    sortOrder,
  ]);

  useEffect(() => {
    if (!isEmpty(tableColumns)) {
      setHasInitialLoad(true);
    }
  }, [tableColumns]);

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
  }, [table?.columns, hasInitialLoad]);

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
      const newSortBy = key as 'name' | 'ordinalPosition';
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

  const renderDisplayName = useCallback(
    (name: Column['name'], record: Column) => {
      const hasDisplayName = !isEmpty(record.displayName);
      const primaryLabelClassName =
        'm-b-0 d-block break-word cursor-pointer text-link-color';
      // The display name leads when set; the column name stays as a secondary line.
      const nameLabel = (
        <Typography
          className={
            hasDisplayName ? 'm-b-0 d-block break-word' : primaryLabelClassName
          }
          color={hasDisplayName ? 'secondary' : undefined}
          data-testid="column-name"
          size={hasDisplayName ? 'text-xs' : undefined}>
          {renderHighlightedText(highlightSearchText(name, searchText))}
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
              {hasDisplayName ? (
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
          {hasDisplayName ? nameLabel : null}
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

  const customPropertyColumns: ColumnsType<Column> = useMemo(
    () =>
      (columnTypeDetail?.customProperties ?? []).map(
        (property: CustomProperty) => ({
          title: getEntityName(property),
          dataIndex: 'extension',
          key: getCustomPropertyColumnKey(property.name),
          width: 230,
          render: (_: Column['extension'], record: Column) => (
            <ColumnCustomPropertyCell
              hasEditPermissions={editCustomFieldsPermission}
              property={property}
              record={record}
              onExtensionUpdate={handleExtensionUpdate}
            />
          ),
        })
      ),
    [columnTypeDetail, editCustomFieldsPermission, handleExtensionUpdate]
  );

  const columns: ColumnsType<Column> = useMemo(
    () => [
      {
        title: (
          <Button
            className={classNames(
              sortBy === 'name' && 'tw:*:data-icon:text-utility-brand-600'
            )}
            color="tertiary"
            data-testid="name-column-header"
            iconTrailing={
              <ChevronCollapseVertical
                className={classNames(
                  'tw:transition-transform',
                  sortOrder === 'desc' && 'tw:rotate-180'
                )}
                data-icon="trailing"
                data-testid="sort-indicator"
              />
            }
            onClick={handleColumnHeaderSortToggle}>
            <Typography
              className={sortBy === 'name' ? 'text-primary font-medium' : ''}>
              {t('label.name')}
            </Typography>
          </Button>
        ),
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
        dataIndex: TABLE_COLUMNS_KEYS.DATA_TYPE_DISPLAY,
        key: TABLE_COLUMNS_KEYS.DATA_TYPE_DISPLAY,
        width: 150,
        render: renderDataTypeDisplay,
      },
      {
        title: t('label.description'),
        dataIndex: TABLE_COLUMNS_KEYS.DESCRIPTION,
        key: TABLE_COLUMNS_KEYS.DESCRIPTION,
        width: 300,
        render: renderDescription,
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
        filteredValue: activeTagFilter.tags.length
          ? activeTagFilter.tags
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
        filteredValue: activeTagFilter.glossaryTerms.length
          ? activeTagFilter.glossaryTerms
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
      activeTagFilter,
      sortBy,
      sortOrder,
      handleColumnHeaderSortToggle,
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
      const depth = searchText || hasTagFilter ? Number.MAX_SAFE_INTEGER : 1;
      const autoKeys = getExpandAllKeysToDepth(tableColumns ?? [], depth);

      return [...new Set([...autoKeys, ...prev])];
    });
  }, [tableColumns, searchText, hasTagFilter]);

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
      isNumberBased: Boolean(searchText || hasTagFilter),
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
          onChange={handleColumnFilterChange}
        />
      </Grid.Item>
      {editColumn && (
        <EntityAttachmentProvider
          entityFqn={editColumn.fullyQualifiedName}
          entityType={EntityType.TABLE}>
          <ModalWithMarkdownEditor
            header={`${t('label.edit-entity', {
              entity: t('label.column'),
            })}: "${getEntityName(editColumn)}"`}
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
          })}: "${editColumnDisplayName?.name}"`}
          visible={Boolean(editColumnDisplayName)}
          onCancel={() => setEditColumnDisplayName(undefined)}
          onSave={handleEditColumnData}
        />
      )}
    </Grid>
  );
};

export default SchemaTable;
