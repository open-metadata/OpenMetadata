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
 * The Test Library's create/edit drawer: required fields, cancel, create and
 * edit bodies, delete, and which fields stay read-only on system and external
 * definitions; in AI mode, the drawer opens from the AI Test Library page.
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  EntityType,
  ProviderType,
  TestPlatform,
} from '../../../../generated/tests/testDefinition';
import { queryClient } from '../../../../queryClient';
import { ADMIN, Persona, servePersona } from '../../fixtures/personas';
import {
  ACCURACY_DIMENSION,
  makeTestDefinition,
  serveTestDefinitions,
  TEST_DEFINITION_EDITOR,
} from '../../fixtures/testDefinitions';
import { EMPTY_LIST, worker } from '../../msw';
import { networkIdle } from '../../network';
import { renderAiApp } from '../../renderWithApp';
import { closeToastsAfterEach, renderWithToasts } from '../../session';
import { scaled, suiteTimeout } from '../../timeouts';

const USER_DEFINITION = makeTestDefinition(1, {
  displayName: 'Alpha rule',
  supportedServices: ['Mysql'],
});
const SYSTEM_DEFINITION = makeTestDefinition(2, {
  displayName: 'Bravo rule',
  entityType: EntityType.Column,
  provider: ProviderType.System,
});
const EXTERNAL_DEFINITION = makeTestDefinition(3, {
  displayName: 'Charlie rule',
  testPlatforms: [TestPlatform.Dbt],
  parameterDefinition: [{ name: 'threshold' }],
});

const formBody = () => page.getByTestId('test-definition-form-body');
const field = (id: string) => page.getByTestId(id);
const save = () => userEvent.click(page.getByTestId('save-test-definition'));

const mount = async (persona: Persona = ADMIN) => {
  servePersona(persona);
  const server = serveTestDefinitions(
    [USER_DEFINITION, SYSTEM_DEFINITION, EXTERNAL_DEFINITION],
    persona
  );
  await renderWithToasts('/test-library', persona.user);

  await expect
    .element(page.getByTestId(USER_DEFINITION.name), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  await networkIdle();

  return server;
};

const openCreate = async () => {
  await userEvent.click(page.getByTestId('add-test-definition-button'));

  await expect.element(formBody()).toBeVisible();
};

const openEdit = async (name: string) => {
  await userEvent.click(page.getByTestId(`edit-test-definition-${name}`));

  await expect.element(formBody()).toBeVisible();

  await networkIdle();
};

const pickOption = async (name: string) => {
  await userEvent.click(page.getByRole('option', { name, exact: true }));
};

/**
 * Types into a multi-select's search and picks the matching option. The list
 * stays open after a pick and hides the rest of the form from the a11y tree,
 * so close it before the next field.
 */
const pickFromMultiSelect = async (testId: string, option: string) => {
  await userEvent.fill(field(testId).getByRole('combobox'), option);
  await pickOption(option);
  await userEvent.keyboard('{Escape}');

  await expect.element(page.getByRole('listbox')).not.toBeInTheDocument();
  await expect
    .element(field(testId).getByText(option, { exact: true }))
    .toBeVisible();
};

/** Each `root/<field>` input is in the form, and disabled. */
const expectDisabled = async (ids: string[]) => {
  const form = formBody().element();
  for (const id of ids) {
    const input = form.querySelector<HTMLElement>(`[id="${id}"]`);

    expect(input, `no [id="${id}"] in the form`).not.toBeNull();

    await expect.element(input as HTMLElement).toBeDisabled();
  }
};

const selectEntityType = async (label: string) => {
  await userEvent.click(field('entity-type').getByRole('button'));
  await pickOption(label);

  await expect
    .element(field('entity-type').getByRole('button'))
    .toHaveTextContent(label);
};

beforeEach(() => {
  queryClient.clear();
});

closeToastsAfterEach();

describe('Test Library form', suiteTimeout(120_000), () => {
  test('keeps the drawer open and sends nothing when required fields are empty', async () => {
    const server = await mount();
    await openCreate();

    await save();

    await expect
      .element(
        formBody()
          .getByText(/is required/)
          .first()
      )
      .toBeVisible();
    await expect.element(formBody()).toBeVisible();
    expect(server.created).toEqual([]);
  });

  test('Cancel closes the drawer without sending anything', async () => {
    const server = await mount();
    await openCreate();
    await userEvent.fill(
      field('test-definition-name').getByRole('textbox'),
      'unsaved_rule'
    );

    await userEvent.click(page.getByRole('button', { name: 'Cancel' }));

    await expect.element(formBody()).not.toBeInTheDocument();
    expect(server.created).toEqual([]);
  });

  test('creates a definition from the form, with hints, and lists it', async () => {
    const server = await mount();
    await openCreate();

    await expect
      .element(page.getByTestId('show-hint-toggle').getByRole('switch'))
      .toBeChecked();

    await userEvent.click(field('test-definition-name').getByRole('textbox'));

    await expect
      .element(
        page
          .getByRole('note')
          .getByRole('heading', { name: 'Name', exact: true })
      )
      .toBeVisible();

    await userEvent.fill(
      field('test-definition-name').getByRole('textbox'),
      'pw_new_rule'
    );
    await userEvent.fill(
      field('display-name').getByRole('textbox'),
      'New rule'
    );
    await userEvent.fill(
      field('description').getByRole('textbox'),
      'Counts rows'
    );
    await selectEntityType('TABLE');
    await pickFromMultiSelect('test-platforms', TestPlatform.Dbt);
    await pickFromMultiSelect('supported-services', 'Mysql');
    await pickFromMultiSelect('supported-services', 'Postgres');
    await save();

    await expect.poll(() => server.created.length).toBe(1);
    expect(server.created[0]).toMatchObject({
      name: 'pw_new_rule',
      displayName: 'New rule',
      description: 'Counts rows',
      entityType: EntityType.Table,
      testPlatforms: [TestPlatform.OpenMetadata, TestPlatform.Dbt],
      supportedServices: ['Mysql', 'Postgres'],
    });
    await expect.element(page.getByText(/created successfully/i)).toBeVisible();
    await expect.element(formBody()).not.toBeInTheDocument();
    await expect.element(page.getByTestId('pw_new_rule')).toBeVisible();
  });

  test('creates an external definition: dbt instead of OpenMetadata, with a parameter', async () => {
    const server = await mount();
    await openCreate();

    await userEvent.fill(
      field('test-definition-name').getByRole('textbox'),
      'pw_external_rule'
    );
    await userEvent.fill(
      field('display-name').getByRole('textbox'),
      'External rule'
    );
    await userEvent.fill(
      field('description').getByRole('textbox'),
      'Runs in dbt'
    );
    await selectEntityType('TABLE');

    const platforms = field('test-platforms');
    // OpenMetadata is selected by default; without it the definition is external.
    await userEvent.click(
      platforms.getByRole('button', { name: 'Remove OpenMetadata' })
    );

    await expect
      .element(platforms.getByText('OpenMetadata', { exact: true }))
      .not.toBeInTheDocument();

    await pickFromMultiSelect('test-platforms', TestPlatform.Dbt);
    await userEvent.click(page.getByTestId('add-parameter-button'));
    await userEvent.fill(
      field('parameter-name-0').getByRole('textbox'),
      'threshold'
    );
    await save();

    await expect.poll(() => server.created.length).toBe(1);
    expect(server.created[0]).toMatchObject({
      name: 'pw_external_rule',
      displayName: 'External rule',
      entityType: EntityType.Table,
      testPlatforms: [TestPlatform.Dbt],
      parameterDefinition: [{ name: 'threshold' }],
    });
    await expect.element(page.getByText(/created successfully/i)).toBeVisible();
    await expect.element(formBody()).not.toBeInTheDocument();
    await expect.element(page.getByTestId('pw_external_rule')).toBeVisible();
  });

  test('edits a user definition: the name is fixed, other fields send a PATCH', async () => {
    const server = await mount();
    await openEdit(USER_DEFINITION.name);

    await expect
      .element(field('test-definition-name').getByRole('textbox'))
      .toBeDisabled();
    await expect
      .element(field('supported-services').getByText('Mysql', { exact: true }))
      .toBeVisible();

    await userEvent.fill(
      field('display-name').getByRole('textbox'),
      'Alpha rule renamed'
    );
    await save();

    await expect.poll(() => server.patches.length).toBe(1);
    expect(server.patches[0]).toEqual([
      { op: 'replace', path: '/displayName', value: 'Alpha rule renamed' },
    ]);
    await expect.element(page.getByText(/updated successfully/i)).toBeVisible();
    await expect
      .element(page.getByTestId(USER_DEFINITION.name))
      .toHaveTextContent('Alpha rule renamed');
  });

  test('changes supported services on edit', async () => {
    const server = await mount();
    await openEdit(USER_DEFINITION.name);

    await pickFromMultiSelect('supported-services', 'BigQuery');
    await save();

    await expect.poll(() => server.patches.length).toBe(1);
    expect(server.patches[0]).toEqual([
      { op: 'add', path: '/supportedServices/1', value: 'BigQuery' },
    ]);
  });

  test('deletes a user definition after confirming', async () => {
    const server = await mount();

    await userEvent.click(
      page.getByTestId(`delete-test-definition-${USER_DEFINITION.name}`)
    );
    const modal = page.getByTestId('delete-modal');

    await expect
      .element(modal.getByText(`Delete ${USER_DEFINITION.displayName}`))
      .toBeVisible();

    await userEvent.click(modal.getByTestId('confirm-button'));

    await expect
      .poll(() => server.deleted)
      .toEqual([USER_DEFINITION.fullyQualifiedName]);
    await expect.element(page.getByText(/deleted successfully/i)).toBeVisible();
    await expect
      .element(page.getByTestId(USER_DEFINITION.name))
      .not.toBeInTheDocument();
  });

  test.each([
    { persona: ADMIN, who: 'admin' },
    { persona: TEST_DEFINITION_EDITOR, who: 'testDefinition EditAll' },
  ])(
    '$who can change only the dimension of a system definition, and cannot delete it',
    async ({ persona }) => {
      const server = await mount(persona);

      await expect
        .element(
          page.getByTestId(`delete-test-definition-${SYSTEM_DEFINITION.name}`)
        )
        .toBeDisabled();

      await openEdit(SYSTEM_DEFINITION.name);

      await expectDisabled([
        'root/entityType',
        'root/testPlatforms',
        'root/supportedServices',
        'root/supportedDataTypes',
      ]);

      await expect
        .element(field('data-quality-dimension').getByRole('button'))
        .toBeEnabled();

      await userEvent.click(
        field('data-quality-dimension').getByRole('button')
      );
      await pickOption(ACCURACY_DIMENSION.name);
      await save();

      await expect.poll(() => server.patches.length).toBe(1);
      expect(server.patches[0]).toEqual([
        {
          op: 'add',
          path: '/dataQualityDimension',
          value: ACCURACY_DIMENSION.name,
        },
      ]);
    }
  );

  test('an external definition keeps its fields read-only and saves a dimension without touching parameters', async () => {
    const server = await mount();
    await openEdit(EXTERNAL_DEFINITION.name);

    await expectDisabled([
      'root/entityType',
      'root/testPlatforms',
      'root/supportedServices',
      'root/supportedDataTypes',
    ]);

    await expect
      .element(field('parameter-name-0').getByRole('textbox'))
      .toBeDisabled();
    await expect
      .element(field('parameter-data-type-0').getByRole('combobox'))
      .toBeDisabled();
    await expect
      .element(field('description').getByRole('textbox'))
      .toBeEnabled();
    await expect
      .element(field('display-name').getByRole('textbox'))
      .toBeEnabled();

    await userEvent.click(field('data-quality-dimension').getByRole('button'));
    await pickOption(ACCURACY_DIMENSION.name);
    await save();

    await expect.poll(() => server.patches.length).toBe(1);
    expect(server.patches[0]).toEqual([
      {
        op: 'add',
        path: '/dataQualityDimension',
        value: ACCURACY_DIMENSION.name,
      },
    ]);
  });
});

describe('AI-mode Test Library form', suiteTimeout(120_000), () => {
  test('opens the drawer with the Form Hint already on the name and cancels without sending anything', async () => {
    servePersona(ADMIN);
    const server = serveTestDefinitions([USER_DEFINITION]);
    worker.use(
      http.get('/api/v1/tasks/visible', () => HttpResponse.json(EMPTY_LIST))
    );
    await renderAiApp('/observability/test-library', ADMIN.user);

    await expect
      .element(page.getByTestId(USER_DEFINITION.name), {
        timeout: scaled(60_000),
      })
      .toBeVisible();

    await openCreate();

    await expect
      .element(page.getByTestId('save-test-definition'))
      .toBeVisible();
    await expect.element(page.getByTestId('cancel-btn')).toBeVisible();
    await expect
      .element(page.getByTestId('show-hint-toggle').getByRole('switch'))
      .toBeChecked();
    await expect.element(field('test-definition-name')).toBeVisible();
    await expect.element(field('entity-type')).toBeVisible();
    // The hint opens on the first field by itself, before anything is focused.
    await expect
      .element(
        page
          .getByRole('note')
          .getByRole('heading', { name: 'Name', exact: true })
      )
      .toBeVisible();

    await userEvent.click(page.getByTestId('cancel-btn'));

    await expect.element(formBody()).not.toBeInTheDocument();
    expect(server.created).toEqual([]);
    expect(location.pathname).toBe('/observability/test-library');
  });
});
