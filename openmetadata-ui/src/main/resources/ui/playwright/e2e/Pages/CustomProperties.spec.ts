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

/**
 * Custom property search configuration for Dashboard and Pipeline. The
 * per-entity custom property checks moved to browser tests.
 *
 * Entity setup (prepareCustomProperty) is done in beforeAll, not inside tests,
 * so cleanup always runs in afterAll even when a test fails mid-way.
 */

import {
  CUSTOM_PROPERTIES_ENTITIES,
  NAME_SUFFIX,
} from '../../constant/customProperty';
import { GlobalSettingOptions } from '../../constant/settings';
import { DashboardClass } from '../../support/entity/DashboardClass';
import { EntityTypeEndpoint } from '../../support/entity/Entity.interface';
import { PipelineClass } from '../../support/entity/PipelineClass';
import { expect, test } from '../../support/fixtures/base';
import { createNewPage, redirectToHomePage, uuid } from '../../utils/common';
import {
  addCustomPropertiesForEntity,
  CustomPropertyTypeByName,
  openCustomPropertiesTab,
  setValueForProperty,
} from '../../utils/customProperty';
import { waitForAllLoadersToDisappear } from '../../utils/entity';
import { pickEntityMatrix } from '../../utils/entityMatrix';
import {
  openMatchingFieldsPanel,
  selectSettingOption,
  setSliderValue,
} from '../../utils/searchSettingUtils';
import { settingClick } from '../../utils/sidebar';

test.use({ storageState: 'playwright/.auth/admin.json' });

type CRUDEntity = {
  key: keyof typeof CUSTOM_PROPERTIES_ENTITIES;
  makeInstance: () => DashboardClass | PipelineClass;
};

const ALL_ENTITIES: CRUDEntity[] = [
  { key: 'entity_dashboard', makeInstance: () => new DashboardClass() },
  { key: 'entity_pipeline', makeInstance: () => new PipelineClass() },
];

// Each test is specific to its entity, so a representative run (PR and merge
// queue) skips both and the nightly run keeps them, as before.
pickEntityMatrix(__filename, ALL_ENTITIES, []).forEach(
  ({ key, makeInstance }) => {
    const entity = CUSTOM_PROPERTIES_ENTITIES[key];

    test.describe(`Add update and delete custom properties for ${entity.name}`, () => {
      test.describe.configure({ mode: 'default' });

      let mainEntity: DashboardClass | PipelineClass;
      const dashboardSearchPropertyName = `cp-${uuid()}-${
        entity.name
      }${NAME_SUFFIX}`;
      const dashboardPropertyValue = `EXECUTIVE_DASHBOARD_${uuid()}`;

      // Pipeline-specific state
      const pipelineSearchPropertyName = `cp-${uuid()}-${
        entity.name
      }${NAME_SUFFIX}`;
      const pipelinePropertyValue = `ETL_PRODUCTION_${uuid()}`;

      test.beforeAll(async ({ browser }) => {
        const { apiContext, afterAction } = await createNewPage(browser);

        mainEntity = makeInstance();
        await mainEntity.create(apiContext);
        await mainEntity.prepareCustomProperty(apiContext, [
          CustomPropertyTypeByName.STRING,
        ]);

        await afterAction();
      });

      test.afterAll(async ({ browser }) => {
        const { apiContext, afterAction } = await createNewPage(browser);

        await mainEntity.delete(apiContext);

        await afterAction();
      });

      test.beforeEach(async ({ page }) => {
        await redirectToHomePage(page);
      });

      // ── Dashboard-specific extra tests ─────────────────────────────────────

      if (key === 'entity_dashboard') {
        test('Create custom property and configure search for Dashboard', async ({
          page,
        }) => {
          test.slow(true);

          await test.step('Create and assign custom property to Dashboard', async () => {
            await settingClick(page, GlobalSettingOptions.DASHBOARDS, true);
            await addCustomPropertiesForEntity({
              page,
              propertyName: dashboardSearchPropertyName,
              customPropertyData:
                CUSTOM_PROPERTIES_ENTITIES['entity_dashboard'],
              customType: 'String',
            });

            await mainEntity.visitEntityPage(page);

            await openCustomPropertiesTab(page);

            await waitForAllLoadersToDisappear(page);

            await setValueForProperty({
              page,
              propertyName: dashboardSearchPropertyName,
              value: dashboardPropertyValue,
              propertyType: 'string',
              endpoint: EntityTypeEndpoint.Dashboard,
            });

            await page.reload();
            await waitForAllLoadersToDisappear(page);

            const customPropertiesTab = page.getByTestId('custom_properties');
            await customPropertiesTab.click();

            await expect(page.getByText(dashboardPropertyValue)).toBeVisible();
          });

          await test.step('Configure search settings for Dashboard custom property', async () => {
            await settingClick(page, GlobalSettingOptions.SEARCH_SETTINGS);

            const dashboardCard = page.getByTestId(
              'preferences.search-settings.dashboards'
            );
            await dashboardCard.click();

            await expect(page).toHaveURL(
              /settings\/preferences\/search-settings\/dashboards$/
            );

            await waitForAllLoadersToDisappear(page);

            await page.getByTestId('add-field-btn').click();

            const customPropertyOption = page.getByText(
              `extension.${dashboardSearchPropertyName}`,
              { exact: true }
            );
            await customPropertyOption.click();

            const fieldPanel = page.getByTestId(
              `field-configuration-panel-extension.${dashboardSearchPropertyName}`
            );
            await expect(fieldPanel).toBeVisible();

            const customPropertyBadge = fieldPanel.getByTestId(
              'custom-property-badge'
            );
            await expect(customPropertyBadge).toBeVisible();

            // A newly added field opens on its own; a second click on its
            // header would close it again.
            const collapsedFieldHeader = fieldPanel.locator(
              'button[aria-expanded="false"]'
            );
            if (await collapsedFieldHeader.isVisible()) {
              await collapsedFieldHeader.click();
            }
            await setSliderValue(
              page,
              'field-weight-slider',
              20,
              0,
              100,
              'field-weight-value'
            );

            const matchTypeSelect = page.getByTestId('match-type-select');
            await selectSettingOption(page, matchTypeSelect, 'Standard Match');

            const searchSettingsSaveResponse = page.waitForResponse(
              '/api/v1/system/settings'
            );

            await page.getByTestId('save-btn').click();

            await searchSettingsSaveResponse;

            await expect(
              page.getByTestId(
                `field-configuration-panel-extension.${dashboardSearchPropertyName}`
              )
            ).toBeVisible();
          });

          await test.step('Search for Dashboard using custom property value', async () => {
            await redirectToHomePage(page);

            const searchInput = page.getByTestId('searchBox');
            await searchInput.click();
            await searchInput.fill(dashboardPropertyValue);
            await searchInput.press('Enter');

            await page
              .getByTestId('dashboards-tab')
              .waitFor({ state: 'visible' });
            await page.getByTestId('dashboards-tab').click();

            await waitForAllLoadersToDisappear(page);

            const searchResults = page.getByTestId('search-results');
            const dashboardCard = searchResults.getByTestId(
              `table-data-card_${
                mainEntity.entityResponseData.fullyQualifiedName ?? ''
              }`
            );
            await expect(dashboardCard).toBeVisible();
          });

          await test.step('Verify Dashboard custom property persists in search settings', async () => {
            await settingClick(page, GlobalSettingOptions.SEARCH_SETTINGS);

            const dashboardCard = page.getByTestId(
              'preferences.search-settings.dashboards'
            );
            await dashboardCard.click();

            await waitForAllLoadersToDisappear(page);

            await openMatchingFieldsPanel(page);

            const customPropertyField = page.getByTestId(
              `field-configuration-panel-extension.${dashboardSearchPropertyName}`
            );
            await expect(customPropertyField).toBeVisible();
          });
        });
      }

      // ── Pipeline-specific extra tests ──────────────────────────────────────

      if (key === 'entity_pipeline') {
        test('Create custom property and configure search for Pipeline', async ({
          page,
        }) => {
          test.slow(true);

          await test.step('Create and assign custom property to Pipeline', async () => {
            await settingClick(page, GlobalSettingOptions.PIPELINES, true);
            await addCustomPropertiesForEntity({
              page,
              propertyName: pipelineSearchPropertyName,
              customPropertyData: CUSTOM_PROPERTIES_ENTITIES['entity_pipeline'],
              customType: 'String',
            });

            await mainEntity.visitEntityPage(page);

            await openCustomPropertiesTab(page);

            await waitForAllLoadersToDisappear(page);

            await setValueForProperty({
              page,
              propertyName: pipelineSearchPropertyName,
              value: pipelinePropertyValue,
              propertyType: 'string',
              endpoint: EntityTypeEndpoint.Pipeline,
            });
          });

          await test.step('Configure search settings for Pipeline custom property', async () => {
            await settingClick(page, GlobalSettingOptions.SEARCH_SETTINGS);

            const pipelineCard = page.getByTestId(
              'preferences.search-settings.pipelines'
            );
            await pipelineCard.click();

            await expect(page).toHaveURL(
              /settings\/preferences\/search-settings\/pipelines$/
            );

            await waitForAllLoadersToDisappear(page);

            await page.getByTestId('add-field-btn').click();

            const customPropertyOption = page.getByText(
              `extension.${pipelineSearchPropertyName}`,
              { exact: true }
            );
            await customPropertyOption.click();

            const fieldPanel = page.getByTestId(
              `field-configuration-panel-extension.${pipelineSearchPropertyName}`
            );
            await expect(fieldPanel).toBeVisible();

            const customPropertyBadge = fieldPanel.getByTestId(
              'custom-property-badge'
            );
            await expect(customPropertyBadge).toBeVisible();

            // A newly added field opens on its own; a second click on its
            // header would close it again.
            const collapsedFieldHeader = fieldPanel.locator(
              'button[aria-expanded="false"]'
            );
            if (await collapsedFieldHeader.isVisible()) {
              await collapsedFieldHeader.click();
            }
            await setSliderValue(
              page,
              'field-weight-slider',
              12,
              0,
              100,
              'field-weight-value'
            );

            const matchTypeSelect = page.getByTestId('match-type-select');
            await selectSettingOption(page, matchTypeSelect, 'Phrase Match');

            const searchSettingsSaveResponse = page.waitForResponse(
              '/api/v1/system/settings'
            );

            await page.getByTestId('save-btn').click();
            await searchSettingsSaveResponse;
          });

          await test.step('Search for Pipeline using custom property value', async () => {
            await redirectToHomePage(page);

            const searchInput = page.getByTestId('searchBox');
            await searchInput.click();
            await searchInput.clear();
            await searchInput.fill(pipelinePropertyValue);
            await searchInput.press('Enter');

            await page.getByTestId('pipelines-tab').click();

            await waitForAllLoadersToDisappear(page);

            const searchResults = page.getByTestId('search-results');
            const pipelineCard = searchResults.getByTestId(
              `table-data-card_${
                mainEntity.entityResponseData.fullyQualifiedName ?? ''
              }`
            );
            await expect(pipelineCard).toBeVisible();
          });

          await test.step('Verify Pipeline custom property persists in search settings', async () => {
            await settingClick(page, GlobalSettingOptions.SEARCH_SETTINGS);

            const pipelineCard = page.getByTestId(
              'preferences.search-settings.pipelines'
            );
            await pipelineCard.click();

            await waitForAllLoadersToDisappear(page);

            await openMatchingFieldsPanel(page);

            const customPropertyField = page.getByTestId(
              `field-configuration-panel-extension.${pipelineSearchPropertyName}`
            );
            await expect(customPropertyField).toBeVisible();
          });
        });
      }
    });
  }
);
