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
import { SidebarItem, SIDEBAR_LIST_ITEMS } from '../constant/sidebar';
import { PersonaClass } from '../support/persona/PersonaClass';

export const selectPersona = async (page: Page, persona: PersonaClass) => {
  await page.getByTestId('dropdown-profile').click();
  await page
    .getByTestId('persona-label')
    .getByText(persona.data.displayName)
    .click();
};

export const validateLeftSidebarWithHiddenItems = async (
  page: Page,
  hiddenItems: string[]
) => {
  for (const item of Object.values(SidebarItem)) {
    // Dropdown items are handled differently
    if (
      item === SidebarItem.OBSERVABILITY ||
      item === SidebarItem.GOVERNANCE ||
      item === SidebarItem.DATA_MARKETPLACE_SECTION ||
      item === SidebarItem.CONTEXT_CENTER
    ) {
      await expect(page.getByTestId(item)).toBeVisible();
    } else {
      const items = SIDEBAR_LIST_ITEMS[item as keyof typeof SIDEBAR_LIST_ITEMS];

      if (items) {
        await page.hover('[data-testid="left-sidebar"]');
        await page.click(`[data-testid="${items[0]}"]`);

        // Wait for dropdown to expand - wait for any child item of the parent to be visible
        // This confirms the dropdown has fully expanded before checking specific items
        // For Observability, wait for at least one of its children to be visible
        await expect(
          page
            .getByTestId('left-sidebar')
            .locator(`[data-testid^="app-bar-item-"]`)
            .filter({ visible: true })
        ).not.toHaveCount(0);

        // The submenu renders outside the sidebar, and a hidden item may stay
        // mounted but invisible, so only visible copies count.
        const visibleChild = page
          .getByTestId(`app-bar-item-${items[1]}`)
          .filter({ visible: true });

        if (hiddenItems.includes(items[1])) {
          await expect(visibleChild).toHaveCount(0);
        } else {
          await expect(visibleChild).not.toHaveCount(0);
        }

        await page.click(`[data-testid="${items[0]}"]`);
      }
      const isNested = Object.keys(SIDEBAR_LIST_ITEMS).includes(item);

      if (hiddenItems.includes(item)) {
        await expect(
          page.getByTestId(`app-bar-item-${item}`)
        ).not.toBeVisible();
      } else if (isNested) {
        await expect(page.getByTestId(`app-bar-item-${item}`)).toBeVisible();
      } else {
        await expect(
          page.getByTestId('left-sidebar').getByTestId(`app-bar-item-${item}`)
        ).toBeVisible();
      }
    }
  }
};
