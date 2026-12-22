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
import { expect, Locator, Page } from '@playwright/test';
import { waitForAllLoadersToDisappear } from './entity';

const DRAWER = '[data-testid="asset-selection-modal"]';
const POPOVER = '[data-testid="drop-down-menu"]';

export interface DrawerAsset {
  name: string;
  fqn: string;
}

export interface DrawerQuickFilterContext {
  surface: string;
  openDrawer: () => Promise<void>;
  closeDrawer: () => Promise<void>;
  table: DrawerAsset;
  untieredTable: DrawerAsset;
  topic: DrawerAsset;
  dashboard: DrawerAsset;
  entityTypeKey?: string;
  tierKey?: string;
}

const popover = (page: Page): Locator => page.locator(POPOVER);

export const openQuickFilter = async (page: Page, searchKey: string) => {
  await page.getByTestId(`search-dropdown-${searchKey}`).click();
  await expect(popover(page)).toBeVisible();
};

export const applyQuickFilter = async (page: Page) => {
  await page.getByTestId('update-btn').click();
  await expect(popover(page)).toBeHidden();
  await waitForAllLoadersToDisappear(page);
};

export const closeQuickFilterPopover = async (page: Page) => {
  await page.getByTestId('close-btn').click();
  await expect(popover(page)).toBeHidden();
};

export const scopeDrawerSearch = async (page: Page, text: string) => {
  await page.locator(DRAWER).getByTestId('searchbar').fill(text);
  await waitForAllLoadersToDisappear(page);
};

export const expectAssetVisible = async (page: Page, fqn: string) => {
  await expect(
    page.locator(DRAWER).locator(`[data-testid="table-data-card_${fqn}"]`)
  ).toBeVisible();
};

export const expectAssetHidden = async (page: Page, fqn: string) => {
  await expect(
    page.locator(DRAWER).locator(`[data-testid="table-data-card_${fqn}"]`)
  ).toBeHidden();
};
