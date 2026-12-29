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

import { TFunction } from 'i18next';
import { isEmpty, sortBy, xorBy } from 'lodash';
import {
  Task,
  TaskAvailableTransition,
  TaskCategory,
  TaskStatus,
} from '../../../../generated/entity/tasks/task';
import { EntityReference } from '../../../../generated/type/entityReference';
import { TaskFormSchema } from '../../../../rest/taskFormSchemasAPI';
import { ResolveTask, TaskResolutionType } from '../../../../rest/tasksAPI';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import {
  applyTaskFormSchemaDefaults,
  getEditableTaskPayload,
  getResolvedTaskFormSchema,
  getTaskFormHandlerConfig,
  getTaskResolutionNewValue,
  getTaskTransitionFormSchema,
  getTaskTransitionUiSchema,
  hasRequiredTaskFormFields,
  shouldRequireTaskResolutionValue,
} from '../../../../utils/TaskFormSchemaUtils';
import {
  getTaskResolveBody,
  isBatchApprovalTask,
  isOntologyReviewTask,
} from '../../../../utils/TaskUtils';
import { isRevisionRequest } from '../../../Entity/Task/MetadataCompletionTask/MetadataCompletionTask.utils';
import { isTaskOpen } from './inbox.utils';
import { TaskActionLabelOverrides } from './taskDetail.types';
import { isApproveTransition, isRejectTransition } from './taskList.utils';

// A task with no server transitions is only actionable in these states.
const OPEN_TASK_STATUSES: ReadonlySet<TaskStatus> = new Set([
  TaskStatus.Open,
  TaskStatus.InProgress,
  TaskStatus.Pending,
]);

// Not transition ids: a legacy resolve omits `transitionId` (see
// buildResolveBody) and lets the server pick its default transition.
export const LEGACY_APPROVE_ACTION_ID = 'legacy-approve';
export const LEGACY_REJECT_ACTION_ID = 'legacy-reject';

export type TaskActionKind = 'approve' | 'reject' | 'assignee' | 'other';

export interface TaskResolveAction {
  // Transition id for a workflow task; a LEGACY_*_ACTION_ID for a legacy one.
  id: string;
  label: string;
  kind: TaskActionKind;
  requiresComment: boolean;
  // Set only for a server-driven transition; absent ⇒ legacy task.
  transition?: TaskAvailableTransition;
  targetTaskStatus?: TaskStatus;
}

/**
 * Transitions that (re)assign the task — the workflow expects the chosen
 * assignees in the resolve payload, so these open a picker instead of firing.
 */
export const isAssigneeTransition = (
  transition: TaskAvailableTransition
): boolean =>
  transition.id === 'assign' ||
  transition.id === 'reassign' ||
  transition.targetStageId === 'assigned';

const getTransitionKind = (
  transition: TaskAvailableTransition
): TaskActionKind => {
  if (isAssigneeTransition(transition)) {
    return 'assignee';
  }
  if (isApproveTransition(transition)) {
    return 'approve';
  }
  if (isRejectTransition(transition)) {
    return 'reject';
  }

  return 'other';
};

type LegacyResolution = Pick<
  ResolveTask,
  'resolutionType' | 'newValue' | 'payload'
>;

/**
 * Mirrors `TaskTabNew`'s legacy path: approval-type tasks resolve to the
 * handler's approved/rejected sentinel, suggestion types (description, tags, …)
 * to the value being applied.
 */
const buildLegacyResolution = (
  task: Task,
  kind: 'approve' | 'reject',
  schema?: TaskFormSchema
): LegacyResolution => {
  const uiSchema = schema?.uiSchema;
  const handler = getTaskFormHandlerConfig(task, uiSchema);
  const isApprovalHandler =
    handler.type === 'approval' || handler.type === 'feedbackApproval';

  if (kind === 'reject') {
    return {
      resolutionType: TaskResolutionType.Rejected,
      // A rejection applies nothing, so it carries no payload.
      newValue: isApprovalHandler ? handler.rejectedValue : undefined,
    };
  }

  const payload = applyTaskFormSchemaDefaults(
    getEditableTaskPayload(task, uiSchema),
    schema?.formSchema
  );

  return {
    resolutionType: TaskResolutionType.Approved,
    newValue: isApprovalHandler
      ? handler.approvedValue
      : getTaskResolutionNewValue(task, payload, uiSchema),
    payload,
  };
};

const getLegacyActions = (
  task: Task,
  labels: { approve: string; reject: string },
  schema?: TaskFormSchema
): TaskResolveAction[] => {
  if (!OPEN_TASK_STATUSES.has(task.status)) {
    return [];
  }

  // Incidents resolve through their own transition ('resolve' + Completed + a
  // root cause), which a generic approve/reject cannot stand in for.
  const handler = getTaskFormHandlerConfig(task, schema?.uiSchema);
  if (handler.type === 'incident' || task.category === TaskCategory.Incident) {
    return [];
  }

  const reject: TaskResolveAction = {
    id: LEGACY_REJECT_ACTION_ID,
    label: labels.reject,
    kind: 'reject',
    requiresComment: false,
  };

  // A schema-mandated resolution value that resolves empty would be applied as
  // a blank, so drop approve rather than send it.
  const { newValue } = buildLegacyResolution(task, 'approve', schema);
  const canApprove = !(
    shouldRequireTaskResolutionValue(schema?.uiSchema) && isEmpty(newValue)
  );

  return canApprove
    ? [
        {
          id: LEGACY_APPROVE_ACTION_ID,
          label: labels.approve,
          kind: 'approve',
          requiresComment: false,
        },
        reject,
      ]
    : [reject];
};

/**
 * The actions a task exposes: the server's `availableTransitions` when it has
 * them, else the legacy approve/reject the entity page's task tab offers.
 *
 * Pass `schema` where a resolved task form schema is available (single-task
 * views) for custom-schema accuracy; the per-type defaults cover the rest.
 */
export const getTaskResolveActions = (
  task: Task,
  labels: { approve: string; reject: string },
  schema?: TaskFormSchema
): TaskResolveAction[] => {
  // Closing a task without a transition (cancellation, timer expiry) leaves its
  // workflow transitions on it, so a closed task would still offer
  // Approve/Reject. A Granted access request is closed too, but its Revoke is
  // real; a row without a status is not known to be closed.
  const isClosed =
    Boolean(task.status) &&
    !isTaskOpen(task) &&
    task.status !== TaskStatus.Granted;
  const transitions = isClosed ? [] : task.availableTransitions ?? [];
  // A batch approval is decided item by item (BatchApprovalItems), so a
  // whole-task approve or reject must never reach the server, from the inbox
  // or the My Tasks bulk resolve alike.
  const isBatch = isBatchApprovalTask(task);

  if (transitions.length > 0) {
    return transitions
      .map((transition) => ({
        id: transition.id,
        label: transition.label,
        kind: getTransitionKind(transition),
        requiresComment: Boolean(transition.requiresComment),
        transition,
        targetTaskStatus: transition.targetTaskStatus,
      }))
      .filter(
        (action) =>
          !isBatch || (action.kind !== 'approve' && action.kind !== 'reject')
      );
  }

  // A Revise and resubmit task is completed by editing the asset, not resolved here.
  return isOntologyReviewTask(task) || isRevisionRequest(task) || isBatch
    ? []
    : getLegacyActions(task, labels, schema);
};

/**
 * A task type's own wording for its approve and reject buttons ("Assign
 * owner", "Dismiss"). Workflow transitions arrive with the generic "Approve" /
 * "Reject", so a type that names its actions more precisely wins; any action
 * the type does not name keeps the server's label.
 */
export const applyActionLabels = (
  actions: TaskResolveAction[],
  overrides?: TaskActionLabelOverrides
): TaskResolveAction[] =>
  actions.map((action) => {
    const label =
      action.kind === 'approve' || action.kind === 'reject'
        ? overrides?.[action.kind]
        : undefined;

    return label ? { ...action, label } : action;
  });

export interface TaskActionInput {
  // The workflow flagged requiresComment; the server 400s without one.
  requiresComment: boolean;
  // An (re)assign, whose assignees travel in the resolve payload.
  requiresAssignee: boolean;
  // Incident resolutions store the reason as testCaseFailureReason.
  requiresRootCause: boolean;
  // The transition's form schema (`transitionForms[formRef|id]`) declares
  // required fields the resolver must supply before the transition can fire —
  // a workflow `approve` whose form requires `targetField`/`proposedText`,
  // for example. The inbox opens a form modal for these (mirroring
  // `TaskTabNew`'s `shouldOpenWorkflowTransitionModal`); without it the
  // transition would resolve with no payload and the server would no-op the
  // form validation, silently losing the required data.
  requiresForm: boolean;
}

/**
 * The form schema a task resolves against. A workflow-driven task gets no
 * built-in fallback: a failed lookup rejects instead of hiding a transition's
 * required form, and a missing schema resolves to `undefined`.
 */
export const resolveTaskFormSchema = (
  task: Partial<
    Pick<
      Task,
      | 'type'
      | 'category'
      | 'taskFormSchemaId'
      | 'payload'
      | 'availableTransitions'
    >
  >
): Promise<TaskFormSchema | undefined> =>
  task.type && task.category
    ? getResolvedTaskFormSchema(task.type, task.category, {
        taskFormSchemaId: task.taskFormSchemaId,
        payload: task.payload,
        allowFallback: !task.availableTransitions?.length,
      })
    : Promise.resolve(undefined);

/**
 * What an action must collect before it can be resolved. An action that needs
 * nothing fires straight away; anything else opens the action modal (a comment
 * / root-cause modal for `requiresComment`/`requiresRootCause`, an assignee
 * picker for `requiresAssignee`, or the transition form modal for
 * `requiresForm`).
 *
 * Pass the task's `schema` (see `resolveTaskFormSchema`) so `requiresForm` can
 * inspect the transition's `transitionForms`; without it `requiresForm` is
 * `false`.
 */
export const getTaskActionInput = (
  task: Task,
  action: TaskResolveAction,
  schema?: TaskFormSchema
): TaskActionInput => ({
  requiresComment: action.requiresComment,
  requiresAssignee: action.kind === 'assignee',
  requiresRootCause:
    task.category === TaskCategory.Incident && action.requiresComment,
  requiresForm:
    action.transition != null &&
    hasRequiredTaskFormFields(
      getTaskTransitionFormSchema(schema, action.transition)
    ),
});

export const needsTaskActionInput = (
  task: Task,
  action: TaskResolveAction,
  schema?: TaskFormSchema
): boolean =>
  Object.values(getTaskActionInput(task, action, schema)).some(Boolean);

const buildTransitionResolveBody = (
  transition: TaskAvailableTransition,
  task: Task,
  comment: { comment?: string } | Record<string, never>,
  extras: { comment?: string; payload?: Record<string, unknown> } | undefined,
  schema?: TaskFormSchema
): ResolveTask => {
  const transitionUiSchema = schema
    ? getTaskTransitionUiSchema(schema, transition)
    : undefined;
  const payload = extras?.payload;
  const newValue =
    payload && transitionUiSchema
      ? getTaskResolutionNewValue(task, payload, transitionUiSchema)
      : undefined;

  return getTaskResolveBody(task, {
    transitionId: transition.id,
    resolutionType: transition.resolutionType,
    ...comment,
    ...(payload ? { payload } : {}),
    ...(newValue !== undefined ? { newValue } : {}),
  });
};

/**
 * The `POST /tasks/{id}/resolve` body for an action. A workflow action names its
 * transition; a legacy action must NOT — the server validates a named
 * transitionId against `task.availableTransitions` and 400s on anything else, so
 * it sends resolutionType + newValue and lets the server resolve the transition.
 */
export const buildResolveBody = (
  action: TaskResolveAction,
  task: Task,
  extras?: { comment?: string; payload?: Record<string, unknown> },
  schema?: TaskFormSchema
): ResolveTask => {
  const comment = extras?.comment ? { comment: extras.comment } : {};

  // `action.transition` is narrowed to a non-optional `TaskAvailableTransition`
  // for the helper so it needs no non-null assertion.
  if (action.transition) {
    return buildTransitionResolveBody(
      action.transition,
      task,
      comment,
      extras,
      schema
    );
  }

  const legacy = buildLegacyResolution(
    task,
    action.kind === 'reject' ? 'reject' : 'approve',
    schema
  );

  return {
    ...legacy,
    ...comment,
    ...(extras?.payload
      ? { payload: { ...(legacy.payload ?? {}), ...extras.payload } }
      : {}),
  };
};

const INCIDENT_STAGE_ORDER = ['new', 'ack', 'assigned', 'resolved'];

const getIncidentStageRank = (stageId?: string) =>
  INCIDENT_STAGE_ORDER.indexOf(stageId ?? '');

/**
 * An incident's transitions ranked by the stage each moves to, or undefined
 * when the task is not in an incident stage
 * (ADR:2026-11-20-incident-task-actions-lead-with-the-next-stage).
 */
export const rankByIncidentStage = <T>(
  items: T[],
  getTargetStageId: (item: T) => string | undefined,
  stageId?: string
): T[] | undefined => {
  const currentRank = getIncidentStageRank(stageId);
  const isIncidentStage =
    currentRank >= 0 &&
    items.every((item) => getIncidentStageRank(getTargetStageId(item)) >= 0);
  if (!isIncidentStage) {
    return undefined;
  }

  return sortBy(items, (item) => {
    const step = getIncidentStageRank(getTargetStageId(item)) - currentRank;

    return step > 0 ? step : INCIDENT_STAGE_ORDER.length - step;
  });
};

const getDefaultSlots = (
  actions: TaskResolveAction[]
): (TaskResolveAction | undefined)[] => {
  const approve = actions.find((action) => action.kind === 'approve');
  const reject = actions.find((action) => action.kind === 'reject');
  const assignee = actions.find((action) => action.kind === 'assignee');
  const others = actions.filter((action) => action.kind === 'other');
  const primary = approve ?? others[0];

  return [
    primary,
    reject ?? (primary === others[0] ? others[1] : others[0]) ?? assignee,
  ];
};

export interface TaskActionLayout {
  /** The leading action, filled unless it opens the assignee picker. */
  primary?: TaskResolveAction;
  /** The counterpart action, rendered as the header's outlined button. */
  secondary?: TaskResolveAction;
  /** Everything else, rendered in the header's overflow menu. */
  overflow: TaskResolveAction[];
}

/**
 * Splits a task's actions into the header's two buttons plus an overflow menu.
 *
 * Approve/reject take the two slots when present. A task that has neither —
 * an incident resolving through `resolve`, a granted access request offering
 * only `revoke` — promotes its first transitions instead, so its real action is
 * never buried in the menu. A reassign only takes a slot once nothing else
 * claims it. An incident instead takes its two slots from `rankByIncidentStage`.
 */
export const splitTaskActions = (
  actions: TaskResolveAction[],
  stageId?: string
): TaskActionLayout => {
  const [primary, secondary] =
    rankByIncidentStage(
      actions,
      (action) => action.transition?.targetStageId,
      stageId
    ) ?? getDefaultSlots(actions);
  const promoted = new Set(
    [primary?.id, secondary?.id].filter(Boolean) as string[]
  );

  return {
    primary,
    secondary,
    overflow: actions.filter((action) => !promoted.has(action.id)),
  };
};

/**
 * Why a reassign should not be sent, if it should not. Clicking the current
 * assignee in the single-select picker clears it, and choosing the same people
 * again changes nothing: both say who is already assigned. An empty pick on a
 * task with no assignee says one is required.
 */
export const getReassignBlocker = (
  current: EntityReference[],
  next: EntityReference[],
  t: TFunction
): string | undefined => {
  const isUnchanged = isEmpty(next) || isEmpty(xorBy(current, next, 'id'));
  if (!isEmpty(current) && isUnchanged) {
    return t('message.already-assigned-to-task', {
      name: current.map((assignee) => getEntityName(assignee)).join(', '),
    });
  }

  return isEmpty(next)
    ? t('message.field-text-is-required', {
        fieldText: t('label.assignee-plural'),
      })
    : undefined;
};
