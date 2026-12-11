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

import { Browser, expect, Page } from '@playwright/test';
import { EntityClass } from '../../../support/entity/EntityClass';
import { ApiServiceClass } from '../../../support/entity/service/ApiServiceClass';
import { DashboardServiceClass } from '../../../support/entity/service/DashboardServiceClass';
import { DatabaseServiceClass } from '../../../support/entity/service/DatabaseServiceClass';
import { MessagingServiceClass } from '../../../support/entity/service/MessagingServiceClass';
import { MlmodelServiceClass } from '../../../support/entity/service/MlmodelServiceClass';
import { PipelineServiceClass } from '../../../support/entity/service/PipelineServiceClass';
import { SearchIndexServiceClass } from '../../../support/entity/service/SearchIndexServiceClass';
import { StorageServiceClass } from '../../../support/entity/service/StorageServiceClass';
import { migratedTo } from '../../../constant/migration';
import { test as baseTest } from '../../../support/fixtures/userPages';
import { UserClass } from '../../../support/user/UserClass';
import { performAdminLogin } from '../../../utils/admin';

import { waitForAllLoadersToDisappear } from '../../../utils/entity';
import { pickEntityMatrix } from '../../../utils/entityMatrix';
import {
  ALL_OPERATIONS,
  runCommonPermissionTests,
  runEntitySpecificPermissionTests,
  serviceEntityConfig,
} from '../../../utils/entityPermissionUtils';
import {
  assignRoleToUser,
  initializePermissions,
} from '../../../utils/permission';

const BROWSER_TEST = migratedTo.browser(
  'src/test/browser/entity-matrix/ServiceEntityPermissions.browser.test.tsx'
);

// Kept beside its only consumer: in constant/service.ts this map closed an
// import cycle (the service classes import that module), so whichever spec
// loaded a service class first left entries undefined for this one.
const SERVICE_ENTITIES = {
  'Api Service': ApiServiceClass,
  'Dashboard Service': DashboardServiceClass,
  'Database Service': DatabaseServiceClass,
  'Messaging Service': MessagingServiceClass,
  'Mlmodel Service': MlmodelServiceClass,
  'Pipeline Service': PipelineServiceClass,
  'SearchIndex Service': SearchIndexServiceClass,
  'Storage Service': StorageServiceClass,
} as const;

const testUser = new UserClass();

const test = baseTest.extend<{
  testUserPage: Page;
}>({
  testUserPage: async ({ browser }: { browser: Browser }, use) => {
    const context = await browser.newContext();
    const page = await context.newPage();
    await testUser.signIn(page);
    await use(page);
    await context.close();
  },
});

test.beforeAll('Setup pre-requests', async ({ browser }) => {
  const { apiContext, afterAction } = await performAdminLogin(browser);
  await testUser.create(apiContext);
  await afterAction();
});

test.afterAll('Cleanup user', async ({ browser }) => {
  const { apiContext, afterAction } = await performAdminLogin(browser);
  await testUser.delete(apiContext);
  await afterAction();
});

Object.entries(
  pickEntityMatrix(__filename, SERVICE_ENTITIES, {
    'Database Service': DatabaseServiceClass,
  })
).forEach(([entityType, EntityClass]) => {
  test.describe(`${entityType} Permissions`, () => {
    const entity = new EntityClass();
    const serviceConfig =
      serviceEntityConfig[entityType as keyof typeof serviceEntityConfig];

    test.beforeAll('Setup entity', async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      await entity.create(apiContext);
      await afterAction();
    });

    test.afterAll('Cleanup entity', async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      await entity.delete(apiContext);
      await afterAction();
    });

    test.describe('Allow permissions', () => {
      test.beforeAll('Initialize allow permissions', async ({ browser }) => {
        const { page, afterAction } = await performAdminLogin(browser, {
          navigate: true,
        });
        await initializePermissions(page, 'allow', ALL_OPERATIONS);
        await assignRoleToUser(page, testUser);
        await afterAction();
      });

      /**
       * Tests allow permissions for common service operations
       * @description Verifies that a user with allow permissions can perform all common operations on the service,
       * including EditDescription, EditOwners, EditTier, EditDisplayName, EditTags, EditGlossaryTerms,
       * EditCustomFields, and Delete operations
       */
      test(
        `${entityType} allow common operations permissions`,
        BROWSER_TEST,
        async ({ testUserPage }) => {
          test.slow(true);

          await runCommonPermissionTests(testUserPage, entity, 'allow');
        }
      );

      if (serviceConfig?.specificTest) {
        test(
          `${entityType} allow entity-specific permission operations`,
          BROWSER_TEST,
          async ({ testUserPage }) => {
            test.slow(true);

            await runEntitySpecificPermissionTests(
              testUserPage,
              entity,
              'allow',
              serviceConfig.specificTest as (
                page: Page,
                entity: EntityClass,
                effect: 'allow' | 'deny'
              ) => Promise<void>
            );
          }
        );
      }
    });

    test.describe('Allow Trigger permissions', () => {
      test.beforeAll(
        'Initialize Allow Trigger permissions',
        async ({ browser }) => {
          const { page, afterAction } = await performAdminLogin(browser, {
            navigate: true,
          });
          await initializePermissions(page, 'allow', ['Trigger']);
          await assignRoleToUser(page, testUser);
          await afterAction();
        }
      );

      test(
        'AutoPilot trigger button is visible with app and service Trigger permissions',
        BROWSER_TEST,
        async ({ testUserPage }) => {
          await entity.visitEntityPage(testUserPage);
          await waitForAllLoadersToDisappear(testUserPage);
          await expect(
            testUserPage.getByTestId('entity-header-name')
          ).toBeVisible();
          await expect(testUserPage.getByTestId('insights')).toBeVisible();

          await expect(
            testUserPage.getByTestId('trigger-auto-pilot-application-button')
          ).toBeVisible();
        }
      );
    });

    test.describe('Application-only Trigger permissions', () => {
      test.beforeAll(
        'Initialize application-only Trigger permissions',
        async ({ browser }) => {
          const { page, afterAction } = await performAdminLogin(browser, {
            navigate: true,
          });
          await initializePermissions(page, 'allow', ['Trigger'], ['app']);
          await assignRoleToUser(page, testUser);
          await afterAction();
        }
      );

      test(
        'AutoPilot trigger button is hidden without service Trigger permission',
        BROWSER_TEST,
        async ({ testUserPage }) => {
          const appPermissionResponse = testUserPage.waitForResponse(
            (response) =>
              response
                .url()
                .includes('/api/v1/permissions/app/name/AutoPilotApplication')
          );
          const servicePermissionResponse = testUserPage.waitForResponse(
            (response) =>
              response.url().includes('/api/v1/permissions/') &&
              response
                .url()
                .endsWith(`/name/${encodeURIComponent(entity.entity.name)}`)
          );

          await entity.visitEntityPage(testUserPage);
          const [appPermission, servicePermission] = await Promise.all([
            appPermissionResponse,
            servicePermissionResponse,
          ]);
          expect(appPermission.status()).toBe(200);
          expect(servicePermission.status()).toBe(200);
          await waitForAllLoadersToDisappear(testUserPage);
          await expect(
            testUserPage.getByTestId('entity-header-name')
          ).toBeVisible();
          await expect(testUserPage.getByTestId('insights')).toBeVisible();
          await expect(
            testUserPage.getByTestId('trigger-auto-pilot-application-button')
          ).toBeHidden();
        }
      );
    });

    test.describe('View only permissions', () => {
      test.beforeAll(
        'Initialize view-only permissions',
        async ({ browser }) => {
          const { page, afterAction } = await performAdminLogin(browser, {
            navigate: true,
          });
          await initializePermissions(page, 'allow', ['ViewAll'], ['app']);
          await assignRoleToUser(page, testUser);
          await afterAction();
        }
      );

      test(
        'AutoPilot trigger button is hidden with view-only permission',
        BROWSER_TEST,
        async ({ testUserPage }) => {
          await entity.visitEntityPage(testUserPage);
          await waitForAllLoadersToDisappear(testUserPage);
          await expect(
            testUserPage.getByTestId('entity-header-name')
          ).toBeVisible();
          await expect(testUserPage.getByTestId('insights')).toBeVisible();

          await expect(
            testUserPage.getByTestId('trigger-auto-pilot-application-button')
          ).not.toBeVisible();
        }
      );
    });

    test.describe('Deny Trigger permissions', () => {
      test.beforeAll(
        'Initialize Deny Trigger permissions',
        async ({ browser }) => {
          const { page, afterAction } = await performAdminLogin(browser, {
            navigate: true,
          });
          await initializePermissions(page, 'deny', ['Trigger'], ['app']);
          await assignRoleToUser(page, testUser);
          await afterAction();
        }
      );

      test(
        'AutoPilot trigger button is hidden with denied trigger permission',
        BROWSER_TEST,
        async ({ testUserPage }) => {
          await entity.visitEntityPage(testUserPage);
          await waitForAllLoadersToDisappear(testUserPage);
          await expect(
            testUserPage.getByTestId('entity-header-name')
          ).toBeVisible();
          await expect(testUserPage.getByTestId('insights')).toBeVisible();

          await expect(
            testUserPage.getByTestId('trigger-auto-pilot-application-button')
          ).not.toBeVisible();
        }
      );
    });

    test.describe('Deny permissions', () => {
      test.beforeAll('Initialize deny permissions', async ({ browser }) => {
        const { page, afterAction } = await performAdminLogin(browser, {
          navigate: true,
        });
        await initializePermissions(page, 'deny', ALL_OPERATIONS);
        await assignRoleToUser(page, testUser);
        await afterAction();
      });

      /**
       * Tests deny permissions for common service operations
       * @description Verifies that a user with deny permissions cannot perform common operations on the service,
       * including EditDescription, EditOwners, EditTier, EditDisplayName, EditTags, EditGlossaryTerms,
       * EditCustomFields, and Delete operations. UI elements for these actions should be hidden or disabled
       */
      test(
        `${entityType} deny common operations permissions`,
        BROWSER_TEST,
        async ({ testUserPage }) => {
          test.slow(true);

          await runCommonPermissionTests(testUserPage, entity, 'deny');
        }
      );

      if (serviceConfig?.specificTest) {
        test(
          `${entityType} deny entity-specific permission operations`,
          BROWSER_TEST,
          async ({ testUserPage }) => {
            test.slow(true);

            await runEntitySpecificPermissionTests(
              testUserPage,
              entity,
              'deny',
              serviceConfig.specificTest as (
                page: Page,
                entity: EntityClass,
                effect: 'allow' | 'deny'
              ) => Promise<void>
            );
          }
        );
      }
    });
  });
});
