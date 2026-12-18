/*
 *  Copyright 2024 Collate.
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
import { TableClass } from '../../support/entity/TableClass';
import { test as base } from '../../support/fixtures/base';
import { UserClass } from '../../support/user/UserClass';
import { performAdminLogin } from '../../utils/admin';
import { redirectToHomePage } from '../../utils/common';

const user = new UserClass();

/**
 * One real-server follow per shipped role, on Table. The other types' follow is
 * the per-type `src/test/browser/entity-matrix/EntityFollowWidget` browser test
 * and EntityPageSearchIT#followedAssetIsInItsFollowersSearchUntilUnfollowed
 * (ADR:2026-12-16-ui-write-flows-and-shipped-role-checks-stay-in-playwright).
 */

// Create 2 page and authenticate 1 with admin and another with normal user
const test = base.extend<{
  page: Page;
}>({
  page: async ({ browser }, use) => {
    const page = await browser.newPage();
    await user.signIn(page);
    await use(page);
    await page.close();
  },
});

[TableClass].forEach((EntityClass) => {
  const entity = new EntityClass();

  test.describe(entity.getType(), () => {
    test.beforeAll('Setup pre-requests', async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);

      await user.create(apiContext);

      const dataStewardRoleResponse = await apiContext.get(
        '/api/v1/roles/name/DataSteward'
      );

      const dataStewardRole = await dataStewardRoleResponse.json();

      await user.patch({
        apiContext,
        patchData: [
          {
            op: 'add',
            path: '/roles/0',
            value: {
              id: dataStewardRole.id,
              type: 'role',
              name: dataStewardRole.name,
            },
          },
        ],
      });

      await entity.create(apiContext);
      await afterAction();
    });

    test.beforeEach('Visit entity details page', async ({ page }) => {
      await redirectToHomePage(page);
      await entity.visitEntityPage(page);
    });

    test(`Follow & Un-follow entity`, async ({ page }) => {
      test.slow(true);

      const entityName =
        entity.entityResponseData?.['displayName'] ?? entity.entity.name;
      await entity.followUnfollowEntity(page, entityName);
    });

    test.afterAll('Cleanup', async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      await user.delete(apiContext);
      await entity.delete(apiContext);
      await afterAction();
    });
  });
});
