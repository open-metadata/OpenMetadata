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
 * playwright/e2e/Pages/TaskFormSettings.spec.ts: Settings › Governance › Task
 * Forms opens a built-in schema in the designer, and creates and updates one.
 * That the server validates and stores a schema is TaskFormSchemaResourceIT's.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { cleanup } from 'vitest-browser-react';
import { page, userEvent } from 'vitest/browser';
import { TaskFormSchema } from '../../../generated/entity/feed/taskFormSchema';
import { uid } from '../fixtures/entities';
import { worker } from '../msw';
import { renderWithToasts } from '../session';
import { scaled, suiteTimeout } from '../timeouts';

const ROUTE = '/settings/governance/task-forms';

/** The schemas the server seeds (`json/data/taskFormSchemas`). */
const SEEDED = Object.values(
  import.meta.glob<TaskFormSchema>(
    '../../../../../../../../../openmetadata-service/src/main/resources/json/data/taskFormSchemas/*.json',
    { eager: true, import: 'default' }
  )
).map((schema, i) => ({ ...schema, id: uid('7a5cf0e0', i + 1) }));

/** The workflow definitions the server seeds, which schemas name. */
const WORKFLOWS = Object.values(
  import.meta.glob<{ name: string }>(
    '../../../../../../../../../openmetadata-service/src/main/resources/json/data/governance/workflows/*.json',
    { eager: true, import: 'default' }
  )
);

/** `TaskFormSchemaResource`'s list, create and update, over an in-memory store. */
const serveTaskForms = () => {
  const store = new Map(SEEDED.map((s) => [s.id, structuredClone(s)]));
  const created: TaskFormSchema[] = [];
  const updated: TaskFormSchema[] = [];
  worker.use(
    // A schema may name a workflow this deployment does not seed: 404.
    http.get(
      '/api/v1/governance/workflowDefinitions/name/:name',
      ({ params }) => {
        const workflow = WORKFLOWS.find((w) => w.name === params.name);

        return workflow
          ? HttpResponse.json(workflow)
          : HttpResponse.json({ code: 404 }, { status: 404 });
      }
    ),
    http.get('/api/v1/taskFormSchemas', () =>
      HttpResponse.json({
        data: [...store.values()],
        paging: { total: store.size },
      })
    ),
    http.post('/api/v1/taskFormSchemas', async ({ request }) => {
      const body = (await request.json()) as TaskFormSchema;
      created.push(body);
      const schema = {
        ...body,
        id: uid('7a5cf0e1', created.length),
        fullyQualifiedName: body.name,
      };
      store.set(schema.id, schema);

      return HttpResponse.json(schema, { status: 201 });
    }),
    http.put('/api/v1/taskFormSchemas', async ({ request }) => {
      const body = (await request.json()) as TaskFormSchema;
      updated.push(body);
      store.set(body.id as string, {
        ...store.get(body.id as string),
        ...body,
      });

      return HttpResponse.json(store.get(body.id as string));
    })
  );

  return { created, updated };
};

const openSettings = async () => {
  await renderWithToasts(ROUTE);

  await expect
    .element(page.getByTestId('task-form-settings-page'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();
};

const pick = async (testId: string, option: string) => {
  await userEvent.click(page.getByTestId(testId).getByRole('button'));
  await userEvent.click(
    page.getByRole('option', { name: option, exact: true })
  );
};

describe('Task form settings', suiteTimeout(150_000), () => {
  test('opens the built-in tag suggestion schema in the visual designer', async () => {
    serveTaskForms();
    await openSettings();

    await userEvent.click(
      page.getByTestId('task-form-list-item-TagSuggestion')
    );

    await expect
      .element(page.getByTestId('task-form-name-input'))
      .toHaveValue('TagSuggestion');
    await expect
      .element(page.getByText('Suggested Tags (JSON):'))
      .toBeVisible();
    await expect
      .element(page.getByText('Something went wrong'))
      .not.toBeInTheDocument();
  });

  test('creates a schema with its form, transition and stage, then updates it', async () => {
    const server = serveTaskForms();
    await openSettings();

    await userEvent.click(page.getByTestId('task-form-add-button'));
    await userEvent.fill(
      page.getByTestId('task-form-name-input'),
      'PlaywrightTaskForm'
    );
    await userEvent.fill(
      page.getByTestId('task-form-type-input'),
      'PlaywrightType'
    );
    await pick('task-form-category-input', 'Custom');

    await userEvent.click(page.getByRole('tab', { name: 'Create Form' }));
    await userEvent.click(
      page.getByTestId('task-form-create-builder-add-field')
    );
    await userEvent.fill(
      page.getByTestId('task-form-create-builder-field-name-0'),
      'requestReason'
    );
    await userEvent.fill(
      page.getByTestId('task-form-create-builder-field-label-0'),
      'Request Reason'
    );
    await userEvent.click(
      page.getByTestId('task-form-create-builder-field-required-0')
    );

    await userEvent.click(page.getByRole('tab', { name: 'Transition Forms' }));
    await userEvent.click(page.getByTestId('task-form-transition-add-button'));
    await userEvent.fill(
      page.getByTestId('task-form-transition-id-0'),
      'approve'
    );
    await userEvent.fill(
      page.getByTestId('task-form-transition-builder-0-field-name-0'),
      'reviewerComment'
    );
    await userEvent.fill(
      page.getByTestId('task-form-transition-builder-0-field-label-0'),
      'Reviewer Comment'
    );

    await userEvent.click(page.getByRole('tab', { name: 'Workflow Stages' }));
    await userEvent.click(
      page.getByTestId('task-form-stage-mapping-add-button')
    );
    await userEvent.fill(page.getByTestId('task-form-stage-id-0'), 'open');
    await pick('task-form-stage-status-0', 'Open');

    await userEvent.click(page.getByTestId('task-form-save-button'));

    await expect.poll(() => server.created).toHaveLength(1);

    const sent = server.created[0];

    expect(sent).toMatchObject({
      name: 'PlaywrightTaskForm',
      taskType: 'PlaywrightType',
      createFormSchema: {
        properties: { requestReason: { title: 'Request Reason' } },
        required: ['requestReason'],
      },
      transitionForms: {
        approve: {
          formSchema: {
            properties: { reviewerComment: { title: 'Reviewer Comment' } },
          },
        },
      },
      defaultStageMappings: { open: 'Open' },
    });
    await expect
      .element(page.getByText('Task form saved successfully'))
      .toBeVisible();
    await expect
      .element(page.getByTestId('task-form-list-item-PlaywrightTaskForm'))
      .toBeVisible();
    await expect
      .element(page.getByTestId('task-form-name-input'))
      .toHaveValue('PlaywrightTaskForm');

    await userEvent.fill(
      page.getByTestId('task-form-display-name-input'),
      'Playwright Display'
    );
    await userEvent.click(page.getByTestId('task-form-save-button'));

    await expect.poll(() => server.updated).toHaveLength(1);

    expect(server.updated[0]).toMatchObject({
      name: 'PlaywrightTaskForm',
      displayName: 'Playwright Display',
    });

    // A fresh visit reads the stored schema back.
    await cleanup();
    await openSettings();
    await userEvent.click(
      page.getByTestId('task-form-list-item-PlaywrightTaskForm')
    );

    await expect
      .element(page.getByTestId('task-form-display-name-input'))
      .toHaveValue('Playwright Display');

    await userEvent.click(page.getByRole('tab', { name: 'Create Form' }));

    await expect
      .element(page.getByTestId('task-form-create-builder-field-name-0'))
      .toHaveValue('requestReason');

    await userEvent.click(page.getByRole('tab', { name: 'Transition Forms' }));

    await expect
      .element(page.getByTestId('task-form-transition-id-0'))
      .toHaveValue('approve');
  });
});
