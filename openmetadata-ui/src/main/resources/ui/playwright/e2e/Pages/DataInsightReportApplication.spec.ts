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
import { GlobalSettingOptions } from '../../constant/settings';
import { expect, test } from '../../support/fixtures/base';
import {
  createNewPage,
  getApiContext,
  redirectToHomePage,
  toastNotification,
} from '../../utils/common';
import { settingClick } from '../../utils/sidebar';

test.use({ storageState: 'playwright/.auth/admin.json' });

test.describe('Data Insight Report Application', () => {
  test.beforeAll(
    'install the Data Insight Report application',
    async ({ browser }) => {
      const { apiContext, afterAction } = await createNewPage(browser);
      try {
        await apiContext.delete(
          '/api/v1/apps/name/DataInsightsReportApplication?hardDelete=true'
        );

        // Admins and teams off, as the edit test that ran before it left them.
        const installResponse = await apiContext.post('/api/v1/apps', {
          data: {
            name: 'DataInsightsReportApplication',
            displayName: 'Data Insights Report',
            appConfiguration: { sendToAdmins: false, sendToTeams: false },
            appSchedule: { scheduleTimeline: 'Weekly' },
          },
        });
        expect(installResponse.ok()).toBeTruthy();
      } finally {
        await afterAction();
      }
    }
  );

  test.afterAll(
    'uninstall the Data Insight Report application',
    async ({ browser }) => {
      const { apiContext, afterAction } = await createNewPage(browser);
      try {
        await apiContext.delete(
          '/api/v1/apps/name/DataInsightsReportApplication?hardDelete=true'
        );
      } finally {
        await afterAction();
      }
    }
  );

  test.beforeEach(async ({ page }) => {
    await redirectToHomePage(page);

    const appsResponse = page.waitForResponse(
      `/api/v1/apps?limit=12&include=non-deleted`
    );

    await settingClick(page, GlobalSettingOptions.APPLICATIONS);
    await appsResponse;
  });

  test('Run application', async ({ page }) => {
    await page.click(
      '[data-testid="data-insights-report-application-card"] [data-testid="config-btn"]'
    );

    await page.click('[data-testid="run-now-button"]');
    await toastNotification(page, 'Application triggered successfully');

    const { apiContext } = await getApiContext(page);

    await expect
      .poll(
        async () => {
          const response = await apiContext
            .get(
              '/api/v1/apps/name/DataInsightsReportApplication/status?offset=0&limit=1'
            )
            .then((res) => res.json());

          // The status list is empty until the triggered run records its first
          // state. expect.poll does not swallow exceptions, so indexing into it
          // unguarded turns "not started yet" into an immediate TypeError
          // instead of another poll iteration.
          return response.data?.[0]?.status;
        },
        {
          message:
            'Wait for the Data Insight Report Application run to be successful',
          timeout: 120_000,
          intervals: [5_000, 10_000],
        }
      )
      .toBe('success');

    await page.reload({ waitUntil: 'domcontentloaded' });

    await expect(page.getByTestId('logs')).toBeVisible();

    await page.click('[data-testid="logs"]');
  });
});
