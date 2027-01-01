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
import {
  ButtonGroup,
  ButtonGroupItem,
  Card,
  Typography,
} from '@openmetadata/ui-core-components';
import { LinkExternal01 } from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import { groupBy, isEmpty, isUndefined, uniqBy } from 'lodash';
import { EntityTags, TagFilterOptions } from 'Models';
import {
  lazy,
  Suspense,
  useCallback,
  useEffect,
  useMemo,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import {
  INITIAL_PAGING_VALUE,
  NO_DATA_PLACEHOLDER,
} from '../../../constants/constants';
import { PIPELINE_TASK_TABS } from '../../../constants/pipeline.constants';
import {
  SEGMENT_TOGGLE_GROUP_CLASS,
  SEGMENT_TOGGLE_ITEM_CLASS,
} from '../../../constants/SegmentToggle.constants';
import {
  COMMON_STATIC_TABLE_VISIBLE_COLUMNS,
  DEFAULT_PIPELINE_VISIBLE_COLUMNS,
  TABLE_COLUMNS_KEYS,
} from '../../../constants/TableKeys.constants';
import { EntityType } from '../../../enums/entity.enum';
import {
  Pipeline,
  PipelineStatus,
  Task,
} from '../../../generated/entity/data/pipeline';
import { TagLabel, TagSource } from '../../../generated/type/tagLabel';
import { usePaging } from '../../../hooks/paging/usePaging';
import { useColumnSearch } from '../../../hooks/useColumnSearch';
import { useFqn } from '../../../hooks/useFqn';
import { useFqnDeepLink } from '../../../hooks/useFqnDeepLink';
import { useNameSort } from '../../../hooks/useNameSort';
import { useTreeTagFilter } from '../../../hooks/useTreeTagFilter';
import { getEntityName } from '../../../utils/EntityNameUtils';
import {
  highlightSearchText,
  renderHighlightedText,
} from '../../../utils/EntitySearchUtils';
import { columnSorter } from '../../../utils/EntitySortUtils';
import { getDerivedPermissionFlags } from '../../../utils/PermissionDerivation';
import { getSafeHttpUrl } from '../../../utils/StringUtils';
import {
  columnFilterIcon,
  ownerTableObject,
} from '../../../utils/TableColumn.util';
import { getAllTags } from '../../../utils/TableTags/TableTags.utils';
import { createTagObject } from '../../../utils/TagsPureUtils';
import withSuspenseFallback from '../../AppRouter/withSuspenseFallback';
import NoSearchResultsPlaceholder from '../../common/EmptyPlaceholder/NoSearchResultsPlaceholder';
import { EntityAttachmentProvider } from '../../common/EntityDescription/EntityAttachmentProvider/EntityAttachmentProvider';
import { PagingHandlerParams } from '../../common/NextPrevious/NextPrevious.interface';
import { ColumnsType } from '../../common/Table/Table.interface';
import Table from '../../common/Table/TableV2';
import { useGenericContext } from '../../Customization/GenericProvider/GenericContext';
import { ColumnFilter } from '../../Database/ColumnFilter/ColumnFilter.component';
import TableDescription from '../../Database/TableDescription/TableDescription.component';
import TableTags from '../../Database/TableTags/TableTags.component';
const ModalWithMarkdownEditor = withSuspenseFallback(
  lazy(() =>
    import('../../Modals/ModalWithMarkdownEditor/ModalWithMarkdownEditor').then(
      (m) => ({ default: m.ModalWithMarkdownEditor })
    )
  )
);

// TasksDAGView pulls in @xyflow/react via the EntityLineage helpers it shares
// with the Lineage tab. Eagerly importing it leaks ~90 KB brotli of reactflow
// into the entry chunk because PipelineTaskTab is reachable from
// PipelineDetailsUtils + GenericWidgetUtils (both eager). Lazy-loading here
// breaks that chain — Vite drops reactflow + the lineage helpers out of the
// entry preload list; the DAG view chunk loads when the user actually opens
// the Tasks tab. Suspense fallback is `null` because the surrounding Card
// already has its own title/skeleton; a spinner here would flash once.
const TasksDAGView = lazy(() => import('../TasksDAGView/TasksDAGView'));

export const PipelineTaskTab = () => {
  const {
    data: pipelineDetails,
    permissions,
    onUpdate,
    openColumnDetailPanel,
    selectedColumn,
    setDisplayedColumns,
  } = useGenericContext<Pipeline>();
  const {
    entityFqn: pipelineFQN,
    columnFqn: columnPart,
    fqn,
  } = useFqn({ type: EntityType.PIPELINE });
  const { t } = useTranslation();
  const [activeTab, setActiveTab] = useState(PIPELINE_TASK_TABS.LIST_VIEW);
  const [selectedExecution] = useState<PipelineStatus | undefined>(
    pipelineDetails.pipelineStatus
  );
  const [editTask, setEditTask] = useState<Task>();
  const { deleted } = pipelineDetails ?? {};
  const [_expandedRowKeys, setExpandedRowKeys] = useState<string[]>([]);

  const {
    currentPage,
    pageSize,
    showPagination,
    paging,
    handlePagingChange,
    handlePageChange,
    handlePageSizeChange,
  } = usePaging();

  useFqnDeepLink({
    data: pipelineDetails.tasks ?? [],
    columnPart,
    fqn,
    setExpandedRowKeys,
    openColumnDetailPanel,
    selectedColumn: selectedColumn as Task | null,
  });

  // Named-flag derivation (Task 8 Batch 9): `permissions` is the raw OperationPermission
  // read off useGenericContext(), owned by whichever page renders this tab (rule 2 —
  // DocumentationTab.component.tsx precedent). Ungated: `deleted` is threaded to
  // TableDescription/TableTags separately as `isReadOnly`, never folded into the edit
  // flags here (SearchIndexFieldsTab/TopicSchema precedent). All 3 raw `EditAll || EditX`
  // reads were explicit-deny-wins bugs — a field-specific deny (e.g. EditDescription:
  // false) was silently overridden by a granted EditAll. The 4th flagged read
  // (`ViewAll || ViewCustomFields`) computed a `viewCustomPropertiesPermission` that was
  // never destructured out of this memo's return value — dead code, dropped rather than
  // converted.
  const {
    canEditDescription: editDescriptionPermission,
    canEditTags: editTagsPermission,
    canEditGlossaryTerms: editGlossaryTermsPermission,
  } = useMemo(() => getDerivedPermissionFlags(permissions), [permissions]);

  const allTasksInternal = useMemo(
    () =>
      pipelineDetails.tasks
        ? pipelineDetails.tasks.map((t) => ({ ...t, tags: t.tags ?? [] }))
        : [],
    [pipelineDetails.tasks]
  );

  const { tagFilterState, filteredData, handleTableChange } =
    useTreeTagFilter(allTasksInternal);
  const { searchText, searchedData, searchProps } =
    useColumnSearch(filteredData);

  // Sync displayed columns with GenericProvider for ColumnDetailPanel navigation
  useEffect(() => {
    setDisplayedColumns(searchedData);
  }, [searchedData, setDisplayedColumns]);

  useEffect(() => {
    handlePagingChange({ total: searchedData.length });
    const maxPage = Math.max(1, Math.ceil(searchedData.length / pageSize));
    if (currentPage > maxPage) {
      handlePageChange(maxPage, { cursorType: null, cursorValue: undefined });
    }
  }, [searchedData.length, pageSize]);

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

  // The table only ever holds one page, so the Name sort orders every task before slicing.
  const sortedTasks = useMemo(() => {
    if (!nameSort) {
      return searchedData;
    }
    const ascending = [...searchedData].sort(columnSorter);

    return nameSort === 'desc' ? ascending.reverse() : ascending;
  }, [searchedData, nameSort]);

  const tasksInternal = useMemo(() => {
    const start = (currentPage - 1) * pageSize;

    return sortedTasks.slice(start, start + pageSize);
  }, [sortedTasks, currentPage, pageSize]);

  const taskSearchProps = useMemo(
    () => ({
      ...searchProps,
      onSearch: (value: string) => {
        searchProps.onSearch(value);
        handlePageChange(INITIAL_PAGING_VALUE, {
          cursorType: null,
          cursorValue: undefined,
        });
      },
    }),
    [searchProps, handlePageChange]
  );

  const handleTasksPageChange = useCallback(
    ({ currentPage: page }: PagingHandlerParams) => {
      handlePageChange(page, { cursorType: null, cursorValue: undefined });
    },
    [handlePageChange]
  );

  const tagFilter = useMemo(() => {
    const tags = getAllTags(allTasksInternal);

    return groupBy(uniqBy(tags, 'value'), (tag) => tag.source) as Record<
      TagSource,
      TagFilterOptions[]
    >;
  }, [allTasksInternal]);

  const tasksDAGView = useMemo(
    () =>
      !isEmpty(pipelineDetails.tasks) && !isUndefined(pipelineDetails.tasks) ? (
        // Light values reproduce the antd Card this replaced.
        <Card className="tw:overflow-visible tw:border-utility-gray-blue-100 tw:text-sm tw:leading-[1.5715] tw:text-primary tw:tabular-nums tw:dark:border-subtle">
          <div
            className={classNames(
              'tw:-mb-px tw:flex tw:min-h-12 tw:items-center tw:rounded-t-xl',
              'tw:border-b tw:border-black/6 tw:bg-[var(--om-legacy-color-f8f8f8)]',
              'tw:px-6 tw:py-4 tw:text-base tw:leading-[1.5715] tw:font-medium',
              'tw:text-black/85 tw:dark:border-secondary tw:dark:bg-secondary',
              'tw:dark:text-primary'
            )}>
            {t('label.dag-view')}
          </div>
          <div className="h-100">
            <Suspense fallback={null}>
              <TasksDAGView
                selectedExec={selectedExecution}
                tasks={pipelineDetails.tasks}
              />
            </Suspense>
          </div>
        </Card>
      ) : (
        <Card
          className="text-center tw:overflow-visible tw:border-utility-gray-blue-100 tw:p-5 tw:text-sm tw:leading-[1.5715] tw:text-primary tw:tabular-nums tw:dark:border-subtle"
          data-testid="no-tasks-data">
          <span>{t('server.no-task-available')}</span>
        </Card>
      ),
    [pipelineDetails, selectedExecution]
  );

  const closeEditTaskModal = (): void => {
    setEditTask(undefined);
  };

  const handleTaskClick = (task: Task, event: React.MouseEvent) => {
    const target = event.target as HTMLElement;
    const isExpandIcon = target.closest('.table-expand-icon') !== null;
    const isButton = target.closest('button') !== null;

    if (!isExpandIcon && !isButton) {
      openColumnDetailPanel(task);
    }
  };

  const onTaskUpdate = async (taskDescription: string) => {
    if (editTask) {
      // Match by name, not row position: the table's sort and tag filter
      // reorder rows, so a row index does not point into `pipelineDetails.tasks`.
      // Spread the stored task, not the row: filtered rows carry `children`,
      // which the API rejects on a task.
      const updatedTasks = (pipelineDetails.tasks ?? []).map((task) =>
        task.name === editTask.name
          ? { ...task, description: taskDescription }
          : task
      );

      const updatedPipeline = { ...pipelineDetails, tasks: updatedTasks };
      await onUpdate(updatedPipeline);
      setEditTask(undefined);
    } else {
      setEditTask(undefined);
    }
  };

  const handleTableTagSelection = async (
    selectedTags: EntityTags[],
    editColumnTag: Task
  ) => {
    const prevTags = editColumnTag.tags?.filter((tag) =>
      selectedTags.some((selectedTag) => selectedTag.tagFQN === tag.tagFQN)
    );

    const newTags = createTagObject(
      selectedTags.filter(
        (selectedTag) =>
          !editColumnTag.tags?.some((tag) => tag.tagFQN === selectedTag.tagFQN)
      )
    );

    const updatedTasks: Task[] = (pipelineDetails.tasks ?? []).map((task) =>
      task.name === editColumnTag.name
        ? { ...task, tags: [...(prevTags as TagLabel[]), ...newTags] }
        : task
    );

    const updatedPipeline = { ...pipelineDetails, tasks: updatedTasks };
    await onUpdate(updatedPipeline);
  };

  const taskColumns: ColumnsType<Task> = useMemo(
    () => [
      {
        key: TABLE_COLUMNS_KEYS.NAME,
        dataIndex: TABLE_COLUMNS_KEYS.NAME,
        title: t('label.name'),
        width: 220,
        fixed: 'left',
        className: 'cursor-pointer',
        sorter: true,
        sortOrder: nameColumnSortOrder,
        onCell: (record: Task) => ({
          onClick: (event) =>
            !getSafeHttpUrl(record.sourceUrl) && handleTaskClick(record, event),
          'data-testid': 'column-name-cell',
        }),
        render: (_, record) => {
          const sourceUrl = getSafeHttpUrl(record.sourceUrl);

          return sourceUrl ? (
            <Link
              className="flex items-center gap-2"
              rel="noopener noreferrer"
              target="_blank"
              to={sourceUrl}>
              <div className="d-flex items-center">
                <span className="break-all">
                  {renderHighlightedText(
                    highlightSearchText(getEntityName(record), searchText)
                  )}
                </span>

                <LinkExternal01 className="tw:ml-2 tw:shrink-0" size={14} />
              </div>
            </Link>
          ) : (
            <span className="text-link-color">
              {renderHighlightedText(
                highlightSearchText(getEntityName(record), searchText)
              )}
            </span>
          );
        },
      },
      {
        key: TABLE_COLUMNS_KEYS.TASK_TYPE,
        dataIndex: TABLE_COLUMNS_KEYS.TASK_TYPE,
        width: 180,
        title: t('label.type'),
        render: (text) => (
          <Typography className="tw:text-primary">
            {text || NO_DATA_PLACEHOLDER}
          </Typography>
        ),
      },
      {
        key: TABLE_COLUMNS_KEYS.DESCRIPTION,
        dataIndex: TABLE_COLUMNS_KEYS.DESCRIPTION,
        width: 350,
        title: t('label.description'),
        render: (_, record, index) => (
          <TableDescription
            columnData={{
              fqn: record.fullyQualifiedName ?? '',
              field: highlightSearchText(record.description, searchText),
            }}
            entityFqn={pipelineFQN}
            entityType={EntityType.PIPELINE}
            hasEditPermission={editDescriptionPermission}
            index={index}
            isReadOnly={deleted}
            onClick={() => setEditTask(record)}
          />
        ),
      },
      ...ownerTableObject<Task>(),
      {
        title: t('label.tag-plural'),
        dataIndex: TABLE_COLUMNS_KEYS.TAGS,
        key: TABLE_COLUMNS_KEYS.TAGS,
        width: 300,
        filterIcon: columnFilterIcon,
        render: (tags, record, index) => (
          <TableTags<Task>
            entityFqn={pipelineFQN}
            entityType={EntityType.PIPELINE}
            handleTagSelection={handleTableTagSelection}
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
        filteredValue: tagFilterState[TABLE_COLUMNS_KEYS.TAGS] ?? null,
      },
      {
        title: t('label.glossary-term-plural'),
        dataIndex: TABLE_COLUMNS_KEYS.TAGS,
        key: TABLE_COLUMNS_KEYS.GLOSSARY,
        width: 300,
        filterIcon: columnFilterIcon,
        filters: tagFilter.Glossary,
        filterDropdown: ColumnFilter,
        filteredValue: tagFilterState[TABLE_COLUMNS_KEYS.GLOSSARY] ?? null,
        render: (tags, record, index) => (
          <TableTags<Task>
            entityFqn={pipelineFQN}
            entityType={EntityType.PIPELINE}
            handleTagSelection={handleTableTagSelection}
            hasTagEditAccess={editGlossaryTermsPermission}
            index={index}
            isReadOnly={deleted}
            record={record}
            tags={tags}
            type={TagSource.Glossary}
          />
        ),
      },
    ],
    [
      deleted,
      editTask,
      editTagsPermission,
      editGlossaryTermsPermission,
      handleTableTagSelection,
      editDescriptionPermission,
      searchText,
      tagFilterState,
      nameColumnSortOrder,
    ]
  );

  return (
    <div>
      <ButtonGroup
        disallowEmptySelection
        className={`${SEGMENT_TOGGLE_GROUP_CLASS} m-b-md`}
        data-testid="pipeline-task-switch"
        selectedKeys={[activeTab]}
        size="sm"
        onSelectionChange={(keys) => {
          const selected = [...keys][0];
          if (selected) {
            setActiveTab(selected as PIPELINE_TASK_TABS);
          }
        }}>
        {Object.values(PIPELINE_TASK_TABS).map((tab) => (
          <ButtonGroupItem
            className={SEGMENT_TOGGLE_ITEM_CLASS}
            id={tab}
            key={tab}>
            {tab}
          </ButtonGroupItem>
        ))}
      </ButtonGroup>

      {activeTab === PIPELINE_TASK_TABS.LIST_VIEW ? (
        <Table
          className="align-table-filter-left"
          columns={taskColumns}
          customPaginationProps={{
            currentPage,
            showPagination,
            isNumberBased: true,
            pageSize,
            paging,
            pagingHandler: handleTasksPageChange,
            onShowSizeChange: handlePageSizeChange,
          }}
          data-testid="task-table"
          dataSource={tasksInternal}
          defaultVisibleColumns={DEFAULT_PIPELINE_VISIBLE_COLUMNS}
          locale={
            searchText
              ? {
                  emptyText: (
                    <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
                      <NoSearchResultsPlaceholder data-testid="search-error-placeholder" />
                    </div>
                  ),
                }
              : undefined
          }
          pagination={false}
          rowKey="name"
          scroll={{ x: 1200 }}
          searchProps={taskSearchProps}
          size="small"
          staticVisibleColumns={COMMON_STATIC_TABLE_VISIBLE_COLUMNS}
          onChange={(pagination, filters, sorter, extra) =>
            extra.action === 'sort'
              ? handleNameSortChange(pagination, filters, sorter, extra)
              : handleTableChange(pagination, filters)
          }
        />
      ) : (
        tasksDAGView
      )}

      {editTask && (
        <EntityAttachmentProvider
          entityFqn={editTask.fullyQualifiedName}
          entityType={EntityType.PIPELINE}>
          <ModalWithMarkdownEditor
            draftTarget={{
              entityType: EntityType.PIPELINE,
              entityFqn: pipelineFQN,
              fieldFqn: editTask.fullyQualifiedName,
            }}
            header={`${t('label.edit-entity', {
              entity: t('label.task'),
            })}: "${getEntityName(editTask)}"`}
            placeholder={t('label.enter-field-description', {
              field: t('label.task-lowercase'),
            })}
            value={editTask.description ?? ''}
            visible={Boolean(editTask)}
            onCancel={closeEditTaskModal}
            onSave={onTaskUpdate}
          />
        </EntityAttachmentProvider>
      )}
    </div>
  );
};
