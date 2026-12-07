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
 * playwright/e2e/Features/LandingPageWidgets/LandingPageMyTasks.spec.ts: the
 * home page's My Tasks card lists the viewer's open tasks, counts them from
 * the server's total, opens one and rejects a selected approval.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { EntityType } from '../../../enums/entity.enum';
import {
  TaskCategory,
  TaskStatus,
  TaskType,
} from '../../../generated/entity/tasks/task';
import { getEntityTasksPath } from '../../../utils/TaskNavigationUtils';
import { uid } from '../fixtures/entities';
import { ADMIN_USER } from '../fixtures/user';
import {
  openLandingPage,
  serveLandingPage,
  widgetCell,
} from '../landing-page/landingPage';
import { EMPTY_LIST, worker } from '../msw';
import { currentUrl } from '../renderWithApp';
import { suiteTimeout } from '../timeouts';
import { serveTasks, tableRef, taskOf, userRef } from './taskServer';

const MY_TASKS = 'KnowledgePanel.MyTask';

/** A generic approval assigned to the viewer, about no asset. */
const approval = (i: number) =>
  taskOf(i, undefined as never, {
    about: undefined,
    category: TaskCategory.Approval,
    type: TaskType.RequestApproval,
    assignees: [userRef(ADMIN_USER)],
    createdBy: userRef({
      id: '0a8f0c1e-0000-4000-8000-0000000003a1',
      name: 'pw_requester',
    }),
    payload: undefined,
  });

const openMyTasks = async (tasks = [approval(1)]) => {
  serveLandingPage();
  const server = serveTasks(tasks);
  // The landing page reads the signed-in user by name; serveTasks answers
  // every name with a stand-in profile.
  worker.use(
    http.get('/api/v1/users/name/:name', () => HttpResponse.json(ADMIN_USER)),
    // Read by the viewer's profile, where the card's links lead.
    http.get('/api/v1/personas', () => HttpResponse.json(EMPTY_LIST))
  );
  await openLandingPage();
  const widget = widgetCell(MY_TASKS);

  await expect
    .element(widget.getByTestId(`my-task-row-${tasks[0].id}`))
    .toBeVisible();

  return { server, widget };
};

describe('Landing page My Tasks', suiteTimeout(150_000), () => {
  test('lists the viewer’s task and counts the open total from the server', async () => {
    serveLandingPage();
    const task = approval(1);
    worker.use(
      http.get('/api/v1/users/name/:name', () => HttpResponse.json(ADMIN_USER)),
      // One task loaded of 42 open: the All chip shows the server's total.
      http.get('/api/v1/tasks/assigned', () =>
        HttpResponse.json({ data: [task], paging: { total: 42 } })
      )
    );
    await openLandingPage();
    const widget = widgetCell(MY_TASKS);

    await expect
      .element(widget.getByTestId(`my-task-row-${task.id}`))
      .toBeVisible();
    await expect
      .element(widget.getByTestId('my-tasks-filter-all-count'))
      .toHaveTextContent(/^42$/);
    await expect
      .element(widget.getByTestId('my-tasks-filter-approvals-count'))
      .toHaveTextContent(/^1$/);
  });

  test('asks the server for the viewer’s open tasks', async () => {
    const { server } = await openMyTasks();

    expect(
      server.lists.some((query) => query.get('statusGroup') === 'open')
    ).toBe(true);
  });

  test('rejects a selected approval from the selection bar', async () => {
    const task = approval(1);
    const { server, widget } = await openMyTasks([task]);
    const row = widget.getByTestId(`my-task-row-${task.id}`);

    await userEvent.click(row.getByTestId(`my-task-select-${task.id}`));
    const bar = widget.getByTestId('my-tasks-selection-bar');

    await expect
      .element(bar.getByTestId('my-tasks-bulk-reject'))
      .toHaveTextContent('Reject');

    await userEvent.click(bar.getByTestId('my-tasks-bulk-reject'));

    await expect.poll(() => server.resolved).toHaveLength(1);

    expect(server.resolved[0]).toMatchObject({
      id: task.id,
      body: { resolutionType: 'Rejected' },
    });
    expect(server.current(task.id).status).toBe(TaskStatus.Rejected);
    await expect.element(row).not.toBeInTheDocument();
    await expect.element(bar).not.toBeInTheDocument();
  });

  test('a task about no asset opens the viewer’s task list', async () => {
    const task = approval(1);
    const { widget } = await openMyTasks([task]);

    await userEvent.click(
      widget.getByTestId(`my-task-row-${task.id}`).getByTestId('my-task-title')
    );

    await expect
      .poll(() => currentUrl().split('?')[0])
      .toBe(`/users/${ADMIN_USER.name}/task`);
    // The task list opens with this task's detail, headed by its number.
    await expect
      .element(page.getByText('#1', { exact: true }).first())
      .toBeVisible();
  });

  test('a task about a table links to that table’s Tasks tab, not to the task id', async () => {
    const fqn = 'sample_data.ecommerce_db.shopify.orders';
    const task = taskOf(2, tableRef(fqn, uid('7d3e4f5e', 1)), {
      assignees: [userRef(ADMIN_USER)],
    });
    const { widget } = await openMyTasks([task]);

    const link = widget
      .getByTestId(`my-task-row-${task.id}`)
      .getByRole('link')
      .first();

    await expect
      .element(link)
      .toHaveAttribute('href', getEntityTasksPath(EntityType.TABLE, fqn));
  });

  test('the footer sends the viewer to their tasks', async () => {
    const { widget } = await openMyTasks();

    await userEvent.click(widget.getByTestId('topic-action-myTasks'));

    await expect
      .poll(() => currentUrl().split('?')[0])
      .toBe(`/users/${ADMIN_USER.name}/task`);
  });
});
