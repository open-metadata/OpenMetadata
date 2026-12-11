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
import { Kpi } from '../../../src/generated/dataInsight/kpi/kpi';
import { KPI_DATA } from '../../constant/dataInsight';
import { migratedTo } from '../../constant/migration';
import { MetricClass } from '../../support/entity/MetricClass';
import { expect, test } from '../../support/fixtures/isolatedUser';
import { okJson } from '../../utils/apiResponse';
import { createNewPage, redirectToHomePage, uuid } from '../../utils/common';
import { waitForLandingPageWidget } from '../../utils/customizeLandingPage';
import {
  addKpi,
  deleteKpiRequest,
  openDataInsightTab,
} from '../../utils/dataInsight';
import { waitForResponseWithStatus } from '../../utils/waitHelpers';

// use the admin user to login
test.use({ storageState: 'playwright/.auth/admin.json' });

test.describe.configure({ mode: 'serial' });

const kpiData = KPI_DATA.map((data) => ({
  ...data,
  displayName: `${data.displayName} ${uuid()}`,
}));
const createdKpis: Awaited<ReturnType<typeof addKpi>>[] = [];
const metrics: MetricClass[] = [];

const getCreatedKpi = (displayName: string) => {
  const kpi = createdKpis.find((item) => item.displayName === displayName);
  if (!kpi) {
    throw new Error(`KPI fixture was not created: ${displayName}`);
  }

  return kpi;
};

const BROWSER_TEST =
  'src/test/browser/data-insight/DataInsightPage.browser.test.tsx';
const MIGRATED = migratedTo.browser(BROWSER_TEST);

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
    createdKpis.length = 0;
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
      await deleteKpiRequest(
        apiContext,
        createdKpis.map((kpi) => kpi.id)
      );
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

  test(
    'Create description and owner KPI',
    migratedTo.split(
      BROWSER_TEST,
      'KpiResourceIT#post_kpiWithAllFields_200_OK'
    ),
    async ({ page }) => {
      await navigateToDataInsightPage(page);

      await openDataInsightTab(page, 'kpi');

      for (const data of kpiData) {
        await page.getByTestId('add-kpi-btn').click();

        createdKpis.push(await addKpi(page, data));
      }
    }
  );

  test('Verifying Data assets tab', MIGRATED, async ({ page }) => {
    await navigateToDataInsightPage(page);
    await page.getByTestId('date-picker-menu').click();
    await page.getByRole('menuitem', { name: 'Last 60 days' }).click();

    await expect(page.getByTestId('search-dropdown-Team')).toBeVisible();

    await expect(page.getByTestId('search-dropdown-Tier')).toBeVisible();
    await expect(page.getByTestId('summary-card')).toBeVisible();
    await expect(page.getByTestId('kpi-card')).toBeVisible();
    await expect(page.getByTestId('total_data_assets-graph')).toBeVisible();
    await expect(
      page.getByTestId('percentage_of_data_asset_with_description-graph')
    ).toBeVisible();
    await expect(
      page.getByTestId('percentage_of_data_asset_with_owner-graph')
    ).toBeVisible();
    await expect(
      page.getByTestId('percentage_of_service_with_description-graph')
    ).toBeVisible();
    await expect(
      page.getByTestId('percentage_of_service_with_owner-graph')
    ).toBeVisible();
    await expect(
      page.getByTestId('total_data_assets_by_tier-graph')
    ).toBeVisible();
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

  test(
    'Verify metrics in chart API response',
    migratedTo.javaIT(
      'DataInsightSystemChartResourceIT#test_dataAssetsWithDescription_groupsMetricEntities'
    ),
    async ({ page }) => {
      test.slow();

      await test.step('Capture and validate API response', async () => {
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

        const chartResponse = await chartResponsePromise;
        const responseData = await chartResponse.json();

        const metricData =
          responseData.results?.filter(
            (r: { group: string }) => r.group === 'metric'
          ) ?? [];
        expect(metricData.length).toBeGreaterThan(0);
      });
    }
  );

  test(
    'Verify No owner and description redirection to explore page',
    MIGRATED,
    async ({ page }) => {
      await navigateToDataInsightPage(page);

      await page.getByTestId('explore-asset-with-no-description').click();

      await page.waitForURL('/explore/tables?*', {
        waitUntil: 'domcontentloaded',
      });

      await expect(
        page.getByTestId('advance-search-filter-text')
      ).toContainText("descriptionStatus = 'INCOMPLETE'");

      const descriptionChartResponse = page.waitForResponse(
        '/api/v1/analytics/dataInsights/system/charts/name/percentage_of_service_with_description/data?**'
      );
      await navigateToDataInsightPage(page);
      await descriptionChartResponse;

      await page.getByTestId('explore-asset-with-no-owner').click();
      await page.waitForURL('/explore/tables?*', {
        waitUntil: 'domcontentloaded',
      });

      await expect(
        page.getByTestId('advance-search-filter-text')
      ).toContainText('ownerDisplayName IS NULL');
    }
  );

  test('Verifying App analytics tab', MIGRATED, async ({ page }) => {
    await navigateToDataInsightPage(page);
    await page.getByTestId('date-picker-menu').click();
    await page.getByRole('menuitem', { name: 'Last 60 days' }).click();

    await openDataInsightTab(page, 'app-analytics');

    await expect(page.getByTestId('summary-card-content')).toBeVisible();
    await expect(
      page.locator('[data-testid="entity-summary-card-percentage"]', {
        hasText: 'Most Viewed Data Assets',
      })
    ).toBeVisible();
    await expect(page.getByTestId('entity-page-views-card')).toBeVisible();
    await expect(page.getByTestId('entity-active-user-card')).toBeVisible();
    await expect(
      page.locator('[data-testid="entity-summary-card-percentage"]', {
        hasText: 'Most Active Users',
      })
    ).toBeVisible();
  });

  test('Verifying KPI tab', MIGRATED, async ({ page }) => {
    const percentageOfDataAssetWithDescriptionResponse = page.waitForResponse(
      '/api/v1/analytics/dataInsights/system/charts/name/percentage_of_service_with_description/data?**'
    );
    const latestKPIResponse = page.waitForResponse(
      `/api/v1/kpi/${
        getCreatedKpi(kpiData[1].displayName).fullyQualifiedName
      }/latestKpiResult`
    );
    await navigateToDataInsightPage(page);
    await latestKPIResponse;
    await percentageOfDataAssetWithDescriptionResponse;
    await page.getByTestId('date-picker-menu').click();
    await page.getByRole('menuitem', { name: 'Last 60 days' }).click();
    await openDataInsightTab(page, 'kpi');

    await expect(page.getByTestId('kpi-card')).toBeVisible();
    await expect(
      page.locator(
        `[data-row-key=${
          getCreatedKpi(kpiData[0].displayName).fullyQualifiedName
        }]`
      )
    ).toBeVisible();
    await expect(
      page.locator(
        `[data-row-key=${
          getCreatedKpi(kpiData[1].displayName).fullyQualifiedName
        }]`
      )
    ).toBeVisible();
  });

  test(
    'Update KPI',
    migratedTo.split(BROWSER_TEST, 'KpiResourceIT#test_kpiTargetValueUpdate'),
    async ({ page }) => {
      const percentageOfDataAssetWithDescriptionResponse = page.waitForResponse(
        '/api/v1/analytics/dataInsights/system/charts/name/percentage_of_service_with_description/data?**'
      );
      const latestKPIResponse = page.waitForResponse(
        `/api/v1/kpi/${
          getCreatedKpi(kpiData[1].displayName).fullyQualifiedName
        }/latestKpiResult`
      );
      await navigateToDataInsightPage(page);
      await latestKPIResponse;
      await percentageOfDataAssetWithDescriptionResponse;

      await openDataInsightTab(page, 'kpi');

      for (const data of kpiData) {
        await page.getByTestId(`edit-action-${data.displayName}`).click();

        await page.getByRole('spinbutton').fill('50');
        const kpi = getCreatedKpi(data.displayName);
        const updatedResponse = page.waitForResponse(
          (response) =>
            response.request().method() === 'PATCH' &&
            new URL(response.url()).pathname === `/api/v1/kpi/${kpi.id}`
        );
        await page.getByTestId('submit-btn').click();
        const updated = await okJson<Kpi>(
          await updatedResponse,
          'Update KPI target'
        );
        expect(updated.targetValue).toBe(50);
        await expect(
          page.getByTestId(`edit-action-${data.displayName}`)
        ).toBeVisible();
      }
    }
  );

  test(
    'Verify KPI widget in Landing page',
    migratedTo.browser(
      'src/test/browser/landing-page/CustomizeWidgets.browser.test.tsx'
    ),
    async ({ freshUserPage }) => {
      const { page } = freshUserPage;
      // A fresh account avoids the shared admin's saved AI-home preference.
      await expect(page.getByTestId('left-sidebar')).toBeVisible();

      const percentageOfDataAssetWithDescriptionResponse = page.waitForResponse(
        '/api/v1/analytics/dataInsights/system/charts/name/percentage_of_service_with_description/data?**'
      );
      const latestKPIResponse = page.waitForResponse(
        `/api/v1/kpi/${
          getCreatedKpi(kpiData[1].displayName).fullyQualifiedName
        }/latestKpiResult`
      );
      await navigateToDataInsightPage(page);
      await latestKPIResponse;
      await percentageOfDataAssetWithDescriptionResponse;

      await redirectToHomePage(page);

      // `kpi-rows` is a child of the KPI widget, not its layout key. The landing-page helper
      // keys off the layout key — the testid the grid cell carries and the one its
      // DeferredWidget slot is named after — so an inner testid reveals nothing.
      const kpiWidget = await waitForLandingPageWidget(
        page,
        'KnowledgePanel.KPI'
      );

      await expect(kpiWidget.getByTestId('kpi-rows')).toBeVisible();
    }
  );

  test(
    'Delete Kpi',
    migratedTo.split(BROWSER_TEST, 'KpiResourceIT#delete_entityAsAdmin_200'),
    async ({ page }) => {
      const percentageOfDataAssetWithDescriptionResponse = page.waitForResponse(
        '/api/v1/analytics/dataInsights/system/charts/name/percentage_of_service_with_description/data?**'
      );
      const latestKPIResponse = page.waitForResponse(
        `/api/v1/kpi/${
          getCreatedKpi(kpiData[1].displayName).fullyQualifiedName
        }/latestKpiResult`
      );
      await navigateToDataInsightPage(page);
      await latestKPIResponse;
      await percentageOfDataAssetWithDescriptionResponse;

      await openDataInsightTab(page, 'kpi');

      for (const data of kpiData) {
        const kpi = getCreatedKpi(data.displayName);
        await page.getByTestId(`delete-action-${data.displayName}`).click();
        const deleteResponse = page.waitForResponse(
          (response) =>
            response.request().method() === 'DELETE' &&
            new URL(response.url()).pathname === `/api/v1/kpi/${kpi.id}`
        );
        await page.getByTestId('confirm-button').click();

        const deleted = await okJson<Kpi>(await deleteResponse, 'Delete KPI');
        expect(deleted.id).toBe(kpi.id);
        await expect(
          page.getByTestId(`delete-action-${data.displayName}`)
        ).toBeHidden();
      }
    }
  );
});
