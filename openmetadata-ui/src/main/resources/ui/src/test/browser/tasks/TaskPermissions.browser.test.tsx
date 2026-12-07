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
 * Who sees a task's actions on an asset's Tasks tab: the assignee, an admin
 * and a member of an assignee team may approve or reject; anyone else may not,
 * and only the filer may close. That the server enforces the same rules is
 * TaskResourceIT's job (assignee/team/admin resolve, filer close, others 403).
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { TaskStatus } from '../../../generated/entity/tasks/task';
import { ADMIN } from '../fixtures/personas';
import { networkIdle } from '../network';
import { suiteTimeout } from '../timeouts';
import { taskOf } from './taskServer';
import {
  ABOUT,
  commentOnTask,
  openTask,
  openTasksTab,
  personaOf,
  plain,
  refOf,
  taskCard,
  taskPanel,
} from './tasksTab';

const OWNER = personaOf('pw_task_owner', 1);
const OUTSIDER = personaOf('pw_task_outsider', 2);
const TEAM = {
  id: '0a8f0c1e-0000-4000-8000-0000000002f1',
  type: 'team',
  name: 'pw_task_team',
  fullyQualifiedName: 'pw_task_team',
};
const MEMBER = personaOf('pw_task_member', 3, [TEAM]);

const assignedTo = (assignees = [refOf(OWNER)]) =>
  taskOf(1, ABOUT, { assignees });

const actions = (task = assignedTo()) => ({
  approve: taskCard(task).getByTestId('approve-button'),
  reject: taskCard(task).getByTestId('reject-button'),
});

describe('Task actions on an asset’s Tasks tab', suiteTimeout(150_000), () => {
  test.each([
    ['the assignee', OWNER, [refOf(OWNER)]],
    ['an admin', ADMIN, [refOf(OWNER)]],
    ['a member of the assigned team', MEMBER, [TEAM]],
  ])('%s sees approve and reject', async (_, persona, assignees) => {
    const task = assignedTo(assignees);
    await openTasksTab(persona, [task], [refOf(OWNER)]);

    await expect.element(actions(task).approve).toBeVisible();
    await expect.element(actions(task).reject).toBeVisible();
  });

  test.each([
    ['a user neither assigned nor owning the asset', OUTSIDER, [refOf(OWNER)]],
    ['a user outside the assigned team', OUTSIDER, [TEAM]],
  ])('%s sees neither', async (_, persona, assignees) => {
    const task = assignedTo(assignees);
    await openTasksTab(persona, [task], [refOf(OWNER)]);

    await expect.element(taskCard(task)).toBeVisible();
    await expect.element(actions(task).approve).not.toBeInTheDocument();
    await expect.element(actions(task).reject).not.toBeInTheDocument();
  });

  test('approving sends the suggested description and closes the task', async () => {
    const task = assignedTo();
    const server = await openTasksTab(OWNER, [task], [refOf(OWNER)]);

    await userEvent.click(actions(task).approve);

    await expect.poll(() => server.resolved).toHaveLength(1);

    expect(server.resolved[0]).toEqual({
      id: task.id,
      body: expect.objectContaining({ resolutionType: 'Approved' }),
    });
    await expect
      .poll(() => server.current(task.id).status)
      .toBe(TaskStatus.Approved);
  });

  test('the filer closes their own task from the panel once they have commented', async () => {
    const filed = taskOf(1, ABOUT, {
      createdBy: refOf(OUTSIDER),
      assignees: [refOf(OWNER)],
    });
    const server = await openTasksTab(OUTSIDER, [filed], [refOf(OWNER)]);
    await openTask(filed);
    await commentOnTask(server, 'No longer needed');

    await userEvent.click(taskPanel().getByTestId('close-button'));

    await expect.poll(() => server.closed).toHaveLength(1);

    expect(server.closed[0].id).toBe(filed.id);
    expect(plain(server.closed[0].comment)).toContain('No longer needed');
    await expect
      .poll(() => server.current(filed.id).status)
      .toBe(TaskStatus.Cancelled);
  });

  test('closing without a comment asks for one and leaves the task open', async () => {
    const filed = taskOf(1, ABOUT, {
      createdBy: refOf(OUTSIDER),
      assignees: [refOf(OWNER)],
    });
    const server = await openTasksTab(OUTSIDER, [filed], [refOf(OWNER)]);
    await openTask(filed);

    await userEvent.click(taskPanel().getByTestId('close-button'));

    await expect
      .element(page.getByText(/cannot be closed without a comment/i))
      .toBeVisible();

    await networkIdle();

    expect(server.closed).toEqual([]);
    expect(server.current(filed.id).status).toBe(TaskStatus.Open);
  });

  test('someone who neither filed nor is assigned the task cannot close it', async () => {
    const filed = taskOf(1, ABOUT, { assignees: [refOf(OWNER)] });
    await openTasksTab(OUTSIDER, [filed], [refOf(OWNER)]);
    await openTask(filed);

    // The comment box renders once the panel holds the open task.
    await expect
      .element(taskPanel().getByTestId('comments-input-field'))
      .toBeVisible();
    await expect
      .element(taskPanel().getByTestId('close-button'))
      .not.toBeInTheDocument();
    await expect
      .element(taskPanel().getByTestId('add-close-task-dropdown'))
      .not.toBeInTheDocument();
  });
});
