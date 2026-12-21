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
import { Page } from '@playwright/test';
import { GlobalSettingOptions } from '../../constant/settings';
import { SidebarItem } from '../../constant/sidebar';
import { expect, test } from '../../support/fixtures/base';
import { AdminClass } from '../../support/user/AdminClass';
import { selectOptionWithRetry, uuid } from '../../utils/common';
import { waitForAllLoadersToDisappear } from '../../utils/entity';
import { settingClick, sidebarClick } from '../../utils/sidebar';

test.use({ storageState: 'playwright/.auth/admin.json' });

async function goToLearningResourcesAdmin(page: Page) {
  const admin = new AdminClass();
  await page.goto('/', { waitUntil: 'domcontentloaded' });
  await page.waitForLoadState('domcontentloaded');

  if (page.url().includes('/signin')) {
    await admin.signIn(page);
  }

  await page.waitForURL(
    (url) => url.pathname === '/' || url.pathname === '/my-data',
    { waitUntil: 'domcontentloaded' }
  );
  await settingClick(page, GlobalSettingOptions.LEARNING_RESOURCES);
  await waitForAllLoadersToDisappear(page);
  await expect(page.getByTestId('learning-resources-page')).toBeVisible();
  await expect(page.getByTestId('learning-resources-table-body')).toBeVisible();
}

async function selectDropdownOption(
  page: Page,
  testId: string,
  optionText: string,
  role: 'button' | 'combobox' = 'button'
) {
  const trigger = page
    .getByTestId('learning-resource-form-drawer')
    .getByTestId(testId)
    .getByRole(role);
  await selectOptionWithRetry(
    trigger,
    page.getByRole('option', { name: new RegExp(`^${optionText}$`, 'i') })
  );
  // A multi-select stays open; Escape would bubble to the drawer and close it.
  if ((await trigger.getAttribute('aria-expanded')) === 'true') {
    await page
      .getByTestId('learning-resource-form-drawer')
      .getByText(/^(Add|Edit) Resource$/)
      .click();
  }
  await expect(trigger).toHaveAttribute('aria-expanded', 'false');
}

async function fillResourceForm(
  page: Page,
  data: {
    resourceName: string;
    description: string;
    type: string;
    category: string;
    context: string;
    url: string;
    status: string;
  }
) {
  const nameInput = page.getByTestId('name-input').getByRole('textbox');
  await expect(nameInput).toBeVisible();
  await nameInput.fill(data.resourceName);

  const descriptionInput = page
    .getByTestId('description-input')
    .getByRole('textbox');
  await expect(descriptionInput).toBeVisible();
  await descriptionInput.fill(data.description);

  await selectDropdownOption(page, 'resource-type-select', data.type);
  await selectDropdownOption(
    page,
    'categories-select',
    data.category,
    'combobox'
  );
  await selectDropdownOption(page, 'contexts-select', data.context, 'combobox');

  const urlInput = page.getByTestId('source-url-input').getByRole('textbox');
  await expect(urlInput).toBeVisible();
  await urlInput.fill(data.url);

  await selectDropdownOption(page, 'status-select', data.status);
}

async function scrollDrawerToShowResource(page: Page, resourceText: string) {
  const drawer = page.getByTestId('learning-drawer');
  await expect(drawer).toBeVisible();
  const targetElement = drawer.getByText(resourceText, { exact: false });
  await targetElement.scrollIntoViewIfNeeded();
  await expect(targetElement).toBeVisible();
}

test.describe(
  'Learning Resources E2E Flow',
  { tag: ['@Flow', '@Platform'] },
  () => {
    test('should create resource via UI and verify learning icon appears on target page', async ({
      page,
    }) => {
      const uniqueId = uuid();
      const resourceName = `PW_Create_E2E_${uniqueId}`;

      await test.step('Navigate to Learning Resources admin page', async () => {
        await goToLearningResourcesAdmin(page);
      });

      await test.step('Open add resource drawer and fill form', async () => {
        await page.getByTestId('create-resource').click();
        await expect(
          page.getByTestId('learning-resource-form-drawer')
        ).toBeVisible();

        await fillResourceForm(page, {
          resourceName,
          description: 'E2E test learning resource',
          type: 'Video',
          category: 'Discovery',
          context: 'Glossary',
          url: 'https://www.youtube.com/watch?v=DqIT4vWALGk',
          status: 'Active',
        });
      });

      await test.step('Save the resource and verify API response', async () => {
        const createResponse = page.waitForResponse(
          (r) =>
            r.url().includes('/api/v1/learning/resources') &&
            r.request().method() === 'POST'
        );
        await page.getByTestId('save-resource').click();
        await createResponse;

        await expect(
          page.getByTestId('learning-resource-form-drawer')
        ).not.toBeVisible();
        await waitForAllLoadersToDisappear(page);
      });

      await test.step('Navigate to Glossary and verify resource in learning drawer', async () => {
        await sidebarClick(page, SidebarItem.GLOSSARY);
        await waitForAllLoadersToDisappear(page);

        const learningIcon = page.getByTestId('learning-icon');
        await expect(learningIcon).toBeVisible();
        await learningIcon.click();

        const drawer = page.getByTestId('learning-drawer');
        await expect(drawer).toBeVisible();
        await scrollDrawerToShowResource(page, resourceName);
        await expect(drawer.getByText(resourceName)).toBeVisible();
        await page.keyboard.press('Escape');
      });
    });
  }
);
