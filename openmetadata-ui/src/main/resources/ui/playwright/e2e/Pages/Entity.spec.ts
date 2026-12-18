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
import { DatabaseServiceClass } from '../../support/entity/service/DatabaseServiceClass';
import { TableClass } from '../../support/entity/TableClass';
import { test as base } from '../../support/fixtures/base';
import { UserClass } from '../../support/user/UserClass';
import { createAdminApiContext } from '../../utils/admin';
import {
  getAuthContext,
  getToken,
  redirectToHomePage,
} from '../../utils/common';

const adminUser = new UserClass();
// softDeleteEntity counts and clicks the deleted table in its schema's
// listing, so that table must be alone in its own schema.
const deleteEntity = new TableClass({ service: new DatabaseServiceClass() });

const test = base.extend<{ page: Page }>({
  page: async ({ browser }, use) => {
    const adminPage = await browser.newPage({ storageState: undefined });
    await adminUser.signIn(adminPage);
    await use(adminPage);
    await adminPage.close();
  },
});

test.beforeAll('Setup pre-requests', async () => {
  const { apiContext, afterAction } = await createAdminApiContext();
  await adminUser.create(apiContext);
  await adminUser.setAdminRole(apiContext);
  await afterAction();
});

test.afterAll('Cleanup shared entities', async () => {
  const { apiContext, afterAction } = await createAdminApiContext();
  await adminUser.delete(apiContext);
  await afterAction();
});

/**
 * Tests entity deletion (soft and hard delete) on a real server: soft
 * deleting a table, then hard deleting it to remove it from the system. The
 * other entity types' deletes are BaseEntityIT#delete_async_soft_delete.
 */
test('Delete Table', async ({ page }) => {
  // increase timeout as it using single test for multiple steps
  test.slow(true);

  await redirectToHomePage(page);
  // get the token
  const token = await getToken(page);

  // create a new context with the token
  const apiContext = await getAuthContext(token);
  await deleteEntity.create(apiContext);
  await redirectToHomePage(page);
  await deleteEntity.visitEntityPage(page);

  await test.step('Soft delete', async () => {
    await deleteEntity.softDeleteEntity(
      page,
      deleteEntity.entity.name,
      deleteEntity.entityResponseData?.['displayName']
    );
  });

  await test.step('Hard delete', async () => {
    await deleteEntity.hardDeleteEntity(
      page,
      deleteEntity.entity.name,
      deleteEntity.entityResponseData?.['displayName']
    );
  });
});
