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
import { migratedTo } from '../../constant/migration';
import { FollowSupportedServices } from '../../constant/service';
import { DatabaseClass } from '../../support/entity/DatabaseClass';
import { DatabaseSchemaClass } from '../../support/entity/DatabaseSchemaClass';
import { ApiServiceClass } from '../../support/entity/service/ApiServiceClass';
import { DashboardServiceClass } from '../../support/entity/service/DashboardServiceClass';
import { DatabaseServiceClass } from '../../support/entity/service/DatabaseServiceClass';
import { DriveServiceClass } from '../../support/entity/service/DriveServiceClass';
import { MessagingServiceClass } from '../../support/entity/service/MessagingServiceClass';
import { MlmodelServiceClass } from '../../support/entity/service/MlmodelServiceClass';
import { PipelineServiceClass } from '../../support/entity/service/PipelineServiceClass';
import { SearchIndexServiceClass } from '../../support/entity/service/SearchIndexServiceClass';
import { StorageServiceClass } from '../../support/entity/service/StorageServiceClass';
import { test as base } from '../../support/fixtures/base';
import { UserClass } from '../../support/user/UserClass';
import { performAdminLogin } from '../../utils/admin';
import {
  getAuthContext,
  getToken,
  redirectToHomePage,
} from '../../utils/common';
import { pickEntityMatrix } from '../../utils/entityMatrix';

const entities = {
  'Api Service': ApiServiceClass,
  'Database Service': DatabaseServiceClass,
  'Dashboard Service': DashboardServiceClass,
  'Messaging Service': MessagingServiceClass,
  'Mlmodel Service': MlmodelServiceClass,
  'Pipeline Service': PipelineServiceClass,
  'Search Index Service': SearchIndexServiceClass,
  'Storage Service': StorageServiceClass,
  Database: DatabaseClass,
  'Database Schema': DatabaseSchemaClass,
  'Drive Service': DriveServiceClass,
} as const;

const BROWSER_TESTS =
  'src/test/browser/entity-matrix/ServiceEntity.*.browser.test.tsx';

/**
 * Where each delete's server half is asserted: soft delete, then restore (the
 * hard delete is BaseEntityIT#delete_entityAsAdmin_hardDelete_200, inherited
 * by each). Database and Database Schema delete through the async endpoint as
 * the UI does, via BaseEntityIT#delete_async_soft_delete (hard delete:
 * delete_async_with_recursive_hardDelete). Database Service stays unmarked as
 * the real-server delete flow.
 */
const DELETE_ITS: Record<string, string> = {
  'Api Service': 'APIServiceResourceIT#test_apiServiceSoftDeleteRestore',
  'Dashboard Service':
    'DashboardServiceResourceIT#test_dashboardServiceSoftDeleteRestore',
  'Messaging Service':
    'MessagingServiceResourceIT#test_messagingServiceSoftDeleteRestore',
  'Mlmodel Service':
    'MlModelServiceResourceIT#test_mlModelServiceSoftDeleteRestore',
  'Pipeline Service':
    'PipelineServiceResourceIT#test_pipelineServiceSoftDeleteRestore',
  'Search Index Service':
    'SearchServiceResourceIT#test_searchServiceSoftDeleteRestore',
  'Storage Service':
    'StorageServiceResourceIT#test_storageServiceSoftDeleteRestore',
  'Drive Service': 'DriveServiceResourceIT#test_driveServiceSoftDeleteRestore',
  Database: 'DatabaseResourceIT#delete_async_soft_delete',
  'Database Schema': 'DatabaseSchemaResourceIT#delete_async_soft_delete',
};

const adminUser = new UserClass();

const test = base.extend<{ page: Page }>({
  page: async ({ browser }, use) => {
    const adminPage = await browser.newPage();
    await adminUser.signIn(adminPage);
    await use(adminPage);
    await adminPage.close();
  },
});

test.beforeAll('Setup pre-requests', async ({ browser }) => {
  const { apiContext, afterAction } = await performAdminLogin(browser);
  await adminUser.create(apiContext);
  await adminUser.setAdminRole(apiContext);
  await afterAction();
});

Object.entries(
  pickEntityMatrix(__filename, entities, {
    'Database Service': DatabaseServiceClass,
  })
).forEach(([key, EntityClass]) => {
  const entity = new EntityClass();
  const deleteEntity = new EntityClass();

  test.describe(key, () => {
    test.describe.configure({ mode: 'default' });

    test.beforeAll('Setup pre-requests', async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);

      await entity.create(apiContext);
      await afterAction();
    });

    test.beforeEach('Visit entity details page', async ({ page }) => {
      await redirectToHomePage(page);
      await entity.visitEntityPage(page);
    });

    // Not migrated: it also checks the home page's followed-entities widget,
    // which reads the search index. Its UI half is in
    // src/test/browser/entity-matrix/ServiceFollowWidget.browser.test.tsx; the
    // server half (a follow reaching the search document) has no Java IT for
    // these types: EntityPageSearchIT's follow test covers data assets only.
    if (FollowSupportedServices.includes(entity.endpoint)) {
      /**
       * Tests follow and unfollow actions
       * @description Follows the service and then unfollows it to verify state changes
       */
      test(`Follow & Un-follow entity for Database Entity`, async ({
        page,
      }) => {
        test.slow(true);

        const entityName =
          entity.entityResponseData?.['displayName'] ?? entity.entity.name;
        await entity.followUnfollowEntity(page, entityName);
      });
    }

    test.afterAll('Cleanup', async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      await entity.delete(apiContext);
      await afterAction();
    });
  });

  /**
   * Tests service deletion
   * @description Soft deletes the service and then hard deletes it to remove it permanently
   */
  // Unmarked for Database Service (the genuine flow).
  const deleteMarker = DELETE_ITS[key]
    ? migratedTo.split(BROWSER_TESTS, DELETE_ITS[key])
    : {};

  test(`Delete ${key}`, deleteMarker, async ({ page }) => {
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
});

test.afterAll('Cleanup', async ({ browser }) => {
  const { apiContext, afterAction } = await performAdminLogin(browser);
  await adminUser.delete(apiContext);
  await afterAction();
});
