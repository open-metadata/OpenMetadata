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
 *
 * Then the task detail as Triage shows it
 * (playwright/e2e/Features/AIMode/InboxTasks.spec.ts): its actions, header
 * link, asset card and layout. Resolving, commenting and mentioning are UI
 * writes and stay in Playwright.
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  TaskCategory,
  TaskStatus,
  TaskType,
} from '../../../generated/entity/tasks/task';
import { LabelType, State, TagSource } from '../../../generated/type/tagLabel';
import { serveActivityViews } from '../activity-feed/feedServer';
import { ADMIN } from '../fixtures/personas';
import { makeTable } from '../fixtures/table';
import { networkIdle } from '../network';
import { currentUrl, renderAiApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import {
  DESCRIPTION_TRANSITIONS,
  INCIDENT_TRANSITIONS,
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

// As the server returns a tag label: the tier badge reads its name.
const confirmed = (tagFQN: string) => ({
  tagFQN,
  name: tagFQN.split('.').pop(),
  source: TagSource.Classification,
  labelType: LabelType.Manual,
  state: State.Confirmed,
});
// The asset card reads a tier and a PII-tagged column off the table.
const ASSET = makeTable({
  tags: [confirmed('Tier.Tier1')],
  columns: makeTable().columns?.map((column, i) =>
    i === 0 ? { ...column, tags: [confirmed('PII.Sensitive')] } : column
  ),
});
const ASSET_FQN = ASSET.fullyQualifiedName ?? '';
const ASSET_REF = tableRef(ASSET_FQN, ASSET.id);
const LONG_TITLE =
  `Inbox long title ${'that keeps going past the two lines the detail header shows '.repeat(
    5
  )}`.trim();
const DESCRIPTION_TASK = taskOf(11, ASSET_REF, {
  name: 'Describe the orders',
  assignees: [ME],
  workflowStageId: 'review',
  availableTransitions: DESCRIPTION_TRANSITIONS,
});
const INCIDENT = taskOf(12, ASSET_REF, {
  name: 'Orders went stale',
  category: TaskCategory.Incident,
  type: TaskType.IncidentResolution,
  assignees: [ME],
  workflowStageId: 'new',
  availableTransitions: INCIDENT_TRANSITIONS,
  payload: { incidentType: 'Freshness', severity: 'High' },
});
const LONG_TITLED = taskOf(13, ASSET_REF, {
  name: 'Long titled approval',
  displayName: LONG_TITLE,
  category: TaskCategory.Approval,
  type: TaskType.RequestApproval,
  assignees: [ME],
  payload: {},
});

/** Opens Triage on the queue above, then `task` in the detail pane. */
const openTriageTask = async (task: typeof DESCRIPTION_TASK) => {
  const tasks = serveTasks([DESCRIPTION_TASK, INCIDENT, LONG_TITLED], ME);
  serveTaskAboutTable(ASSET);
  serveActivityViews([]);
  await renderAiApp('/inbox/tasks', ADMIN.user);
  const row = page.getByTestId(`inbox-task-${task.id}`);

  await expect.element(row, { timeout: scaled(60_000) }).toBeVisible();

  await userEvent.click(row);

  await expect.element(panel()).toHaveTextContent(task.taskId ?? '');

  return tasks;
};

describe('Triage task detail', suiteTimeout(300_000), () => {
  // An incident resolves through its own transitions (a root cause and a
  // comment), which a generic approve or reject cannot stand in for.
  test('offers no approve or reject on an incident', async () => {
    await openTriageTask(INCIDENT);

    await expect
      .element(panel().getByTestId('task-type-badge'))
      .toHaveTextContent('Incident');
    // Its own action has rendered, so the missing ones are truly absent.
    await expect
      .element(panel().getByTestId('task-transition-ack'))
      .toBeVisible();
    await expect
      .element(panel().getByTestId('task-approve'))
      .not.toBeInTheDocument();
    await expect
      .element(panel().getByTestId('task-reject'))
      .not.toBeInTheDocument();
  });

  test('links the task’s asset in the header to its Tasks tab', async () => {
    await openTriageTask(DESCRIPTION_TASK);
    const link = panel().getByTestId('task-about-link');

    await expect
      .element(link)
      .toHaveAttribute('href', `/table/${ASSET_FQN}/activity_feed/tasks`);

    await userEvent.click(link);

    await expect
      .poll(currentUrl)
      .toBe(`/table/${ASSET_FQN}/activity_feed/tasks`);
  });

  test('shows the task detail as one pane: asset, events and composer', async () => {
    await openTriageTask(DESCRIPTION_TASK);

    await expect.element(panel().getByTestId('task-asset-card')).toBeVisible();
    await expect
      .element(panel().getByTestId('task-activity-timeline'))
      .toBeVisible();
    await expect
      .element(panel().getByTestId('inbox-comment-composer'))
      .toBeVisible();
    // No tab hides half the pane.
    expect(panel().getByRole('tab').elements()).toHaveLength(0);
  });

  test('shows the asset a task concerns with its tier, PII and columns', async () => {
    await openTriageTask(DESCRIPTION_TASK);
    const card = panel().getByTestId('task-asset-card');

    await expect.element(card).toHaveTextContent(ASSET.name);
    await expect.element(card).toHaveTextContent(/Tier ?1/);
    // Exact, so it is the badge and not the column tile's "1 PII".
    await expect.element(card.getByText('PII', { exact: true })).toBeVisible();
    await expect.element(card).toHaveTextContent('Columns · 1 PII');
  });

  test('cancelling the reject comment leaves the task untouched', async () => {
    const tasks = await openTriageTask(DESCRIPTION_TASK);
    const reject = panel().getByTestId('task-reject');

    await expect.element(reject).toBeEnabled();

    await userEvent.click(reject);

    await expect.element(page.getByTestId('task-action-comment')).toBeVisible();

    await userEvent.click(page.getByTestId('task-action-comment-cancel'));

    await expect
      .element(page.getByTestId('task-action-comment'))
      .not.toBeInTheDocument();
    await expect
      .element(page.getByTestId(`inbox-task-${DESCRIPTION_TASK.id}`))
      .toBeVisible();

    await networkIdle();

    expect(tasks.resolved).toEqual([]);
    expect(tasks.current(DESCRIPTION_TASK.id).status).toBe(TaskStatus.Open);
  });

  test('shows a clamped title in full in a tooltip', async () => {
    await openTriageTask(LONG_TITLED);
    const title = panel().getByTestId('clamped-text');

    await expect.element(title).toBeVisible();

    await userEvent.hover(title);

    await expect
      .element(page.getByRole('tooltip'))
      .toHaveTextContent(LONG_TITLE);
  });
});
