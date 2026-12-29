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
import { AlertDetails } from '../../constant/alert.interface';
import { expect, test } from '../../support/fixtures/base';
import { performAdminLogin } from '../../utils/admin';
import {
  generateAlertName,
  visitAlertDetailsPage,
  visitEditAlertPage,
} from '../../utils/alert';
import { visitNotificationAlertPage } from '../../utils/notificationAlert';

test.use({ storageState: 'playwright/.auth/admin.json' });

test.describe('Recipients inside the platform', () => {
  test('a saved recipient the sources no longer reach still opens and saves', async ({
    page,
    browser,
  }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    const created = await apiContext.post('/api/v1/events/subscriptions', {
      data: {
        name: generateAlertName(),
        alertType: 'Notification',
        resources: ['task'],
        enabled: true,
        destinations: [{ category: 'Followers', type: 'Email' }],
      },
    });
    expect(created.ok()).toBeTruthy();
    const alert: AlertDetails = await created.json();
    const category = page
      .getByTestId('destination-category-select-0')
      .getByRole('combobox');

    try {
      await visitNotificationAlertPage(page);
      await visitAlertDetailsPage(page, alert);
      await expect(category).toHaveValue('Followers');

      await visitEditAlertPage(page, alert);
      await expect(category).toHaveValue('Followers');
      const saved = page.waitForResponse(
        (response) =>
          response.url().includes(`/api/v1/events/subscriptions/${alert.id}`) &&
          response.request().method() === 'PATCH'
      );
      await page.getByTestId('save-button').click();
      const response = await saved;

      expect(response.status()).toBe(200);
      const body: AlertDetails = await response.json();
      expect(body.destinations[0].category).toBe('Followers');
    } finally {
      await apiContext.delete(
        `/api/v1/events/subscriptions/${alert.id}?hardDelete=true`
      );
      await afterAction();
    }
  });
});
