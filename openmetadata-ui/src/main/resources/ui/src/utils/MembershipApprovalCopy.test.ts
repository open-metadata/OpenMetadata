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
import i18next from 'i18next';
import {
  Task,
  TaskCategory,
  TaskStatus,
  TaskType,
} from '../generated/entity/tasks/task';
import english from '../locale/languages/en-us.json';
import {
  getMembershipApprovalAssetPath,
  getMembershipApprovalChange,
  getMembershipApprovalQuestionKey,
  getMembershipApprovalTitle,
} from './MembershipApprovalCopy';

const translation = i18next.createInstance();

beforeAll(async () => {
  await translation.init({
    lng: 'en',
    resources: { en: { translation: english } },
  });
});

const makeTask = (added: unknown[], removed: unknown[]): Task => ({
  id: 'task-id',
  name: 'TASK-00001',
  category: TaskCategory.Approval,
  status: TaskStatus.Open,
  type: TaskType.RequestApproval,
  createdBy: { id: 'requester-id', type: 'user' },
  about: {
    id: 'asset-id',
    type: 'table',
    name: 'approval_sample',
    fullyQualifiedName: 'service.db.schema.approval_sample',
    displayName: 'Approval sample table',
  },
  payload: {
    changeRequestId: 'request-id',
    proposedChanges: { dataProducts: { added, removed } },
  },
});

it.each([
  {
    added: ['test'],
    removed: [],
    title: 'Add Approval sample table to test',
    questionKey: 'message.membership-approval-add-question',
  },
  {
    added: [],
    removed: ['test'],
    title: 'Remove Approval sample table from test',
    questionKey: 'message.membership-approval-remove-question',
  },
])(
  'names the asset, product and direction: $title',
  ({ added, removed, title, questionKey }) => {
    const task = makeTask(added, removed);

    expect(getMembershipApprovalTitle(task, translation.t)).toBe(title);

    const change = getMembershipApprovalChange(task);

    expect(change).toBeDefined();
    expect(change && getMembershipApprovalQuestionKey(change)).toBe(
      questionKey
    );
  }
);

it.each([
  { added: ['one', 'two'], removed: [] },
  { added: ['one'], removed: ['two'] },
  { added: [], removed: [] },
  { added: [42], removed: [] },
])('leaves ambiguous and malformed edits generic: %p', ({ added, removed }) => {
  expect(getMembershipApprovalChange(makeTask(added, removed))).toBeUndefined();
});

it('does not reword mixed changes, task previews without a request, or unrelated task types', () => {
  const task = makeTask(['test'], []);

  expect(
    getMembershipApprovalChange({
      ...task,
      payload: { ...task.payload, changeRequestId: undefined },
    })
  ).toBeUndefined();
  expect(
    getMembershipApprovalChange({
      ...task,
      payload: {
        ...task.payload,
        proposedChanges: {
          ...task.payload?.proposedChanges,
          tags: { added: ['PII'], removed: [] },
        },
      },
    })
  ).toBeUndefined();
  expect(
    getMembershipApprovalChange({
      ...task,
      type: TaskType.TagUpdate,
    })
  ).toBeUndefined();
});

it('builds the canonical asset path only for an available, readable entity', () => {
  const task = makeTask(['test'], []);

  expect(getMembershipApprovalAssetPath(task, true)).toBe(
    '/table/service.db.schema.approval_sample'
  );
  expect(getMembershipApprovalAssetPath(task, false)).toBeUndefined();
  expect(
    getMembershipApprovalAssetPath(
      {
        ...task,
        about: {
          id: 'asset-id',
          type: 'table',
          fullyQualifiedName: 'service.db.schema.approval_sample',
          deleted: true,
        },
      },
      true
    )
  ).toBeUndefined();
});
