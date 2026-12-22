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
 * A Tag request in the AI-mode Inbox's Triage, in every state
 * (playwright/e2e/Features/AIMode/InboxTaskMatrix.spec.ts): open, it waits
 * on the viewer with its own actions; approved, rejected or cancelled, it
 * reads so with nothing left to do. Approving and rejecting change the asset
 * and stay in Playwright.
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  TaskCategory,
  TaskStatus,
  TaskType,
} from '../../../generated/entity/tasks/task';
import { serveActivityViews } from '../activity-feed/feedServer';
import { ADMIN } from '../fixtures/personas';
import { makeTable } from '../fixtures/table';
import { renderAiApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import {
  serveTaskAboutTable,
  serveTasks,
  tableRef,
  taskOf,
  userRef,
} from './taskServer';

const ME = userRef(ADMIN.user);
const ORDERS = makeTable();
const ABOUT = tableRef(ORDERS.fullyQualifiedName ?? '', ORDERS.id);
const STATES = [
  TaskStatus.Open,
  TaskStatus.Approved,
  TaskStatus.Rejected,
  TaskStatus.Cancelled,
] as const;
const TAG_REQUESTS = STATES.map((status, i) =>
  taskOf(i + 1, ABOUT, {
    name: `Tag request ${status}`,
    category: TaskCategory.MetadataUpdate,
    type: TaskType.TagUpdate,
    status,
    assignees: [ME],
    payload: {
      operation: 'Add',
      currentTags: [],
      tagsToAdd: [
        {
          tagFQN: 'PII.Sensitive',
          source: 'Classification',
          labelType: 'Manual',
          state: 'Confirmed',
        },
      ],
    },
  })
);

const panel = () => page.getByTestId('task-detail-panel');

describe('A Tag request in the AI-mode Triage', suiteTimeout(200_000), () => {
  test('shows a Tag request task in every state', async () => {
    const tasks = serveTasks(TAG_REQUESTS, ME);
    serveTaskAboutTable(ORDERS);
    // The Inbox counts its Activity too: none.
    serveActivityViews([]);
    await renderAiApp('/inbox/tasks', ADMIN.user);
    const all = page
      .getByTestId('inbox-tasks-tab')
      .getByRole('tablist')
      .getByRole('tab', { name: /^All/ });

    await expect.element(all, { timeout: scaled(60_000) }).toBeVisible();

    await userEvent.click(all);

    await expect.element(all).toHaveAttribute('aria-selected', 'true');

    for (const task of TAG_REQUESTS) {
      await userEvent.click(page.getByTestId(`inbox-task-${task.id}`));

      await expect
        .element(panel().getByTestId('task-type-badge'))
        .toHaveTextContent('Tag request');

      if (task.status === TaskStatus.Open) {
        await expect
          .element(panel().getByTestId('task-status-badge'))
          .toHaveTextContent('Pending approval');
        await expect
          .element(panel().getByTestId('task-approve'))
          .toHaveTextContent('Approve Tag');
        await expect
          .element(panel().getByTestId('task-reject'))
          .toHaveTextContent('Reject');
      } else {
        await expect
          .element(panel().getByTestId('task-status-badge'))
          .toHaveTextContent(String(task.status));
        await expect
          .element(panel().getByTestId('task-approve'))
          .not.toBeInTheDocument();
        await expect
          .element(panel().getByTestId('task-reject'))
          .not.toBeInTheDocument();
      }
    }

    expect(tasks.resolved).toEqual([]);
    expect(tasks.closed).toEqual([]);
  });
});
