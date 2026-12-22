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
import { expect, Page } from '@playwright/test';
import { GlobalSettingOptions } from '../constant/settings';
import { redirectToHomePage } from './common';
import { waitForAllLoadersToDisappear } from './entity';
import { settingClick } from './sidebar';

export const searchBotFromSearchInput = async (
  page: Page,
  searchTerm: string
) => {
  const searchResponsePromise = page.waitForResponse((response) => {
    const url = response.url();
    const decodedUrl = decodeURIComponent(url);

    return (
      url.includes('/api/v1/search/query') &&
      url.includes('index=user') &&
      decodedUrl.includes('"isBot":true') &&
      response.request().method() === 'GET'
    );
  });

  const searchInput = page.getByTestId('searchbar');
  await searchInput.clear();
  await searchInput.fill(searchTerm);
  await expect(searchInput).toHaveValue(searchTerm);

  const searchResponse = await searchResponsePromise;

  expect(searchResponse.status()).toBe(200);
};

export const redirectToBotPage = async (page: Page) => {
  await redirectToHomePage(page);
  const fetchResponse = page.waitForResponse('api/v1/bots?*');
  await settingClick(page, GlobalSettingOptions.BOTS);
  await fetchResponse;
};

export const resetTokenFromBotPage = async (page: Page, botName: string) => {
  await page.goto(`/bots/${botName}`, { waitUntil: 'domcontentloaded' });
  await waitForAllLoadersToDisappear(page);

  await expect(page.getByTestId('left-panel')).toBeVisible();

  const revokeButton = page.getByTestId('revoke-button');
  const authMechanism = page.getByTestId('auth-mechanism');

  // Button render can lag the page loader; wait instead of a one-shot isVisible() check.
  await expect(revokeButton.or(authMechanism)).toBeVisible({ timeout: 15000 });

  if (await revokeButton.isVisible()) {
    await revokeButton.click();

    await expect(page.getByTestId('save-button')).toBeVisible();

    await page.getByTestId('save-button').click();

    await waitForAllLoadersToDisappear(page);
  } else if (await authMechanism.isVisible()) {
    await authMechanism.click();
  }

  await expect(page.getByTestId('token-expiry')).toBeVisible();

  await page.getByTestId('token-expiry').click();
  await page.getByRole('option', { name: 'Unlimited', exact: true }).click();

  await expect(page.getByTestId('save-edit')).toBeVisible();

  // Wait for the new generateToken API endpoint
  const generateTokenResponse = page.waitForResponse(
    (response) =>
      response.url().includes('/api/v1/users/generateToken') &&
      response.request().method() === 'POST'
  );
  await page.getByTestId('save-edit').click();
  await generateTokenResponse;

  await redirectToHomePage(page);
};
