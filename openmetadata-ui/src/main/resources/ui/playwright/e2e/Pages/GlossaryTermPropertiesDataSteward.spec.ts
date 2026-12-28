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

import { Page } from '@playwright/test';
import { Glossary } from '../../support/glossary/Glossary';
import { GlossaryTerm } from '../../support/glossary/GlossaryTerm';
import { UserClass } from '../../support/user/UserClass';
import { performAdminLogin } from '../../utils/admin';
import { uuid } from '../../utils/common';
import { waitForAllLoadersToDisappear } from '../../utils/entity';
import {
  createDataStewardUser,
  expect,
  test as base,
} from '../../utils/glossaryApi';
import { waitForResponseWithStatus } from '../../utils/waitHelpers';

const glossary = new Glossary();
const parentTerm = new GlossaryTerm(glossary);
const childTerm = new GlossaryTerm(glossary);
let steward: UserClass;

// Signed in as a user holding the system Data Steward role itself, not the fixture's copy of its policy.
const test = base.extend<{ stewardPage: Page }>({
  stewardPage: async ({ browser }, use) => {
    const page = await browser.newPage();
    try {
      await steward.signIn(page);
      await use(page);
    } finally {
      await page.close();
    }
  },
});

const TERM_PROPERTY = `Steward${uuid()}`;
const GLOSSARY_PROPERTY = `Scope${uuid()}`;
const OWN_PROPERTY = `Own${uuid()}`;
const VALUE = 'Filled by a data steward';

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
  await page.goto(
    `/glossary/${encodeURIComponent(term.responseData.fullyQualifiedName)}`
  );
  await termResponse;
  await waitForAllLoadersToDisappear(page);

  await expect(page.getByTestId('entity-header-display-name')).toHaveText(
    term.responseData.displayName
  );
  await expect(page.getByTestId('glossary-term-properties')).toBeVisible();
};

test.describe('Data Steward and glossary term properties', () => {
  test.describe.configure({ mode: 'serial' });

  test.beforeAll(async ({ browser }) => {
    test.setTimeout(test.info().timeout * 3);
    const { apiContext, afterAction } = await performAdminLogin(browser);
    try {
      steward = await createDataStewardUser(apiContext);
      await glossary.create(apiContext);
      await glossary.patch(apiContext, [
        {
          op: 'add',
          path: '/propertyDefinitions',
          value: [
            {
              name: GLOSSARY_PROPERTY,
              displayName: GLOSSARY_PROPERTY,
              datatype: 'string',
            },
          ],
        },
      ]);
      await parentTerm.create(apiContext);
      await parentTerm.patch(apiContext, [
        {
          op: 'add',
          path: '/propertyDefinitions',
          value: [
            {
              name: TERM_PROPERTY,
              displayName: TERM_PROPERTY,
              datatype: 'string',
            },
          ],
        },
      ]);
      childTerm.data.parent = parentTerm.responseData.fullyQualifiedName;
      await childTerm.create(apiContext);
      await childTerm.patch(apiContext, [
        {
          op: 'add',
          path: '/propertyDefinitions',
          value: [
            {
              name: OWN_PROPERTY,
              displayName: OWN_PROPERTY,
              datatype: 'string',
            },
          ],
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
      await steward.delete(apiContext);
    } finally {
      await afterAction();
    }
  });

  test('is not offered the controls that add or delete a definition', async ({
    stewardPage,
  }) => {
    await visitTerm(stewardPage, parentTerm);

    await expect(
      stewardPage.getByTestId(`glossary-term-property-${TERM_PROPERTY}`)
    ).toBeVisible();
    await expect(stewardPage.getByTestId('add-property-button')).toBeHidden();
    await expect(
      stewardPage.getByTestId(`delete-property-${TERM_PROPERTY}`)
    ).toBeHidden();
    await expect(
      stewardPage.getByTestId(`delete-property-${GLOSSARY_PROPERTY}`)
    ).toBeHidden();
  });

  test('fills a value on a term, for a definition of the term and for an inherited one', async ({
    stewardPage,
  }) => {
    await visitTerm(stewardPage, childTerm);

    await expect(stewardPage.getByTestId('add-property-button')).toBeHidden();
    await expect(
      stewardPage.getByTestId(`delete-property-${OWN_PROPERTY}`)
    ).toBeHidden();

    const fillValue = async (name: string) => {
      const patchResponse = waitForResponseWithStatus(
        stewardPage,
        (response) =>
          response.url().includes('/api/v1/glossaryTerms/') &&
          response.request().method() === 'PATCH',
        200
      );
      await stewardPage.getByTestId(`edit-property-${name}`).click();
      await stewardPage.getByTestId('property-value-input').fill(VALUE);
      await stewardPage.getByTestId('property-save').click();
      await patchResponse;
      await expect(stewardPage.getByTestId('property-save')).toBeHidden();
    };

    await fillValue(OWN_PROPERTY);
    await fillValue(TERM_PROPERTY);
    await fillValue(GLOSSARY_PROPERTY);

    await stewardPage.reload();
    await waitForAllLoadersToDisappear(stewardPage);

    for (const name of [OWN_PROPERTY, TERM_PROPERTY, GLOSSARY_PROPERTY]) {
      await expect(
        stewardPage.getByTestId(`glossary-term-property-value-${name}`)
      ).toHaveText(VALUE);
    }
  });

  test('sees the glossary definitions without the control to add one', async ({
    stewardPage,
  }) => {
    await stewardPage.goto(
      `/glossary/${encodeURIComponent(
        glossary.responseData.fullyQualifiedName
      )}`
    );
    await waitForAllLoadersToDisappear(stewardPage);

    await expect(stewardPage.getByTestId('glossary-properties')).toBeVisible();
    await expect(
      stewardPage.getByTestId(`glossary-term-property-${GLOSSARY_PROPERTY}`)
    ).toBeVisible();
    await expect(stewardPage.getByTestId('add-property-button')).toBeHidden();
    await expect(
      stewardPage.getByTestId(`delete-property-${GLOSSARY_PROPERTY}`)
    ).toBeHidden();
  });
});
