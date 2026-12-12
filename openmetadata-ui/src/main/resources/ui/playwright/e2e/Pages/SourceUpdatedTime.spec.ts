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
import { expect } from '@playwright/test';
import { migratedTo } from '../../constant/migration';
import { DashboardClass } from '../../support/entity/DashboardClass';
import { PipelineClass } from '../../support/entity/PipelineClass';
import { TableClass } from '../../support/entity/TableClass';
import { performAdminLogin } from '../../utils/admin';
import { redirectToHomePage } from '../../utils/common';
import { expandHeaderProperties } from '../../utils/entity';
import { test } from '../fixtures/pages';

const SOURCE_UPDATED_AT = Date.UTC(2026, 10, 25, 1, 32);

const table = new TableClass();
const dashboard = new DashboardClass();
const pipeline = new PipelineClass();

const assetsWithSourceUpdate = [
  { name: 'table', entity: table },
  { name: 'dashboard', entity: dashboard },
  { name: 'pipeline', entity: pipeline },
];

const assetsWithoutSourceUpdate = [
  { name: 'table', entity: new TableClass() },
  { name: 'dashboard', entity: new DashboardClass() },
  { name: 'pipeline', entity: new PipelineClass() },
];

test.describe('Asset source update time in the entity header', () => {
  test.use({ timezoneId: 'UTC' });

  test.beforeAll('Create the assets under test', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);

    // Ingestion sets lifeCycle.updated from the source's metadata or the usage
    // workflow's query log; patch it directly here.
    for (const { entity } of assetsWithSourceUpdate) {
      await entity.create(apiContext);
      await entity.patch({
        apiContext,
        patchData: [
          {
            op: 'add',
            path: '/lifeCycle',
            value: { updated: { timestamp: SOURCE_UPDATED_AT } },
          },
        ],
      });
    }
    for (const { entity } of assetsWithoutSourceUpdate) {
      await entity.create(apiContext);
    }
    await afterAction();
  });

  test.afterAll('Remove the assets under test', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    for (const { entity } of assetsWithSourceUpdate) {
      await entity.delete(apiContext);
    }
    for (const { entity } of assetsWithoutSourceUpdate) {
      await entity.delete(apiContext);
    }
    await afterAction();
  });

  test.beforeEach(async ({ page }) => {
    await redirectToHomePage(page);
  });

  for (const { name, entity } of assetsWithSourceUpdate) {
    test(
      `shows when the ${name} was last updated at its source`,
      migratedTo.browser(
        'src/test/browser/entity-features/SourceUpdatedTime.browser.test.tsx'
      ),
      async ({ page }) => {
        await entity.visitEntityPage(page);
        await expect(page.getByTestId('data-assets-header')).toBeVisible();
        await expandHeaderProperties(page);

        const header = page.getByTestId('data-asset-header-metadata');
        const sourceUpdated = header.getByTestId('source-updated-at');

        await expect(header.getByText('Updated at source')).toBeVisible();
        await expect(sourceUpdated).toHaveText('Nov 25, 2026, 01:32 AM');

        // React Aria opens a tooltip on hover only after a pointer press on the
        // page; keyboard focus on the trigger opens it regardless.
        await header
          .getByRole('button')
          .filter({ has: page.getByTestId('source-updated-at') })
          .focus();

        await expect(page.getByRole('tooltip')).toHaveText(
          'Nov 25, 2026, 01:32 AM (UTC+00:00)'
        );
      }
    );
  }

  for (const { name, entity } of assetsWithoutSourceUpdate) {
    test(
      `shows a dash for the source update time when the ${name} source reported none`,
      migratedTo.browser(
        'src/test/browser/entity-features/SourceUpdatedTime.browser.test.tsx'
      ),
      async ({ page }) => {
        await entity.visitEntityPage(page);

        const header = page.getByTestId('data-assets-header');

        await expect(header).toBeVisible();
        await expandHeaderProperties(page);
        await expect(
          header.getByTestId('header-property-sourceUpdatedAt')
        ).toContainText('--');
        await expect(header.getByTestId('source-updated-at')).toHaveCount(0);
      }
    );
  }
});
