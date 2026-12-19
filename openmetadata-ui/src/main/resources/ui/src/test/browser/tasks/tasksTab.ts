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
import { ToastProvider } from '@openmetadata/ui-core-components';
import { createElement, Fragment, ReactNode } from 'react';
import { expect } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { TableProfile } from '../../../generated/entity/data/table';
import { Task } from '../../../generated/entity/tasks/task';
import { EntityReference } from '../../../generated/type/entityReference';
import { queryClient } from '../../../queryClient';
import { getTaskDisplayId } from '../../../utils/TaskNavigationUtils';
import {
  entityConfig,
  EntityLike,
  mountEntityPage,
} from '../entity-matrix/entityMatrix';
import { serveTableProfile } from '../fixtures/dataQuality';
import { DATA_CONSUMER, Persona } from '../fixtures/personas';
import { makeTable } from '../fixtures/table';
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
export const ABOUT_PROFILE: TableProfile = {
  rowCount: 120,
  timestamp: Date.now(),
};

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
  owners: EntityReference[] = [],
  /** The router to mount instead of the app's, e.g. with the navbar above it. */
  router?: ReactNode
): Promise<TaskServer> => {
  queryClient.clear();
  const tasksServer = serveTasks(tasks, refOf(persona));
  serveTableProfile(makeTable({ profile: ABOUT_PROFILE }));
  await mountEntityPage(
    { ...TABLE, make: () => ({ ...base, owners } as EntityLike) },
    persona,
    // The app's toast host, for the panel's success and error messages.
    {
      router,
      wrap: (app) =>
        createElement(Fragment, null, createElement(ToastProvider), app),
    }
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
  page.getByTestId('task-feed-card').filter({
    has: page.getByText(`#${getTaskDisplayId(task.taskId)}`, { exact: true }),
  });

/** Opens `task` in the side panel. */
export const openTask = async (task: Task) => {
  await userEvent.click(taskCard(task));

  await expect.element(page.getByCSS('#task-panel')).toBeVisible();
  await networkIdle();
};

/** `text` with the editor's non-breaking spaces as plain ones. */
export const plain = (text?: string | null) =>
  (text ?? '').replace(/\u00a0/g, ' ');

/** The side panel `openTask` opens. */
export const taskPanel = () => page.getByCSS('#task-panel');

/** The panel's comment editor, opened from its placeholder input. */
export const openCommentEditor = async () => {
  await userEvent.click(taskPanel().getByTestId('comments-input-field'));
  const editor = taskPanel()
    .getByTestId('editor-wrapper')
    .getByCSS('.ql-editor');
  await expect.element(editor).toBeVisible();
  await userEvent.click(editor);

  return editor;
};

/** Posts `message` from the open panel and waits for the server to store it. */
export const commentOnTask = async (server: TaskServer, message: string) => {
  const posted = server.comments.length;
  await openCommentEditor();
  await userEvent.keyboard(message);
  await userEvent.click(taskPanel().getByTestId('send-button'));

  await expect.poll(() => server.comments.length).toBe(posted + 1);
  expect(plain(server.comments.at(-1)?.message)).toContain(message);
};

/** The comment card in the open panel that shows `text`. */
export const commentCard = (text: string) =>
  taskPanel().getByTestId('feed-reply-card').filter({ hasText: text });
