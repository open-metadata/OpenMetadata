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
import test, { expect } from '@playwright/test';
import { DOMAIN_TAGS } from '../../../constant/config';
import { getApiContext, redirectToHomePage } from '../../../utils/common';
import { findSystemTestDefinition } from '../../../utils/testCases';

test.use({ storageState: 'playwright/.auth/admin.json' });

// The server rejects new test cases on a disabled definition, and other specs create cases from
// every shipped one, so this runs in the single-worker GlobalSettings lane.
test.describe(
  'System test definition toggle',
  { tag: `${DOMAIN_TAGS.OBSERVABILITY}:Test_Library` },
  () => {
    test('should allow enabling/disabling system test definitions', async ({
      page,
    }) => {
      await redirectToHomePage(page);
      const { apiContext, afterAction } = await getApiContext(page);
      const { id, name } = await findSystemTestDefinition(page);
      const enabledSwitch = page.getByTestId(`enable-switch-${name}`);

      const toggle = async () => {
        const patchResponse = page.waitForResponse(
          (response) =>
            response
              .url()
              .includes(`/api/v1/dataQuality/testDefinitions/${id}`) &&
            response.request().method() === 'PATCH'
        );
        await enabledSwitch.click();
        const response = await patchResponse;

        expect(response.status()).toBe(200);
      };

      try {
        await expect(enabledSwitch.getByRole('switch')).toBeChecked();

        await toggle();
        await expect(enabledSwitch.getByRole('switch')).not.toBeChecked();

        await toggle();
        await expect(enabledSwitch.getByRole('switch')).toBeChecked();
      } finally {
        // A failure between the two toggles would leave the shipped definition disabled.
        const restored = await apiContext.patch(
          `/api/v1/dataQuality/testDefinitions/${id}`,
          {
            data: [{ op: 'add', path: '/enabled', value: true }],
            headers: { 'Content-Type': 'application/json-patch+json' },
          }
        );
        await afterAction();

        expect(restored.status()).toBe(200);
      }
    });
  }
);
