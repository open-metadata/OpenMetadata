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
import { COMMON_TIER_TAG } from '../../constant/common';
import { ApiEndpointClass } from '../../support/entity/ApiEndpointClass';
import { ChartClass } from '../../support/entity/ChartClass';
import { ContainerClass } from '../../support/entity/ContainerClass';
import { DashboardClass } from '../../support/entity/DashboardClass';
import { DashboardDataModelClass } from '../../support/entity/DashboardDataModelClass';
import { DirectoryClass } from '../../support/entity/DirectoryClass';
import { EntityDataClass } from '../../support/entity/EntityDataClass';
import { FileClass } from '../../support/entity/FileClass';
import { MetricClass } from '../../support/entity/MetricClass';
import { MlModelClass } from '../../support/entity/MlModelClass';
import { PipelineClass } from '../../support/entity/PipelineClass';
import { SearchIndexClass } from '../../support/entity/SearchIndexClass';
import { DatabaseServiceClass } from '../../support/entity/service/DatabaseServiceClass';
import { SpreadsheetClass } from '../../support/entity/SpreadsheetClass';
import { StoredProcedureClass } from '../../support/entity/StoredProcedureClass';
import { TableClass } from '../../support/entity/TableClass';
import { TopicClass } from '../../support/entity/TopicClass';
import { WorksheetClass } from '../../support/entity/WorksheetClass';
import { test as base } from '../../support/fixtures/base';
import { UserClass } from '../../support/user/UserClass';
import { createAdminApiContext } from '../../utils/admin';
import {
  getAuthContext,
  getToken,
  redirectToHomePage,
} from '../../utils/common';
import { pickEntityMatrix } from '../../utils/entityMatrix';

const entities = {
  'Api Endpoint': ApiEndpointClass,
  Table: TableClass,
  'Stored Procedure': StoredProcedureClass,
  Dashboard: DashboardClass,
  Pipeline: PipelineClass,
  Topic: TopicClass,
  'Ml Model': MlModelClass,
  Container: ContainerClass,
  'Search Index': SearchIndexClass,
  'Dashboard Data Model': DashboardDataModelClass,
  Metric: MetricClass,
  Chart: ChartClass,
  Directory: DirectoryClass,
  File: FileClass,
  Spreadsheet: SpreadsheetClass,
  Worksheet: WorksheetClass,
} as const;

const adminUser = new UserClass();
const dataConsumerUser = new UserClass();
const user = new UserClass();
const tableEntity = new TableClass();

const test = base.extend<{
  page: Page;
  dataConsumerPage: Page;
}>({
  page: async ({ browser }, use) => {
    const adminPage = await browser.newPage({ storageState: undefined });
    await adminUser.signIn(adminPage);
    await use(adminPage);
    await adminPage.close();
  },
  dataConsumerPage: async ({ browser }, use) => {
    const page = await browser.newPage({ storageState: undefined });
    await dataConsumerUser.signIn(page);
    await use(page);
    await page.close();
  },
});

test.beforeAll('Setup pre-requests', async () => {
  const { apiContext, afterAction } = await createAdminApiContext();
  await adminUser.create(apiContext);
  await adminUser.setAdminRole(apiContext);
  await dataConsumerUser.create(apiContext);
  await user.create(apiContext);
  await tableEntity.create(apiContext);
  await afterAction();
});

test.afterAll('Cleanup shared entities', async () => {
  const { apiContext, afterAction } = await createAdminApiContext();
  await tableEntity.delete(apiContext);
  await user.delete(apiContext);
  await dataConsumerUser.delete(apiContext);
  await adminUser.delete(apiContext);
  await afterAction();
});

const entityEntries = Object.entries(entities);

pickEntityMatrix(
  __filename,
  entityEntries,
  entityEntries.filter(([, EntityClass]) => EntityClass === TableClass)
).forEach(([key, EntityClass]) => {
  const entity = new EntityClass();
  // For tables, softDeleteEntity counts and clicks the deleted table in its
  // schema's listing, so that table must be alone in its own schema.
  const deleteEntity =
    EntityClass === TableClass
      ? new TableClass({ service: new DatabaseServiceClass() })
      : new EntityClass();

  test.describe(key, () => {
    test.describe.configure({ mode: 'default' });

    test.beforeAll('Setup pre-requests', async () => {
      const { apiContext, afterAction } = await createAdminApiContext();

      await entity.create(apiContext);
      await afterAction();
    });

    test.afterAll('Cleanup entity', async () => {
      const { apiContext, afterAction } = await createAdminApiContext();
      await entity.delete(apiContext);
      await afterAction();
    });

    test.beforeEach('Visit entity details page', async ({ page }) => {
      await entity.visitEntityPage(page);
    });

    /**
     * Tests tier management on entities
     * @description Tests assigning a tier to an entity, updating it to a different tier, and removing the tier
     */
    test('Tier Add, Update and Remove', async ({ page }) => {
      await entity.tier(
        page,
        'Tier1',
        COMMON_TIER_TAG[4].name,
        COMMON_TIER_TAG[4].fullyQualifiedName,
        entity
      );
    });

    /**
     * Tests certification management on entities
     * @description Tests adding a certification badge to an entity, updating it to a different certification, and removing it
     */
    test('Certification Add Remove', async ({ page }) => {
      await entity.certification(
        page,
        EntityDataClass.certificationTag1,
        EntityDataClass.certificationTag2,
        entity
      );
    });

    /**
     * Tests tag management on entities
     * @description Tests adding tags to an entity, updating the tag selection, and removing tags
     */
    test('Tag Add, Update and Remove', async ({ page }) => {
      test.slow(true);

      await entity.tag(
        page,
        'PersonalData.Personal',
        EntityDataClass.tag1.responseData.displayName,
        entity,
        EntityDataClass.tag1.responseData.fullyQualifiedName
      );
    });

    /**
     * Tests glossary term management on entities
     * @description Tests assigning glossary terms to an entity, updating term selection, and removing glossary terms
     */
    test('Glossary Term Add, Update and Remove', async ({ page }) => {
      test.slow(true);

      await entity.glossaryTerm(
        page,
        EntityDataClass.glossaryTerm1.responseData,
        EntityDataClass.glossaryTerm2.responseData,
        entity
      );
    });

    /**
     * Tests entity following functionality
     * @description Tests following an entity and unfollowing it, verifying follow state changes
     */
    test(`Follow & Un-follow entity`, async ({ page }) => {
      test.slow(true);

      const entityName =
        entity.entityResponseData?.['displayName'] ?? entity.entity.name;
      await entity.followUnfollowEntity(page, entityName);
    });
  });

  /**
   * Tests entity deletion (soft and hard delete)
   * @description Tests soft deleting an entity and then hard deleting it to completely remove it from the system

   */
  test(`Delete ${key}`, async ({ page }) => {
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
