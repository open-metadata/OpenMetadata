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
  ButtonUtility,
  Dialog,
  Divider,
  FormItemLabel,
  Grid,
  HintText,
  Input,
  Modal,
  ModalOverlay,
  Owner,
  SkeletonParagraph,
  Tooltip,
  Typography,
} from '@openmetadata/ui-core-components';
import {
  AppRdfInferenceMaterialization,
  Assignees as AssigneesIcon,
  Column,
  Database01,
  Edit01,
  IconProps,
  Key01,
  Plus,
  SuccessfulTests,
  Ticket,
  TotalOccurrences,
  User01,
  Version,
} from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import classNames from 'classnames';
import { isEmpty, isUndefined, last, orderBy, startCase } from 'lodash';
import React, {
  FC,
  lazy,
  useCallback,
  useEffect,
  useMemo,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import { Link, useNavigate } from 'react-router-dom';
import { usePermissionProvider } from '../../../../context/PermissionProvider/PermissionProvider';
import { ResourceEntity } from '../../../../enums/permissions.enum';
import { Operation } from '../../../../generated/entity/policies/policy';
import {
  TaskAvailableTransition,
  TaskCategory,
} from '../../../../generated/entity/tasks/task';
import { EntityReference } from '../../../../generated/entity/type';
import {
  TestCaseFailureReasonType,
  TestCaseResolutionStatusTypes,
} from '../../../../generated/tests/testCaseResolutionStatus';
import { AccessType } from '../../../../generated/type/dataAccessRequestPayload';
import { useAuth } from '../../../../hooks/authHooks';
import { useApplicationStore } from '../../../../hooks/useApplicationStore';
import Assignees from '../../../../pages/TasksPage/shared/Assignees';
import {
  Option,
  TaskAction,
  TaskActionMode,
} from '../../../../pages/TasksPage/TasksPage.interface';
import {
  getListTestCaseIncidentByStateId,
  transitionIncident,
} from '../../../../rest/incidentManagerAPI';
import {
  JsonSchemaObject,
  TaskFormSchema,
} from '../../../../rest/taskFormSchemasAPI';
import {
  closeTask as closeTaskAPI,
  deleteTaskComment,
  editTaskComment,
  patchTask,
  resolveTask as resolveTaskAPI,
  TaskEntityStatus,
  TaskEntityType,
  TaskPayload,
  TaskResolutionType,
} from '../../../../rest/tasksAPI';
import {
  formatDate,
  formatIsoDuration,
} from '../../../../utils/date-time/DateTimeUtils';
import { getTextDiffElements } from '../../../../utils/EntityDiffUtils';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { getNameFromFQN } from '../../../../utils/FqnUtils';
import {
  getMembershipApprovalAssetPath,
  getMembershipApprovalChange,
  getMembershipApprovalTitle,
} from '../../../../utils/MembershipApprovalCopy';
import ontologyExplorerClassBase from '../../../../utils/OntologyExplorerClassBase';
import { checkPermission } from '../../../../utils/PermissionsUtils';
import {
  extractProposedChanges,
  getProposedChangeText,
  getProposedFieldLeaf,
  isPlainRecord,
  type ProposedChanges,
} from '../../../../utils/ProposedChangesUtils';
import {
  getClassificationTagPath,
  getDomainDetailsPath,
  getGlossaryTermDetailsPath,
} from '../../../../utils/RouterUtils';
import { getErrorText } from '../../../../utils/StringUtils';
import {
  GLOSSARY_TASK_ACTION_LIST,
  INCIDENT_TASK_ACTION_LIST,
  isTagsTaskType,
  TASK_ACTION_COMMON_ITEM,
  TASK_ACTION_LIST,
} from '../../../../utils/TaskActionUtils';
import {
  fetchOptions,
  generateOptions,
} from '../../../../utils/TaskAssigneeUtils';
import { resolveCommentPermissions } from '../../../../utils/TaskCommentUtils';
import { getTaskFieldName } from '../../../../utils/TaskFieldPathUtils';
import {
  applyTaskFormSchemaDefaults,
  getDefaultTaskFormSchema,
  getEditableTaskPayload,
  getResolvedTaskFormSchema,
  getTaskFormHandlerConfig,
  getTaskResolutionNewValue,
  getTaskResolvePayload,
  getTaskTransitionFormSchema,
  getTaskTransitionUiSchema,
  hasTaskFormFields,
  isTransitionCommentMissing,
  isTransitionCommentRequired,
  shouldRequireTaskResolutionValue,
} from '../../../../utils/TaskFormSchemaUtils';
import {
  getTaskDetailPathFromTask,
  getTaskDisplayId,
  hasVotedInCurrentStage,
  isTaskPendingFurtherApproval,
  isTaskTerminalStatus,
} from '../../../../utils/TaskNavigationUtils';
import { getNormalizedTaskPayload } from '../../../../utils/TaskPayloadUtils';
import {
  getTaskResolveBody,
  getTaskStatusIconClassName,
  isAwaitingReviewPanel,
  isOntologyReviewTask,
} from '../../../../utils/TaskUtils';
import { showErrorToast, showSuccessToast } from '../../../../utils/ToastUtils';
import CommentCard from '../../../ActivityFeed/ActivityFeedCardNew/CommentCard.component';
import { useActivityFeedProvider } from '../../../ActivityFeed/ActivityFeedProvider/ActivityFeedProvider';
import withSuspenseFallback from '../../../AppRouter/withSuspenseFallback';
import CommentComposer from '../../../common/CommentComposer/CommentComposer';
import ContextNewTabLink from '../../../common/ContextNewTabLink/ContextNewTabLink';
import InlineEdit from '../../../common/InlineEdit/InlineEdit.component';
import EntityPopOverCard from '../../../common/PopOverCard/EntityPopOverCard';
import UserPopOverCard from '../../../common/PopOverCard/UserPopOverCard';
import ProfilePicture from '../../../common/ProfilePicture/ProfilePicture';
import {
  isApproveTransition,
  isRejectTransition,
} from '../../../discovery/personal-space/InboxPage/taskList.utils';
import { rankByIncidentStage } from '../../../discovery/personal-space/InboxPage/taskResolve.utils';
import ChangeRequestChangesById from '../../../PendingChanges/ChangeRequestChanges/ChangeRequestChangesById.component';
import LifecycleApprovalCard from '../LifecycleApprovalCard/LifecycleApprovalCard';
import { getLifecycleMove } from '../LifecycleApprovalCard/LifecycleApprovalCard.utils';
import MembershipApprovalPrompt from '../MembershipApprovalPrompt';
import MembershipApprovalSummary from '../MembershipApprovalSummary';
import {
  getTaskTypeMessageKey,
  isRevisionRequest,
} from '../MetadataCompletionTask/MetadataCompletionTask.utils';
import TaskPersonLink, { getTaskPersonPath } from '../TaskPersonLink';
import TaskReviewVotes from '../TaskReviewVotes/TaskReviewVotes';
import TaskTabIncidentManagerHeaderNewFromTask from '../TaskTabIncidentManagerHeader/TasktabIncidentManagerHeaderNewFromTask';
import TaskActionSplitButton, {
  TaskActionSplitButtonItem,
} from './TaskActionSplitButton';
import { TaskTabProps } from './TaskTab.interface';
import {
  computeTaskEditAccessFlags,
  computeTaskOwnershipFlags,
  computeWorkflowTaskAccess,
  getTaskCreatorLink,
  isMostlyRewritten,
} from './TaskTab.utils';

const FeedbackApprovalTask = withSuspenseFallback(
  lazy(() => import('../../../../pages/TasksPage/shared/FeedbackApprovalTask'))
);

const MetadataCompletionTask = withSuspenseFallback(
  lazy(() => import('../MetadataCompletionTask/MetadataCompletionTask'))
);

const NO_PROPOSED_CHANGES: ProposedChanges = {};

const FIELD_ROUTE_MAP: Record<string, (fqn: string) => string> = {
  tags: (fqn) => getClassificationTagPath(fqn),
  tier: (fqn) => getClassificationTagPath(fqn),
  glossaryTerms: (fqn) => getGlossaryTermDetailsPath(fqn),
  relatedTerms: (fqn) => getGlossaryTermDetailsPath(fqn),
  domains: (fqn) => getDomainDetailsPath(fqn),
};

// Free-text fields: a replaced value arrives whole on both sides, so it is shown as a word diff.
// Every other field (owners, reviewers, synonyms) is a set of identifiers and stays as chips.
const TEXT_DIFF_FIELDS = new Set(['description', 'displayName']);

// A preview that could not read the whole approval cycle says so, so a reviewer does not take the
// changes it lists for everything they approve.
const isProposedChangesIncomplete = (payload: unknown): boolean =>
  isPlainRecord(payload) && payload.proposedChangesIncomplete === true;

const TASK_TITLE_BUTTON_CLASS = classNames(
  'task-feed-message font-medium text-md tw:-mt-2 tw:flex tw:h-full',
  'tw:w-[90%] tw:flex-wrap tw:items-center tw:justify-start tw:text-left',
  'tw:whitespace-normal tw:*:data-text:flex tw:*:data-text:flex-wrap',
  'tw:*:data-text:items-center'
);
const ACTION_REQUIRED_CARD_CLASS = classNames(
  'action-required-card d-flex flex-wrap justify-between items-center',
  'tw:my-6 tw:rounded-xl tw:border-[0.5px]',
  'tw:border-utility-gray-blue-100 tw:bg-linear-270',
  'tw:from-utility-blue-400/20 tw:from-[0.56%] tw:via-utility-blue-400/20',
  'tw:via-[16.47%] tw:to-utility-gray-100/20 tw:to-[99.98%] tw:p-4',
  'tw:shadow-none tw:dark:bg-none tw:dark:bg-brand-primary'
);
const PROPOSED_CHANGES_CLASS =
  'task-proposed-changes tw:rounded-xl tw:border-[0.5px] tw:border-utility-gray-blue-100 tw:bg-utility-gray-blue-50 tw:p-4';
const CHIP_CLASS =
  'task-proposed-changes-chip tw:inline-block tw:rounded-sm tw:border tw:px-2 tw:py-0.5 tw:text-xs tw:hover:opacity-85';
const REMOVED_CHIP_CLASS = `${CHIP_CLASS} task-proposed-changes-chip--removed tw:border-utility-error-300 tw:bg-utility-error-50 tw:text-utility-error-700 tw:line-through`;
const ADDED_CHIP_CLASS = `${CHIP_CLASS} task-proposed-changes-chip--added tw:border-utility-success-200 tw:bg-utility-success-50 tw:text-utility-success-700 tw:no-underline`;

// A task that reviews a change request names it in its payload.
const changeRequestIdOf = (payload: unknown): string | undefined =>
  isPlainRecord(payload) && typeof payload.changeRequestId === 'string'
    ? payload.changeRequestId
    : undefined;

const TaskPayloadSchemaFields = withSuspenseFallback(
  lazy(
    () => import('../../../../pages/TasksPage/shared/TaskPayloadSchemaFields')
  )
);

const DAR_FIELD_ICONS: Record<string, FC<IconProps>> = {
  accessType: Database01,
  columns: Column,
  duration: Version,
  reason: AppRdfInferenceMaterialization,
  requestedAccess: Key01,
  ticketId: Ticket,
};

const DAR_FIELD_FORMATTERS: Record<string, (value: unknown) => string> = {
  duration: (value) => formatIsoDuration(String(value ?? '')),
  // Show the expiry as a human date (matching the DAR detail drawer) instead of
  // the raw epoch number the schema field would otherwise render.
  expirationDate: (value) =>
    value == null || value === '' ? '--' : formatDate(Number(value)) || '--',
};

const TaskCreatorLink = ({
  children,
  className,
  openInNewTab,
  reference,
  to,
}: {
  children: React.ReactNode;
  className: string;
  openInNewTab: boolean;
  reference?: EntityReference;
  to: string;
}) =>
  openInNewTab ? (
    <ContextNewTabLink
      className={className}
      to={getTaskPersonPath(reference) ?? ''}>
      {children}
    </ContextNewTabLink>
  ) : (
    <Link className={className} to={to}>
      {children}
    </Link>
  );

const ASSIGNEES_COLLAPSED_COUNT = 5;

/**
 * Renders the task assignees, clamped to the first few entries. When more
 * assignees exist a "Show More" toggle reveals the rest.
 */
const ClampedAssignees = ({ assignees }: { assignees: EntityReference[] }) => {
  const { t } = useTranslation();
  const [expanded, setExpanded] = useState(false);

  const hasOverflow = assignees.length > ASSIGNEES_COLLAPSED_COUNT;
  const visibleAssignees =
    expanded || !hasOverflow
      ? assignees
      : assignees.slice(0, ASSIGNEES_COLLAPSED_COUNT);

  return (
    <div>
      <div className="d-flex flex-wrap gap-2">
        {visibleAssignees.map((assignee) => (
          <div className="d-flex items-center gap-2" key={assignee.id}>
            <UserPopOverCard userName={assignee.name ?? ''}>
              <ProfilePicture name={assignee.name ?? ''} width="24" />
            </UserPopOverCard>
            <Typography>
              <TaskPersonLink reference={assignee} />
            </Typography>
          </div>
        ))}
      </div>
      {hasOverflow && (
        <Button
          className="text-xs font-medium"
          color="link-color"
          size="xs"
          onPress={() => setExpanded((prev) => !prev)}>
          {expanded ? t('label.show-less') : t('label.show-more')}
        </Button>
      )}
    </div>
  );
};

interface TaskTypeFlags {
  isTaskTags: boolean;
  isTaskApprovalRequest: boolean;
  isTaskRecognizerFeedbackApproval: boolean;
  isApprovalWorkflowTask: boolean;
  isTaskTestCaseResult: boolean;
}

const deriveTaskTypeFlags = (
  taskHandlerType: string,
  task: TaskTabProps['task']
): TaskTypeFlags => {
  const taskEntityType = task.type;
  const isTaskTags = taskHandlerType === 'tagUpdate' || isTagsTaskType(task);
  const isTaskApprovalRequest = taskHandlerType === 'approval';
  const isTaskRecognizerFeedbackApproval =
    taskHandlerType === 'feedbackApproval';
  const isApprovalWorkflowTask =
    isTaskApprovalRequest || isTaskRecognizerFeedbackApproval;
  const isTaskTestCaseResult =
    taskHandlerType === 'incident' &&
    taskEntityType === TaskEntityType.TestCaseResolution;

  return {
    isTaskTags,
    isTaskApprovalRequest,
    isTaskRecognizerFeedbackApproval,
    isApprovalWorkflowTask,
    isTaskTestCaseResult,
  };
};

const deriveIsTaskActionable = (
  isTaskClosed: boolean,
  isWorkflowDrivenTask: boolean,
  hasAvailableTransitions: boolean,
  taskStatus: TaskEntityStatus
): boolean => {
  if (isTaskClosed) {
    return false;
  }

  return isWorkflowDrivenTask
    ? hasAvailableTransitions
    : taskStatus === TaskEntityStatus.Open;
};

export const TaskTabNew = ({
  task,
  owners = [],
  entityType,
  hasGlossaryReviewer,
  ...rest
}: TaskTabProps) => {
  const navigate = useNavigate();
  const { currentUser } = useApplicationStore();
  const [updatedAssignees, setUpdatedAssignees] = useState<Option[]>();
  const [isAssigneesInvalid, setIsAssigneesInvalid] = useState(false);
  const { permissions } = usePermissionProvider();

  const entityFQN = useMemo(
    () => task.about?.fullyQualifiedName ?? '',
    [task.about]
  );

  const isEntityDetailsAvailable = useMemo(
    () => !isUndefined(entityFQN) && !isUndefined(entityType),
    [entityFQN, entityType]
  );

  const { t } = useTranslation();
  const [editablePayload, setEditablePayload] = useState<TaskPayload>();
  const { isAdminUser } = useAuth();
  const {
    postFeed,
    updateTask,
    setActiveTask,
    fetchUpdatedThread,
    updateTestCaseIncidentStatus,
    testCaseResolutionStatus,
    isPostsLoading,
  } = useActivityFeedProvider();
  const { fieldPath, suggestedValue } = useMemo(
    () => getNormalizedTaskPayload(task),
    [task]
  );
  const taskDisplayId = useMemo(
    () => getTaskDisplayId(task.taskId),
    [task.taskId]
  );
  const [taskFormSchema, setTaskFormSchema] = useState<
    TaskFormSchema | undefined
  >(() => getDefaultTaskFormSchema(task.type, task.category));
  const taskHandler = useMemo(
    () => getTaskFormHandlerConfig(task, taskFormSchema?.uiSchema),
    [task, taskFormSchema?.uiSchema]
  );
  const [readyReviewTask, setReadyReviewTask] = useState<string>();
  const handleReviewReady = useCallback(
    (ready: boolean) => {
      setReadyReviewTask(ready ? task.id : undefined);
    },
    [task.id]
  );
  const ReviewPanel = ontologyExplorerClassBase.getReviewPanel();
  const reviewReady = !isAwaitingReviewPanel(task, readyReviewTask);
  const isWorkflowDrivenTask =
    isOntologyReviewTask(task) || Boolean(task.availableTransitions?.length);
  // A voter keeps the stage's other transitions (e.g. reassign); the server
  // ignores a second vote in the same stage.
  const hasVoted = hasVotedInCurrentStage(task, currentUser);
  const availableTransitions = useMemo(
    () =>
      hasVoted
        ? task.availableTransitions?.filter(
            (transition) =>
              !isApproveTransition(transition) &&
              !isRejectTransition(transition)
          )
        : task.availableTransitions,
    [hasVoted, task.availableTransitions]
  );
  const defaultTransition = useMemo(
    () =>
      (rankByIncidentStage(
        availableTransitions ?? [],
        (transition) => transition.targetStageId,
        task.workflowStageId
      ) ?? availableTransitions)?.[0],
    [availableTransitions, task.workflowStageId]
  );
  const [selectedTransitionId, setSelectedTransitionId] = useState<
    string | undefined
  >(defaultTransition?.id);
  const selectedTransition = useMemo(
    () =>
      availableTransitions?.find(
        (transition) => transition.id === selectedTransitionId
      ) ?? defaultTransition,
    [selectedTransitionId, availableTransitions, defaultTransition]
  );
  const activeTaskFormSchema = useMemo(() => {
    if (!taskFormSchema || !isWorkflowDrivenTask) {
      return taskFormSchema;
    }

    return {
      ...taskFormSchema,
      formSchema: getTaskTransitionFormSchema(
        taskFormSchema,
        selectedTransition
      ),
      uiSchema: getTaskTransitionUiSchema(taskFormSchema, selectedTransition),
    };
  }, [isWorkflowDrivenTask, selectedTransition, taskFormSchema]);
  const {
    isTaskTags,
    isTaskApprovalRequest,
    isTaskRecognizerFeedbackApproval,
    isApprovalWorkflowTask,
    isTaskTestCaseResult,
  } = deriveTaskTypeFlags(taskHandler.type, task);
  const proposedChanges = useMemo(
    () => (isTaskApprovalRequest ? extractProposedChanges(task.payload) : null),
    [isTaskApprovalRequest, task.payload]
  );
  const proposedChangesIncomplete =
    isTaskApprovalRequest && isProposedChangesIncomplete(task.payload);
  // A lifecycle approval gates a stage move, so it shows the move instead of field edits.
  const lifecycleMove = isTaskApprovalRequest
    ? getLifecycleMove(task.payload)
    : null;
  const changeRequestId = useMemo(
    () => (isTaskApprovalRequest ? changeRequestIdOf(task.payload) : undefined),
    [isTaskApprovalRequest, task.payload]
  );
  const readOnlyTaskPayload = useMemo(
    () =>
      applyTaskFormSchemaDefaults(
        getEditableTaskPayload(task, taskFormSchema?.uiSchema),
        taskFormSchema?.formSchema
      ),
    [task, taskFormSchema]
  );
  const membershipApproval = useMemo(
    () => getMembershipApprovalChange(task),
    [task]
  );
  const isMembershipApproval = Boolean(membershipApproval);
  // A Data Access Request only needs the "Select Columns" field for
  // column-level access; hide it entirely for FullAccess / Masked so the
  // read-only detail doesn't show an empty "--" row.
  const payloadComment = readOnlyTaskPayload?.comment;
  const shouldHideComment = useMemo(
    () =>
      isMembershipApproval &&
      (typeof payloadComment !== 'string' ||
        payloadComment.trim().length === 0),
    [isMembershipApproval, payloadComment]
  );
  const readOnlyFormSchema = useMemo(() => {
    const formSchema = taskFormSchema?.formSchema;
    const uiSchema = taskFormSchema?.uiSchema;
    const shouldHideColumns =
      task.category === TaskCategory.DataAccess &&
      readOnlyTaskPayload?.accessType !== AccessType.ColumnLevel;
    const hiddenFields = [
      shouldHideColumns ? 'columns' : undefined,
      shouldHideComment ? 'comment' : undefined,
    ];

    if ((!shouldHideColumns && !shouldHideComment) || !formSchema) {
      return { formSchema, uiSchema };
    }

    const properties: Record<string, JsonSchemaObject> = Object.fromEntries(
      Object.entries(
        (formSchema.properties as Record<string, JsonSchemaObject>) ?? {}
      ).filter(([field]) => !hiddenFields.includes(field))
    );
    const uiOrder = (uiSchema?.['ui:order'] as string[] | undefined)?.filter(
      (field) => !hiddenFields.includes(field)
    );

    return {
      formSchema: { ...formSchema, properties },
      uiSchema: uiOrder ? { ...uiSchema, 'ui:order': uiOrder } : uiSchema,
    };
  }, [
    readOnlyTaskPayload?.accessType,
    shouldHideComment,
    task.category,
    taskFormSchema,
  ]);
  const initialTaskPayload = useMemo(
    () =>
      applyTaskFormSchemaDefaults(
        getEditableTaskPayload(task, activeTaskFormSchema?.uiSchema),
        activeTaskFormSchema?.formSchema
      ),
    [task, activeTaskFormSchema]
  );

  const showAddSuggestionButton = useMemo(() => {
    if (!['tagUpdate', 'descriptionUpdate'].includes(taskHandler.type)) {
      return false;
    }

    if (taskHandler.type === 'descriptionUpdate') {
      const valueField = taskHandler.valueField ?? 'newDescription';

      return isEmpty(readOnlyTaskPayload?.[valueField] ?? suggestedValue);
    }

    const addTagsField = taskHandler.addTagsField ?? 'tagsToAdd';
    const suggestedTags = readOnlyTaskPayload?.[addTagsField];

    return !Array.isArray(suggestedTags) || suggestedTags.length === 0;
  }, [
    readOnlyTaskPayload,
    suggestedValue,
    taskHandler.addTagsField,
    taskHandler.type,
    taskHandler.valueField,
  ]);

  const noSuggestionTaskMenuOptions = useMemo(() => {
    let label;

    if (suggestedValue) {
      label = t('label.add-suggestion');
    } else if (isTaskTags) {
      label = t('label.add-entity', {
        entity: t('label.tag-plural'),
      });
    } else {
      label = t('label.add-entity', {
        entity: t('label.description'),
      });
    }

    return [
      {
        label,
        key: TaskActionMode.EDIT,
        icon: Plus,
      },
      ...TASK_ACTION_COMMON_ITEM,
    ];
  }, [isTaskTags, suggestedValue, t]);

  const latestAction = useMemo(() => {
    const resolutionStatus = last(testCaseResolutionStatus);
    const isAssignedIncidentTask =
      Boolean(task.assignees?.length) ||
      resolutionStatus?.testCaseResolutionStatusType ===
        TestCaseResolutionStatusTypes.Assigned;

    if (isTaskTestCaseResult) {
      return isAssignedIncidentTask
        ? INCIDENT_TASK_ACTION_LIST[0]
        : INCIDENT_TASK_ACTION_LIST[1];
    } else if (isTaskApprovalRequest) {
      return GLOSSARY_TASK_ACTION_LIST[0];
    } else if (showAddSuggestionButton) {
      return noSuggestionTaskMenuOptions[0];
    } else {
      return TASK_ACTION_LIST[0];
    }
  }, [
    showAddSuggestionButton,
    testCaseResolutionStatus,
    isTaskApprovalRequest,
    isTaskTestCaseResult,
    noSuggestionTaskMenuOptions,
    task.assignees,
  ]);

  const [taskAction, setTaskAction] = useState<TaskAction>(latestAction);
  const [isActionLoading, setIsActionLoading] = useState(false);
  const isTaskClosed = isTaskTerminalStatus(task.status);
  const isTaskActionable = deriveIsTaskActionable(
    isTaskClosed,
    isWorkflowDrivenTask,
    Boolean(task.availableTransitions?.length),
    task.status
  );
  const [showEditTaskModel, setShowEditTaskModel] = useState(false);
  const [isEditAssignee, setIsEditAssignee] = useState<boolean>(false);
  const [options, setOptions] = useState<Option[]>([]);
  const [showFeedEditor, setShowFeedEditor] = useState<boolean>(false);
  const [isAssigneeLoading, setIsAssigneeLoading] = useState<boolean>(false);
  const { initialAssignees, assigneeOptions } = useMemo(() => {
    const initialAssignees = generateOptions(task.assignees ?? []);

    return { initialAssignees, assigneeOptions: initialAssignees };
  }, [task.assignees]);

  const taskColumnLabel = useMemo(
    () => getTaskFieldName(fieldPath),
    [fieldPath]
  );

  const taskColumnName = useMemo(() => {
    if (taskColumnLabel) {
      return (
        <Typography className="p-r-xss">
          {taskColumnLabel} {t('label.in-lowercase')}
        </Typography>
      );
    }

    return null;
  }, [taskColumnLabel, t]);

  const taskDisplayMessage = useMemo(() => {
    const taskTypeLabel = t(getTaskTypeMessageKey(task) ?? 'label.task');
    const entityName = entityFQN
      ? getNameFromFQN(entityFQN)
      : task.about?.name ?? '';
    const taskScope = taskColumnLabel
      ? `${taskColumnLabel} ${t('label.in-lowercase')} ${entityName}`
      : entityName;

    return [taskTypeLabel, taskScope].filter(Boolean).join(' ').trim();
  }, [entityFQN, task, taskColumnLabel, t]);
  const shouldRenderTaskPayload = useMemo(() => {
    return hasTaskFormFields(
      isMembershipApproval
        ? readOnlyFormSchema.formSchema
        : taskFormSchema?.formSchema
    );
  }, [
    isMembershipApproval,
    readOnlyFormSchema.formSchema,
    taskFormSchema?.formSchema,
  ]);

  const createdByLink = getTaskCreatorLink(task);

  const darHeaderRows = useMemo(() => {
    if (
      !isWorkflowDrivenTask ||
      !shouldRenderTaskPayload ||
      task.category !== TaskCategory.DataAccess
    ) {
      return undefined;
    }

    return [
      {
        Icon: User01,
        label: t('label.created-by'),
        value: (
          <Link
            className="no-underline flex items-center gap-2"
            to={createdByLink}>
            <UserPopOverCard userName={task.createdBy?.name ?? ''}>
              <ProfilePicture name={task.createdBy?.name ?? ''} width="24" />
            </UserPopOverCard>
            <Typography>{getEntityName(task.createdBy)}</Typography>
          </Link>
        ),
      },
      {
        Icon: AssigneesIcon,
        label: t('label.assignee-plural'),
        value: <ClampedAssignees assignees={task.assignees ?? []} />,
      },
    ];
  }, [
    createdByLink,
    isWorkflowDrivenTask,
    shouldRenderTaskPayload,
    t,
    task.category,
    task.assignees,
    task.createdBy,
  ]);

  const { isOwner, isCreator, isAssignee, isPartOfAssigneeTeam } =
    computeTaskOwnershipFlags(owners, task, currentUser);

  const getFormattedMenuOptions = (
    options: TaskAction[]
  ): TaskActionSplitButtonItem[] =>
    options.map((item) => ({
      key: item.key,
      label: item.label,
      textValue: item.label,
      icon: item.icon,
      'data-testid': `task-action-menu-item-${item.key}`,
    }));

  const handleTaskLinkClick = useCallback(() => {
    navigate({
      pathname: getTaskDetailPathFromTask(task),
    });
  }, [navigate, task]);

  const membershipTitle = getMembershipApprovalTitle(task, t);
  const taskLinkTitleElement = useMemo(() => {
    if (membershipTitle) {
      return (
        <Button
          className="tw:justify-start tw:text-left tw:whitespace-normal"
          color="link-color"
          data-testid="task-title"
          onPress={handleTaskLinkClick}>
          {`#${taskDisplayId} ${membershipTitle}`}
        </Button>
      );
    }

    return isEntityDetailsAvailable ? (
      <EntityPopOverCard entityFQN={entityFQN} entityType={entityType}>
        <Button
          className={TASK_TITLE_BUTTON_CLASS}
          color="link-color"
          data-testid="task-title"
          onPress={handleTaskLinkClick}>
          <Typography
            className="p-0 task-id task-details-id tw:text-link"
            size="text-sm"
            weight="semibold">{`#${taskDisplayId} `}</Typography>

          <Typography
            className="p-xss task-details tw:text-primary"
            size="text-sm"
            weight="regular">
            {t(getTaskTypeMessageKey(task) ?? 'label.task')}
          </Typography>

          {taskColumnName}

          <Typography
            className="break-all entity-link header-link whitespace-normal tw:text-link"
            data-testid="entity-link"
            size="text-sm"
            weight="semibold">
            {getNameFromFQN(entityFQN)}
          </Typography>

          <Typography
            className="p-l-xss entity-type header-link whitespace-normal tw:text-link"
            size="text-sm"
            weight="semibold">{`(${entityType})`}</Typography>
        </Button>
      </EntityPopOverCard>
    ) : null;
  }, [
    entityFQN,
    entityType,
    handleTaskLinkClick,
    isEntityDetailsAvailable,
    membershipTitle,
    task,
    taskColumnName,
    taskDisplayId,
    t,
  ]);

  const refreshIncidentStatus = async (taskId: string) => {
    const refreshed = await getListTestCaseIncidentByStateId(taskId, {
      limit: 1,
    });
    const latest = refreshed?.data?.[0];
    if (latest) {
      updateTestCaseIncidentStatus([...testCaseResolutionStatus, latest]);
    }
  };

  const updateTaskData = async (
    data: { newValue?: string; payload?: TaskPayload; comment?: string },
    resolutionType?: TaskResolutionType,
    transitionId?: string
  ) => {
    if (!task?.id) {
      return;
    }
    try {
      const updatedTask = await resolveTaskAPI(
        task.id,
        getTaskResolveBody(task, {
          transitionId,
          resolutionType,
          comment: data.comment,
          newValue: data.newValue,
          payload: data.payload,
        })
      );
      const taskRemainsOpen = isTaskPendingFurtherApproval(updatedTask);
      showSuccessToast(
        taskRemainsOpen
          ? t('message.vote-recorded-waiting-for-other-approvers')
          : t('server.task-resolved-successfully')
      );

      setActiveTask(updatedTask);
      updateTask(updatedTask);

      await refreshIncidentStatus(task.id);

      if (taskRemainsOpen) {
        await fetchUpdatedThread(task.id, true);
      } else {
        rest.onAfterClose?.();
      }

      rest.onUpdateEntityDetails?.();
    } catch (err) {
      showErrorToast(
        getErrorText(err as AxiosError, t('server.unexpected-error'))
      );
    }
  };

  // Return the transition's declared resolutionType, or undefined if it
  // doesn't have one. Non-terminal transitions (ack, assign, reassign) must
  // NOT default to Approved — the server treats a non-null resolutionType as
  // a terminal resolution and would immediately close the task.
  const getTransitionResolutionType = (
    transition?: TaskAvailableTransition
  ): TaskResolutionType | undefined => transition?.resolutionType;

  const getTransitionForResolution = useCallback(
    (resolutionType: TaskResolutionType) =>
      task.availableTransitions?.find(
        (transition) => transition.resolutionType === resolutionType
      ) ??
      task.availableTransitions?.find((transition) =>
        resolutionType === TaskResolutionType.Rejected
          ? transition.id === 'reject'
          : transition.id === 'approve'
      ),
    [task.availableTransitions]
  );

  const shouldOpenWorkflowTransitionModal = useCallback(
    (transition?: TaskAvailableTransition) => {
      if (!isWorkflowDrivenTask || !transition) {
        return false;
      }

      return (
        transition.requiresComment === true ||
        hasTaskFormFields(
          getTaskTransitionFormSchema(taskFormSchema, transition)
        )
      );
    },
    [isWorkflowDrivenTask, taskFormSchema]
  );

  const runWorkflowTransition = useCallback(
    (
      transition: TaskAvailableTransition,
      payload: TaskPayload = initialTaskPayload
    ) => {
      const transitionUiSchema = getTaskTransitionUiSchema(
        taskFormSchema,
        transition
      );
      const commentText =
        typeof payload.comment === 'string' ? payload.comment : undefined;

      updateTaskData(
        {
          newValue: getTaskResolutionNewValue(
            task,
            payload,
            transitionUiSchema
          ),
          payload: getTaskResolvePayload(
            task,
            payload,
            taskFormSchema,
            transition
          ),
          comment: commentText,
        },
        getTransitionResolutionType(transition),
        transition.id
      );
    },
    [initialTaskPayload, task, taskFormSchema, updateTaskData]
  );

  const onGlossaryTaskResolve = (status = 'approved') => {
    const resolutionType =
      status.toLowerCase() === 'approved'
        ? TaskResolutionType.Approved
        : TaskResolutionType.Rejected;
    let newValue = suggestedValue;
    if (isApprovalWorkflowTask) {
      newValue =
        status.toLowerCase() === 'approved'
          ? taskHandler.approvedValue
          : taskHandler.rejectedValue;
    }
    updateTaskData({ newValue }, resolutionType);
  };

  const onTaskResolve = () => {
    if (isWorkflowDrivenTask && selectedTransition) {
      // Assignment transitions (assign/reassign) need the inline assignee
      // picker, not the form modal. The assignee picker is the same UI used
      // by the INCIDENT_TASK_ACTION_LIST "Re-assign" action.
      if (selectedTransition.targetStageId === 'assigned') {
        setIsEditAssignee(true);

        return;
      }

      if (shouldOpenWorkflowTransitionModal(selectedTransition)) {
        setShowEditTaskModel(true);

        return;
      }

      runWorkflowTransition(selectedTransition);

      return;
    }

    const newValue = getTaskResolutionNewValue(
      task,
      initialTaskPayload,
      taskFormSchema?.uiSchema
    );

    if (
      !isApprovalWorkflowTask &&
      shouldRequireTaskResolutionValue(taskFormSchema?.uiSchema) &&
      isEmpty(newValue)
    ) {
      showErrorToast(
        t('message.field-text-is-required', {
          fieldText: isTaskTags
            ? t('label.tag-plural')
            : t('label.description'),
        })
      );

      return;
    }

    updateTaskData(
      {
        newValue: isApprovalWorkflowTask ? taskHandler.approvedValue : newValue,
        payload: getTaskResolvePayload(
          task,
          initialTaskPayload,
          taskFormSchema
        ),
      },
      TaskResolutionType.Approved
    );
  };

  const onEditAndSuggest = ({ payload }: { payload: TaskPayload }) => {
    if (isWorkflowDrivenTask && selectedTransition) {
      const requiredFields = activeTaskFormSchema?.formSchema?.required;
      if (
        Array.isArray(requiredFields) &&
        requiredFields.some(
          (field) => typeof field !== 'string' || !payload?.[field]
        )
      ) {
        showErrorToast(
          t('message.field-text-is-required', {
            fieldText: t('label.required-field-plural'),
          })
        );

        return;
      }
      if (
        isTransitionCommentMissing(taskFormSchema, selectedTransition, payload)
      ) {
        showErrorToast(
          t('message.field-text-is-required', {
            fieldText: t('label.comment'),
          })
        );

        return;
      }
      runWorkflowTransition(selectedTransition, payload);

      return;
    }

    updateTaskData(
      {
        newValue: getTaskResolutionNewValue(
          task,
          payload,
          taskFormSchema?.uiSchema
        ),
        payload: getTaskResolvePayload(task, payload, taskFormSchema),
      },
      TaskResolutionType.Approved
    );
  };

  const { hasEditAccess, shouldEditAssignee } = computeTaskEditAccessFlags({
    isAdminUser: Boolean(isAdminUser),
    isAssignee,
    isOwner,
    isCreator,
    isPartOfAssigneeTeam,
    hasGlossaryReviewer,
    isTaskClosed,
    ownersCount: owners.length,
  });

  const [hasAddedComment, setHasAddedComment] = useState<boolean>(false);
  const [recentComment, setRecentComment] = useState<string>('');
  const onSave = (message: string) => {
    postFeed(message, task?.id ?? '', true)
      .catch(() => {
        // ignore since error is displayed in toast in the parent promise.
      })
      .finally(() => {
        setHasAddedComment(true);
        setShowFeedEditor(false);
        setRecentComment(message);
      });
  };

  const onTaskReject = async () => {
    const rejectedTransition = getTransitionForResolution(
      TaskResolutionType.Rejected
    );

    if (!task?.id) {
      return;
    }

    // A reject that needs a reason opens its form, as picking it does.
    const needsComment =
      isWorkflowDrivenTask &&
      rejectedTransition !== undefined &&
      isTransitionCommentRequired(taskFormSchema, rejectedTransition);
    if (needsComment) {
      setSelectedTransitionId(rejectedTransition.id);
      setShowEditTaskModel(true);

      return;
    }

    updateTaskData(
      {
        newValue: isApprovalWorkflowTask
          ? taskHandler.rejectedValue
          : undefined,
      },
      TaskResolutionType.Rejected,
      rejectedTransition?.id
    );
    setShowEditTaskModel(false);
  };

  const onTaskClose = async () => {
    if (!isApprovalWorkflowTask && !hasAddedComment) {
      showErrorToast(t('server.task-closed-without-comment'));

      return;
    }

    if (!task?.id) {
      return;
    }

    const updatedComment = recentComment;
    try {
      await closeTaskAPI(task.id, updatedComment);
      showSuccessToast(t('server.task-closed-successfully'));
      rest.onAfterClose?.();
      rest.onUpdateEntityDetails?.();
    } catch (err) {
      showErrorToast(err as AxiosError);
    }
  };

  const handleMenuItemClick = (key: string) => {
    if (key === TaskActionMode.EDIT) {
      setShowEditTaskModel(true);
    } else if (key === TaskActionMode.CLOSE) {
      onTaskReject();
    } else {
      onTaskResolve();
    }
    setTaskAction(
      [
        ...TASK_ACTION_LIST,
        ...GLOSSARY_TASK_ACTION_LIST,
        ...INCIDENT_TASK_ACTION_LIST,
      ].find((action) => action.key === key) ?? TASK_ACTION_LIST[0]
    );
  };

  const onTestCaseIncidentAssigneeUpdate = async () => {
    const taskId = task.id;
    if (!taskId || !updatedAssignees?.length) {
      return;
    }
    setIsActionLoading(true);
    const resolutionStatus = last(testCaseResolutionStatus);
    const transitionId =
      resolutionStatus?.testCaseResolutionStatusType ===
      TestCaseResolutionStatusTypes.Assigned
        ? 'reassign'
        : 'assign';
    const assignee = updatedAssignees[0];
    try {
      const updatedTask = await transitionIncident(taskId, {
        transitionId,
        payload: {
          assignees: [
            {
              id: assignee.value,
              type: assignee.type ?? 'user',
              name: assignee.name,
              fullyQualifiedName: assignee.name,
              displayName: assignee.displayName,
            },
          ],
        },
      });
      setActiveTask(updatedTask);
      updateTask(updatedTask);
      await refreshIncidentStatus(taskId);
      setIsEditAssignee(false);
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setIsActionLoading(false);
    }
  };

  const onTestCaseIncidentResolve = async ({
    payload: resolutionPayload,
  }: {
    payload?: TaskPayload;
  }) => {
    const taskId = task.id;
    if (!taskId) {
      return;
    }
    setIsActionLoading(true);
    const testCaseFailureReason = resolutionPayload?.rootCause as
      | TestCaseFailureReasonType
      | undefined;
    const testCaseFailureComment = String(resolutionPayload?.resolution ?? '');
    try {
      await transitionIncident(taskId, {
        transitionId: 'resolve',
        resolutionType: TaskResolutionType.Completed,
        comment: testCaseFailureComment || undefined,
        payload: testCaseFailureReason ? { testCaseFailureReason } : undefined,
      });
      await refreshIncidentStatus(taskId);
      rest.onAfterClose?.();
      setShowEditTaskModel(false);
    } catch (error) {
      showErrorToast(
        getErrorText(error as AxiosError, t('server.unexpected-error'))
      );
    } finally {
      setIsActionLoading(false);
    }
  };

  const handleTaskMenuClick = (key: string) => {
    setTaskAction(
      INCIDENT_TASK_ACTION_LIST.find((action) => action.key === key) ??
        INCIDENT_TASK_ACTION_LIST[0]
    );
    switch (key) {
      case TaskActionMode.RE_ASSIGN:
        setIsEditAssignee(true);

        break;
      case TaskActionMode.RESOLVE:
        setShowEditTaskModel(true);

        break;
    }
  };

  const onTestCaseTaskDropdownClick = () => {
    if (taskAction.key === TaskActionMode.RESOLVE) {
      setShowEditTaskModel(true);
    } else {
      handleTaskMenuClick(taskAction.key);
    }
  };

  const handleGlossaryTaskMenuClick = (key: string) => {
    setTaskAction(
      GLOSSARY_TASK_ACTION_LIST.find((action) => action.key === key) ??
        GLOSSARY_TASK_ACTION_LIST[0]
    );
    switch (key) {
      case TaskActionMode.RESOLVE:
        onTaskResolve();

        break;

      case TaskActionMode.CLOSE:
        onGlossaryTaskResolve('rejected');

        break;
    }
  };

  const handleNoSuggestionMenuItemClick = (key: string) => {
    if (key === TaskActionMode.EDIT) {
      setShowEditTaskModel(true);
    } else {
      onTaskClose();
    }
    setTaskAction(
      noSuggestionTaskMenuOptions.find((action) => action.key === key) ??
        noSuggestionTaskMenuOptions[0]
    );
  };

  const onTaskDropdownClick = () => {
    if (taskAction.key === TaskActionMode.RESOLVE) {
      handleMenuItemClick(taskAction.key);
    } else {
      onTaskReject();
    }
  };

  const onNoSuggestionTaskDropdownClick = () => {
    if (taskAction.key === TaskActionMode.EDIT) {
      handleNoSuggestionMenuItemClick(taskAction.key);
    } else {
      onTaskClose();
    }
  };

  const { hasWorkflowAccess: canResolveWorkflow, showsWorkflowActions } =
    computeWorkflowTaskAccess({
      isRequestApproval: task.type === TaskEntityType.RequestApproval,
      hasChangeRequest: Boolean(changeRequestId),
      isAssignee,
      isPartOfAssigneeTeam: Boolean(isPartOfAssigneeTeam),
      hasEditAccess,
      isCreator,
    });

  const workflowTransitionActions = useMemo(() => {
    if (
      !isWorkflowDrivenTask ||
      !availableTransitions?.length ||
      !showsWorkflowActions
    ) {
      return null;
    }

    const hasWorkflowAccess = reviewReady && canResolveWorkflow;
    const menuItems: TaskActionSplitButtonItem[] = availableTransitions.map(
      (transition) => ({
        key: transition.id,
        label: transition.label,
        textValue: transition.label,
        'data-testid': `workflow-transition-menu-item-${transition.id}`,
      })
    );

    const handleWorkflowTransitionSelect = (transitionId: string) => {
      const transition = availableTransitions?.find(
        (candidate) => candidate.id === transitionId
      );

      if (!transition) {
        return;
      }

      setSelectedTransitionId(transition.id);

      // Assignment transitions need the inline assignee picker
      if (transition.targetStageId === 'assigned') {
        setIsEditAssignee(true);

        return;
      }

      if (shouldOpenWorkflowTransitionModal(transition)) {
        setShowEditTaskModel(true);

        return;
      }

      runWorkflowTransition(transition);
    };

    if (availableTransitions.length === 1 && selectedTransition) {
      return (
        <Box align="end" data-testid="task-cta-buttons" gap={2} justify="end">
          <Button
            className="task-action-button"
            color="primary"
            data-testid="workflow-task-action-primary"
            isDisabled={!hasWorkflowAccess}
            isLoading={isActionLoading}
            onPress={() =>
              handleWorkflowTransitionSelect(selectedTransition.id)
            }>
            {selectedTransition.label}
          </Button>
        </Box>
      );
    }

    return (
      <Box align="end" data-testid="task-cta-buttons" gap={2} justify="end">
        <TaskActionSplitButton
          data-testid="workflow-task-action-dropdown"
          isDisabled={!hasWorkflowAccess}
          isLoading={isActionLoading}
          items={menuItems}
          label={selectedTransition?.label ?? t('label.resolve')}
          selectedKey={selectedTransition?.id}
          testIdPrefix="workflow-task-action"
          onAction={handleWorkflowTransitionSelect}
          onPrimaryPress={() => {
            if (selectedTransition) {
              handleWorkflowTransitionSelect(selectedTransition.id);
            }
          }}
        />
      </Box>
    );
  }, [
    canResolveWorkflow,
    showsWorkflowActions,
    isActionLoading,
    isWorkflowDrivenTask,
    runWorkflowTransition,
    reviewReady,
    selectedTransition,
    shouldOpenWorkflowTransitionModal,
    availableTransitions,
    t,
  ]);

  const approvalWorkflowActions = useMemo(() => {
    const hasApprovalAccess =
      isAssignee || (Boolean(isPartOfAssigneeTeam) && !isCreator);

    return (
      <Box align="end" data-testid="task-cta-buttons" gap={2} justify="end">
        <Tooltip
          excludeTriggerFromTabOrder
          isDisabled={hasApprovalAccess}
          title={t('message.only-reviewers-can-approve-or-reject')}
          triggerClassName="tw:inline-flex">
          <TaskActionSplitButton
            data-testid="glossary-accept-reject-task-dropdown"
            isDisabled={!hasApprovalAccess}
            items={getFormattedMenuOptions(GLOSSARY_TASK_ACTION_LIST)}
            label={taskAction.label}
            selectedKey={taskAction.key}
            testIdPrefix="glossary-task-action"
            onAction={handleGlossaryTaskMenuClick}
            onPrimaryPress={() => handleGlossaryTaskMenuClick(taskAction.key)}
          />
        </Tooltip>
      </Box>
    );
  }, [
    taskAction,
    isAssignee,
    isCreator,
    isPartOfAssigneeTeam,
    handleGlossaryTaskMenuClick,
    onTaskDropdownClick,
    taskHandler.approvedValue,
    taskHandler.rejectedValue,
    t,
  ]);

  const testCaseResultFlow = useMemo(() => {
    const editPermission = checkPermission(
      Operation.EditAll,
      ResourceEntity.TEST_CASE,
      permissions
    );
    const hasApprovalAccess = isAssignee || isCreator || editPermission;

    return (
      <div className=" d-flex justify-end items-center gap-4">
        <TaskActionSplitButton
          data-testid="task-cta-buttons"
          isLoading={isActionLoading}
          isMenuDisabled={!hasApprovalAccess}
          items={getFormattedMenuOptions(INCIDENT_TASK_ACTION_LIST)}
          label={taskAction.label}
          selectedKey={taskAction.key}
          testIdPrefix="incident-task-action"
          onAction={handleTaskMenuClick}
          onPrimaryPress={onTestCaseTaskDropdownClick}
        />
      </div>
    );
  }, [
    task,
    isAssignee,
    isActionLoading,
    isCreator,
    isPartOfAssigneeTeam,
    onTestCaseTaskDropdownClick,
    permissions,
    taskAction,
  ]);

  const actionButtons = useMemo(() => {
    if (isWorkflowDrivenTask) {
      return workflowTransitionActions;
    }

    if (isTaskApprovalRequest || isTaskRecognizerFeedbackApproval) {
      return approvalWorkflowActions;
    }

    if (isTaskTestCaseResult) {
      return testCaseResultFlow;
    }

    return (
      <Box align="end" data-testid="task-cta-buttons" gap={2} justify="end">
        {isCreator && !hasEditAccess && (
          <Button
            color="secondary"
            data-testid="close-button"
            onPress={onTaskClose}>
            {t('label.close')}
          </Button>
        )}
        {hasEditAccess && (
          <>
            {showAddSuggestionButton ? (
              <div className="d-flex justify-end gap-2">
                <TaskActionSplitButton
                  data-testid="add-close-task-dropdown"
                  items={getFormattedMenuOptions(noSuggestionTaskMenuOptions)}
                  label={taskAction.label}
                  selectedKey={taskAction.key}
                  testIdPrefix="no-suggestion-task-action"
                  onAction={handleNoSuggestionMenuItemClick}
                  onPrimaryPress={onNoSuggestionTaskDropdownClick}
                />
              </div>
            ) : (
              <TaskActionSplitButton
                data-testid="edit-accept-task-dropdown"
                items={getFormattedMenuOptions(TASK_ACTION_LIST)}
                label={taskAction.label}
                selectedKey={taskAction.key}
                testIdPrefix="edit-accept-task-action"
                onAction={handleMenuItemClick}
                onPrimaryPress={() => handleMenuItemClick(taskAction.key)}
              />
            )}
          </>
        )}
      </Box>
    );
  }, [
    onTaskClose,
    task,
    onTaskResolve,
    handleMenuItemClick,
    taskAction,
    isTaskApprovalRequest,
    isTaskRecognizerFeedbackApproval,
    isWorkflowDrivenTask,
    showAddSuggestionButton,
    isCreator,
    approvalWorkflowActions,
    testCaseResultFlow,
    isTaskTestCaseResult,
    workflowTransitionActions,
    handleNoSuggestionMenuItemClick,
    onNoSuggestionTaskDropdownClick,
    hasEditAccess,
    noSuggestionTaskMenuOptions,
    t,
  ]);

  const initialFormValue = useMemo(
    () => ({ payload: initialTaskPayload }),
    [initialTaskPayload]
  );

  const handleAssigneeUpdate = async () => {
    setIsAssigneeLoading(true);
    try {
      const patch = [
        {
          op: 'replace' as const,
          path: '/assignees',
          value: (updatedAssignees ?? []).map((assignee: Option) => ({
            id: assignee.value,
            type: assignee.type,
          })),
        },
      ];
      const data = await patchTask(task.id, patch);
      setIsEditAssignee(false);
      updateTask(data);
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setIsAssigneeLoading(false);
    }
  };

  useEffect(() => {
    setUpdatedAssignees(initialAssignees);
    setOptions(assigneeOptions);
  }, [initialAssignees, assigneeOptions]);

  useEffect(() => {
    let active = true;
    setTaskFormSchema(getDefaultTaskFormSchema(task.type, task.category));
    getResolvedTaskFormSchema(task.type, task.category, {
      // Prefer the schema the backend stamped on the task, falling back to
      // payload-based disambiguation for Suggestion variants (description vs
      // tag share one taskType+taskCategory binding). See TaskFormSchemaUtils.
      taskFormSchemaId: task.taskFormSchemaId,
      payload: task.payload,
    }).then((schema) => active && setTaskFormSchema(schema));

    return () => {
      active = false;
    };
  }, [task.category, task.type, task.taskFormSchemaId, task.payload]);

  useEffect(() => {
    setSelectedTransitionId(defaultTransition?.id);
  }, [defaultTransition, task.id]);

  useEffect(() => {
    setEditablePayload(initialFormValue.payload);
  }, [initialFormValue]);

  useEffect(() => {
    setTaskAction(latestAction);
  }, [latestAction]);

  const handleEditClick = () => {
    setIsEditAssignee(true);
  };

  // Stands in for the antd Form.Item `required` rule: checked on change and on save.
  const handleAssigneesChange = (values: Option[]) => {
    setUpdatedAssignees(values);
    setIsAssigneesInvalid(isEmpty(values));
  };

  const validateAssignees = () => {
    const isInvalid = isEmpty(updatedAssignees);
    setIsAssigneesInvalid(isInvalid);

    return !isInvalid;
  };

  const editAssigneeButton = shouldEditAssignee ? (
    <ButtonUtility
      data-testid="edit-assignees"
      icon={Edit01}
      tooltip={t('label.edit-entity', {
        entity: t('label.assignee-plural'),
      })}
      onClick={handleEditClick}
    />
  ) : null;

  const renderAssigneeEditor = () => (
    <div className="w-full tw:mb-6" data-testid="assignees">
      <InlineEdit
        className="assignees-edit-input"
        direction="horizontal"
        isLoading={isAssigneeLoading}
        onCancel={() => {
          setIsEditAssignee(false);
          setUpdatedAssignees(initialAssignees);
          setIsAssigneesInvalid(false);
        }}
        onSave={() => {
          if (validateAssignees()) {
            handleAssigneeUpdate();
          }
        }}>
        <Assignees
          disabled={owners.length > 0}
          id="assignees"
          options={options}
          value={updatedAssignees ?? []}
          onChange={handleAssigneesChange}
          onSearch={(query) =>
            fetchOptions({
              query,
              setOptions,
              currentUserId: currentUser?.id,
              initialOptions: assigneeOptions,
            })
          }
        />
      </InlineEdit>
      {isAssigneesInvalid && (
        <HintText isInvalid>
          {t('message.field-text-is-required', {
            fieldText: t('label.assignee-plural'),
          })}
        </HintText>
      )}
    </div>
  );

  function renderTaskHeader() {
    return isTaskTestCaseResult ? (
      <TaskTabIncidentManagerHeaderNewFromTask task={task} />
    ) : (
      <div
        className={classNames(
          'd-flex justify-between flex-wrap gap-2 relative',
          {
            'flex-column': isEditAssignee,
          }
        )}>
        <div className="d-flex gap-2 tw:w-full" data-testid="task-assignees">
          <Grid className="tw:w-full tw:items-center" colGap="2" rowGap="4">
            <Grid.Item span={8}>
              <Box align="center" className="text-grey-muted" gap={2}>
                <User01 className="tw:text-utility-gray-500" size={16} />
                <Typography
                  className="incident-manager-details-label"
                  color="secondary"
                  size="text-sm"
                  weight="regular">
                  {t('label.created-by')}
                </Typography>
              </Box>
            </Grid.Item>
            <Grid.Item span={1}>
              <Typography color="secondary" size="text-sm">
                :
              </Typography>
            </Grid.Item>
            <Grid.Item span={15}>
              <TaskCreatorLink
                className="no-underline flex items-center gap-2"
                openInNewTab={Boolean(membershipApproval)}
                reference={task.createdBy}
                to={createdByLink}>
                <UserPopOverCard userName={task.createdBy?.name ?? ''}>
                  <div className="d-flex items-center">
                    <ProfilePicture
                      name={task.createdBy?.name ?? ''}
                      width="24"
                    />
                  </div>
                </UserPopOverCard>

                <Typography>{getEntityName(task.createdBy)}</Typography>
              </TaskCreatorLink>
            </Grid.Item>

            {isEditAssignee ? (
              <Grid.Item span={24}>{renderAssigneeEditor()}</Grid.Item>
            ) : (
              <>
                <Grid.Item span={8}>
                  <Box align="center" className="text-grey-muted" gap={2}>
                    <AssigneesIcon
                      className="tw:text-utility-gray-500"
                      size={16}
                    />
                    <Typography
                      className="incident-manager-details-label"
                      color="secondary"
                      size="text-sm"
                      weight="regular">
                      {t('label.assignee-plural')}
                    </Typography>
                  </Box>
                </Grid.Item>
                <Grid.Item span={1}>
                  <Typography color="secondary" size="text-sm">
                    :
                  </Typography>
                </Grid.Item>
                <Grid.Item className="tw:flex tw:gap-2" span={15}>
                  {task?.assignees?.length === 1 ? (
                    <div className="d-flex items-center gap-2">
                      <UserPopOverCard userName={task?.assignees[0].name ?? ''}>
                        <div className="d-flex items-center">
                          <ProfilePicture
                            name={task?.assignees[0].name ?? ''}
                            width="24"
                          />
                        </div>
                      </UserPopOverCard>
                      <Typography className="text-grey-body">
                        <TaskPersonLink
                          openInNewTab={Boolean(membershipApproval)}
                          reference={task.assignees[0]}
                        />
                      </Typography>
                      {editAssigneeButton}
                    </div>
                  ) : (
                    <Owner
                      hasPermission={shouldEditAssignee}
                      isCompactView={false}
                      owners={task?.assignees}
                      selectorContent={editAssigneeButton}
                      showLabel={false}
                    />
                  )}
                </Grid.Item>
              </>
            )}
          </Grid>
        </div>
      </div>
    );
  }

  const taskHeader = renderTaskHeader();

  const renderActionRequired = () => {
    if (!actionButtons) {
      return null;
    }

    if (React.isValidElement(actionButtons)) {
      const childrenProps = actionButtons.props as {
        children: React.ReactNode;
      };
      const childrenCount = React.Children.toArray(
        childrenProps.children
      ).length;
      if (childrenCount === 0) {
        return null;
      }
    }

    return (
      <div className={ACTION_REQUIRED_CARD_CLASS}>
        <div>
          <Typography
            className="action-required-text tw:grow tw:text-secondary"
            size="text-sm"
            weight="medium">
            {membershipApproval ? (
              <MembershipApprovalPrompt
                assetPath={getMembershipApprovalAssetPath(task, true)}
                change={membershipApproval}
              />
            ) : (
              t('label.action-required')
            )}
          </Typography>
        </div>
        {actionButtons}
      </div>
    );
  };

  const closeFeedEditor = useCallback(() => {
    setShowFeedEditor(false);
  }, []);

  const showRejectInEditModal = useMemo(() => {
    // On the reject transition's own form, OK is the reject.
    const isRejectForm =
      isWorkflowDrivenTask &&
      selectedTransition !== undefined &&
      isRejectTransition(selectedTransition);

    return !isTaskTestCaseResult && !showAddSuggestionButton && !isRejectForm;
  }, [
    isTaskTestCaseResult,
    showAddSuggestionButton,
    isWorkflowDrivenTask,
    selectedTransition,
  ]);

  const closeEditTaskModal = () => {
    setEditablePayload(initialTaskPayload);
    setShowEditTaskModel(false);
  };

  const editTaskModalFooter = (
    <>
      <Button color="secondary" onPress={closeEditTaskModal}>
        {t('label.cancel')}
      </Button>
      {showRejectInEditModal ? (
        <Button color="secondary" onPress={onTaskReject}>
          {t('label.reject')}
        </Button>
      ) : null}
      <Button
        color="primary"
        onPress={() =>
          onEditAndSuggest({ payload: editablePayload ?? initialTaskPayload })
        }>
        {t('label.ok')}
      </Button>
    </>
  );

  const comments = useMemo(() => {
    if (isPostsLoading) {
      return (
        <Box className="m-y-md" direction="col" gap={4}>
          <SkeletonParagraph />
          <SkeletonParagraph />
          <SkeletonParagraph />
        </Box>
      );
    }

    const sortedComments = orderBy(
      task.comments ?? [],
      ['createdAt'],
      ['desc']
    );

    return (
      <div className="p-l-0 p-r-0" data-testid="feed-replies">
        {sortedComments.map((comment, index, arr) => {
          const { canEdit, canDelete } = resolveCommentPermissions(
            currentUser,
            comment
          );

          return (
            <CommentCard
              canDelete={canDelete}
              canEdit={canEdit}
              closeFeedEditor={closeFeedEditor}
              isLastReply={index === arr.length - 1}
              key={comment.id}
              reply={comment}
              onDelete={async () => {
                try {
                  await deleteTaskComment(task.id, comment.id);
                  await fetchUpdatedThread(task.id, true);
                } catch (error) {
                  // The REST helpers throw without surfacing anything of their
                  // own. Rethrow after toasting so the card leaves the
                  // confirmation open for a retry instead of dismissing it as
                  // though the delete had succeeded.
                  showErrorToast(error as AxiosError);

                  throw error;
                }
              }}
              onEdit={async (message) => {
                try {
                  await editTaskComment(task.id, comment.id, message);
                  await fetchUpdatedThread(task.id, true);
                } catch (error) {
                  showErrorToast(error as AxiosError);

                  throw error;
                }
              }}
            />
          );
        })}
      </div>
    );
  }, [task, closeFeedEditor, isPostsLoading, currentUser, fetchUpdatedThread]);

  useEffect(() => {
    closeFeedEditor();
  }, [closeFeedEditor, task.id]);

  useEffect(() => {
    setHasAddedComment(false);
  }, [task.id]);

  const taskTitleDisplayName = task.displayName ?? taskDisplayMessage;

  // Memoised: each description is parsed and word-diffed, and the comment editor re-renders this
  // component on every keystroke.
  const proposedChangesSection = useMemo(() => {
    const incompleteWarning = proposedChangesIncomplete && (
      <Typography
        className="tw:mb-2 tw:block"
        color="warning"
        data-testid="proposed-changes-incomplete"
        size="text-xs">
        {t('message.proposed-changes-incomplete')}
      </Typography>
    );
    if (membershipApproval) {
      return (
        <>
          {incompleteWarning}
          <MembershipApprovalSummary change={membershipApproval} />
        </>
      );
    }

    if (changeRequestId) {
      return (
        <div>
          <div className={PROPOSED_CHANGES_CLASS}>
            <Typography
              className="task-proposed-changes-title tw:mb-2 tw:block tw:text-primary"
              size="text-sm"
              weight="semibold">
              {t('label.proposed-change-plural')}
            </Typography>
            <ChangeRequestChangesById
              changeRequestId={changeRequestId}
              version={task.updatedAt}
            />
          </div>
        </div>
      );
    }
    if (
      isOntologyReviewTask(task) ||
      (proposedChanges === null && !proposedChangesIncomplete)
    ) {
      return null;
    }

    return (
      <div>
        <div className={PROPOSED_CHANGES_CLASS}>
          <Typography
            className="task-proposed-changes-title tw:mb-2 tw:block tw:text-primary"
            size="text-sm"
            weight="semibold">
            {t('label.proposed-change-plural')}
          </Typography>
          {incompleteWarning}
          <div className="task-proposed-changes-fields tw:flex tw:flex-col tw:gap-2">
            {Object.entries(proposedChanges ?? NO_PROPOSED_CHANGES).map(
              ([field, { added, removed }]) => {
                const getUrl = FIELD_ROUTE_MAP[field];
                const isTextEdit =
                  TEXT_DIFF_FIELDS.has(getProposedFieldLeaf(field)) &&
                  removed.length === 1 &&
                  added.length === 1 &&
                  !isMostlyRewritten(
                    getProposedChangeText(field, removed[0]),
                    getProposedChangeText(field, added[0])
                  );

                return (
                  <div
                    className="task-proposed-changes-field-row tw:flex tw:items-start tw:gap-2"
                    key={field}>
                    <Typography
                      className="task-proposed-changes-field-name tw:min-w-[100px] tw:pt-0.5 tw:text-(length:--tw-text-xs)"
                      color="secondary"
                      weight="medium">
                      {startCase(field)}
                    </Typography>
                    {isTextEdit ? (
                      <Typography
                        as="div"
                        className="tw:whitespace-pre-wrap tw:break-words"
                        data-testid={`proposed-changes-${field}-diff`}
                        size="text-sm">
                        {getTextDiffElements(
                          getProposedChangeText(field, removed[0]),
                          getProposedChangeText(field, added[0])
                        )}
                      </Typography>
                    ) : (
                      <div className="task-proposed-changes-chips tw:flex tw:flex-wrap tw:gap-1">
                        {removed.map((val) =>
                          getUrl ? (
                            <Link
                              className={REMOVED_CHIP_CLASS}
                              key={`${field}-removed-${val}`}
                              to={getUrl(val)}>
                              {val}
                            </Link>
                          ) : (
                            <span
                              className={REMOVED_CHIP_CLASS}
                              key={`${field}-removed-${val}`}>
                              {getProposedChangeText(field, val)}
                            </span>
                          )
                        )}
                        {added.map((val) =>
                          getUrl ? (
                            <Link
                              className={ADDED_CHIP_CLASS}
                              key={`${field}-added-${val}`}
                              to={getUrl(val)}>
                              {val}
                            </Link>
                          ) : (
                            <span
                              className={ADDED_CHIP_CLASS}
                              key={`${field}-added-${val}`}>
                              {getProposedChangeText(field, val)}
                            </span>
                          )
                        )}
                      </div>
                    )}
                  </div>
                );
              }
            )}
          </div>
        </div>
      </div>
    );
  }, [
    changeRequestId,
    membershipApproval,
    proposedChanges,
    proposedChangesIncomplete,
    task,
    t,
  ]);

  const renderFeedbackOrTaskPayload = () => {
    if (isOntologyReviewTask(task) && ReviewPanel) {
      return <ReviewPanel task={task} onReadyChange={handleReviewReady} />;
    }

    if (isTaskRecognizerFeedbackApproval) {
      return task.payload ? (
        <div className="feedback-details-container">
          <FeedbackApprovalTask task={task} />
        </div>
      ) : null;
    }

    if (task.type === TaskEntityType.MetadataCompletion) {
      return <MetadataCompletionTask task={task} />;
    }

    if (!shouldRenderTaskPayload) {
      return null;
    }

    return (
      <div
        className="task-payload-details-container"
        data-testid="task-payload-details">
        <TaskPayloadSchemaFields
          formatters={
            task.category === TaskCategory.DataAccess
              ? DAR_FIELD_FORMATTERS
              : undefined
          }
          headerRows={darHeaderRows}
          icons={
            task.category === TaskCategory.DataAccess
              ? DAR_FIELD_ICONS
              : undefined
          }
          mode="read"
          payload={readOnlyTaskPayload}
          schema={readOnlyFormSchema.formSchema}
          uiSchema={readOnlyFormSchema.uiSchema}
        />
      </div>
    );
  };

  const renderActionRequiredSection = () => {
    // A Revise and resubmit task is completed by editing the asset; it has no action of its own.
    if (!isTaskActionable || rest.isOpenInDrawer || isRevisionRequest(task)) {
      return null;
    }

    return renderActionRequired();
  };

  const renderCommentsSection = () => {
    const commentsTitleClassName = classNames('activity-feed-comments-title', {
      'm-b-md': isTaskActionable && !showFeedEditor,
    });
    const hasNoComments = (task?.comments?.length ?? 0) === 0;
    const feedEditorClassName = classNames('m-t-md', {
      'm-b-md': (showFeedEditor && hasNoComments) || rest.isOpenInDrawer,
    });

    return (
      <div>
        <div className="activity-feed-comments-container d-flex flex-col tw:mt-5 tw:rounded-xl tw:border-[0.5px] tw:border-utility-gray-blue-100 tw:bg-utility-gray-blue-50 tw:p-4">
          <Typography className={commentsTitleClassName}>
            {t('label.comment-plural')}
          </Typography>

          {showFeedEditor ? (
            <div className={feedEditorClassName}>
              <CommentComposer
                // Revealed by a click on its placeholder, so it takes focus.
                focused
                onSave={onSave}
              />
            </div>
          ) : (
            isTaskActionable && (
              <div className="d-flex gap-2">
                <div className="profile-picture tw:size-8">
                  <UserPopOverCard userName={currentUser?.name ?? ''}>
                    <div className="d-flex items-center">
                      <ProfilePicture
                        key={task.id}
                        name={currentUser?.name ?? ''}
                        width="32"
                      />
                    </div>
                  </UserPopOverCard>
                </div>

                {/* Read-only: focusing it reveals the editor, which takes the focus. */}
                <Input
                  isReadOnly
                  inputDataTestId="comments-input-field"
                  placeholder={t('message.input-placeholder')}
                  size="sm"
                  onFocus={() => setShowFeedEditor(true)}
                />
              </div>
            )
          )}

          {comments}
        </div>
      </div>
    );
  };

  const renderPrimaryTaskModal = () => {
    const payloadFields = (
      <TaskPayloadSchemaFields
        payload={editablePayload ?? initialTaskPayload}
        schema={activeTaskFormSchema?.formSchema}
        uiSchema={activeTaskFormSchema?.uiSchema}
        onChange={setEditablePayload}
      />
    );

    if (isTaskTestCaseResult && !isWorkflowDrivenTask) {
      return (
        <ModalOverlay
          isDismissable={false}
          isOpen={showEditTaskModel}
          onOpenChange={(isOpen) => !isOpen && setShowEditTaskModel(false)}>
          <Modal>
            <Dialog
              title={`${t('label.resolve')} ${t(
                'label.task'
              )} #${taskDisplayId}`}
              width={768}>
              <Dialog.Content>{payloadFields}</Dialog.Content>
              <Dialog.Footer>
                <Button
                  color="secondary"
                  onPress={() => setShowEditTaskModel(false)}>
                  {t('label.cancel')}
                </Button>
                <Button
                  color="primary"
                  isLoading={isActionLoading}
                  onPress={() =>
                    onTestCaseIncidentResolve({
                      payload: editablePayload ?? initialTaskPayload,
                    })
                  }>
                  {t('label.save')}
                </Button>
              </Dialog.Footer>
            </Dialog>
          </Modal>
        </ModalOverlay>
      );
    }

    const editModalTitle =
      isWorkflowDrivenTask && selectedTransition
        ? `${selectedTransition.label} #${taskDisplayId} ${taskTitleDisplayName}`
        : `${t('label.edit-entity', {
            entity: t('label.task-lowercase'),
          })} #${taskDisplayId} ${taskTitleDisplayName}`;

    return (
      <ModalOverlay
        isDismissable={false}
        isOpen={showEditTaskModel}
        onOpenChange={(isOpen) => !isOpen && closeEditTaskModal()}>
        <Modal>
          <Dialog
            data-testid="suggestion-edit-task-modal"
            title={editModalTitle}
            width={768}>
            <Dialog.Content>{payloadFields}</Dialog.Content>
            <Dialog.Footer>{editTaskModalFooter}</Dialog.Footer>
          </Dialog>
        </Modal>
      </ModalOverlay>
    );
  };

  const renderAssigneeReassignModal = () => {
    if (!isTaskTestCaseResult) {
      return null;
    }

    return (
      <ModalOverlay
        isDismissable
        isOpen={isEditAssignee}
        onOpenChange={(isOpen) => !isOpen && setIsEditAssignee(false)}>
        <Modal>
          <Dialog
            title={`${t('label.re-assign')} ${t(
              'label.task'
            )} #${taskDisplayId}`}
            width={768}>
            <Dialog.Content>
              <Box data-testid="assignee" direction="col" gap={2}>
                <FormItemLabel required label={`${t('label.assignee')}:`} />
                <Assignees
                  isSingleSelect
                  id="assignees"
                  options={options}
                  value={updatedAssignees ?? []}
                  onChange={handleAssigneesChange}
                  onSearch={(query) =>
                    fetchOptions({
                      query,
                      setOptions,
                      initialOptions: assigneeOptions,
                    })
                  }
                />
                {isAssigneesInvalid && (
                  <HintText isInvalid>
                    {t('message.field-text-is-required', {
                      fieldText: t('label.assignee'),
                    })}
                  </HintText>
                )}
              </Box>
            </Dialog.Content>
            <Dialog.Footer>
              <Button
                color="secondary"
                onPress={() => setIsEditAssignee(false)}>
                {t('label.cancel')}
              </Button>
              <Button
                color="primary"
                isLoading={isActionLoading}
                onPress={() => {
                  if (validateAssignees()) {
                    onTestCaseIncidentAssigneeUpdate();
                  }
                }}>
                {t('label.save')}
              </Button>
            </Dialog.Footer>
          </Dialog>
        </Modal>
      </ModalOverlay>
    );
  };

  const TaskStatusIcon = isTaskClosed ? SuccessfulTests : TotalOccurrences;

  return (
    <Box
      className="relative task-details-panel tw:p-5"
      data-testid="task-tab"
      direction="col"
      gap={5}>
      <Box align="start" className="task-feed-message-container">
        <TaskStatusIcon
          className={classNames(
            'm-r-xs',
            getTaskStatusIconClassName(!isTaskClosed)
          )}
          size={14}
        />

        {taskLinkTitleElement}
      </Box>
      <Divider className="m-0" />
      {!darHeaderRows && <div>{taskHeader}</div>}
      {lifecycleMove ? (
        <LifecycleApprovalCard move={lifecycleMove} />
      ) : (
        proposedChangesSection
      )}
      <TaskReviewVotes currentUserId={currentUser?.id} task={task} />
      <div>
        {renderFeedbackOrTaskPayload()}
        {renderActionRequiredSection()}

        {renderCommentsSection()}
      </div>

      {renderPrimaryTaskModal()}
      {renderAssigneeReassignModal()}
    </Box>
  );
};
