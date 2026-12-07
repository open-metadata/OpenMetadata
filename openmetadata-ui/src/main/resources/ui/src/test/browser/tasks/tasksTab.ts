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
import { expect } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Task } from '../../../generated/entity/tasks/task';
import { EntityReference } from '../../../generated/type/entityReference';
import { queryClient } from '../../../queryClient';
import { getTaskDisplayId } from '../../../utils/TaskNavigationUtils';
import {
  entityConfig,
  EntityLike,
  mountEntityPage,
} from '../entity-matrix/entityMatrix';
import { DATA_CONSUMER, Persona } from '../fixtures/personas';
// Registers the `getByCSS` locator.
import '../entity-matrix/entityMatrix';
import { networkIdle } from '../network';
import { scaled } from '../timeouts';
import { serveTasks, tableRef, TaskServer, userRef } from './taskServer';

const TABLE = entityConfig('Table');
const base = TABLE.make() as EntityLike & { fullyQualifiedName?: string };

/** The table every task here is about. */
export const ABOUT: EntityReference = tableRef(
  base.fullyQualifiedName ?? '',
  base.id
);

/** A non-admin user, under the DataConsumer role, by name. */
export const personaOf = (
  name: string,
  i: number,
  teams: EntityReference[] = []
): Persona => ({
  ...DATA_CONSUMER,
  // Only the owner rules apply: nothing beyond view on someone else's asset.
  allowed: [DATA_CONSUMER.allowed[0]],
  user: {
    ...DATA_CONSUMER.user,
    id: `0a8f0c1e-0000-4000-8000-0000000001${String(i).padStart(2, '0')}`,
    name,
    displayName: name,
    fullyQualifiedName: name,
    email: `${name}@open-metadata.org`,
    teams,
  },
});

export const refOf = (persona: Persona) =>
  userRef({ id: persona.user.id, name: persona.user.name });

/**
 * Mounts the table page as `persona`, with `owners` on the table and `tasks`
 * about it, and opens Activity Feeds & Tasks › Tasks.
 */
export const openTasksTab = async (
  persona: Persona,
  tasks: Task[],
  owners: EntityReference[] = []
): Promise<TaskServer> => {
  queryClient.clear();
  const tasksServer = serveTasks(tasks, refOf(persona));
  await mountEntityPage(
    { ...TABLE, make: () => ({ ...base, owners } as EntityLike) },
    persona
  );
  await userEvent.click(page.getByTestId('activity_feed'));
  const tasksButton = page
    .getByTestId('global-setting-left-panel')
    .getByRole('button', { name: /tasks/i });
  await expect.element(tasksButton, { timeout: scaled(30_000) }).toBeVisible();
  await userEvent.click(tasksButton);
  await networkIdle();

  return tasksServer;
};

/** The card of `task` in the list, found by its accessible name. */
export const taskCard = (task: Task) =>
  page
    .getByTestId('task-feed-card')
    .filter({ hasText: getTaskDisplayId(task.taskId) });

/** Opens `task` in the side panel. */
export const openTask = async (task: Task) => {
  await userEvent.click(taskCard(task));

  await expect.element(page.getByCSS('#task-panel')).toBeVisible();
  await networkIdle();
};
