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
 * The AI-mode Inbox and My Data
 * (playwright/e2e/Features/AIMode/InboxActivity.spec.ts): the Activity and
 * Triage tabs, the sidebar launcher, the date window, and the owned and
 * followed assets. Replies, reactions and comment edits are UI writes and stay
 * in Playwright; what the feeds return per filter is ActivityResourceIT's and
 * ConversationResourceIT's job.
 *
 * Also the Triage queue's controls (playwright/e2e/Features/AIMode/InboxTasks.spec.ts):
 * status, grouping, type filter, search, and a non-admin's queue. Which tasks
 * the server lists for whom is TaskResourceIT's job.
 */
import { http, HttpResponse } from 'msw';
import { afterEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { DefaultAppMode } from '../../../generated/api/configuration/appConfiguration';
import { Operation } from '../../../generated/entity/policies/policy';
import {
  Task,
  TaskCategory,
  TaskStatus,
  TaskType,
} from '../../../generated/entity/tasks/task';
import { usePersonalSpaceStore } from '../../../hooks/usePersonalSpaceStore';
import { mountApp, serveShellChrome } from '../app-mode/appMode';
import { openPicker, setSelected } from '../entity-matrix/entityMatrix';
import { uid } from '../fixtures/entities';
import { ADMIN, Persona, servePersona } from '../fixtures/personas';
import { makeTable } from '../fixtures/table';
import { ADMIN_USER } from '../fixtures/user';
import { EMPTY_LIST, worker } from '../msw';
import { networkIdle } from '../network';
import { currentUrl, renderAiApp } from '../renderWithApp';
import {
  INCIDENT_TRANSITIONS,
  serveTaskAboutTable,
  serveTasks,
  tableRef,
  taskOf,
  userRef,
} from '../tasks/taskServer';
import { scaled, suiteTimeout } from '../timeouts';
import {
  activityOf,
  conversationOf,
  serveActivityViews,
  serveFeed,
} from './feedServer';

const ME = userRef(ADMIN.user);
const ORDERS = makeTable();
const TABLE_FQN = ORDERS.fullyQualifiedName ?? '';
const TABLE = tableRef(TABLE_FQN, ORDERS.id);
// The Inbox shows the last 30 days, so everything happened just now.
const recent = (i: number) => Date.now() - i * 60_000;
const EVENT = activityOf(1, TABLE, ME, {
  summary: 'Owned table change',
  newValue: 'Owned table change',
  timestamp: recent(1),
});
const CONVERSATION = conversationOf(2, TABLE, ME, {
  message: 'Owned table conversation',
  createdAt: recent(2),
  updatedAt: recent(2),
});
const TASK = taskOf(1, TABLE, { name: 'Owned table task', assignees: [ME] });

// The store persists the Inbox's date window and My Data's tab; a test's
// choice must not leak into the next.
const INITIAL_SPACE = usePersonalSpaceStore.getState();

afterEach(() => {
  usePersonalSpaceStore.setState(INITIAL_SPACE, true);
});

const feedItem = (text: string) =>
  page.getByTestId('activity-feed-item').filter({ hasText: text });
const inboxTab = (name: 'Activity' | 'Triage') =>
  page.getByRole('tab', { name: new RegExp(`^${name}`) });
const feedTab = (name: string) =>
  page
    .getByTestId('activity-toolbar')
    .getByRole('tab', { name: new RegExp(`^${name}`) });
const dateFilter = () => page.getByTestId('activity-date-filter');

const switchTo = async (tab: ReturnType<typeof inboxTab>) => {
  await userEvent.click(tab);

  await expect.element(tab).toHaveAttribute('aria-selected', 'true');
};

/** Serves the viewer's feed and task, then opens the Inbox at `url`. */
const openInbox = async (url = '/inbox/activity') => {
  const feed = serveFeed([EVENT], [CONVERSATION], ME);
  const reads = serveActivityViews([EVENT]);
  const tasks = serveTasks([TASK], ME);
  // Triage opens its first task, whose panel reads the table.
  serveTaskAboutTable(ORDERS);
  await renderAiApp(url, ADMIN.user);

  await expect
    .element(page.getByTestId('activity-toolbar'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  return { feed, reads, tasks };
};

describe('The AI-mode Inbox', suiteTimeout(300_000), () => {
  test('shows the seeded activity and task on their tabs', async () => {
    await openInbox();

    await switchTo(feedTab('My Assets'));

    await expect.element(feedItem('Owned table change')).toBeVisible();
    await expect.element(feedItem('Owned table conversation')).toBeVisible();

    await switchTo(inboxTab('Triage'));

    await expect
      .element(page.getByTestId(`inbox-task-${TASK.id}`))
      .toBeVisible();

    await switchTo(inboxTab('Activity'));
    await switchTo(feedTab('My Assets'));

    await expect.element(feedItem('Owned table change')).toBeVisible();
    await expect
      .element(page.getByTestId('ai-inbox-badge'))
      .toHaveTextContent(/^(\d+|99\+)$/);
  });

  test('the sidebar inbox icon opens the inbox on Triage when tasks are open', async () => {
    serveShellChrome();
    serveFeed([EVENT], [CONVERSATION], ME);
    serveActivityViews([EVENT]);
    serveTasks([TASK], ME);
    serveTaskAboutTable(ORDERS);
    await mountApp('/', DefaultAppMode.AI);
    const launcher = page.getByTestId('ai-inbox-icon-btn');

    await expect.element(launcher, { timeout: scaled(60_000) }).toBeEnabled();

    await userEvent.click(launcher);

    await expect
      .element(page.getByTestId('inbox-page'), { timeout: scaled(30_000) })
      .toBeVisible();
    await expect.poll(currentUrl).toBe('/inbox/tasks');
  });

  test('refetches the feed for a narrower date range and keeps the label', async () => {
    const { reads } = await openInbox();
    await networkIdle();
    const allReads = () => reads.filter(({ view }) => view === '');
    const daysOf = (read?: { query: URLSearchParams }) =>
      Number(read?.query.get('days'));
    const defaultDays = daysOf(allReads()[0]);
    const lastWeek = page.getByRole('menuitemradio', { name: 'Last 7 days' });
    await openPicker(dateFilter(), lastWeek);
    await userEvent.click(lastWeek);

    await expect.element(dateFilter()).toHaveTextContent('Last 7 days');
    // A narrower window is a present, positive `days` below the default's.
    await expect
      .poll(() => daysOf(allReads().at(-1)))
      .toBeLessThan(defaultDays);

    expect(daysOf(allReads().at(-1))).toBeGreaterThan(0);

    await switchTo(inboxTab('Triage'));

    await expect.element(page.getByTestId('inbox-tasks-tab')).toBeVisible();

    await switchTo(inboxTab('Activity'));

    await expect.element(dateFilter()).toHaveTextContent('Last 7 days');
  });

  test('fetches every conversation the viewer can see on All', async () => {
    const { feed } = await openInbox();
    await networkIdle();
    // Every sub-tab's count loads with the page; All's read is the dated one
    // with no filter.
    const all = feed.conversationReads.filter(
      (query) =>
        query.get('startTs') !== null &&
        query.get('endTs') !== null &&
        query.get('filterType') === null
    );

    expect(all.length).toBeGreaterThan(0);
    expect(all.map((query) => query.get('userId'))).toEqual(
      all.map(() => null)
    );
  });

  // Triage is a work queue: an open task never ages out, so it has no window.
  test('offers no date filter on Triage', async () => {
    await openInbox();

    await expect.element(dateFilter()).toBeVisible();

    await switchTo(inboxTab('Triage'));

    await expect.element(page.getByTestId('inbox-tasks-tab')).toBeVisible();
    await expect.element(dateFilter()).not.toBeInTheDocument();
  });
});

describe('The AI-mode Inbox Triage queue', suiteTimeout(300_000), () => {
  const OPEN_TASK = taskOf(21, TABLE, {
    name: 'Describe the orders',
    assignees: [ME],
  });
  const SEARCHED_TASK = taskOf(22, TABLE, {
    name: 'Needle task to search for',
    assignees: [ME],
  });
  const CLOSED_TASK = taskOf(23, TABLE, {
    name: 'Approved description',
    status: TaskStatus.Approved,
    assignees: [ME],
  });
  const INCIDENT = taskOf(24, TABLE, {
    name: 'Orders went stale',
    category: TaskCategory.Incident,
    type: TaskType.IncidentResolution,
    assignees: [ME],
    workflowStageId: 'new',
    availableTransitions: INCIDENT_TRANSITIONS,
    payload: { incidentType: 'Freshness', severity: 'High' },
  });
  const QUEUE = [OPEN_TASK, SEARCHED_TASK, CLOSED_TASK, INCIDENT];

  const row = (task: Task) => page.getByTestId(`inbox-task-${task.id}`);
  const groups = () => page.getByTestId('inbox-task-group');
  const statusTab = (name: 'All' | 'Open' | 'Closed') =>
    page
      .getByTestId('inbox-tasks-tab')
      .getByRole('tablist')
      .getByRole('tab', { name: new RegExp(`^${name}`) });

  /** Opens Triage as `user` on `tasks`; returns the task server. */
  const openTriage = async (tasks: Task[] = QUEUE, user = ADMIN.user) => {
    serveFeed([], [], userRef(user));
    serveActivityViews([]);
    const server = serveTasks(tasks, userRef(user));
    serveTaskAboutTable(ORDERS);
    await renderAiApp('/inbox/tasks', user);

    await expect
      .element(page.getByTestId('inbox-tasks-tab'), {
        timeout: scaled(60_000),
      })
      .toBeVisible();

    await networkIdle();

    return server;
  };

  // The queue's own page reads: not the badges' limit=1 counts, nor the
  // other task lists the shell reads.
  const queueReads = (server: ReturnType<typeof serveTasks>) =>
    server.lists.filter(
      (query, i) =>
        server.listPaths[i] === '/api/v1/tasks/visible' &&
        query.get('limit') === '25'
    );

  test('filters the queue across the Open, All and Closed statuses', async () => {
    const server = await openTriage();

    await expect.element(row(OPEN_TASK)).toBeVisible();
    await expect.element(row(CLOSED_TASK)).not.toBeInTheDocument();
    expect(queueReads(server).at(-1)?.get('statusGroup')).toBe('open');

    await switchTo(statusTab('All'));

    await expect.element(row(CLOSED_TASK)).toBeVisible();
    await expect.element(row(OPEN_TASK)).toBeVisible();
    // All asks for every status: no group at all.
    expect(queueReads(server).at(-1)?.has('statusGroup')).toBe(false);

    await switchTo(statusTab('Closed'));

    await expect.element(row(OPEN_TASK)).not.toBeInTheDocument();
    await expect.element(row(CLOSED_TASK)).toBeVisible();
    expect(queueReads(server).at(-1)?.get('statusGroup')).toBe('closed');
  });

  test('groups the queue by task type and lists it flat on demand', async () => {
    await openTriage();
    const groupBy = page.getByTestId('inbox-tasks-group-by');

    await expect.element(groupBy).toHaveTextContent('Group: Type');
    await expect
      .element(groups().filter({ hasText: 'Description' }))
      .toBeVisible();
    await expect
      .element(groups().filter({ hasText: 'Incident' }))
      .toBeVisible();

    const none = page.getByRole('menuitemradio', { name: 'None' });
    await openPicker(groupBy, none);
    await userEvent.click(none);

    await expect.element(groupBy).toHaveTextContent('Group: None');
    await expect.element(row(OPEN_TASK)).toBeVisible();
    await expect.element(row(INCIDENT)).toBeVisible();
    expect(groups().elements()).toHaveLength(0);
  });

  test('narrows the queue to the chosen task types', async () => {
    const server = await openTriage();
    const typeFilter = page.getByTestId('inbox-tasks-type-filter');
    const menu = page.getByTestId('drop-down-menu');
    const description = menu.getByTestId('label.description');
    const readsBefore = queueReads(server).length;

    await openPicker(typeFilter, description);
    await setSelected(description, true);
    await userEvent.keyboard('{Escape}');

    await expect.element(menu).not.toBeInTheDocument();
    await expect.poll(() => groups().elements()).toHaveLength(1);
    await expect.element(groups()).toHaveTextContent('Description');
    await expect.element(row(OPEN_TASK)).toBeVisible();
    await expect.element(row(INCIDENT)).not.toBeInTheDocument();

    const clear = menu.getByTestId('clear-filter-btn');
    await openPicker(typeFilter, clear);
    await userEvent.click(clear);
    await userEvent.keyboard('{Escape}');

    await expect.element(menu).not.toBeInTheDocument();
    await expect
      .element(groups().filter({ hasText: 'Description' }))
      .toBeVisible();
    await expect
      .element(groups().filter({ hasText: 'Incident' }))
      .toBeVisible();

    await networkIdle();

    // The server has no type filter on the visible list: the type narrows the
    // loaded page, so it sends no request of its own.
    expect(queueReads(server)).toHaveLength(readsBefore);
    expect(server.lists.some((query) => query.has('type'))).toBe(false);
  });

  test('searches the queue on the server without losing focus', async () => {
    const server = await openTriage();
    const search = page.getByTestId('inbox-tasks-search');
    const query = SEARCHED_TASK.name;

    await userEvent.click(search);
    await userEvent.keyboard(query);

    await expect
      .poll(() => queueReads(server).map((read) => read.get('q')))
      .toContain(query);
    await expect.element(row(SEARCHED_TASK)).toBeVisible();
    await expect.element(row(OPEN_TASK)).not.toBeInTheDocument();
    // The detail pane opens the first match with a comment composer; it must
    // not pull focus out of the search box.
    await expect
      .element(page.getByTestId('task-detail-panel'))
      .toHaveTextContent(SEARCHED_TASK.taskId ?? '');
    await expect.element(search).toHaveFocus();

    await userEvent.clear(search);

    await expect.element(row(OPEN_TASK)).toBeVisible();
  });

  test('scopes a non-admin’s queue to their own tasks', async () => {
    // A non-admin who can open the Inbox, by one ViewAll rule.
    const viewer: Persona = {
      user: {
        ...ADMIN_USER,
        id: uid('0a8f0c1e', 31),
        name: 'inbox_viewer',
        displayName: 'Inbox Viewer',
        fullyQualifiedName: 'inbox_viewer',
        email: 'inbox_viewer@open-metadata.org',
        isAdmin: false,
        roles: [],
      },
      allowed: [Operation.ViewAll],
    };
    const own = taskOf(32, TABLE, {
      name: 'The viewer’s own task',
      assignees: [userRef(viewer.user)],
    });
    servePersona(viewer);
    const server = await openTriage([own], viewer.user);

    await expect.element(row(own)).toBeVisible();

    await switchTo(statusTab('Closed'));

    await expect
      .element(page.getByTestId('inbox-tasks-closed-empty'))
      .toBeVisible();

    // The queue is the viewer's visible set, not every task: the server
    // scopes it (TaskResourceIT), so the page must ask the visible endpoint.
    expect(queueReads(server).map((read) => read.get('statusGroup'))).toEqual([
      'open',
      'closed',
    ]);
  });
});

describe('My Data in AI mode', suiteTimeout(300_000), () => {
  const OWNED_TABLE = {
    id: TABLE.id ?? '',
    name: 'orders',
    displayName: 'Owned orders',
    fullyQualifiedName: TABLE_FQN,
    entityType: 'table',
    owners: [ME],
    followers: [],
  };

  /**
   * The search index as My Data reads it: the viewer owns the table and
   * follows nothing. Returns every search's `query_filter`.
   */
  const serveOwnedAssets = () => {
    const filters: string[] = [];
    worker.use(
      http.get('/api/v1/search/query', ({ request }) => {
        const filter =
          new URL(request.url).searchParams.get('query_filter') ?? '';
        filters.push(filter);
        const docs = filter.includes('"followers"') ? [] : [OWNED_TABLE];

        return HttpResponse.json({
          hits: {
            total: { value: docs.length },
            hits: docs.map((doc) => ({ _id: doc.id, _source: doc })),
          },
          aggregations: {},
        });
      })
    );

    return filters;
  };

  const openMyData = async () => {
    const filters = serveOwnedAssets();
    serveFeed([], [], ME);
    serveActivityViews([]);
    serveTasks([], ME);
    // The owned table's card summarises the table and its lineage.
    serveTaskAboutTable(ORDERS);
    worker.use(
      http.get('/api/v1/dataQuality/testCases/testCaseIncidentStatus', () =>
        HttpResponse.json(EMPTY_LIST)
      ),
      http.get('/api/v1/lineage/getPaginationInfo', () =>
        HttpResponse.json({
          downstreamDepthInfo: [],
          upstreamDepthInfo: [],
          maxDownstreamDepth: 0,
          maxUpstreamDepth: 0,
          totalDownstreamEntities: 0,
          totalUpstreamEntities: 0,
        })
      )
    );
    await renderAiApp('/inbox/activity', ADMIN.user);
    const trigger = page.getByTestId('ask-ai-user-menu-trigger');

    await expect.element(trigger, { timeout: scaled(60_000) }).toBeVisible();

    const myData = page.getByTestId('ai-user-menu-my-data');
    await openPicker(trigger, myData);
    await userEvent.click(myData);

    await expect
      .element(page.getByTestId('stat-card-assets-owned'), {
        timeout: scaled(30_000),
      })
      .toBeVisible();

    return filters;
  };

  test('renders the owned assets and stat cards on My Data', async () => {
    await openMyData();

    await expect
      .element(page.getByTestId('stat-card-data-health'))
      .toBeVisible();
    await expect
      .element(page.getByTestId('stat-card-open-incidents'))
      .toBeVisible();
    await expect.element(page.getByTestId('stat-card-queries')).toBeVisible();
    await expect
      .element(page.getByTestId('user-assets-list'))
      .toHaveTextContent(/Owned orders/);
    await expect
      .element(page.getByTestId('user-assets-empty'))
      .not.toBeInTheDocument();
  });

  test('switches My Data to the Following tab', async () => {
    const filters = await openMyData();
    const tabs = page.getByTestId('my-data-tabs');
    const myDataTab = tabs.getByRole('tab', { name: 'My Data' });
    const followingTab = tabs.getByRole('tab', { name: 'Following' });
    const ownedCard = page.getByTestId(`user-asset-card-${TABLE_FQN}`);

    await expect.element(myDataTab).toHaveAttribute('aria-selected', 'true');
    await expect.element(ownedCard).toBeVisible();

    await userEvent.click(followingTab);

    await expect.element(followingTab).toHaveAttribute('aria-selected', 'true');
    await expect
      .element(page.getByTestId('stat-card-assets-owned'))
      .not.toBeInTheDocument();
    await expect.element(ownedCard).not.toBeInTheDocument();
    await expect
      .element(page.getByTestId('user-assets-empty'))
      .toHaveTextContent("You aren't following anything");
    expect(
      filters.some((filter) =>
        filter.includes(`"followers":"${ADMIN.user.id}"`)
      )
    ).toBe(true);
  });
});
