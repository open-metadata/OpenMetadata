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
import { ReactNode } from 'react';
import { expect } from 'vitest';
import { Locator, page, userEvent } from 'vitest/browser';
import { Task } from '../../../generated/entity/tasks/task';
import { EntityReference } from '../../../generated/type/entityReference';
import { queryClient } from '../../../queryClient';
import {
  entityConfig,
  EntityLike,
  EntityPage,
  mountEntityPage,
} from '../entity-matrix/entityMatrix';
// Registers the `getByCSS` locator.
import '../entity-matrix/entityMatrix';
import { ADMIN, Persona } from '../fixtures/personas';
import { networkIdle } from '../network';
import { serveTasks, TaskServer, userRef } from '../tasks/taskServer';
import { scaled } from '../timeouts';

const TABLE = entityConfig('Table');

/** The cards of the feed list (not the right panel's copy of the selected one). */
export const feedList = () =>
  page.getByCSS('#feedData [data-testid="message-container"]');

export const leftPanel = () => page.getByTestId('global-setting-left-panel');

/**
 * Mounts the table page (the one `tasksTab.ABOUT` names) as `persona`, with
 * `owners` on it and `tasks` about it.
 */
export const openTable = async ({
  tasks = [],
  persona = ADMIN,
  owners = [],
  router,
  description,
}: {
  tasks?: Task[];
  persona?: Persona;
  owners?: EntityReference[];
  /** The router to mount instead of the app's, e.g. with the navbar above it. */
  router?: ReactNode;
  description?: string;
} = {}): Promise<{ tasks: TaskServer; entity: EntityPage }> => {
  queryClient.clear();
  const taskServer = serveTasks(
    tasks,
    userRef({ id: persona.user.id, name: persona.user.name })
  );
  let mounted = false;
  const entity = await mountEntityPage(
    {
      ...TABLE,
      // A reload reopens wherever the user had navigated, as a browser's does.
      get url() {
        return mounted
          ? `${globalThis.location.pathname}${globalThis.location.search}`
          : TABLE.url;
      },
      make: () =>
        ({
          ...TABLE.make(),
          owners,
          ...(description && { description }),
        } as EntityLike),
    },
    persona,
    { router }
  );
  mounted = true;

  return { tasks: taskServer, entity };
};

/** Opens Activity Feeds & Tasks and waits for its first lists to land. */
export const openFeedTab = async () => {
  await userEvent.click(page.getByTestId('activity_feed'));

  await expect.element(leftPanel(), { timeout: scaled(30_000) }).toBeVisible();

  await networkIdle();
};

/** Switches the left panel to Tasks. */
export const openTasksPanel = async () => {
  await userEvent.click(leftPanel().getByRole('button', { name: /tasks/i }));
  await networkIdle();
};

/**
 * Waits for a react-aria popover, menu, dialog or drawer to finish animating
 * in: a click made while it is still entering is dropped.
 */
export const settled = () =>
  expect.poll(() => document.querySelector('[data-entering]')).toBeNull();

/** Picks `reaction` (e.g. `thumbsUp`) from the open reactions popover. */
/**
 * The reaction chip for a g-emoji `alias`. On Linux g-emoji swaps the emoji
 * character for an <img>, so the chip's text and name hold no emoji there.
 */
export const reactionChip = (scope: Locator, alias: string) =>
  scope
    .getByTestId('emoji-button')
    .filter({ has: page.getByCSS(`g-emoji[alias="${alias}"]`) });

export const pickReaction = async (reaction: string) => {
  const popover = page.getByTestId('feed-reactions-popover');

  await expect.element(popover).toBeVisible();
  // react-aria drops a click made while the popover is still animating in.
  await expect.poll(() => document.querySelector('[data-entering]')).toBeNull();

  await userEvent.click(
    popover.getByCSS(
      `[data-testid="reaction-button"][aria-label="${reaction}"]`
    )
  );
};
