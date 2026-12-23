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
import { expect, Locator, Page } from '@playwright/test';
import { waitForAllLoadersToDisappear } from './entity';
import { waitForResponseWithStatus } from './waitHelpers';

export const removePolicyFromRole = async (
  page: Page,
  policyName: string,
  roleName: string,
  expectedStatus = 200
) => {
  await page.locator(`[data-testid="remove-action-${policyName}"]`).click();

  const dialog = page.getByRole('dialog');
  await expect(dialog).toContainText(
    `Are you sure you want to remove the ${policyName} from ${roleName}?`
  );

  const patchResponse = waitForResponseWithStatus(
    page,
    (response) =>
      response.request().method() === 'PATCH' &&
      response.url().includes('/api/v1/roles/'),
    expectedStatus
  );
  await dialog.getByRole('button', { name: 'Confirm' }).click();
  await patchResponse;
};

// TODO: Remove this function once we have a better way to get locator using SearchBar
export const getElementWithPagination = async (
  page: Page,
  locator: Locator,
  click = true,
  maxPages = 50,
  // Scopes prev/next button lookups to a specific container, avoiding strict-mode
  // violations when multiple paginated components are mounted on the same page.
  paginationContainer?: Locator
) => {
  const scope = paginationContainer ?? page;
  // Cached inactive routes retain pagination controls in the DOM.
  const previousBtn = scope.getByTestId('previous').filter({ visible: true });
  if (await previousBtn.isVisible()) {
    while (await previousBtn.isEnabled()) {
      await previousBtn.click();
      await waitForAllLoadersToDisappear(page);
    }
  }

  for (let currentPage = 0; currentPage < maxPages; currentPage++) {
    // Use waitFor with a short timeout so transient render delays after
    // a page-turn don't cause isVisible() to return false prematurely.
    const isVisible = await locator
      .waitFor({ state: 'visible', timeout: 2_000 })
      .then(() => true)
      .catch(() => false);
    if (isVisible) {
      if (click) {
        await locator.click();
      }

      return;
    }

    const nextBtn = scope.getByTestId('next').filter({ visible: true });
    if (!(await nextBtn.isVisible())) {
      break;
    }

    await nextBtn.click();
    await waitForAllLoadersToDisappear(page);
  }
  throw new Error(
    `Element was not found after searching ${maxPages} page(s) of pagination.`
  );
};
