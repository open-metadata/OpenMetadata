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
import {
  Box,
  Button,
  ButtonGroup,
  ButtonGroupItem,
  Divider,
  Dropdown,
} from '@openmetadata/ui-core-components';
import {
  All,
  CheckCircle02,
  FilterLines,
  ListConversation,
  SuccessfulTests,
  Task as TaskIcon,
  TotalOccurrences,
  UserSquare,
} from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import classNames from 'classnames';
import { isEmpty } from 'lodash';
import {
  lazy,
  useCallback,
  useEffect,
  useLayoutEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import { useLocation, useNavigate } from 'react-router-dom';
import {
  COMMON_ICON_STYLES,
  DEFAULT_DOMAIN_VALUE,
  ICON_DIMENSION,
} from '../../../constants/constants';
import { FEED_COUNT_INITIAL_DATA } from '../../../constants/entity.constants';
import { ClientErrors } from '../../../enums/Axios.enum';
import { EntityTabs, EntityType } from '../../../enums/entity.enum';
import { FeedFilter } from '../../../enums/mydata.enum';
import { ActivityEvent } from '../../../generated/entity/activity/activityEvent';
import { Conversation } from '../../../generated/entity/feed/conversation';
import { ConversationFilterType } from '../../../generated/type/conversationFilterType';
import { useAuth } from '../../../hooks/authHooks';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { useIsAiMode } from '../../../hooks/useAppMode';
import { useDomainStore } from '../../../hooks/useDomainStore';
import { useEntityFeedLink } from '../../../hooks/useEntityFeedLink';
import { useFqn } from '../../../hooks/useFqn';
import { FeedCounts } from '../../../interface/feed.interface';
import { getEntityActivityByFqn } from '../../../rest/activityAPI';
import { listConversations } from '../../../rest/conversationsAPI';
import { getTaskCounts, Task, TaskStatusGroup } from '../../../rest/tasksAPI';
import { getCountBadge } from '../../../utils/EntityDisplayPureUtils';
import {
  getEntityFeedLink,
  getEntityUserLink,
} from '../../../utils/EntityPureUtils';
import entityUtilClassBase from '../../../utils/EntityUtilClassBase';
import { getFeedTotalCount } from '../../../utils/FeedUtilsPure';
import { getTaskEntityType } from '../../../utils/TaskUtils';
import { showErrorToast } from '../../../utils/ToastUtils';
import { useRequiredParams } from '../../../utils/useRequiredParams';
import ActivityDateFilter from '../../activity-feed/ActivityFeed/ActivityDateFilter';
import { useActivityDatePresetParam } from '../../activity-feed/ActivityFeed/useActivityDatePresetParam';
import withSuspenseFallback from '../../AppRouter/withSuspenseFallback';
import NoDataPlaceholder from '../../common/EmptyPlaceholder/NoDataPlaceholder';
import PermissionPlaceholder from '../../common/EmptyPlaceholder/PermissionPlaceholder';
import SomethingWentWrongPlaceholder from '../../common/EmptyPlaceholder/SomethingWentWrongPlaceholder';
import Loader from '../../common/Loader/Loader';
import ActivityFeedListV1New from '../ActivityFeedList/ActivityFeedListV1New.component';
import TaskListV1 from '../ActivityFeedList/TaskListV1.component';
import FeedPanelBodyV1New from '../ActivityFeedPanel/FeedPanelBodyV1New';
import { useActivityFeedProvider } from '../ActivityFeedProvider/ActivityFeedProvider';
import { FeedList } from '../ActivityFeedProvider/useFeedLists';
import './activity-feed-tab.less';
import {
  ActivityFeedLayoutType,
  ActivityFeedTabLeftPanelProps,
  ActivityFeedTabListProps,
  ActivityFeedTabProps,
  ActivityFeedTabRightPanelProps,
  ActivityFeedTabs,
  TaskFilterBarProps,
} from './ActivityFeedTab.interface';
import { isListLoadFailed } from './ActivityFeedTab.utils';
import { useActivityFeedTabLists } from './useActivityFeedTabLists';

const ActivityFeedEntityTab = withSuspenseFallback(
  lazy(() => import('../../activity-feed/ActivityFeed/ActivityFeedEntityTab'))
);
const TaskTabNew = withSuspenseFallback(
  lazy(() =>
    import('../../Entity/Task/TaskTab/TaskTabNew.component').then((m) => ({
      default: m.TaskTabNew,
    }))
  )
);

/**
 * The three task-count scopes: my own profile counts every task visible to me,
 * another user's profile counts what is assigned to them, and an entity page
 * counts what is about that entity. The withDomainFilter interceptor applies the pick to the
 * user scopes only, so each count matches the list it labels.
 */
const getTaskCountParams = ({
  isUserEntity,
  isCurrentUserProfile,
  fqn,
}: {
  isUserEntity: boolean;
  isCurrentUserProfile: boolean;
  fqn: string;
}) => {
  if (!isUserEntity) {
    return { aboutEntity: fqn, view: 'entity' as const };
  }

  return isCurrentUserProfile
    ? { view: 'visible' as const }
    : { assignee: fqn };
};

/**
 * The badge counts the tab needs, all independent of each other: an entity page
 * counts its conversations and its activity stream, a user page counts the
 * conversations they own or follow plus the ones mentioning them.
 */
const startFeedCountRequests = ({
  isUserEntity,
  entityType,
  fqn,
  userId,
  domain,
  startTs,
}: {
  isUserEntity: boolean;
  entityType: EntityType;
  fqn: string;
  userId?: string;
  domain?: string;
  // The Activity window's start, so the badges count what the lists show.
  startTs: number;
}) => ({
  conversations: listConversations(
    isUserEntity
      ? {
          entityLink: getEntityUserLink(fqn),
          filterType: ConversationFilterType.OwnerOrFollows,
          userId,
          startTs,
          limit: 1,
        }
      : {
          entityLink: getEntityFeedLink(entityType, fqn),
          includeFields: true,
          startTs,
          limit: 1,
        }
  ),
  mentions: isUserEntity
    ? listConversations({
        filterType: ConversationFilterType.Mentions,
        userId,
        startTs,
        limit: 1,
      })
    : undefined,
  activity: isUserEntity
    ? undefined
    : getEntityActivityByFqn(entityType, fqn, {
        startTs,
        limit: 0,
        domain,
      }),
});

const ActivityFeedTabLeftPanel = ({
  activeTab,
  countData,
  isTaskActiveTab,
  isUserEntity,
  layoutType,
  taskFilter,
  onTabChange,
}: ActivityFeedTabLeftPanelProps) => {
  const { t } = useTranslation();

  if (layoutType !== ActivityFeedLayoutType.THREE_PANEL) {
    return null;
  }

  const items = [
    {
      key: ActivityFeedTabs.ALL,
      icon: All,
      label: t('label.all'),
      countTestId: 'left-panel-all-count',
      count: isUserEntity
        ? null
        : getCountBadge(
            (countData?.conversationCount ?? 0) +
              (countData?.activityCount ?? 0),
            '',
            activeTab === ActivityFeedTabs.ALL,
            true
          ),
    },
    {
      key: ActivityFeedTabs.TASKS,
      icon: TaskIcon,
      label: t('label.task-plural'),
      countTestId: 'left-panel-task-count',
      count: getCountBadge(
        taskFilter === TaskStatusGroup.Open
          ? countData?.openTaskCount
          : countData?.closedTaskCount,
        '',
        isTaskActiveTab,
        true
      ),
    },
  ];
  const selectedKey =
    activeTab === ActivityFeedTabs.ALL
      ? ActivityFeedTabs.ALL
      : ActivityFeedTabs.TASKS;

  return (
    <nav
      aria-label={t('label.activity-feed-plural')}
      className="left-container tw:bg-surface"
      data-testid="global-setting-left-panel">
      <ul className="tw:m-0 tw:list-none tw:p-0 tw:pt-2">
        {items.map(({ key, icon: Icon, label, countTestId, count }) => {
          const isSelected = key === selectedKey;

          return (
            <li className="tw:mt-0.5" key={key}>
              <button
                aria-current={isSelected ? 'page' : undefined}
                className={classNames(
                  'tw:relative tw:flex tw:h-10 tw:w-full tw:cursor-pointer tw:items-center tw:justify-between tw:overflow-hidden',
                  'tw:border-0 tw:px-4 tw:text-left tw:text-sm tw:transition-colors tw:hover:text-fg-brand-primary',
                  'tw:outline-focus-ring tw:focus-visible:outline-2 tw:focus-visible:-outline-offset-2',
                  isSelected
                    ? [
                        // antd inline Menu's selected look: brand tint + 3px left bar.
                        'tw:bg-utility-brand-100 tw:font-semibold tw:text-fg-brand-primary tw:dark:bg-brand-primary',
                        'tw:after:absolute tw:after:inset-y-0 tw:after:left-0 tw:after:w-0.75 tw:after:bg-fg-brand-primary',
                      ]
                    : 'tw:bg-transparent tw:text-primary'
                )}
                data-testid={`activity-feed-left-panel-${key}`}
                type="button"
                onClick={() => onTabChange(key)}>
                <span className="tw:flex tw:items-center tw:gap-2">
                  <Icon style={COMMON_ICON_STYLES} {...ICON_DIMENSION} />
                  <span>{label}</span>
                </span>
                <span data-testid={countTestId}>{count}</span>
              </button>
            </li>
          );
        })}
      </ul>
    </nav>
  );
};

const TaskFilterBar = ({
  countData,
  isMentionTabSelected,
  isVisible,
  taskFilter,
  taskFilterOptions,
  taskToggle,
}: TaskFilterBarProps) => {
  const { t } = useTranslation();

  if (!isVisible) {
    return null;
  }

  const filterLabel =
    taskFilter === TaskStatusGroup.Open
      ? `${t('label.open')} (${countData?.openTaskCount ?? 0})`
      : `${t('label.closed')} (${countData?.closedTaskCount ?? 0})`;

  return (
    <div className="d-flex gap-4 task-filter-container justify-between items-center tw:flex-wrap">
      <Dropdown.Root>
        <Button
          color="secondary"
          data-testid="user-profile-page-task-filter-icon"
          iconLeading={FilterLines}
          isDisabled={isMentionTabSelected}
          size="sm">
          {filterLabel}
        </Button>
        <Dropdown.Popover
          className="task-tab-custom-dropdown"
          placement="bottom start">
          <Dropdown.Menu
            selectedKeys={[taskFilter]}
            onAction={(key) =>
              taskFilterOptions.find((option) => option.key === key)?.onClick()
            }>
            {taskFilterOptions.map(({ key, label, textValue }) => (
              <Dropdown.Item
                unstyled
                className="task-tab-filter-menu-item tw:cursor-pointer tw:outline-focus-ring tw:data-focus-visible:outline-2 tw:data-focus-visible:-outline-offset-2 tw:data-hovered:bg-primary_hover"
                id={key}
                key={key}
                textValue={textValue}>
                {label}
              </Dropdown.Item>
            ))}
          </Dropdown.Menu>
        </Dropdown.Popover>
      </Dropdown.Root>
      {taskToggle}
    </div>
  );
};

/** The Activity window's preset, for the lists that have one: All and Mentions. */
const ActivityDateBar = ({
  isVisible,
  preset,
  onChange,
}: {
  isVisible: boolean;
  preset?: string;
  onChange: (preset: string) => void;
}) =>
  isVisible ? (
    <div className="tw:flex tw:justify-end">
      <ActivityDateFilter value={preset} onChange={onChange} />
    </div>
  ) : null;

// Below a list that has more, once idle; a failed list with no rows shows its error.
const LoadMoreButton = ({
  hasRows,
  list: { error, hasMore, isBusy, loadMore },
}: {
  hasRows: boolean;
  list: Pick<FeedList<unknown>, 'error' | 'hasMore' | 'isBusy' | 'loadMore'>;
}) => {
  const { t } = useTranslation();
  const canLoadMore = (hasRows || !error) && hasMore && !isBusy;

  return canLoadMore ? (
    <Button
      className="tw:mx-auto tw:my-3"
      color="secondary"
      data-testid="load-more"
      size="sm"
      onClick={loadMore}>
      {t('label.load-more')}
    </Button>
  ) : null;
};

/**
 * The Tasks sub-tab renders the task list; All and Mentions render conversations,
 * and only All also renders activity events. `isTaskListTab` is the single
 * predicate the parent uses for both this switch and which fetcher runs.
 */
const ActivityFeedTabList = ({
  activityEvents,
  emptyPlaceholderText,
  emptyPlaceholderDescription,
  entityThread,
  isAllTab,
  isFirstLoad,
  isFullWidth,
  isTaskListTab,
  loading,
  selectedActivity,
  selectedTask,
  selectedThread,
  tasks,
  onActivityClick,
  onAfterClose,
  onFeedClick,
  onPanelResize,
  onTaskClick,
}: ActivityFeedTabListProps) => {
  // The list is emptied while a first-page fetch is in flight, so the loader has
  // to cover that window or the cleared list shows its empty placeholder.
  const isReplacingList = isFirstLoad && loading;

  if (isTaskListTab) {
    return (
      <TaskListV1
        activeFeedId={selectedTask?.id}
        emptyPlaceholderDescription={emptyPlaceholderDescription}
        emptyPlaceholderText={emptyPlaceholderText}
        handlePanelResize={onPanelResize}
        isFullWidth={isFullWidth}
        isLoading={isReplacingList}
        selectedTask={selectedTask}
        taskList={tasks}
        onAfterClose={onAfterClose}
        onTaskClick={onTaskClick}
      />
    );
  }

  return (
    <ActivityFeedListV1New
      activeFeedId={selectedActivity?.id ?? selectedThread?.id}
      activityList={isAllTab ? activityEvents : undefined}
      emptyPlaceholderDescription={emptyPlaceholderDescription}
      emptyPlaceholderText={emptyPlaceholderText}
      feedList={entityThread}
      handlePanelResize={onPanelResize}
      isForFeedTab={false}
      isLoading={isReplacingList}
      selectedActivity={selectedActivity}
      selectedThread={selectedThread}
      showThread={false}
      onActivityClick={onActivityClick}
      onFeedClick={onFeedClick}
    />
  );
};

/**
 * The list's empty placeholder, or why it is empty when its fetch failed: a
 * failure must not read as "no tasks".
 */
// Rendered in place of the list, not as its empty text: the list wraps that
// text in a legacy illustration the core placeholder would sit on top of.
const ActivityFeedListError = ({
  error,
  isTaskList,
  onRetry,
}: {
  error: AxiosError;
  isTaskList: boolean;
  onRetry: () => void;
}) => {
  const { t } = useTranslation();
  const entity = isTaskList ? t('label.task-plural') : t('label.activity-feed');

  return (
    <Box className="tw:relative tw:min-h-[calc(100vh_-_24rem)] tw:w-full">
      {error.response?.status === ClientErrors.FORBIDDEN ? (
        <PermissionPlaceholder
          permissionValue={t('label.view-entity', { entity })}
        />
      ) : (
        <SomethingWentWrongPlaceholder
          description={t('server.entity-fetch-error', { entity })}
          onReload={onRetry}
        />
      )}
    </Box>
  );
};

const ActivityFeedTabRightPanel = ({
  content,
  hasSelection,
  isFullWidth,
  layoutType,
  loader,
  loading,
  placeholder,
  placeholderDescription,
}: ActivityFeedTabRightPanelProps) => {
  const isThreePanel = layoutType === ActivityFeedLayoutType.THREE_PANEL;

  return (
    <>
      {isThreePanel && <Divider color="primary" orientation="vertical" />}

      <div
        className={classNames('right-container', {
          'hide-panel': isFullWidth,
          'three-panel-layout': isThreePanel,
        })}>
        {loader}
        {hasSelection && !loading
          ? content
          : !loading && (
              <div className="p-x-md no-data-placeholder-container-right-panel d-flex justify-center items-center h-full">
                <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
                  <NoDataPlaceholder
                    data-testid="no-data-placeholder"
                    description={placeholderDescription}
                    icon={
                      <ListConversation
                        className="tw:text-utility-gray-500"
                        size={140}
                      />
                    }
                    title={placeholder}
                  />
                </div>
              </div>
            )}
      </div>
    </>
  );
};

const ClassicActivityFeedTab = ({
  bordered = true,
  owners = [],
  columns,
  entityType,
  hasGlossaryReviewer,
  isForFeedTab = true,
  onUpdateFeedCount,
  onUpdateEntityDetails,
  subTab,
  layoutType,
  feedCount,
  urlFqn = '',
}: ActivityFeedTabProps) => {
  const navigate = useNavigate();
  const location = useLocation();
  const { t } = useTranslation();
  const { currentUser } = useApplicationStore();
  const { isAdminUser } = useAuth();
  const activeDomain = useDomainStore((state) => state.activeDomain);
  const { fqn: hookFqn } = useFqn();
  const fqn = hookFqn || urlFqn || '';
  const { subTab: activeTab = subTab } = useRequiredParams<{
    tab: EntityTabs;
    subTab: ActivityFeedTabs;
  }>();
  const [taskFilter, setTaskFilter] = useState<TaskStatusGroup>(
    TaskStatusGroup.Open
  );
  const [isFullWidth, setIsFullWidth] = useState<boolean>(false);
  const [countData, setCountData] = useState<{
    loading: boolean;
    data: FeedCounts;
  }>({
    loading: false,
    data: FEED_COUNT_INITIAL_DATA,
  });
  const processedRefreshKeyRef = useRef<number | undefined>(undefined);

  const {
    selectedThread,
    setActiveThread,
    selectedTask,
    setActiveTask,
    userId,
    selectedActivity,
    setActiveActivity,
  } = useActivityFeedProvider();

  const isUserEntity = useMemo(
    () => entityType === EntityType.USER,
    [entityType]
  );

  const entityTypeTask = useMemo(
    () => (selectedTask && getTaskEntityType(selectedTask)) ?? EntityType.TABLE,
    [selectedTask]
  );

  const isTaskActiveTab = useMemo(
    () => activeTab === ActivityFeedTabs.TASKS,
    [activeTab]
  );
  const isMentionTabSelected = useMemo(
    () => activeTab === ActivityFeedTabs.MENTIONS,
    [activeTab]
  );

  // Only the Tasks sub-tab renders TaskListV1 off `tasks`; Mentions lists the
  // conversations that mention the user. Keeping the render branch and the fetch
  // branch on a single predicate is what stops them drifting apart again.
  const [dateRange, setDatePreset] = useActivityDatePresetParam();
  const startTs = dateRange.startTs ?? 0;
  const isAllTab = useMemo(
    () => activeTab === ActivityFeedTabs.ALL,
    [activeTab]
  );

  const handleTabChange = useCallback(
    (subTab: string) => {
      if (subTab === activeTab) {
        return;
      }
      navigate(
        entityUtilClassBase.getEntityLink(
          entityType,
          fqn,
          EntityTabs.ACTIVITY_FEED,
          subTab
        ),
        { replace: true }
      );
    },
    [activeTab, entityType, fqn, navigate]
  );

  // Cleared once the new sub-tab has rendered, not in the click: the router
  // applies the navigation in a transition, so a selection cleared before it
  // lands meets the old tab's list, which auto-selects its newest item again.
  // A layout effect, so it lands before the new list's own (passive) effects
  // pick its first item and size the panel; a cached list would lose both.
  const shownTab = useRef(activeTab);
  useLayoutEffect(() => {
    if (shownTab.current === activeTab) {
      return;
    }
    shownTab.current = activeTab;
    setActiveThread();
    setActiveTask();
    setActiveActivity(undefined);
    setIsFullWidth(false);
  }, [activeTab, setActiveThread, setActiveTask, setActiveActivity]);

  const placeholderText = useMemo(() => {
    if (isAllTab) {
      return {
        title: t('message.no-activity-feed-title'),
        description: t('message.no-activity-feed-description'),
      };
    } else if (activeTab === ActivityFeedTabs.MENTIONS) {
      return { description: t('message.no-mentions') };
    } else if (taskFilter === TaskStatusGroup.Closed) {
      return {
        title: t('message.no-closed-tasks-title'),
        description: t('message.no-closed-tasks-description'),
      };
    }

    return {
      title: t('message.no-open-tasks-title'),
      description: t('message.no-open-tasks-description'),
    };
  }, [activeTab, isAllTab, taskFilter, t]);

  const handleFeedCount = useCallback(
    (data: FeedCounts) => {
      setCountData((prev) => ({ ...prev, data }));
      onUpdateFeedCount?.(data);
    },
    [onUpdateFeedCount]
  );

  const fetchFeedsCount = useCallback(async () => {
    setCountData((prev) => ({ ...prev, loading: true }));
    try {
      const domain =
        activeDomain !== DEFAULT_DOMAIN_VALUE ? activeDomain : undefined;
      const isCurrentUserProfile =
        isUserEntity &&
        Boolean(fqn) &&
        [currentUser?.name, currentUser?.fullyQualifiedName].includes(fqn);
      const taskCountParams = getTaskCountParams({
        isUserEntity,
        isCurrentUserProfile,
        fqn,
      });
      const countRequests = startFeedCountRequests({
        isUserEntity,
        entityType,
        fqn,
        userId,
        domain,
        startTs,
      });
      const [taskCounts, conversations, mentions, activity] = await Promise.all(
        [
          getTaskCounts(taskCountParams),
          countRequests.conversations,
          countRequests.mentions,
          countRequests.activity,
        ]
      );
      const mentionCount = mentions?.paging.total ?? 0;
      const conversationCount = conversations.paging.total ?? 0;
      const activityCount = activity?.paging.total ?? 0;
      const totalTasksCount = taskCounts.total ?? 0;
      const openTaskCount = taskCounts.open ?? 0;

      handleFeedCount({
        conversationCount,
        activityCount,
        totalTasksCount,
        openTaskCount,
        closedTaskCount: taskCounts.completed ?? 0,
        totalCount: getFeedTotalCount({
          conversationCount,
          activityCount,
          openTaskCount,
        }),
        mentionCount,
      });
    } catch (err) {
      showErrorToast(err as AxiosError, t('server.entity-feed-fetch-error'));
    }
    setCountData((prev) => ({ ...prev, loading: false }));
    // Depend on primitive currentUser fields, not the object identity, so an
    // unstable store reference cannot retrigger this effect every render.
  }, [
    activeDomain,
    fqn,
    entityType,
    isUserEntity,
    userId,
    startTs,
    currentUser?.name,
    currentUser?.fullyQualifiedName,
    handleFeedCount,
    t,
  ]);

  const feedFilter = useMemo(() => {
    const currentFilter =
      isAdminUser &&
      [currentUser?.name, currentUser?.fullyQualifiedName].includes(fqn) &&
      activeTab !== ActivityFeedTabs.TASKS
        ? FeedFilter.ALL
        : FeedFilter.OWNER_OR_FOLLOWS;
    const filter = isUserEntity ? currentFilter : undefined;

    return activeTab === ActivityFeedTabs.MENTIONS
      ? FeedFilter.MENTIONS
      : filter;
  }, [activeTab, isAdminUser, currentUser, fqn, isUserEntity]);

  const {
    taskList,
    tasks,
    conversations: entityThread,
    activityEvents,
    activeList,
  } = useActivityFeedTabLists({
    isTaskTab: isTaskActiveTab,
    isAllTab,
    filterType: feedFilter,
    entityType,
    fqn,
    taskStatusGroup: taskFilter,
    profileUserId: userId,
    startTs,
  });
  const { isBusy: loading, error: listError } = activeList;
  const { refetch: refetchTasks } = taskList;

  useEffect(() => {
    const refreshKey = (location.state as { tasksRefreshKey?: number } | null)
      ?.tasksRefreshKey;
    if (
      refreshKey !== undefined &&
      refreshKey !== processedRefreshKeyRef.current &&
      fqn &&
      isTaskActiveTab
    ) {
      processedRefreshKeyRef.current = refreshKey;
      refetchTasks();
      navigate('.', { replace: true, state: {} });
    }
  }, [
    fqn,
    refetchTasks,
    isTaskActiveTab,
    location.key,
    location.state,
    navigate,
  ]);

  useEffect(() => {
    if (feedCount) {
      setCountData((prev) => ({ ...prev, data: feedCount }));
    } else {
      fetchFeedsCount();
    }
  }, [feedCount, fetchFeedsCount]);

  const handleFeedClick = useCallback(
    (feed: Conversation) => {
      if (!feed && (isTaskActiveTab || isMentionTabSelected)) {
        setIsFullWidth(false);
      }
      if (selectedActivity || selectedThread?.id !== feed?.id) {
        setActiveActivity(undefined);
        setActiveThread(feed);
      }
    },
    [
      setActiveActivity,
      setActiveThread,
      isTaskActiveTab,
      isMentionTabSelected,
      selectedActivity,
      selectedThread,
    ]
  );

  const handleTaskClick = useCallback(
    (task: Task) => {
      if (!task && isTaskActiveTab) {
        setIsFullWidth(false);
      }
      if (selectedTask?.id !== task?.id) {
        setActiveTask(task);
      }
    },
    [setActiveTask, isTaskActiveTab, selectedTask]
  );

  const handleActivityClick = useCallback(
    (activity: ActivityEvent) => {
      if (selectedActivity?.id !== activity?.id) {
        setActiveActivity(activity);
        setActiveThread(undefined);
      }
    },
    [setActiveActivity, setActiveThread, selectedActivity]
  );

  const loader = useMemo(
    () => (loading ? <Loader className="aspect-square" /> : null),
    [loading]
  );

  const hasRightPanelSelection = useMemo(
    () => Boolean(selectedThread || selectedTask || selectedActivity),
    [selectedThread, selectedTask, selectedActivity]
  );

  // The task list query is keyed by `taskFilter`, so changing it is the fetch.
  const handleUpdateTaskFilter = useCallback((filter: TaskStatusGroup) => {
    setTaskFilter(filter);
  }, []);

  const handleAfterTaskClose = useCallback(() => {
    refetchTasks();
    fetchFeedsCount();
  }, [refetchTasks, fetchFeedsCount]);
  const taskFilterOptions = useMemo(
    () => [
      {
        key: TaskStatusGroup.Open,
        textValue: t('label.open'),
        label: (
          <div
            className={classNames(
              'flex items-center justify-between px-4 py-2 gap-2',
              { active: taskFilter === TaskStatusGroup.Open }
            )}
            data-testid="open-tasks">
            <div className="flex items-center space-x-2">
              {taskFilter === TaskStatusGroup.Open ? (
                <TotalOccurrences
                  className="m-r-xs tw:text-utility-success-600"
                  size={16}
                />
              ) : (
                <TotalOccurrences className="m-r-xs" size={16} />
              )}
              <span
                className={classNames('task-tab-filter-item', {
                  selected: taskFilter === TaskStatusGroup.Open,
                })}>
                {t('label.open')}
              </span>
            </div>
            <span
              className={classNames('task-count-container d-flex flex-center', {
                active: taskFilter === TaskStatusGroup.Open,
              })}>
              <span className="task-count-text">
                {countData?.data?.openTaskCount}
              </span>
            </span>
          </div>
        ),
        onClick: () => {
          handleUpdateTaskFilter(TaskStatusGroup.Open);
          setActiveTask();
        },
      },
      {
        key: TaskStatusGroup.Closed,
        textValue: t('label.closed'),
        label: (
          <div
            className={classNames(
              'flex items-center justify-between px-4 py-2 gap-2',
              { active: taskFilter === TaskStatusGroup.Closed }
            )}
            data-testid="closed-tasks">
            <div className="flex items-center space-x-2">
              {taskFilter === TaskStatusGroup.Closed ? (
                <SuccessfulTests
                  className="m-r-xs tw:text-utility-blue-700"
                  size={16}
                />
              ) : (
                <CheckCircle02 className="m-r-xs" size={16} />
              )}
              <span
                className={classNames('task-tab-filter-item', {
                  selected: taskFilter === TaskStatusGroup.Closed,
                })}>
                {t('label.closed')}
              </span>
            </div>
            <span
              className={classNames('task-count-container d-flex flex-center', {
                active: taskFilter === TaskStatusGroup.Closed,
              })}>
              <span className="task-count-text">
                {countData?.data?.closedTaskCount}
              </span>
            </span>
          </div>
        ),
        onClick: () => {
          handleUpdateTaskFilter(TaskStatusGroup.Closed);
          setActiveTask();
        },
      },
    ],
    [taskFilter, handleUpdateTaskFilter, setActiveTask, countData, t]
  );

  const TaskToggle = useCallback(() => {
    return (
      <ButtonGroup
        disallowEmptySelection
        selectedKeys={activeTab ? [activeTab] : []}
        size="sm"
        onSelectionChange={(keys) => {
          const [key] = keys;
          if (key) {
            handleTabChange(key as ActivityFeedTabs);
          }
        }}>
        <ButtonGroupItem
          data-testid="my-tasks-toggle"
          iconLeading={
            <TaskIcon
              aria-hidden
              className="tw:text-utility-gray-500"
              size={16}
            />
          }
          id={ActivityFeedTabs.TASKS}>
          {t('label.my-task-plural')}
        </ButtonGroupItem>
        <ButtonGroupItem
          data-testid="mentions-toggle"
          iconLeading={
            <UserSquare
              aria-hidden
              className="tw:text-utility-gray-500"
              size={16}
            />
          }
          id={ActivityFeedTabs.MENTIONS}>
          {t('label.mention-plural')}
        </ButtonGroupItem>
      </ButtonGroup>
    );
  }, [t, activeTab, handleTabChange]);

  const handlePanelResize = useCallback((isFullWidth: boolean) => {
    setIsFullWidth(isFullWidth);
  }, []);

  // "Load more" only belongs below a list the active sub-tab renders with rows;
  // activity events count towards that on the All tab, the only one showing them.
  const hasListRows = useMemo(() => {
    if (isTaskActiveTab) {
      return !isEmpty(tasks);
    }

    return isAllTab
      ? !isEmpty(activityEvents) || !isEmpty(entityThread)
      : !isEmpty(entityThread);
  }, [isTaskActiveTab, isAllTab, tasks, activityEvents, entityThread]);
  // Only a "load more" page keeps rows on screen, with its loader below them; a
  // first page, or a next page read while none are shown, loads in the list.
  const isFirstLoad = !activeList.isFetchingMore || !hasListRows;

  const showListError = isListLoadFailed(listError, loading, hasListRows);

  const getRightPanelContent = () => {
    if (isTaskActiveTab && selectedTask) {
      return (
        <div id="task-panel">
          {entityType === EntityType.TABLE ? (
            <TaskTabNew
              columns={columns}
              entityType={EntityType.TABLE}
              handlePanelResize={handlePanelResize}
              isForFeedTab={isForFeedTab}
              owners={owners}
              task={selectedTask}
              onAfterClose={handleAfterTaskClose}
              onUpdateEntityDetails={onUpdateEntityDetails}
            />
          ) : (
            <TaskTabNew
              entityType={isUserEntity ? entityTypeTask : entityType}
              handlePanelResize={handlePanelResize}
              hasGlossaryReviewer={hasGlossaryReviewer}
              isForFeedTab={isForFeedTab}
              owners={owners}
              task={selectedTask}
              onAfterClose={handleAfterTaskClose}
              onUpdateEntityDetails={onUpdateEntityDetails}
            />
          )}
        </div>
      );
    }

    if (selectedThread) {
      return (
        <div id="feed-panel">
          <FeedPanelBodyV1New
            isOpenInDrawer
            showActivityFeedEditor
            showThread
            feed={selectedThread}
          />
        </div>
      );
    }

    if (selectedActivity) {
      // Activities are read-only change events — no comment editor / replies.
      return (
        <div id="activity-panel">
          <FeedPanelBodyV1New isOpenInDrawer activity={selectedActivity} />
        </div>
      );
    }

    return null;
  };

  const getRightPanelPlaceholder = useMemo(() => {
    if (activeTab === ActivityFeedTabs.MENTIONS) {
      return { description: t('message.no-mentions') };
    }

    return {
      title: t('message.no-conversations'),
      description: t('message.no-conversations-description'),
    };
  }, [activeTab, t]);

  return (
    <div
      className={classNames('activity-feed-tab', {
        'tw:rounded-xl tw:border tw:border-utility-gray-blue-100': bordered,
        'two-panel-layout-container':
          layoutType === ActivityFeedLayoutType.TWO_PANEL,
      })}>
      <ActivityFeedTabLeftPanel
        activeTab={activeTab}
        countData={countData.data}
        isTaskActiveTab={isTaskActiveTab}
        isUserEntity={isUserEntity}
        layoutType={layoutType}
        taskFilter={taskFilter}
        onTabChange={handleTabChange}
      />
      <div
        className={classNames('center-container', {
          'full-width': isFullWidth || showListError,
          'three-panel-layout':
            layoutType === ActivityFeedLayoutType.THREE_PANEL,
        })}
        id="center-container">
        <ActivityDateBar
          isVisible={!isTaskActiveTab}
          preset={dateRange.key}
          onChange={setDatePreset}
        />
        <TaskFilterBar
          countData={countData.data}
          isMentionTabSelected={isMentionTabSelected}
          isVisible={isTaskActiveTab || isMentionTabSelected}
          taskFilter={taskFilter}
          taskFilterOptions={taskFilterOptions}
          taskToggle={TaskToggle()}
        />
        {showListError ? (
          <ActivityFeedListError
            error={listError as AxiosError}
            isTaskList={isTaskActiveTab}
            onRetry={activeList.refetch}
          />
        ) : (
          <ActivityFeedTabList
            activityEvents={activityEvents}
            emptyPlaceholderDescription={placeholderText.description}
            emptyPlaceholderText={placeholderText.title}
            entityThread={entityThread}
            isAllTab={isAllTab}
            isFirstLoad={isFirstLoad}
            isFullWidth={isFullWidth}
            isTaskListTab={isTaskActiveTab}
            loading={loading}
            selectedActivity={selectedActivity}
            selectedTask={selectedTask}
            selectedThread={selectedThread}
            tasks={tasks}
            onActivityClick={handleActivityClick}
            onAfterClose={handleAfterTaskClose}
            onFeedClick={handleFeedClick}
            onPanelResize={handlePanelResize}
            onTaskClick={handleTaskClick}
          />
        )}
        {!isFirstLoad && loader}
        <LoadMoreButton hasRows={hasListRows} list={activeList} />
      </div>

      {!showListError && (
        <ActivityFeedTabRightPanel
          content={getRightPanelContent()}
          hasSelection={hasRightPanelSelection}
          isFullWidth={isFullWidth}
          layoutType={layoutType}
          loader={loader}
          loading={loading}
          placeholder={getRightPanelPlaceholder.title}
          placeholderDescription={getRightPanelPlaceholder.description}
        />
      )}
    </div>
  );
};

/**
 * An entity page's Activity Feeds & Tasks tab: in AI mode, where the new Inbox
 * lives, the Inbox's Activity and Tasks for the entity; the existing tab
 * otherwise, and always on a user's profile.
 */
export const ActivityFeedTab = (props: ActivityFeedTabProps) => {
  const isAiMode = useIsAiMode();
  const entityLink = useEntityFeedLink(props.entityType, props.urlFqn);

  return isAiMode && entityLink ? (
    <ActivityFeedEntityTab
      entityLink={entityLink}
      onFeedUpdate={props.onFeedUpdate}
      onUpdateEntityDetails={props.onUpdateEntityDetails}
    />
  ) : (
    <ClassicActivityFeedTab {...props} />
  );
};
