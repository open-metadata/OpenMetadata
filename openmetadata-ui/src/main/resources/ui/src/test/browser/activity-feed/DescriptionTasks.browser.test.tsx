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
 * playwright/e2e/Features/DescriptionSuggestion.spec.ts: a description task
 * filed from the request/suggest form, for the asset or one of its nested
 * fields, is about that field; its assignee edits the description and accepts
 * it (the task resolves with the edited text), or comments and closes it. That
 * an approved task writes the nested field, and a closed one writes nothing,
 * is TaskNestedFieldResolutionIT's and TaskResourceIT's job.
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { CreateTask } from '../../../generated/api/tasks/createTask';
import { queryClient } from '../../../queryClient';
import {
  entityConfig,
  EntityConfig,
  EntityLike,
  servePickers,
  USERS,
} from '../entity-matrix/entityMatrix';
import { serveEntity } from '../fixtures/entityPage';
import { ADMIN, servePersona } from '../fixtures/personas';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { serveTasks, TaskServer } from '../tasks/taskServer';
import { commentOnTask, plain, taskPanel } from '../tasks/tasksTab';
import { scaled, suiteTimeout } from '../timeouts';
import { settled } from './feedTab';

type Entity = EntityLike & { fullyQualifiedName?: string };

const ASSIGNEE = USERS[1];
const COMMENT = 'Declining this description task.';

/** A field with a nested child `name.last_name`, as the Playwright fixtures have. */
const nested = (fqn: string) => [
  {
    name: 'default',
    dataType: 'RECORD',
    fullyQualifiedName: `${fqn}.default`,
    tags: [],
    children: [
      {
        name: 'name',
        dataType: 'RECORD',
        fullyQualifiedName: `${fqn}.default.name`,
        tags: [],
        children: [
          {
            name: 'last_name',
            dataType: 'STRING',
            fullyQualifiedName: `${fqn}.default.name.last_name`,
            tags: [],
          },
        ],
      },
      {
        name: 'club_name',
        dataType: 'STRING',
        fullyQualifiedName: `${fqn}.default.club_name`,
        tags: [],
      },
    ],
  },
];

const withFields = (
  label: 'ApiEndpoint' | 'Topic' | 'Container' | 'Table'
): { config: EntityConfig; entity: Entity } => {
  const config = entityConfig(label);
  const base = config.make() as Entity;
  const fqn = base.fullyQualifiedName ?? '';
  const extra: Record<string, unknown> = {
    ApiEndpoint: {
      requestSchema: { schemaFields: nested(fqn) },
      responseSchema: { schemaFields: nested(fqn) },
    },
    Topic: { messageSchema: { schemaFields: nested(fqn) } },
    Container: {
      dataModel: {
        isPartitioned: false,
        columns: [
          {
            name: 'pw_object',
            dataType: 'STRING',
            fullyQualifiedName: `${fqn}.pw_object`,
            description: 'Original container column description',
            tags: [],
          },
        ],
      },
    },
    Table: {},
  }[label] as Record<string, unknown>;
  const entity = { ...base, ...extra } as Entity;

  return { config: { ...config, make: () => entity }, entity };
};

/** Opens the task form at `route` about `entity`, signed in as the admin. */
const openForm = async (
  config: EntityConfig,
  entity: Entity,
  route: string
): Promise<TaskServer> => {
  queryClient.clear();
  const tasks = serveTasks([]);
  servePickers({ user: USERS });
  const server = serveEntity(config.endpoint, entity, {
    ...ADMIN.user,
    type: 'user',
  });
  servePersona(ADMIN, () => server.current());
  config.serveExtras(server);
  await renderApp(route, ADMIN.user);

  await expect
    .element(page.getByTestId('form-container'), { timeout: scaled(60_000) })
    .toBeVisible();

  await networkIdle();

  return tasks;
};

/** Picks the assignee, optionally replaces the suggestion, and files the task. */
const fileTask = async (
  tasks: TaskServer,
  suggestion?: string
): Promise<CreateTask> => {
  const assignee = page.getByTestId('select-assignee').getByRole('combobox');
  await userEvent.click(assignee);
  await userEvent.type(assignee, ASSIGNEE.name);
  await userEvent.click(page.getByTestId(ASSIGNEE.name));

  if (suggestion) {
    const editor = page
      .getByTestId('form-container')
      .getByCSS('.om-block-editor[contenteditable="true"]');
    await userEvent.click(editor);
    await userEvent.keyboard('{ControlOrMeta>}a{/ControlOrMeta}');
    await userEvent.keyboard(suggestion);
  }

  await userEvent.click(page.getByTestId('submit-btn'));

  await expect.poll(() => tasks.created).toHaveLength(1);

  return tasks.created[0];
};

const menuItem = (action: 'edit' | 'close') =>
  page.getByTestId(`task-action-menu-item-${action}`);

/** Lands on the asset's Tasks tab after filing, and opens the filed task. */
const openFiledTask = async () => {
  const card = page.getByTestId('task-feed-card');

  await expect.element(card, { timeout: scaled(30_000) }).toBeVisible();

  await userEvent.click(card);

  await expect.element(taskPanel()).toBeVisible();

  await networkIdle();
};

/** Opens the panel's action menu (the caret beside its primary action). */
const openActionMenu = async () => {
  await userEvent.click(taskPanel().getByTestId(/-task-action-trigger$/));

  await expect.element(menuItem('close')).toBeVisible();

  await settled();
};

/**
 * Writes `text` as the description in the task's edit dialog and saves it,
 * which resolves the task. `current` is what the editor opens with.
 */
const saveInDialog = async (text: string, current?: string) => {
  const dialog = page.getByRole('dialog');

  await expect.element(dialog).toBeVisible();

  await settled();
  const editor = dialog.getByCSS('.om-block-editor[contenteditable="true"]');
  // The editor applies its content after it mounts; edit only once it has.
  if (current) {
    await expect.element(editor).toHaveTextContent(current);
  }

  await userEvent.click(editor);
  await userEvent.keyboard('{ControlOrMeta>}a{/ControlOrMeta}');
  await userEvent.keyboard(text);
  await userEvent.click(dialog.getByRole('button', { name: /save|ok/i }));

  await expect.element(dialog).not.toBeInTheDocument();
};

const accepted = (tasks: TaskServer) => {
  expect(tasks.resolved).toHaveLength(1);
  expect(tasks.resolved[0].body.resolutionType).toBe('Approved');

  return plain(tasks.resolved[0].body.newValue);
};

const route = (
  action: 'request-description' | 'update-description',
  type: string,
  entity: Entity,
  field?: [string, string]
) =>
  `/${action}/${type}/${encodeURIComponent(entity.fullyQualifiedName ?? '')}${
    field ? `?${new URLSearchParams({ field: field[0], value: field[1] })}` : ''
  }`;

describe('Description tasks', suiteTimeout(300_000), () => {
  test('a requested table description is added by the assignee and accepted', async () => {
    const { config, entity } = withFields('Table');
    const tasks = await openForm(
      config,
      entity,
      route('request-description', 'table', entity)
    );
    const filed = await fileTask(tasks);

    expect(filed.payload).toEqual(
      expect.objectContaining({ fieldPath: 'description' })
    );
    expect(filed.assignees).toEqual([ASSIGNEE.name]);

    await openFiledTask();
    await userEvent.click(
      taskPanel().getByTestId('no-suggestion-task-action-primary')
    );
    await saveInDialog('Requested description added by the assignee');

    await expect.poll(() => tasks.resolved).toHaveLength(1);

    expect(accepted(tasks)).toContain(
      'Requested description added by the assignee'
    );
  });

  test.each(
    [
      {
        name: 'a suggested table column description',
        label: 'Table' as const,
        type: 'table',
        field: (e: Entity): [string, string] => [
          'columns',
          e.columns?.[0].name ?? '',
        ],
        fieldPath: (e: Entity) => `columns.${e.columns?.[0].name}.description`,
      },
      {
        name: 'a suggested api endpoint response schema field description',
        label: 'ApiEndpoint' as const,
        type: 'apiEndpoint',
        field: (): [string, string] => [
          'responseSchema.schemaFields',
          'default.name.last_name',
        ],
        fieldPath: () =>
          'responseSchema.schemaFields.default.name.last_name.description',
      },
    ].map((c) => [c.name, c] as const)
  )('%s is edited by the assignee and accepted', async (_, c) => {
    const { config, entity } = withFields(c.label);
    const tasks = await openForm(
      config,
      entity,
      route('update-description', c.type, entity, c.field(entity))
    );
    const filed = await fileTask(tasks, 'Initial suggestion');

    expect(filed.payload).toEqual(
      expect.objectContaining({ fieldPath: c.fieldPath(entity) })
    );
    expect(JSON.stringify(filed.payload)).toContain('Initial suggestion');

    await openFiledTask();
    await openActionMenu();
    await userEvent.click(menuItem('edit'));
    await saveInDialog('Edited suggestion accepted', 'Initial suggestion');

    await expect.poll(() => tasks.resolved).toHaveLength(1);

    expect(accepted(tasks)).toContain('Edited suggestion accepted');
  });

  test.each(
    [
      {
        name: 'a topic schema field',
        label: 'Topic' as const,
        type: 'topic',
        field: ['messageSchema.schemaFields', 'default.name.last_name'] as [
          string,
          string
        ],
        fieldPath:
          'messageSchema.schemaFields.default.name.last_name.description',
      },
      {
        name: 'an api endpoint request schema field',
        label: 'ApiEndpoint' as const,
        type: 'apiEndpoint',
        field: ['requestSchema.schemaFields', 'default.name.last_name'] as [
          string,
          string
        ],
        fieldPath:
          'requestSchema.schemaFields.default.name.last_name.description',
      },
    ].map((c) => [c.name, c] as const)
  )(
    'a requested description of %s is added by the assignee and accepted',
    async (_, c) => {
      const { config, entity } = withFields(c.label);
      const tasks = await openForm(
        config,
        entity,
        route('request-description', c.type, entity, c.field)
      );
      const filed = await fileTask(tasks);

      expect(filed.payload).toEqual(
        expect.objectContaining({ fieldPath: c.fieldPath })
      );

      await openFiledTask();
      await userEvent.click(
        taskPanel().getByTestId('no-suggestion-task-action-primary')
      );
      await saveInDialog('Assignee-added description');

      await expect.poll(() => tasks.resolved).toHaveLength(1);

      expect(accepted(tasks)).toContain('Assignee-added description');
    }
  );

  test.each(
    [
      {
        name: 'a requested api endpoint request schema field description',
        label: 'ApiEndpoint' as const,
        action: 'request-description' as const,
        type: 'apiEndpoint',
        field: ['requestSchema.schemaFields', 'default.club_name'] as [
          string,
          string
        ],
        fieldPath: 'requestSchema.schemaFields.default.club_name.description',
        suggestion: undefined,
        // A request with nothing suggested is closed, with the comment.
        declined: (tasks: TaskServer) =>
          expect(tasks.closed.map((closed) => plain(closed.comment))).toEqual([
            COMMENT,
          ]),
      },
      {
        name: 'a suggested container column description',
        label: 'Container' as const,
        action: 'update-description' as const,
        type: 'container',
        field: ['dataModel.columns', 'pw_object'] as [string, string],
        fieldPath: 'dataModel.columns.pw_object.description',
        suggestion: 'Suggestion that should be declined',
        // A suggestion is rejected.
        declined: (tasks: TaskServer) =>
          expect(tasks.resolved).toEqual([
            expect.objectContaining({
              body: expect.objectContaining({ resolutionType: 'Rejected' }),
            }),
          ]),
      },
    ].map((c) => [c.name, c] as const)
  )('%s is declined with a comment', async (_, c) => {
    const { config, entity } = withFields(c.label);
    const tasks = await openForm(
      config,
      entity,
      route(c.action, c.type, entity, c.field)
    );
    const filed = await fileTask(tasks, c.suggestion);

    expect(filed.payload).toEqual(
      expect.objectContaining({ fieldPath: c.fieldPath })
    );

    await openFiledTask();
    await commentOnTask(tasks, COMMENT);
    await openActionMenu();
    await userEvent.click(menuItem('close'));

    await expect
      .poll(() => tasks.closed.length + tasks.resolved.length)
      .toBe(1);

    c.declined(tasks);
  });
});
