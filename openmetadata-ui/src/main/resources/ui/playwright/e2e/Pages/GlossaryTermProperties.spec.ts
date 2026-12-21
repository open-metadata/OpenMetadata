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

import { APIRequestContext, Page, Response } from '@playwright/test';
import { migratedTo } from '../../constant/migration';
import { PolicyRulesType } from '../../support/access-control/PoliciesClass';
import { expect, test } from '../../support/fixtures/userPages';
import { Glossary } from '../../support/glossary/Glossary';
import { GlossaryTerm } from '../../support/glossary/GlossaryTerm';
import { UserClass } from '../../support/user/UserClass';
import { performAdminLogin } from '../../utils/admin';
import { chooseSelectOption, uuid } from '../../utils/common';
import {
  fillGlossaryTermForm,
  saveGlossaryTermForm,
  waitForGlossaryTermForm,
} from '../../utils/glossaryForm';
import { waitForResponseWithStatus } from '../../utils/waitHelpers';

const glossary = new Glossary();
const parentTerm = new GlossaryTerm(glossary);
const childTerm = new GlossaryTerm(glossary);

const rules = (operations: string[], resources = ['glossaryTerm']) =>
  [
    {
      name: 'ViewGlossary-Rule',
      resources: ['glossary', 'glossaryTerm'],
      operations: ['ViewAll'],
      effect: 'allow',
    },
    {
      name: 'PropertyOperations-Rule',
      resources,
      operations,
      effect: 'allow',
    },
  ] as PolicyRulesType[];

const PARENT_VALUE = 'Alpha';
const CHILD_VALUE = 'Beta';

// Property names stay alphanumeric so the derived `name` equals the display
// name and the row test ids are predictable.
const newPropertyName = (prefix: string) => `${prefix}${uuid()}`;

const isRequest = (response: Response, path: string, method: string) =>
  response.url().includes(`/api/v1/${path}/`) &&
  response.request().method() === method;

const isTermRequest = (response: Response, method: string) =>
  isRequest(response, 'glossaryTerms', method);

// With nothing defined in scope the page renders no properties section, so only a term that has one waits for it.
const visitTerm = async (
  page: Page,
  term: GlossaryTerm,
  { hasProperties = true }: { hasProperties?: boolean } = {}
) => {
  const termResponse = waitForResponseWithStatus(
    page,
    (response) =>
      response.request().method() === 'GET' &&
      response
        .url()
        .includes(
          `/api/v1/glossaryTerms/name/${encodeURIComponent(
            term.responseData.fullyQualifiedName
          )}`
        ),
    200
  );
  await page.goto(
    `/glossary/${encodeURIComponent(term.responseData.fullyQualifiedName)}`
  );
  await termResponse;

  await expect(page.getByTestId('entity-header-display-name')).toHaveText(
    term.responseData.displayName
  );
  if (hasProperties) {
    await expect(page.getByTestId('glossary-term-properties')).toBeVisible();
  }
};

const visitGlossary = async (
  page: Page,
  { hasProperties = true }: { hasProperties?: boolean } = {}
) => {
  await page.goto(
    `/glossary/${encodeURIComponent(glossary.responseData.fullyQualifiedName)}`
  );
  if (hasProperties) {
    await expect(page.getByTestId('glossary-properties')).toBeVisible();
  } else {
    await expect(page.getByTestId('add-property-button')).toBeVisible();
  }
};

const getPropertyRow = (page: Page, name: string) =>
  page.getByTestId(`glossary-term-property-${name}`);

const getValueCell = (page: Page, name: string) =>
  page.getByTestId(`glossary-term-property-value-${name}`);

const definition = (name: string, extra: Record<string, unknown> = {}) => ({
  name,
  displayName: name,
  datatype: 'string',
  ...extra,
});

const seedTermProperty = async (
  apiContext: APIRequestContext,
  term: GlossaryTerm,
  name: string,
  value?: string,
  extra: Record<string, unknown> = {}
) => {
  const operations: Record<string, unknown>[] = [
    {
      op: 'add',
      path: '/propertyDefinitions',
      value: [definition(name, extra)],
    },
  ];
  if (value !== undefined) {
    operations.push({
      op: 'add',
      path: '/propertyValues',
      value: { [name]: [value] },
    });
  }
  await term.patch(apiContext, operations);
};

const seedGlossaryProperty = async (
  apiContext: APIRequestContext,
  name: string,
  extra: Record<string, unknown> = {}
) => {
  await glossary.patch(apiContext, [
    {
      op: 'add',
      path: '/propertyDefinitions',
      value: [definition(name, extra)],
    },
  ]);
};

const clearTermProperties = async (
  apiContext: APIRequestContext,
  term: GlossaryTerm
) => {
  const current = await apiContext
    .get(
      `/api/v1/glossaryTerms/${term.responseData.id}?fields=propertyValues,propertyDefinitions`
    )
    .then((response) => response.json());
  const operations = [
    ...(current.propertyValues
      ? [{ op: 'remove', path: '/propertyValues' }]
      : []),
    ...(current.propertyDefinitions
      ? [{ op: 'remove', path: '/propertyDefinitions' }]
      : []),
  ];
  if (operations.length > 0) {
    await term.patch(apiContext, operations);
  }
};

const clearGlossaryProperties = async (apiContext: APIRequestContext) => {
  const current = await apiContext
    .get(
      `/api/v1/glossaries/${glossary.responseData.id}?fields=propertyDefinitions`
    )
    .then((response) => response.json());
  if (current.propertyDefinitions) {
    await glossary.patch(apiContext, [
      { op: 'remove', path: '/propertyDefinitions' },
    ]);
  }
};

const savePropertyModal = async (
  page: Page,
  options: { path?: string; confirmImpact?: boolean } = {}
) => {
  const patchResponse = waitForResponseWithStatus(
    page,
    (response) => isRequest(response, options.path ?? 'glossaryTerms', 'PATCH'),
    200
  );
  await page.getByTestId('property-save').click();
  if (options.confirmImpact) {
    await page.getByTestId('property-impact-confirm').click();
  }
  await patchResponse;

  await expect(page.getByTestId('property-save')).toBeHidden();
};

const openAddMenuItem = async (page: Page, name: RegExp) => {
  await page.getByTestId('glossary-term-add-button-menu').click();
  await page.getByRole('menuitem', { name }).click();
};

const chooseDatatype = async (page: Page, datatype: string) => {
  await page.getByTestId(`property-type-option-${datatype}`).click();
};

// react-aria closes a combobox list when a container around it scrolls. A picker
// at the clipped edge of the modal's scrolling body lost its list as the body
// scrolled it into view, so it is centred first and the scroll left to settle.
const revealPicker = async (page: Page, testId: string) => {
  await page.getByTestId(testId).evaluate(
    (element) =>
      new Promise((resolve) => {
        element.scrollIntoView({ block: 'center' });
        requestAnimationFrame(() => requestAnimationFrame(resolve));
      })
  );
};

test.describe('Glossary term properties', () => {
  // The describes share one glossary and its two terms, so they must not interleave across workers.
  test.describe.configure({ mode: 'serial' });

  test.beforeAll(async ({ browser }) => {
    test.setTimeout(test.info().timeout * 3);
    const { apiContext, afterAction } = await performAdminLogin(browser);
    try {
      await glossary.create(apiContext);
      await parentTerm.create(apiContext);
      childTerm.data.parent = parentTerm.responseData.fullyQualifiedName;
      await childTerm.create(apiContext);
    } finally {
      await afterAction();
    }
  });

  test.afterAll(async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    try {
      await glossary.delete(apiContext);
    } finally {
      await afterAction();
    }
  });

  test.describe('define, inherit the definition, own values and delete', () => {
    test.describe.configure({ mode: 'serial' });

    const propertyName = newPropertyName('Steward');
    const privateName = newPropertyName('Private');

    test('shows no properties section before any property exists', async ({
      adminPage,
    }) => {
      await visitTerm(adminPage, parentTerm, { hasProperties: false });

      await expect(
        adminPage.getByTestId('glossary-term-properties')
      ).toHaveCount(0);
      await expect(adminPage.getByText('No properties yet.')).toHaveCount(0);
      await expect(adminPage.getByTestId('add-property-button')).toBeVisible();
    });

    test('defines a property on the parent term from the Add menu', async ({
      adminPage,
    }) => {
      await visitTerm(adminPage, parentTerm, { hasProperties: false });
      await openAddMenuItem(adminPage, /Property/);

      await adminPage.getByTestId('property-name-input').fill(propertyName);
      await adminPage.getByTestId('property-value-input').fill(PARENT_VALUE);
      await savePropertyModal(adminPage);

      await expect(getPropertyRow(adminPage, propertyName)).toContainText(
        'Defined here'
      );
      await expect(getValueCell(adminPage, propertyName)).toHaveText(
        PARENT_VALUE
      );
      await expect(
        adminPage.getByTestId('glossary-term-properties-summary')
      ).toContainText('1 defined here');
    });

    test('the child term gets the definition and names its source, but not the value', async ({
      adminPage,
    }) => {
      await visitTerm(adminPage, childTerm);

      const row = getPropertyRow(adminPage, propertyName);
      await expect(row).toContainText(parentTerm.responseData.displayName);
      await expect(getValueCell(adminPage, propertyName)).toHaveText(
        'No value'
      );
      await expect(row).not.toContainText(PARENT_VALUE);
      await expect(
        adminPage.getByTestId(`delete-property-${propertyName}`)
      ).toBeHidden();
      await expect(
        adminPage.getByTestId('glossary-term-properties-summary')
      ).toContainText('1 from parent terms');
    });

    // Changing the parent's definitions drops the values stored below it, so the child fills its value last.
    test('a definition with Apply to child terms off stays on the declaring term', async ({
      adminPage,
    }) => {
      await visitTerm(adminPage, parentTerm);
      await adminPage.getByTestId('add-property-button').click();

      await adminPage.getByTestId('property-name-input').fill(privateName);
      await adminPage.getByTestId('property-inheritable').click();
      await adminPage.getByTestId('property-value-input').fill(PARENT_VALUE);

      const impactResponse = waitForResponseWithStatus(
        adminPage,
        (response) =>
          response.request().method() === 'GET' &&
          response.url().includes('/impact'),
        200
      ).catch(() => undefined);
      const patchResponse = waitForResponseWithStatus(
        adminPage,
        (response) => isTermRequest(response, 'PATCH'),
        200
      );
      await adminPage.getByTestId('property-save').click();
      await impactResponse;
      await patchResponse;

      await expect(getPropertyRow(adminPage, privateName)).toBeVisible();

      await visitTerm(adminPage, childTerm);

      await expect(getPropertyRow(adminPage, propertyName)).toBeVisible();
      await expect(getPropertyRow(adminPage, privateName)).toBeHidden();
    });

    test('the child fills its own value and the parent keeps its own', async ({
      adminPage,
    }) => {
      await visitTerm(adminPage, childTerm);

      await adminPage.getByTestId(`edit-property-${propertyName}`).click();
      await expect(adminPage.getByTestId('property-name-input')).toBeDisabled();
      await adminPage.getByTestId('property-value-input').fill(CHILD_VALUE);
      await savePropertyModal(adminPage);

      await expect(getValueCell(adminPage, propertyName)).toHaveText(
        CHILD_VALUE
      );
      await expect(getPropertyRow(adminPage, propertyName)).not.toContainText(
        'Overridden'
      );

      await visitTerm(adminPage, parentTerm);

      await expect(getValueCell(adminPage, propertyName)).toHaveText(
        PARENT_VALUE
      );
    });

    test('deleting the property confirms the impact and removes the child value', async ({
      adminPage,
    }) => {
      await visitTerm(adminPage, parentTerm);

      const impactResponse = waitForResponseWithStatus(
        adminPage,
        (response) =>
          response.request().method() === 'GET' &&
          response
            .url()
            .includes(`/propertyDefinitions/${propertyName}/impact`),
        200
      );
      await adminPage.getByTestId(`delete-property-${propertyName}`).click();
      await impactResponse;
      await expect(adminPage.getByTestId('delete-modal')).toContainText(
        childTerm.responseData.fullyQualifiedName
      );

      const deleteResponse = waitForResponseWithStatus(
        adminPage,
        (response) => isTermRequest(response, 'PATCH'),
        200
      );
      await adminPage.getByTestId('confirm-button').click();
      await deleteResponse;

      await expect(getPropertyRow(adminPage, propertyName)).toBeHidden();

      await visitTerm(adminPage, childTerm, { hasProperties: false });

      await expect(getPropertyRow(adminPage, propertyName)).toBeHidden();
    });

    test.afterAll(async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      try {
        await clearTermProperties(apiContext, childTerm);
        await clearTermProperties(apiContext, parentTerm);
      } finally {
        await afterAction();
      }
    });
  });

  test.describe('required properties on a term', () => {
    test.describe.configure({ mode: 'serial' });

    const requiredName = newPropertyName('Reviewer');
    // Own terms: a child that held values under an earlier definition is refused by the server.
    const requiredParent = new GlossaryTerm(glossary);
    const requiredChild = new GlossaryTerm(glossary);

    test.beforeAll(async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      try {
        await requiredParent.create(apiContext);
        requiredChild.data.parent =
          requiredParent.responseData.fullyQualifiedName;
        await requiredChild.create(apiContext);
        await seedTermProperty(apiContext, requiredParent, requiredName);
      } finally {
        await afterAction();
      }
    });

    test('turning required on shows how many terms lack a value and asks to confirm', async ({
      adminPage,
    }) => {
      await visitTerm(adminPage, requiredParent);
      await adminPage.getByTestId(`edit-property-${requiredName}`).click();
      await adminPage.getByTestId('property-required').click();

      await adminPage.getByTestId('property-value-input').fill(PARENT_VALUE);

      const impactResponse = waitForResponseWithStatus(
        adminPage,
        (response) =>
          response.request().method() === 'GET' &&
          response
            .url()
            .includes(`/propertyDefinitions/${requiredName}/impact`),
        200
      );
      await adminPage.getByTestId('property-save').click();
      await impactResponse;

      await expect(
        adminPage.getByTestId('property-impact-required')
      ).toContainText('no value for this property');

      const patchResponse = waitForResponseWithStatus(
        adminPage,
        (response) => isTermRequest(response, 'PATCH'),
        200
      );
      await adminPage.getByTestId('property-impact-confirm').click();
      await patchResponse;

      await expect(adminPage.getByTestId('property-save')).toBeHidden();

      await expect(
        adminPage.getByTestId(`glossary-term-property-required-${requiredName}`)
      ).toBeVisible();
    });

    test('the child shows a Missing required marker until it has a value', async ({
      adminPage,
    }) => {
      await visitTerm(adminPage, requiredChild);

      await expect(
        adminPage.getByTestId(`glossary-term-property-missing-${requiredName}`)
      ).toHaveText('Missing required');
      await expect(
        adminPage.getByTestId('glossary-term-properties-summary')
      ).toContainText('1 required missing');

      await adminPage.getByTestId(`edit-property-${requiredName}`).click();
      await adminPage.getByTestId('property-save').click();

      await expect(
        adminPage.getByText('A value is required.', { exact: false })
      ).toBeVisible();

      await adminPage.getByTestId('property-value-input').fill(CHILD_VALUE);
      await savePropertyModal(adminPage);

      await expect(getValueCell(adminPage, requiredName)).toHaveText(
        CHILD_VALUE
      );
      await expect(
        adminPage.getByTestId(`glossary-term-property-missing-${requiredName}`)
      ).toBeHidden();
    });
  });

  test.describe('glossary properties', () => {
    test.describe.configure({ mode: 'serial' });

    const glossaryProperty = newPropertyName('Region');

    test.afterAll(async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      try {
        await clearGlossaryProperties(apiContext);
        await clearTermProperties(apiContext, parentTerm);
      } finally {
        await afterAction();
      }
    });

    test('declares a definition on the glossary with no value and no child-terms switch', async ({
      adminPage,
    }) => {
      await visitGlossary(adminPage, { hasProperties: false });
      await adminPage.getByTestId('add-property-button').click();

      await expect(adminPage.getByTestId('property-value-input')).toBeHidden();
      await expect(adminPage.getByTestId('property-inheritable')).toBeHidden();
      await expect(adminPage.getByTestId('property-required')).toBeVisible();

      await adminPage.getByTestId('property-name-input').fill(glossaryProperty);
      await savePropertyModal(adminPage, { path: 'glossaries' });

      await expect(getPropertyRow(adminPage, glossaryProperty)).toBeVisible();
      await expect(getValueCell(adminPage, glossaryProperty)).toBeHidden();
    });

    test('every term shows it as coming from the glossary, with no value', async ({
      adminPage,
    }) => {
      await visitTerm(adminPage, childTerm);

      await expect(getPropertyRow(adminPage, glossaryProperty)).toContainText(
        'From glossary'
      );
      await expect(getValueCell(adminPage, glossaryProperty)).toHaveText(
        'No value'
      );
    });

    test('a value set on the parent is not inherited by the child', async ({
      adminPage,
    }) => {
      await visitTerm(adminPage, parentTerm);
      await adminPage.getByTestId(`edit-property-${glossaryProperty}`).click();
      await adminPage.getByTestId('property-value-input').fill(PARENT_VALUE);
      await savePropertyModal(adminPage);

      await expect(getValueCell(adminPage, glossaryProperty)).toHaveText(
        PARENT_VALUE
      );

      await visitTerm(adminPage, childTerm);

      await expect(getValueCell(adminPage, glossaryProperty)).toHaveText(
        'No value'
      );
    });

    test('deleting the glossary definition reads the impact from the glossary endpoint', async ({
      adminPage,
    }) => {
      await visitGlossary(adminPage);

      const impactResponse = waitForResponseWithStatus(
        adminPage,
        (response) =>
          response.request().method() === 'GET' &&
          response
            .url()
            .includes(
              `/api/v1/glossaries/${glossary.responseData.id}/propertyDefinitions/${glossaryProperty}/impact`
            ),
        200
      );
      await adminPage
        .getByTestId(`delete-property-${glossaryProperty}`)
        .click();
      await impactResponse;

      await expect(adminPage.getByTestId('delete-modal')).toContainText(
        parentTerm.responseData.fullyQualifiedName
      );

      const deleteResponse = waitForResponseWithStatus(
        adminPage,
        (response) => isRequest(response, 'glossaries', 'PATCH'),
        200
      );
      await adminPage.getByTestId('confirm-button').click();
      await deleteResponse;

      await expect(getPropertyRow(adminPage, glossaryProperty)).toBeHidden();
    });
  });

  test.describe('create form', () => {
    const glossaryRequired = newPropertyName('Steward');
    const parentOnly = newPropertyName('Region');
    const addedName = newPropertyName('Tier');
    const createdTerm = new GlossaryTerm(glossary, undefined, undefined);

    test.beforeAll(async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      try {
        await seedTermProperty(apiContext, parentTerm, parentOnly);
        await seedGlossaryProperty(apiContext, glossaryRequired, {
          required: true,
        });
      } finally {
        await afterAction();
      }
    });

    test.afterAll(async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      try {
        await clearGlossaryProperties(apiContext);
        await clearTermProperties(apiContext, childTerm);
        await clearTermProperties(apiContext, parentTerm);
      } finally {
        await afterAction();
      }
    });

    test('lists what a child term gets without any value to override, and blocks until required values are filled', async ({
      adminPage,
    }) => {
      await visitTerm(adminPage, parentTerm);
      await openAddMenuItem(adminPage, /Child term/);
      const form = await waitForGlossaryTermForm(
        adminPage,
        'Add Glossary Term'
      );

      await expect(
        form.getByTestId(`inherited-property-${parentOnly}`)
      ).toContainText(parentTerm.responseData.displayName);
      await expect(
        form.getByTestId(`inherited-property-${glossaryRequired}`)
      ).toContainText('From glossary');
      await expect(form.getByText('Overridden')).toBeHidden();
      await expect(
        form.getByTestId(`override-inherited-${parentOnly}`)
      ).toBeHidden();

      await fillGlossaryTermForm(adminPage, form, {
        name: createdTerm.data.name,
        displayName: createdTerm.data.displayName,
        description: 'Child term created with properties',
      });

      await adminPage.getByTestId('save-glossary-term').press('Enter');

      await expect(
        form.getByText('A value is required.', { exact: false })
      ).toBeVisible();
      await expect(adminPage.getByTestId('glossary-term-drawer')).toBeVisible();

      await form
        .getByTestId(`inherited-value-${glossaryRequired}`)
        .fill(CHILD_VALUE);
      await form.getByTestId('add-property-row').click();
      await form.getByTestId('property-name-0').fill(addedName);
      await form.getByTestId('property-value-0').fill(PARENT_VALUE);

      const response = await saveGlossaryTermForm(adminPage, 'create');

      const payload = response.request().postDataJSON();
      expect(payload.propertyDefinitions).toEqual([
        expect.objectContaining({ name: addedName, datatype: 'string' }),
      ]);
      expect(payload.propertyValues).toEqual({
        [addedName]: [PARENT_VALUE],
        [glossaryRequired]: [CHILD_VALUE],
      });

      createdTerm.responseData = await response.json();
      await visitTerm(adminPage, createdTerm);

      await expect(getValueCell(adminPage, glossaryRequired)).toHaveText(
        CHILD_VALUE
      );
      await expect(getValueCell(adminPage, parentOnly)).toHaveText('No value');
      await expect(getPropertyRow(adminPage, addedName)).toContainText(
        'Defined here'
      );
    });

    test('a top-level term gets the glossary definitions in its create form', async ({
      adminPage,
    }) => {
      await visitGlossary(adminPage);
      await adminPage.getByTestId('add-new-tag-button-header').click();
      const form = await waitForGlossaryTermForm(
        adminPage,
        'Add Glossary Term'
      );

      await expect(
        form.getByTestId(`inherited-property-${glossaryRequired}`)
      ).toContainText('From glossary');
      await expect(
        form.getByTestId(`inherited-property-${parentOnly}`)
      ).toBeHidden();
    });

    test('picks a property type with the keyboard in the add modal', async ({
      adminPage,
    }) => {
      await visitTerm(adminPage, parentTerm);
      await adminPage.getByTestId('add-property-button').click();

      const types = adminPage.getByRole('radiogroup', { name: 'Type' });
      await types.getByRole('radio', { name: 'Text', exact: true }).focus();
      await adminPage.keyboard.press('ArrowRight');

      await expect(
        types.getByRole('radio', { name: 'Long text' })
      ).toBeChecked();
      await expect(types.getByRole('radio')).toHaveCount(8);
      await expect(
        types.getByRole('radio', { name: 'Long text' })
      ).toBeVisible();
      await expect(
        types.getByRole('radio', { name: 'Reference' })
      ).toBeVisible();
    });

    test('blocks submit while a new property row has no name', async ({
      adminPage,
    }) => {
      await visitTerm(adminPage, parentTerm);
      await openAddMenuItem(adminPage, /Child term/);
      const form = await waitForGlossaryTermForm(
        adminPage,
        'Add Glossary Term'
      );

      await form.getByTestId('add-property-row').click();
      await form.getByTestId('property-value-0').fill(CHILD_VALUE);
      await chooseSelectOption(
        form.getByTestId('property-type-0'),
        adminPage.getByRole('option', { name: 'Number', exact: true })
      );
      await adminPage.getByTestId('save-glossary-term').press('Enter');

      await expect(adminPage.getByTestId('glossary-term-drawer')).toBeVisible();
    });
  });

  test.describe('server refusal', () => {
    const requiredName = newPropertyName('Owner');

    test.beforeAll(async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      try {
        await seedGlossaryProperty(apiContext, requiredName, {
          required: true,
        });
      } finally {
        await afterAction();
      }
    });

    test.afterAll(async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      try {
        await clearGlossaryProperties(apiContext);
      } finally {
        await afterAction();
      }
    });

    test('shows the message naming the missing required property when a save is refused', async ({
      adminPage,
    }) => {
      await visitTerm(adminPage, childTerm);
      await adminPage.getByTestId('add-property-button').click();
      await adminPage
        .getByTestId('property-name-input')
        .fill(newPropertyName('Extra'));

      const refused = adminPage.waitForResponse(
        (response) =>
          isTermRequest(response, 'PATCH') && response.status() === 400
      );
      await adminPage.getByTestId('property-save').click();
      await refused;

      await expect(
        adminPage.getByText('required properties', { exact: false })
      ).toContainText(requiredName);
    });
  });

  test.describe('markdown and entity reference values', () => {
    test.describe.configure({ mode: 'serial' });

    const markdownName = newPropertyName('Notes');
    const referenceName = newPropertyName('Contact');

    test.afterAll(async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      try {
        await clearTermProperties(apiContext, parentTerm);
      } finally {
        await afterAction();
      }
    });

    test('stores a markdown value from the rich text editor', async ({
      adminPage,
    }) => {
      await visitTerm(adminPage, parentTerm, { hasProperties: false });
      await adminPage.getByTestId('add-property-button').click();

      await adminPage.getByTestId('property-name-input').fill(markdownName);
      await chooseDatatype(adminPage, 'markdown');
      await adminPage
        .getByTestId('property-value-input')
        .locator('[contenteditable="true"]')
        .fill('**Bold** note');
      await savePropertyModal(adminPage);

      await expect(getValueCell(adminPage, markdownName)).toContainText('Bold');
    });

    test(
      'stores an entity reference picked from search',
      migratedTo.browser(
        'src/test/browser/glossary/GlossaryTermPropertyPickers.browser.test.tsx'
      ),
      async ({ adminPage }) => {
        await visitTerm(adminPage, parentTerm);
        await adminPage.getByTestId('add-property-button').click();

        await adminPage.getByTestId('property-name-input').fill(referenceName);
        await chooseDatatype(adminPage, 'entityReference');
        await revealPicker(adminPage, 'property-entity-types-input');
        await adminPage
          .getByTestId('property-entity-types-input')
          .getByRole('combobox')
          .click();
        await adminPage
          .getByRole('option', { name: 'User', exact: true })
          .click();
        await adminPage.keyboard.press('Escape');

        await revealPicker(adminPage, 'property-value-input');
        await adminPage
          .getByTestId('property-value-input')
          .getByRole('combobox')
          .click();
        await adminPage.keyboard.type('admin');
        const option = adminPage.getByRole('option', {
          name: 'admin',
          exact: true,
        });
        await expect(option).toBeVisible();
        await option.click();
        await adminPage.keyboard.press('Escape');
        await savePropertyModal(adminPage);

        await expect(getValueCell(adminPage, referenceName)).toContainText(
          'admin'
        );
      }
    );
  });

  test.describe('permissions', () => {
    const sharedName = newPropertyName('Owner');

    test.beforeAll(async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      try {
        await seedTermProperty(
          apiContext,
          parentTerm,
          sharedName,
          PARENT_VALUE
        );
      } finally {
        await afterAction();
      }
    });

    test.afterAll(async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      try {
        await clearTermProperties(apiContext, parentTerm);
        await clearGlossaryProperties(apiContext);
      } finally {
        await afterAction();
      }
    });

    test('a data consumer sees the properties read-only', async ({
      dataConsumerPage,
    }) => {
      await visitTerm(dataConsumerPage, parentTerm);

      await expect(getValueCell(dataConsumerPage, sharedName)).toHaveText(
        PARENT_VALUE
      );
      await expect(
        dataConsumerPage.getByTestId('add-property-button')
      ).toBeHidden();
      await expect(
        dataConsumerPage.getByTestId(`edit-property-${sharedName}`)
      ).toBeHidden();
      await expect(
        dataConsumerPage.getByTestId(`delete-property-${sharedName}`)
      ).toBeHidden();
    });

    test('a view-only user sees the properties read-only', async ({
      viewOnlyPage,
    }) => {
      await visitTerm(viewOnlyPage, parentTerm);

      await expect(getPropertyRow(viewOnlyPage, sharedName)).toBeVisible();
      await expect(
        viewOnlyPage.getByTestId('add-property-button')
      ).toBeHidden();
      await expect(
        viewOnlyPage.getByTestId(`edit-property-${sharedName}`)
      ).toBeHidden();
    });

    test.describe('a user granted only EditPropertyValues', () => {
      // The seeded role pages cannot express this policy, so the test mints its own user.
      const valueEditor = new UserClass();

      test.beforeAll(async ({ browser }) => {
        const { apiContext, afterAction } = await performAdminLogin(browser);
        try {
          await valueEditor.create(apiContext, false);
          await valueEditor.setCustomRulePolicy(
            apiContext,
            rules(['EditPropertyValues']),
            'PW%Edit-Property-Values'
          );
        } finally {
          await afterAction();
        }
      });

      test.afterAll(async ({ browser }) => {
        const { apiContext, afterAction } = await performAdminLogin(browser);
        try {
          await valueEditor.delete(apiContext);
        } finally {
          await afterAction();
        }
      });

      test('fills a value but cannot add or delete a property', async ({
        browser,
      }) => {
        const page = await browser.newPage();
        try {
          await valueEditor.signIn(page);

          await visitTerm(page, childTerm);
          await expect(page.getByTestId('add-property-button')).toBeHidden();
          await expect(page.getByTestId('edit-description')).toBeHidden();
          await expect(
            page.getByTestId(`delete-property-${sharedName}`)
          ).toBeHidden();

          await page.getByTestId(`edit-property-${sharedName}`).click();
          await page.getByTestId('property-value-input').fill(CHILD_VALUE);
          await savePropertyModal(page);

          await expect(getValueCell(page, sharedName)).toHaveText(CHILD_VALUE);
        } finally {
          await page.close();
        }
      });
    });

    test.describe('a user granted only CreateProperty', () => {
      const propertyCreator = new UserClass();

      test.beforeAll(async ({ browser }) => {
        const { apiContext, afterAction } = await performAdminLogin(browser);
        try {
          await propertyCreator.create(apiContext, false);
          await propertyCreator.setCustomRulePolicy(
            apiContext,
            rules(['CreateProperty'], ['glossary', 'glossaryTerm']),
            'PW%Create-Property'
          );
        } finally {
          await afterAction();
        }
      });

      test.afterAll(async ({ browser }) => {
        const { apiContext, afterAction } = await performAdminLogin(browser);
        try {
          await propertyCreator.delete(apiContext);
        } finally {
          await afterAction();
        }
      });

      test('can declare a property on a term and on the glossary, with no value editing', async ({
        browser,
      }) => {
        const page = await browser.newPage();
        const termProperty = newPropertyName('Added');
        const glossaryProperty = newPropertyName('Scope');
        try {
          await propertyCreator.signIn(page);

          await visitTerm(page, parentTerm);
          await expect(
            page.getByTestId(`edit-property-${sharedName}`)
          ).toBeHidden();
          await page.getByTestId('add-property-button').click();
          await expect(page.getByTestId('property-value-input')).toBeHidden();
          await page.getByTestId('property-name-input').fill(termProperty);
          await savePropertyModal(page);
          await expect(getPropertyRow(page, termProperty)).toContainText(
            'Defined here'
          );

          await visitGlossary(page, { hasProperties: false });
          await page.getByTestId('add-property-button').click();
          await page.getByTestId('property-name-input').fill(glossaryProperty);
          await savePropertyModal(page, { path: 'glossaries' });
          await expect(getPropertyRow(page, glossaryProperty)).toBeVisible();
        } finally {
          await page.close();
        }
      });
    });
  });
});
