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

import { expect } from '@playwright/test';
import { PLAYWRIGHT_BASIC_TEST_TAG_OBJ } from '../../constant/config';
import { LONG_DESCRIPTION } from '../../constant/domain';
import { GlobalSettingOptions } from '../../constant/settings';
import { TableClass } from '../../support/entity/TableClass';
import { PersonaClass } from '../../support/persona/PersonaClass';
import { AdminClass } from '../../support/user/AdminClass';
import { UserClass } from '../../support/user/UserClass';
import { performAdminLogin } from '../../utils/admin';
import {
  getApiContext,
  redirectToHomePage,
  toastNotification,
} from '../../utils/common';
import { openPlaceholderWidgetPicker } from '../../utils/customizeDetails';
import { verifyEndOfDescriptionReachable } from '../../utils/domain';
import { waitForAllLoadersToDisappear } from '../../utils/entity';
import { navigateToPersonaWithPagination } from '../../utils/persona';
import { settingClick } from '../../utils/sidebar';
import {
  clickUntilVisible,
  waitForResponseWithStatus,
} from '../../utils/waitHelpers';
import { test } from '../fixtures/pages';

test.describe(
  'Long Description Visibility',
  PLAYWRIGHT_BASIC_TEST_TAG_OBJ,
  () => {
    let persona: PersonaClass;
    let adminUser: AdminClass;
    let regularUser: UserClass;
    let table: TableClass;

    test.beforeAll(
      'Setup entities with long descriptions',
      async ({ browser }) => {
        const adminPage = await browser.newPage({
          storageState: 'playwright/.auth/admin.json',
        });
        await adminPage.goto('/', { waitUntil: 'domcontentloaded' });
        const { apiContext, afterAction } = await getApiContext(adminPage);

        // Persona + Table for customized detail page test
        persona = new PersonaClass();
        await persona.create(apiContext);

        adminUser = new AdminClass();
        await adminUser.create(apiContext);
        await adminUser.setAdminRole(apiContext);

        regularUser = new UserClass();
        await regularUser.create(apiContext);
        await regularUser.setAdminRole(apiContext);

        await regularUser.patch({
          apiContext,
          patchData: [
            {
              op: 'add',
              path: '/personas/0',
              value: {
                id: persona.responseData.id,
                name: persona.responseData.name,
                displayName: persona.responseData.displayName,
                fullyQualifiedName: persona.responseData.fullyQualifiedName,
                type: 'persona',
              },
            },
            {
              op: 'add',
              path: '/defaultPersona',
              value: {
                id: persona.responseData.id,
                name: persona.responseData.name,
                displayName: persona.responseData.displayName,
                fullyQualifiedName: persona.responseData.fullyQualifiedName,
                type: 'persona',
              },
            },
          ],
        });

        table = new TableClass();
        table.entity.description = LONG_DESCRIPTION;
        await table.create(apiContext);

        await afterAction();
        await adminPage.close();
      }
    );

    test.afterAll('Cleanup', async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      await persona.delete(apiContext);
      await adminUser.delete(apiContext);
      await regularUser.delete(apiContext);
      await table.delete(apiContext);
      await afterAction();
    });

    // ── Customized Table Detail Page ──

    test('Customized Table detail page Description widget shows long description', async ({
      browser,
    }) => {
      // Admin: Customize Table detail page for persona
      const adminPage = await browser.newPage();
      await adminUser.signIn(adminPage);
      await redirectToHomePage(adminPage);

      const personaListResponse = waitForResponseWithStatus(
        adminPage,
        (response) => response.url().includes('/api/v1/personas?'),
        200
      );
      await settingClick(adminPage, GlobalSettingOptions.PERSONA);
      await personaListResponse;
      await navigateToPersonaWithPagination(adminPage, persona.data.name, true);
      await adminPage.getByRole('tab', { name: 'Customize UI' }).click();

      await adminPage.getByText('Data Assets').click();
      await adminPage.getByTestId('Table').click();
      await waitForAllLoadersToDisappear(adminPage);

      // Add custom tab
      await adminPage.getByRole('button', { name: 'Add tab' }).click();
      await expect(adminPage.getByRole('dialog')).toBeVisible();
      await adminPage.getByTestId('add-tab-input').fill('Description Tab');

      const addButton = adminPage
        .getByRole('dialog')
        .getByRole('button', { name: 'Add' });
      await expect(addButton).toBeEnabled();
      await addButton.click();

      await expect(adminPage.getByTestId('tab-Description Tab')).toBeVisible();

      // Add Description widget to custom tab
      await openPlaceholderWidgetPicker(adminPage);

      await adminPage
        .getByTestId('add-widget-modal')
        .getByTestId('Description-widget')
        .click();
      await adminPage
        .getByTestId('add-widget-modal')
        .getByTestId('add-widget-button')
        .click();

      await adminPage
        .getByTestId('widget-info-tabs')
        .waitFor({ state: 'hidden' });

      // Save customization
      await adminPage.getByTestId('save-button').click();
      await toastNotification(
        adminPage,
        /^Page layout (created|updated) successfully\.$/
      );
      await adminPage.close();

      // User: Validate long description in custom tab
      const userPage = await browser.newPage();
      await regularUser.signIn(userPage);
      await redirectToHomePage(userPage);

      await table.visitEntityPage(userPage);
      await waitForAllLoadersToDisappear(userPage);

      await expect(
        userPage.getByRole('tab', { name: 'Description Tab' })
      ).toBeVisible();
      await userPage.getByRole('tab', { name: 'Description Tab' }).click();

      const descriptionWidget = userPage
        .getByTestId(/KnowledgePanel.Description-/)
        .locator('visible=true');
      await expect(descriptionWidget).toBeVisible();

      // Widget truncates long content behind a "more" button. The widget is
      // still growing (lazy editor content, grid height/width re-layout) when
      // the button first shows, so a click can land on its old position and
      // be swallowed; retry until the expanded state is rendered.
      await clickUntilVisible(
        descriptionWidget.getByTestId('read-more-button'),
        descriptionWidget.getByTestId('read-less-button')
      );

      await verifyEndOfDescriptionReachable(descriptionWidget, userPage);

      await userPage.close();
    });
  }
);
