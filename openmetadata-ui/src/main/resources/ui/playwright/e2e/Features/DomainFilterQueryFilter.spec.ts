/*
 *  Copyright 2025 Collate.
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

import base, { Page } from '@playwright/test';
import { EXTENDED_TEST_TIMEOUT } from '../../constant/common';
import { Domain } from '../../support/domain/Domain';
import { SubDomain } from '../../support/domain/SubDomain';
import { TableClass } from '../../support/entity/TableClass';
import { UserClass } from '../../support/user/UserClass';
import { performAdminLogin } from '../../utils/admin';
import { getApiContext, redirectToExplorePage, uuid } from '../../utils/common';
import {
  assignDomainToEntity,
  clearPersistedDomain,
  searchAndExpectEntityNotVisible,
  searchAndExpectEntityVisible,
  selectDomainFromNavbar,
} from '../../utils/domain';
import { waitForAllLoadersToDisappear } from '../../utils/entity';
import { performUserLogin } from '../../utils/user';

// The navbar pick is persisted per user. Run as a dedicated admin so picks never leak into other
// specs' list views, run this file sequentially so its own picks do not clobber each other, and
// clear the pick after every test.
const domainAdmin = new UserClass(undefined, true);

const test = base.extend<{ page: Page }>({
  page: async ({ browser }, use) => {
    const { page, apiContext, afterAction } = await performUserLogin(
      browser,
      domainAdmin
    );
    await use(page);
    await clearPersistedDomain(apiContext);
    await afterAction();
  },
});

test.describe.configure({ mode: 'default' });

test.beforeAll(async ({ browser }) => {
  const { apiContext, afterAction } = await performAdminLogin(browser);
  await domainAdmin.create(apiContext);
  await afterAction();
});

test.afterAll(async ({ browser }) => {
  const { apiContext, afterAction } = await performAdminLogin(browser);
  await domainAdmin.delete(apiContext);
  await afterAction();
});

test.describe('Domain Filter - User Behavior Tests', () => {
  // API fixture build needs more than the 60s default.
  test.describe.configure({ timeout: EXTENDED_TEST_TIMEOUT });

  test('Domain filter should use exact match and prefix with dot to prevent false positives', async ({
    page,
  }) => {
    const { afterAction, apiContext } = await getApiContext(page);

    // One name extends the other without a dot: a bare prefix match on the
    // picked FQN would wrongly include the second domain's assets.
    const prefix = `PW_Engineering_${uuid()}`;
    const domainNamed = (name: string) =>
      new Domain({
        name,
        displayName: name,
        description: 'playwright domain description',
        domainType: 'Aggregate',
        fullyQualifiedName: name,
      });
    const engineeringDomain = domainNamed(prefix);
    const engineering123Domain = domainNamed(`${prefix}123`);

    const engineeringTable = new TableClass();
    const engineering123Table = new TableClass();
    const engineeringDataTable = new TableClass();

    let engineeringDataSubDomain: SubDomain | undefined;

    try {
      await engineeringDomain.create(apiContext);
      await engineering123Domain.create(apiContext);

      engineeringDataSubDomain = new SubDomain(engineeringDomain);
      await engineeringDataSubDomain.create(apiContext);

      await engineeringTable.create(apiContext);
      await engineering123Table.create(apiContext);
      await engineeringDataTable.create(apiContext);

      await assignDomainToEntity(
        apiContext,
        engineeringTable,
        engineeringDomain
      );
      await assignDomainToEntity(
        apiContext,
        engineering123Table,
        engineering123Domain
      );
      await assignDomainToEntity(
        apiContext,
        engineeringDataTable,
        engineeringDataSubDomain
      );

      await redirectToExplorePage(page);
      await waitForAllLoadersToDisappear(page);

      await selectDomainFromNavbar(page, engineeringDomain.responseData);

      await searchAndExpectEntityVisible(page, engineeringTable);
      await searchAndExpectEntityVisible(page, engineeringDataTable);
      await searchAndExpectEntityNotVisible(page, engineering123Table);
    } finally {
      await engineeringTable.delete(apiContext);
      await engineering123Table.delete(apiContext);
      await engineeringDataTable.delete(apiContext);
      if (engineeringDataSubDomain) {
        await engineeringDataSubDomain.delete(apiContext);
      }
      await engineeringDomain.delete(apiContext);
      await engineering123Domain.delete(apiContext);
      await afterAction();
    }
  });
});
