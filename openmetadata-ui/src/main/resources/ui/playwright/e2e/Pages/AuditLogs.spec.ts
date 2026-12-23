/*
 *  Copyright 2025 Collate.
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
import { PLAYWRIGHT_BASIC_TEST_TAG_OBJ } from '../../constant/config';
import { expect, test } from '../../support/fixtures/base';
import { redirectToHomePage } from '../../utils/common';

// Test non-admin access behavior
test.describe(
  'Audit Logs Page - Non-Admin Access',
  PLAYWRIGHT_BASIC_TEST_TAG_OBJ,
  () => {
    test.use({ storageState: 'playwright/.auth/dataConsumer.json' });

    test('Data Consumer is denied the audit logs page', async ({ page }) => {
      await redirectToHomePage(page);
      await page.goto('/settings/access/audit-logs');

      await expect(
        page.getByTestId('permission-error-placeholder')
      ).toBeVisible();
      await expect(page.getByTestId('audit-logs-page')).toHaveCount(0);
    });
  }
);
