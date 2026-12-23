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
 * playwright/e2e/Features/Tasks/TaskCreation.spec.ts: from a table's page, a
 * user requests or suggests a description or tags. The form names the task,
 * assigns the table's owners (or whoever the user picks), refuses to file
 * without an assignee and files the task from a drawer that closes on the
 * table's page. What the server stores is TaskResourceIT's job.
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { EntityTabs } from '../../../enums/entity.enum';
import { CreateTask, TaskType } from '../../../generated/api/tasks/createTask';
import { EntityReference } from '../../../generated/type/entityReference';
import {
  entityConfig,
  EntityLike,
  mountEntityPage,
  searchLanded,
  sentSearches,
  setSelected,
  USERS,
} from '../entity-matrix/entityMatrix';
import { ADMIN } from '../fixtures/personas';
import { networkIdle } from '../network';
import { scaled, suiteTimeout } from '../timeouts';
import { serveTasks, TaskServer, userRef } from './taskServer';

const TABLE = entityConfig('Table');
const base = TABLE.make() as EntityLike & { fullyQualifiedName?: string };
const OWNER = USERS[0];
const ABOUT = `<#E::table::${base.fullyQualifiedName}>`;

const openTable = async (owners: EntityReference[]): Promise<TaskServer> => {
  const server = serveTasks([]);
  await mountEntityPage(
    { ...TABLE, make: () => ({ ...base, owners } as EntityLike) },
    ADMIN
  );

  return server;
};

const drawer = () => page.getByTestId('task-request-drawer');

const openDrawer = async (trigger = 'request-description') => {
  await userEvent.click(page.getByTestId(trigger).first());

  await expect
    .element(drawer().getByTestId('task-preview-name'), {
      timeout: scaled(30_000),
    })
    .toBeVisible();

  await networkIdle();
};

const feedTabCount = () =>
  page.getByTestId(EntityTabs.ACTIVITY_FEED).getByTestId('count');

const descriptionEditor = () =>
  drawer().getByCSS('.om-block-editor[contenteditable="true"]');

const writeDescription = async (text: string) => {
  await userEvent.click(descriptionEditor());
  await userEvent.keyboard('{ControlOrMeta>}a{/ControlOrMeta}');
  await userEvent.keyboard(text);
};

/** The one task filed from the drawer, once the drawer has closed. */
const filedFromDrawer = async (server: TaskServer): Promise<CreateTask> => {
  await userEvent.click(page.getByTestId('submit-task-request'));

  await expect.poll(() => server.created).toHaveLength(1);

  await expect.element(drawer()).not.toBeInTheDocument();

  return server.created[0];
};

const tagsPicker = () =>
  drawer().getByTestId('task-tags-picker').getByRole('combobox');

describe('Task creation from a table', suiteTimeout(150_000), () => {
  test('requesting a description assigns the owner and counts the new task', async () => {
    const server = await openTable([userRef(OWNER)]);

    await expect.element(feedTabCount()).toHaveTextContent('0');

    await openDrawer();

    await expect
      .element(page.getByTestId('task-preview-name'))
      .toHaveTextContent(`Request description for table ${base.name}`);
    await expect
      .element(page.getByTestId('select-assignee'))
      .toHaveTextContent(new RegExp(OWNER.displayName ?? OWNER.name));

    const task = await filedFromDrawer(server);

    expect(task).toEqual(
      expect.objectContaining({
        type: TaskType.DescriptionUpdate,
        about: ABOUT,
        assignees: [OWNER.name],
        payload: expect.objectContaining({ fieldPath: 'description' }),
      })
    );
    await expect.element(feedTabCount()).toHaveTextContent('1');
  });

  test('a column’s description update is filed about that column', async () => {
    const server = await openTable([userRef(OWNER)]);
    const column = base.columns?.[0].name ?? '';
    // The column has a description, so its task suggests an update.
    const row = page.getByRole('row').filter({
      has: page.getByTestId('column-name').getByText(column, { exact: true }),
    });

    await userEvent.hover(row);
    await userEvent.click(
      row.getByTestId('description').getByTestId('task-element')
    );

    await expect
      .element(page.getByTestId('task-preview-name'), {
        timeout: scaled(30_000),
      })
      .toHaveTextContent(
        `Update description for table ${base.name} columns/${column}`
      );

    await networkIdle();

    await userEvent.click(page.getByTestId('submit-task-request'));

    await expect
      .element(
        drawer().getByText(
          'Change the description before sending it for approval.'
        )
      )
      .toBeVisible();

    await writeDescription('An updated column description.');
    const task = await filedFromDrawer(server);

    expect(task.payload).toEqual(
      expect.objectContaining({ fieldPath: `columns.${column}.description` })
    );
    expect(JSON.stringify(task.payload)).toContain(
      'An updated column description.'
    );
  });

  test('with no owner, the user picks the assignee', async () => {
    const server = await openTable([]);
    await openDrawer();
    const assignee = page.getByTestId('select-assignee').getByRole('combobox');

    await expect.element(assignee).toHaveAccessibleName(/^Assignees\b/);

    await userEvent.click(assignee);
    await userEvent.type(assignee, USERS[1].name);
    await userEvent.click(page.getByTestId(USERS[1].name));
    const task = await filedFromDrawer(server);

    expect(task.assignees).toEqual([USERS[1].name]);
  });

  test('a task without an assignee is refused before it is filed', async () => {
    const server = await openTable([]);
    await openDrawer();

    await userEvent.click(page.getByTestId('submit-task-request'));

    await expect
      .element(page.getByTestId('assignees').getByText(/required/i))
      .toBeVisible();

    await networkIdle();

    expect(server.created).toEqual([]);
  });

  test('suggesting a description sends the typed text', async () => {
    const server = await openTable([userRef(OWNER)]);
    await openDrawer();

    await writeDescription('This is a suggested description for the table.');
    const task = await filedFromDrawer(server);

    expect(JSON.stringify(task.payload)).toContain(
      'This is a suggested description for the table.'
    );
  });

  test('requesting tags assigns the owner and counts the new task', async () => {
    const server = await openTable([userRef(OWNER)]);
    await openDrawer('request-entity-tags');

    await expect
      .element(page.getByTestId('task-preview-name'))
      .toHaveTextContent(`Request tags for table ${base.name}`);
    await expect
      .element(page.getByTestId('select-assignee'))
      .toHaveTextContent(new RegExp(OWNER.displayName ?? OWNER.name));

    const task = await filedFromDrawer(server);

    expect(task).toEqual(
      expect.objectContaining({
        type: TaskType.TagUpdate,
        about: ABOUT,
        assignees: [OWNER.name],
        payload: expect.objectContaining({
          fieldPath: 'tags',
          currentTags: [],
          tagsToAdd: [],
          operation: 'Add',
        }),
      })
    );
    await expect.element(feedTabCount()).toHaveTextContent('1');
  });

  test('suggesting tags sends the picked tag', async () => {
    const server = await openTable([userRef(OWNER)]);
    await openDrawer('request-entity-tags');
    const from = sentSearches().length;

    await userEvent.click(tagsPicker());
    await userEvent.fill(tagsPicker(), 'PII.None');
    await searchLanded(from, 'tag', 'None');
    await setSelected(page.getByTestId('tree-node-PII.None'), true);
    await userEvent.keyboard('{Escape}');

    const task = await filedFromDrawer(server);

    expect(task.payload).toEqual(
      expect.objectContaining({
        tagsToAdd: [expect.objectContaining({ tagFQN: 'PII.None' })],
      })
    );
  });
});
