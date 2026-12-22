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
 * An asset's Activity Feeds & Tasks tab:
 * - playwright/e2e/Features/ActivityFeedTabBadge.spec.ts: the Tasks badge
 *   follows the open/closed filter, each filter has its own empty message,
 *   the tab header adds the All and Tasks badges, Mentions lists only the
 *   conversations mentioning the viewer (also after a reload), and the right
 *   panel drops the All selection on Tasks and Mentions;
 * - ActivityStream.spec.ts: All lists the asset's change events, the header
 *   counts them, the list is read from the asset's activity, and the left
 *   panel offers All and Tasks;
 * - ActivityFeedFieldPath.spec.ts: a conversation on a column is listed under
 *   the table, and on the Inbox, naming the column and the field.
 * That PATCHing an asset records an activity event, and what the counts and
 * filters return, are ActivityResourceIT's, ConversationResourceIT's and
 * TaskResourceIT's job.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { TaskStatus } from '../../../generated/entity/tasks/task';
import { ADMIN } from '../fixtures/personas';
import { EMPTY_LIST, worker } from '../msw';
import { networkIdle } from '../network';
import { renderAiApp } from '../renderWithApp';
import { serveTasks, taskOf, userRef } from '../tasks/taskServer';
import { ABOUT, taskPanel } from '../tasks/tasksTab';
import { scaled, suiteTimeout } from '../timeouts';
import { activityOf, conversationOf, serveFeed } from './feedServer';
import {
  feedList,
  leftPanel,
  openFeedTab,
  openTable,
  openTasksPanel,
  settled,
} from './feedTab';

const ME = userRef(ADMIN.user);
const OPEN_TASK = taskOf(1, ABOUT, { assignees: [ME] });
const RESOLVED_TASK = taskOf(2, ABOUT, {
  assignees: [ME],
  status: TaskStatus.Approved,
});

const tasksBadge = () =>
  page.getByTestId('left-panel-task-count').getByTestId('filter-count');
const allBadge = () =>
  page.getByTestId('left-panel-all-count').getByTestId('filter-count');
const headerCount = () =>
  page
    .getByRole('tab', { name: /activity feeds & tasks/i })
    .getByTestId('count');
const centerList = () => page.getByCSS('#center-container');
const rightPanel = () => page.getByCSS('#feed-panel, #activity-panel');
const rightContainer = () => page.getByCSS('.right-container');
const leftTab = (key: 'all' | 'tasks') =>
  page.getByTestId(`activity-feed-left-panel-${key}`);

const filterTasks = async (option: 'open-tasks' | 'closed-tasks') => {
  await userEvent.click(page.getByTestId('user-profile-page-task-filter-icon'));

  await expect.element(page.getByTestId(option)).toBeVisible();

  await settled();
  await userEvent.click(page.getByTestId(option));
  await networkIdle();
};

describe(
  'An asset’s Activity Feeds & Tasks counts and filters',
  suiteTimeout(200_000),
  () => {
    test('the Tasks badge counts open tasks under Open and closed ones under Closed', async () => {
      serveFeed([], [], ME);
      const { tasks, entity } = await openTable({ tasks: [OPEN_TASK] });
      await openFeedTab();
      await openTasksPanel();

      await expect.element(tasksBadge()).toHaveTextContent(/^1$/);

      await filterTasks('closed-tasks');

      await expect.element(tasksBadge()).toHaveTextContent(/^0$/);

      // Resolved elsewhere while the page was open.
      tasks.add({ ...OPEN_TASK, status: TaskStatus.Approved });
      await entity.reload();
      await openFeedTab();
      await openTasksPanel();

      await expect.element(tasksBadge()).toHaveTextContent(/^0$/);

      await filterTasks('closed-tasks');

      await expect.element(tasksBadge()).toHaveTextContent(/^1$/);
    });

    test('each task filter has its own empty message', async () => {
      serveFeed([], [], ME);
      await openTable();
      await openFeedTab();
      await openTasksPanel();

      await expect.element(page.getByText(/Great News/i)).toBeVisible();

      await filterTasks('closed-tasks');

      await expect.element(page.getByText(/Nothing Closed Yet/i)).toBeVisible();
      await expect
        .element(page.getByText(/Great News/i))
        .not.toBeInTheDocument();

      await filterTasks('open-tasks');

      await expect.element(page.getByText(/Great News/i)).toBeVisible();
      await expect
        .element(page.getByText(/Nothing Closed Yet/i))
        .not.toBeInTheDocument();
    });

    test('the tab header adds the All badge and the open tasks, not the closed ones', async () => {
      serveFeed([activityOf(1, ABOUT, ME)], [conversationOf(2, ABOUT, ME)], ME);
      await openTable({ tasks: [OPEN_TASK, RESOLVED_TASK] });
      await openFeedTab();
      await openTasksPanel();

      await expect.element(tasksBadge()).toHaveTextContent(/^1$/);
      await expect.element(allBadge()).toHaveTextContent(/^2$/);
      await expect.element(headerCount()).toHaveTextContent(/^3$/);
    });

    test('Mentions lists only the conversations mentioning the viewer, also after a reload', async () => {
      const feed = serveFeed(
        [],
        [
          conversationOf(1, ABOUT, ME, {
            message: 'A conversation nobody is mentioned in',
          }),
          conversationOf(2, ABOUT, ME, {
            message: `Please take a look <#E::user::${ME.name}>`,
          }),
        ],
        ME
      );
      const { entity } = await openTable({ tasks: [OPEN_TASK] });
      await openFeedTab();
      await openTasksPanel();
      const mentionCards = () =>
        centerList().getByTestId('feed-card-v2-sidebar');

      await expect.element(page.getByTestId('task-feed-card')).toBeVisible();

      await userEvent.click(page.getByTestId('mentions-toggle'));

      await expect.element(mentionCards()).toBeVisible();

      expect(mentionCards().elements()).toHaveLength(1);
      expect(page.getByTestId('task-feed-card').elements()).toEqual([]);
      expect(
        page.getByTestId('no-data-placeholder-container').elements()
      ).toEqual([]);
      expect(feed.conversationReads.at(-1)?.get('filterType')).toBe('MENTIONS');

      await userEvent.click(page.getByTestId('my-tasks-toggle'));

      await expect.element(page.getByTestId('task-feed-card')).toBeVisible();

      await userEvent.click(page.getByTestId('mentions-toggle'));

      await expect.element(mentionCards()).toBeVisible();

      // Landing on the Mentions URL directly used to show the empty message.
      await entity.reload();

      await expect.element(mentionCards()).toBeVisible();

      expect(mentionCards().elements()).toHaveLength(1);
    });

    test('the right panel drops the All selection on Tasks and on Mentions', async () => {
      const message = 'Selected on All';
      serveFeed([], [conversationOf(1, ABOUT, ME, { message })], ME);
      await openTable();
      await openFeedTab();

      await expect.element(rightPanel()).toHaveTextContent(message);

      await userEvent.click(page.getByTestId('activity-feed-left-panel-tasks'));

      await expect.element(centerList().getByText('Great News')).toBeVisible();
      await expect.element(rightPanel()).not.toBeInTheDocument();

      await userEvent.click(page.getByTestId('mentions-toggle'));

      await expect
        .element(
          centerList().getByText(/no mentions in any activities just yet/)
        )
        .toBeVisible();
      await expect.element(rightPanel()).not.toBeInTheDocument();
    });

    test('Tasks shows its open task instead of the All selection, also on a second visit', async () => {
      const message = 'Selected on All';
      serveFeed([], [conversationOf(1, ABOUT, ME, { message })], ME);
      await openTable({ tasks: [OPEN_TASK] });
      await openFeedTab();

      await expect.element(rightPanel()).toHaveTextContent(message);

      // The second visit meets the cached list, whose auto-select must stick.
      for (let visit = 1; visit <= 2; visit++) {
        await userEvent.click(leftTab('tasks'));

        await expect.element(taskPanel()).toBeVisible();
        await expect.element(rightPanel()).not.toBeInTheDocument();

        await userEvent.click(leftTab('all'));

        await expect.element(rightPanel()).toHaveTextContent(message);
      }
    });

    test('an empty Mentions list hides the right panel, also on a second visit', async () => {
      serveFeed([], [], ME);
      await openTable({ tasks: [OPEN_TASK] });
      await openFeedTab();
      await openTasksPanel();

      // The second visit meets the cached empty list, whose resize must stick.
      for (let visit = 1; visit <= 2; visit++) {
        await expect.element(taskPanel()).toBeVisible();
        await expect.element(rightContainer()).not.toHaveClass('hide-panel');

        await userEvent.click(page.getByTestId('mentions-toggle'));

        await expect
          .element(
            centerList().getByText(/no mentions in any activities just yet/)
          )
          .toBeVisible();
        await expect.element(rightContainer()).toHaveClass('hide-panel');

        await userEvent.click(page.getByTestId('my-tasks-toggle'));
      }
    });

    test('All lists the asset’s change events, read from its activity', async () => {
      const seeded = activityOf(1, ABOUT, ME, {
        summary: 'Activity stream seeded event',
        newValue: 'Activity stream seeded event',
      });
      const feed = serveFeed([seeded], [], ME);
      await openTable();

      await expect.element(headerCount()).toHaveTextContent(/^1$/);

      await openFeedTab();

      await expect
        .element(feedList().filter({ hasText: seeded.summary ?? '' }))
        .toBeVisible();
      await expect
        .element(leftPanel().getByRole('button', { name: /^All/ }))
        .toBeVisible();
      await expect
        .element(leftPanel().getByRole('button', { name: /tasks/i }))
        .toBeVisible();

      expect(
        feed.activityReads.some((query) => query.get('limit') !== '0')
      ).toBe(true);
    });

    test('a conversation on a column is listed under the table, naming the column and field', async () => {
      const column = 'order_col_001';
      const thread = conversationOf(1, ABOUT, ME, {
        message: 'column thread',
        about: `<#E::table::${ABOUT.fullyQualifiedName}::columns::${column}::description>`,
      });
      serveFeed([], [thread], ME);
      await openTable();
      await openFeedTab();
      const card = page.getByCSS(
        `#feedData [data-conversation-id="${thread.id}"]`
      );

      await expect.element(card).toHaveTextContent(/column thread/);
      await expect
        .element(card.getByTestId('feed-field-path-column'))
        .toHaveTextContent(column);
      await expect
        .element(card.getByTestId('feed-field-path-field'))
        .toHaveTextContent('Description');
    });

    test('the Inbox names the column and field of a conversation on a column', async () => {
      const column = 'order_col_001';
      const message = `<#E::user::${ME.name}|[@${ME.name}](/users/${ME.name})> column thread`;
      const thread = conversationOf(1, ABOUT, ME, {
        message,
        about: `<#E::table::${ABOUT.fullyQualifiedName}::columns::${column}::description>`,
      });
      serveFeed([], [thread], ME);
      serveTasks([]);
      // No change events anywhere: the Inbox lists only the conversation.
      worker.use(
        http.get('/api/v1/activity', () => HttpResponse.json(EMPTY_LIST)),
        http.get('/api/v1/activity/:scope', () => HttpResponse.json(EMPTY_LIST))
      );
      await renderAiApp('/inbox/activity', ADMIN.user);
      const toolbar = page.getByTestId('activity-toolbar');

      await expect.element(toolbar, { timeout: scaled(60_000) }).toBeVisible();

      await userEvent.click(toolbar.getByRole('tab', { name: /Mentions/ }));
      const card = page
        .getByTestId('activity-feed-item')
        .filter({ hasText: 'column thread' });

      await expect
        .element(card.getByRole('link', { name: column, exact: true }))
        .toBeVisible();
      await expect
        .element(card.getByTestId('feed-field-path-field'))
        .toHaveTextContent('Description');
    });
  }
);
