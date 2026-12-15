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
import { PLAYWRIGHT_BASIC_TEST_TAG_OBJ } from '../../constant/config';
import { migratedTo } from '../../constant/migration';
import { SidebarItem } from '../../constant/sidebar';
import { MetricClass } from '../../support/entity/MetricClass';
import { expect, test as base } from '../../support/fixtures/base';
import { UserClass } from '../../support/user/UserClass';
import { performAdminLogin } from '../../utils/admin';
import {
  redirectToHomePage,
  waitForMetricsListingResponse,
} from '../../utils/common';
import {
  addMetric,
  removeGranularity,
  removeMetricType,
  removeUnitOfMeasurement,
  updateExpression,
  updateGranularity,
  updateMetricType,
  updateRelatedMetric,
  updateUnitOfMeasurement,
} from '../../utils/metric';
import { waitForSearchIndexed } from '../../utils/polling';
import { sidebarClick } from '../../utils/sidebar';

const METRIC_LIST = migratedTo.browser(
  'src/pages/MetricsPage/MetricListPage/MetricListPage.browser.test.tsx'
);
const METRIC_DETAILS = migratedTo.browser(
  'src/pages/MetricsPage/MetricDetailsPage/MetricDetailsPage.browser.test.tsx'
);

const metric1 = new MetricClass();
const metric2 = new MetricClass();
const metric3 = new MetricClass();

// use the admin user to login
const adminUser = new UserClass();

const test = base.extend<{ page: Page }>({
  page: async ({ browser }, use) => {
    const adminPage = await browser.newPage();
    await adminUser.signIn(adminPage);
    await use(adminPage);
    await adminPage.close();
  },
});

test.describe.configure({ mode: 'serial' });

test.describe(
  'Metric Entity Special Test Cases',
  PLAYWRIGHT_BASIC_TEST_TAG_OBJ,
  () => {
    test.beforeAll('Setup pre-requests', async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      await adminUser.create(apiContext);
      await adminUser.setAdminRole(apiContext);

      await Promise.all([
        metric1.create(apiContext),
        metric2.create(apiContext),
        metric3.create(apiContext),
      ]);

      // The related-metrics picker finds these through search.
      await Promise.all(
        [metric2, metric3].map((metric) =>
          waitForSearchIndexed(
            apiContext,
            metric.entityResponseData.fullyQualifiedName,
            'metric_search_index'
          )
        )
      );

      await afterAction();
    });

    test.afterAll('Cleanup', async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      await Promise.all([
        metric1.delete(apiContext),
        metric2.delete(apiContext),
        metric3.delete(apiContext),
      ]);
      await adminUser.delete(apiContext);
      await afterAction();
    });

    test.beforeEach('Visit entity details page', async ({ page }) => {
      await redirectToHomePage(page);
      await metric1.visitEntityPage(page);
    });

    test('Metric creation flow should work', METRIC_LIST, async ({ page }) => {
      const listAPIPromise = waitForMetricsListingResponse(page);

      await sidebarClick(page, SidebarItem.METRICS);

      await listAPIPromise;

      const metricListHeader = page.getByTestId('metric-list-header');

      await expect(
        metricListHeader.getByRole('heading', { name: 'Metrics' })
      ).toBeVisible();
      await expect(
        metricListHeader.getByText(
          'Define and catalog standardized metrics across your organization.',
          { exact: true }
        )
      ).toBeVisible();

      await page.getByTestId('create-metric').click();

      await addMetric(page);
    });

    test('Verify Metric Type Update', METRIC_DETAILS, async ({ page }) => {
      await updateMetricType(page, 'Count');
      await removeMetricType(page);
      await updateMetricType(page, 'Count');
    });

    test(
      'Verify Unit of Measurement Update',
      METRIC_DETAILS,
      async ({ page }) => {
        await updateUnitOfMeasurement(page, 'Dollars');
        await removeUnitOfMeasurement(page);
        await updateUnitOfMeasurement(page, 'Dollars');
      }
    );

    test('Verify Granularity Update', METRIC_DETAILS, async ({ page }) => {
      await updateGranularity(page, 'Quarter');
      await removeGranularity(page);
      await updateGranularity(page, 'Month');
    });

    test(
      'verify metric expression update',
      METRIC_DETAILS,
      async ({ page }) => {
        await updateExpression(page, 'JavaScript', 'SUM(sales)');
        await updateExpression(page, 'SQL', 'SUM(sales)');
      }
    );

    test('Verify Related Metrics Update', METRIC_DETAILS, async ({ page }) => {
      await updateRelatedMetric(page, metric2, 'add');
      await updateRelatedMetric(page, metric3, 'update');
    });
  }
);
