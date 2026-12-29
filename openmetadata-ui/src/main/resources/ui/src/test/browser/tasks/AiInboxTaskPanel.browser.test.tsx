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
import { http, HttpResponse } from 'msw';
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
import { EMPTY_LIST, worker } from '../msw';
import { networkIdle } from '../network';
import { currentUrl, renderAiApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import {
  DESCRIPTION_TRANSITIONS,
  incidentOf,
  serveTaskAboutTable,
  serveTasks,
  tableRef,
  taskOf,
  TaskServer,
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
const INCIDENT = incidentOf(12, ASSET_REF, { assignees: [ME] });
const LONG_TITLED = taskOf(13, ASSET_REF, {
  name: 'Long titled approval',
  displayName: LONG_TITLE,
  category: TaskCategory.Approval,
  type: TaskType.RequestApproval,
  assignees: [ME],
  payload: {},
});

const describeOrders = (days: string, state: string) =>
  [
    '# Orders',
    'Every order placed in the shop.',
    'Loaded once a day.',
    'Owned by the sales team.',
    `Refunds take **${days}** days.`,
    `| Column | Meaning |\n| --- | --- |\n| status | Open or ${state} |`,
  ].join('\n\n');
const REVIEWED = taskOf(14, ASSET_REF, {
  name: 'Review the new description',
  assignees: [ME],
  payload: {
    fieldPath: 'description',
    currentDescription: describeOrders('five', 'closed'),
    newDescription: describeOrders('three', 'shipped'),
  },
});

const longDescription = (state: string) =>
  Array.from({ length: 100 }, (_, index) => `Order ${index} is ${state}.`).join(
    '\n\n'
  );

const LONG_REVIEW = taskOf(15, ASSET_REF, {
  name: 'Review the long description',
  assignees: [ME],
  payload: {
    fieldPath: 'description',
    currentDescription: longDescription('pending'),
    newDescription: longDescription('shipped'),
  },
});

const fieldsOf = (url?: URL) =>
  url?.searchParams.get('fields')?.split(',') ?? [];

/**
 * Opens Triage on the queue above, then `task` in the detail pane. Returns
 * the task server and every read of the asset table.
 */
const openTriageTask = async (task: typeof DESCRIPTION_TASK) => {
  const tasks = serveTasks(
    [DESCRIPTION_TASK, INCIDENT, LONG_TITLED, REVIEWED, LONG_REVIEW],
    ME
  );
  const tableReads = serveTaskAboutTable(ASSET);
  serveActivityViews([]);
  await renderAiApp('/inbox/tasks', ADMIN.user);
  const row = page.getByTestId(`inbox-task-${task.id}`);

  await expect.element(row, { timeout: scaled(60_000) }).toBeVisible();

  await userEvent.click(row);

  await expect.element(panel()).toHaveTextContent(task.taskId ?? '');

  return { tasks, tableReads };
};

/** The pane read `task` with what its header, summary and timeline show. */
const expectTaskRead = (tasks: TaskServer, task: typeof DESCRIPTION_TASK) => {
  const read = tasks.reads.at(-1);

  expect(read?.pathname).toBe(`/api/v1/tasks/${task.id}`);
  expect(fieldsOf(read)).toEqual(
    expect.arrayContaining([
      'about',
      'assignees',
      'availableTransitions',
      'comments',
      'payload',
    ])
  );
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
    // The table page the link opens counts the table's queries.
    worker.use(
      http.get('/api/v1/queries', () => HttpResponse.json(EMPTY_LIST))
    );
    await openTriageTask(DESCRIPTION_TASK);
    const link = panel().getByTestId('task-about-link');

    await expect
      .element(link)
      .toHaveAttribute('href', `/table/${ASSET_FQN}/activity_feed/tasks`);

    await userEvent.click(link);

    await expect
      .poll(currentUrl)
      .toBe(`/table/${ASSET_FQN}/activity_feed/tasks`);
    await expect
      .element(page.getByRole('tab', { name: /^Tasks/ }), {
        timeout: scaled(60_000),
      })
      .toHaveAttribute('aria-selected', 'true');
  });

  test('shows the task detail as one pane: asset, events and composer', async () => {
    const { tasks, tableReads } = await openTriageTask(DESCRIPTION_TASK);

    await expect.element(panel().getByTestId('task-asset-card')).toBeVisible();
    await expect
      .element(panel().getByTestId('task-activity-timeline'))
      .toBeVisible();
    await expect
      .element(panel().getByTestId('inbox-comment-composer'))
      .toBeVisible();
    // No tab hides half the pane.
    expect(panel().getByRole('tab').elements()).toHaveLength(0);

    expectTaskRead(tasks, DESCRIPTION_TASK);

    expect(tableReads.at(-1)?.pathname).toBe(
      `/api/v1/tables/name/${ASSET_FQN}`
    );
  });

  test('shows the asset a task concerns with its tier, PII and columns', async () => {
    const { tableReads } = await openTriageTask(DESCRIPTION_TASK);
    const card = panel().getByTestId('task-asset-card');

    await expect.element(card).toHaveTextContent(ASSET.name);
    await expect.element(card).toHaveTextContent(/Tier ?1/);
    // Exact, so it is the badge and not the column tile's "1 PII".
    await expect.element(card.getByText('PII', { exact: true })).toBeVisible();
    await expect.element(card).toHaveTextContent('Columns · 1 PII');
    // The tier and PII come from the table's and its columns' tags.
    expect(tableReads.at(-1)?.pathname).toBe(
      `/api/v1/tables/name/${ASSET_FQN}`
    );
    expect(fieldsOf(tableReads.at(-1))).toEqual(
      expect.arrayContaining(['tags', 'columns'])
    );
  });

  test('cancelling the reject comment leaves the task untouched', async () => {
    const { tasks } = await openTriageTask(DESCRIPTION_TASK);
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
    const { tasks } = await openTriageTask(LONG_TITLED);
    const title = panel().getByTestId('clamped-text');

    await expect.element(title).toBeVisible();

    await userEvent.hover(title);

    await expect
      .element(page.getByRole('tooltip'))
      .toHaveTextContent(LONG_TITLE);

    expectTaskRead(tasks, LONG_TITLED);
  });

  // https://github.com/open-metadata/OpenMetadata/issues/40605
  test('marks what a suggested description changes, side by side and inline', async () => {
    await openTriageTask(REVIEWED);
    const change = panel().getByTestId('activity-change-panel');
    const wordsIn = (testId: string, tag: 'del' | 'ins') =>
      change
        .getByTestId(testId)
        .elements()
        .flatMap((side) => [...side.querySelectorAll(tag)])
        .map(({ textContent }) => textContent);

    await expect
      .poll(() => wordsIn('text-change-before', 'del'), {
        timeout: scaled(30_000),
      })
      .toEqual(['five', 'closed']);

    expect(wordsIn('text-change-after', 'ins')).toEqual(['three', 'shipped']);

    const cell = change.element().querySelector('td');

    expect(cell).toBeInstanceOf(HTMLTableCellElement);

    const style = getComputedStyle(cell as HTMLTableCellElement);

    expect(Number.parseFloat(style.borderTopWidth)).toBeGreaterThan(0);
    expect(Number.parseFloat(style.paddingLeft)).toBeGreaterThan(0);

    // Neither side shows the other one's words, or any markup.
    await expect.element(change).not.toHaveTextContent('fivethree');
    await expect.element(change).not.toHaveTextContent('<');
    await expect.element(change).not.toHaveTextContent('Loaded once a day.');

    await userEvent.click(change.getByRole('radio', { name: 'Original' }));

    await expect
      .element(change.getByTestId('activity-change-error'))
      .toHaveTextContent('Refunds take five days.');
    await expect
      .element(change.getByTestId('activity-change-success'))
      .toHaveTextContent('Refunds take three days.');
    await expect.element(change).toHaveTextContent('Loaded once a day.');
    expect(change.element().querySelector('ins, del')).toBeNull();

    await userEvent.click(change.getByRole('radio', { name: 'Side by side' }));

    const unchanged = change.getByRole('button', {
      name: '3 blocks unchanged',
    });
    await userEvent.click(unchanged);

    await expect.element(unchanged).toHaveAttribute('aria-expanded', 'true');
    await expect.element(change).toHaveTextContent('Loaded once a day.');

    await userEvent.click(change.getByRole('radio', { name: 'Inline' }));

    await expect
      .poll(() => wordsIn('text-change-inline', 'ins'))
      .toEqual(['three', 'shipped']);

    expect(wordsIn('text-change-inline', 'del')).toEqual(['five', 'closed']);

    const inline = change.element();

    expect(inline.querySelectorAll('table')).toHaveLength(1);
    expect(inline.querySelectorAll('tr')).toHaveLength(2);

    const replacement = inline.querySelector('td del + ins');

    expect(replacement).toHaveTextContent('shipped');
    expect(
      Number.parseFloat(
        getComputedStyle(replacement as Element).marginInlineStart
      )
    ).toBeGreaterThan(0);

    // The full screen opens in the view that was chosen, and gives it back.
    await userEvent.click(change.getByRole('button', { name: 'Full screen' }));
    const dialog = page.getByRole('dialog', { name: 'Description' });

    await expect
      .element(dialog.getByTestId('text-change-inline'))
      .toHaveTextContent('Refunds take fivethree days.');

    await userEvent.click(dialog.getByRole('radio', { name: 'Side by side' }));

    await expect.element(dialog.getByTestId('text-change-split')).toBeVisible();

    await userEvent.keyboard('{Escape}');

    await expect.element(dialog).not.toBeInTheDocument();
    await expect.element(change.getByTestId('text-change-split')).toBeVisible();
  });

  test('only mounts visible rows for long reviews', async () => {
    await openTriageTask(LONG_REVIEW);
    const change = panel().getByTestId('text-change-split');

    await expect.element(change).toHaveTextContent('Order 0 is shipped.');
    expect(
      change.getByTestId('text-change-after').elements().length
    ).toBeLessThan(50);
    await expect.element(change).not.toHaveTextContent('Order 99 is shipped.');

    change.getByTestId('text-change-scroll').element().focus();
    await userEvent.keyboard('{End}');

    await expect.element(change).toHaveTextContent('Order 99 is shipped.');
  });
});
