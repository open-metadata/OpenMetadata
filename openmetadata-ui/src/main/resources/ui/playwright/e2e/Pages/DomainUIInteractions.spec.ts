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

import { Domain } from '../../support/domain/Domain';
import { expect, test } from '../../support/fixtures/base';
import { getApiContext } from '../../utils/common';
import { clearDomainFromNavbar, switchNavbarDomain } from '../../utils/domain';
import { loginAsIsolatedAdmin } from '../../utils/isolatedDomainUser';

test.describe('Domain Global Dropdown', () => {
  test('Clear domain selection returns to All Domains', async ({ browser }) => {
    // Picks a navbar domain, which is saved per user: use a throwaway admin so it can't leak.
    const { page, afterAction: pickerDone } = await loginAsIsolatedAdmin(
      browser
    );
    const { afterAction, apiContext } = await getApiContext(page);
    const domain = new Domain();

    try {
      await domain.create(apiContext);

      await page.goto('/explore/tables', { waitUntil: 'domcontentloaded' });

      await page.getByTestId('domain-dropdown').click();

      const domainOption = page.getByTestId(
        `tree-node-${domain.responseData.fullyQualifiedName}`
      );

      if (await domainOption.isVisible()) {
        await switchNavbarDomain(page, () => domainOption.click());
        await clearDomainFromNavbar(page);

        await expect(page.getByTestId('domain-dropdown')).toContainText(
          'All Domains'
        );
      }
    } finally {
      await domain.delete(apiContext);
      await afterAction();
      await pickerDone();
    }
  });
});
