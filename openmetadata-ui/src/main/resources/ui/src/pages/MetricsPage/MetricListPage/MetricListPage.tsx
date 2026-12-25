/*
 *  Copyright 2024 Collate.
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
import type { BoxProps } from '@openmetadata/ui-core-components';
import {
  Badge,
  Box,
  Button,
  ButtonGroup,
  ButtonGroupItem,
  ButtonUtility,
  Card,
  Checkbox,
  Dialog,
  Divider,
  Dot,
  Dropdown,
  FeaturedIcon,
  HoverCard,
  Input,
  Modal,
  ModalOverlay,
  PageLayout,
  Skeleton,
  Typography,
} from '@openmetadata/ui-core-components';
import {
  BarChart03,
  ChevronDown,
  ChevronRight,
  CursorClick01,
  Download01,
  Edit01,
  FileCheck03,
  Grid01,
  Package,
  Plus,
  Rows03,
  Search,
  Trash01,
  UploadCloud01,
  User01,
  XClose,
} from '@openmetadata/ui-core-components/icons';
import {
  keepPreviousData,
  useQuery,
  useQueryClient,
} from '@tanstack/react-query';
import type { AxiosError } from 'axios';
import classNames from 'classnames';
import { debounce, isEmpty, omit, uniq } from 'lodash';
import type { ChangeEvent, Key, KeyboardEvent, SyntheticEvent } from 'react';
import {
  ReactNode,
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import { Link, useNavigate, useSearchParams } from 'react-router-dom';
import { useFilterSelection } from '../../../components/common/atoms/filters/useFilterSelection';
import { useQuickFiltersWithComponent } from '../../../components/common/atoms/filters/useQuickFiltersWithComponent';
import DocumentTitle from '../../../components/common/DocumentTitle/DocumentTitle';
import DomainTags from '../../../components/common/DomainTags/DomainTags';
import FeaturesPlaceholder from '../../../components/common/EmptyPlaceholder/FeaturesPlaceholder';
import NoFilteredResultsPlaceholder from '../../../components/common/EmptyPlaceholder/NoFilteredResultsPlaceholder';
import NoSearchResultsPlaceholder from '../../../components/common/EmptyPlaceholder/NoSearchResultsPlaceholder';
import {
  CSV_JOBS_REFRESH_EVENT,
  markCsvJobOwned,
} from '../../../components/common/EntityImport/CsvJobsTray/CsvJobsTray.constants';
import ProfilePicture from '../../../components/common/ProfilePicture/ProfilePicture';
import RichTextEditorPreviewerNew from '../../../components/common/RichTextEditor/RichTextEditorPreviewNew';
import type { ColumnsType } from '../../../components/common/Table/Table.interface';
import TableV2 from '../../../components/common/Table/TableV2';
import { ExploreQuickFilterField } from '../../../components/Explore/ExplorePage.interface';
import { useMetricCreateDrawer } from '../../../components/Metric/AddMetric/useMetricCreateDrawer';
import MetricListHealth from '../../../components/Metric/MetricListHealth/MetricListHealth';
import MetricStatusPill from '../../../components/Metric/MetricStatusPill/MetricStatusPill';
import { WILD_CARD_CHAR } from '../../../constants/char.constants';
import { METRIC_LISTING_FILTERS } from '../../../constants/Metric.constants';
import { useAsyncDeleteProvider } from '../../../context/AsyncDeleteProvider/AsyncDeleteProvider';
import { usePermissionProvider } from '../../../context/PermissionProvider/PermissionProvider';
import { EntityType } from '../../../enums/entity.enum';
import { ResourceEntity } from '../../../enums/permissions.enum';
import { SearchIndex } from '../../../enums/search.enum';
import type { Metric } from '../../../generated/entity/data/metric';
import { EntityStatus } from '../../../generated/entity/data/metric';
import type { TagLabel } from '../../../generated/type/tagLabel';
import { TagSource } from '../../../generated/type/tagLabel';
import LimitWrapper from '../../../hoc/LimitWrapper';
import { useCurrentUserPreferences } from '../../../hooks/currentUserStore/useCurrentUserStore';
import { usePageForSize } from '../../../hooks/paging/usePageForSize';
import { useSavedPageSize } from '../../../hooks/paging/useSavedPageSize';
import { useIsAiMode } from '../../../hooks/useAppMode';
import { useMetricHierarchy } from '../../../hooks/useMetricHierarchy';
import { useMetricObservabilitySummaries } from '../../../hooks/useMetricObservabilitySummaries';
import {
  deleteMetricAsync,
  exportMetricDetailsInCSV,
  getMetricParentIds,
} from '../../../rest/metricsAPI';
import { searchQuery } from '../../../rest/searchAPI';
import { getShortRelativeTime } from '../../../utils/date-time/DateTimeUtils';
import { domainBuildESQuery } from '../../../utils/DomainESQueryUtils';
import { getEntityName } from '../../../utils/EntityNameUtils';
import {
  getEntityBulkEditPath,
  getEntityImportPath,
} from '../../../utils/EntityPureUtils';
import {
  getMetricEnumLabel,
  getMetricTypeBadgeColor,
  METRIC_GRANULARITY_CLASS_NAME,
  METRIC_TYPE_BADGE_CLASS_NAME,
} from '../../../utils/MetricEntityUtils/MetricDisplayUtils';
import {
  flattenMetricRows,
  flattenVisibleMetricRows,
  getTopmostSelectedMetrics,
  getUnloadedMetricAncestorIds,
  hasMetricChildren,
  isGroupRow,
  isLoadMoreRow,
  isSyntheticRow,
  MetricTableRow,
  MetricTreeNode,
  VisibleMetricTableRow,
} from '../../../utils/MetricEntityUtils/MetricHierarchyUtils';
import { getOwnerPath } from '../../../utils/ownerUtils';
import { getViewPageSizeOptions } from '../../../utils/PaginationUtils';
import { getDerivedPermissionFlags } from '../../../utils/PermissionDerivation';
import { DEFAULT_ENTITY_PERMISSION } from '../../../utils/PermissionsUtils';
import {
  getClassificationTagPath,
  getEntityDetailsPath,
  getGlossaryTermDetailsPath,
} from '../../../utils/RouterUtils';
import { getTermQuery } from '../../../utils/SearchPureUtils';
import { getErrorText } from '../../../utils/StringUtils';
import { showErrorToast, showSuccessToast } from '../../../utils/ToastUtils';
import {
  MetricBulkEditListFilters,
  MetricBulkEditScope,
} from '../../EntityImport/BulkEntityImportPage/BulkEntityImportPage.interface';

type MetricColumnId =
  | 'description'
  | 'glossary'
  | 'entityStatus'
  | 'health'
  | 'owners'
  | 'tags'
  | 'domains'
  | 'updatedAt';

type MetricViewMode = 'card' | 'table';
type BoxWrap = BoxProps['wrap'];

// ADR:2026-10-09-metric-list-column-prefs-live-in-user-preferences
const METRIC_TABLE_PREFERENCE_KEY = 'metricList';
const METRIC_STATIC_COLUMNS = ['name'];
const METRIC_VIEW_STORAGE_KEY = 'metricsList.viewMode.v1';
const METRIC_SEARCH_DEBOUNCE_MS = 500;
const METRIC_LISTING_QUERY_KEY = 'metric-listing';

const DEFAULT_VISIBLE_METRIC_COLUMNS: MetricColumnId[] = [
  'description',
  'glossary',
  'entityStatus',
  'health',
  'owners',
];

const METRIC_COLUMN_LABEL_KEYS: Record<MetricColumnId, string> = {
  description: 'label.description',
  glossary: 'label.glossary-term-plural',
  entityStatus: 'label.status',
  health: 'label.health',
  owners: 'label.owner-plural',
  tags: 'label.tag-plural',
  domains: 'label.domain-plural',
  updatedAt: 'label.last-updated',
};

const METRIC_STATUS_LABEL_KEYS: Record<EntityStatus, string> = {
  [EntityStatus.Approved]: 'label.approved',
  [EntityStatus.Archived]: 'label.archived',
  [EntityStatus.Deprecated]: 'label.deprecated',
  [EntityStatus.Draft]: 'label.draft',
  [EntityStatus.InReview]: 'label.in-review',
  [EntityStatus.Rejected]: 'label.rejected',
  [EntityStatus.Unprocessed]: 'label.unprocessed',
};

const METRIC_STATUS_FILTER_OPTIONS = Object.values(EntityStatus);

const getInputChangeValue = (value: string | ChangeEvent<HTMLInputElement>) =>
  typeof value === 'string' ? value : value.target.value;

const getVisibleMetricColumns = (
  selectedEntityTableColumns: Record<string, string[]> | undefined
) =>
  (selectedEntityTableColumns?.[METRIC_TABLE_PREFERENCE_KEY] ??
    DEFAULT_VISIBLE_METRIC_COLUMNS) as MetricColumnId[];

const getInitialViewMode = (): MetricViewMode => {
  const storedMode = localStorage.getItem(METRIC_VIEW_STORAGE_KEY);
  if (storedMode === 'card' || storedMode === 'table') {
    return storedMode;
  }

  return window.matchMedia?.('(max-width: 767px)').matches ? 'card' : 'table';
};

const getDepthClassName = (depth: number) => {
  if (depth >= 3) {
    return 'tw:pl-12';
  }
  if (depth === 2) {
    return 'tw:pl-8';
  }
  if (depth === 1) {
    return 'tw:pl-4';
  }

  return '';
};

// AI padding standard: 16px under the header band (core PageLayout gives 8px).
// Column flex so the list card can claim the leftover height for placeholders.
const getContentClassName = (isAiMode: boolean) =>
  classNames('tw:flex tw:flex-col tw:min-h-0', { 'tw:pt-4': isAiMode });
const getIsPlaceholderState = ({
  hasError,
  isMetricsPending,
  isSearchPending,
  rowCount,
}: {
  hasError: boolean;
  isMetricsPending: boolean;
  isSearchPending: boolean;
  rowCount: number;
}) => hasError || (!isMetricsPending && !isSearchPending && rowCount === 0);

const MAX_VISIBLE_BADGES = 2;

const buildMetricQueryFilter = (
  terms: Record<string, string[]>,
  status?: EntityStatus
) =>
  domainBuildESQuery(
    terms,
    status ? JSON.stringify(getTermQuery({ entityStatus: status })) : undefined
  );

// The row is pressable (opens the metric), and react-aria starts that press on pointerdown, so a
// link inside a cell must stop these events or the row navigates instead (TableV2 does the same
// for its filter trigger).
const stopRowAction = (event: SyntheticEvent) => event.stopPropagation();
// Escape never presses the row, and stopping it would also stop the native event at the React
// root, so HoverCard's document listener could not close the "+N" card.
const stopRowKey = (event: KeyboardEvent<HTMLElement>) => {
  if (event.key !== 'Escape') {
    event.stopPropagation();
  }
};
const ROW_ACTION_GUARD = {
  onClick: stopRowAction,
  onKeyDown: stopRowKey,
  onMouseDown: stopRowAction,
  onPointerDown: stopRowAction,
};

const hasExpandableMetric = (rows: MetricTableRow[]) =>
  rows.some(
    (row) => !isSyntheticRow(row) && hasMetricChildren(row as MetricTreeNode)
  );

const getIsEmptyListState = (
  params: Parameters<typeof getIsPlaceholderState>[0]
) => !params.hasError && getIsPlaceholderState(params);

const MetricListPage = () => {
  const { t } = useTranslation();
  const isAiMode = useIsAiMode();
  const contentClassName = getContentClassName(isAiMode);
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const { getResourcePermission } = usePermissionProvider();
  const [searchParams] = useSearchParams();
  const [searchText, setSearchText] = useState('');
  const [debouncedSearch, setDebouncedSearch] = useState('');
  const [statusFilter, setStatusFilter] = useState<EntityStatus>();
  const [quickFilterFields, setQuickFilterFields] = useState<
    ExploreQuickFilterField[]
  >([]);
  const [selectedMetrics, setSelectedMetrics] = useState<MetricTreeNode[]>([]);
  const {
    preferences: { selectedEntityTableColumns },
  } = useCurrentUserPreferences();
  // Owned by TableV2's Customize menu; card view only reads it.
  const visibleColumns = getVisibleMetricColumns(selectedEntityTableColumns);
  const [viewMode, setViewMode] = useState<MetricViewMode>(getInitialViewMode);
  const { savedPageSize: metricPageSize } = useSavedPageSize(
    getViewPageSizeOptions(viewMode)
  );
  const [page, setPage] = usePageForSize(metricPageSize);
  const [isExporting, setIsExporting] = useState(false);
  const [isMetricActionsOpen, setIsMetricActionsOpen] = useState(false);
  const [isDeleteDialogOpen, setIsDeleteDialogOpen] = useState(false);
  const [isDeletingMetrics, setIsDeletingMetrics] = useState(false);
  const [pendingDeleteJobIds, setPendingDeleteJobIds] = useState<string[]>([]);
  const defaultExpandedGroupScopeRef = useRef<string>();

  const debounceSetSearch = useMemo(
    () => debounce(setDebouncedSearch, METRIC_SEARCH_DEBOUNCE_MS),
    []
  );

  useEffect(() => () => debounceSetSearch.cancel(), [debounceSetSearch]);

  const {
    data: permission = DEFAULT_ENTITY_PERMISSION,
    isPending: isPermissionPending,
    error: permissionError,
    refetch: refetchPermission,
  } = useQuery({
    queryKey: ['metric-list-permission', ResourceEntity.METRIC],
    queryFn: () => getResourcePermission(ResourceEntity.METRIC),
  });

  const permissionFlags = useMemo(
    () => getDerivedPermissionFlags(permission),
    [permission]
  );
  const hasViewPermission = permissionFlags.hasViewAccess;
  const quickFilterTerms = useMemo(
    () =>
      Object.fromEntries(
        quickFilterFields
          .filter(({ value }) => value?.length)
          .map(({ key, value = [] }) => [key, value.map((v) => v.key)])
      ),
    [quickFilterFields]
  );
  const hasQuickFilters = !isEmpty(quickFilterTerms);
  // The hierarchy endpoint cannot filter, so any filter switches to the flat search view.
  const isTreeMode = ![statusFilter, hasQuickFilters].some(Boolean);

  const {
    data: searchResponse,
    isPending: isSearchQueryPending,
    isFetching: isSearchQueryFetching,
    error: searchError,
    refetch: refetchSearch,
  } = useQuery({
    queryKey: [
      METRIC_LISTING_QUERY_KEY,
      {
        search: debouncedSearch,
        status: statusFilter,
        filters: quickFilterTerms,
        page,
        size: metricPageSize,
      },
    ],
    queryFn: () =>
      searchQuery({
        query: debouncedSearch,
        pageNumber: page,
        pageSize: metricPageSize,
        searchIndex: SearchIndex.METRIC,
        trackTotalHits: true,
        queryFilter: buildMetricQueryFilter(quickFilterTerms, statusFilter),
      }),
    enabled: [hasViewPermission, !isTreeMode].every(Boolean),
    placeholderData: keepPreviousData,
  });

  const {
    topLevelNodes,
    buildRows,
    paging: treePaging,
    isPending: isTreePending,
    isFetching: isTreeFetching,
    error: treeError,
    refetch: refetchTree,
    expandedRowKeys,
    collapsedGroupIds,
    loadingParentIds,
    loadingGroupIds,
    toggleExpand,
    toggleGroup,
    loadMoreChildren,
    loadMoreGroupMembers,
    expandAll,
    collapseAll,
    reset: resetHierarchy,
  } = useMetricHierarchy({
    enabled: [hasViewPermission, isTreeMode].every(Boolean),
    page,
    pageSize: metricPageSize,
    query: debouncedSearch,
  });

  const refreshMetrics = useCallback(() => {
    refetchSearch();
    refetchTree();
  }, [refetchSearch, refetchTree]);

  const { formDrawer: metricCreateDrawer, openDrawer: openMetricCreateDrawer } =
    useMetricCreateDrawer(refreshMetrics);

  const treeRows = useMemo(
    () => buildRows(topLevelNodes),
    [buildRows, topLevelNodes]
  );
  const flatMetrics = useMemo(
    () => searchResponse?.hits.hits.map(({ _source }) => _source) ?? [],
    [searchResponse]
  );
  const rows: MetricTableRow[] = isTreeMode
    ? treeRows
    : (flatMetrics as MetricTableRow[]);
  const visibleRows = useMemo(() => flattenVisibleMetricRows(rows), [rows]);
  const hasExpandableRows = useMemo(() => hasExpandableMetric(rows), [rows]);
  const realMetrics = useMemo(() => flattenMetricRows(rows), [rows]);
  const metricsById = useMemo(
    () => new Map(realMetrics.map((metric) => [metric.id, metric])),
    [realMetrics]
  );
  const selectableMetricIds = useMemo(
    () => realMetrics.map(({ id }) => id),
    [realMetrics]
  );
  const healthById = useMetricObservabilitySummaries(selectableMetricIds, {
    enabled: [hasViewPermission, visibleColumns.includes('health')].every(
      Boolean
    ),
  });
  const selectedMetricIds = useMemo(
    () => selectedMetrics.map(({ id }) => id),
    [selectedMetrics]
  );

  const setSelectedMetricIds = useCallback(
    (ids: string[]) =>
      setSelectedMetrics((current) =>
        ids.flatMap((id) => {
          const metric =
            metricsById.get(id) ?? current.find((item) => item.id === id);

          return metric ? [metric] : [];
        })
      ),
    [metricsById]
  );

  const toggleMetricSelection = useCallback(
    (metricId: string, isSelected: boolean) =>
      setSelectedMetricIds(
        isSelected
          ? uniq([...selectedMetricIds, metricId])
          : selectedMetricIds.filter((id) => id !== metricId)
      ),
    [selectedMetricIds, setSelectedMetricIds]
  );

  const hierarchyExpansionScope = `${page}:${metricPageSize}:${debouncedSearch}`;

  useEffect(() => {
    const hasExpandableGroup = topLevelNodes.some(({ groupId }) => groupId);
    if (
      !isTreeMode ||
      isTreePending ||
      !hasExpandableGroup ||
      defaultExpandedGroupScopeRef.current === hierarchyExpansionScope
    ) {
      return;
    }

    defaultExpandedGroupScopeRef.current = hierarchyExpansionScope;
    expandAll();
  }, [
    expandAll,
    hierarchyExpansionScope,
    isTreeMode,
    isTreePending,
    topLevelNodes,
  ]);

  const handleMetricRowAction = useCallback(
    (key: Key) => {
      const metric = metricsById.get(String(key));
      if (!metric?.fullyQualifiedName) {
        return;
      }

      navigate(
        getEntityDetailsPath(EntityType.METRIC, metric.fullyQualifiedName)
      );
    },
    [metricsById, navigate]
  );

  const isSearchTextPending = searchText.trim() !== debouncedSearch;
  const isMetricsBusy = isTreeMode ? isTreeFetching : isSearchQueryFetching;
  const isMetricsPending = isTreeMode ? isTreePending : isSearchQueryPending;
  const totalMetrics = isTreeMode
    ? treePaging.total
    : searchResponse?.hits.total.value ?? 0;
  const totalPages = Math.max(1, Math.ceil(totalMetrics / metricPageSize));
  const listingError =
    permissionError ?? (isTreeMode ? treeError : searchError);
  const listingErrorMessage = permissionError
    ? t('server.fetch-entity-permissions-error', {
        entity: t('label.metric-plural'),
      })
    : t('server.entity-fetch-error', { entity: t('label.metric-plural') });
  const hasGroups = topLevelNodes.some(({ groupId }) => Boolean(groupId));
  const areAllGroupsExpanded = collapsedGroupIds.length === 0;

  useEffect(() => {
    if (listingError) {
      showErrorToast(
        getErrorText(listingError as AxiosError, listingErrorMessage)
      );
    }
  }, [listingError, listingErrorMessage]);

  useEffect(() => {
    const highlightFqn = searchParams.get('highlight');
    if (!highlightFqn) {
      return;
    }
    const row = document.querySelector(
      `[data-metric-fqn="${CSS.escape(highlightFqn)}"]`
    );
    row?.scrollIntoView({ block: 'center' });
  }, [rows, searchParams]);

  const getStatusLabel = useCallback(
    (status: EntityStatus) => t(METRIC_STATUS_LABEL_KEYS[status]),
    [t]
  );

  const getGlossaryTerms = useCallback(
    (tags?: TagLabel[]) =>
      tags?.filter(({ source }) => source === TagSource.Glossary) ?? [],
    []
  );

  const getTags = useCallback(
    (tags?: TagLabel[]) =>
      tags?.filter(({ source }) => source !== TagSource.Glossary) ?? [],
    []
  );

  const handleSearchTextChange = useCallback(
    (value: string | ChangeEvent<HTMLInputElement>) => {
      const nextSearchText = getInputChangeValue(value);
      setSearchText(nextSearchText);
      setPage(1);
      debounceSetSearch(nextSearchText.trim());
    },
    [debounceSetSearch, setPage]
  );

  const handleStatusFilterChange = useCallback(
    (status?: EntityStatus) => {
      setStatusFilter(status);
      setPage(1);
    },
    [setPage]
  );

  const handleQuickFilterChange = useCallback(
    (filters: ExploreQuickFilterField[]) => {
      setQuickFilterFields(filters);
      setPage(1);
    },
    [setPage]
  );

  const statusFilterControl = useMemo(
    () => (
      <Dropdown.Root>
        <Button
          color={statusFilter ? 'link-color' : 'link-gray'}
          data-testid="metric-status-filter"
          iconTrailing={ChevronDown}>
          {statusFilter ? getStatusLabel(statusFilter) : t('label.status')}
        </Button>
        <Dropdown.Popover>
          <Dropdown.Menu
            selectedKeys={new Set([statusFilter ?? 'all'])}
            onAction={(key) =>
              handleStatusFilterChange(
                key === 'all' ? undefined : (key as EntityStatus)
              )
            }>
            <Dropdown.Item id="all" label={t('label.all')} />
            {METRIC_STATUS_FILTER_OPTIONS.map((status) => (
              <Dropdown.Item
                id={status}
                key={status}
                label={getStatusLabel(status)}
              />
            ))}
          </Dropdown.Menu>
        </Dropdown.Popover>
      </Dropdown.Root>
    ),
    [statusFilter, getStatusLabel, handleStatusFilterChange, t]
  );

  const { quickFilters } = useQuickFiltersWithComponent({
    additionalActions: statusFilterControl,
    defaultFilters: METRIC_LISTING_FILTERS,
    parsedFilters: quickFilterFields,
    searchIndex: SearchIndex.METRIC,
    onFilterChange: handleQuickFilterChange,
  });

  const { filterSelectionDisplay } = useFilterSelection({
    urlState: {
      searchQuery: debouncedSearch,
      filters: quickFilterTerms,
      currentPage: page,
      pageSize: metricPageSize,
    },
    filterConfigs: METRIC_LISTING_FILTERS,
    parsedFilters: quickFilterFields,
    onFilterChange: handleQuickFilterChange,
  });

  const handleViewModeChange = useCallback(
    (nextMode: MetricViewMode) => {
      setViewMode(nextMode);
      setPage(1);
      localStorage.setItem(METRIC_VIEW_STORAGE_KEY, nextMode);
    },
    [setPage]
  );

  const handleImport = useCallback(() => {
    setIsMetricActionsOpen(false);
    navigate(getEntityImportPath(EntityType.METRIC, WILD_CARD_CHAR));
  }, [navigate]);

  const handleExport = useCallback(async () => {
    try {
      setIsMetricActionsOpen(false);
      setIsExporting(true);
      const exportJob = await exportMetricDetailsInCSV(WILD_CARD_CHAR);
      // Claim the just-started job so the tray always surfaces it, even if it
      // finishes before the tray's first fetch.
      markCsvJobOwned((exportJob as { jobId?: string })?.jobId);
      window.dispatchEvent(new Event(CSV_JOBS_REFRESH_EVENT));
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setIsExporting(false);
    }
  }, []);

  const handleBulkEdit = useCallback(() => {
    const filters: MetricBulkEditListFilters = {
      searchText: searchText.trim(),
      statusFilter,
    };
    const metricBulkEditScope: MetricBulkEditScope = selectedMetricIds.length
      ? {
          mode: 'selected',
          metricIds: selectedMetricIds,
          metricNames: selectedMetrics.map(({ name }) => name),
          filters,
        }
      : { mode: 'filtered', filters };

    navigate(getEntityBulkEditPath(EntityType.METRIC, WILD_CARD_CHAR), {
      state: { metricBulkEditScope },
    });
  }, [navigate, searchText, selectedMetricIds, selectedMetrics, statusFilter]);

  const handleBulkDelete = useCallback(async () => {
    try {
      setIsDeletingMetrics(true);
      // Recursive so a parent's variants are deleted with it; a non-recursive job fails with
      // "metric is not empty" once the parent has variants. Never a hard delete, so the hierarchy
      // stays restorable (ADR:2026-10-28-metric-bulk-delete-is-a-recursive-soft-delete).
      const offPageMetrics = selectedMetrics
        .filter(({ id }) => !metricsById.has(id))
        .map((metric) => omit(metric, 'children'));
      const unloadedAncestorIds = [
        ...getUnloadedMetricAncestorIds(rows, selectedMetricIds),
        ...offPageMetrics.map(({ id }) => id),
      ];
      const extraParentIds = unloadedAncestorIds.length
        ? await getMetricParentIds(unloadedAncestorIds).catch(() => undefined)
        : undefined;
      const deleteJobs = await Promise.all(
        getTopmostSelectedMetrics(
          [...rows, ...offPageMetrics],
          selectedMetricIds,
          extraParentIds
        ).map(({ id }) => deleteMetricAsync(id, true))
      );
      setPendingDeleteJobIds((ids) => [
        ...ids,
        ...deleteJobs.flatMap((job) => (job?.jobId ? [job.jobId] : [])),
      ]);
      showSuccessToast(
        t('message.metrics-delete-success', {
          count: selectedMetrics.length,
        })
      );
      setSelectedMetrics([]);
      setIsDeleteDialogOpen(false);
      setPage(1);
      void queryClient.invalidateQueries({
        queryKey: [METRIC_LISTING_QUERY_KEY],
      });
      resetHierarchy();
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setIsDeletingMetrics(false);
    }
  }, [
    metricsById,
    queryClient,
    resetHierarchy,
    rows,
    selectedMetricIds,
    selectedMetrics,
    t,
  ]);

  // Deletes run as async jobs, so the refetch in handleBulkDelete can land before a job
  // finishes. Refresh again when one of this page's jobs reports a final status; jobs started
  // elsewhere are ignored. The provider keeps only the latest message, so a refresh on FAILED
  // also covers an earlier COMPLETED that the same render batch hid.
  const { asyncDeleteJob } = useAsyncDeleteProvider();
  useEffect(() => {
    const { jobId, status } = asyncDeleteJob ?? {};
    if (!jobId || !pendingDeleteJobIds.includes(jobId)) {
      return;
    }
    setPendingDeleteJobIds((ids) => ids.filter((id) => id !== jobId));
    if (status === 'COMPLETED' || status === 'FAILED') {
      void queryClient.invalidateQueries({
        queryKey: [METRIC_LISTING_QUERY_KEY],
      });
      resetHierarchy();
    }
  }, [asyncDeleteJob, pendingDeleteJobIds, queryClient, resetHierarchy]);

  const handleRetry = useCallback(() => {
    if (permissionError) {
      refetchPermission();
    } else if (isTreeMode) {
      refetchTree();
    } else {
      refetchSearch();
    }
  }, [
    isTreeMode,
    permissionError,
    refetchPermission,
    refetchSearch,
    refetchTree,
  ]);

  const handleLoadMore = useCallback(
    (row: Extract<MetricTableRow, { isLoadMoreRow: true }>) =>
      row.scope === 'group'
        ? loadMoreGroupMembers(row.parentId)
        : loadMoreChildren(row.parentId),
    [loadMoreChildren, loadMoreGroupMembers]
  );

  const isLoadMoreBusy = useCallback(
    (row: Extract<MetricTableRow, { isLoadMoreRow: true }>) =>
      row.scope === 'group'
        ? loadingGroupIds.includes(row.parentId)
        : loadingParentIds.includes(row.parentId),
    [loadingGroupIds, loadingParentIds]
  );

  // A focusable trigger so the hidden items open on hover and on keyboard focus;
  // the react-aria press handling keeps a click on "+N" from opening the metric row.
  const renderOverflow = (count: number, content: ReactNode) => (
    <HoverCard className="tw:p-3" content={content}>
      <Button color="link-gray" data-testid="metric-overflow-trigger" size="sm">
        +{count}
      </Button>
    </HoverCard>
  );

  // Table cells stay on one line; narrow cards must wrap or the overflow is clipped.
  // Each badge links to its own page; a plain badge let the click fall through to the row,
  // which opened the metric instead.
  const renderTagBadges = (
    tags: Array<Pick<TagLabel, 'name' | 'tagFQN'>>,
    getTagPath: (tagFqn: string) => string,
    wrap: BoxWrap = 'nowrap'
  ) =>
    tags.length ? (
      <Box align="center" gap={1} wrap={wrap}>
        {tags.slice(0, MAX_VISIBLE_BADGES).map((tag) => (
          <Link
            {...ROW_ACTION_GUARD}
            className="tw:min-w-0 tw:no-underline"
            data-testid={`metric-tag-link-${tag.tagFQN}`}
            key={tag.tagFQN}
            to={getTagPath(tag.tagFQN)}>
            <Badge color="blue" size="sm" tooltip={tag.name ?? tag.tagFQN}>
              {tag.name ?? tag.tagFQN}
            </Badge>
          </Link>
        ))}
        {tags.length > MAX_VISIBLE_BADGES &&
          renderOverflow(
            tags.length - MAX_VISIBLE_BADGES,
            <Box className="tw:max-w-72" direction="col" gap={1}>
              {tags.slice(MAX_VISIBLE_BADGES).map((tag) => (
                <Link
                  {...ROW_ACTION_GUARD}
                  className="tw:min-w-0 tw:no-underline"
                  data-testid={`metric-tag-link-${tag.tagFQN}`}
                  key={tag.tagFQN}
                  to={getTagPath(tag.tagFQN)}>
                  <Badge color="blue" size="sm">
                    {tag.name ?? tag.tagFQN}
                  </Badge>
                </Link>
              ))}
            </Box>
          )}
      </Box>
    ) : (
      <span className="tw:text-tertiary">{t('label.empty-dash')}</span>
    );

  const renderOwners = (owners?: Metric['owners']) =>
    owners?.length ? (
      <Box align="center" gap={1}>
        {owners.slice(0, 3).map((owner) => (
          <Link
            {...ROW_ACTION_GUARD}
            aria-label={getEntityName(owner)}
            data-testid={`metric-owner-link-${owner.id}`}
            key={owner.id}
            to={getOwnerPath(owner)}>
            <ProfilePicture
              displayName={owner.displayName}
              isTeam={owner.type === EntityType.TEAM}
              name={owner.name ?? ''}
              size="xs"
            />
          </Link>
        ))}
        {owners.length > 3 &&
          renderOverflow(
            owners.length - 3,
            <Box direction="col" gap={2}>
              {owners.slice(3).map((owner) => (
                <Link
                  {...ROW_ACTION_GUARD}
                  className="tw:no-underline"
                  data-testid={`metric-owner-link-${owner.id}`}
                  key={owner.id}
                  to={getOwnerPath(owner)}>
                  <Box align="center" gap={2}>
                    <ProfilePicture
                      displayName={owner.displayName}
                      isTeam={owner.type === EntityType.TEAM}
                      name={owner.name ?? ''}
                      size="xs"
                    />
                    <Typography as="span" size="text-sm">
                      {getEntityName(owner)}
                    </Typography>
                  </Box>
                </Link>
              ))}
            </Box>
          )}
      </Box>
    ) : (
      <span className="tw:text-tertiary">{t('label.empty-dash')}</span>
    );

  const renderExpandToggle = (metric: MetricTreeNode) => {
    const isExpanded = expandedRowKeys.includes(metric.id);

    if (!hasMetricChildren(metric)) {
      // Keep names aligned with the header unless some row has a toggle.
      return hasExpandableRows ? (
        <Box aria-hidden="true" className="tw:size-5 tw:shrink-0" />
      ) : null;
    }

    return (
      <ButtonUtility
        aria-expanded={isExpanded}
        aria-label={
          isExpanded ? t('label.collapse-all') : t('label.expand-all')
        }
        className="tw:shrink-0"
        data-testid={`expand-${metric.id}`}
        icon={isExpanded ? ChevronDown : ChevronRight}
        isLoading={loadingParentIds.includes(metric.id)}
        size="xs"
        onClick={() => toggleExpand(!isExpanded, metric)}
      />
    );
  };

  const renderMetricName = (
    metric: MetricTreeNode,
    depth: number,
    wrap: BoxWrap = 'nowrap'
  ) => (
    <Box
      align="center"
      className={`${getDepthClassName(depth)} tw:min-w-0`}
      data-metric-fqn={metric.fullyQualifiedName}
      gap={2}>
      {renderExpandToggle(metric)}
      <FeaturedIcon
        outlined
        color="brand"
        data-testid={`metric-icon-${metric.id}`}
        icon={BarChart03}
        shape="square"
        size="sm"
        theme="light"
      />
      <Box
        className={classNames('tw:min-w-0', {
          'tw:max-w-64': wrap === 'nowrap',
        })}
        direction="col"
        gap={1}>
        <Link
          className="tw:truncate tw:text-sm tw:font-semibold tw:text-brand-secondary hover:tw:text-brand-secondary_hover"
          data-testid="metric-name"
          title={getEntityName(metric)}
          to={getEntityDetailsPath(
            EntityType.METRIC,
            metric.fullyQualifiedName ?? ''
          )}>
          {getEntityName(metric)}
        </Link>
        <Box align="center" className="tw:font-mono" gap={2} wrap={wrap}>
          {metric.metricType && (
            <Badge
              className={METRIC_TYPE_BADGE_CLASS_NAME}
              color={getMetricTypeBadgeColor(metric.metricType)}
              size="xs"
              type="color">
              {getMetricEnumLabel(t, metric.metricType)}
            </Badge>
          )}
          {metric.granularity && (
            <>
              <Dot aria-hidden className="tw:text-fg-disabled" size="micro" />
              <Typography
                as="span"
                className={METRIC_GRANULARITY_CLASS_NAME}
                size="text-xs"
                weight="semibold">
                {getMetricEnumLabel(t, metric.granularity)}
              </Typography>
            </>
          )}
          {(metric.childrenCount ?? 0) > 0 && (
            <>
              <Dot aria-hidden className="tw:text-fg-disabled" size="micro" />
              <Typography
                as="span"
                className="tw:text-tertiary tw:lowercase"
                data-testid="metric-variant-count"
                size="text-xs">
                {metric.childrenCount}{' '}
                {metric.childrenCount === 1
                  ? t('label.variant')
                  : t('label.variant-plural')}
              </Typography>
            </>
          )}
        </Box>
      </Box>
    </Box>
  );

  const renderGroupName = (
    row: Extract<MetricTableRow, { isGroupRow: true }>
  ) => {
    const isCollapsed = collapsedGroupIds.includes(row.id);

    return (
      <Button
        aria-expanded={!isCollapsed}
        className={[
          'tw:w-full tw:justify-start tw:rounded-none tw:bg-secondary tw:px-4 tw:py-2.5 tw:hover:bg-secondary',
          'tw:[&_[data-text]]:flex tw:[&_[data-text]]:w-full tw:[&_[data-text]]:min-w-0 tw:[&_[data-text]]:items-center tw:[&_[data-text]]:gap-2',
        ].join(' ')}
        color="tertiary"
        data-testid={`metric-group-${row.group.name}`}
        iconLeading={isCollapsed ? ChevronRight : ChevronDown}
        isLoading={loadingGroupIds.includes(row.group.id)}
        size="sm"
        onPress={() => toggleGroup(row.id)}>
        <span className="tw:grid tw:size-7 tw:shrink-0 tw:place-items-center tw:rounded-md tw:bg-utility-purple-50 tw:text-utility-purple-700">
          <Package aria-hidden="true" size={20} />
        </span>
        <Box align="baseline" className="tw:min-w-0 tw:flex-1" gap={2}>
          <Typography
            as="span"
            className="tw:shrink-0 tw:text-primary"
            size="text-sm"
            weight="bold">
            {getEntityName(row.group)}
          </Typography>
          {row.group.description && (
            <Typography
              as="span"
              className="tw:truncate tw:text-tertiary"
              size="text-xs">
              {row.group.description}
            </Typography>
          )}
        </Box>
        <Badge
          className="tw:ml-auto tw:shrink-0 tw:gap-1"
          color="gray"
          size="sm">
          {row.memberCount}
          <span className="tw:lowercase">
            {row.memberCount === 1
              ? t('label.metric')
              : t('label.metric-plural')}
          </span>
        </Badge>
      </Button>
    );
  };

  // An expanded group with no members gets an explicit empty row, so the standalone metric
  // that follows it is not read as one of its members.
  const renderGroupRow = (
    row: Extract<MetricTableRow, { isGroupRow: true }>
  ) => {
    const isEmptyExpandedGroup =
      row.memberCount === 0 &&
      !collapsedGroupIds.includes(row.id) &&
      !loadingGroupIds.includes(row.group.id);

    return (
      <>
        {renderGroupName(row)}
        {isEmptyExpandedGroup && (
          <Typography
            as="p"
            className="tw:py-3 tw:pl-14 tw:text-tertiary"
            data-testid={`metric-group-empty-${row.group.name}`}
            size="text-sm">
            {t('label.no-entity-found', { entity: t('label.metric-plural') })}
          </Typography>
        )}
      </>
    );
  };

  const renderLoadMore = (
    row: Extract<MetricTableRow, { isLoadMoreRow: true }>,
    depth: number
  ) => (
    <Button
      className={getDepthClassName(depth)}
      color="link-color"
      data-testid={
        row.scope === 'group'
          ? `load-more-group-${row.parentId}`
          : `load-more-children-${row.parentId}`
      }
      isLoading={isLoadMoreBusy(row)}
      onPress={() => handleLoadMore(row)}>
      {t('label.show-more-entity', {
        entity: t('label.variant-plural'),
      })}
      {row.remaining > 0 && ` (${row.remaining})`}
    </Button>
  );

  const metricTableColumns: ColumnsType<VisibleMetricTableRow> = [
    {
      key: 'name',
      title: t('label.metric'),
      width: 320,
      render: (_, { row, depth }) =>
        renderMetricName(row as MetricTreeNode, depth),
    },
    {
      key: 'description',
      title: t(METRIC_COLUMN_LABEL_KEYS.description),
      width: 320,
      render: (_, { row }) => {
        const { description } = row as MetricTreeNode;

        return description ? (
          <Box className="tw:max-w-80 tw:whitespace-normal">
            <RichTextEditorPreviewerNew
              clampByLines
              enableSeeMoreVariant={false}
              markdown={description}
              maxLineLength="1"
            />
          </Box>
        ) : (
          <span className="tw:text-tertiary">{t('label.empty-dash')}</span>
        );
      },
    },
    {
      key: 'glossary',
      title: t(METRIC_COLUMN_LABEL_KEYS.glossary),
      width: 220,
      render: (_, { row }) =>
        renderTagBadges(
          getGlossaryTerms((row as MetricTreeNode).tags),
          getGlossaryTermDetailsPath
        ),
    },
    {
      key: 'entityStatus',
      title: t(METRIC_COLUMN_LABEL_KEYS.entityStatus),
      width: 130,
      render: (_, { row }) => (
        <MetricStatusPill status={(row as MetricTreeNode).entityStatus} />
      ),
    },
    {
      key: 'health',
      title: t(METRIC_COLUMN_LABEL_KEYS.health),
      width: 130,
      render: (_, { row }) => (
        <MetricListHealth
          healthState={healthById.get(row.id)}
          metricId={row.id}
        />
      ),
    },
    {
      key: 'owners',
      title: t(METRIC_COLUMN_LABEL_KEYS.owners),
      width: 110,
      render: (_, { row }) => renderOwners((row as MetricTreeNode).owners),
    },
    {
      key: 'tags',
      title: t(METRIC_COLUMN_LABEL_KEYS.tags),
      width: 200,
      render: (_, { row }) =>
        renderTagBadges(
          getTags((row as MetricTreeNode).tags),
          getClassificationTagPath
        ),
    },
    {
      key: 'domains',
      title: t(METRIC_COLUMN_LABEL_KEYS.domains),
      width: 180,
      render: (_, { row }) => {
        const { domains } = row as MetricTreeNode;

        return domains?.length ? (
          <DomainTags domains={domains} maxVisible={2} />
        ) : (
          <span className="tw:text-tertiary">{t('label.empty-dash')}</span>
        );
      },
    },
    {
      key: 'updatedAt',
      title: t(METRIC_COLUMN_LABEL_KEYS.updatedAt),
      width: 130,
      render: (_, { row }) => {
        const { updatedAt } = row as MetricTreeNode;

        return updatedAt
          ? getShortRelativeTime(updatedAt)
          : t('label.empty-dash');
      },
    },
  ];

  const renderFullWidthRow = ({ row, depth }: VisibleMetricTableRow) => {
    if (isGroupRow(row)) {
      return renderGroupRow(row);
    }
    if (isLoadMoreRow(row)) {
      return (
        <Box className="tw:px-4 tw:py-2" justify="center">
          {renderLoadMore(row, depth)}
        </Box>
      );
    }

    return null;
  };

  const getMetricRowClassName = ({ row }: VisibleMetricTableRow) => {
    if (isGroupRow(row)) {
      return 'tw:h-auto tw:bg-secondary tw:hover:bg-secondary';
    }

    return isLoadMoreRow(row) ? 'tw:h-auto' : 'tw:cursor-pointer';
  };

  const renderMetricCardMetadata = (metric: MetricTreeNode) => (
    <>
      {visibleColumns.includes('description') &&
        (metric.description ? (
          <RichTextEditorPreviewerNew
            clampByLines
            enableSeeMoreVariant={false}
            markdown={metric.description}
            maxLineLength="3"
          />
        ) : (
          <span className="tw:text-tertiary">{t('label.empty-dash')}</span>
        ))}
      <Box className="tw:flex-wrap" gap={3}>
        {visibleColumns.includes('entityStatus') && (
          <MetricStatusPill status={metric.entityStatus} />
        )}
        {visibleColumns.includes('health') && (
          <MetricListHealth
            healthState={healthById.get(metric.id)}
            metricId={metric.id}
          />
        )}
        {visibleColumns.includes('owners') && renderOwners(metric.owners)}
      </Box>
      {visibleColumns.includes('glossary') &&
        renderTagBadges(
          getGlossaryTerms(metric.tags),
          getGlossaryTermDetailsPath,
          'wrap'
        )}
      {visibleColumns.includes('tags') &&
        renderTagBadges(getTags(metric.tags), getClassificationTagPath, 'wrap')}
      {visibleColumns.includes('updatedAt') && (
        <span className="tw:text-xs tw:text-tertiary">
          {metric.updatedAt
            ? getShortRelativeTime(metric.updatedAt)
            : t('label.empty-dash')}
        </span>
      )}
    </>
  );

  // Card view carries its own checkbox because selection lives on the Table in the other view, and
  // card is the default below 768px — without this the bulk-edit and bulk-delete controls, which
  // only appear once something is selected, were unreachable on a phone.
  const renderMetricCard = (metric: MetricTreeNode, depth: number) => (
    <Card
      className={depth > 0 ? 'tw:border-l-4 tw:border-l-brand' : ''}
      data-metric-fqn={metric.fullyQualifiedName}
      data-testid={`metric-card-${metric.id}`}
      key={metric.id}
      size="sm">
      <Card.Content>
        <Box direction="col" gap={4}>
          <Box align="center" gap={2}>
            {selectableMetricIds.includes(metric.id) && (
              <Checkbox
                aria-label={t('label.select-entity', {
                  entity: getEntityName(metric),
                })}
                className="tw:shrink-0"
                data-testid={`select-metric-card-${metric.id}`}
                isDisabled={isMetricsBusy}
                isSelected={selectedMetricIds.includes(metric.id)}
                onChange={(isSelected) =>
                  toggleMetricSelection(metric.id, isSelected)
                }
              />
            )}
            {renderMetricName(metric, depth, 'wrap')}
          </Box>
          {renderMetricCardMetadata(metric)}
        </Box>
      </Card.Content>
    </Card>
  );

  const renderCardRow = ({ row, depth }: (typeof visibleRows)[number]) => {
    if (isGroupRow(row)) {
      return (
        <Card
          className="tw:lg:col-span-2"
          data-testid={`metric-group-card-${row.group.name}`}
          key={row.id}
          size="sm">
          <Card.Content>{renderGroupRow(row)}</Card.Content>
        </Card>
      );
    }

    if (isLoadMoreRow(row)) {
      return (
        <Box className="tw:lg:col-span-2 tw:py-2" justify="center" key={row.id}>
          {renderLoadMore(row, depth)}
        </Box>
      );
    }

    return renderMetricCard(row, depth);
  };

  const renderCards = () => (
    <Box
      className="tw:grid tw:grid-cols-1 tw:gap-3 tw:p-4 tw:lg:grid-cols-2"
      data-testid="metric-card-view">
      {visibleRows.map(renderCardRow)}
    </Box>
  );

  const renderPagination = () =>
    totalMetrics > 0 ? (
      <Box
        aria-label={t('label.page')}
        className="tw:border-t tw:border-secondary tw:px-4 tw:py-3"
        justify="between"
        role="navigation">
        <Button
          color="secondary"
          data-testid="metric-page-previous"
          isDisabled={page <= 1 || isMetricsBusy}
          onPress={() => setPage(page - 1)}>
          {t('label.previous')}
        </Button>
        <span
          className="tw:text-sm tw:text-tertiary tw:tabular-nums"
          data-testid="metric-page-indicator">
          {t('label.page')} {page} {t('label.of-lowercase')} {totalPages}
        </span>
        <Button
          color="secondary"
          data-testid="metric-page-next"
          isDisabled={page >= totalPages || isMetricsBusy}
          onPress={() => setPage(page + 1)}>
          {t('label.next')}
        </Button>
      </Box>
    ) : null;

  const renderLoading = () => (
    <Box
      aria-label={t('label.loading')}
      className="tw:p-4"
      data-testid="metric-list-loading"
      direction="col"
      gap={3}
      role="status">
      {[0, 1, 2, 3].map((row) => (
        <Skeleton height={56} key={row} variant="rounded" />
      ))}
    </Box>
  );

  const renderEmpty = () => {
    const isUnfiltered = !searchText && !statusFilter && !hasQuickFilters;

    return (
      // Anchors the absolutely positioned placeholder and gives it room to lay out.
      <Box
        className="tw:relative tw:flex-1 tw:min-h-110 tw:p-4"
        justify="center">
        {searchText && <NoSearchResultsPlaceholder />}
        {!searchText && isUnfiltered && (
          <FeaturesPlaceholder
            actions={
              permission.Create
                ? [
                    {
                      key: 'new-metric',
                      label: t('label.new-metric'),
                      color: 'primary',
                      iconLeading: Plus,
                      onPress: () => openMetricCreateDrawer(),
                    },
                  ]
                : undefined
            }
            description={t('message.metric-empty-state-description')}
            features={[
              {
                key: 'define',
                icon: <FileCheck03 className="tw:text-fg-brand-primary" />,
                title: t('label.define-it'),
                description: t('message.metric-define-it-description'),
              },
              {
                key: 'action',
                icon: <CursorClick01 className="tw:text-fg-warning-primary" />,
                title: t('label.define-the-action'),
                description: t('message.metric-define-action-description'),
              },
              {
                key: 'owner',
                icon: <User01 className="tw:text-fg-success-primary" />,
                title: t('label.assign-an-owner'),
                description: t('message.metric-assign-owner-description'),
              },
            ]}
            title={t('message.metric-empty-state-title')}
          />
        )}
        {!searchText && !isUnfiltered && (
          <NoFilteredResultsPlaceholder
            description={t('message.no-results-for-filters-description')}
            title={t('label.no-data')}
          />
        )}
      </Box>
    );
  };

  const renderError = () => (
    <Box className="tw:flex-1 tw:min-h-0 tw:p-6" justify="center">
      <Card data-testid="metric-list-error" size="sm">
        <Card.Content>
          <Box align="center" direction="col" gap={3}>
            <Typography className="tw:text-error-primary" size="text-sm">
              <span role="alert">
                {getErrorText(listingError as AxiosError, listingErrorMessage)}
              </span>
            </Typography>
            <Button color="secondary" onPress={handleRetry}>
              {t('label.try-again')}
            </Button>
          </Box>
        </Card.Content>
      </Card>
    </Box>
  );

  const renderHeader = (actions?: ReactNode) => (
    <PageLayout.PageHeader
      actions={actions}
      data-testid="metric-list-header"
      subtitle={t('message.metric-description')}
      title={t('label.metric-plural')}
      variant={isAiMode ? 'gradient' : 'flat'}
    />
  );

  const renderMetricActions = () => (
    <Box align="center" gap={2}>
      {permission.Create && (
        <LimitWrapper resource="metric">
          <Button
            color="primary"
            data-testid="create-metric"
            iconLeading={Plus}
            size="sm"
            onPress={() => openMetricCreateDrawer()}>
            {t('label.add-entity', { entity: t('label.metric') })}
          </Button>
        </LimitWrapper>
      )}
      {permissionFlags.canEditAll && (
        <Dropdown.Root
          isOpen={isMetricActionsOpen}
          onOpenChange={setIsMetricActionsOpen}>
          <Dropdown.DotsButton
            aria-label={t('label.action-plural')}
            data-testid="metric-actions"
          />
          <Dropdown.Popover>
            <Dropdown.Menu
              onAction={(key) => {
                if (key === 'export') {
                  handleExport();
                } else if (key === 'import') {
                  handleImport();
                }
              }}>
              <Dropdown.Item
                icon={Download01}
                id="export"
                isDisabled={isExporting}
                label={t('label.export')}
              />
              <Dropdown.Item
                icon={UploadCloud01}
                id="import"
                label={t('label.import')}
              />
            </Dropdown.Menu>
          </Dropdown.Popover>
        </Dropdown.Root>
      )}
    </Box>
  );

  const renderSelectionOrSearch = () => {
    if (selectedMetricIds.length === 0) {
      return (
        <Input
          autoComplete="off"
          className="tw:w-full tw:sm:max-w-84"
          data-testid="metric-search"
          icon={Search}
          placeholder={t('label.search-entity', {
            entity: t('label.metric-plural'),
          })}
          value={searchText}
          wrapperClassName="tw:w-full tw:sm:max-w-84"
          onChange={handleSearchTextChange}
        />
      );
    }

    return (
      <Box align="center" className="tw:w-full tw:flex-wrap" gap={3}>
        <Badge color="brand" size="sm">
          {selectedMetricIds.length} {t('label.selected-lowercase')}
        </Badge>
        <Button
          color="link-gray"
          data-testid="clear-metric-selection"
          iconLeading={XClose}
          onPress={() => setSelectedMetrics([])}>
          {t('label.clear')}
        </Button>
        {permissionFlags.canEditAll && (
          <Button
            className="tw:text-brand-primary! tw:hover:text-brand-primary! tw:*:data-icon:text-utility-brand-600!"
            color="link-color"
            data-testid="bulk-edit-metric"
            iconLeading={Edit01}
            onPress={handleBulkEdit}>
            {t('label.bulk-edit-count', {
              count: selectedMetricIds.length,
            })}
          </Button>
        )}
        {permission.Delete && (
          <Button
            color="link-destructive"
            data-testid="bulk-delete-metric"
            iconLeading={Trash01}
            onPress={() => setIsDeleteDialogOpen(true)}>
            {t('label.delete')}
          </Button>
        )}
      </Box>
    );
  };

  const renderUnselectedFilters = () => {
    if (selectedMetricIds.length > 0) {
      return null;
    }

    const expandAction = areAllGroupsExpanded ? collapseAll : expandAll;
    const expandLabel = areAllGroupsExpanded
      ? t('label.collapse-all')
      : t('label.expand-all');

    return (
      <>
        {/* Bulk edit's "filtered" scope only re-applies search and status, so it would edit
            metrics the quick filters hide. */}
        {permissionFlags.canEditAll && !hasQuickFilters && (
          <>
            <Button
              className="tw:focus-visible:outline-none! tw:focus-visible:bg-brand-primary_alt"
              color="link-color"
              data-testid="bulk-edit-metric"
              iconLeading={Edit01}
              onPress={handleBulkEdit}>
              {t('label.bulk-edit-all')}
            </Button>
            <Divider className="tw:h-5" orientation="vertical" />
          </>
        )}
        {isTreeMode && hasGroups && (
          <>
            <Button
              color="link-gray"
              data-testid="toggle-expand-all"
              iconLeading={Rows03}
              onPress={expandAction}>
              {expandLabel}
            </Button>
            <Divider className="tw:h-5" orientation="vertical" />
          </>
        )}
      </>
    );
  };

  const renderViewModeControl = () => (
    <ButtonGroup
      aria-label={t('label.view')}
      selectedKeys={new Set([viewMode])}
      size="sm"
      onSelectionChange={(keys) => {
        const nextMode = Array.from(keys)[0];
        if (nextMode === 'card' || nextMode === 'table') {
          handleViewModeChange(nextMode);
        }
      }}>
      <ButtonGroupItem
        aria-label={t('label.table')}
        data-testid="metric-table-view-button"
        iconLeading={Rows03}
        id="table"
      />
      <ButtonGroupItem
        aria-label={t('label.card')}
        data-testid="metric-card-view-button"
        iconLeading={Grid01}
        id="card"
      />
    </ButtonGroup>
  );

  const renderColumnControl = (columnCustomize: ReactNode) => {
    if (selectedMetricIds.length > 0 || !columnCustomize) {
      return null;
    }

    return (
      <>
        <Divider className="tw:h-5" orientation="vertical" />
        {columnCustomize}
      </>
    );
  };

  const renderToolbar = (columnCustomize: ReactNode = null) => (
    <Box
      align="center"
      className="tw:flex-col tw:sm:flex-row tw:sm:flex-nowrap"
      data-testid="metric-list-toolbar"
      gap={3}
      justify="between">
      {renderSelectionOrSearch()}
      <Box
        align="center"
        className="tw:w-full tw:flex-wrap tw:sm:w-auto tw:sm:flex-nowrap"
        gap={3}
        justify="end">
        {renderUnselectedFilters()}
        {renderViewModeControl()}
        {renderColumnControl(columnCustomize)}
      </Box>
    </Box>
  );

  const renderToolbarWithFilters = (columnCustomize: ReactNode = null) => (
    <Box
      className="tw:border-b tw:border-secondary tw:px-4 tw:py-3"
      direction="col"
      gap={3}>
      {renderToolbar(columnCustomize)}
      {selectedMetricIds.length === 0 && (
        <>
          <Box data-testid="metric-list-filters">{quickFilters}</Box>
          {filterSelectionDisplay}
        </>
      )}
    </Box>
  );

  const isPlaceholderState = getIsPlaceholderState({
    hasError: Boolean(listingError),
    isMetricsPending,
    isSearchPending: isSearchTextPending,
    rowCount: rows.length,
  });

  const isEmptyList = getIsEmptyListState({
    hasError: Boolean(listingError),
    isMetricsPending,
    isSearchPending: isSearchTextPending,
    rowCount: rows.length,
  });

  const getTablePlaceholder = () => {
    if (listingError) {
      return renderError();
    }

    return isEmptyList ? renderEmpty() : renderLoading();
  };

  const renderTable = () => {
    const isPlaceholder =
      isPlaceholderState || isMetricsPending || isSearchTextPending;

    return (
      <TableV2<VisibleMetricTableRow>
        aria-label={t('label.metric-plural')}
        cellClassName="tw:px-2 tw:py-3 tw:align-middle tw:whitespace-nowrap tw:overflow-hidden"
        // Empty: hide the header and stretch the placeholder row to the card.
        // TableV2 stays mounted so the toolbar's search input keeps focus.
        className={isEmptyList ? 'tw:h-full tw:[&_thead]:hidden' : undefined}
        columns={metricTableColumns}
        containerClassName="tw:border-0 tw:rounded-none tw:flex tw:flex-col tw:flex-1 tw:min-h-0 tw:[&_th]:whitespace-nowrap"
        data-testid="metric-list-table"
        dataSource={isPlaceholder ? [] : visibleRows}
        defaultVisibleColumns={DEFAULT_VISIBLE_METRIC_COLUMNS}
        entityType={METRIC_TABLE_PREFERENCE_KEY}
        fullWidthRowRender={renderFullWidthRow}
        locale={{ emptyText: getTablePlaceholder() }}
        // The empty placeholder owns spacing in both list and card views.
        paddedEmptyState={!isEmptyList}
        pagination={false}
        renderToolbar={renderToolbarWithFilters}
        rowClassName={getMetricRowClassName}
        rowKey={({ row }) => row.id}
        rowSelection={{
          selectedRowKeys: selectedMetricIds,
          getCheckboxProps: ({ row }) => ({
            disabled: isSyntheticRow(row) || isMetricsBusy,
          }),
          onChange: (keys) => setSelectedMetricIds(keys.map(String)),
          preserveSelectedRowKeys: true,
        }}
        // Fixed layout so each page's content cannot resize the columns (they jumped between
        // pages); `min-content` keeps the table at least as wide as its visible columns, so it
        // scrolls sideways instead of squeezing them.
        scroll={{ x: 'min-content' }}
        scrollContainerClassName={isEmptyList ? 'tw:flex-1' : undefined}
        size="small"
        staticVisibleColumns={METRIC_STATIC_COLUMNS}
        tableLayout="fixed"
        onRowAction={handleMetricRowAction}
      />
    );
  };

  const renderListingContent = () => {
    if (viewMode === 'table') {
      return renderTable();
    }
    if (listingError) {
      return renderError();
    }
    if (isMetricsPending || isSearchTextPending) {
      return renderLoading();
    }
    if (rows.length === 0) {
      return renderEmpty();
    }

    return renderCards();
  };

  const renderListCard = () => (
    <Card
      // The card clips (overflow-hidden), so with rows it must not shrink to
      // the viewport or the content region has nothing to scroll.
      className={
        isPlaceholderState
          ? 'tw:flex tw:flex-col tw:flex-1 tw:min-h-0'
          : 'tw:shrink-0'
      }
      size="sm">
      {viewMode === 'card' && renderToolbarWithFilters()}
      <span aria-live="polite" className="tw:sr-only">
        {isMetricsBusy || isSearchTextPending
          ? t('label.loading')
          : `${totalMetrics} ${t('label.result-plural')}`}
      </span>
      {renderListingContent()}
      {!listingError && !isMetricsPending && renderPagination()}
    </Card>
  );

  const renderAccessibleList = () => {
    if (!hasViewPermission && !listingError) {
      return (
        <Card>
          <Card.Content>
            <Typography className="tw:text-tertiary" size="text-sm">
              {t('message.no-permission-to-view')}
            </Typography>
          </Card.Content>
        </Card>
      );
    }

    return renderListCard();
  };

  if (isPermissionPending) {
    return (
      <PageLayout data-testid="metric-list-page">
        <DocumentTitle title={t('label.metric-plural')} />
        {renderHeader()}
        <PageLayout.Content className={contentClassName}>
          {renderLoading()}
        </PageLayout.Content>
      </PageLayout>
    );
  }

  return (
    <PageLayout data-testid="metric-list-page">
      <DocumentTitle title={t('label.metric-plural')} />
      {renderHeader(renderMetricActions())}
      <PageLayout.Content className={contentClassName}>
        {renderAccessibleList()}
        <ModalOverlay
          isDismissable
          isOpen={isDeleteDialogOpen}
          onOpenChange={setIsDeleteDialogOpen}>
          <Modal>
            <Dialog
              showCloseButton
              title={t('label.delete-entity', {
                entity: t('label.metric-plural'),
              })}
              onClose={() => setIsDeleteDialogOpen(false)}>
              <Dialog.Content>
                <Box direction="col" gap={3}>
                  <Badge color="brand" size="sm">
                    {selectedMetricIds.length} {t('label.selected-lowercase')}
                  </Badge>
                  <Typography className="tw:text-secondary" size="text-sm">
                    {t('message.delete-metrics-warning')}
                  </Typography>
                </Box>
              </Dialog.Content>
              <Dialog.Footer>
                <Button
                  color="secondary"
                  onPress={() => setIsDeleteDialogOpen(false)}>
                  {t('label.cancel')}
                </Button>
                <Button
                  color="primary-destructive"
                  data-testid="confirm-button"
                  isLoading={isDeletingMetrics}
                  onPress={handleBulkDelete}>
                  {t('label.delete')}
                </Button>
              </Dialog.Footer>
            </Dialog>
          </Modal>
        </ModalOverlay>
        {metricCreateDrawer}
      </PageLayout.Content>
    </PageLayout>
  );
};

export default MetricListPage;
