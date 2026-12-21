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
 */
import { http, HttpResponse } from 'msw';
import { afterEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { DefaultAppMode } from '../../../generated/api/configuration/appConfiguration';
import { usePersonalSpaceStore } from '../../../hooks/usePersonalSpaceStore';
import { mountApp, serveShellChrome } from '../app-mode/appMode';
import { openPicker } from '../entity-matrix/entityMatrix';
import { ADMIN } from '../fixtures/personas';
import { makeTable } from '../fixtures/table';
import { EMPTY_LIST, worker } from '../msw';
import { networkIdle } from '../network';
import { currentUrl, renderAiApp } from '../renderWithApp';
import {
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
