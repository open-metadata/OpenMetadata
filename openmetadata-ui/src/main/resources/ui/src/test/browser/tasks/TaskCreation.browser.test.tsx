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
 * without an assignee, files the task, and lands on the table's Tasks tab
 * showing it. What the server stores is TaskResourceIT's job.
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { CreateTask, TaskType } from '../../../generated/api/tasks/createTask';
import { EntityReference } from '../../../generated/type/entityReference';
import {
  entityConfig,
  EntityLike,
  mountEntityPage,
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

const openForm = async (trigger: string) => {
  await userEvent.click(page.getByTestId(trigger).first());

  await expect
    .element(page.getByTestId('form-container'), { timeout: scaled(30_000) })
    .toBeVisible();

  await networkIdle();
};

const titleInput = () => page.getByTestId('title').getByRole('textbox');

/** The one task filed, once the page has landed on the table's Tasks tab. */
const filed = async (server: TaskServer): Promise<CreateTask> => {
  await expect.poll(() => server.created).toHaveLength(1);

  await expect
    .element(page.getByTestId('task-feed-card'), { timeout: scaled(30_000) })
    .toBeVisible();

  return server.created[0];
};

describe('Task creation from a table', suiteTimeout(150_000), () => {
  test('requesting a description assigns the owner and lands on the new task', async () => {
    const server = await openTable([userRef(OWNER)]);

    await openForm('request-description');

    await expect
      .element(titleInput())
      .toHaveValue(`Request description for table ${base.name}`);
    await expect
      .element(page.getByTestId('select-assignee'))
      .toHaveTextContent(new RegExp(OWNER.displayName ?? OWNER.name));

    await userEvent.click(page.getByTestId('submit-btn'));
    const task = await filed(server);

    expect(task).toEqual(
      expect.objectContaining({
        type: TaskType.DescriptionUpdate,
        about: ABOUT,
        assignees: [OWNER.name],
        payload: expect.objectContaining({ fieldPath: 'description' }),
      })
    );
  });

  test('a column’s description task is filed about that column', async () => {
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
      .element(page.getByTestId('form-container'), { timeout: scaled(30_000) })
      .toBeVisible();
    await expect
      .element(titleInput())
      .toHaveValue(
        `Update description for table ${base.name} columns/${column}`
      );

    await userEvent.click(page.getByTestId('submit-btn'));
    const task = await filed(server);

    expect(task.payload).toEqual(
      expect.objectContaining({ fieldPath: `columns.${column}.description` })
    );
  });

  test('with no owner, the user picks the assignee', async () => {
    const server = await openTable([]);
    await openForm('request-description');
    const assignee = page.getByTestId('select-assignee').getByRole('combobox');

    await expect.element(assignee).toHaveAccessibleName(/^Assignees\b/);

    await userEvent.click(assignee);
    await userEvent.type(assignee, USERS[1].name);
    await userEvent.click(page.getByTestId(USERS[1].name));
    await userEvent.click(page.getByTestId('submit-btn'));
    const task = await filed(server);

    expect(task.assignees).toEqual([USERS[1].name]);
  });

  test('a task without an assignee is refused before it is filed', async () => {
    const server = await openTable([]);
    await openForm('request-description');

    await userEvent.click(page.getByTestId('submit-btn'));

    await expect
      .element(page.getByTestId('assignees').getByText(/required/i))
      .toBeVisible();

    await networkIdle();

    expect(server.created).toEqual([]);
  });

  test('suggesting a description sends the typed text', async () => {
    const server = await openTable([userRef(OWNER)]);
    await openForm('request-description');
    const editor = page
      .getByTestId('form-container')
      .getByCSS('.om-block-editor[contenteditable="true"]');

    await userEvent.click(editor);
    await userEvent.keyboard('This is a suggested description for the table.');
    await userEvent.click(page.getByTestId('submit-btn'));
    const task = await filed(server);

    expect(JSON.stringify(task.payload)).toContain(
      'This is a suggested description for the table.'
    );
  });

  test('requesting tags assigns the owner and lands on the new task', async () => {
    const server = await openTable([userRef(OWNER)]);
    await openForm('request-entity-tags');

    await expect
      .element(titleInput())
      .toHaveValue(`Request tags for table ${base.name}`);

    await userEvent.click(page.getByTestId('submit-tag-request'));
    const task = await filed(server);

    expect(task).toEqual(
      expect.objectContaining({
        type: TaskType.TagUpdate,
        about: ABOUT,
        assignees: [OWNER.name],
      })
    );
  });

  test('suggesting tags sends the picked tag', async () => {
    const server = await openTable([userRef(OWNER)]);
    await openForm('request-entity-tags');
    const tags = page.getByTestId('tag-selector').getByRole('combobox');

    await userEvent.click(tags);
    await userEvent.type(tags, 'PII');
    await userEvent.click(page.getByTestId('tag-PII.None'));

    // The list stays open on the remaining options and covers the submit
    // button; Escape doesn't always close it, a click outside does.
    await userEvent.click(page.getByText('Task Details', { exact: true }));

    await expect
      .element(page.getByTestId('tag-PersonalData.Personal'))
      .not.toBeInTheDocument();

    await userEvent.click(page.getByTestId('submit-tag-request'));
    const task = await filed(server);

    expect(JSON.stringify(task.payload)).toContain('PII.None');
  });
});
