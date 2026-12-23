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
 * filed from the task request drawer, for the asset or one of its nested
 * fields, is about that field; its assignee edits the description and accepts
 * it (the task resolves with the edited text), or comments and closes it. That
 * an approved task writes the nested field, and a closed one writes nothing,
 * is TaskNestedFieldResolutionIT's and TaskResourceIT's job.
 */
import { useState } from 'react';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import TaskRequestDrawer from '../../../components/TaskRequestDrawer/TaskRequestDrawer';
import {
  TaskRequestKind,
  TaskRequestMode,
  TaskRequestTarget,
} from '../../../components/TaskRequestDrawer/TaskRequestDrawer.interface';
import { EntityType } from '../../../enums/entity.enum';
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

const TaskRequestOpener = ({ target }: { target: TaskRequestTarget }) => {
  const [open, setOpen] = useState(true);

  return (
    <TaskRequestDrawer
      open={open}
      target={target}
      onClose={() => setOpen(false)}
    />
  );
};

interface OpenedForm {
  tasks: TaskServer;
  /** Remounts the app on the asset's Tasks tab, where the filed task is listed. */
  openTasksTab: () => Promise<void>;
}

/**
 * Opens the task request drawer about `target` over the asset's page, signed
 * in as the admin. The drawer is the one every entry point opens; reaching a
 * nested field's entry point is the column panel tests' job.
 */
const openForm = async (
  config: EntityConfig,
  entity: Entity,
  target: TaskRequestTarget
): Promise<OpenedForm> => {
  queryClient.clear();
  const tasks = serveTasks([]);
  servePickers({ user: USERS });
  const server = serveEntity(config.endpoint, entity, {
    ...ADMIN.user,
    type: 'user',
  });
  servePersona(ADMIN, () => server.current());
  config.serveExtras(server);
  const screen = await renderApp(config.url, ADMIN.user, {
    wrap: (app) => (
      <>
        {app}
        <TaskRequestOpener target={target} />
      </>
    ),
  });

  await expect
    .element(page.getByTestId('task-preview-name'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  await networkIdle();

  return {
    tasks,
    openTasksTab: async () => {
      await screen.unmount();
      await renderApp(`${config.url}/activity_feed/tasks`, ADMIN.user);
    },
  };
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
      .getByTestId('task-request-drawer')
      .getByCSS('.om-block-editor[contenteditable="true"]');
    await userEvent.click(editor);
    await userEvent.keyboard('{ControlOrMeta>}a{/ControlOrMeta}');
    await userEvent.keyboard(suggestion);
  }

  await userEvent.click(page.getByTestId('submit-task-request'));

  await expect.poll(() => tasks.created).toHaveLength(1);

  await expect
    .element(page.getByTestId('task-request-drawer'))
    .not.toBeInTheDocument();

  return tasks.created[0];
};

const menuItem = (action: 'edit' | 'close') =>
  page.getByTestId(`task-action-menu-item-${action}`);

/** Goes to the asset's Tasks tab after filing, and opens the filed task. */
const openFiledTask = async ({ openTasksTab }: OpenedForm) => {
  await openTasksTab();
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

const target = (
  mode: TaskRequestMode,
  entityType: EntityType,
  entity: Entity,
  field?: [string, string]
): TaskRequestTarget => ({
  kind: TaskRequestKind.Description,
  mode,
  entityType,
  entityFqn: entity.fullyQualifiedName ?? '',
  field: field?.[0],
  value: field?.[1],
});

describe('Description tasks', suiteTimeout(300_000), () => {
  test('a requested table description is added by the assignee and accepted', async () => {
    const { config, entity } = withFields('Table');
    const form = await openForm(
      config,
      entity,
      target(TaskRequestMode.Request, EntityType.TABLE, entity)
    );
    const { tasks } = form;
    const filed = await fileTask(tasks);

    expect(filed.payload).toEqual(
      expect.objectContaining({ fieldPath: 'description' })
    );
    expect(filed.assignees).toEqual([ASSIGNEE.name]);

    await openFiledTask(form);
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
        type: EntityType.TABLE,
        field: (e: Entity): [string, string] => [
          'columns',
          e.columns?.[0].name ?? '',
        ],
        fieldPath: (e: Entity) => `columns.${e.columns?.[0].name}.description`,
      },
      {
        name: 'a suggested api endpoint response schema field description',
        label: 'ApiEndpoint' as const,
        type: EntityType.API_ENDPOINT,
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
    const form = await openForm(
      config,
      entity,
      target(TaskRequestMode.Update, c.type, entity, c.field(entity))
    );
    const { tasks } = form;
    const filed = await fileTask(tasks, 'Initial suggestion');

    expect(filed.payload).toEqual(
      expect.objectContaining({ fieldPath: c.fieldPath(entity) })
    );
    expect(JSON.stringify(filed.payload)).toContain('Initial suggestion');

    await openFiledTask(form);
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
        type: EntityType.TOPIC,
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
        type: EntityType.API_ENDPOINT,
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
      const form = await openForm(
        config,
        entity,
        target(TaskRequestMode.Request, c.type, entity, c.field)
      );
      const { tasks } = form;
      const filed = await fileTask(tasks);

      expect(filed.payload).toEqual(
        expect.objectContaining({ fieldPath: c.fieldPath })
      );

      await openFiledTask(form);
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
        mode: TaskRequestMode.Request,
        type: EntityType.API_ENDPOINT,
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
        mode: TaskRequestMode.Update,
        type: EntityType.CONTAINER,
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
    const form = await openForm(
      config,
      entity,
      target(c.mode, c.type, entity, c.field)
    );
    const { tasks } = form;
    const filed = await fileTask(tasks, c.suggestion);

    expect(filed.payload).toEqual(
      expect.objectContaining({ fieldPath: c.fieldPath })
    );

    await openFiledTask(form);
    await commentOnTask(tasks, COMMENT);
    await openActionMenu();
    await userEvent.click(menuItem('close'));

    await expect
      .poll(() => tasks.closed.length + tasks.resolved.length)
      .toBe(1);

    c.declined(tasks);
  });
});
