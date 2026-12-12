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
import { ApiEndpointClass } from '../../support/entity/ApiEndpointClass';
import { ContainerClass } from '../../support/entity/ContainerClass';
import { DashboardClass } from '../../support/entity/DashboardClass';
import { DashboardDataModelClass } from '../../support/entity/DashboardDataModelClass';
import { DirectoryClass } from '../../support/entity/DirectoryClass';
import { FileClass } from '../../support/entity/FileClass';
import { MetricClass } from '../../support/entity/MetricClass';
import { MlModelClass } from '../../support/entity/MlModelClass';
import { PipelineClass } from '../../support/entity/PipelineClass';
import { SearchIndexClass } from '../../support/entity/SearchIndexClass';
import { SpreadsheetClass } from '../../support/entity/SpreadsheetClass';
import { StoredProcedureClass } from '../../support/entity/StoredProcedureClass';
import { TableClass } from '../../support/entity/TableClass';
import { TopicClass } from '../../support/entity/TopicClass';
import { WorksheetClass } from '../../support/entity/WorksheetClass';
import { test as base } from '../../support/fixtures/base';
import { UserClass } from '../../support/user/UserClass';
import { performAdminLogin } from '../../utils/admin';
import { redirectToHomePage } from '../../utils/common';
import { pickEntityMatrix } from '../../utils/entityMatrix';

const user = new UserClass();

/**
 * The persona's follow and un-follow on the page is in its contract
 * (`EntityDataSteward.*`); the home page's following widget is in
 * EntityFollowWidget, and the search the widget reads EntityPageSearchIT's.
 */
const FOLLOW_FLOW = migratedTo.split(
  'src/test/browser/entity-matrix/EntityFollowWidget.browser.test.tsx',
  'EntityPageSearchIT#followedAssetIsInItsFollowersSearchUntilUnfollowed'
);

const entities = [
  ApiEndpointClass,
  TableClass,
  StoredProcedureClass,
  DashboardClass,
  PipelineClass,
  TopicClass,
  MlModelClass,
  ContainerClass,
  SearchIndexClass,
  DashboardDataModelClass,
  MetricClass,
  DirectoryClass,
  FileClass,
  SpreadsheetClass,
  WorksheetClass,
] as const;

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

pickEntityMatrix(__filename, entities, [TableClass]).forEach((EntityClass) => {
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

    test(`Follow & Un-follow entity`, FOLLOW_FLOW, async ({ page }) => {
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
