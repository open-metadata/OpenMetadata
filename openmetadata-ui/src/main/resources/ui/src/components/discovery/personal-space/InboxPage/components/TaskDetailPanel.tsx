/*
 *  Copyright 2026 Collate.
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

import { Box, Typography } from '@openmetadata/ui-core-components';
import { useQueryClient } from '@tanstack/react-query';
import { AxiosError } from 'axios';
import classNames from 'classnames';
import React, {
  ReactNode,
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import PermissionPlaceholder from '../../../../../components/common/EmptyPlaceholder/PermissionPlaceholder';
import SomethingWentWrongPlaceholder from '../../../../../components/common/EmptyPlaceholder/SomethingWentWrongPlaceholder';
import Loader from '../../../../../components/common/Loader/Loader';
import ProfilePicture from '../../../../../components/common/ProfilePicture/ProfilePicture';
import { INCIDENT_TASK_TYPES } from '../../../../../constants/Task.constant';
import { usePermissionProvider } from '../../../../../context/PermissionProvider/PermissionProvider';
import { OperationPermission } from '../../../../../context/PermissionProvider/PermissionProvider.interface';
import { ClientErrors } from '../../../../../enums/Axios.enum';
import { ResourceEntity } from '../../../../../enums/permissions.enum';
import { Operation } from '../../../../../generated/entity/policies/accessControl/resourcePermission';
import {
  Task,
  TaskAvailableTransition,
  TaskCategory,
} from '../../../../../generated/entity/tasks/task';
import { EntityReference } from '../../../../../generated/entity/teams/user';
import { useApplicationStore } from '../../../../../hooks/useApplicationStore';
import { permissionQueryKeys } from '../../../../../hooks/useEntityPermissions/permissionQueryKeys';
import { useEntityPermissions } from '../../../../../hooks/useEntityPermissions/useEntityPermissions';
import { queryClient as permissionCache } from '../../../../../queryClient';
import { TaskFormSchema } from '../../../../../rest/taskFormSchemasAPI';
import {
  addTaskComment,
  getTask,
  resolveTask,
  TaskPayload,
} from '../../../../../rest/tasksAPI';
import { getRelativeTime } from '../../../../../utils/date-time/DateTimeUtils';
import { getEntityName } from '../../../../../utils/EntityNameUtils';
import {
  EXTENSION_POINTS,
  InboxTaskPanelContribution,
} from '../../../../../utils/ExtensionPointTypes';
import ontologyExplorerClassBase from '../../../../../utils/OntologyExplorerClassBase';
import { getPermissionErrorText } from '../../../../../utils/StringUtils';
import { isLaterUpdate } from '../../../../../utils/TaskListPureUtils';
import {
  getTaskAboutPath,
  hasVotedInCurrentStage,
  isAllowedDecider,
  resolveTaskLink,
} from '../../../../../utils/TaskNavigationUtils';
import {
  isAwaitingReviewPanel,
  isBatchApprovalTask,
  isOntologyReviewTask,
} from '../../../../../utils/TaskUtils';
import { showErrorToast } from '../../../../../utils/ToastUtils';
import { isTaskAboutEntity } from '../../../../ActivityFeed/ActivityFeedTab/ActivityFeedTab.utils';
import CommentComposer from '../../../../common/CommentComposer/CommentComposer';
import NoDataPlaceholder from '../../../../common/EmptyPlaceholder/NoDataPlaceholder';
import TaskReviewVotes from '../../../../Entity/Task/TaskReviewVotes/TaskReviewVotes';
import { useApplicationsProvider } from '../../../../Settings/Applications/ApplicationsProvider/ApplicationsProvider';
import { formatInboxDate, isTaskOpen } from '../inbox.utils';
import { TaskAboutEntity } from '../taskDetail.types';
import {
  getProposingAgent,
  getTaskDetailDescriptor,
  resolveIncidentTestCaseFqn,
  withExistingValues,
} from '../taskDetail.utils';
import {
  getTaskStatusBadge,
  getTaskStatusLabel,
} from '../taskResolution.utils';
import {
  applyActionLabels,
  buildResolveBody,
  getReassignBlocker,
  getTaskActionInput,
  getTaskResolveActions,
  resolveTaskFormSchema,
  TaskResolveAction,
} from '../taskResolve.utils';
import { getTaskTitleParts } from '../taskTitle.utils';
import { useCurrentUserIds } from '../useCurrentUserIds';
import { useIsScrolled } from '../useIsScrolled';
import {
  TASK_ABOUT_ENTITY_QUERY_KEY,
  useTaskAboutEntity,
} from '../useTaskAboutEntity';
import BatchApprovalItems from './BatchApprovalItems';
import TaskActionCommentModal from './TaskActionCommentModal';
import TaskActivityTimeline from './TaskActivityTimeline';
import TaskAgentEvidence from './TaskAgentEvidence';
import TaskAssetCard from './TaskAssetCard';
import TaskDetailHeader from './TaskDetailHeader';
import TaskDetailSkeleton from './TaskDetailSkeleton';
import TaskDetailSummary from './TaskDetailSummary';
import TaskTitle from './TaskTitle';
import TaskTransitionFormModal from './TaskTransitionFormModal';

const TASK_FIELDS =
  'about,createdBy,reviewers,assignees,resolution,approvedBy,approvedAt,availableTransitions,payload,comments';

// A resolve returns before the workflow engine has advanced the task, so it
// keeps echoing the transition just consumed. Re-read until that transition is
// gone — the next stage's actions (Approve → Mark as granted) are then real.
//
// Two attempts, not a long backoff chain: the engine advances well inside a
// second in practice, so a longer tail cost up to 6 reads of the full task per
// action for a case that almost never happens. If it still has not advanced,
// the consumed transition simply stays hidden (never re-firable) and the
// route-activation revalidation picks the task up on the next visit or refocus.
const TRANSITION_SYNC_INTERVALS_MS = [1000, 3000];

export interface TaskDetailPanelProps {
  taskId: string;
  // An asset-denied deep link can show only the matching task and its own reference.
  restrictedAsset?: { type: string; fullyQualifiedName: string };
  // The list row, used as header fallback while the full task loads.
  fallbackTask?: Task;
  // Fired when a transition is applied and the task may leave its bucket.
  onResolved?: (task: Task) => void;
  // Fired for assignee changes — the task stays open but may leave the current
  // user's visible set, so the list should re-sync with the server.
  onTaskUpdated?: (task: Task) => void;
  // Fired after a comment is added/edited/deleted with the reloaded task, so the
  // list row's comment count stays in sync.
  onCommentsChanged?: (task: Task) => void;
  // Fired with the full task once it loads, and again whenever it changes.
  onLoaded?: (task: Task) => void;
}

// Locate the whitespace-delimited token in the title that contains the asset
// name — requiring the name to start the token (title start or after
// whitespace), then extending to the end of that token. This links the whole
// identifier consistently: "dim_address_clean" and "dim_address_clean_changed"
// both highlight as one token, while a bare "1" inside "TASK-19586" (not at a
// token start) is left alone so the whole title links instead.
const matchAssetToken = (
  title: string,
  candidate: string
): { index: number; length: number } | null => {
  const isSpace = (char: string | undefined) =>
    char !== undefined && /\s/.test(char);
  let index = title.indexOf(candidate);
  while (index >= 0) {
    if (index === 0 || isSpace(title[index - 1])) {
      let end = index + candidate.length;
      while (end < title.length && !isSpace(title[end])) {
        end++;
      }

      return { index, length: end - index };
    }
    index = title.indexOf(candidate, index + 1);
  }

  return null;
};

// The title reads as plain text in the heading's font and colour; only the
// hover underline says it links to the asset. `!` beats the legacy
// `.prose-typography a` rule (fonts.less), which gives Typography's links a
// medium weight and blue colour; `[font:inherit]` restores the heading weight.
const TITLE_LINK_CLASS =
  'tw:[font:inherit]! tw:text-inherit! tw:no-underline! tw:hover:underline!';

interface AssetSpan {
  index: number;
  end: number;
}

// Locates the title token (display name, raw name, or last FQN segment) that
// carries the asset, so both "…dim_address_clean" and
// "…dim_address_clean_changed" colour the whole trailing identifier.
const computeAssetSpan = (
  task: Task,
  titleText: string,
  aboutPath: string,
  incidentTestCaseFqn: string
): AssetSpan => {
  if (!aboutPath) {
    return { index: -1, end: -1 };
  }

  const aboutRef = task.about;
  const assetCandidates = aboutRef
    ? [
        getEntityName(aboutRef),
        aboutRef.name,
        aboutRef.fullyQualifiedName?.split('.').pop(),
      ]
    : [incidentTestCaseFqn.split('.').pop()];
  const assetMatch = assetCandidates
    .map((candidate) =>
      candidate ? matchAssetToken(titleText, candidate) : null
    )
    .find((match) => match);

  return assetMatch
    ? { index: assetMatch.index, end: assetMatch.index + assetMatch.length }
    : { index: -1, end: -1 };
};

/**
 * The task title with its asset token (or the whole title, if no token is
 * found) turned into a link to the about entity's Activity Feed → Tasks tab —
 * or, for an incident with no `about`, the derived test case's Issues tab.
 */
const resolveTaskAboutTitle = (task: Task, titleText: string): ReactNode => {
  const incidentTestCaseFqn = resolveIncidentTestCaseFqn(task);
  const aboutPath = resolveTaskLink(
    getTaskAboutPath(task, incidentTestCaseFqn)
  );
  const { index: assetIndex, end: assetEnd } = computeAssetSpan(
    task,
    titleText,
    aboutPath,
    incidentTestCaseFqn
  );

  if (assetIndex >= 0) {
    return (
      <>
        {titleText.slice(0, assetIndex)}
        <Link
          className={TITLE_LINK_CLASS}
          data-testid="task-about-link"
          to={aboutPath}>
          {titleText.slice(assetIndex, assetEnd)}
        </Link>
        {titleText.slice(assetEnd)}
      </>
    );
  }

  if (aboutPath) {
    // No asset token in the title: the whole title links to the asset.
    return (
      <Link
        className={TITLE_LINK_CLASS}
        data-testid="task-about-link"
        to={aboutPath}>
        {titleText}
      </Link>
    );
  }

  return titleText;
};

/** Who raised the task and when, led by their avatar. */
const TaskByline: React.FC<{ task: Task; subtitleKey: string }> = ({
  task,
  subtitleKey,
}) => {
  const { t } = useTranslation();
  // A closed task reads as its outcome — "Rejected by harsh.soni on Jul 21,
  // 2026" — led by whoever decided it, rather than by its request.
  const resolver = isTaskOpen(task) ? undefined : task.resolution?.resolvedBy;
  const agent = resolver ? undefined : getProposingAgent(task, t);
  const person = resolver ?? task.createdBy;
  const text = resolver
    ? t('message.task-outcome-by-on', {
        status: getTaskStatusBadge(task, t)?.label,
        user: getEntityName(resolver),
        date: formatInboxDate(task.resolution?.resolvedAt),
      })
    : t(subtitleKey, {
        user: agent ?? getEntityName(task.createdBy),
        time: getRelativeTime(task.createdAt),
      });

  return (
    <Box align="center" data-testid="task-byline" gap={2}>
      {(agent || person) && (
        <ProfilePicture
          matchRingToFill
          displayName={agent ?? getEntityName(person)}
          isAgent={Boolean(agent)}
          name={person?.name ?? ''}
          width="20"
        />
      )}
      <Typography className="tw:text-tertiary" size="text-sm">
        {text}
      </Typography>
    </Box>
  );
};

const getResolveDeniedMessageKey = (isFiler: boolean, isAssignee: boolean) => {
  if (!isAssignee) {
    return 'message.only-assignees-can-approve-or-reject';
  }

  return isFiler
    ? 'message.no-permission-for-action'
    : 'message.only-reviewers-can-approve-or-reject';
};

// A filer is denied their own task (self-approval); anyone else is not one of
// its approvers. A workflow approval names its approvers as assignees, so a
// reviewer added after it opened is told it is not assigned to them.
const TaskResolveDeniedHint = ({
  isFiler,
  isAssignee,
}: {
  isFiler: boolean;
  isAssignee: boolean;
}) => {
  const { t } = useTranslation();

  return (
    <Typography
      className="tw:text-tertiary"
      data-testid="task-resolve-denied-hint"
      size="text-sm">
      {t(getResolveDeniedMessageKey(isFiler, isAssignee))}
    </Typography>
  );
};

/** Why no task shows: only a 404 means it is gone; anything else failed to load. */
const TaskUnavailable = ({
  error,
  onRetry,
}: {
  error?: AxiosError;
  onRetry: () => void;
}) => {
  const { t } = useTranslation();
  const status = error?.response?.status;
  let placeholder = (
    <SomethingWentWrongPlaceholder
      description={t('server.entity-fetch-error', { entity: t('label.task') })}
      onReload={onRetry}
    />
  );
  if (!error || status === ClientErrors.NOT_FOUND) {
    placeholder = (
      <NoDataPlaceholder
        data-testid="task-not-found"
        description={t('message.no-task-found-desc')}
        title={t('label.no-task-found')}
      />
    );
  } else if (status === ClientErrors.FORBIDDEN) {
    placeholder = (
      <PermissionPlaceholder
        permissionValue={t('label.view-entity', { entity: t('label.task') })}
      />
    );
  }

  return (
    <div className="tw:flex tw:h-full tw:items-center tw:justify-center tw:p-8">
      {placeholder}
    </div>
  );
};

function getTaskForAsset(
  task: Task | undefined,
  taskId: string,
  restrictedAsset: TaskDetailPanelProps['restrictedAsset']
) {
  if (!restrictedAsset || !task) {
    return task;
  }

  return task.id === taskId &&
    isTaskAboutEntity(
      task,
      restrictedAsset.type,
      restrictedAsset.fullyQualifiedName
    )
    ? task
    : undefined;
}

const isIncidentTask = (task?: Task) =>
  Boolean(task && INCIDENT_TASK_TYPES.has(task.type));

// Every incident transition, assign included, goes through /resolve, so a
// viewer who may not resolve the incident gets no actions at all.
const getIncidentActions = (
  actions: TaskResolveAction[],
  canResolveTask?: boolean,
  canEditIncident?: boolean
) => ({
  actions: canResolveTask || canEditIncident ? actions : [],
  isResolveDenied: false,
});

const getIncidentTargets = (task?: Task, about?: TaskAboutEntity) => {
  const testCase = isIncidentTask(task) ? about?.testCase : undefined;

  return {
    testCaseFqn: testCase?.fullyQualifiedName ?? '',
    deleted: testCase?.deleted,
    tableFqn: (testCase && about?.testCaseTableFqn) ?? '',
  };
};

// The task policy aside, the server lets a viewer drive an incident with
// EditStatus, EditTests or EditAll on its test case, or EditTests or EditAll on
// the table under test, unless they created it
// (TaskRepository.checkPermissionsForResolveTask). False until those
// permissions load, so the actions never flash.
const useCanEditIncident = (
  task: Task | undefined,
  about: TaskAboutEntity | undefined,
  currentUserIds: ReadonlySet<string>
) => {
  const { testCaseFqn, deleted, tableFqn } = getIncidentTargets(task, about);
  const testCaseFlags = useEntityPermissions(
    ResourceEntity.TEST_CASE,
    testCaseFqn,
    { enabled: Boolean(testCaseFqn), deleted }
  );
  const tableFlags = useEntityPermissions(ResourceEntity.TABLE, tableFqn, {
    enabled: Boolean(tableFqn),
  });

  const canEdit =
    testCaseFlags.canEditStatus ||
    [testCaseFlags, tableFlags].some(
      (flags) => flags.canEditAll || flags.can(Operation.EditTests)
    );

  return canEdit && !currentUserIds.has(task?.createdBy?.id ?? '');
};

// The roles stay apart, since a policy may let one of them resolve and not the
// other.
const getDeciderIds = ({ assignees = [], reviewers = [] }: Task) =>
  [assignees, reviewers]
    .map((refs) =>
      refs
        .map(({ id }) => id)
        .sort()
        .join()
    )
    .join('|');

// The server's ResolveTask verdict on the task (assignee, reviewer, owner;
// self-approval denied). Fail closed: undefined until it resolves, so the
// buttons never flash for a user who can't act.
const useCanResolveTask = (task: Task | undefined, hasFullTask: boolean) => {
  const { getEntityPermission } = usePermissionProvider();
  const [canResolveTask, setCanResolveTask] = useState<boolean>();
  const taskId = task?.id;
  // The list row does not carry the assignees, so only the full task names them.
  const deciders = task && hasFullTask ? getDeciderIds(task) : undefined;
  const checkedRef = useRef<{ taskId?: string; deciders?: string }>({});

  // The endpoint evaluates policy conditions (isTaskFiler, isTaskAssignee)
  // against this task, so a requester who is also an assignee resolves false on
  // their own request, and a reassign changes the verdict.
  useEffect(() => {
    let active = true;
    const checked = checkedRef.current;
    checkedRef.current = { taskId, deciders };
    setCanResolveTask(undefined);
    if (!taskId) {
      return undefined;
    }

    // PermissionProvider caches its answers in the singleton client, so ask anew
    // on opening a task and on a reassign. The first full load only names the
    // deciders the answer just asked for already covers.
    const isFirstFullLoad =
      checked.taskId === taskId && checked.deciders === undefined;
    if (!isFirstFullLoad) {
      permissionCache.removeQueries({
        queryKey: permissionQueryKeys.entityById(ResourceEntity.TASK, taskId),
      });
    }
    getEntityPermission(ResourceEntity.TASK, taskId)
      .then(
        (perm: OperationPermission) =>
          active && setCanResolveTask(Boolean(perm[Operation.ResolveTask]))
      )
      .catch(() => active && setCanResolveTask(false));

    return () => {
      active = false;
    };
  }, [deciders, getEntityPermission, taskId]);

  return canResolveTask;
};

// A reassign leaves the task in its stage, where the same action stays on offer.
// It is never "consumed", so it must not be hidden until the stage moves on.
const isSameStageAction = (action: TaskResolveAction, task: Task) =>
  Boolean(action.transition?.targetStageId) &&
  action.transition?.targetStageId === task.workflowStageId;

const TaskDetailPanel: React.FC<TaskDetailPanelProps> = ({
  taskId,
  restrictedAsset,
  fallbackTask,
  onResolved,
  onTaskUpdated,
  onCommentsChanged,
  onLoaded,
}) => {
  const { t } = useTranslation();
  const queryClient = useQueryClient();
  const { isScrolled: isBodyScrolled, onScroll: onBodyScroll } =
    useIsScrolled();
  const currentUserId = useApplicationStore().currentUser?.id;
  const currentUserIds = useCurrentUserIds();
  const { getContributions } = useApplicationsProvider();
  const ReviewPanel = ontologyExplorerClassBase.getReviewPanel();
  const [loadedTask, setTask] = useState<Task | undefined>(fallbackTask);
  const task = getTaskForAsset(loadedTask, taskId, restrictedAsset);
  const [isLoading, setIsLoading] = useState(true);
  const [loadError, setLoadError] = useState<AxiosError>();
  const [readyReviewTask, setReadyReviewTask] = useState<string>();
  const handleReviewReady = useCallback(
    (ready: boolean) => {
      setReadyReviewTask(ready ? task?.id : undefined);
    },
    [task?.id]
  );
  // The task id whose full record has loaded. The list row the panel opens with
  // lacks availableTransitions, so actions wait for it — but only the first
  // time: a reload after a comment keeps the buttons and status steady.
  const [loadedTaskId, setLoadedTaskId] = useState<string>();
  // A failed first load renders its own placeholder, even over the list row;
  // only a failed reload of a fully loaded task needs the toast.
  const hasTaskRef = useRef(false);
  hasTaskRef.current = loadedTaskId === taskId;
  // Actions wait for the full task: from the list row alone a workflow task
  // would offer the legacy resolve path.
  const hasFullTask = loadedTaskId === taskId;
  const canResolveTask = useCanResolveTask(task, hasFullTask);
  const [loadingTransitionId, setLoadingTransitionId] = useState<string>();
  // Actions stay hidden while re-reading, so a consumed transition can't be
  // re-submitted — that hits a workflow with no active task (500).
  const [isSyncingTransitions, setIsSyncingTransitions] = useState(false);
  const consumedTransitionIdsRef = useRef<Set<string>>(new Set());
  // Bumped to invalidate an in-flight sync (unmount, or a newer transition).
  const syncRunRef = useRef(0);
  const syncTimerRef = useRef<ReturnType<typeof setTimeout>>();
  const [commentAction, setCommentAction] = useState<TaskResolveAction>();
  // A transition whose form declares required fields (a custom task `approve`
  // needing `targetField`/`proposedText`); resolving it opens the form modal
  // instead of firing, even when it also requires a comment.
  const [formAction, setFormAction] = useState<TaskResolveAction>();
  const [formSchema, setFormSchema] = useState<TaskFormSchema>();

  const isRestricted = Boolean(restrictedAsset);
  const loadTask = useCallback(async () => {
    setIsLoading(true);
    let result: Task | undefined;
    try {
      const res = await getTask(taskId, { fields: TASK_FIELDS });
      setTask(res.data);
      setLoadedTaskId(taskId);
      setLoadError(undefined);
      result = res.data;
    } catch (error) {
      setLoadError(error as AxiosError);
      if (isRestricted) {
        setTask(undefined);
        setLoadedTaskId(undefined);
      }
      if (hasTaskRef.current) {
        showErrorToast(error as AxiosError);
      }
    } finally {
      setIsLoading(false);
    }

    return result;
  }, [isRestricted, taskId]);

  // Reload the task, then notify the list so its comment-count badge re-syncs.
  const handleCommentMutated = useCallback(async () => {
    const updated = await loadTask();
    if (updated) {
      onCommentsChanged?.(updated);
    }
  }, [loadTask, onCommentsChanged]);

  useEffect(() => {
    loadTask();
  }, [loadTask]);

  // Another surface can change the task while it is open here (the incident
  // page header assigns or acknowledges it). A newer copy handed in reloads the
  // full record, so the actions shown match the workflow's stage. Keyed on both
  // timestamps, not on "is behind": a second change during a reload leaves the
  // panel behind throughout, and must still reload.
  const fallbackUpdatedAt = fallbackTask?.updatedAt;
  const loadedUpdatedAt = loadedTask?.updatedAt;
  useEffect(() => {
    if (
      isLaterUpdate(fallbackUpdatedAt, loadedUpdatedAt) &&
      !isSyncingTransitions
    ) {
      loadTask();
      // The timeline reads the incident history from the about-entity query.
      void queryClient.invalidateQueries({
        queryKey: [TASK_ABOUT_ENTITY_QUERY_KEY],
      });
    }
  }, [
    fallbackUpdatedAt,
    isSyncingTransitions,
    loadTask,
    loadedUpdatedAt,
    queryClient,
  ]);

  // The legacy resolve body reads the form schema, and a workflow transition's
  // `transitionForms` may declare fields to collect. Resolution is cached per
  // type+category, so switching between tasks of one type refetches nothing.
  useEffect(() => {
    let active = true;
    resolveTaskFormSchema({
      type: task?.type,
      category: task?.category,
      taskFormSchemaId: task?.taskFormSchemaId,
      payload: task?.payload,
      availableTransitions: task?.availableTransitions,
    })
      .then((schema) => active && setFormSchema(schema))
      // Without a schema the per-type defaults still produce a correct body.
      .catch(() => active && setFormSchema(undefined));

    return () => {
      active = false;
    };
  }, [
    task?.type,
    task?.category,
    task?.taskFormSchemaId,
    task?.payload,
    task?.availableTransitions,
  ]);

  // A plugin can refine how a task type it owns renders — its summary rows, its
  // stat tiles — without owning the pane. The first matching contribution wins.
  // Depend on the provider's `getContributions` wrapper, not `extensionRegistry`
  // directly: the registry is a mutable singleton, so its identity never changes
  // when a plugin contributes after this task loaded — a memo keyed only on it
  // would pin a deep-linked task to the empty registry it first saw and never
  // recompute. The wrapper's identity updates once `contributionsVersion` bumps
  // (right after registration), so a late-arriving contribution still applies.
  const contribution = useMemo(
    () =>
      task
        ? getContributions<InboxTaskPanelContribution>(
            EXTENSION_POINTS.INBOX_TASK_PANELS
          ).find((panel) => panel.condition(task))
        : undefined,
    [getContributions, task]
  );

  const descriptor = useMemo(
    () =>
      task
        ? getTaskDetailDescriptor(task, t, contribution?.describe?.(task, t))
        : undefined,
    [task, contribution, t]
  );

  const { about, isLoading: isAboutLoading } = useTaskAboutEntity(
    task,
    !isRestricted
  );
  const canEditIncident = useCanEditIncident(task, about, currentUserIds);

  useEffect(() => {
    if (task && hasFullTask) {
      onLoaded?.(task);
    }
  }, [task, hasFullTask, onLoaded]);

  const { actions, isResolveDenied } = useMemo(() => {
    if (!task || !hasFullTask || isSyncingTransitions) {
      return { actions: [], isResolveDenied: false };
    }
    const effective = applyActionLabels(
      getTaskResolveActions(
        task,
        { approve: t('label.approve'), reject: t('label.reject') },
        formSchema
      ),
      descriptor?.actionLabels
    ).filter((action) => !consumedTransitionIdsRef.current.has(action.id));

    // A voter waits for the other approvers; TaskReviewVotes says so. Checked
    // before the assignee rule: the server drops a voter's own assignee entry
    // after a vote that does not reach the threshold.
    if (hasVotedInCurrentStage(task, { id: currentUserId })) {
      return {
        actions: effective.filter(
          (action) =>
            action.kind !== 'approve' &&
            action.kind !== 'reject' &&
            action.id !== 'resolve'
        ),
        isResolveDenied: false,
      };
    }

    if (isIncidentTask(task)) {
      return getIncidentActions(effective, canResolveTask, canEditIncident);
    }

    // ResolveTask lets a reviewer through, but the server lets only an
    // assignee decide a workflow approval.
    const canDecide = canResolveTask && isAllowedDecider(task, currentUserIds);

    // Drop resolve actions when ResolveTask is denied; keep assignee
    // transitions — those are permissioned by EditTask, not ResolveTask.
    if (!canDecide) {
      const permitted = effective.filter(
        (action) =>
          action.kind !== 'approve' &&
          action.kind !== 'reject' &&
          action.id !== 'resolve'
      );

      return {
        actions: permitted,
        isResolveDenied:
          canResolveTask !== undefined && permitted.length < effective.length,
      };
    }

    return {
      actions: isAwaitingReviewPanel(task, readyReviewTask)
        ? effective.filter(
            (action) => action.kind !== 'approve' && action.kind !== 'reject'
          )
        : effective,
      isResolveDenied: false,
    };
  }, [
    readyReviewTask,
    task,
    hasFullTask,
    isSyncingTransitions,
    canResolveTask,
    canEditIncident,
    currentUserIds,
    currentUserId,
    formSchema,
    descriptor,
    t,
  ]);

  // Stop an in-flight sync on unmount: no state set, no timer left behind.
  useEffect(
    () => () => {
      syncRunRef.current += 1;
      if (syncTimerRef.current) {
        clearTimeout(syncTimerRef.current);
      }
    },
    []
  );

  /**
   * Re-read the task until the workflow moves past {@code consumedId}, then show
   * the next stage's actions without a page reload. If it never advances within
   * the polling window the consumed transition stays hidden, never re-firable.
   */
  const syncTransitionsAfter = useCallback(
    async (consumedId: string) => {
      const run = syncRunRef.current + 1;
      syncRunRef.current = run;
      const isStale = () => syncRunRef.current !== run;

      // One re-read after `delayMs`. True once the engine has moved past the
      // consumed transition, which ends the sync.
      const hasAdvanced = async (delayMs: number): Promise<boolean> => {
        await new Promise((resolve) => {
          syncTimerRef.current = setTimeout(resolve, delayMs);
        });
        if (isStale()) {
          return true;
        }
        const { data: fresh } = await getTask(taskId, {
          fields: TASK_FIELDS,
        });
        if (isStale()) {
          return true;
        }
        const stillEchoed = (fresh.availableTransitions ?? []).some(
          (transition: TaskAvailableTransition) => transition.id === consumedId
        );
        if (stillEchoed) {
          return false;
        }
        consumedTransitionIdsRef.current.delete(consumedId);
        setTask(fresh);

        return true;
      };

      setIsSyncingTransitions(true);
      try {
        // Two attempts, written out rather than looped: this polls one task for
        // a state change, which is not the per-item fetching a loop would imply.
        if (await hasAdvanced(TRANSITION_SYNC_INTERVALS_MS[0])) {
          return;
        }
        await hasAdvanced(TRANSITION_SYNC_INTERVALS_MS[1]);
      } catch {
        // Keep the consumed transition hidden; the task itself still renders.
      } finally {
        if (!isStale()) {
          setIsSyncingTransitions(false);
        }
      }
    },
    [taskId]
  );

  const runTransition = useCallback(
    async (
      action: TaskResolveAction,
      extras?: {
        comment?: string;
        payload?: Record<string, unknown>;
        isAssigneeChange?: boolean;
      }
    ) => {
      if (!task) {
        return;
      }
      setLoadingTransitionId(action.id);
      try {
        const updated = await resolveTask(
          task.id,
          buildResolveBody(action, task, extras, formSchema)
        );
        // The workflow advances asynchronously, so the resolve response can echo
        // the pre-transition status. Stamp the authoritative post-transition status
        // (transition.targetTaskStatus) so the list can decide whether the task
        // leaves the current filter (e.g. a Rejected DAR drops; an Approved DAR or
        // an in-progress revoke stays Open). A legacy action declares none, so the
        // server response is authoritative there.
        const resolved = {
          ...updated,
          // Native review responses retain Open until the approval threshold is met.
          status: isOntologyReviewTask(task)
            ? updated.status
            : action.targetTaskStatus ?? updated.status,
        };
        const staysInStage = isSameStageAction(action, task);
        if (!staysInStage) {
          consumedTransitionIdsRef.current.add(action.id);
        }
        setTask(resolved);
        void queryClient.invalidateQueries({
          queryKey: [TASK_ABOUT_ENTITY_QUERY_KEY],
        });
        setCommentAction(undefined);
        setFormAction(undefined);
        if (extras?.isAssigneeChange) {
          onTaskUpdated?.(resolved);
        } else {
          onResolved?.(resolved);
        }
        // Only a workflow transition can be echoed back by a lagging engine.
        if (action.transition && !staysInStage) {
          void syncTransitionsAfter(action.id);
        }
      } catch (error) {
        // Surface the backend's permission message (e.g. a denied ResolveTask).
        showErrorToast(
          error as AxiosError,
          getPermissionErrorText(
            error as AxiosError,
            t('message.something-went-wrong')
          )
        );
      } finally {
        setLoadingTransitionId(undefined);
      }
    },
    [
      task,
      formSchema,
      onResolved,
      onTaskUpdated,
      queryClient,
      syncTransitionsAfter,
      t,
    ]
  );

  const handleTransition = useCallback(
    (action: TaskResolveAction) => async () => {
      if (loadingTransitionId) {
        return;
      }
      // An incident's root-cause modal collects its form's required reason.
      if (
        task &&
        action.transition &&
        !getTaskActionInput(task, action).requiresRootCause
      ) {
        // Lock the actions before the lookup so a second click can't race it.
        setLoadingTransitionId(action.id);
        try {
          // A click can land before the schema loads; wait on the cached
          // lookup rather than fire a transition whose form it has not seen.
          const schema = await resolveTaskFormSchema(task);
          setFormSchema(schema);
          // The form wins over the comment-only modal, which would drop its
          // required fields; a `comment` field in it still reaches the server.
          if (getTaskActionInput(task, action, schema).requiresForm) {
            setFormAction(action);

            return;
          }
        } catch (error) {
          showErrorToast(error as AxiosError);

          return;
        } finally {
          setLoadingTransitionId(undefined);
        }
      }
      if (action.requiresComment) {
        setCommentAction(action);

        return;
      }
      runTransition(action);
    },
    [loadingTransitionId, runTransition, task]
  );

  // The form modal collected the transition's required fields; resolve with
  // them as the payload. A `comment` field in the form (e.g. a transition whose
  // own schema carries a comment) is also forwarded as the top-level comment,
  // mirroring `TaskTabNew.runWorkflowTransition`.
  const handleFormConfirm = useCallback(
    (payload: TaskPayload) => {
      const action = formAction;
      if (!action) {
        return;
      }
      const comment =
        typeof payload?.comment === 'string' ? payload.comment : undefined;
      runTransition(action, { payload, ...(comment ? { comment } : {}) });
    },
    [formAction, runTransition]
  );

  // The backend reads payload.assignees, persists them and routes the workflow
  // user task (TaskWorkflowHandler.extractAssigneesFromPayload).
  const handleAssigneeTransition = useCallback(
    (action: TaskResolveAction) => (updated?: EntityReference[]) => {
      const assignees = (updated ?? []).map(
        ({ id, type, name, displayName }) => ({
          id,
          type,
          name,
          displayName,
        })
      );
      // A reassign that would leave the task unassigned, or assigned to the
      // same people, says why instead of reaching the workflow.
      const blocker = getReassignBlocker(task?.assignees ?? [], assignees, t);
      if (blocker) {
        showErrorToast(blocker);

        return;
      }
      runTransition(action, {
        payload: { assignees },
        isAssigneeChange: true,
      });
    },
    [runTransition, t, task?.assignees]
  );

  const handleAddComment = useCallback(
    async (message: string) => {
      if (!task || !message) {
        return;
      }
      // A refused comment rejects, so the composer puts the draft back; the
      // refresh after a saved one does not.
      try {
        await addTaskComment(task.id, message);
      } catch (error) {
        showErrorToast(error as AxiosError);

        throw error;
      }
      await handleCommentMutated();
    },
    [task, handleCommentMutated]
  );

  // Once a batch approval has no pending item its workflow moves on, so the
  // task is re-read and the list told it may leave the current bucket.
  const handleBatchDecided = useCallback(async () => {
    const updated = await loadTask();
    if (updated) {
      onResolved?.(updated);
    }
  }, [loadTask, onResolved]);

  // Rendered as a helper so the modal's optional-label fallbacks do not push
  // the component's cyclomatic complexity over the lint threshold — the
  // `action.label ?? t(...)` lives in this nested function's scope, not the
  // panel's.
  const renderTransitionFormModal = () => {
    if (!formAction || !task) {
      return null;
    }

    return (
      <TaskTransitionFormModal
        open
        actionLabel={formAction.label ?? t('label.submit')}
        isLoading={loadingTransitionId !== undefined}
        schema={formSchema}
        task={task}
        title={formAction.label ?? t('label.resolve')}
        transition={formAction.transition}
        onCancel={() => setFormAction(undefined)}
        onConfirm={handleFormConfirm}
      />
    );
  };

  if (loadedTask !== task) {
    return <PermissionPlaceholder />;
  }

  if (!task || !descriptor) {
    return isLoading ? (
      <TaskDetailSkeleton />
    ) : (
      <TaskUnavailable error={loadError} onRetry={loadTask} />
    );
  }

  // The list row has no assignees, so its badge would read "Unassigned".
  const getStatusBadge = () =>
    hasFullTask ? getTaskStatusLabel(task, currentUserIds, t) : undefined;
  // Titleless tasks (governance workflows) carry the taskId as their name, so
  // getTaskTitleParts composes a title from the task type and the entity it is about
  // instead of repeating the id.
  const { title: titleText, entityType: titleEntityType } = getTaskTitleParts(
    task,
    t
  );
  // Two lines, the full title in a tooltip when clamped; see ClampedText for
  // why Typography's own `ellipsis` cannot hold the inline asset link.
  const title = titleText ? (
    <TaskTitle entityType={titleEntityType} size="text-md" text={titleText}>
      <Typography size="text-md" weight="medium">
        {resolveTaskAboutTitle(task, titleText)}
      </Typography>
    </TaskTitle>
  ) : null;
  const LegacyPanel = contribution?.component;
  const renderDetails = () => {
    if (!isRestricted && isOntologyReviewTask(task) && ReviewPanel) {
      return <ReviewPanel task={task} onReadyChange={handleReviewReady} />;
    }
    if (isBatchApprovalTask(task)) {
      return (
        <>
          <TaskDetailSummary
            callout={descriptor.callout}
            rows={descriptor.rows}
          />
          <BatchApprovalItems
            canDecide={
              canResolveTask === true &&
              isAllowedDecider(task, currentUserIds) &&
              isTaskOpen(task)
            }
            key={task.id}
            task={task}
            onAllDecided={handleBatchDecided}
          />
        </>
      );
    }

    return (
      <>
        {!isRestricted && (
          <TaskAssetCard
            StatTiles={contribution?.stats}
            about={about}
            isLoading={isAboutLoading}
            task={task}
          />
        )}
        {LegacyPanel && !isRestricted ? (
          <LegacyPanel id={task.id} task={task} />
        ) : (
          <TaskDetailSummary
            callout={descriptor.callout}
            change={withExistingValues(descriptor.change, task, about?.entity)}
            proposedChanges={descriptor.proposedChanges}
            rows={descriptor.rows}
          />
        )}
        <TaskAgentEvidence task={task} />
        <TaskReviewVotes currentUserId={currentUserId} task={task} />
      </>
    );
  };

  // The list row carries only what the header needs; the details and timeline
  // read fields (payload, assignees, ontologyReview) only the full task has.
  const renderBody = () => {
    if (!hasFullTask) {
      return isLoading ? (
        <Loader size="small" />
      ) : (
        <TaskUnavailable error={loadError} onRetry={loadTask} />
      );
    }

    return (
      <>
        {renderDetails()}

        <TaskActivityTimeline
          createdEvent={descriptor.createdEvent}
          incidentStatuses={about?.incidentStatuses}
          task={task}
          onCommentChanged={handleCommentMutated}
        />
      </>
    );
  };

  return (
    <Box
      className="tw:h-full tw:w-full tw:min-h-0"
      data-testid="task-detail-panel"
      direction="col">
      {/* Lifts off the body with a light shadow once it scrolls under it. */}
      <Box
        className={classNames(
          'tw:relative tw:z-10 tw:shrink-0 tw:border-b tw:border-secondary tw:px-6 tw:py-5 tw:transition-shadow',
          isBodyScrolled && 'tw:shadow-sm'
        )}
        direction="col">
        <TaskDetailHeader
          actions={actions}
          loadingTransitionId={loadingTransitionId}
          statusBadge={getStatusBadge()}
          task={task}
          typeBadge={descriptor.typeBadge}
          onAssigneeUpdate={handleAssigneeTransition}
          onTransition={handleTransition}
        />

        <Box direction="col" gap={2}>
          {title}
          <TaskByline subtitleKey={descriptor.subtitleKey} task={task} />
          {isResolveDenied && (
            <TaskResolveDeniedHint
              isAssignee={isAllowedDecider(task, currentUserIds)}
              isFiler={currentUserIds.has(task.createdBy?.id)}
            />
          )}
        </Box>
      </Box>

      {/* Sections keep their height and the body scrolls: a flex child with
          overflow-hidden (the asset card) would otherwise shrink to nothing. */}
      <Box
        className="tw:min-h-0 tw:flex-1 tw:overflow-y-auto tw:px-7 tw:pt-6 tw:pb-12 tw:*:shrink-0"
        direction="col"
        gap={6}
        onScroll={onBodyScroll}>
        {renderBody()}
      </Box>

      <Box
        className="tw:relative tw:shrink-0 tw:border-t tw:border-secondary tw:bg-surface tw:px-6 tw:py-4"
        direction="col"
        gap={2}>
        {/* A soft fade into the card above the footer, so the activity reads
            as scrolling under the composer rather than stopping at a line. The
            body's bottom padding clears it, so nothing sits under it at rest. */}
        <span
          aria-hidden
          className="tw:pointer-events-none tw:absolute tw:inset-x-0 tw:bottom-full tw:h-8 tw:bg-linear-to-t tw:from-bg-surface tw:to-transparent"
        />
        <CommentComposer onSave={handleAddComment} />
      </Box>

      <TaskActionCommentModal
        actionLabel={commentAction?.label ?? t('label.submit')}
        isLoading={loadingTransitionId !== undefined}
        open={commentAction !== undefined}
        requiredMessage={t('message.field-text-is-required', {
          fieldText: t('label.comment'),
        })}
        // Incident resolutions carry a Root Cause the backend stores as
        // testCaseFailureReason (IncidentTcrsSyncHandler).
        showRootCause={task.category === TaskCategory.Incident}
        title={commentAction?.label ?? t('label.comment')}
        onCancel={() => setCommentAction(undefined)}
        onConfirm={({ comment, rootCause }) =>
          commentAction &&
          runTransition(commentAction, {
            comment,
            ...(rootCause
              ? { payload: { testCaseFailureReason: rootCause } }
              : {}),
          })
        }
      />

      {renderTransitionFormModal()}
    </Box>
  );
};

export default TaskDetailPanel;
