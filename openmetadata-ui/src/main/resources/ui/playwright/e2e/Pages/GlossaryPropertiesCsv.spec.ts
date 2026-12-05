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

import { APIRequestContext } from '@playwright/test';
import { Glossary } from '../../support/glossary/Glossary';
import { GlossaryTerm } from '../../support/glossary/GlossaryTerm';
import { performAdminLogin } from '../../utils/admin';
import { uuid } from '../../utils/common';
import { waitForAllLoadersToDisappear } from '../../utils/entity';
import { expect, test } from '../../utils/glossaryApi';
import {
  CsvRecord,
  expectCleanImport,
  exportGlossaryCsv,
  importGlossaryCsv,
  parseCsv,
  propertiesCell,
  serializeCsv,
} from '../../utils/glossaryCsv';
import { waitForResponseWithStatus } from '../../utils/waitHelpers';

const glossary = new Glossary();
const firstTerm = new GlossaryTerm(glossary);
const secondTerm = new GlossaryTerm(glossary);
const strictGlossary = new Glossary();

const PROPERTY = `Code${uuid()}`;
const FIRST_VALUE = 'A1';
const SECOND_VALUE = 'B2';

const definition = (name: string, required = false) => ({
  name,
  displayName: name,
  datatype: 'string',
  required,
});

const getTerm = async (apiContext: APIRequestContext, fqn: string) =>
  apiContext
    .get(
      `/api/v1/glossaryTerms/name/${encodeURIComponent(
        fqn
      )}?fields=propertyValues,effectiveProperties`
    )
    .then((response) => response);

const getValues = async (apiContext: APIRequestContext, term: GlossaryTerm) => {
  const response = await getTerm(
    apiContext,
    term.responseData.fullyQualifiedName
  );

  return (await response.json()).propertyValues;
};

const exportRecords = async (apiContext: APIRequestContext, target: Glossary) =>
  parseCsv(await exportGlossaryCsv(apiContext, target.responseData.name));

const recordOf = (records: CsvRecord[], term: GlossaryTerm) => {
  const record = records.find((row) => row.name === term.responseData.name);
  if (!record) {
    throw new Error(`The export has no row for ${term.responseData.name}`);
  }

  return record;
};

test.describe('Glossary CSV properties column', () => {
  test.describe.configure({ mode: 'serial' });

  test.beforeAll(async ({ browser }) => {
    test.setTimeout(test.info().timeout * 3);
    const { apiContext, afterAction } = await performAdminLogin(browser);
    try {
      await glossary.create(apiContext);
      await glossary.patch(apiContext, [
        {
          op: 'add',
          path: '/propertyDefinitions',
          value: [definition(PROPERTY)],
        },
      ]);
      await firstTerm.create(apiContext);
      await secondTerm.create(apiContext);
      await firstTerm.patch(apiContext, [
        {
          op: 'add',
          path: '/propertyValues',
          value: { [PROPERTY]: [FIRST_VALUE] },
        },
      ]);
      await secondTerm.patch(apiContext, [
        {
          op: 'add',
          path: '/propertyValues',
          value: { [PROPERTY]: [SECOND_VALUE] },
        },
      ]);

      await strictGlossary.create(apiContext);
      await strictGlossary.patch(apiContext, [
        {
          op: 'add',
          path: '/propertyDefinitions',
          value: [definition(PROPERTY, true)],
        },
      ]);
    } finally {
      await afterAction();
    }
  });

  test.afterAll(async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    try {
      await glossary.delete(apiContext);
      await strictGlossary.delete(apiContext);
    } finally {
      await afterAction();
    }
  });

  test('the export writes each term values in the trailing properties column', async ({
    apiContext,
  }) => {
    const { headers, records } = await exportRecords(apiContext, glossary);

    expect(headers.slice(-2)).toEqual(['extension', 'properties']);
    expect(recordOf(records, firstTerm).properties).toBe(
      propertiesCell({ [PROPERTY]: [FIRST_VALUE] })
    );
    expect(recordOf(records, secondTerm).properties).toBe(
      propertiesCell({ [PROPERTY]: [SECOND_VALUE] })
    );
  });

  test('re-importing the export unchanged keeps every value', async ({
    apiContext,
  }) => {
    const csv = await exportGlossaryCsv(apiContext, glossary.responseData.name);

    const result = await importGlossaryCsv(
      apiContext,
      glossary.responseData.name,
      csv
    );

    expectCleanImport(result);
    expect(await getValues(apiContext, firstTerm)).toEqual({
      [PROPERTY]: [FIRST_VALUE],
    });
    expect(await getValues(apiContext, secondTerm)).toEqual({
      [PROPERTY]: [SECOND_VALUE],
    });
  });

  test('importing a changed value applies it to that term only and the term page shows it', async ({
    adminPage,
    apiContext,
  }) => {
    const { headers, records } = await exportRecords(apiContext, glossary);
    const changed = 'Z9';
    const edited = records.map((record) =>
      record.name === firstTerm.responseData.name
        ? { ...record, properties: propertiesCell({ [PROPERTY]: [changed] }) }
        : record
    );

    const result = await importGlossaryCsv(
      apiContext,
      glossary.responseData.name,
      serializeCsv(headers, edited)
    );

    expectCleanImport(result);
    expect(await getValues(apiContext, firstTerm)).toEqual({
      [PROPERTY]: [changed],
    });
    expect(await getValues(apiContext, secondTerm)).toEqual({
      [PROPERTY]: [SECOND_VALUE],
    });

    const termResponse = waitForResponseWithStatus(
      adminPage,
      (response) =>
        response.request().method() === 'GET' &&
        response
          .url()
          .includes(
            `/api/v1/glossaryTerms/name/${encodeURIComponent(
              firstTerm.responseData.fullyQualifiedName
            )}`
          ),
      200
    );
    await adminPage.goto(
      `/glossary/${encodeURIComponent(
        firstTerm.responseData.fullyQualifiedName
      )}`
    );
    await termResponse;
    await waitForAllLoadersToDisappear(adminPage);

    await expect(
      adminPage.getByTestId(`glossary-term-property-value-${PROPERTY}`)
    ).toHaveText(changed);
  });

  test('a file without the properties column keeps the stored values', async ({
    apiContext,
  }) => {
    const { headers, records } = await exportRecords(apiContext, glossary);
    const description = `Imported without the column ${uuid()}`;
    const edited = records.map((record) =>
      record.name === secondTerm.responseData.name
        ? { ...record, description }
        : record
    );

    const result = await importGlossaryCsv(
      apiContext,
      glossary.responseData.name,
      serializeCsv(
        headers.filter((header) => header !== 'properties'),
        edited
      )
    );

    expectCleanImport(result);
    const response = await getTerm(
      apiContext,
      secondTerm.responseData.fullyQualifiedName
    );
    const stored = await response.json();

    expect(stored.description).toBe(description);
    expect(stored.propertyValues).toEqual({ [PROPERTY]: [SECOND_VALUE] });
  });

  test('an empty properties cell keeps the stored values', async ({
    apiContext,
  }) => {
    const { headers, records } = await exportRecords(apiContext, glossary);
    const description = `Imported with an empty cell ${uuid()}`;
    const edited = records.map((record) =>
      record.name === secondTerm.responseData.name
        ? { ...record, description, properties: '' }
        : record
    );

    const result = await importGlossaryCsv(
      apiContext,
      glossary.responseData.name,
      serializeCsv(headers, edited)
    );

    expectCleanImport(result);
    expect(await getValues(apiContext, secondTerm)).toEqual({
      [PROPERTY]: [SECOND_VALUE],
    });
  });

  test('a new term without a value for a required property fails its row and names the property', async ({
    apiContext,
  }) => {
    const { headers } = await exportRecords(apiContext, strictGlossary);
    const name = `Strict${uuid()}`;
    const row: CsvRecord = {
      name,
      displayName: name,
      description: 'A new term that leaves the required property empty.',
    };

    const failed = await importGlossaryCsv(
      apiContext,
      strictGlossary.responseData.name,
      serializeCsv(headers, [row])
    );

    expect(failed.numberOfRowsFailed).toBe(1);
    expect(failed.importResultsCsv).toContain(PROPERTY);

    const missing = await getTerm(
      apiContext,
      `${strictGlossary.responseData.fullyQualifiedName}.${name}`
    );

    expect(missing.status()).toBe(404);

    const passed = await importGlossaryCsv(
      apiContext,
      strictGlossary.responseData.name,
      serializeCsv(headers, [
        { ...row, properties: propertiesCell({ [PROPERTY]: ['Q1'] }) },
      ])
    );

    expectCleanImport(passed);

    const created = await getTerm(
      apiContext,
      `${strictGlossary.responseData.fullyQualifiedName}.${name}`
    );

    expect((await created.json()).propertyValues).toEqual({
      [PROPERTY]: ['Q1'],
    });
  });
});
