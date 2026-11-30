/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { describe, expect, it } from 'vitest';
import type { CollaborationTask } from '@/types/collaboration';
import {
  buildTaskFeedCardResolveBody,
  canQuickResolve,
  getHasTaskEditAccess,
  isTaskPendingFurtherApproval,
  shouldShowQuickResolveActions,
} from './taskFeedCardResolve';

const actor = { id: 'current-user-id', name: 'current-user', teams: [] as Array<{ id: string; name: string }> };

function tagTask(overrides: Partial<CollaborationTask> = {}): CollaborationTask {
  return {
    id: 'task-id-1',
    taskId: 'TASK-00002',
    name: 'RequestTag',
    type: 'TagUpdate',
    status: 'Open',
    createdBy: { id: 'user-id-1', type: 'user', name: 'admin' },
    assignees: [{ id: 'current-user-id', type: 'user', name: 'current-user' }],
    comments: [],
    suggestionPayload: {
      fieldPath: 'columns::shop_id::tags',
      currentTags: [],
      suggestedTags: ['PersonalData.SpecialCategory'],
      tagsToAdd: ['PersonalData.SpecialCategory'],
      tagsToRemove: [],
      suggestedValue:
        '[{"tagFQN":"PersonalData.SpecialCategory","source":"Classification","name":"SpecialCategory"}]',
    },
    rawPayload: {
      field: 'tags',
      fieldPath: 'columns::shop_id::tags',
      currentValue: '[]',
      suggestedValue:
        '[{"tagFQN":"PersonalData.SpecialCategory","source":"Classification","name":"SpecialCategory"}]',
    },
    ...overrides,
  };
}

describe('taskFeedCardResolve', () => {
  it('shows official footer actions for an assigned open suggestion task and builds the official resolve body', () => {
    const task = tagTask();
    expect(shouldShowQuickResolveActions(task, actor)).toBe(true);
    expect(buildTaskFeedCardResolveBody(task, 'Approved')).toEqual({
      ok: true,
      body: {
        resolutionType: 'Approved',
        newValue: JSON.stringify(['PersonalData.SpecialCategory']),
      },
    });
    expect(buildTaskFeedCardResolveBody(task, 'Rejected')).toEqual({
      ok: true,
      body: {
        resolutionType: 'Rejected',
        newValue: '',
      },
    });
  });

  it('hides official footer actions when the suggestion is empty', () => {
    const task = tagTask({
      suggestionPayload: {
        fieldPath: 'tags',
        currentTags: [],
        suggestedTags: [],
        tagsToAdd: [],
        tagsToRemove: [],
        suggestedValue: '',
      },
      rawPayload: { suggestedValue: '' },
    });
    expect(shouldShowQuickResolveActions(task, actor)).toBe(false);
  });

  it('requires opening a release review even when a quick transition is available', () => {
    const task = tagTask({
      type: 'RequestApproval',
      about: { id: 'release-id', type: 'ontologyRelease', name: 'r1' },
      assignees: [{ id: 'current-user-id', type: 'user', name: 'current-user' }],
      rawPayload: { proposedChanges: { description: 'Captured definition' } },
      availableTransitions: [
        {
          id: 'approve',
          label: 'Approve',
          targetStageId: 'approved',
          targetTaskStatus: 'Approved',
        },
      ],
    });
    expect(canQuickResolve(task)).toBe(false);
    expect(shouldShowQuickResolveActions(task, actor)).toBe(false);
  });

  it('preserves quick actions for non-ontology approval tasks and uses the approved sentinel', () => {
    const task = tagTask({
      type: 'RequestApproval',
      about: { id: 'glossary-id', type: 'glossary', name: 'g1' },
      // Official test reuses a non-empty suggestedValue so the footer
      // visibility gate (!isSuggestionEmpty) still passes for approval tasks.
      suggestionPayload: {
        newDescription:
          '[{"tagFQN":"PersonalData.SpecialCategory","source":"Classification","name":"SpecialCategory"}]',
        suggestedValue:
          '[{"tagFQN":"PersonalData.SpecialCategory","source":"Classification","name":"SpecialCategory"}]',
        currentTags: [],
        suggestedTags: [],
        tagsToAdd: [],
        tagsToRemove: [],
      },
      availableTransitions: [
        {
          id: 'reject',
          label: 'Reject',
          requiresComment: true,
          targetStageId: 'rejected',
          targetTaskStatus: 'Rejected',
        },
      ],
    });
    expect(shouldShowQuickResolveActions(task, actor)).toBe(true);
    expect(buildTaskFeedCardResolveBody(task, 'Approved')).toEqual({
      ok: true,
      body: {
        resolutionType: 'Approved',
        newValue: 'approved',
      },
    });
    expect(buildTaskFeedCardResolveBody(task, 'Rejected')).toEqual({
      ok: true,
      body: {
        transitionId: 'reject',
        resolutionType: 'Rejected',
        newValue: 'rejected',
      },
    });
  });

  it('hides footer actions for a test-case result and for a user without official edit access', () => {
    expect(shouldShowQuickResolveActions(tagTask({ type: 'TestCaseResolution' }), actor)).toBe(false);
    expect(
      shouldShowQuickResolveActions(tagTask({ assignees: [{ id: 'someone-else', type: 'user', name: 'other' }] }), {
        id: 'current-user-id',
        name: 'current-user',
      }),
    ).toBe(false);
    expect(
      getHasTaskEditAccess(tagTask({ type: 'RequestApproval', assignees: [] }), {
        id: 'admin-1',
        name: 'admin',
        isAdmin: true,
      }),
    ).toBe(false);
    expect(
      getHasTaskEditAccess(tagTask({ assignees: [] }), { id: 'admin-1', name: 'admin', isAdmin: true }),
    ).toBe(true);
  });

  it('grants official team-assignee access except when the actor also created the task', () => {
    const teamTask = tagTask({
      assignees: [{ id: 'team-id-1', type: 'team', name: 'DataGovernance' }],
      createdBy: { id: 'someone', type: 'user', name: 'other' },
    });
    const member = { id: 'current-user-id', name: 'current-user', teams: [{ id: 'team-id-1', name: 'DataGovernance' }] };
    expect(getHasTaskEditAccess(teamTask, member)).toBe(true);
    expect(getHasTaskEditAccess({ ...teamTask, createdBy: { id: 'current-user-id', type: 'user', name: 'current-user' } }, member)).toBe(
      false,
    );
  });

  it('treats a still-open resolve response as pending further approval', () => {
    expect(isTaskPendingFurtherApproval(tagTask({ status: 'Open' }))).toBe(true);
    expect(isTaskPendingFurtherApproval(tagTask({ status: 'Approved' }))).toBe(false);
    expect(isTaskPendingFurtherApproval(undefined)).toBe(false);
  });
});
