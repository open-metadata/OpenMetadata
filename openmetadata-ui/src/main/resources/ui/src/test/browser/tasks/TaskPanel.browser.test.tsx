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

/**
 * A task opened from an asset's Tasks tab:
 * - playwright/e2e/Features/Tasks/TaskSuggestionForm.spec.ts and
 *   TagSuggestionTask.spec.ts: an agent's suggestion shows what it suggests —
 *   tags as tags (never their JSON), a description as text — and accepting
 *   it resolves the task;
 * - TaskAssigneeManagement.spec.ts: an admin reassigns the task.
 * That approving applies the change, and the PATCH semantics, are
 * TaskResourceIT's job.
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { TaskType } from '../../../generated/entity/tasks/task';
import { USERS } from '../entity-matrix/entityMatrix';
import { ADMIN } from '../fixtures/personas';
import { networkIdle } from '../network';
import { suiteTimeout } from '../timeouts';
import { taskOf, userRef } from './taskServer';
import { ABOUT, openTask, openTasksTab, taskCard } from './tasksTab';

const SUGGESTED_TAG = 'PII.Sensitive';

const suggestion = (payload: Record<string, unknown>) =>
  taskOf(1, ABOUT, {
    type: TaskType.Suggestion,
    assignees: [userRef(ADMIN.user)],
    payload: { source: 'Agent', ...payload },
  });

const tagSuggestion = (fieldPath: string) =>
  suggestion({
    suggestionType: 'Tag',
    fieldPath,
    suggestedValue: JSON.stringify([
      {
        tagFQN: SUGGESTED_TAG,
        source: 'Classification',
        labelType: 'Generated',
        state: 'Suggested',
      },
    ]),
  });

const panel = () => page.getByCSS('#task-panel');
const details = () => panel().getByTestId('task-payload-details');

describe(
  'A task opened from an asset’s Tasks tab',
  suiteTimeout(150_000),
  () => {
    test('a tag suggestion shows the suggested tags, not a description field', async () => {
      const task = tagSuggestion('tags');
      await openTasksTab(ADMIN, [task]);
      await openTask(task);

      await expect
        .element(details().getByText(SUGGESTED_TAG, { exact: true }))
        .toBeVisible();
      await expect
        .element(details())
        .not.toHaveTextContent(/Suggested Description/);
    });

    test('a description suggestion shows the suggested description', async () => {
      const task = suggestion({
        suggestionType: 'Description',
        fieldPath: 'description',
        suggestedValue: 'pw suggested description',
      });
      await openTasksTab(ADMIN, [task]);
      await openTask(task);

      await expect
        .element(details())
        .toHaveTextContent(/pw suggested description/);
    });

    test('a column tag suggestion shows tags, not JSON, and accepting resolves it', async () => {
      const task = tagSuggestion(`columns.order_col_001.tags`);
      const server = await openTasksTab(ADMIN, [task]);
      const card = taskCard(task);

      await expect
        .element(
          card
            .getByTestId('diff-added')
            .getByText(SUGGESTED_TAG, { exact: true })
        )
        .toBeVisible();
      await expect.element(card).not.toHaveTextContent(/"tagFQN"/);

      await openTask(task);

      await expect
        .element(details().getByText(SUGGESTED_TAG, { exact: true }))
        .toBeVisible();
      await expect.element(panel()).not.toHaveTextContent(/"tagFQN"/);
      await expect
        .element(panel())
        .not.toHaveTextContent(/Suggested Description/);

      await userEvent.click(card.getByTestId('approve-button'));

      await expect.poll(() => server.resolved).toHaveLength(1);

      expect(server.resolved[0]).toEqual({
        id: task.id,
        body: expect.objectContaining({ resolutionType: 'Approved' }),
      });
    });

    test('an admin reassigns the task from its details', async () => {
      const task = taskOf(1, ABOUT, { assignees: [userRef(USERS[0])] });
      const server = await openTasksTab(ADMIN, [task]);
      await openTask(task);

      await userEvent.click(panel().getByTestId('edit-assignees'));
      const picker = page.getByTestId('select-assignee');

      await expect.element(picker).toBeVisible();

      await userEvent.click(
        picker.getByTestId('autocomplete-selected-item').getByRole('button')
      );
      const search = picker.getByRole('combobox');
      await userEvent.type(search, USERS[1].name);
      await userEvent.click(page.getByTestId(USERS[1].name));
      await userEvent.click(page.getByTestId('inline-save-btn'));

      await expect.poll(() => server.patches).toHaveLength(1);
      await expect.element(picker).not.toBeInTheDocument();

      await networkIdle();

      expect(
        server.current(task.id).assignees?.map((assignee) => assignee.id)
      ).toEqual([USERS[1].id]);
    });
  }
);
