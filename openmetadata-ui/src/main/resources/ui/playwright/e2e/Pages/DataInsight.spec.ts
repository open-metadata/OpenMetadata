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
import { MetricClass } from '../../support/entity/MetricClass';
import { expect, test } from '../../support/fixtures/isolatedUser';
import { createNewPage, redirectToHomePage } from '../../utils/common';
import { waitForResponseWithStatus } from '../../utils/waitHelpers';

// use the admin user to login
test.use({ storageState: 'playwright/.auth/admin.json' });

const metrics: MetricClass[] = [];

const navigateToDataInsightPage = async (page: Page) => {
  const descriptionChartPromise = page.waitForResponse(
    '/api/v1/analytics/dataInsights/system/charts/name/percentage_of_service_with_description/data?**'
  );
  // The legacy insights page is retained but is no longer linked from the new sidebar.
  await page.goto('/data-insights');
  await descriptionChartPromise;
};

test.describe('Data Insight Page', { tag: '@data-insight' }, () => {
  test.beforeAll(async ({ browser }) => {
    metrics.length = 0;
    const { apiContext, afterAction } = await createNewPage(browser);

    const metricWithDesc1 = new MetricClass();
    await metricWithDesc1.create(apiContext);
    metrics.push(metricWithDesc1);

    const metricWithDesc2 = new MetricClass();
    await metricWithDesc2.create(apiContext);
    metrics.push(metricWithDesc2);

    const metricWithoutDesc = new MetricClass();
    metricWithoutDesc.entity.description = '';
    await metricWithoutDesc.create(apiContext);
    metrics.push(metricWithoutDesc);

    await afterAction();
  });

  test.afterAll(async ({ browser }) => {
    const { apiContext, afterAction } = await createNewPage(browser);
    try {
      for (const metric of metrics) {
        await metric.delete(apiContext);
      }
    } finally {
      await afterAction();
    }
  });

  test.beforeEach('Visit Data Insight Page', async ({ page }) => {
    await redirectToHomePage(page);
  });

  test('Verify metrics appear in description chart', async ({ page }) => {
    test.slow();
    const chartResponsePromise = waitForResponseWithStatus(
      page,
      (response) =>
        response.request().method() === 'GET' &&
        response
          .url()
          .includes(
            '/api/v1/analytics/dataInsights/system/charts/name/percentage_of_data_asset_with_description/data'
          ),
      200
    );
    await navigateToDataInsightPage(page);

    await test.step('Chart API response groups metric entities', async () => {
      const responseData = await (await chartResponsePromise).json();
      const metricData =
        responseData.results?.filter(
          (r: { group: string }) => r.group === 'metric'
        ) ?? [];
      expect(metricData.length).toBeGreaterThan(0);
    });

    await test.step('Verify metric entity type is visible', async () => {
      const chartCard = page.getByTestId(
        'percentage_of_data_asset_with_description-graph'
      );

      const metricEntityContainer = chartCard
        .getByTestId('entity-summary-container')
        .filter({ has: page.getByTestId('entity-name').getByText('Metric') });

      await expect(metricEntityContainer).toBeVisible();
      await expect(
        metricEntityContainer.getByTestId('progress-bar')
      ).toBeVisible();

      await expect(
        metricEntityContainer.getByTestId('entity-value')
      ).toBeVisible();
      await expect(
        metricEntityContainer.getByTestId('entity-value')
      ).not.toHaveText('');
    });
  });
});
