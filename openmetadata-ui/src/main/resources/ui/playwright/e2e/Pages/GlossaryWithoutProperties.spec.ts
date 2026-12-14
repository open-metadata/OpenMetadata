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

import { APIRequestContext, Page } from '@playwright/test';
import { Glossary } from '../../support/glossary/Glossary';
import { GlossaryTerm } from '../../support/glossary/GlossaryTerm';
import { UserClass } from '../../support/user/UserClass';
import { performAdminLogin } from '../../utils/admin';
import { uuid } from '../../utils/common';
import { waitForAllLoadersToDisappear } from '../../utils/entity';
import {
  approveGlossaryTermTask,
  assignTagToGlossaryTerm,
  changeTermHierarchyFromModal,
  deleteGlossaryOrGlossaryTerm,
  renameGlossaryTerm,
} from '../../utils/glossary';
import { expect, test } from '../../utils/glossaryApi';
import {
  expectCleanImport,
  exportGlossaryCsv,
  importGlossaryCsv,
  parseCsv,
  serializeCsv,
} from '../../utils/glossaryCsv';
import {
  createGlossaryTermFromForm,
  editGlossaryTermFromForm,
} from '../../utils/glossaryForm';
import { waitForResponseWithStatus } from '../../utils/waitHelpers';

// A glossary that never declares a property: every assertion below is that the feature stays out of the way.
const glossary = new Glossary();
const parentTerm = new GlossaryTerm(glossary);
const childTerm = new GlossaryTerm(glossary);
const reviewer = new UserClass();
const reviewedGlossary = new Glossary();
const reviewedTerm = new GlossaryTerm(reviewedGlossary);

// Every test id the properties feature renders on a glossary, a term or a create form.
const PROPERTY_SURFACES = [
  'glossary-properties',
  'glossary-term-properties',
  'glossary-term-properties-summary',
  'glossary-term-properties-table',
  'glossary-term-properties-count',
  'glossary-term-properties-section',
  'add-property-row',
];

const termUrl = (term: GlossaryTerm) =>
  `/glossary/${encodeURIComponent(term.responseData.fullyQualifiedName)}`;

const glossaryUrl = (target: Glossary) =>
  `/glossary/${encodeURIComponent(target.responseData.fullyQualifiedName)}`;

const getTermByName = async (apiContext: APIRequestContext, fqn: string) =>
  apiContext
    .get(
      `/api/v1/glossaryTerms/name/${encodeURIComponent(
        fqn
      )}?fields=propertyValues,propertyDefinitions,effectiveProperties,parent,tags,owners&include=all`
    )
    .then((response) => response.json());

const expectNoPropertiesUi = async (page: Page) => {
  for (const testId of PROPERTY_SURFACES) {
    await expect(page.getByTestId(testId)).toHaveCount(0);
  }
  // The empty panel this replaced had no stable test id left to assert on, only its text.
  await expect(page.getByText('No properties yet.')).toHaveCount(0);
};

const visitTerm = async (page: Page, term: GlossaryTerm) => {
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
  await page.goto(termUrl(term));
  await termResponse;
  await waitForAllLoadersToDisappear(page);

  await expect(page.getByTestId('entity-header-display-name')).toHaveText(
    term.responseData.displayName
  );
  await expect(page.getByTestId('asset-description-container')).toBeVisible();
};

const visitGlossary = async (page: Page, target = glossary) => {
  await page.goto(glossaryUrl(target));
  await waitForAllLoadersToDisappear(page);

  await expect(page.getByTestId('entity-header-display-name')).toHaveText(
    target.responseData.displayName
  );
  await expect(page.getByTestId('glossary-terms-table')).toBeVisible();
};

test.describe('Glossary without properties behaves as before', () => {
  test.describe.configure({ mode: 'serial' });

  test.beforeAll(async ({ browser }) => {
    test.setTimeout(test.info().timeout * 3);
    const { apiContext, afterAction } = await performAdminLogin(browser);
    try {
      await glossary.create(apiContext);
      await parentTerm.create(apiContext);
      childTerm.data.parent = parentTerm.responseData.fullyQualifiedName;
      await childTerm.create(apiContext);

      await reviewer.create(apiContext);
      await reviewedGlossary.create(apiContext);
      await reviewedGlossary.patch(apiContext, [
        {
          op: 'add',
          path: '/reviewers/0',
          value: {
            id: reviewer.responseData.id,
            type: 'user',
            displayName: reviewer.responseData.displayName,
            fullyQualifiedName: reviewer.responseData.fullyQualifiedName,
            name: reviewer.responseData.name,
          },
        },
      ]);
      await reviewedTerm.create(apiContext);
    } finally {
      await afterAction();
    }
  });

  test.afterAll(async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    try {
      await glossary.delete(apiContext);
      await reviewedGlossary.delete(apiContext);
      await reviewer.delete(apiContext);
    } finally {
      await afterAction();
    }
  });

  test('the API returns no property fields for a term and a glossary with nothing in scope', async ({
    apiContext,
  }) => {
    const term = await getTermByName(
      apiContext,
      childTerm.responseData.fullyQualifiedName
    );

    expect(term.effectiveProperties).toBeUndefined();
    expect(term.propertyValues).toBeUndefined();
    expect(term.propertyDefinitions).toBeUndefined();

    const glossaryResponse = await apiContext.get(
      `/api/v1/glossaries/${glossary.responseData.id}?fields=propertyDefinitions`
    );

    expect((await glossaryResponse.json()).propertyDefinitions).toBeUndefined();
  });

  test('a data consumer sees no properties on a term or on the glossary', async ({
    dataConsumerPage,
  }) => {
    await visitTerm(dataConsumerPage, childTerm);
    await expectNoPropertiesUi(dataConsumerPage);
    await expect(
      dataConsumerPage.getByTestId('add-property-button')
    ).toHaveCount(0);

    await visitGlossary(dataConsumerPage);
    await expectNoPropertiesUi(dataConsumerPage);
    await expect(
      dataConsumerPage.getByTestId('add-property-button')
    ).toHaveCount(0);
  });

  test('a data steward, who may fill values, still sees nothing until a definition exists', async ({
    dataStewardPage,
  }) => {
    await visitTerm(dataStewardPage, childTerm);
    await expectNoPropertiesUi(dataStewardPage);
    await expect(
      dataStewardPage.getByTestId('add-property-button')
    ).toHaveCount(0);
  });

  test('an admin sees only the compact Add property link on a term and on the glossary', async ({
    adminPage,
  }) => {
    await visitTerm(adminPage, childTerm);
    await expect(adminPage.getByTestId('add-property-button')).toBeVisible();
    await expect(adminPage.getByTestId('add-property-button')).toHaveText(
      /Add property/i
    );
    await expectNoPropertiesUi(adminPage);

    await visitGlossary(adminPage);
    await expect(adminPage.getByTestId('add-property-button')).toBeVisible();
    await expectNoPropertiesUi(adminPage);
  });

  test('the term table has no Properties column', async ({ adminPage }) => {
    await visitGlossary(adminPage);

    const table = adminPage.getByTestId('glossary-terms-table');
    await expect(
      table.getByRole('columnheader', { name: 'Description' })
    ).toBeVisible();
    await expect(
      table.getByRole('columnheader', { name: 'Properties' })
    ).toHaveCount(0);
    await expect(
      adminPage.getByTestId(parentTerm.data.displayName)
    ).toBeVisible();
  });

  test('the create term form carries no properties and posts none', async ({
    adminPage,
  }) => {
    await visitGlossary(adminPage);

    const name = `NoProps${uuid()}`;
    const response = await createGlossaryTermFromForm(adminPage, {
      name,
      description: 'Created from the form of a glossary without properties.',
    });
    const created = await response.json();

    expect(response.status()).toBe(201);
    expect(response.request().postDataJSON()).not.toHaveProperty(
      'propertyValues'
    );
    expect(response.request().postDataJSON()).not.toHaveProperty(
      'propertyDefinitions'
    );
    expect(created.effectiveProperties).toBeUndefined();
    await expect(adminPage.getByTestId(name)).toBeVisible();
  });

  test('the add term form shows the compact link to an admin and nothing to the others', async ({
    adminPage,
    dataConsumerPage,
  }) => {
    await visitGlossary(adminPage);
    await adminPage.getByTestId('add-new-tag-button-header').click();
    await expect(adminPage.getByTestId('form-heading')).toHaveText(
      'Add Glossary Term'
    );
    await expect(adminPage.getByTestId('add-property-row')).toBeVisible();
    await expect(
      adminPage.getByTestId('glossary-term-properties-section')
    ).toHaveCount(0);
    await expect(adminPage.getByTestId('inherited-property-name')).toHaveCount(
      0
    );

    await visitGlossary(dataConsumerPage);
    await expect(
      dataConsumerPage.getByTestId('add-new-tag-button-header')
    ).toHaveCount(0);
  });

  test('editing the description, the owners and the tags writes no property field', async ({
    adminPage,
    apiContext,
  }) => {
    await visitGlossary(adminPage);

    const patch = await editGlossaryTermFromForm(
      adminPage,
      parentTerm.responseData.fullyQualifiedName,
      {
        description: `Edited ${uuid()}`,
        owners: [reviewer.getUserDisplayName()],
      }
    );
    const operations = patch.request().postDataJSON() as {
      path: string;
    }[];

    expect(patch.status()).toBe(200);
    expect(operations.length).toBeGreaterThan(0);
    for (const { path } of operations) {
      expect(path).not.toMatch(/propert/i);
    }

    await visitTerm(adminPage, parentTerm);
    await assignTagToGlossaryTerm(
      adminPage,
      'PersonalData.Personal',
      'Add',
      'glossary-term'
    );

    const stored = await getTermByName(
      apiContext,
      parentTerm.responseData.fullyQualifiedName
    );

    expect(stored.tags.map((tag: { tagFQN: string }) => tag.tagFQN)).toContain(
      'PersonalData.Personal'
    );
    expect(stored.owners).toHaveLength(1);
    expect(stored.effectiveProperties).toBeUndefined();
  });

  test('the version view of a term has no properties', async ({
    adminPage,
  }) => {
    await visitTerm(adminPage, childTerm);
    await adminPage.getByTestId('version-button').click();

    await expect(
      adminPage.getByTestId('versions-list-container')
    ).toBeVisible();
    await waitForAllLoadersToDisappear(adminPage);
    await expectNoPropertiesUi(adminPage);
    await expect(adminPage.getByTestId('add-property-button')).toHaveCount(0);
  });

  test('renaming a term keeps its page free of properties', async ({
    adminPage,
    apiContext,
  }) => {
    const term = new GlossaryTerm(glossary);
    await term.create(apiContext);

    await visitTerm(adminPage, term);
    const newName = `Renamed${uuid()}`;
    await renameGlossaryTerm(adminPage, term, newName);

    await expect(adminPage.getByTestId('entity-header-name')).toHaveText(
      newName
    );
    await expectNoPropertiesUi(adminPage);
  });

  test('moving a term under another term keeps the page free of properties', async ({
    adminPage,
    apiContext,
  }) => {
    const term = new GlossaryTerm(glossary);
    await term.create(apiContext);

    await visitTerm(adminPage, term);
    await changeTermHierarchyFromModal(
      adminPage,
      parentTerm.responseData.displayName,
      parentTerm.responseData.fullyQualifiedName
    );

    await expect
      .poll(async () => {
        const moved = await apiContext
          .get(`/api/v1/glossaryTerms/${term.responseData.id}?fields=parent`)
          .then((response) => response.json());

        return moved.parent?.fullyQualifiedName;
      })
      .toBe(parentTerm.responseData.fullyQualifiedName);
    await expectNoPropertiesUi(adminPage);
  });

  test('deleting a term from the page removes it and leaves its siblings alone', async ({
    adminPage,
    apiContext,
  }) => {
    const term = new GlossaryTerm(glossary);
    await term.create(apiContext);

    await visitTerm(adminPage, term);
    await deleteGlossaryOrGlossaryTerm(adminPage, term.responseData.name, true);

    await visitGlossary(adminPage);
    await expect(adminPage.getByTestId(term.data.displayName)).toHaveCount(0);
    await expect(
      adminPage.getByTestId(parentTerm.data.displayName)
    ).toBeVisible();
  });

  test('a soft-deleted term restores unchanged and its page still has no properties', async ({
    adminPage,
    apiContext,
  }) => {
    const term = new GlossaryTerm(glossary);
    await term.create(apiContext);

    const deleted = await apiContext.delete(
      `/api/v1/glossaryTerms/${term.responseData.id}`
    );
    expect(deleted.ok()).toBe(true);

    const restored = await apiContext.put('/api/v1/glossaryTerms/restore', {
      data: { id: term.responseData.id },
    });
    expect(restored.ok()).toBe(true);
    expect((await restored.json()).deleted).toBe(false);

    await visitTerm(adminPage, term);
    await expectNoPropertiesUi(adminPage);
    await expect(adminPage.getByTestId('add-property-button')).toBeVisible();
  });

  test('a reviewer approves a term of a glossary without properties', async ({
    browser,
    apiContext,
  }) => {
    test.slow();

    const page = await browser.newPage();
    try {
      await reviewer.signIn(page);
      await visitGlossary(page, reviewedGlossary);
      await approveGlossaryTermTask(page, reviewedTerm.data);

      await expect
        .poll(async () => {
          const term = await getTermByName(
            apiContext,
            reviewedTerm.responseData.fullyQualifiedName
          );

          return term.entityStatus;
        })
        .toBe('Approved');

      await visitTerm(page, reviewedTerm);
      await expectNoPropertiesUi(page);
      await expect(page.getByTestId('add-property-button')).toHaveCount(0);
    } finally {
      await page.close();
    }
  });

  test('the CSV export carries an empty properties column and re-importing it changes nothing', async ({
    apiContext,
  }) => {
    const before = await getTermByName(
      apiContext,
      childTerm.responseData.fullyQualifiedName
    );

    const csv = await exportGlossaryCsv(apiContext, glossary.responseData.name);
    const { headers, records } = parseCsv(csv);

    expect(headers.slice(-2)).toEqual(['extension', 'properties']);
    expect(records.length).toBeGreaterThanOrEqual(2);
    for (const record of records) {
      expect(record.properties).toBe('');
    }

    const result = await importGlossaryCsv(
      apiContext,
      glossary.responseData.name,
      csv
    );

    expectCleanImport(result);
    expect(result.numberOfRowsProcessed).toBe(records.length);

    const after = await getTermByName(
      apiContext,
      childTerm.responseData.fullyQualifiedName
    );

    expect(after.description).toBe(before.description);
    expect(after.effectiveProperties).toBeUndefined();
    expect(after.propertyValues).toBeUndefined();
  });

  test('a CSV file in the old format, without the properties column, still imports', async ({
    apiContext,
  }) => {
    const exported = parseCsv(
      await exportGlossaryCsv(apiContext, glossary.responseData.name)
    );
    const legacyHeaders = exported.headers.filter(
      (header) => header !== 'properties'
    );
    const renamed = exported.records.map((record) =>
      record.name === childTerm.responseData.name
        ? {
            ...record,
            description: `Imported without a properties column ${uuid()}`,
          }
        : record
    );
    const legacyCsv = serializeCsv(legacyHeaders, renamed);

    expect(legacyCsv.split('\n')[0]).not.toContain('properties');

    const result = await importGlossaryCsv(
      apiContext,
      glossary.responseData.name,
      legacyCsv
    );

    expectCleanImport(result);

    const after = await getTermByName(
      apiContext,
      childTerm.responseData.fullyQualifiedName
    );
    const changed = renamed.find(
      (record) => record.name === childTerm.responseData.name
    );

    expect(after.description).toBe(changed?.description);
    expect(after.effectiveProperties).toBeUndefined();
  });

  test('the glossary page still lists every term after the round trips', async ({
    adminPage,
  }) => {
    await visitGlossary(adminPage);

    await expect(
      adminPage.getByTestId(parentTerm.data.displayName)
    ).toBeVisible();
    await expectNoPropertiesUi(adminPage);
  });
});
