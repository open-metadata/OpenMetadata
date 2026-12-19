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

import { expect, Page } from '@playwright/test';
import { TagClass } from '../support/tag/TagClass';
import { UserClass } from '../support/user/UserClass';
import { redirectToHomePage } from './common';
import { waitForAllLoadersToDisappear } from './entity';
import { visitUserProfilePage } from './user';
import { waitForResponseWithStatus } from './waitHelpers';

const PANEL_SELECTOR = '[data-testid="entity-summary-panel-container"]';

/**
 * Navigate to a classification tag's assets page, click the entity row to open the right panel.
 */
export async function navigateToTagAssetsAndOpenPanel(
  page: Page,
  tag: TagClass,
  entityFqn: string
): Promise<void> {
  const url = `/tag/${encodeURIComponent(
    tag.responseData.fullyQualifiedName
  )}/assets`;
  const assetsResponse = waitForResponseWithStatus(
    page,
    (response) => {
      const requestUrl = new URL(response.url());

      return (
        response.request().method() === 'GET' &&
        requestUrl.pathname === '/api/v1/search/query' &&
        requestUrl.searchParams.get('index') === 'all' &&
        requestUrl.searchParams.get('size') === '15' &&
        (requestUrl.searchParams
          .get('query_filter')
          ?.includes(tag.responseData.fullyQualifiedName) ??
          false)
      );
    },
    200
  );
  await page.goto(url, { waitUntil: 'domcontentloaded' });
  await assetsResponse;

  const tagCard = page.getByTestId(`table-data-card_${entityFqn}`);
  await expect(tagCard).toBeVisible();
  await tagCard.dispatchEvent('click');
  await page.locator(PANEL_SELECTOR).waitFor({ state: 'visible' });
}

/**
 * Navigate to a user's profile Assets tab, click the entity row to open the right panel.
 */
export async function navigateToUserAssetsAndOpenPanel(
  page: Page,
  user: UserClass,
  entityFqn: string
): Promise<void> {
  await redirectToHomePage(page);
  await visitUserProfilePage(page, user.responseData.name);
  await page.getByTestId('assets').click();
  await waitForAllLoadersToDisappear(page);
  const userCard = page.getByTestId(`table-data-card_${entityFqn}`);
  await userCard.waitFor({ state: 'visible' });
  await userCard.dispatchEvent('click');
  await page.locator(PANEL_SELECTOR).waitFor({ state: 'visible' });
}
