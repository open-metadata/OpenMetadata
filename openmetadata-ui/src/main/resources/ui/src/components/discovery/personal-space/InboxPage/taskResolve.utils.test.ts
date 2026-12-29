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

// Only the HTTP client is stubbed, so the real form-schema utils, schema
// registry and generated enums drive these assertions.
jest.mock('../../../../rest/axiosClient', () => ({
  __esModule: true,
  default: {
    get: jest.fn(),
    patch: jest.fn(),
    post: jest.fn(),
    put: jest.fn(),
  },
}));

import { TFunction } from 'i18next';
import {
  Task,
  TaskAvailableTransition,
  TaskCategory,
  TaskStatus,
  TaskType,
} from '../../../../generated/entity/tasks/task';
import { TaskFormSchema } from '../../../../rest/taskFormSchemasAPI';
import { getDefaultTaskFormSchema } from '../../../../utils/TaskFormSchemaUtils';
import {
  applyActionLabels,
  buildResolveBody,
  getReassignBlocker,
  getTaskActionInput,
  getTaskResolveActions,
  LEGACY_APPROVE_ACTION_ID,
  LEGACY_REJECT_ACTION_ID,
  needsTaskActionInput,
  splitTaskActions,
  TaskActionKind,
  TaskResolveAction,
} from './taskResolve.utils';

const LABELS = { approve: 'Approve', reject: 'Reject' };

const makeTask = (overrides: Partial<Task> = {}): Task =>
  ({
    id: 'task-1',
    name: 'a task',
    status: TaskStatus.Open,
    ...overrides,
  } as Task);

// The DAR approve transition declares no resolutionType — it advances the
// workflow without closing the task.
const DAR_APPROVE: TaskAvailableTransition = {
  id: 'approve',
  label: 'Approve',
  targetStageId: 'approved',
  targetTaskStatus: TaskStatus.Approved,
};

const DAR_REJECT: TaskAvailableTransition = {
  id: 'reject',
  label: 'Reject',
  requiresComment: true,
  resolutionType: 'Rejected' as TaskAvailableTransition['resolutionType'],
  targetStageId: 'rejected',
  targetTaskStatus: TaskStatus.Rejected,
};

describe('applyActionLabels', () => {
  const actions = [
    {
      id: 'approve',
      label: 'Approve',
      kind: 'approve',
      requiresComment: false,
    },
    { id: 'reject', label: 'Reject', kind: 'reject', requiresComment: true },
    {
      id: 'reassign',
      label: 'Reassign',
      kind: 'assignee',
      requiresComment: false,
    },
  ] as TaskResolveAction[];

  // Workflow transitions arrive labelled generically; the type knows better.
  it('renames approve and reject with the type wording, leaving others alone', () => {
    expect(
      applyActionLabels(actions, {
        approve: 'Assign carol',
        reject: 'Dismiss',
      }).map((action) => action.label)
    ).toEqual(['Assign carol', 'Dismiss', 'Reassign']);
  });

  it('keeps the server labels when the type names nothing', () => {
    expect(applyActionLabels(actions, { reject: 'Dismiss' })[0].label).toBe(
      'Approve'
    );
    expect(applyActionLabels(actions)).toEqual(actions);
  });
});

describe('getTaskResolveActions', () => {
  it('waits for workflow transitions for a release review', () => {
    expect(
      getTaskResolveActions(
        makeTask({
          type: TaskType.RequestApproval,
          category: TaskCategory.Approval,
          about: { id: 'release-id', type: 'ontologyRelease' },
          availableTransitions: [],
        }),
        LABELS
      )
    ).toEqual([]);
  });

  // /close and the expiry timer leave the workflow transitions on the task; a
  // task closed that way must not keep offering them.
  it.each([
    TaskStatus.Cancelled,
    TaskStatus.Expired,
    TaskStatus.Failed,
    TaskStatus.Rejected,
    TaskStatus.Completed,
    TaskStatus.Revoked,
  ])('offers no action on a %s workflow task', (status) => {
    expect(
      getTaskResolveActions(
        makeTask({ status, availableTransitions: [DAR_APPROVE] }),
        LABELS
      )
    ).toEqual([]);
  });

  it('keeps the transitions of a row that carries no status', () => {
    expect(
      getTaskResolveActions(
        makeTask({ status: undefined, availableTransitions: [DAR_APPROVE] }),
        LABELS
      )
    ).toHaveLength(1);
  });

  // A granted access request is closed, yet revoking it is a real action.
  it('keeps the transitions of a closed but still actionable task', () => {
    expect(
      getTaskResolveActions(
        makeTask({
          status: TaskStatus.Granted,
          availableTransitions: [DAR_APPROVE],
        }),
        LABELS
      )
    ).toHaveLength(1);
  });

  it('maps the server transitions of a workflow task, classifying each kind', () => {
    const actions = getTaskResolveActions(
      makeTask({
        availableTransitions: [
          DAR_APPROVE,
          DAR_REJECT,
          {
            id: 'reassign',
            label: 'Reassign',
            targetStageId: 'assigned',
            targetTaskStatus: TaskStatus.Open,
          },
          {
            id: 'markAsGranted',
            label: 'Mark as granted',
            targetStageId: 'granted',
            targetTaskStatus: TaskStatus.Granted,
          },
        ],
        type: TaskType.DataAccessRequest,
      }),
      LABELS
    );

    expect(
      actions.map(({ id, kind, requiresComment }) => ({
        id,
        kind,
        requiresComment,
      }))
    ).toEqual([
      { id: 'approve', kind: 'approve', requiresComment: false },
      { id: 'reject', kind: 'reject', requiresComment: true },
      { id: 'reassign', kind: 'assignee', requiresComment: false },
      { id: 'markAsGranted', kind: 'other', requiresComment: false },
    ]);
    expect(actions[0].targetTaskStatus).toBe(TaskStatus.Approved);
  });

  it('never offers a whole-task approve or reject on a batch approval', () => {
    const reassign: TaskAvailableTransition = {
      id: 'reassign',
      label: 'Reassign',
      targetStageId: 'assigned',
      targetTaskStatus: TaskStatus.Open,
    };

    expect(
      getTaskResolveActions(
        makeTask({
          availableTransitions: [DAR_APPROVE, DAR_REJECT, reassign],
          type: TaskType.BatchApproval,
        }),
        LABELS
      ).map(({ id, kind }) => ({ id, kind }))
    ).toEqual([{ id: 'reassign', kind: 'assignee' }]);
    expect(
      getTaskResolveActions(
        makeTask({
          category: TaskCategory.Approval,
          type: TaskType.BatchApproval,
        }),
        LABELS
      )
    ).toEqual([]);
  });

  it('falls back to a legacy approve/reject pair when the server sent no transitions', () => {
    const actions = getTaskResolveActions(
      makeTask({
        category: TaskCategory.Approval,
        type: TaskType.RequestApproval,
      }),
      LABELS
    );

    expect(actions).toEqual([
      {
        id: LEGACY_APPROVE_ACTION_ID,
        label: 'Approve',
        kind: 'approve',
        requiresComment: false,
      },
      {
        id: LEGACY_REJECT_ACTION_ID,
        label: 'Reject',
        kind: 'reject',
        requiresComment: false,
      },
    ]);
  });

  it.each([TaskStatus.Rejected, TaskStatus.Completed, TaskStatus.Revoked])(
    'offers nothing on a %s task with no transitions',
    (status) => {
      expect(
        getTaskResolveActions(
          makeTask({ category: TaskCategory.Approval, status }),
          LABELS
        )
      ).toEqual([]);
    }
  );

  it('offers nothing on a Revise and resubmit task, which the next edit completes', () => {
    const missing = makeTask({
      category: TaskCategory.MetadataUpdate,
      type: TaskType.MetadataCompletion,
      payload: { missingFields: [] },
    });

    expect(
      getTaskResolveActions(
        {
          ...missing,
          payload: { missingFields: [], revision: { requestedBy: 'karan' } },
        },
        LABELS
      )
    ).toEqual([]);
    expect(getTaskResolveActions(missing, LABELS)).not.toEqual([]);
  });

  it('offers no legacy approve/reject for an incident, which resolves through its own transition', () => {
    expect(
      getTaskResolveActions(
        makeTask({
          category: TaskCategory.Incident,
          type: TaskType.TestCaseResolution,
        }),
        LABELS
      )
    ).toEqual([]);
  });

  it('keeps the incident transitions the workflow does provide', () => {
    const actions = getTaskResolveActions(
      makeTask({
        availableTransitions: [
          {
            id: 'resolve',
            label: 'Resolve',
            requiresComment: true,
            resolutionType:
              'Completed' as TaskAvailableTransition['resolutionType'],
            targetStageId: 'resolved',
            targetTaskStatus: TaskStatus.Completed,
          },
        ],
        category: TaskCategory.Incident,
        type: TaskType.TestCaseResolution,
      }),
      LABELS
    );

    expect(actions).toHaveLength(1);
    expect(actions[0]).toMatchObject({
      id: 'resolve',
      kind: 'other',
      requiresComment: true,
    });
  });

  it('drops approve when the schema mandates a resolution value the payload lacks', () => {
    const schema = getDefaultTaskFormSchema(
      TaskType.DescriptionUpdate,
      TaskCategory.MetadataUpdate
    );
    const actions = getTaskResolveActions(
      makeTask({
        category: TaskCategory.MetadataUpdate,
        payload: {},
        type: TaskType.DescriptionUpdate,
      }),
      LABELS,
      schema
    );

    expect(actions.map(({ kind }) => kind)).toEqual(['reject']);
  });
});

describe('buildResolveBody', () => {
  const firstAction = (task: Task, schema?: TaskFormSchema) =>
    getTaskResolveActions(task, LABELS, schema);

  it('sends an ontology review decision without an editable entity payload', () => {
    const task = makeTask({
      type: TaskType.RequestApproval,
      category: TaskCategory.Approval,
      about: { id: 'concept-id', type: 'ontologyRelease' },
      availableTransitions: [DAR_REJECT],
      payload: { proposedChanges: { description: 'captured definition' } },
    });

    expect(
      buildResolveBody(firstAction(task)[0], task, {
        comment: 'The definition needs a narrower scope',
        payload: { proposedChanges: { description: 'edited during review' } },
      })
    ).toStrictEqual({
      transitionId: 'reject',
      resolutionType: 'Rejected',
      comment: 'The definition needs a narrower scope',
    });
  });

  it('names the transition of a workflow action and omits a resolutionType the transition does not declare', () => {
    const task = makeTask({
      availableTransitions: [DAR_APPROVE],
      type: TaskType.DataAccessRequest,
    });

    const body = buildResolveBody(firstAction(task)[0], task);

    expect(body).toEqual({
      transitionId: 'approve',
      resolutionType: undefined,
    });
  });

  it('carries the comment and payload of a workflow action', () => {
    const task = makeTask({
      availableTransitions: [DAR_REJECT],
      type: TaskType.DataAccessRequest,
    });

    const body = buildResolveBody(firstAction(task)[0], task, {
      comment: 'not allowed',
      payload: { testCaseFailureReason: 'FalsePositive' },
    });

    expect(body).toEqual({
      transitionId: 'reject',
      resolutionType: 'Rejected',
      comment: 'not allowed',
      payload: { testCaseFailureReason: 'FalsePositive' },
    });
  });

  // The fix: a workflow transition whose form the inbox collected carries the
  // form data as `payload` and derives `newValue` from it + the transition's
  // uiSchema — mirroring `TaskTabNew.runWorkflowTransition` — so a field-mode
  // resolution reaches the entity instead of being warn-logged as missing.
  it('derives newValue from the form payload and transition uiSchema of a workflow action', () => {
    const task = makeTask({
      availableTransitions: [
        {
          id: 'approve',
          label: 'Approve',
          formRef: 'approve',
          resolutionType:
            'Approved' as TaskAvailableTransition['resolutionType'],
          targetStageId: 'approved',
          targetTaskStatus: TaskStatus.Approved,
        },
      ],
      type: TaskType.CustomTask,
      payload: { targetField: 'description' },
    });
    const schema: TaskFormSchema = {
      name: 'CustomTask',
      taskType: TaskType.CustomTask,
      taskCategory: TaskCategory.Custom,
      formSchema: { type: 'object', properties: {} },
      transitionForms: {
        approve: {
          formSchema: {
            type: 'object',
            required: ['targetField', 'proposedText'],
            properties: {
              targetField: { type: 'string' },
              proposedText: { type: 'string' },
            },
          },
          uiSchema: {
            'ui:resolution': { mode: 'field', valueField: 'proposedText' },
          },
        },
      },
    };

    const body = buildResolveBody(
      firstAction(task)[0],
      task,
      { payload: { targetField: 'description', proposedText: 'new desc' } },
      schema
    );

    expect(body).toEqual({
      transitionId: 'approve',
      resolutionType: 'Approved',
      payload: { targetField: 'description', proposedText: 'new desc' },
      newValue: 'new desc',
    });
  });

  // A payload-mode transition (`ui:resolution.mode: 'payload'`, like the
  // shipped custom-form workflow's `approve`) yields no `newValue`; the form
  // data lives entirely in `payload`, matching the entity-page tab.
  it('omits newValue for a payload-mode transition even when a payload is sent', () => {
    const task = makeTask({
      availableTransitions: [
        {
          id: 'approve',
          label: 'Approve',
          formRef: 'approve',
          resolutionType:
            'Approved' as TaskAvailableTransition['resolutionType'],
          targetStageId: 'approved',
          targetTaskStatus: TaskStatus.Approved,
        },
      ],
      type: TaskType.CustomTask,
    });
    const schema: TaskFormSchema = {
      name: 'CustomTask',
      taskType: TaskType.CustomTask,
      taskCategory: TaskCategory.Custom,
      formSchema: { type: 'object', properties: {} },
      transitionForms: {
        approve: {
          formSchema: {
            type: 'object',
            required: ['targetField', 'proposedText'],
            properties: {
              targetField: { type: 'string' },
              proposedText: { type: 'string' },
            },
          },
          uiSchema: { 'ui:resolution': { mode: 'payload' } },
        },
      },
    };

    const body = buildResolveBody(
      firstAction(task)[0],
      task,
      { payload: { targetField: 'description', proposedText: 'new desc' } },
      schema
    );

    expect(body).toEqual({
      transitionId: 'approve',
      resolutionType: 'Approved',
      payload: { targetField: 'description', proposedText: 'new desc' },
    });
    expect(body).not.toHaveProperty('newValue');
  });

  // No schema (bulk resolve, or a transition resolved before the schema
  // resolved) keeps the original behaviour: the payload is forwarded but no
  // `newValue` is derived, so the body never carries a stale/form-less value.
  it('forwards the payload without deriving newValue when no schema is provided', () => {
    const task = makeTask({
      availableTransitions: [DAR_REJECT],
      type: TaskType.DataAccessRequest,
    });

    const body = buildResolveBody(firstAction(task)[0], task, {
      payload: { testCaseFailureReason: 'FalsePositive' },
    });

    expect(body).toEqual({
      transitionId: 'reject',
      resolutionType: 'Rejected',
      payload: { testCaseFailureReason: 'FalsePositive' },
    });
    expect(body).not.toHaveProperty('newValue');
  });

  it('resolves a legacy approval task with the approved sentinel and no transitionId', () => {
    // A fabricated transitionId is what the server rejects with a 400.
    const task = makeTask({
      category: TaskCategory.Approval,
      payload: { proposedChanges: { owners: { added: ['bob'] } } },
      type: TaskType.RequestApproval,
    });

    const body = buildResolveBody(firstAction(task)[0], task);

    expect(body).not.toHaveProperty('transitionId');
    expect(body).toEqual({
      resolutionType: 'Approved',
      newValue: 'approved',
      payload: { proposedChanges: { owners: { added: ['bob'] } } },
    });
  });

  it('resolves a legacy rejection with the rejected sentinel and no payload', () => {
    const task = makeTask({
      category: TaskCategory.Approval,
      payload: { proposedChanges: {} },
      type: TaskType.RequestApproval,
    });

    const body = buildResolveBody(firstAction(task)[1], task, {
      comment: 'no thanks',
    });

    expect(body).toEqual({
      resolutionType: 'Rejected',
      newValue: 'rejected',
      comment: 'no thanks',
    });
  });

  it('applies the suggested description of a legacy description task', () => {
    const schema = getDefaultTaskFormSchema(
      TaskType.DescriptionUpdate,
      TaskCategory.MetadataUpdate
    );
    const task = makeTask({
      category: TaskCategory.MetadataUpdate,
      payload: {
        currentDescription: 'old',
        fieldPath: 'description',
        newDescription: 'the new one',
      },
      type: TaskType.DescriptionUpdate,
    });

    const body = buildResolveBody(
      firstAction(task, schema)[0],
      task,
      undefined,
      schema
    );

    expect(body.transitionId).toBeUndefined();
    expect(body.resolutionType).toBe('Approved');
    expect(body.newValue).toBe('the new one');
  });

  it('applies the merged tag set of a legacy tag task', () => {
    const schema = getDefaultTaskFormSchema(
      TaskType.TagUpdate,
      TaskCategory.MetadataUpdate
    );
    const task = makeTask({
      category: TaskCategory.MetadataUpdate,
      payload: {
        currentTags: [{ tagFQN: 'PII.Sensitive' }],
        fieldPath: 'tags',
        tagsToAdd: [{ tagFQN: 'Tier.Tier1' }],
        tagsToRemove: [{ tagFQN: 'PII.Sensitive' }],
      },
      type: TaskType.TagUpdate,
    });

    const body = buildResolveBody(
      firstAction(task, schema)[0],
      task,
      undefined,
      schema
    );

    expect(body.transitionId).toBeUndefined();
    expect(JSON.parse(body.newValue as string)).toEqual([
      { tagFQN: 'Tier.Tier1' },
    ]);
  });

  it('merges extra payload fields over the echoed legacy payload', () => {
    const task = makeTask({
      category: TaskCategory.Approval,
      payload: { proposedChanges: {} },
      type: TaskType.RequestApproval,
    });

    const body = buildResolveBody(firstAction(task)[0], task, {
      payload: { extra: true },
    });

    expect(body.payload).toEqual({ proposedChanges: {}, extra: true });
  });
});

describe('getTaskActionInput', () => {
  const workflowTask = (
    transition: TaskAvailableTransition,
    overrides: Partial<Task> = {}
  ) =>
    makeTask({
      availableTransitions: [transition],
      ...overrides,
    } as Partial<Task>);

  it('needs nothing for a plain advance, so it fires without a modal', () => {
    const task = workflowTask({
      id: 'markAsGranted',
      label: 'Mark as Granted',
      targetStageId: 'granted',
      targetTaskStatus: TaskStatus.Granted,
    });
    const [action] = getTaskResolveActions(task, LABELS);

    expect(getTaskActionInput(task, action)).toEqual({
      requiresComment: false,
      requiresAssignee: false,
      requiresRootCause: false,
      requiresForm: false,
    });
    expect(needsTaskActionInput(task, action)).toBe(false);
  });

  it('needs the comment the workflow demands', () => {
    const task = workflowTask(DAR_REJECT);
    const [action] = getTaskResolveActions(task, LABELS);

    expect(getTaskActionInput(task, action)).toMatchObject({
      requiresComment: true,
      requiresRootCause: false,
    });
    expect(needsTaskActionInput(task, action)).toBe(true);
  });

  it('needs an assignee for an assign transition', () => {
    const task = workflowTask({
      id: 'reassign',
      label: 'Reassign',
      targetStageId: 'assigned',
      targetTaskStatus: TaskStatus.Open,
    });
    const [action] = getTaskResolveActions(task, LABELS);

    expect(getTaskActionInput(task, action)).toMatchObject({
      requiresAssignee: true,
    });
    expect(needsTaskActionInput(task, action)).toBe(true);
  });

  it('adds the root cause for an incident resolve', () => {
    const task = workflowTask(
      {
        id: 'resolve',
        label: 'Resolve',
        requiresComment: true,
        targetStageId: 'resolved',
        targetTaskStatus: TaskStatus.Completed,
      },
      { category: TaskCategory.Incident }
    );
    const [action] = getTaskResolveActions(task, LABELS);

    expect(getTaskActionInput(task, action)).toEqual({
      requiresComment: true,
      requiresAssignee: false,
      requiresRootCause: true,
      requiresForm: false,
    });
  });

  // The seeded TestCaseResolution `resolve` transition declares
  // `testCaseFailureReason` as required, but the comment modal already
  // collects it as the Root Cause; `requiresComment` takes precedence, so
  // `requiresForm` is reported but the comment modal still handles the input.
  it('reports requiresForm for an incident resolve whose schema declares required fields', () => {
    const task = workflowTask(
      {
        id: 'resolve',
        label: 'Resolve',
        requiresComment: true,
        targetStageId: 'resolved',
        targetTaskStatus: TaskStatus.Completed,
      },
      { category: TaskCategory.Incident, type: TaskType.TestCaseResolution }
    );
    const [action] = getTaskResolveActions(task, LABELS);
    const schema: TaskFormSchema = {
      name: 'TestCaseResolution',
      taskType: TaskType.TestCaseResolution,
      taskCategory: TaskCategory.Incident,
      formSchema: { type: 'object', properties: {} },
      transitionForms: {
        resolve: {
          formSchema: {
            type: 'object',
            required: ['testCaseFailureReason'],
            properties: {
              testCaseFailureReason: {
                type: 'string',
                enum: ['FalsePositive'],
              },
            },
          },
        },
      },
    };

    expect(getTaskActionInput(task, action, schema)).toMatchObject({
      requiresComment: true,
      requiresForm: true,
    });
  });

  // The bug: a custom task `approve` transition declares `requiresComment:
  // false` but binds (`formRef`) a form whose schema marks
  // `targetField`/`proposedText` required. The inbox must open the form modal
  // — mirroring `TaskTabNew` — rather than fire immediately with no payload.
  it('requires a form for a no-comment transition whose form schema declares required fields', () => {
    const task = workflowTask({
      id: 'approve',
      label: 'Approve',
      formRef: 'approve',
      targetStageId: 'approved',
      targetTaskStatus: TaskStatus.Approved,
    });
    const [action] = getTaskResolveActions(task, LABELS);
    const schema: TaskFormSchema = {
      name: 'CustomTask',
      taskType: TaskType.CustomTask,
      taskCategory: TaskCategory.Custom,
      formSchema: { type: 'object', properties: {} },
      transitionForms: {
        approve: {
          formSchema: {
            type: 'object',
            required: ['targetField', 'proposedText'],
            properties: {
              targetField: { type: 'string' },
              proposedText: { type: 'string' },
            },
          },
        },
      },
    };

    expect(getTaskActionInput(task, action, schema)).toEqual({
      requiresComment: false,
      requiresAssignee: false,
      requiresRootCause: false,
      requiresForm: true,
    });
    expect(needsTaskActionInput(task, action, schema)).toBe(true);
  });

  // A transition whose form carries only optional fields (the seeded DAR
  // `approve` schema has an optional `comment`) keeps firing straight through,
  // so the inbox does not gain a modal for every optional form.
  it('does not require a form when the transition schema has no required fields', () => {
    const task = workflowTask({
      id: 'approve',
      label: 'Approve',
      formRef: 'approve',
      targetStageId: 'approved',
      targetTaskStatus: TaskStatus.Approved,
    });
    const [action] = getTaskResolveActions(task, LABELS);
    const schema: TaskFormSchema = {
      name: 'DataAccessRequest',
      taskType: TaskType.DataAccessRequest,
      taskCategory: TaskCategory.DataAccess,
      formSchema: { type: 'object', properties: {} },
      transitionForms: {
        approve: {
          formSchema: {
            type: 'object',
            properties: { comment: { type: 'string' } },
          },
        },
      },
    };

    expect(getTaskActionInput(task, action, schema)).toEqual({
      requiresComment: false,
      requiresAssignee: false,
      requiresRootCause: false,
      requiresForm: false,
    });
    expect(needsTaskActionInput(task, action, schema)).toBe(false);
  });

  // Without a resolved schema the guard cannot see `transitionForms`, so it
  // conservatively reports no form need; bulk resolve (which does not fetch a
  // per-task schema) relies on this not to block on a missing schema.
  it('reports requiresForm false without a schema even for a formRef transition', () => {
    const task = workflowTask({
      id: 'approve',
      label: 'Approve',
      formRef: 'approve',
      targetStageId: 'approved',
      targetTaskStatus: TaskStatus.Approved,
    });
    const [action] = getTaskResolveActions(task, LABELS);

    expect(getTaskActionInput(task, action)).toMatchObject({
      requiresForm: false,
    });
  });
});

describe('splitTaskActions', () => {
  const action = (
    id: string,
    kind: TaskActionKind,
    label = id
  ): TaskResolveAction => ({ id, kind, label, requiresComment: false });

  it('puts approve in front and reject beside it', () => {
    const layout = splitTaskActions([
      action('approve', 'approve'),
      action('reject', 'reject'),
      action('reassign', 'assignee'),
    ]);

    expect(layout.primary?.id).toBe('approve');
    expect(layout.secondary?.id).toBe('reject');
    expect(layout.overflow.map((a) => a.id)).toEqual(['reassign']);
  });

  // An incident has no approve/reject: its real action is a plain transition,
  // which must stay a button rather than hiding in the menu.
  it('promotes the first plain transitions when there is no approve or reject', () => {
    const layout = splitTaskActions([
      action('resolve', 'other'),
      action('acknowledge', 'other'),
      action('escalate', 'other'),
    ]);

    expect(layout.primary?.id).toBe('resolve');
    expect(layout.secondary?.id).toBe('acknowledge');
    expect(layout.overflow.map((a) => a.id)).toEqual(['escalate']);
  });

  it('keeps a lone transition visible, with nothing beside it', () => {
    const layout = splitTaskActions([action('revoke', 'other')]);

    expect(layout.primary?.id).toBe('revoke');
    expect(layout.secondary).toBeUndefined();
    expect(layout.overflow).toEqual([]);
  });

  it('gives a reassign the free slot when only an approve competes for one', () => {
    const layout = splitTaskActions([
      action('approve', 'approve'),
      action('reassign', 'assignee'),
    ]);

    expect(layout.primary?.id).toBe('approve');
    expect(layout.secondary?.id).toBe('reassign');
    expect(layout.overflow).toEqual([]);
  });

  describe('an incident stage', () => {
    const NEW = 'new:new';
    const ACK = 'ack:ack';
    const ASSIGN = 'assign:assigned';
    const REASSIGN = 'reassign:assigned';
    const RESOLVE = 'resolve:resolved';

    const incidentActions = (specs: string[]): TaskResolveAction[] =>
      getTaskResolveActions(
        makeTask({
          availableTransitions: specs.map((spec) => {
            const [id, targetStageId] = spec.split(':');

            return {
              id,
              label: id,
              targetStageId,
              targetTaskStatus: TaskStatus.InProgress,
            };
          }),
        }),
        LABELS
      );

    it.each([
      ['new', [ACK, ASSIGN, RESOLVE], 'ack', 'assign', ['resolve']],
      ['ack', [NEW, ASSIGN, RESOLVE], 'assign', 'resolve', ['new']],
      [
        'assigned',
        [NEW, ACK, REASSIGN, RESOLVE],
        'resolve',
        'reassign',
        ['new', 'ack'],
      ],
      [
        'assigned',
        [REASSIGN, RESOLVE, NEW, ACK],
        'resolve',
        'reassign',
        ['new', 'ack'],
      ],
    ])(
      'in %s, leads with the next step and folds steps back (%j)',
      (stageId, specs, primary, secondary, overflow) => {
        const layout = splitTaskActions(incidentActions(specs), stageId);

        expect(layout.primary?.id).toBe(primary);
        expect(layout.secondary?.id).toBe(secondary);
        expect(layout.overflow.map((a) => a.id)).toEqual(overflow);
      }
    );

    it('keeps the workflow order when a transition leaves the incident stages', () => {
      const layout = splitTaskActions(
        incidentActions([NEW, 'escalate:triage', RESOLVE]),
        'ack'
      );

      expect(layout.primary?.id).toBe('new');
      expect(layout.secondary?.id).toBe('escalate');
    });
  });

  it('offers nothing for a task with no actions', () => {
    expect(splitTaskActions([])).toEqual({
      primary: undefined,
      secondary: undefined,
      overflow: [],
    });
  });
});

describe('getReassignBlocker', () => {
  const t = ((key: string, options?: { name?: string }) =>
    options?.name ? `${key}:${options.name}` : key) as unknown as TFunction;
  const aisha = {
    id: 'u1',
    type: 'user',
    name: 'aisha.khan',
    displayName: 'Aisha Khan',
  };
  const bob = { id: 'u2', type: 'user', name: 'bob', displayName: 'Bob' };

  it.each([
    ['picks the same assignee again', [aisha], [aisha]],
    ['clears the current assignee', [aisha], []],
  ])(
    'names who is already assigned when the reassign %s',
    (_, current, next) => {
      expect(getReassignBlocker(current, next, t)).toBe(
        'message.already-assigned-to-task:Aisha Khan'
      );
    }
  );

  it('lets a reassign to someone else through', () => {
    expect(getReassignBlocker([aisha], [bob], t)).toBeUndefined();
  });

  it('asks for an assignee when a task with none gets an empty pick', () => {
    expect(getReassignBlocker([], [], t)).toBe(
      'message.field-text-is-required'
    );
  });
});
