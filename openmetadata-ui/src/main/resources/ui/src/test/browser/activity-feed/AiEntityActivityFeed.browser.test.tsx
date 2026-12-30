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
 * An entity page's Activity Feeds & Tasks tab in AI mode, where the Inbox's
 * Activity and Tasks are scoped to the entity
 * (playwright/e2e/Features/AIMode/EntityActivityFeed.spec.ts). What the
 * activity, conversation and task endpoints return for an entity link is
 * ActivityResourceIT's, ConversationResourceIT's and TaskResourceIT's job.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import AppModeRoutes from '../../../components/platform/ai-shell/AppModeRoutes/AppModeRoutes';
import { AI_APP_MODE } from '../../../constants/appMode.constants';
import { EntityReference } from '../../../generated/type/entityReference';
import { useAppModeStore } from '../../../hooks/useAppMode';
import { queryClient } from '../../../queryClient';
import {
  entityConfig,
  EntityLabel,
  ENTITY_LABELS,
  mountEntityPage,
  openPicker,
} from '../entity-matrix/entityMatrix';
import { uid } from '../fixtures/entities';
import { ADMIN } from '../fixtures/personas';
import { EMPTY_LIST, worker } from '../msw';
import { networkIdle } from '../network';
import { currentUrl } from '../renderWithApp';
import { serveTasks, taskOf, userRef } from '../tasks/taskServer';
import { scaled, suiteTimeout } from '../timeouts';
import {
  activityOf,
  conversationOf,
  linkOf,
  serveActivityViews,
  serveFeed,
} from './feedServer';

const ME = userRef(ADMIN.user);

/** The page `label` shows, as a reference its feed links name. */
const refOf = (label: EntityLabel): EntityReference => {
  const { url, make } = entityConfig(label);
  const [, type, fqn] = url.split('/');

  return { id: make().id, type, fullyQualifiedName: decodeURIComponent(fqn) };
};

const TABLE = refOf('Table');
const COLUMN = entityConfig('Table').make().columns?.[0]?.name ?? '';
const OTHER: EntityReference = {
  id: uid('0e7ab1e0', 1),
  type: 'table',
  fullyQualifiedName: 'sample_data.ecommerce_db.shopify.other_orders',
};

// The AI feed shows the last 30 days, so everything happened just now.
const recent = (i: number) => Date.now() - i * 60_000;
const EVENT = activityOf(1, TABLE, ME, {
  summary: 'Table change',
  newValue: 'Table change',
  timestamp: recent(1),
});
const OTHER_EVENT = activityOf(2, OTHER, ME, {
  summary: 'Other table change',
  newValue: 'Other table change',
  timestamp: recent(2),
});
// What the table's and the other table's Mentions hold: activity whose
// replies mention the viewer, none of it in All.
const MENTION = activityOf(6, TABLE, ME, {
  summary: 'Table mention',
  newValue: 'Table mention',
  timestamp: recent(6),
});
const OTHER_MENTION = activityOf(7, OTHER, ME, {
  summary: 'Other table mention',
  newValue: 'Other table mention',
  timestamp: recent(7),
});
const conversation = (i: number, about: EntityReference, message: string) =>
  conversationOf(i, about, ME, {
    message,
    createdAt: recent(i),
    updatedAt: recent(i),
  });
const CONVERSATION = conversation(3, TABLE, 'Table conversation');
const COLUMN_CONVERSATION = {
  ...conversation(4, TABLE, 'Column conversation'),
  about: `<#E::table::${TABLE.fullyQualifiedName}::columns::${COLUMN}>`,
};
const OTHER_CONVERSATION = conversation(5, OTHER, 'Other table conversation');
const TABLE_TASK = taskOf(1, TABLE, { name: 'Table task', assignees: [ME] });
// A column's task is about its table, naming the column in its field path.
const COLUMN_TASK = taskOf(2, TABLE, {
  name: 'Column task',
  assignees: [ME],
  payload: { fieldPath: `columns::${COLUMN}::description` },
});
const OTHER_TASK = taskOf(3, OTHER, { name: 'Other task', assignees: [ME] });

const feedItem = (text: string) =>
  page.getByTestId('activity-feed-item').filter({ hasText: text });
const feed = () => page.getByTestId('activity-feed');
const viewTab = (label: 'Activity' | 'Tasks') =>
  feed().getByRole('tab', { name: new RegExp(`^${label}`) });

// A view tab reads "Activity 3"; with no badge its count is 0.
const countOf = (label: 'Activity' | 'Tasks' | 'page') =>
  Number(
    /\d+/.exec(
      (label === 'page'
        ? page.getByTestId('activity_feed').getByTestId('filter-count')
        : viewTab(label)
      ).elements()[0]?.textContent
    )?.[0] ?? 0
  );
const counts = () => ({
  activity: countOf('Activity'),
  tasks: countOf('Tasks'),
  page: countOf('page'),
});

const pickMenuItem = async (trigger: string, name: RegExp) => {
  const item = page.getByRole('menuitemradio', { name });
  await openPicker(page.getByTestId(trigger), item);
  await userEvent.click(item);
};

/**
 * Serves `entity`'s feed beside another table's, then opens its page at
 * `path` in AI mode as the admin. `url` is read on every (re)mount.
 */
const openAiEntity = async (
  label: EntityLabel,
  path: string,
  feed: {
    events: (typeof EVENT)[];
    conversations: (typeof CONVERSATION)[];
    tasks: (typeof TABLE_TASK)[];
    mentions?: (typeof EVENT)[];
  }
) => {
  queryClient.clear();
  serveFeed(feed.events, feed.conversations, ME);
  const reads = serveActivityViews(feed.events, feed.mentions);
  const tasks = serveTasks(feed.tasks, ME);
  worker.use(
    http.get('/api/v1/system/version', () =>
      HttpResponse.json({ version: '1.12.0' })
    ),
    // The open task's panel counts its entity's downstream assets: none.
    http.get('/api/v1/lineage/getLineageByEntityCount', () =>
      HttpResponse.json({
        nodes: {},
        upstreamEdges: {},
        downstreamEdges: {},
        paginationInfo: { totalDownstreamEntities: 0 },
      })
    ),
    // A column link reads the column's test cases: none.
    http.get('/api/v1/dataQuality/testCases', () =>
      HttpResponse.json(EMPTY_LIST)
    )
  );
  useAppModeStore.setState({ currentMode: AI_APP_MODE });
  const base = entityConfig(label);
  const config = { ...base, url: `${base.url}${path}` };
  const entity = await mountEntityPage(config, ADMIN, {
    router: <AppModeRoutes />,
  });

  /** Remounts on the URL the page is at now, as a browser reload does. */
  const reload = async () => {
    config.url = currentUrl();
    await entity.reload();
  };

  return { reads, tasks, reload };
};

const openAiTable = (path = '/activity_feed/all') =>
  openAiEntity('Table', path, {
    events: [EVENT, OTHER_EVENT],
    conversations: [CONVERSATION, COLUMN_CONVERSATION, OTHER_CONVERSATION],
    tasks: [TABLE_TASK, COLUMN_TASK, OTHER_TASK],
    mentions: [MENTION, OTHER_MENTION],
  });

const taskRow = (id: string) => page.getByTestId(`inbox-task-${id}`);

describe(
  'An entity’s Activity Feeds & Tasks tab in AI mode',
  suiteTimeout(300_000),
  () => {
    test('lists the table’s activity and its columns’ conversations, and no other table’s', async () => {
      await openAiTable();

      await expect
        .element(viewTab('Activity'), { timeout: scaled(30_000) })
        .toHaveAttribute('aria-selected', 'true');
      await expect.element(feedItem('Table change')).toBeVisible();
      await expect.element(feedItem('Table conversation')).toBeVisible();
      await expect.element(feedItem('Column conversation')).toBeVisible();

      expect(feedItem('Other table change').elements()).toHaveLength(0);
      expect(feedItem('Other table conversation').elements()).toHaveLength(0);
    });

    test('Mentions lists only the mentions about the table', async () => {
      const { reads } = await openAiTable();

      await expect
        .element(feedItem('Table conversation'), { timeout: scaled(30_000) })
        .toBeVisible();

      await pickMenuItem('activity-show-filter', /^Mentions/);

      await expect.element(feedItem('Table mention')).toBeVisible();
      await expect.element(feedItem('Table change')).not.toBeInTheDocument();
      await expect
        .element(feedItem('Table conversation'))
        .not.toBeInTheDocument();
      expect(feedItem('Other table mention').elements()).toHaveLength(0);
      expect(
        reads
          .filter(({ view }) => view === 'mentions')
          .map(({ query }) => query.get('entityLink'))
      ).toContain(linkOf(TABLE));
    });

    test('a Tasks link opens the table’s tasks, its columns’ included', async () => {
      await openAiTable('/activity_feed/tasks');

      await expect
        .element(viewTab('Tasks'), { timeout: scaled(30_000) })
        .toHaveAttribute('aria-selected', 'true');
      await expect.element(taskRow(TABLE_TASK.id)).toBeVisible();
      await expect.element(taskRow(COLUMN_TASK.id)).toBeVisible();
      expect(taskRow(OTHER_TASK.id).elements()).toHaveLength(0);

      await userEvent.click(viewTab('Activity'));

      await expect.poll(currentUrl).toMatch(/\/activity_feed\/all$/);
      await expect.element(feedItem('Table change')).toBeVisible();
    });

    test('searches within the table’s tasks', async () => {
      const { tasks } = await openAiTable('/activity_feed/tasks');

      await expect
        .element(taskRow(COLUMN_TASK.id), { timeout: scaled(30_000) })
        .toBeVisible();

      await userEvent.fill(
        page.getByTestId('activity-feed-task-search'),
        TABLE_TASK.name
      );

      await expect.element(taskRow(COLUMN_TASK.id)).not.toBeInTheDocument();
      await expect.element(taskRow(TABLE_TASK.id)).toBeVisible();
      expect(
        tasks.lists.some(
          (query) =>
            query.get('q') === TABLE_TASK.name &&
            query.get('aboutEntity') === TABLE.fullyQualifiedName
        )
      ).toBe(true);
    });

    test('keeps the task Status in the URL, and the page’s count follows it', async () => {
      const { tasks, reload } = await openAiTable('/activity_feed/tasks');

      // Open, the default: the table's two open tasks, beside its event and
      // its two conversations.
      await expect
        .poll(counts, { timeout: scaled(30_000) })
        .toEqual({ activity: 3, tasks: 2, page: 5 });

      await pickMenuItem('activity-feed-task-status', /^Closed/);

      await expect.poll(currentUrl).toMatch(/[?&]taskStatus=closed/);
      await expect.poll(counts).toEqual({ activity: 3, tasks: 0, page: 3 });
      expect(tasks.lists.map((query) => query.get('statusGroup'))).toContain(
        'closed'
      );

      await reload();

      await expect
        .element(page.getByTestId('activity-feed-task-status'), {
          timeout: scaled(30_000),
        })
        .toHaveTextContent(/Closed/);

      await userEvent.click(viewTab('Activity'));

      await expect
        .poll(currentUrl)
        .toMatch(/\/activity_feed\/all\?taskStatus=closed$/);
      await expect.poll(counts).toEqual({ activity: 3, tasks: 0, page: 3 });
    });

    // A column link opens the table page; the tab counts the table, not a
    // column the feed knows nothing about.
    test('a column link counts the table’s feed', async () => {
      const { tasks } = await openAiTable(
        `.${encodeURIComponent(COLUMN)}/activity_feed/all`
      );

      await expect
        .poll(() => countOf('page'), { timeout: scaled(30_000) })
        .toBe(5);

      const asked = tasks.lists.map((query) => query.get('aboutEntity'));

      expect(asked).toContain(TABLE.fullyQualifiedName);
      expect(asked).not.toContain(`${TABLE.fullyQualifiedName}.${COLUMN}`);
    });

    // Most page views never open the tab, so the label reads no feed until then.
    test('reads the table’s feed only once its tab is opened', async () => {
      const { reads } = await openAiTable('');

      await expect
        .element(
          page.getByTestId('activity_feed').getByTestId('filter-count'),
          {
            timeout: scaled(30_000),
          }
        )
        .toHaveTextContent(/^\d+$/);

      await networkIdle();

      expect(reads.filter(({ view }) => view === 'about')).toHaveLength(0);

      await userEvent.click(page.getByTestId('activity_feed'));

      await expect.element(feed(), { timeout: scaled(30_000) }).toBeVisible();
      await expect.poll(counts).toEqual({ activity: 3, tasks: 2, page: 5 });
      expect(
        reads.filter(({ view }) => view === 'about').length
      ).toBeGreaterThan(0);
    });
  }
);

describe(
  'Every entity page’s Activity Feeds & Tasks tab in AI mode',
  suiteTimeout(600_000),
  () => {
    test.each(ENTITY_LABELS)(
      '%s: shows the entity’s activity and tasks, and counts them',
      async (label) => {
        const about = refOf(label);
        const message = `${label} tab conversation`;
        const task = taskOf(9, about, {
          name: `${label} task`,
          assignees: [ME],
        });
        await openAiEntity(label, '/activity_feed/all', {
          events: [],
          conversations: [conversation(9, about, message)],
          tasks: [task],
        });

        await expect
          .element(feedItem(message), { timeout: scaled(30_000) })
          .toBeVisible();

        await userEvent.click(viewTab('Tasks'));

        await expect.element(taskRow(task.id)).toBeVisible();
        await expect.poll(counts).toEqual({ activity: 1, tasks: 1, page: 2 });
      }
    );
  }
);
