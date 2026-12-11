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
 * The Governance tab of the settings modal
 * (playwright/e2e/Features/ProfileGovernance.spec.ts): its landing, the
 * glossary term relation types and the intake forms, each a list with a form
 * page. That the server stores, refuses or deletes them is
 * RelationshipTypeResourceIT's, GlossaryTermRelationSettingsIT's and
 * IntakeFormResourceIT's job.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { Locator, page, userEvent } from 'vitest/browser';
import { CreateRelationshipType } from '../../../generated/api/data/createRelationshipType';
import {
  Category,
  PaletteKey,
  RelationshipType,
} from '../../../generated/entity/data/relationshipType';
import { TargetEntityType } from '../../../generated/governance/intakeForm';
import { openPicker } from '../entity-matrix/entityMatrix';
import { customProperty } from '../fixtures/customProperties';
import { uid } from '../fixtures/entities';
import { worker } from '../msw';
import { networkIdle } from '../network';
import {
  renderSettings,
  resetSettingsModalAfterEach,
} from '../settings/settingsModal';
import { scaled, suiteTimeout } from '../timeouts';
import {
  customField,
  includeBox,
  intakeForm,
  IntakeFormsServer,
  openAddMenu,
  requireBox,
  serveIntakeForms,
} from './intakeForms';

let typeCount = 0;

const relationType = (
  name: string,
  systemDefined = false
): RelationshipType => ({
  id: uid('3b7d9e3f', (typeCount += 1)),
  name,
  displayName: name,
  fullyQualifiedName: name,
  description: '',
  category: systemDefined ? Category.Core : Category.Custom,
  characteristics: [],
  crossGlossaryAllowed: true,
  paletteKey: PaletteKey.Violet,
  rdfPredicate: `https://example.org/${name}`,
  systemDefined,
});

const BROADER = relationType('broader', true);

/**
 * `/api/v1/relationshipTypes` as RelationshipTypeResource answers it: POST
 * stores a new type, PUT updates the one of the same name, DELETE removes it.
 * Returns what the page sent.
 */
const serveRelationTypes = (initial: RelationshipType[]) => {
  let stored = [...initial];
  const sent = {
    posts: [] as CreateRelationshipType[],
    puts: [] as CreateRelationshipType[],
    deletes: [] as string[],
  };
  worker.use(
    http.get('/api/v1/relationshipTypes', () =>
      HttpResponse.json({ data: stored, paging: { total: stored.length } })
    ),
    http.get('/api/v1/relationshipTypes/name/:name', ({ params }) => {
      const type = stored.find((t) => t.name === params.name);

      return type
        ? HttpResponse.json(type)
        : HttpResponse.json({ code: 404 }, { status: 404 });
    }),
    http.get('/api/v1/glossaryTerms/relationTypes/usage', () =>
      HttpResponse.json([])
    ),
    http.post('/api/v1/relationshipTypes', async ({ request }) => {
      const body = (await request.json()) as CreateRelationshipType;
      sent.posts.push(body);
      const created = {
        ...body,
        id: uid('3b7d9e3f', (typeCount += 1)),
        fullyQualifiedName: body.name,
        systemDefined: false,
      } as RelationshipType;
      stored = [...stored, created];

      return HttpResponse.json(created, { status: 201 });
    }),
    http.put('/api/v1/relationshipTypes', async ({ request }) => {
      const body = (await request.json()) as CreateRelationshipType;
      sent.puts.push(body);
      const updated = {
        ...stored.find((t) => t.name === body.name),
        ...body,
      } as RelationshipType;
      stored = stored.map((t) => (t.name === body.name ? updated : t));

      return HttpResponse.json(updated);
    }),
    http.delete('/api/v1/relationshipTypes/:id', ({ params, request }) => {
      sent.deletes.push(`${params.id}${new URL(request.url).search}`);
      stored = stored.filter((t) => t.id !== params.id);

      return HttpResponse.json({});
    })
  );

  return sent;
};

const header = () => page.getByTestId('profile-content-header');
const crumb = (label: string) =>
  header().getByLabelText('Breadcrumb').getByText(label, { exact: true });
const card = (id: string) => page.getByTestId(`governance-card-${id}`);
const table = () => page.getByTestId('relation-types-table');
const formPage = () => page.getByTestId('glossary-form-page');
const input = (testId: string) =>
  formPage().getByTestId(testId).getByRole('textbox');
const toast = (text: string) =>
  expect.element(page.getByText(text).first()).toBeVisible();

const openGovernance = async () => {
  await renderSettings('governance');

  // The Governance tab is a lazy chunk, cold on a worker's first mount.
  await expect
    .element(page.getByTestId('governance-landing'), {
      timeout: scaled(30_000),
    })
    .toBeVisible();
};

const openRelationList = async (types: RelationshipType[]) => {
  const sent = serveRelationTypes(types);
  await openGovernance();
  await userEvent.click(card('glossary-relations'));

  await expect
    .element(table().getByTestId(`relation-name-${types[0].name}`))
    .toBeVisible();

  await networkIdle();

  return sent;
};

const openIntakeList = async (
  ...args: Parameters<typeof serveIntakeForms>
): Promise<IntakeFormsServer> => {
  const server = serveIntakeForms(...args);
  await openGovernance();
  await userEvent.click(card('intake-forms'));

  await expect.element(page.getByTestId('add-intake-form')).toBeVisible();

  await networkIdle();

  return server;
};

const pick = async (select: string, option: string) => {
  const choice = page.getByRole('option', { name: option, exact: true });
  await openPicker(formPage().getByTestId(select).getByRole('button'), choice);
  await userEvent.click(choice);

  await expect
    .element(formPage().getByTestId(select))
    .toHaveTextContent(option);
};

const confirm = async (popover: string) => {
  await expect.element(page.getByTestId(popover)).toBeVisible();

  await userEvent.click(page.getByTestId(`${popover}-confirm`));
};

resetSettingsModalAfterEach();

describe('Profile › Governance landing', suiteTimeout(150_000), () => {
  test('shows both cards and each opens its list', async () => {
    serveRelationTypes([BROADER]);
    serveIntakeForms();
    await openGovernance();

    await expect.element(card('intake-forms')).toBeVisible();

    await userEvent.click(card('glossary-relations'));

    await expect.element(table()).toBeVisible();

    await userEvent.click(crumb('Governance'));

    await expect.element(card('intake-forms')).toBeVisible();

    await userEvent.click(card('intake-forms'));

    await expect.element(page.getByTestId('add-intake-form')).toBeVisible();
  });
});

describe(
  'Profile › Governance › Glossary term relations',
  suiteTimeout(150_000),
  () => {
    test('a custom relation type is created from the form page', async () => {
      const sent = await openRelationList([BROADER]);

      await userEvent.click(page.getByTestId('add-relation-type'));

      await expect.element(formPage()).toBeVisible();

      await userEvent.fill(input('name-input'), 'pwRelNew');
      await userEvent.fill(input('display-name-input'), 'PW Relation New');
      await userEvent.fill(
        formPage().getByTestId('description-input').getByRole('textbox'),
        'Created from the governance form page'
      );
      await userEvent.fill(
        input('rdf-predicate-input'),
        'https://example.org/pwRelNew'
      );
      await pick('category-select', 'Custom · Admin-defined');
      await pick('cardinality-select', 'One to Many');
      await userEvent.fill(
        input('inverse-relation-input'),
        'narrower-pwRelNew'
      );
      await pick('color-select', 'Purple');
      await userEvent.click(
        formPage().getByTestId('characteristic-IRREFLEXIVE')
      );
      await userEvent.click(page.getByTestId('glossary-form-save'));

      await toast('Relation Type created successfully.');

      await expect
        .element(table().getByTestId('relation-name-pwRelNew'))
        .toBeVisible();

      expect(sent.posts).toEqual([
        expect.objectContaining({
          name: 'pwRelNew',
          displayName: 'PW Relation New',
          description: 'Created from the governance form page',
          rdfPredicate: 'https://example.org/pwRelNew',
          category: 'CUSTOM',
          cardinality: { targetMax: 1 },
          inverse: 'narrower-pwRelNew',
          paletteKey: 'PURPLE',
          characteristics: ['IRREFLEXIVE'],
        }),
      ]);
    });

    test('cancelling a filled form asks first, then returns without creating', async () => {
      const sent = await openRelationList([BROADER]);

      await userEvent.click(page.getByTestId('add-relation-type'));
      await userEvent.fill(input('name-input'), 'pwRelCancelled');
      await userEvent.click(page.getByTestId('glossary-form-cancel'));
      await confirm('unsaved-changes-popover');

      await expect.element(table()).toBeVisible();
      await expect
        .element(table().getByTestId('relation-name-pwRelCancelled'))
        .not.toBeInTheDocument();

      expect(sent.posts).toEqual([]);
    });

    test('editing a custom relation type keeps its name and sends the update', async () => {
      const custom = relationType('pwRelEdit');
      const sent = await openRelationList([BROADER, custom]);

      await userEvent.click(page.getByTestId(`edit-${custom.name}-btn`));

      await expect.element(input('name-input')).toHaveValue(custom.name);
      await expect.element(input('name-input')).toBeDisabled();

      await userEvent.fill(input('display-name-input'), 'PW Updated');
      await userEvent.fill(
        formPage().getByTestId('description-input').getByRole('textbox'),
        'Updated description'
      );
      await userEvent.click(page.getByTestId('glossary-form-save'));

      await toast('Relation Type updated successfully.');

      await expect.element(table().getByText('PW Updated')).toBeVisible();

      expect(sent.puts).toEqual([
        expect.objectContaining({
          name: custom.name,
          displayName: 'PW Updated',
          description: 'Updated description',
        }),
      ]);
    });

    test('deleting a custom relation type hard-deletes it', async () => {
      const custom = relationType('pwRelDelete');
      const sent = await openRelationList([BROADER, custom]);

      await userEvent.click(page.getByTestId(`delete-${custom.name}-btn`));
      await confirm('delete-relation-type-popover');

      await toast('Relation Type deleted successfully!');

      await expect
        .element(table().getByTestId(`relation-name-${custom.name}`))
        .not.toBeInTheDocument();

      expect(sent.deletes).toEqual([`${custom.id}?hardDelete=true`]);
    });

    test('a system-defined relation type cannot be edited or deleted', async () => {
      const custom = relationType('pwRelCustom');
      await openRelationList([BROADER, custom]);

      await expect
        .element(page.getByTestId(`edit-${BROADER.name}-btn`))
        .toBeDisabled();
      await expect
        .element(page.getByTestId(`delete-${BROADER.name}-btn`))
        .toBeDisabled();
      await expect
        .element(page.getByTestId(`edit-${custom.name}-btn`))
        .toBeEnabled();
    });

    test('the breadcrumb returns from the form page to the list', async () => {
      await openRelationList([BROADER]);

      await userEvent.click(page.getByTestId('add-relation-type'));

      await expect.element(formPage()).toBeVisible();

      await userEvent.click(crumb('Glossary Term Relations'));

      await expect.element(table()).toBeVisible();
    });
  }
);

describe('Profile › Governance › Intake forms', suiteTimeout(150_000), () => {
  const PROPERTY = customProperty('string', 'pwGovernanceIntakeProp');
  const PATH = `extension.${PROPERTY.name}`;
  const PROPERTIES = { [TargetEntityType.DataProduct]: [PROPERTY] };
  const intakePage = () => page.getByTestId('intake-form-page');

  const openForm = async (item: Locator) => {
    await userEvent.click(item);

    await expect.element(intakePage()).toBeVisible();
    await expect.element(includeBox(PATH)).toBeVisible();
  };

  test('a Data Product form is created with a required property', async () => {
    const server = await openIntakeList([], PROPERTIES);

    await openForm(await openAddMenu('Data Product'));

    await expect
      .element(
        page.getByRole('alert').filter({ hasText: /only one intake form/i })
      )
      .toBeVisible();
    await expect
      .element(page.getByTestId('intake-form-enabled').getByRole('switch'))
      .toBeChecked();

    await userEvent.fill(
      page.getByTestId('intake-form-description').getByRole('textbox'),
      'Data Product intake form'
    );
    await userEvent.click(includeBox(PATH));
    await userEvent.click(requireBox(PATH));
    await userEvent.fill(
      page.getByTestId(`error-${PATH}`).getByRole('textbox'),
      'Required by governance policy'
    );
    await userEvent.click(page.getByTestId('intake-form-submit'));

    await expect.element(page.getByTestId('row-dataProduct')).toBeVisible();

    expect(server.posts).toEqual([
      expect.objectContaining({
        entityType: TargetEntityType.DataProduct,
        description: 'Data Product intake form',
        enabled: true,
        formFields: [
          expect.objectContaining({
            fieldPath: PATH,
            required: true,
            errorMessage: 'Required by governance policy',
          }),
        ],
      }),
    ]);
  });

  test('cancelling the form returns to the list without saving', async () => {
    const server = await openIntakeList([], PROPERTIES);

    await openForm(await openAddMenu('Data Product'));
    await userEvent.click(page.getByTestId('intake-form-cancel'));

    await expect.element(page.getByTestId('add-intake-form')).toBeVisible();
    await expect
      .element(page.getByTestId('row-dataProduct'))
      .not.toBeInTheDocument();

    expect(server.posts).toEqual([]);
  });

  test('an existing form is edited to require its property', async () => {
    const form = intakeForm(TargetEntityType.DataProduct, [
      customField(PROPERTY.name),
    ]);
    const server = await openIntakeList([form], PROPERTIES);

    await openForm(page.getByTestId('edit-dataProduct'));
    await userEvent.click(requireBox(PATH));
    await userEvent.click(page.getByTestId('intake-form-submit'));

    await expect.element(page.getByTestId('row-dataProduct')).toBeVisible();

    expect(server.puts).toEqual([
      expect.objectContaining({
        name: form.name,
        formFields: [
          expect.objectContaining({ fieldPath: PATH, required: true }),
        ],
      }),
    ]);
  });

  test('switching a form off patches only enabled', async () => {
    const server = await openIntakeList([
      intakeForm(TargetEntityType.DataProduct),
    ]);
    const toggle = page.getByTestId('toggle-dataProduct');

    await userEvent.click(toggle);

    await expect.element(toggle.getByRole('switch')).not.toBeChecked();

    expect(server.patches).toEqual([
      [{ op: 'replace', path: '/enabled', value: false }],
    ]);
  });

  test('deleting a form from the list offers its type again', async () => {
    const form = intakeForm(TargetEntityType.DataProduct);
    const server = await openIntakeList([form]);

    await userEvent.click(page.getByTestId('delete-dataProduct'));
    await confirm('intake-form-delete-popover');

    await expect
      .element(page.getByTestId('row-dataProduct'))
      .not.toBeInTheDocument();

    expect(server.deletes).toEqual([`${form.id}?hardDelete=true`]);

    const item = await openAddMenu('Data Product');

    await expect.element(item).not.toHaveAttribute('aria-disabled', 'true');
  });

  test('cancelling the delete keeps the form', async () => {
    const server = await openIntakeList([
      intakeForm(TargetEntityType.DataProduct),
    ]);

    await userEvent.click(page.getByTestId('delete-dataProduct'));
    const popover = page.getByTestId('intake-form-delete-popover');

    await expect.element(popover).toBeVisible();

    await userEvent.click(
      page.getByTestId('intake-form-delete-popover-cancel')
    );

    await expect.element(popover).not.toBeInTheDocument();
    await expect
      .element(page.getByTestId('toggle-dataProduct').getByRole('switch'))
      .toBeChecked();

    expect(server.deletes).toEqual([]);
  });

  test('the Data Product option is disabled once a form exists', async () => {
    await openIntakeList([intakeForm(TargetEntityType.DataProduct)]);

    const item = await openAddMenu('Data Product');

    await expect.element(item).toHaveTextContent(/already configured/i);
    await expect.element(item).toHaveAttribute('aria-disabled', 'true');
  });
});
