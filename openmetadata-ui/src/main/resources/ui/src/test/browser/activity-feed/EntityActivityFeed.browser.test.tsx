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
 * playwright/e2e/Features/Tasks/ActivityFeed.spec.ts (entity page) and
 * TaskDashboardEntity.spec.ts' UI flow: an asset's Activity Feeds & Tasks tab
 * — its badge, the All panel's change events, the Tasks panel's cards and
 * count, the open/closed filter and the Mentions view, each asking the server
 * for its own list. That PATCHing an asset records an activity event is
 * ActivityEventIT's job.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  ActivityEvent,
  ActivityEventType,
} from '../../../generated/entity/activity/activityEvent';
import { TaskType } from '../../../generated/entity/tasks/task';
import {
  entityConfig,
  EntityLike,
  mountEntityPage,
} from '../entity-matrix/entityMatrix';
import { uid } from '../fixtures/entities';
import { ADMIN } from '../fixtures/personas';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { serveTasks, taskOf, userRef } from '../tasks/taskServer';
import { ABOUT } from '../tasks/tasksTab';
import { scaled, suiteTimeout } from '../timeouts';

const TABLE = entityConfig('Table');
const ABOUT_LINK = `<#E::table::${ABOUT.fullyQualifiedName}>`;

const event = (i: number, summary: string): ActivityEvent => ({
  id: uid('ac71e7e0', i),
  eventType: ActivityEventType.DescriptionUpdated,
  entity: ABOUT,
  about: ABOUT_LINK,
  actor: userRef(ADMIN.user),
  fieldName: 'description',
  summary,
  newValue: summary,
  timestamp: Date.UTC(2026, 0, i),
});

/** The activity and conversation reads, answered and recorded. */
const serveActivity = (events: ActivityEvent[]) => {
  const reads = { activity: [] as URL[], conversations: [] as URL[] };
  worker.use(
    http.get('/api/v1/activity/:id/replies', () =>
      HttpResponse.json({ data: [], paging: { total: 0 } })
    ),
    http.get('/api/v1/activity/*', ({ request }) => {
      reads.activity.push(new URL(request.url));

      return HttpResponse.json({
        data: events,
        paging: { total: events.length },
      });
    }),
    http.get('/api/v1/conversations', ({ request }) => {
      reads.conversations.push(new URL(request.url));

      return HttpResponse.json({ data: [], paging: { total: 0 } });
    })
  );

  return reads;
};

const TASKS = [
  taskOf(1, ABOUT, { type: TaskType.DescriptionUpdate }),
  taskOf(2, ABOUT, { type: TaskType.TagUpdate }),
];
const SEEDED = event(1, 'Entity count seeded event');

const openTable = async () => {
  const tasks = serveTasks(TASKS);
  const reads = serveActivity([SEEDED]);
  const entity = await mountEntityPage(TABLE, ADMIN);

  return { tasks, reads, entity };
};

// By the card's accessible name, which leads with the task number: a
// substring filter on the number also matches dates like "11 months ago".
const cardOf = (n: number) =>
  page
    .getByTestId('task-feed-card')
    .and(page.getByLabelText(new RegExp(`^#${n} `)));

const leftPanel = () => page.getByTestId('global-setting-left-panel');
const openFeed = async () => {
  await userEvent.click(page.getByTestId('activity_feed'));

  await expect.element(leftPanel(), { timeout: scaled(30_000) }).toBeVisible();

  await networkIdle();
};

describe('An asset’s Activity Feeds & Tasks tab', suiteTimeout(150_000), () => {
  test('the badge totals activity and tasks', async () => {
    await openTable();

    await expect
      .element(
        page
          .getByRole('tab', { name: /activity feeds & tasks/i })
          .getByTestId('count')
      )
      .toHaveTextContent(/^3$/);
  });

  test('All lists the change events; Tasks lists the tasks and their count', async () => {
    await openTable();
    await openFeed();

    await expect
      .element(
        page
          .getByCSS('#feedData [data-testid="message-container"]')
          .filter({ hasText: SEEDED.summary })
      )
      .toBeVisible();

    await userEvent.click(leftPanel().getByRole('button', { name: /tasks/i }));

    await expect
      .element(
        page.getByTestId('left-panel-task-count').getByTestId('filter-count')
      )
      .toHaveTextContent(/^2$/);
    await expect.element(cardOf(1)).toBeVisible();
    await expect.element(cardOf(2)).toBeVisible();
    expect(page.getByTestId('task-feed-card').elements()).toHaveLength(2);
  });

  test('the task filter asks for open and closed tasks; Mentions asks for mentions', async () => {
    const { tasks, reads } = await openTable();
    await openFeed();
    await userEvent.click(leftPanel().getByRole('button', { name: /tasks/i }));
    const filter = page.getByTestId('user-profile-page-task-filter-icon');

    await expect.element(filter).toBeVisible();

    await userEvent.click(filter);
    await userEvent.click(page.getByTestId('closed-tasks'));

    await expect
      .poll(() => tasks.lists.at(-1)?.get('statusGroup'))
      .toBe('closed');

    await userEvent.click(filter);
    await userEvent.click(page.getByTestId('open-tasks'));

    await expect
      .poll(() => tasks.lists.at(-1)?.get('statusGroup'))
      .toBe('open');

    await userEvent.click(page.getByTestId('mentions-toggle'));

    await expect
      .poll(() =>
        reads.conversations.map((url) => url.searchParams.get('filterType'))
      )
      .toContain('MENTIONS');
  });

  test('a task filed while the page was open is listed after a reload', async () => {
    const { entity } = await openTable();
    await openFeed();
    await userEvent.click(leftPanel().getByRole('button', { name: /tasks/i }));

    await expect.element(cardOf(2)).toBeVisible();

    await fetch('/api/v1/tasks', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        name: 'Filed elsewhere',
        about: ABOUT_LINK,
        type: TaskType.DescriptionUpdate,
        category: 'MetadataUpdate',
        assignees: [ADMIN.user.name],
      }),
    });
    await entity.reload();
    await openFeed();
    await userEvent.click(leftPanel().getByRole('button', { name: /tasks/i }));

    await expect.element(cardOf(3)).toBeVisible();
    await expect
      .element(
        page.getByTestId('left-panel-task-count').getByTestId('filter-count')
      )
      .toHaveTextContent(/^3$/);
  });

  test('a dashboard’s Tasks panel lists the task filed about it', async () => {
    const DASHBOARD = entityConfig('Dashboard');
    const dashboard = DASHBOARD.make() as EntityLike & {
      fullyQualifiedName?: string;
    };
    const task = taskOf(1, {
      id: dashboard.id,
      type: 'dashboard',
      name: dashboard.name,
      fullyQualifiedName: dashboard.fullyQualifiedName,
    });
    const tasks = serveTasks([task]);
    serveActivity([]);
    await mountEntityPage(DASHBOARD, ADMIN);
    await openFeed();
    await userEvent.click(leftPanel().getByRole('button', { name: /tasks/i }));

    await expect.element(cardOf(1)).toBeVisible();
    expect(tasks.lists.at(-1)?.get('aboutEntity')).toBe(
      dashboard.fullyQualifiedName
    );
  });
});
