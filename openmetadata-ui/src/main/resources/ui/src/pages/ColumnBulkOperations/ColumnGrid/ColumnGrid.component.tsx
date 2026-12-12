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
  Badge,
  Button,
  ButtonUtility,
  Card,
  FeaturedIcon,
  GlossaryTag,
  Input,
  Table,
  Toggle,
  Tooltip,
  Typography,
} from '@openmetadata/ui-core-components';
import {
  ArrowRight,
  ChevronRight,
  Edit01,
  NoFilterFunnel,
  NoSearch,
  PendingChanges,
  Search,
  Table as TableIcon,
  TotalOccurrences,
  TotalUniqueColumn,
  XClose,
} from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import { debounce, isEmpty, isUndefined, some } from 'lodash';
import React, {
  forwardRef,
  useCallback,
  useEffect,
  useImperativeHandle,
  useMemo,
  useRef,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import AsyncSelectList from '../../../components/common/AsyncSelectList/AsyncSelectList';
import { SelectOption } from '../../../components/common/AsyncSelectList/AsyncSelectList.interface';
import { useFormDrawerWithRef } from '../../../components/common/atoms/drawer/useFormDrawer';
import { useFilterSelection } from '../../../components/common/atoms/filters/useFilterSelection';
import {
  CellRenderer,
  ColumnConfig,
} from '../../../components/common/atoms/shared/types';
import NoDataPlaceholder from '../../../components/common/EmptyPlaceholder/NoDataPlaceholder';
import NoFilteredResultsPlaceholder from '../../../components/common/EmptyPlaceholder/NoFilteredResultsPlaceholder';
import NoSearchResultsPlaceholder from '../../../components/common/EmptyPlaceholder/NoSearchResultsPlaceholder';
import GlossaryTermPicker from '../../../components/common/GlossaryTermPicker/GlossaryTermPicker';
import Loader from '../../../components/common/Loader/Loader';
import NextPrevious from '../../../components/common/NextPrevious/NextPrevious';
import RichTextEditor from '../../../components/common/RichTextEditor/RichTextEditor';
import { EditorContentRef } from '../../../components/common/RichTextEditor/RichTextEditor.interface';
import TagsViewer from '../../../components/Tag/TagsViewer/TagsViewer';
import {
  LIST_PAGE_SIZE_OPTIONS,
  SOCKET_EVENTS,
} from '../../../constants/constants';
import { useWebSocketConnector } from '../../../context/WebSocketProvider/WebSocketProvider';
import { EntityTabs, EntityType } from '../../../enums/entity.enum';
import {
  BulkColumnUpdateRequest,
  ColumnUpdate,
} from '../../../generated/api/data/bulkColumnUpdateRequest';
import {
  ColumnChild,
  ColumnGridItem,
  ColumnOccurrenceRef,
  MetadataStatus,
} from '../../../generated/api/data/columnGridResponse';
import { BulkOperationResult } from '../../../generated/type/bulkOperationResult';
import {
  LabelType,
  State,
  TagLabel,
  TagSource,
} from '../../../generated/type/tagLabel';
import { bulkUpdateColumnsAsync } from '../../../rest/columnAPI';
import { formatClientContent } from '../../../utils/BlockEditorPureUtils';
import { getTableFQNFromColumnFQN } from '../../../utils/FqnUtils';
import { getEntityDetailsPath } from '../../../utils/RouterUtils';
import { getSanitizeContent } from '../../../utils/sanitize.utils';
import { stringToDOMElement } from '../../../utils/StringUtils';
import tagClassBase from '../../../utils/TagClassBase';
import { showErrorToast, showSuccessToast } from '../../../utils/ToastUtils';
import { ColumnGridProps, ColumnGridRowData } from './ColumnGrid.interface';
import ColumnGridRow from './components/ColumnGridRow';
import {
  MAX_EARLY_SOCKET_MESSAGES,
  RECENTLY_UPDATED_HIGHLIGHT_DURATION_MS,
  SCROLL_TO_ROW_MAX_RETRIES,
  SCROLL_TO_ROW_RETRY_DELAY_MS,
} from './constants/ColumnGrid.constants';
import { useColumnGridFilters } from './hooks/useColumnGridFilters';
import { useColumnGridListingData } from './hooks/useColumnGridListingData';

const ICON_TRANSITION_CLASS = 'tw:transition-transform';
const ROTATE_90_CLASS = 'tw:rotate-90';

interface BulkAssetsSocketMessage {
  jobId?: string;
  status?: string;
  progress?: number;
  total?: number;
  result?: BulkOperationResult;
}

const TERMINAL_BULK_ASSETS_STATUSES = new Set([
  'COMPLETED',
  'SUCCESS',
  'FAILED',
  'FAILURE',
]);

const isTerminalBulkAssetsMessage = (message: string) => {
  try {
    const { status } = JSON.parse(message) as BulkAssetsSocketMessage;

    return TERMINAL_BULK_ASSETS_STATUSES.has(status?.toUpperCase() ?? '');
  } catch {
    return false;
  }
};

// Drops the oldest progress message so a terminal one is never lost; the
// channel carries every job of the user, so another job can fill the buffer.
const evictOldestEarlyMessage = (messages: string[]) => {
  const progressIndex = messages.findIndex(
    (message) => !isTerminalBulkAssetsMessage(message)
  );
  messages.splice(Math.max(progressIndex, 0), 1);
};

interface ColumnEditFormHandle {
  getDisplayName: () => string;
  getDescription: () => string | undefined;
}

interface ColumnEditFormProps {
  drawerKey: string;
  selectedCount: number;
  firstRow: ColumnGridRowData | undefined;
  selectedRowsData: ColumnGridRowData[];
  allRows: ColumnGridRowData[];
  editorRef: React.RefObject<EditorContentRef>;
  getTagDisplayLabel: (tag: TagLabel) => string;
  onDescriptionChange: (description: string, preview: string) => void;
  onDisplayNameSync: (value: string) => void;
  onTagsUpdate: (rowId: string, tags: TagLabel[]) => void;
}

const COLUMN_GRID_API_ENTITY_TYPE_MAP: Readonly<Record<string, EntityType>> = {
  dashboarddatamodel: EntityType.DASHBOARD_DATA_MODEL,
  table: EntityType.TABLE,
  topic: EntityType.TOPIC,
  container: EntityType.CONTAINER,
  searchindex: EntityType.SEARCH_INDEX,
};

const COLUMN_GRID_COLUMN_LINK_TAB_MAP: Readonly<Record<string, EntityTabs>> = {
  dashboarddatamodel: EntityTabs.MODEL,
  table: EntityTabs.SCHEMA,
  topic: EntityTabs.SCHEMA,
  container: EntityTabs.SCHEMA,
  searchindex: EntityTabs.FIELDS,
};

const resolveColumnGridEntityType = (entityTypeFromApi: string): EntityType => {
  const key = entityTypeFromApi.toLowerCase();

  return COLUMN_GRID_API_ENTITY_TYPE_MAP[key] ?? (key as EntityType);
};

const getColumnLinkTabForEntityType = (
  entityTypeFromApi: string
): EntityTabs => {
  const key = entityTypeFromApi.toLowerCase();

  return COLUMN_GRID_COLUMN_LINK_TAB_MAP[key] ?? EntityTabs.SCHEMA;
};

const EDITED_ROW_KEYS: ReadonlyArray<
  'editedDisplayName' | 'editedDescription' | 'editedTags'
> = ['editedDisplayName', 'editedDescription', 'editedTags'];

const EDIT_FIELD_TO_ROW_KEY: Record<
  'displayName' | 'description' | 'tags',
  'editedDisplayName' | 'editedDescription' | 'editedTags'
> = {
  displayName: 'editedDisplayName',
  description: 'editedDescription',
  tags: 'editedTags',
};

const TABLE_LAYOUT_CLASSES =
  'tw:table-fixed tw:w-full [&_th]:tw:overflow-hidden [&_td]:tw:overflow-hidden';

const COLUMN_WIDTH_PERCENT: Record<string, string> = {
  columnName: '22%',
  path: '16%',
  description: '16%',
  dataType: '12%',
  tags: '18%',
  glossaryTerms: '18%',
};

const EmptyCellContent = () => (
  <Typography as="span" className="tw:text-tertiary">
    --
  </Typography>
);

const COLUMN_GRID_TAG_BADGES_MAX_VISIBLE = 2;

const COLUMN_GRID_GLOSSARY_TERMS_BADGES_MAX_VISIBLE = 1;

const COLUMN_NAME_CELL_GRID =
  'tw:grid tw:w-full tw:min-w-0 tw:grid-cols-[2.25rem_minmax(0,1fr)] tw:items-center tw:gap-1 tw:overflow-hidden';

const COLUMN_NAME_CELL_CHEVRON =
  'tw:flex tw:min-w-0 tw:items-center tw:justify-center tw:overflow-hidden';

interface ColumnGridTruncatingTagBadgesProps {
  maxVisible?: number;
  renderBadge: (tag: TagLabel, index: number) => React.ReactNode;
  tags: TagLabel[];
}

const ColumnGridTruncatingTagBadges: React.FC<
  ColumnGridTruncatingTagBadgesProps
> = ({
  maxVisible = COLUMN_GRID_TAG_BADGES_MAX_VISIBLE,
  renderBadge,
  tags,
}) => {
  if (tags.length === 0) {
    return null;
  }

  const limit = Math.max(0, maxVisible);
  const visibleTags = tags.slice(0, limit);
  const remaining = tags.length - visibleTags.length;

  return (
    <div className="tw:flex tw:items-center tw:gap-1.5">
      {visibleTags.map((tag: TagLabel, index: number) => {
        const fullLabel = tag.name || tag.tagFQN.split('.').pop() || '';

        return (
          <Tooltip key={tag.tagFQN} title={fullLabel}>
            <div className="tw:min-w-0 tw:flex-1 tw:basis-0 tw:overflow-hidden">
              {renderBadge(tag, index)}
            </div>
          </Tooltip>
        );
      })}
      {remaining > 0 && <Typography as="span">+{remaining}</Typography>}
    </div>
  );
};

const hasEditedValues = (r: ColumnGridRowData): boolean =>
  some(EDITED_ROW_KEYS, (key) => !isUndefined(r[key]));

const isGroupParentRow = (row: ColumnGridRowData): boolean =>
  (row.isGroup || row.occurrenceCount > 1) && !row.parentId;

const isRepeatedNameGroup = (row: ColumnGridRowData): boolean =>
  Boolean(row.isGroup && (row.occurrenceCount ?? 0) > 1);

const addRowTree = (
  rowId: string,
  descendantIds: (id: string) => string[],
  into: Set<string>
) => {
  for (const id of descendantIds(rowId)) {
    into.add(id);
  }
};

// Header select-all only sees rows already built. A repeated name is one group
// row until it is expanded, so the same occurrence ids the group checkbox adds
// have to be selected here or the drawer count drops that name.
const applyColumnSelectAll = (
  entities: ColumnGridRowData[],
  descendantIds: (rowId: string) => string[],
  occurrenceIds: (groupId: string) => string[],
  setExpandedRows: React.Dispatch<React.SetStateAction<Set<string>>>,
  setSelectedEntities: (ids: string[]) => void
) => {
  const selectedIds = new Set<string>();
  const groupIds: string[] = [];

  for (const entity of entities) {
    addRowTree(entity.id, descendantIds, selectedIds);
    if (!isRepeatedNameGroup(entity)) {
      continue;
    }
    groupIds.push(entity.id);
    for (const childId of occurrenceIds(entity.id)) {
      addRowTree(childId, descendantIds, selectedIds);
    }
  }

  if (groupIds.length > 0) {
    setExpandedRows((prev) => {
      const next = new Set(prev);

      for (const id of groupIds) {
        next.add(id);
      }

      return next;
    });
  }

  setSelectedEntities(Array.from(selectedIds));
};

const getDescriptionPreview = (description?: string): string => {
  if (!description) {
    return '';
  }

  return (
    stringToDOMElement(getSanitizeContent(formatClientContent(description)))
      .textContent ?? ''
  ).slice(0, 100);
};

interface ColumnOccurrenceTarget {
  columnFQN: string;
  entityType: string;
}

const getOccurrenceKey = (occurrence: ColumnOccurrenceTarget): string =>
  occurrence.columnFQN;

const extractRowOccurrences = (
  row: ColumnGridRowData
): ColumnOccurrenceTarget[] => {
  const occurrences: ColumnOccurrenceTarget[] = [];

  if (row.occurrence) {
    occurrences.push({
      columnFQN: row.occurrence.columnFQN,
      entityType: row.occurrence.entityType,
    });
  } else if (row.occurrenceRef) {
    occurrences.push({
      columnFQN: row.occurrenceRef.columnFQN,
      entityType: row.occurrenceRef.entityType,
    });
  } else if (row.group?.occurrences && row.group.occurrences.length > 0) {
    occurrences.push(...row.group.occurrences);
  } else if (row.gridItem && row.gridItem.groups.length > 0) {
    for (const group of row.gridItem.groups) {
      if (group.occurrences && group.occurrences.length > 0) {
        occurrences.push(...group.occurrences);
      }
    }
  }

  return occurrences;
};

const ColumnEditForm = forwardRef<ColumnEditFormHandle, ColumnEditFormProps>(
  (
    {
      drawerKey,
      selectedCount,
      firstRow,
      selectedRowsData,
      allRows,
      editorRef,
      getTagDisplayLabel,
      onDescriptionChange,
      onDisplayNameSync,
      onTagsUpdate,
    },
    ref
  ) => {
    const { t } = useTranslation();

    const initialDisplayName =
      firstRow?.editedDisplayName ?? firstRow?.displayName ?? '';
    const [localDisplayName, setLocalDisplayName] =
      useState(initialDisplayName);
    const hasDescriptionEditedRef = useRef(false);

    useImperativeHandle(
      ref,
      () => ({
        getDisplayName: () => localDisplayName,
        getDescription: () =>
          hasDescriptionEditedRef.current
            ? editorRef.current?.getEditorContent()
            : undefined,
      }),
      [editorRef, localDisplayName]
    );

    const currentDescription =
      selectedCount === 1
        ? firstRow?.editedDescription ?? firstRow?.description ?? ''
        : '';

    const currentTags =
      selectedCount === 1 ? firstRow?.editedTags ?? firstRow?.tags ?? [] : [];

    const classificationTagOptions: SelectOption[] = currentTags
      .filter((tag: TagLabel) => tag.source !== TagSource.Glossary)
      .map((tag: TagLabel) => {
        const displayLabel = getTagDisplayLabel(tag);

        return {
          label: displayLabel,
          value: tag.tagFQN ?? '',
          data: {
            ...tag,
            displayName: tag.displayName || displayLabel,
            name: tag.name || displayLabel,
          },
        };
      });

    // Local, not derived from `currentTags`: with several rows selected that is
    // always empty, so a controlled picker would drop every pick.
    const [glossaryTermValue, setGlossaryTermValue] = useState<TagLabel[]>(() =>
      currentTags.filter((tag: TagLabel) => tag.source === TagSource.Glossary)
    );

    return (
      <div
        className="tw:flex tw:flex-col tw:gap-6"
        data-testid="drawer-content">
        <div className="tw:flex tw:flex-col tw:gap-1">
          <Typography
            as="label"
            className="tw:text-sm tw:font-semibold tw:text-secondary">
            {t('label.column-name')}
          </Typography>
          <Input
            isDisabled
            data-testid="column-name-input"
            size="sm"
            value={
              selectedCount === 1
                ? firstRow?.columnName
                : `${selectedCount} ${t('label.column-lowercase-plural')} ${t(
                    'label.selected-lowercase'
                  )}`
            }
          />
        </div>

        <div className="tw:flex tw:flex-col tw:gap-1">
          <Typography
            as="label"
            className="tw:text-sm tw:font-semibold tw:text-secondary">
            {t('label.display-name')}
          </Typography>
          <Input
            data-testid="display-name-input"
            placeholder={t('label.display-name')}
            size="sm"
            value={localDisplayName}
            onChange={(value) => {
              setLocalDisplayName(value);
              onDisplayNameSync(value);
            }}
          />
        </div>

        <div
          className="tw:flex tw:flex-col tw:gap-1"
          data-testid="description-field">
          <Typography
            as="label"
            className="tw:text-sm tw:font-semibold tw:text-secondary">
            {t('label.description')}
          </Typography>
          <RichTextEditor
            initialValue={currentDescription}
            key={`description-${drawerKey}`}
            placeHolder={t('label.add-entity', {
              entity: t('label.description'),
            })}
            ref={editorRef}
            onTextChange={() => {
              hasDescriptionEditedRef.current = true;
              const content = editorRef.current?.getEditorContent() ?? '';
              onDescriptionChange(content, getDescriptionPreview(content));
            }}
          />
        </div>

        <div className="tw:flex tw:flex-col tw:gap-1" data-testid="tags-field">
          <Typography
            as="label"
            className="tw:text-sm tw:font-semibold tw:text-secondary">
            {t('label.tag-plural')}
          </Typography>
          <AsyncSelectList
            // eslint-disable-next-line jsx-a11y/no-autofocus -- explicitly disabling select autofocus
            autoFocus={false}
            fetchOptions={tagClassBase.getTags}
            getPopupContainer={(triggerNode) => triggerNode.parentElement}
            initialOptions={classificationTagOptions}
            key={`tags-${drawerKey}`}
            mode="multiple"
            placeholder={t('label.select-tags')}
            onChange={(selectedTags) => {
              const options = (
                Array.isArray(selectedTags) ? selectedTags : [selectedTags]
              ) as SelectOption[];
              const newTags: TagLabel[] = options
                .filter((option: SelectOption) => option.data)
                .map((option: SelectOption) => {
                  const tagData = option.data as {
                    fullyQualifiedName?: string;
                    name?: string;
                    displayName?: string;
                    description?: string;
                  };

                  return {
                    tagFQN: tagData.fullyQualifiedName ?? option.value,
                    source: TagSource.Classification,
                    labelType: LabelType.Manual,
                    state: State.Confirmed,
                    name: tagData.name,
                    displayName: tagData.displayName,
                    description: tagData.description,
                  };
                });
              selectedRowsData.forEach((selectedRow) => {
                const rowId = selectedRow.id;
                const foundRow = allRows.find(
                  (r: ColumnGridRowData) => r.id === rowId
                );
                if (foundRow) {
                  const existingTags =
                    foundRow.editedTags ?? foundRow.tags ?? [];
                  const glossaryTerms = existingTags.filter(
                    (tag: TagLabel) => tag.source === TagSource.Glossary
                  );
                  onTagsUpdate(rowId, [...newTags, ...glossaryTerms]);
                }
              });
            }}
          />
        </div>

        <div
          className="tw:flex tw:flex-col tw:gap-1"
          data-testid="glossary-terms-field">
          <Typography
            as="label"
            className="tw:text-sm tw:font-semibold tw:text-secondary">
            {t('label.glossary-term-plural')}
          </Typography>
          <GlossaryTermPicker
            data-testid="glossary-terms-picker"
            key={`glossaryTerms-${drawerKey}`}
            placeholder={t('label.select-tags')}
            value={glossaryTermValue}
            onChange={(selectedTerms) => {
              const newTerms: TagLabel[] = selectedTerms.map((term) => ({
                ...term,
                labelType: term.labelType ?? LabelType.Manual,
                state: term.state ?? State.Confirmed,
              }));
              setGlossaryTermValue(newTerms);
              selectedRowsData.forEach((selectedRow) => {
                const rowId = selectedRow.id;
                const foundRow = allRows.find(
                  (r: ColumnGridRowData) => r.id === rowId
                );
                if (foundRow) {
                  const existingTags =
                    foundRow.editedTags ?? foundRow.tags ?? [];
                  const classificationTags = existingTags.filter(
                    (tag: TagLabel) => tag.source !== TagSource.Glossary
                  );
                  onTagsUpdate(rowId, [...classificationTags, ...newTerms]);
                }
              });
            }}
          />
        </div>
      </div>
    );
  }
);

ColumnEditForm.displayName = 'ColumnEditForm';

interface ColumnGridSelectionActionsProps {
  hasSelection: boolean;
  isUpdating: boolean;
  onCancelSelection: () => void;
  onOpenDrawer: () => void;
  onViewSelectedOnlyChange: (checked: boolean) => void;
  selectedCount: number;
  t: ReturnType<typeof useTranslation>['t'];
  viewSelectedOnly: boolean;
}

// Extracted so the "view selected" toggle + edit/cancel buttons no longer add
// to ColumnGrid's own cyclomatic complexity.
const ColumnGridSelectionActions = ({
  hasSelection,
  isUpdating,
  onCancelSelection,
  onOpenDrawer,
  onViewSelectedOnlyChange,
  selectedCount,
  t,
  viewSelectedOnly,
}: ColumnGridSelectionActionsProps) => (
  <div className="tw:flex tw:items-center tw:shrink-0 tw:gap-1 tw:ml-auto">
    {hasSelection && (
      <>
        <Typography
          as="span"
          className="tw:text-sm tw:text-primary tw:whitespace-nowrap">
          {t('label.view-selected')} ({selectedCount})
        </Typography>
        <Toggle
          isSelected={viewSelectedOnly}
          size="sm"
          onChange={(checked: boolean) => onViewSelectedOnlyChange(!!checked)}
        />
      </>
    )}
    {hasSelection ? (
      <>
        <Button
          className="tw:ml-2.5"
          color="primary"
          data-testid="edit-button"
          iconLeading={Edit01}
          isDisabled={isUpdating}
          size="sm"
          onPress={onOpenDrawer}>
          {t('label.edit')}
        </Button>
        <ButtonUtility
          data-testid="cancel-selection-button"
          icon={XClose}
          size="lg"
          tooltip={t('label.cancel')}
          onClick={onCancelSelection}
        />
      </>
    ) : (
      <Button
        isDisabled
        className="tw:text-tertiary"
        color="tertiary"
        data-testid="edit-button-disabled"
        iconLeading={Edit01}
        size="sm"
        onPress={onOpenDrawer}>
        {t('label.edit')}
      </Button>
    )}
  </div>
);

const ColumnGrid: React.FC<ColumnGridProps> = ({
  filters: externalFilters,
}) => {
  const { t } = useTranslation();
  const { socket } = useWebSocketConnector();
  const [isUpdating, setIsUpdating] = useState(false);
  const [viewSelectedOnly, setViewSelectedOnly] = useState(false);
  const [recentlyUpdatedRowIds, setRecentlyUpdatedRowIds] = useState<
    Set<string>
  >(new Set());
  const [pendingRefetchRowIds, setPendingRefetchRowIds] = useState<Set<string>>(
    new Set()
  );
  // Rows a column-name click opened the drawer for; null means the drawer edits the checked rows.
  const [drawerRowIds, setDrawerRowIds] = useState<Set<string> | null>(null);
  const [bulkUpdateProgress, setBulkUpdateProgress] = useState<{
    processed: number;
    total: number;
  } | null>(null);
  const editorRef = React.useRef<EditorContentRef>(null);
  const columnEditFormRef = useRef<ColumnEditFormHandle | null>(null);
  const activeJobIdRef = useRef<string | null>(null);
  // The server starts the job before answering the POST, so a small job can
  // finish over the socket before the jobId is known; hold those messages.
  // ADR:2026-10-16-column-bulk-update-buffers-socket-messages-until-its-job-id-is-known
  const earlySocketMessagesRef = useRef<string[] | null>(null);
  const bulkAssetsNotificationRef = useRef<(message: string) => void>(() => {});
  const lastBulkUpdateCountRef = useRef<number>(0);
  const pendingHighlightRowIdsRef = useRef<Set<string>>(new Set());
  const closeDrawerRef = useRef<() => void>(() => {});
  const openDrawerForRowRef = useRef<(row: ColumnGridRowData) => void>(
    () => {}
  );
  const scrollToRowIdRef = useRef<string | null>(null);
  const expandedRowsRef = useRef<Set<string>>(new Set());
  const expandedStructRowsRef = useRef<Set<string>>(new Set());

  // Helper function to build path from occurrence
  const buildPath = (occurrence: ColumnOccurrenceRef): string => {
    const parts: string[] = [];
    if (occurrence.serviceName) {
      parts.push(occurrence.serviceName);
    }
    if (occurrence.databaseName) {
      parts.push(occurrence.databaseName);
    }
    if (occurrence.schemaName) {
      parts.push(occurrence.schemaName);
    }

    return parts.join(' / ');
  };

  // Helper function to get unique paths from occurrences
  const getUniquePaths = (
    occurrences: ColumnOccurrenceRef[]
  ): { primary: string; additionalCount: number } => {
    const paths = new Set<string>();
    occurrences.forEach((occ) => {
      const path = buildPath(occ);
      if (path) {
        paths.add(path);
      }
    });
    const pathArray = Array.from(paths);

    return {
      primary: pathArray[0] || '',
      additionalCount: Math.max(0, pathArray.length - 1),
    };
  };

  const getMetadataStatusClassName = (status: MetadataStatus): string => {
    const map: Record<MetadataStatus, string> = {
      [MetadataStatus.Missing]: 'tw:text-quaternary tw:font-medium',
      [MetadataStatus.Incomplete]: 'tw:text-warning-primary tw:font-medium',
      [MetadataStatus.Inconsistent]: 'tw:text-error-primary tw:font-medium',
      [MetadataStatus.Complete]: 'tw:text-success-primary tw:font-medium',
    };

    return map[status] ?? map[MetadataStatus.Missing];
  };

  const getMetadataStatusLabel = (
    status: MetadataStatus,
    t: (key: string) => string
  ): string => {
    const keyMap: Record<MetadataStatus, string> = {
      [MetadataStatus.Missing]: 'label.missing',
      [MetadataStatus.Incomplete]: 'label.incomplete',
      [MetadataStatus.Inconsistent]: 'label.inconsistent',
      [MetadataStatus.Complete]: 'label.complete',
    };

    return t(keyMap[status] ?? keyMap[MetadataStatus.Missing]);
  };

  // Calculate metadata coverage - checks for description AND tags
  // "Full Coverage" = has both description AND tags
  // "Partial Coverage" = has either description OR tags
  // "Missing" = has neither description nor tags
  const calculateCoverage = (
    item: ColumnGridItem
  ): { covered: number; total: number; hasAnyMetadata: boolean } => {
    let covered = 0;
    let total = 0;
    let hasAnyMetadata = false;

    for (const group of item.groups) {
      const groupCount = group.occurrences.length;
      total += groupCount;
      const hasDescription = !!(group.description && group.description.trim());
      const hasTags = !!(group.tags && group.tags.length > 0);

      // Track if any group has metadata
      if (hasDescription || hasTags) {
        hasAnyMetadata = true;
      }

      // "Covered" means has BOTH description AND tags
      if (hasDescription && hasTags) {
        covered += groupCount;
      }
    }

    return { covered, total, hasAnyMetadata };
  };

  // Aggregate tags from all groups for parent rows
  const aggregateTags = (item: ColumnGridItem): TagLabel[] => {
    const tagMap = new Map<string, TagLabel>();
    for (const group of item.groups) {
      if (group.tags) {
        for (const tag of group.tags) {
          if (!tagMap.has(tag.tagFQN)) {
            tagMap.set(tag.tagFQN, tag);
          }
        }
      }
    }

    return Array.from(tagMap.values());
  };

  // Create rows for STRUCT children recursively
  const createStructChildRows = (
    children: ColumnChild[],
    parentRowId: string,
    nestingLevel: number,
    expandedStructRows: Set<string>
  ): ColumnGridRowData[] => {
    const rows: ColumnGridRowData[] = [];
    for (const child of children) {
      const childId = `${parentRowId}-struct-${child.name}`;
      const isStructExpanded = expandedStructRows.has(childId);
      const hasChildren = child.children && child.children.length > 0;

      const childRow: ColumnGridRowData = {
        id: childId,
        columnName: child.name || '',
        displayName: child.displayName,
        description: child.description,
        descriptionPreview: getDescriptionPreview(child.description),
        dataType: child.dataType,
        tags: child.tags,
        occurrenceCount: 1,
        hasVariations: false,
        isGroup: false,
        isStructChild: true,
        structParentId: parentRowId,
        nestingLevel,
        children: child.children,
        isExpanded: isStructExpanded,
      };
      rows.push(childRow);

      // Recursively add nested children if expanded
      if (isStructExpanded && hasChildren && child.children) {
        rows.push(
          ...createStructChildRows(
            child.children,
            childId,
            nestingLevel + 1,
            expandedStructRows
          )
        );
      }
    }

    return rows;
  };

  // Helper functions for transform

  type PathInfo = { primary: string; additionalCount: number };
  type CoverageInfo = {
    covered: number;
    total: number;
    hasAnyMetadata: boolean;
  };

  // One row-building helper per branch of the original switch so each stays
  // well under the complexity threshold on its own.
  const buildVariationRows = (
    item: ColumnGridItem,
    expandedRows: Set<string>,
    expandedStructRows: Set<string>,
    allOccurrences: ColumnOccurrenceRef[],
    pathInfo: PathInfo,
    coverage: CoverageInfo
  ): ColumnGridRowData[] => {
    const rows: ColumnGridRowData[] = [];
    const isExpanded = expandedRows.has(item.columnName);
    const aggregatedTags = aggregateTags(item);
    const parentRow: ColumnGridRowData = {
      id: item.columnName,
      columnName: item.columnName,
      occurrenceCount: allOccurrences.length,
      hasVariations: true,
      isExpanded,
      isGroup: true,
      gridItem: item,
      tags: aggregatedTags,
      path: pathInfo.primary,
      additionalPathsCount: pathInfo.additionalCount,
      coverageCount: coverage.covered,
      totalCount: coverage.total,
      hasCoverage: true,
      hasAnyMetadata: coverage.hasAnyMetadata,
      metadataStatus: item.metadataStatus,
    };
    rows.push(parentRow);

    if (isExpanded) {
      for (const group of item.groups) {
        const hasStructChildren = group.children && group.children.length > 0;
        for (const occurrence of group.occurrences) {
          const occPath = buildPath(occurrence);
          const childRowId = `${item.columnName}-${occurrence.columnFQN}`;
          const isStructExpanded = expandedStructRows.has(childRowId);
          const childRow: ColumnGridRowData = {
            id: childRowId,
            columnName: item.columnName,
            displayName: group.displayName,
            description: group.description,
            descriptionPreview: getDescriptionPreview(group.description),
            dataType: group.dataType,
            tags: group.tags,
            occurrenceCount: 1,
            hasVariations: false,
            groupId: group.groupId,
            isGroup: false,
            parentId: item.columnName,
            group,
            path: occPath,
            additionalPathsCount: 0,
            occurrence,
            occurrenceRef: {
              columnFQN: occurrence.columnFQN,
              entityType: occurrence.entityType,
              entityFQN: occurrence.entityFQN,
            },
            children: group.children,
            isExpanded: isStructExpanded,
          };
          rows.push(childRow);

          if (isStructExpanded && hasStructChildren && group.children) {
            rows.push(
              ...createStructChildRows(
                group.children,
                childRowId,
                1,
                expandedStructRows
              )
            );
          }
        }
      }
    }

    return rows;
  };

  const buildMultiOccurrenceRows = (
    item: ColumnGridItem,
    expandedRows: Set<string>,
    expandedStructRows: Set<string>,
    allOccurrences: ColumnOccurrenceRef[],
    pathInfo: PathInfo,
    coverage: CoverageInfo
  ): ColumnGridRowData[] => {
    const rows: ColumnGridRowData[] = [];
    const isExpanded = expandedRows.has(item.columnName);
    const group = item.groups[0];
    const aggregatedTags = aggregateTags(item);
    const hasStructChildren = group?.children && group.children.length > 0;
    const isStructExpanded = expandedStructRows.has(item.columnName);
    const parentRow: ColumnGridRowData = {
      id: item.columnName,
      columnName: item.columnName,
      displayName: group?.displayName,
      description: group?.description,
      descriptionPreview: getDescriptionPreview(group?.description),
      dataType: group?.dataType,
      tags: aggregatedTags.length > 0 ? aggregatedTags : group?.tags,
      occurrenceCount: allOccurrences.length,
      hasVariations: false,
      isExpanded,
      isGroup: true,
      gridItem: item,
      path: pathInfo.primary,
      additionalPathsCount: pathInfo.additionalCount,
      coverageCount: coverage.covered,
      totalCount: coverage.total,
      hasCoverage: true,
      hasAnyMetadata: coverage.hasAnyMetadata,
      metadataStatus: item.metadataStatus,
      children: group?.children,
    };
    rows.push(parentRow);

    // Add STRUCT children if expanded (for the parent row before occurrence rows)
    if (isStructExpanded && hasStructChildren && group?.children) {
      rows.push(
        ...createStructChildRows(
          group.children,
          item.columnName,
          1,
          expandedStructRows
        )
      );
    }

    if (isExpanded && group) {
      for (const occurrence of group.occurrences) {
        const occPath = buildPath(occurrence);
        const occurrenceRow: ColumnGridRowData = {
          id: `${item.columnName}-${occurrence.columnFQN}`,
          columnName: item.columnName,
          displayName: group.displayName,
          description: group.description,
          descriptionPreview: getDescriptionPreview(group.description),
          dataType: group.dataType,
          tags: group.tags,
          occurrenceCount: 1,
          hasVariations: false,
          isGroup: false,
          parentId: item.columnName,
          group,
          path: occPath,
          additionalPathsCount: 0,
          occurrence,
          occurrenceRef: {
            columnFQN: occurrence.columnFQN,
            entityType: occurrence.entityType,
            entityFQN: occurrence.entityFQN,
          },
          children: group.children,
        };
        rows.push(occurrenceRow);
      }
    }

    return rows;
  };

  const buildSingleOccurrenceRows = (
    item: ColumnGridItem,
    expandedStructRows: Set<string>,
    allOccurrences: ColumnOccurrenceRef[],
    pathInfo: PathInfo,
    coverage: CoverageInfo
  ): ColumnGridRowData[] => {
    const rows: ColumnGridRowData[] = [];
    const group = item.groups[0];
    const hasStructChildren = group?.children && group.children.length > 0;
    const isStructExpanded = expandedStructRows.has(item.columnName);
    const row: ColumnGridRowData = {
      id: item.columnName,
      columnName: item.columnName,
      displayName: group?.displayName,
      description: group?.description,
      descriptionPreview: getDescriptionPreview(group?.description),
      dataType: group?.dataType,
      tags: group?.tags,
      occurrenceCount: allOccurrences.length,
      hasVariations: false,
      isGroup: false,
      gridItem: item,
      group,
      path: pathInfo.primary,
      additionalPathsCount: pathInfo.additionalCount,
      occurrence: allOccurrences[0],
      coverageCount: coverage.covered,
      totalCount: coverage.total,
      hasCoverage: true,
      hasAnyMetadata: coverage.hasAnyMetadata,
      metadataStatus: item.metadataStatus,
      children: group?.children,
      isExpanded: isStructExpanded,
    };
    rows.push(row);

    if (isStructExpanded && hasStructChildren && group?.children) {
      rows.push(
        ...createStructChildRows(
          group.children,
          item.columnName,
          1,
          expandedStructRows
        )
      );
    }

    return rows;
  };

  // Transform function that will be used by the hook
  const transformGridItemsToRows = useCallback(
    (
      items: ColumnGridItem[],
      expandedRows: Set<string>,
      expandedStructRows: Set<string>
    ): ColumnGridRowData[] => {
      const rows: ColumnGridRowData[] = [];

      for (const item of items) {
        const hasMultipleOccurrences = item.totalOccurrences > 1;
        const coverage = calculateCoverage(item);

        const allOccurrences: ColumnOccurrenceRef[] = [];
        item.groups.forEach((g) => allOccurrences.push(...g.occurrences));
        const pathInfo = getUniquePaths(allOccurrences);

        if (item.hasVariations && item.groups.length > 1) {
          rows.push(
            ...buildVariationRows(
              item,
              expandedRows,
              expandedStructRows,
              allOccurrences,
              pathInfo,
              coverage
            )
          );
        } else if (hasMultipleOccurrences) {
          rows.push(
            ...buildMultiOccurrenceRows(
              item,
              expandedRows,
              expandedStructRows,
              allOccurrences,
              pathInfo,
              coverage
            )
          );
        } else {
          rows.push(
            ...buildSingleOccurrenceRows(
              item,
              expandedStructRows,
              allOccurrences,
              pathInfo,
              coverage
            )
          );
        }
      }

      return rows;
    },
    []
  );

  // Define columns inline (similar to DomainListPage pattern)
  const columns: ColumnConfig<ColumnGridRowData>[] = useMemo(
    () => [
      { key: 'columnName', labelKey: 'label.column-name', render: 'custom' },
      { key: 'path', labelKey: 'label.asset', render: 'custom' },
      { key: 'description', labelKey: 'label.description', render: 'custom' },
      { key: 'dataType', labelKey: 'label.data-type', render: 'text' },
      { key: 'tags', labelKey: 'label.tag-plural', render: 'custom' },
      {
        key: 'glossaryTerms',
        labelKey: 'label.glossary-term-plural',
        render: 'custom',
      },
    ],
    []
  );

  // Resolve the occurrence a row's link should point at, trying each
  // fallback source in turn. Extracted so getColumnLink stays under the
  // complexity threshold.
  const resolveRowOccurrence = (
    row: ColumnGridRowData
  ): ColumnOccurrenceRef | null => {
    if (row.occurrence) {
      return row.occurrence;
    }
    if (row.occurrenceRef) {
      return {
        columnFQN: row.occurrenceRef.columnFQN,
        entityType: row.occurrenceRef.entityType,
        entityFQN: row.occurrenceRef.entityFQN,
      } as ColumnOccurrenceRef;
    }
    if (row.group?.occurrences && row.group.occurrences.length > 0) {
      return row.group.occurrences[0];
    }
    if (
      row.gridItem?.groups &&
      row.gridItem.groups.length > 0 &&
      row.gridItem.groups[0].occurrences.length > 0
    ) {
      return row.gridItem.groups[0].occurrences[0];
    }

    return null;
  };

  // Get column link function - defined before use
  const getColumnLink = useCallback((row: ColumnGridRowData) => {
    const occurrence = resolveRowOccurrence(row);

    if (!occurrence || !occurrence.columnFQN) {
      return null;
    }

    const entityType = resolveColumnGridEntityType(occurrence.entityType);
    const tab = getColumnLinkTabForEntityType(occurrence.entityType);

    // Extract table FQN from column FQN
    const tableFQN = getTableFQNFromColumnFQN(occurrence.columnFQN);

    // Extract column name from column FQN (last part after table)
    const columnName = occurrence.columnFQN.split('.').pop() || '';

    // Build path with column name as hash fragment
    const basePath = getEntityDetailsPath(
      entityType,
      tableFQN || occurrence.entityFQN,
      tab
    );

    // Add column name as hash fragment for schema tab navigation
    return columnName
      ? `${basePath}#${encodeURIComponent(columnName)}`
      : basePath;
  }, []);

  // Define render functions with correct CellRenderer signature
  const getEntityLink = useCallback(
    (
      occurrence: ColumnOccurrenceRef
    ): { name: string; link: string } | null => {
      const entityType = resolveColumnGridEntityType(occurrence.entityType);

      const name =
        occurrence.entityDisplayName ||
        occurrence.entityFQN.split('.').pop() ||
        occurrence.entityFQN;
      const link = getEntityDetailsPath(entityType, occurrence.entityFQN);

      return { name, link };
    },
    []
  );

  const renderPathCellAdapter = useCallback(
    (entity: ColumnGridRowData) => {
      if (entity.isGroup) {
        return <EmptyCellContent />;
      }

      if (!entity.occurrence) {
        return <EmptyCellContent />;
      }

      const entityInfo = getEntityLink(entity.occurrence);
      if (!entityInfo) {
        return <EmptyCellContent />;
      }

      return (
        <Button
          className="tw:block tw:min-w-0 tw:truncate"
          color="link-color"
          href={entityInfo.link}>
          {entityInfo.name}
        </Button>
      );
    },
    [getEntityLink]
  );

  // Extracted so the metadata-coverage badge branch no longer adds to
  // renderDescriptionCellAdapter's own cyclomatic complexity.
  const renderCoverageDescriptionCell = (
    entity: ColumnGridRowData,
    translate: ReturnType<typeof useTranslation>['t']
  ) => {
    if (!entity.hasCoverage || !entity.metadataStatus) {
      return null;
    }

    const countText =
      entity.coverageCount !== undefined && entity.totalCount !== undefined
        ? ` (${entity.coverageCount}/${entity.totalCount})`
        : '';

    return (
      <Typography
        as="span"
        className={classNames(
          getMetadataStatusClassName(entity.metadataStatus),
          'tw:w-fit'
        )}>
        {getMetadataStatusLabel(entity.metadataStatus, translate)}
        {countText}
      </Typography>
    );
  };

  const renderDescriptionCellAdapter = useCallback(
    (entity: ColumnGridRowData) => {
      const coverageCell = renderCoverageDescriptionCell(entity, t);

      if (coverageCell) {
        return coverageCell;
      }

      const hasEdit = entity.editedDescription !== undefined;
      const displayValue = hasEdit
        ? entity.editedDescriptionPreview ?? ''
        : entity.descriptionPreview ?? '';

      if (hasEdit) {
        return (
          <div className="tw:flex tw:min-w-0 tw:max-w-full">
            <Badge
              className="tw:shrink tw:truncate"
              color="warning"
              size="sm"
              type="color">
              {displayValue || '-'}
            </Badge>
          </div>
        );
      }

      return (
        <Typography
          as="span"
          className="tw:block tw:max-w-full tw:truncate tw:whitespace-nowrap tw:overflow-hidden tw:min-w-0">
          {displayValue || '-'}
        </Typography>
      );
    },
    []
  );

  const renderTagsCellAdapter = useCallback((entity: ColumnGridRowData) => {
    const currentTags = entity.editedTags ?? entity.tags ?? [];
    const classificationTags = currentTags.filter(
      (tag: TagLabel) => tag.source !== TagSource.Glossary
    );

    if (classificationTags.length === 0) {
      return (
        <Typography as="span" className="tw:text-tertiary">
          -
        </Typography>
      );
    }

    return <TagsViewer sizeCap={1} tags={classificationTags} />;
  }, []);

  const renderGlossaryTermsCellAdapter = useCallback(
    (entity: ColumnGridRowData) => {
      const currentTags = entity.editedTags ?? entity.tags ?? [];
      const glossaryTerms = currentTags.filter(
        (tag: TagLabel) => tag.source === TagSource.Glossary
      );

      if (glossaryTerms.length === 0) {
        return (
          <Typography as="span" className="tw:text-tertiary">
            -
          </Typography>
        );
      }

      return (
        <ColumnGridTruncatingTagBadges
          maxVisible={COLUMN_GRID_GLOSSARY_TERMS_BADGES_MAX_VISIBLE}
          renderBadge={(tag: TagLabel) => (
            <GlossaryTag
              color={tag.style?.color}
              icon={tag.style?.iconURL}
              label={tag.name || tag.tagFQN.split('.').pop() || ''}
            />
          )}
          tags={glossaryTerms}
        />
      );
    },
    []
  );

  // Define initial renderers (columnName will be set up after listing data)
  const initialRenderers: CellRenderer<ColumnGridRowData> = useMemo(
    () => ({
      columnName: () => null, // Will be set up after listing data
      path: renderPathCellAdapter,
      description: renderDescriptionCellAdapter,
      tags: renderTagsCellAdapter,
      glossaryTerms: renderGlossaryTermsCellAdapter,
    }),
    [
      renderPathCellAdapter,
      renderDescriptionCellAdapter,
      renderTagsCellAdapter,
      renderGlossaryTermsCellAdapter,
    ]
  );

  // Set up listing data hook
  const columnGridListing = useColumnGridListingData({
    externalFilters,
    transformGridItemsToRows,
    columns,
    renderers: initialRenderers,
  });

  // One render helper per branch of the original column-name cell switch so
  // each stays well under the complexity threshold.
  const renderGroupColumnNameCell = (
    entity: ColumnGridRowData,
    columnNameButtonClass: string
  ) => {
    const expandHandler = () => {
      const isExpanded = columnGridListing.expandedRows.has(entity.id);
      if (isExpanded) {
        scrollToRowIdRef.current = entity.id;
        columnGridListing.setExpandedRows((prev: Set<string>) => {
          const newSet = new Set(prev);
          newSet.delete(entity.id);

          return newSet;
        });
      } else {
        columnGridListing.setExpandedRows((prev: Set<string>) => {
          const newSet = new Set(prev);
          newSet.add(entity.id);

          return newSet;
        });
      }
    };

    const nameWithCount = `${entity.columnName} (${entity.occurrenceCount})`;
    const isGroupExpanded = columnGridListing.expandedRows.has(entity.id);

    return (
      <div className={COLUMN_NAME_CELL_GRID}>
        <div className={COLUMN_NAME_CELL_CHEVRON}>
          <ButtonUtility
            aria-label={
              isGroupExpanded ? t('label.collapse') : t('label.expand')
            }
            icon={
              <ChevronRight
                data-icon
                className={classNames(
                  ICON_TRANSITION_CLASS,
                  isGroupExpanded && ROTATE_90_CLASS
                )}
              />
            }
            size="xs"
            onClick={expandHandler}
          />
        </div>
        <Button
          className={columnNameButtonClass}
          color="tertiary"
          onPress={() => openDrawerForRowRef.current(entity)}>
          {nameWithCount}
        </Button>
      </div>
    );
  };

  const structExpandHandler = (entity: ColumnGridRowData) => {
    const isExpanded = columnGridListing.expandedStructRows.has(entity.id);
    if (isExpanded) {
      scrollToRowIdRef.current = entity.id;
      columnGridListing.setExpandedStructRows((prev: Set<string>) => {
        const newSet = new Set(prev);
        newSet.delete(entity.id);

        return newSet;
      });
    } else {
      columnGridListing.setExpandedStructRows((prev: Set<string>) => {
        const newSet = new Set(prev);
        newSet.add(entity.id);

        return newSet;
      });
    }
  };

  const renderStructChildColumnNameCell = (
    entity: ColumnGridRowData,
    columnNameButtonClass: string
  ) => {
    const hasChildren = entity.children && entity.children.length > 0;
    const nestedCount = entity.children?.length ?? 0;
    const nameWithCount =
      nestedCount > 0
        ? `${entity.columnName} (${nestedCount})`
        : entity.columnName;

    const isStructExpanded = columnGridListing.expandedStructRows.has(
      entity.id
    );

    return (
      <div className={COLUMN_NAME_CELL_GRID}>
        <div className={COLUMN_NAME_CELL_CHEVRON}>
          {hasChildren ? (
            <ButtonUtility
              aria-label={
                isStructExpanded ? t('label.collapse') : t('label.expand')
              }
              icon={
                <ChevronRight
                  data-icon
                  className={classNames(
                    ICON_TRANSITION_CLASS,
                    isStructExpanded && ROTATE_90_CLASS
                  )}
                />
              }
              size="xs"
              onClick={() => structExpandHandler(entity)}
            />
          ) : null}
        </div>
        <Button
          className={columnNameButtonClass}
          color="tertiary"
          onPress={() => openDrawerForRowRef.current(entity)}>
          {nameWithCount}
        </Button>
      </div>
    );
  };

  const renderOccurrenceColumnNameCell = (
    entity: ColumnGridRowData,
    columnNameButtonClass: string
  ) => {
    const hasStructChildren = entity.children && entity.children.length > 0;
    const nestedCount = entity.children?.length ?? 0;
    const nameWithCount =
      nestedCount > 0
        ? `${entity.columnName} (${nestedCount})`
        : entity.columnName;

    const isOccurrenceExpanded = columnGridListing.expandedStructRows.has(
      entity.id
    );

    return (
      <div className={COLUMN_NAME_CELL_GRID}>
        <div className={COLUMN_NAME_CELL_CHEVRON}>
          {hasStructChildren ? (
            <ButtonUtility
              aria-label={
                isOccurrenceExpanded ? t('label.collapse') : t('label.expand')
              }
              icon={
                <ChevronRight
                  data-icon
                  className={classNames(
                    ICON_TRANSITION_CLASS,
                    isOccurrenceExpanded && ROTATE_90_CLASS
                  )}
                />
              }
              size="xs"
              onClick={() => structExpandHandler(entity)}
            />
          ) : null}
        </div>
        <Button
          className={columnNameButtonClass}
          color="tertiary"
          onPress={() => openDrawerForRowRef.current(entity)}>
          {nameWithCount}
        </Button>
      </div>
    );
  };

  // Update render functions to use listing data state (with correct CellRenderer signature)
  const renderColumnNameCellFinal = useCallback(
    (entity: ColumnGridRowData) => {
      const columnNameButtonClass = classNames(
        'tw:flex tw:flex-1 tw:min-w-0 tw:items-center tw:justify-start tw:overflow-hidden tw:text-start',
        'tw:*:data-text:block tw:*:data-text:min-w-0 tw:*:data-text:w-full tw:*:data-text:truncate'
      );

      if (entity.isGroup && entity.occurrenceCount > 1) {
        return renderGroupColumnNameCell(entity, columnNameButtonClass);
      }

      if (entity.isStructChild) {
        return renderStructChildColumnNameCell(entity, columnNameButtonClass);
      }

      return renderOccurrenceColumnNameCell(entity, columnNameButtonClass);
    },
    [
      columnGridListing.expandedRows,
      columnGridListing.expandedStructRows,
      columnGridListing.setExpandedRows,
      columnGridListing.setExpandedStructRows,
    ]
  );

  // Selection and expansion handled by listing data hook

  const updateRowField = useCallback(
    (
      rowId: string,
      field: 'displayName' | 'description' | 'tags',
      value: string | TagLabel[]
    ) => {
      const fieldName = EDIT_FIELD_TO_ROW_KEY[field];

      columnGridListing.setAllRows((prev: ColumnGridRowData[]) => {
        const updated = prev.map((row: ColumnGridRowData) =>
          row.id === rowId
            ? {
                ...row,
                [fieldName]: value,
                ...(field === 'description'
                  ? {
                      editedDescriptionPreview: getDescriptionPreview(
                        value as string
                      ),
                    }
                  : {}),
              }
            : row
        );

        return updated;
      });
    },
    [columnGridListing]
  );

  // Checkbox rendering now handled directly in TableRow - no separate renderers needed

  const isDrawerRow = useCallback(
    (rowId: string) =>
      drawerRowIds
        ? drawerRowIds.has(rowId)
        : columnGridListing.isSelected(rowId),
    [drawerRowIds, columnGridListing.isSelected]
  );

  const discardPendingEdits = useCallback(() => {
    columnGridListing.setAllRows((prev: ColumnGridRowData[]) =>
      prev.map((r: ColumnGridRowData) => {
        if (isDrawerRow(r.id)) {
          return {
            ...r,
            editedDisplayName: undefined,
            editedDescription: undefined,
            editedDescriptionPreview: undefined,
            editedTags: undefined,
          };
        }

        return r;
      })
    );
    setDrawerRowIds(null);
  }, [columnGridListing, isDrawerRow]);

  const selectedRowsData = useMemo(
    () =>
      columnGridListing.allRows.filter((r: ColumnGridRowData) =>
        columnGridListing.isSelected(r.id)
      ),
    [columnGridListing.allRows, columnGridListing.isSelected]
  );

  const drawerRowsData = useMemo(
    () =>
      drawerRowIds
        ? columnGridListing.allRows.filter((r: ColumnGridRowData) =>
            drawerRowIds.has(r.id)
          )
        : selectedRowsData,
    [drawerRowIds, columnGridListing.allRows, selectedRowsData]
  );

  const selectedGroupRowCount = useMemo(
    () => selectedRowsData.filter(isGroupParentRow).length,
    [selectedRowsData]
  );

  const editedNonGroupCount = useMemo(
    () =>
      drawerRowsData.filter((row) => !row.isGroup && hasEditedValues(row))
        .length,
    [drawerRowsData]
  );

  interface RowChangeFlags {
    effectiveDisplayName: string | undefined;
    hasDescriptionChange: boolean;
    hasDisplayNameChange: boolean;
    shouldSkipRow: boolean;
  }

  // Extracted so the per-row change detection no longer adds to
  // buildColumnUpdatesByKey's own cyclomatic complexity.
  const getRowChangeFlags = (
    row: ColumnGridRowData,
    pendingDisplayName: string | undefined,
    pendingDescription: string | undefined
  ): RowChangeFlags => {
    const effectiveDisplayName = pendingDisplayName ?? row.editedDisplayName;
    const hasDisplayNameChange =
      effectiveDisplayName !== undefined &&
      effectiveDisplayName !== (row.displayName ?? '');
    const hasDescriptionChange = pendingDescription !== undefined;
    const shouldSkipRow =
      !hasDisplayNameChange && !hasDescriptionChange && !row.editedTags;

    return {
      effectiveDisplayName,
      hasDescriptionChange,
      hasDisplayNameChange,
      shouldSkipRow,
    };
  };

  // Extracted so building the per-occurrence update map no longer adds to
  // handleBulkUpdate's own cyclomatic complexity.
  const buildColumnUpdatesByKey = (
    rows: ColumnGridRowData[],
    pendingDisplayName: string | undefined,
    pendingDescription: string | undefined
  ): Map<string, ColumnUpdate> => {
    const columnUpdatesByKey = new Map<string, ColumnUpdate>();

    for (const row of rows) {
      const {
        effectiveDisplayName,
        hasDescriptionChange,
        hasDisplayNameChange,
        shouldSkipRow,
      } = getRowChangeFlags(row, pendingDisplayName, pendingDescription);

      if (shouldSkipRow) {
        continue;
      }

      for (const occurrence of extractRowOccurrences(row)) {
        const key = getOccurrenceKey(occurrence);
        const existing = columnUpdatesByKey.get(key);
        const update: ColumnUpdate = existing ?? {
          columnFQN: occurrence.columnFQN,
          entityType: occurrence.entityType,
        };

        if (hasDisplayNameChange) {
          update.displayName = effectiveDisplayName;
        }
        if (hasDescriptionChange) {
          update.description = pendingDescription;
        }
        if (row.editedTags !== undefined) {
          update.tags = row.editedTags;
        }

        columnUpdatesByKey.set(key, update);
      }
    }

    return columnUpdatesByKey;
  };

  const handleBulkUpdate = useCallback(async () => {
    setIsUpdating(true);

    const pendingDisplayName = columnEditFormRef.current?.getDisplayName();
    const pendingDescription = columnEditFormRef.current?.getDescription();

    try {
      const columnUpdatesByKey = buildColumnUpdatesByKey(
        drawerRowsData,
        pendingDisplayName,
        pendingDescription
      );

      const columnUpdates = Array.from(columnUpdatesByKey.values());

      if (columnUpdates.length === 0) {
        showErrorToast(t('message.no-changes-to-save'));
        setIsUpdating(false);
        setBulkUpdateProgress(null);

        return;
      }

      const cleanedUpdates = columnUpdates.map((update) => ({
        columnFQN: update.columnFQN,
        entityType: update.entityType,
        ...(update.displayName !== undefined && {
          displayName: update.displayName,
        }),
        ...(update.description !== undefined && {
          description: update.description,
        }),
        ...(update.tags !== undefined && {
          tags: update.tags
            .filter((tag) => tag.tagFQN)
            .map((tag) => ({
              tagFQN: tag.tagFQN,
              source: tag.source,
              labelType: tag.labelType,
              state: tag.state,
            })),
        }),
      }));

      const request: BulkColumnUpdateRequest = {
        columnUpdates: cleanedUpdates,
      };

      setBulkUpdateProgress({
        processed: 0,
        total: cleanedUpdates.length,
      });

      earlySocketMessagesRef.current = [];
      const response = await bulkUpdateColumnsAsync(request);

      // Store the jobId to listen for WebSocket notification when job completes
      activeJobIdRef.current = response.jobId;

      const updatedRowIds = new Set(
        drawerRowsData.map((r: ColumnGridRowData) => r.id)
      );
      setPendingRefetchRowIds(updatedRowIds);
      pendingHighlightRowIdsRef.current = updatedRowIds;
      lastBulkUpdateCountRef.current = cleanedUpdates.length;

      closeDrawerRef.current();
      // A column-name edit never touched the checked rows, so they stay checked.
      if (!drawerRowIds) {
        columnGridListing.clearSelection();
      }

      // Clear edited state in both allRows and the editedValuesRef
      // The page will automatically refresh when the WebSocket notification arrives
      columnGridListing.setAllRows((prev: ColumnGridRowData[]) =>
        prev.map((r: ColumnGridRowData) => ({
          ...r,
          editedDisplayName: undefined,
          editedDescription: undefined,
          editedDescriptionPreview: undefined,
          editedTags: undefined,
        }))
      );
      columnGridListing.clearEditedValues();

      const earlyMessages = earlySocketMessagesRef.current ?? [];
      earlySocketMessagesRef.current = null;
      earlyMessages.forEach((message) =>
        bulkAssetsNotificationRef.current(message)
      );
    } catch (error) {
      earlySocketMessagesRef.current = null;
      showErrorToast(t('server.entity-updating-error'));
      setIsUpdating(false);
      setBulkUpdateProgress(null);
    }
  }, [
    drawerRowsData,
    drawerRowIds,
    columnGridListing.clearEditedValues,
    columnGridListing.setAllRows,
    columnGridListing.clearSelection,
    t,
  ]);

  // Extracted so the JSON parse + active-job guard no longer adds to
  // handleBulkAssetsNotification's own cyclomatic complexity.
  const parseActiveBulkAssetsMessage = (
    message: string,
    activeJobId: string | null
  ): BulkAssetsSocketMessage | null => {
    let data: BulkAssetsSocketMessage;
    try {
      data = JSON.parse(message) as BulkAssetsSocketMessage;
    } catch {
      return null;
    }

    if (!data.jobId || data.jobId !== activeJobId) {
      return null;
    }

    return data;
  };

  // Returns true while the update POST is in flight, holding the message
  // until the jobId it belongs to is known.
  const bufferEarlySocketMessage = (message: string) => {
    const earlyMessages = earlySocketMessagesRef.current;
    if (!earlyMessages || activeJobIdRef.current) {
      return false;
    }
    if (earlyMessages.length >= MAX_EARLY_SOCKET_MESSAGES) {
      evictOldestEarlyMessage(earlyMessages);
    }
    earlyMessages.push(message);

    return true;
  };

  const clearBulkUpdateJobState = () => {
    setPendingRefetchRowIds(new Set());
    activeJobIdRef.current = null;
    setIsUpdating(false);
    setBulkUpdateProgress(null);
  };

  // One handler per socket status so each stays well under the complexity
  // threshold, and handleBulkAssetsNotification only dispatches on status.
  const handleBulkUpdateStarted = (data: BulkAssetsSocketMessage) => {
    setIsUpdating(true);
    setBulkUpdateProgress((prev) => {
      const total = Math.max(
        0,
        data.total ?? prev?.total ?? lastBulkUpdateCountRef.current
      );
      if (total === 0) {
        return prev;
      }

      return { processed: 0, total };
    });
  };

  const handleBulkUpdateInProgress = (data: BulkAssetsSocketMessage) => {
    setIsUpdating(true);
    setBulkUpdateProgress((prev) => {
      const incomingProgress = Math.max(0, data.progress ?? 0);
      const total = Math.max(
        incomingProgress,
        data.total ?? prev?.total ?? lastBulkUpdateCountRef.current ?? 0
      );
      if (total === 0) {
        return prev;
      }

      const processed = Math.min(
        total,
        Math.max(incomingProgress, prev?.processed ?? 0)
      );

      return { processed, total };
    });
  };

  const handleBulkUpdateCompleted = async (data: BulkAssetsSocketMessage) => {
    setBulkUpdateProgress((prev) => {
      const resultProcessed = data.result?.numberOfRowsPassed;
      const resultTotal = data.result?.numberOfRowsProcessed;
      const total = Math.max(
        resultProcessed ?? 0,
        resultTotal ?? 0,
        prev?.total ?? lastBulkUpdateCountRef.current
      );
      if (total === 0) {
        return prev;
      }

      const processed = Math.min(total, Math.max(resultProcessed ?? total, 0));

      return { processed, total };
    });

    const preservedExpandedRows = new Set(expandedRowsRef.current);
    const preservedExpandedStructRows = new Set(expandedStructRowsRef.current);

    try {
      await columnGridListing.refetch();
      setPendingRefetchRowIds(new Set());
      setRecentlyUpdatedRowIds(new Set(pendingHighlightRowIdsRef.current));
      clearBulkUpdateJobState();
      const count = lastBulkUpdateCountRef.current;
      if (count > 0) {
        showSuccessToast(
          t('server.bulk-update-initiated', {
            entity: t('label.column-plural'),
            count,
          })
        );
      }

      columnGridListing.setExpandedRows(preservedExpandedRows);
      columnGridListing.setExpandedStructRows(preservedExpandedStructRows);
    } catch {
      showErrorToast(t('server.entity-updating-error'));
      clearBulkUpdateJobState();
    }
  };

  const handleBulkUpdateFailed = () => {
    showErrorToast(t('server.entity-updating-error'));
    clearBulkUpdateJobState();
    pendingHighlightRowIdsRef.current = new Set();
  };

  const handleBulkAssetsNotification = useCallback(
    async (message: string) => {
      if (bufferEarlySocketMessage(message)) {
        return;
      }

      const data = parseActiveBulkAssetsMessage(
        message,
        activeJobIdRef.current
      );

      if (!data) {
        return;
      }

      const status = data.status?.toUpperCase();

      if (status === 'STARTED') {
        handleBulkUpdateStarted(data);

        return;
      }

      if (status === 'IN_PROGRESS' || status === 'RUNNING') {
        handleBulkUpdateInProgress(data);

        return;
      }

      if (status === 'COMPLETED' || status === 'SUCCESS') {
        await handleBulkUpdateCompleted(data);
      } else if (status === 'FAILED' || status === 'FAILURE') {
        handleBulkUpdateFailed();
      }
    },
    [
      columnGridListing.refetch,
      columnGridListing.setExpandedRows,
      columnGridListing.setExpandedStructRows,
      t,
    ]
  );

  useEffect(() => {
    if (!socket) {
      return;
    }
    socket.on(SOCKET_EVENTS.BULK_ASSETS_CHANNEL, handleBulkAssetsNotification);

    return () => {
      socket.off(
        SOCKET_EVENTS.BULK_ASSETS_CHANNEL,
        handleBulkAssetsNotification
      );
    };
  }, [socket, handleBulkAssetsNotification]);

  useEffect(() => {
    expandedRowsRef.current = columnGridListing.expandedRows;
    expandedStructRowsRef.current = columnGridListing.expandedStructRows;
  }, [columnGridListing.expandedRows, columnGridListing.expandedStructRows]);

  const tryScrollToRow = useCallback((selector: string, attempt = 0) => {
    requestAnimationFrame(() => {
      const row = document.querySelector(selector);
      if (row) {
        row.scrollIntoView({ behavior: 'smooth', block: 'nearest' });
      } else if (attempt < SCROLL_TO_ROW_MAX_RETRIES) {
        setTimeout(
          () => tryScrollToRow(selector, attempt + 1),
          SCROLL_TO_ROW_RETRY_DELAY_MS
        );
      }
    });
  }, []);

  useEffect(() => {
    const rowId = scrollToRowIdRef.current;
    if (!rowId) {
      return;
    }
    scrollToRowIdRef.current = null;
    const selector = `[data-row-id="${CSS.escape(rowId)}"]`;
    tryScrollToRow(selector);
  }, [
    columnGridListing.expandedRows,
    columnGridListing.expandedStructRows,
    tryScrollToRow,
  ]);

  // Clear highlighted rows after 1s and collapse their expanded state
  useEffect(() => {
    if (recentlyUpdatedRowIds.size === 0) {
      return;
    }
    const idsToCollapse = new Set(recentlyUpdatedRowIds);
    const collapseUpdatedRows = (prev: Set<string>) => {
      const next = new Set(prev);

      idsToCollapse.forEach((id) => next.delete(id));

      return next;
    };
    const timer = setTimeout(() => {
      setRecentlyUpdatedRowIds(new Set());
      setIsUpdating(false);

      columnGridListing.setExpandedRows(collapseUpdatedRows);
    }, RECENTLY_UPDATED_HIGHLIGHT_DURATION_MS);

    return () => clearTimeout(timer);
  }, [recentlyUpdatedRowIds, columnGridListing.setExpandedRows]);

  // Set up filters
  const { filterSection, defaultFilters } = useColumnGridFilters({
    aggregations: columnGridListing.aggregations || undefined,
    parsedFilters: columnGridListing.parsedFilters,
    onFilterChange: columnGridListing.handleFilterChange,
  });

  // Set up filter selection display
  const { filterSelectionDisplay, handleClearAll } = useFilterSelection({
    urlState: columnGridListing.urlState,
    filterConfigs: defaultFilters,
    parsedFilters: columnGridListing.parsedFilters,
    onFilterChange: columnGridListing.handleFilterChange,
  });

  const [searchInputValue, setSearchInputValue] = useState(
    columnGridListing.urlState.searchQuery ?? ''
  );

  const debouncedSearch = useMemo(
    () => debounce(columnGridListing.handleSearchChange, 300),
    [columnGridListing.handleSearchChange]
  );

  useEffect(() => {
    debouncedSearch.cancel();
    setSearchInputValue(columnGridListing.urlState.searchQuery ?? '');
  }, [columnGridListing.urlState.searchQuery, debouncedSearch]);

  useEffect(() => {
    return () => {
      debouncedSearch.cancel();
    };
  }, [debouncedSearch]);

  const getAllDescendantIds = useCallback(
    (parentId: string): string[] => {
      const allRows = columnGridListing.allRows;
      const result: string[] = [parentId];
      const queue = [parentId];
      while (queue.length > 0) {
        const current = queue.shift() as string;
        const children = allRows.filter(
          (r) => r.structParentId === current || r.parentId === current
        );
        for (const c of children) {
          result.push(c.id);
          queue.push(c.id);
        }
      }

      return result;
    },
    [columnGridListing.allRows]
  );

  const computeChildRowIdsFromGridItem = useCallback(
    (groupId: string): string[] => {
      const parentRow = columnGridListing.allRows.find(
        (row) => row.id === groupId
      );
      if (!parentRow?.gridItem) {
        return [];
      }

      const gridItem = parentRow.gridItem;

      if (gridItem.hasVariations && gridItem.groups.length > 1) {
        return gridItem.groups.flatMap((group) =>
          group.occurrences.map(
            (occ) => `${gridItem.columnName}-${occ.columnFQN}`
          )
        );
      } else if (gridItem.totalOccurrences > 1 && gridItem.groups[0]) {
        return gridItem.groups[0].occurrences.map(
          (occ) => `${gridItem.columnName}-${occ.columnFQN}`
        );
      }

      return [];
    },
    [columnGridListing.allRows]
  );

  // Set up data table with custom row component
  // Filter entities to show only selected ones when viewSelectedOnly is true
  const filteredEntities = useMemo(() => {
    if (viewSelectedOnly) {
      const selectedIds = new Set(columnGridListing.selectedEntities);

      return columnGridListing.entities.filter((entity) =>
        selectedIds.has(entity.id)
      );
    }

    return columnGridListing.entities;
  }, [
    viewSelectedOnly,
    columnGridListing.entities,
    columnGridListing.selectedEntities,
  ]);

  const hasActiveSearch = Boolean(
    columnGridListing.urlState?.searchQuery?.trim()
  );

  const hasActiveFilters = Boolean(
    columnGridListing.urlState?.filters &&
      Object.values(columnGridListing.urlState.filters).some(
        (filterValues: unknown) =>
          Array.isArray(filterValues) && filterValues.length > 0
      )
  );

  const hasActiveFiltersOrSearch = hasActiveSearch || hasActiveFilters;

  const tableColumns = useMemo(
    () => columns.map((c) => ({ id: c.key, labelKey: c.labelKey })),
    [columns]
  );

  const selectedKeys = useMemo(
    () => new Set(columnGridListing.selectedEntities),
    [columnGridListing.selectedEntities]
  );

  const handleTableSelectionChange = useCallback(
    (keys: Set<string> | 'all') => {
      if (keys === 'all') {
        applyColumnSelectAll(
          columnGridListing.entities,
          getAllDescendantIds,
          computeChildRowIdsFromGridItem,
          columnGridListing.setExpandedRows,
          columnGridListing.setSelectedEntities
        );

        return;
      }

      if (keys.size === 0) {
        columnGridListing.clearSelection();

        return;
      }

      const nextKeys = Array.from(keys);
      const previousSelected = new Set(columnGridListing.selectedEntities);
      const finalSelection = new Set<string>();
      const addDescendantsToSelection = (rowId: string) => {
        getAllDescendantIds(rowId).forEach((descId) =>
          finalSelection.add(descId)
        );
      };
      nextKeys.forEach(addDescendantsToSelection);

      previousSelected.forEach((id) => {
        if (keys.has(id)) {
          return;
        }
        getAllDescendantIds(id).forEach((descId) =>
          finalSelection.delete(descId)
        );
      });

      nextKeys.forEach((id) => {
        const entity = columnGridListing.entities.find((e) => e.id === id);
        const isGroupParent =
          entity?.isGroup && (entity.occurrenceCount ?? 0) > 1;

        if (isGroupParent) {
          columnGridListing.setExpandedRows((prev: Set<string>) => {
            const next = new Set(prev);
            next.add(id);

            return next;
          });
          const parentWasNewlySelected = !previousSelected.has(id);
          if (parentWasNewlySelected) {
            const childIds = computeChildRowIdsFromGridItem(id);
            childIds.forEach(addDescendantsToSelection);
          }
        }
      });

      columnGridListing.setSelectedEntities(Array.from(finalSelection));
    },
    [
      columnGridListing.entities,
      columnGridListing.selectedEntities,
      columnGridListing.clearSelection,
      columnGridListing.setExpandedRows,
      columnGridListing.setSelectedEntities,
      computeChildRowIdsFromGridItem,
      getAllDescendantIds,
    ]
  );

  // Loader is an overlay, not a row: a fixed-`colSpan` row breaks react-aria's cell count.
  const dataTable = useMemo(
    () => (
      <div
        aria-busy={columnGridListing.loading}
        className={classNames('tw:relative', {
          // With no rows the table is only its header, so reserve room for the spinner.
          'tw:min-h-40': columnGridListing.loading && isEmpty(filteredEntities),
        })}>
        {columnGridListing.loading && (
          <div
            className="tw:absolute tw:inset-0 tw:z-10 tw:flex tw:items-center tw:justify-center tw:bg-primary/60"
            data-testid="column-grid-loader">
            <Loader />
          </div>
        )}
        <Table
          aria-label={t('label.column-bulk-operations')}
          className={TABLE_LAYOUT_CLASSES}
          data-testid="table-view-container"
          selectedKeys={selectedKeys}
          selectionMode="multiple"
          onSelectionChange={(keys) => {
            if (keys === 'all') {
              handleTableSelectionChange('all');
            } else {
              handleTableSelectionChange(keys as Set<string>);
            }
          }}>
          <Table.Header className="tw:bg-transparent" columns={tableColumns}>
            {(column) => (
              <Table.Head
                id={column.id}
                isRowHeader={column.id === 'columnName'}
                key={column.id}
                label={t((column as { labelKey: string }).labelKey)}
                style={{ width: COLUMN_WIDTH_PERCENT[column.id] }}
              />
            )}
          </Table.Header>
          <Table.Body items={filteredEntities}>
            {(entity) => {
              const isChildRow = Boolean(
                entity.parentId || entity.isStructChild
              );
              const isParentExpanded =
                columnGridListing.expandedRows.has(entity.id) ||
                columnGridListing.expandedStructRows.has(entity.id);

              return (
                <ColumnGridRow
                  columnWidthPercent={COLUMN_WIDTH_PERCENT}
                  entity={entity}
                  isPendingRefetch={pendingRefetchRowIds.has(entity.id)}
                  isRecentlyUpdated={recentlyUpdatedRowIds.has(entity.id)}
                  isSelected={columnGridListing.isSelected(entity.id)}
                  key={entity.id}
                  renderColumnNameCell={renderColumnNameCellFinal}
                  renderDescriptionCell={renderDescriptionCellAdapter}
                  renderGlossaryTermsCell={renderGlossaryTermsCellAdapter}
                  renderPathCell={renderPathCellAdapter}
                  renderTagsCell={renderTagsCellAdapter}
                  showParentChildColors={isChildRow || isParentExpanded}
                  tableColumns={tableColumns}
                />
              );
            }}
          </Table.Body>
        </Table>
      </div>
    ),
    [
      filteredEntities,
      tableColumns,
      selectedKeys,
      handleTableSelectionChange,
      columnGridListing.loading,
      columnGridListing.isSelected,
      t,
      columnGridListing.expandedRows,
      columnGridListing.expandedStructRows,
      pendingRefetchRowIds,
      recentlyUpdatedRowIds,
      renderColumnNameCellFinal,
      renderPathCellAdapter,
      renderDescriptionCellAdapter,
      renderTagsCellAdapter,
      renderGlossaryTermsCellAdapter,
    ]
  );

  const paginationData = useMemo(
    () => ({
      paging: { total: columnGridListing.totalEntities },
      pagingHandler: ({ currentPage }: { currentPage: number }) =>
        columnGridListing.handlePageChange(currentPage),
      pageSize: columnGridListing.pageSize,
      currentPage: columnGridListing.currentPage,
      isNumberBased: true,
      isLoading: columnGridListing.loading,
      pageSizeOptions: LIST_PAGE_SIZE_OPTIONS,
      onShowSizeChange: columnGridListing.handlePageSizeChange,
    }),
    [
      columnGridListing.totalEntities,
      columnGridListing.handlePageChange,
      columnGridListing.pageSize,
      columnGridListing.currentPage,
      columnGridListing.loading,
      columnGridListing.handlePageSizeChange,
    ]
  );

  const selectedCount = Math.max(
    0,
    columnGridListing.selectedEntities.length - selectedGroupRowCount
  );
  // Counted from ids like selectedCount, since a group's child rows may not be built yet.
  const drawerCount = useMemo(
    () =>
      drawerRowIds
        ? drawerRowIds.size - drawerRowsData.filter(isGroupParentRow).length
        : selectedCount,
    [drawerRowIds, drawerRowsData, selectedCount]
  );
  const editedCount = editedNonGroupCount;
  const hasSelection = selectedCount > 0;
  const pendingChangesDisplayValue = useMemo(() => {
    if (bulkUpdateProgress && bulkUpdateProgress.total > 0) {
      const processed = Math.min(
        bulkUpdateProgress.processed,
        bulkUpdateProgress.total
      );

      return `${processed}/${bulkUpdateProgress.total}`;
    }

    return editedCount > 0
      ? `${editedCount}/${drawerCount || editedCount}`
      : '0';
  }, [bulkUpdateProgress, editedCount, drawerCount]);

  const showPendingChangesSpinner = useMemo(() => {
    if (isUpdating) {
      return true;
    }

    return Boolean(
      bulkUpdateProgress &&
        bulkUpdateProgress.total > 0 &&
        bulkUpdateProgress.processed < bulkUpdateProgress.total
    );
  }, [bulkUpdateProgress, isUpdating]);

  const getTagDisplayLabel = useCallback((tag: TagLabel): string => {
    if (tag.displayName) {
      return tag.displayName;
    }
    if (tag.name) {
      return tag.name;
    }
    const fqn = tag.tagFQN || '';
    const parts = fqn.split('.');

    return parts[parts.length - 1] || fqn;
  }, []);

  const handleDescriptionChange = useCallback(
    (description: string, preview: string) => {
      columnGridListing.setAllRows((prev: ColumnGridRowData[]) =>
        prev.map((row: ColumnGridRowData) =>
          isDrawerRow(row.id)
            ? {
                ...row,
                editedDescription: description,
                editedDescriptionPreview: preview,
              }
            : row
        )
      );
    },
    [columnGridListing, isDrawerRow]
  );

  const handleDisplayNameSync = useCallback(
    (value: string) => {
      columnGridListing.setAllRows((prev: ColumnGridRowData[]) =>
        prev.map((row: ColumnGridRowData) =>
          isDrawerRow(row.id) ? { ...row, editedDisplayName: value } : row
        )
      );
    },
    [columnGridListing, isDrawerRow]
  );

  const drawerContent = useMemo(() => {
    const firstRow = drawerRowsData[0];
    if (!firstRow && drawerCount === 0) {
      return (
        <Typography as="span" className="tw:text-tertiary">
          {t('message.select-columns-to-edit')}
        </Typography>
      );
    }

    const drawerKey = `${drawerRowsData.map((row) => row.id).join('-')}`;

    return (
      <ColumnEditForm
        allRows={columnGridListing.allRows}
        drawerKey={drawerKey}
        editorRef={editorRef}
        firstRow={firstRow}
        getTagDisplayLabel={getTagDisplayLabel}
        key={drawerKey}
        ref={columnEditFormRef}
        selectedCount={drawerCount}
        selectedRowsData={drawerRowsData}
        onDescriptionChange={handleDescriptionChange}
        onDisplayNameSync={handleDisplayNameSync}
        onTagsUpdate={(rowId, tags) => updateRowField(rowId, 'tags', tags)}
      />
    );
  }, [
    columnGridListing,
    columnGridListing.allRows,
    drawerRowsData,
    drawerCount,
    t,
    getTagDisplayLabel,
    updateRowField,
    handleDescriptionChange,
    handleDisplayNameSync,
  ]);

  const drawerHeaderAssetLink = useMemo(() => {
    if (drawerCount !== 1) {
      return null;
    }
    const firstRow = drawerRowsData[0];

    return firstRow ? getColumnLink(firstRow) : null;
  }, [drawerCount, drawerRowsData, getColumnLink]);

  const viewAssetHeaderAction = useMemo(() => {
    if (!drawerHeaderAssetLink) {
      return null;
    }

    return (
      <Link
        className={
          ' tw:flex tw:items-center tw:gap-1 tw:rounded tw:px-1.5 tw:py-0.5 ' +
          'tw:text-xs tw:font-medium tw:bg-utility-brand-50 tw:text-utility-brand-700 '
        }
        data-testid="view-asset-button"
        to={drawerHeaderAssetLink}>
        {t('label.view-entity', { entity: t('label.asset') })}
        <ArrowRight className="tw:size-3.5" />
      </Link>
    );
  }, [drawerHeaderAssetLink, t]);

  const drawerTitle = useMemo(
    () => (
      <div className="tw:flex tw:items-center tw:gap-2 tw:flex-wrap">
        <Typography as="h3" data-testid="form-heading">
          {`${t('label.edit-entity', { entity: t('label.column') })} ${
            drawerCount > 0 ? String(drawerCount).padStart(2, '0') : ''
          }`}
        </Typography>
        {viewAssetHeaderAction}
      </div>
    ),
    [t, drawerCount, viewAssetHeaderAction]
  );

  const { formDrawer, openDrawer, closeDrawer } = useFormDrawerWithRef({
    title: drawerTitle,
    width: '40%',
    closeOnEscape: true,
    className: 'tw:z-[20]',
    testId: 'column-bulk-operations-form-drawer',
    onCancel: discardPendingEdits,
    form: drawerContent,
    onSubmit: handleBulkUpdate,
    submitLabel: t('label.update'),
    loading: isUpdating,
  });

  closeDrawerRef.current = closeDrawer;
  // The replayed early messages are fire-and-forget, so a rejection is surfaced here.
  bulkAssetsNotificationRef.current = (message: string) => {
    handleBulkAssetsNotification(message).catch(() =>
      showErrorToast(t('server.entity-updating-error'))
    );
  };
  openDrawerForRowRef.current = (row: ColumnGridRowData) => {
    const isGroup = row.isGroup && row.occurrenceCount > 1;
    // The same rows its checkbox would take: a group with its occurrences, any row with its nested children.
    const rootIds = isGroup
      ? [row.id, ...computeChildRowIdsFromGridItem(row.id)]
      : [row.id];

    if (isGroup) {
      columnGridListing.setExpandedRows((prev: Set<string>) =>
        new Set(prev).add(row.id)
      );
    }
    setDrawerRowIds(new Set(rootIds.flatMap((id) => getAllDescendantIds(id))));
    openDrawer();
  };

  // Automatically turn off "View Selected" when selection is cleared
  useEffect(() => {
    if (!hasSelection && viewSelectedOnly) {
      setViewSelectedOnly(false);
    }
  }, [hasSelection, viewSelectedOnly]);

  // Single source of truth for the empty state: no columns to show and not
  // mid-load. Drives both the placeholder and hiding the search/filter toolbar.
  // Skip while rows are being built, or the table unmounts for that frame.
  const isColumnDataEmpty =
    !columnGridListing.loading &&
    !columnGridListing.isBuildingRows &&
    isEmpty(filteredEntities);

  // Pick the empty state that matches why the list is empty: an active search
  // shows the "no matching results" hint, active filters show the filter
  // placeholder with a clear action, and a genuinely empty workspace shows the
  // onboarding placeholder.
  const emptyPlaceholder = useMemo(() => {
    if (hasActiveSearch) {
      return (
        <NoSearchResultsPlaceholder
          description={t('message.check-spelling-or-try-shorter-term')}
          icon={<NoSearch />}
          title={t('label.no-matching-result-plural')}
        />
      );
    }

    if (hasActiveFilters) {
      return (
        <NoFilteredResultsPlaceholder
          actions={[
            {
              color: 'primary',
              key: 'clear-filters',
              label: t('label.clear-filter-plural'),
              onPress: handleClearAll,
            },
          ]}
          description={t('message.nothing-matches-current-filter')}
          icon={<NoFilterFunnel />}
          title={t('label.no-result-for-these-filter-plural')}
        />
      );
    }

    return (
      <NoDataPlaceholder
        description={t('message.column-bulk-empty-description')}
        icon={<TableIcon />}
        title={t('message.no-columns-to-work-with')}
      />
    );
  }, [hasActiveSearch, hasActiveFilters, handleClearAll, t]);

  // Content similar to DomainListPage
  const content = useMemo(() => {
    // Show no data placeholder when no data and not loading.
    // To preview locally with data present, flip `isColumnDataEmpty` above.
    if (isColumnDataEmpty) {
      return (
        <div
          className="tw:relative tw:min-h-[calc(100vh-16rem)] tw:bg-surface"
          data-testid="column-grid-empty-placeholder">
          {emptyPlaceholder}
        </div>
      );
    }

    return (
      <>
        <div className="tw:w-full tw:overflow-x-hidden">{dataTable}</div>
        {columnGridListing.totalEntities > 0 && (
          <div
            className="tw:flex tw:justify-center tw:border-t tw:border-border-secondary tw:pt-7 tw:px-6 tw:pb-5"
            data-testid="pagination">
            <NextPrevious {...paginationData} />
          </div>
        )}
      </>
    );
  }, [
    isColumnDataEmpty,
    columnGridListing.totalEntities,
    emptyPlaceholder,
    dataTable,
    paginationData,
  ]);

  // When the workspace is genuinely empty (no columns, no active filters) the
  // onboarding placeholder stands in for the whole table, so the search/filter
  // toolbar has nothing to act on and is hidden. It stays visible when filters
  // or a search reduced a non-empty set to zero, so the user can clear them.
  const showEmptyOnboarding = isColumnDataEmpty && !hasActiveFiltersOrSearch;

  return (
    <div data-testid="column-grid-container">
      {/* Summary Stats Cards - single Card container with equal spacing */}
      <div className="tw:mb-2">
        <Card className="tw:flex tw:w-full tw:items-stretch tw:p-6">
          <div className="tw:flex tw:min-w-0 tw:flex-1 tw:items-stretch">
            <div
              className="tw:flex tw:min-w-0 tw:flex-1 tw:shrink-0 tw:items-center tw:gap-4 tw:pl-6 first:tw:pl-0 last:tw:pr-0"
              data-testid="total-unique-columns-card">
              <FeaturedIcon color="brand" icon={TotalUniqueColumn} size="lg" />
              <div className="tw:flex tw:min-w-0 tw:flex-col tw:gap-0.5">
                <Typography
                  as="p"
                  className="tw:text-md tw:font-semibold tw:text-primary"
                  data-testid="total-unique-columns-value">
                  {columnGridListing.totalUniqueColumns.toLocaleString()}
                </Typography>
                <Typography
                  as="p"
                  className="tw:text-sm tw:text-secondary tw:whitespace-nowrap">
                  {t('label.total-unique-columns')}
                </Typography>
              </div>
            </div>

            <div
              aria-hidden
              className="tw:flex tw:flex-none tw:items-stretch tw:justify-center tw:mx-2 tw:w-px"
              data-testid="stat-divider-1">
              <div className="tw:w-px tw:shrink-0 tw:self-stretch tw:bg-border-secondary" />
            </div>

            <div
              className="tw:flex tw:min-w-0 tw:flex-1 tw:shrink-0 tw:items-center tw:gap-4 tw:pl-6 first:tw:pl-0 last:tw:pr-0"
              data-testid="total-occurrences-card">
              <FeaturedIcon color="success" icon={TotalOccurrences} size="lg" />
              <div className="tw:flex tw:min-w-0 tw:flex-col tw:gap-0.5">
                <Typography
                  as="p"
                  className="tw:text-md tw:font-semibold tw:text-primary"
                  data-testid="total-occurrences-value">
                  {columnGridListing.totalOccurrences.toLocaleString()}
                </Typography>
                <Typography
                  as="p"
                  className="tw:text-sm tw:text-secondary tw:whitespace-nowrap">
                  {t('label.total-occurrences')}
                </Typography>
              </div>
            </div>

            <div
              aria-hidden
              className="tw:flex tw:flex-none tw:items-stretch tw:justify-center tw:mx-2 tw:w-px"
              data-testid="stat-divider-2">
              <div className="tw:w-px tw:shrink-0 tw:self-stretch tw:bg-border-secondary" />
            </div>

            <div
              className="tw:flex tw:min-w-0 tw:flex-1 tw:shrink-0 tw:items-center tw:gap-4 tw:pl-6 first:tw:pl-0 last:tw:pr-0"
              data-testid="pending-changes-card">
              <FeaturedIcon color="warning" icon={PendingChanges} size="lg" />
              <div className="tw:flex tw:min-w-0 tw:flex-col tw:gap-0.5">
                <Typography
                  as="p"
                  className="tw:text-md tw:font-semibold tw:text-primary"
                  data-testid="pending-changes-value">
                  {pendingChangesDisplayValue}
                </Typography>
                <div className="tw:inline-flex tw:items-center tw:gap-1.5 tw:text-sm tw:text-secondary tw:whitespace-nowrap">
                  <Typography as="span">
                    {t('label.pending-changes')}
                  </Typography>
                  {showPendingChangesSpinner && (
                    <Loader
                      data-testid="pending-changes-progress-spinner"
                      size="x-small"
                    />
                  )}
                </div>
              </div>
            </div>
          </div>
        </Card>
      </div>

      {/* Table Container - Same structure as DomainListPage */}
      <div className="tw:mb-5 tw:overflow-hidden tw:rounded-xl tw:bg-surface tw:outline-1 tw:-outline-offset-1 tw:outline-secondary">
        {!showEmptyOnboarding && (
          <div className="tw:flex tw:flex-col tw:gap-4 tw:px-6 tw:py-4 tw:border-b tw:border-border-secondary">
            <div className="tw:flex tw:items-center tw:gap-2 tw:flex-wrap">
              {/* Search */}
              <div className="tw:shrink-0">
                <Input
                  autoComplete="off"
                  className="tw:max-w-86"
                  icon={Search}
                  placeholder={t('label.search-columns')}
                  value={searchInputValue}
                  onChange={(value) => {
                    setSearchInputValue(value);
                    debouncedSearch(value);
                  }}
                />
              </div>
              <div className="tw:flex tw:items-center tw:flex-wrap tw:gap-1 tw:flex-1 tw:min-w-0">
                {/* Filters + Add Filter */}
                <div className="tw:flex tw:items-center tw:flex-wrap tw:gap-1 tw:flex-1 tw:min-w-0">
                  {filterSection}
                </div>
                {/* Actions - right aligned */}
                <ColumnGridSelectionActions
                  hasSelection={hasSelection}
                  isUpdating={isUpdating}
                  selectedCount={selectedCount}
                  t={t}
                  viewSelectedOnly={viewSelectedOnly}
                  onCancelSelection={() => {
                    columnGridListing.clearSelection();
                    setViewSelectedOnly(false);
                  }}
                  onOpenDrawer={openDrawer}
                  onViewSelectedOnlyChange={setViewSelectedOnly}
                />
              </div>
            </div>
            {filterSelectionDisplay}
          </div>
        )}
        {content}
      </div>

      {/* Edit Drawer */}
      {formDrawer}
    </div>
  );
};

export default ColumnGrid;
