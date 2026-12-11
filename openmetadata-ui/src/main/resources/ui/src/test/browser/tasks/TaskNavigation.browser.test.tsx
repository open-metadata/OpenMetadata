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
 * Getting to a task: an asset's Tasks tab lists and counts its tasks and
 * opens one in the panel; a task's links and the notification bell lead to
 * the asset's Tasks tab (never `/table/TASK-…`), and a notification clicked
 * while on that tab reloads its list.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import AuthenticatedAppRouter from '../../../components/AppRouter/AuthenticatedAppRouter';
import NavBar from '../../../components/NavBar/NavBar';
import { EntityType } from '../../../enums/entity.enum';
import { Task, TaskType } from '../../../generated/entity/tasks/task';
import {
  getEntityTasksPath,
  getTaskDisplayId,
} from '../../../utils/TaskNavigationUtils';
import { ADMIN, servePersona } from '../fixtures/personas';
import { ADMIN_USER } from '../fixtures/user';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { currentUrl, renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { taskOf, userRef } from './taskServer';
import {
  ABOUT,
  ABOUT_PROFILE,
  openTask,
  openTasksTab,
  taskCard,
  taskPanel,
} from './tasksTab';

const TASKS_TAB = getEntityTasksPath(
  EntityType.TABLE,
  ABOUT.fullyQualifiedName ?? ''
);

const assignedToMe = (i: number, type = TaskType.DescriptionUpdate) =>
  taskOf(i, ABOUT, { type, assignees: [userRef(ADMIN_USER)] });

const THREE = [
  assignedToMe(1),
  assignedToMe(2, TaskType.TagUpdate),
  assignedToMe(3),
];

/** The table page under the app's navbar, whose bell lists the viewer's tasks. */
const WITH_NAVBAR = (
  <>
    <NavBar />
    <AuthenticatedAppRouter />
  </>
);

const openTasksTabWithBell = (tasks: Task[]) => {
  worker.use(
    http.get('/api/v1/system/search/nlq', () => HttpResponse.json(false)),
    http.get('/api/v1/system/version', () =>
      HttpResponse.json({ version: '1.12.0' })
    )
  );

  return openTasksTab(ADMIN, tasks, [], WITH_NAVBAR);
};

const openBell = () => userEvent.click(page.getByTestId('task-notifications'));

const notification = (task: Task) =>
  page
    .getByCSS('li.notification-dropdown-list-btn')
    .filter({ hasText: `#${getTaskDisplayId(task.taskId)}` });

describe('Getting to a task', suiteTimeout(300_000), () => {
  test('an asset’s Tasks tab lists each of its open tasks', async () => {
    const server = await openTasksTab(ADMIN, THREE);

    for (const task of THREE) {
      await expect.element(taskCard(task)).toBeVisible();
    }

    expect(page.getByTestId('task-feed-card').elements()).toHaveLength(3);
    expect(
      server.lists.some(
        (q) =>
          q.get('aboutEntity') === ABOUT.fullyQualifiedName &&
          q.get('statusGroup') === 'open'
      )
    ).toBe(true);
  });

  test('the Tasks filter counts the asset’s open tasks', async () => {
    await openTasksTab(ADMIN, THREE);

    await expect
      .element(
        page
          .getByTestId('global-setting-left-panel')
          .getByRole('button', { name: /tasks/i })
      )
      .toHaveTextContent(/3/);
    await expect
      .element(page.getByRole('button', { name: /^Open \(3\)$/ }))
      .toBeVisible();
  });

  test('clicking a task card opens its detail in the panel', async () => {
    await openTasksTab(ADMIN, THREE);

    await openTask(THREE[1]);

    await expect
      .element(taskPanel().getByTestId('task-title'))
      .toHaveTextContent(/#2/);
  });

  test('a card’s task link stays on the asset’s Tasks tab', async () => {
    await openTasksTab(ADMIN, THREE);
    // Already on the Tasks tab: a link to `/table/TASK-…` would leave it.

    await userEvent.click(
      taskCard(THREE[0]).getByTestId('redirect-task-button-link')
    );

    await expect.poll(() => currentUrl().split('?')[0]).toBe(TASKS_TAB);

    expect(currentUrl()).not.toMatch(/\/table\/TASK-/);
  });

  test('a card’s task link opens its asset’s hover card with the asset’s profile', async () => {
    await openTasksTab(ADMIN, THREE);

    await userEvent.hover(
      taskCard(THREE[0]).getByTestId('redirect-task-button-link')
    );

    await expect
      .element(page.getByTestId('context-card'), { timeout: scaled(5_000) })
      .toHaveTextContent(String(ABOUT_PROFILE.rowCount));
  });

  test('the bell lists the viewer’s open tasks and leads to the asset’s Tasks tab', async () => {
    const task = assignedToMe(1);
    const server = await openTasksTabWithBell([task]);
    await userEvent.click(page.getByTestId('schema'));

    await expect.poll(() => currentUrl().split('?')[0]).not.toBe(TASKS_TAB);

    const asked = server.lists.length;

    await openBell();

    await expect.element(notification(task)).toBeVisible();

    expect(
      server.lists.slice(asked).some((q) => q.get('status') === 'Open')
    ).toBe(true);

    await userEvent.click(notification(task).getByRole('link').first());

    await expect.poll(() => currentUrl().split('?')[0]).toBe(TASKS_TAB);
  });

  test('a notification clicked on the asset’s Tasks tab reloads its list', async () => {
    const server = await openTasksTabWithBell([assignedToMe(1)]);

    await expect.element(taskCard(assignedToMe(1))).toBeVisible();

    const filed = assignedToMe(2);
    server.add(filed);
    await networkIdle();
    const before = server.lists.length;

    await openBell();
    await userEvent.click(notification(filed).getByRole('link').first());

    await expect.element(taskCard(filed)).toBeVisible();

    expect(
      server.lists
        .slice(before)
        .some((q) => q.get('aboutEntity') === ABOUT.fullyQualifiedName)
    ).toBe(true);
  });

  test('/table/TASK-00001 is a table that does not exist, not a task', async () => {
    const asked: string[] = [];
    servePersona(ADMIN);
    worker.use(
      http.get('/api/v1/tables/name/:fqn', ({ params }) => {
        asked.push(String(params.fqn));

        return HttpResponse.json(
          { code: 404, message: `table instance for ${params.fqn} not found` },
          { status: 404 }
        );
      })
    );
    await renderApp('/table/TASK-00001');

    await expect
      .element(page.getByText('No data available.', { exact: true }), {
        timeout: scaled(60_000),
      })
      .toBeVisible();

    expect(asked).toContain('TASK-00001');
  });
});
