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
import { Locator, Page } from '@playwright/test';
import { migratedTo } from '../../constant/migration';
import { EntityDataClass } from '../../support/entity/EntityDataClass';
import { expect, test as base } from '../../support/fixtures/isolatedUser';
import { PersonaClass } from '../../support/persona/PersonaClass';
import { performAdminLogin } from '../../utils/admin';
import { selectOption } from '../../utils/advancedSearch';
import { redirectToHomePage } from '../../utils/common';
import {
  createArticleViaApi,
  deleteArticleByFqn,
} from '../../utils/ContextCenterUtil';
import {
  addCuratedAssetPlaceholder,
  CURATED_ASSETS_WIDGET_KEY,
  ENTITY_TYPE_CONFIGS,
  NameableEntityResponse,
  navigateToCustomizeLandingPage,
  removeAndCheckWidget,
  saveCustomizeLayoutPage,
  selectAssetTypes,
  setUserDefaultPersona,
  waitForLandingPageWidget,
} from '../../utils/customizeLandingPage';
import {
  getEntityDisplayName,
  waitForAllLoadersToDisappear,
} from '../../utils/entity';

const persona = new PersonaClass();
let knowledgePage: Awaited<ReturnType<typeof createArticleViaApi>>;

const entityTypeToTestEntity: Record<string, () => NameableEntityResponse> = {
  'API Collection': () => EntityDataClass.apiCollection1.entityResponseData,
  'API Endpoint': () => EntityDataClass.apiEndpoint1.entityResponseData,
  'Data Model': () => EntityDataClass.dashboardDataModel1.entityResponseData,
  'Data Product': () => EntityDataClass.dataProduct1.responseData,
  'Database Schema': () => EntityDataClass.databaseSchema.entityResponseData,
  'Glossary Term': () => EntityDataClass.glossaryTerm1.responseData,
  'Knowledge Page': () => knowledgePage,
  'ML Model': () => EntityDataClass.mlModel1.entityResponseData,
  'Search Index': () => EntityDataClass.searchIndex1.entityResponseData,
  'Stored Procedure': () => EntityDataClass.storedProcedure1.entityResponseData,
  Chart: () => EntityDataClass.chart1.entityResponseData,
  Container: () => EntityDataClass.container1.entityResponseData,
  Dashboard: () => EntityDataClass.dashboard1.entityResponseData,
  Database: () => EntityDataClass.database.entityResponseData,
  Metric: () => EntityDataClass.metric1.entityResponseData,
  Pipeline: () => EntityDataClass.pipeline1.entityResponseData,
  Table: () => EntityDataClass.table1.entityResponseData,
  Topic: () => EntityDataClass.topic1.entityResponseData,
};

// The worker's isolated admin (created, signed in once and deleted by the
// fixture) owns this file's persona, so no other test's account is touched.
const test = base.extend<{ page: Page }>({
  page: async ({ isolatedUserPage }, use) => {
    // The fixture page starts blank; land on the app as signIn() used to, so
    // helpers that read the session from the page find the token.
    await redirectToHomePage(isolatedUserPage);
    await use(isolatedUserPage);
  },
});

test.use({ isolatedUserOptions: { isAdmin: true } });

// Picks a rule's field or operator and leaves its menu closed. A press that lands
// while the menu is already closing still selects, and the ComboBox then reopens
// with the new value and stays open — aria-hiding the rest of the dialog, so the
// next role lookup waits out the test timeout. selectOption's blur fallback cannot
// close it here: the modal's focus containment re-focuses the input, which reopens
// it. The ComboBox's own chevron toggles it shut without moving focus. When the
// menu closes before the press instead, the press selects nothing, so the whole
// pick is retried until the value has landed.
const selectRuleControl = async (
  page: Page,
  control: Locator,
  optionTitle: string,
  isSearchable = false
) => {
  const input = control.locator('input[role="combobox"]');

  await expect(async () => {
    await selectOption(page, control, optionTitle, isSearchable);

    if ((await input.getAttribute('aria-expanded')) === 'true') {
      await control
        .locator('button[aria-haspopup="listbox"]')
        .click({ timeout: 2000 });
    }
    await expect(input).toHaveAttribute('aria-expanded', 'false', {
      timeout: 2000,
    });
    await expect(input).toHaveValue(optionTitle, { timeout: 2000 });
  }).toPass({ timeout: 60000 });
};

test.beforeAll(
  'Setup pre-requests',
  async ({ browser, isolatedUserSession }) => {
    const { afterAction, apiContext } = await performAdminLogin(browser);

    await persona.create(apiContext, [
      isolatedUserSession.user.responseData.id,
    ]);
    knowledgePage = await createArticleViaApi(apiContext);

    await afterAction();
  }
);

test.afterAll('Cleanup', async ({ browser }) => {
  const { afterAction, apiContext } = await performAdminLogin(browser);

  await persona.delete(apiContext);
  await deleteArticleByFqn(apiContext, knowledgePage.fullyQualifiedName);

  await afterAction();
});

test.describe('Curated Assets Widget', () => {
  test.beforeAll(async ({ page }) => {
    test.setTimeout(test.info().timeout * 3);

    await setUserDefaultPersona(page, persona.responseData.displayName);
    await redirectToHomePage(page);

    await page.getByTestId('sidebar-toggle').click();
  });

  for (const entityType of ENTITY_TYPE_CONFIGS) {
    test(
      `Test ${entityType.displayName} with display name filter`,
      migratedTo.split(
        'src/test/browser/landing-page/CuratedAssets.browser.test.tsx',
        'SearchResourceIT#testCuratedAssetsFilterFindsAssetByTypeAndDisplayName'
      ),
      async ({ page }) => {
        test.slow(true);

        const testEntity = entityTypeToTestEntity[entityType.name]?.();
        expect(
          testEntity,
          `Seeded entity for ${entityType.name}`
        ).toBeDefined();

        // Add a new curated asset placeholder
        await addCuratedAssetPlaceholder({
          page,
          personaName: persona.responseData.name,
        });

        let curatedAssetsWidget = await waitForLandingPageWidget(
          page,
          CURATED_ASSETS_WIDGET_KEY
        );

        await curatedAssetsWidget
          .getByRole('button', { name: 'Create', exact: true })
          .click();

        // Update widget name
        await page.locator('[data-testid="title-input"]').clear();
        await page
          .locator('[data-testid="title-input"]')
          .fill(`${entityType.displayName} - Display Name Filter`);

        // Select specific entity type
        await selectAssetTypes(page, [entityType.name]);

        // Apply Display Name filter with the actual entity's display name
        const ruleLocator = page.getByTestId('query-builder-rule-0');

        await selectRuleControl(
          page,
          ruleLocator.getByTestId('advanced-search-field-select'),
          'Display Name',
          true
        );

        await selectRuleControl(
          page,
          ruleLocator.getByTestId('advanced-search-operator-select'),
          'Contains'
        );

        // entityTypeToTestEntity already yields the nameable response, so do not
        // unwrap it again -- toNameableEntity would read .entityResponseData off
        // something that has no such field and hand back undefined. The old 'pw'
        // fallback then searched for a prefix every seeded entity shares, which
        // passed by accident for most types and failed for Metric and Knowledge
        // Page. Assert the name instead of guessing at it.
        const entityDisplayName = getEntityDisplayName(testEntity);
        expect(
          entityDisplayName,
          `Seeded display name for ${entityType.name}`
        ).toBeTruthy();
        await ruleLocator
          .getByTestId('advanced-search-value')
          .locator('input')
          .clear();
        await ruleLocator
          .getByTestId('advanced-search-value')
          .locator('input')
          .fill(entityDisplayName);

        // Wait for save button to be enabled
        await expect(page.locator('[data-testid="saveButton"]')).toBeEnabled();

        const queryResponse = page.waitForResponse(
          (response) =>
            response.url().includes('/api/v1/search/query') &&
            response.url().includes('index=dataAsset') &&
            response.url().includes(`entityType%22:%22${entityType.index}`)
        );

        await page.locator('[data-testid="saveButton"]').click();
        await queryResponse;

        await waitForAllLoadersToDisappear(page, 'entity-list-skeleton');

        curatedAssetsWidget = await waitForLandingPageWidget(
          page,
          CURATED_ASSETS_WIDGET_KEY
        );

        await expect(
          curatedAssetsWidget.getByTestId(`curated-asset-${entityDisplayName}`)
        ).toBeVisible();

        await redirectToHomePage(page);

        await waitForAllLoadersToDisappear(page, 'entity-list-skeleton');

        curatedAssetsWidget = await waitForLandingPageWidget(
          page,
          CURATED_ASSETS_WIDGET_KEY
        );

        await expect(
          curatedAssetsWidget.getByText(
            `${entityType.displayName} - Display Name Filter`
          )
        ).toBeVisible();

        await waitForAllLoadersToDisappear(page, 'entity-list-skeleton');

        curatedAssetsWidget = await waitForLandingPageWidget(
          page,
          CURATED_ASSETS_WIDGET_KEY
        );

        await expect(
          curatedAssetsWidget.getByTestId(`curated-asset-${entityDisplayName}`)
        ).toBeVisible();

        await navigateToCustomizeLandingPage(page, {
          personaName: persona.responseData.name,
        });

        await removeAndCheckWidget(page, {
          widgetKey: 'KnowledgePanel.CuratedAssets',
        });

        await saveCustomizeLayoutPage(page);
      }
    );
  }

  test(
    'Entity type "ALL" with basic filter',
    migratedTo.split(
      'src/test/browser/landing-page/CuratedAssets.browser.test.tsx',
      'DocStoreResourceIT#personaLayoutIsReadableThroughPersonaAssignment'
    ),
    async ({ page }) => {
      test.slow(true);

      // Add curated asset widget placeholder
      await addCuratedAssetPlaceholder({
        page,
        personaName: persona.responseData.name,
      });

      let curatedAssetsWidget = await waitForLandingPageWidget(
        page,
        CURATED_ASSETS_WIDGET_KEY
      );

      await curatedAssetsWidget
        .getByRole('button', { name: 'Create', exact: true })
        .click();

      await expect(
        page.getByTestId('curated-assets-modal-container')
      ).toBeVisible();

      // Configure widget with ALL entity types
      // Fill widget name
      await page
        .locator('[data-testid="title-input"]')
        .fill('All Entity Types - Initial');

      // Select ALL asset types
      await selectAssetTypes(page, 'all');

      // Add a simple filter condition
      const ruleLocator = page.getByTestId('query-builder-rule-0');
      await selectRuleControl(
        page,
        ruleLocator.getByTestId('advanced-search-field-select'),
        'Deleted',
        true
      );

      await selectRuleControl(
        page,
        ruleLocator.getByTestId('advanced-search-operator-select'),
        'Is'
      );

      await ruleLocator
        .getByTestId('advanced-search-value')
        .locator('label')
        .click();

      await expect(page.locator('[data-testid="saveButton"]')).toBeEnabled();

      const queryResponse = page.waitForResponse(
        (response) =>
          response.url().includes('/api/v1/search/query') &&
          response.url().includes('index=all') &&
          // The saved rule's clause, not an incidental `=true` parameter: the
          // old widget always sent `fetch_source=true`, the card that replaced
          // it sends no boolean parameter at all.
          response.url().includes('%22deleted%22')
      );

      await page.locator('[data-testid="saveButton"]').click();
      await queryResponse;

      await waitForAllLoadersToDisappear(page);

      // Save and verify widget creation
      curatedAssetsWidget = await waitForLandingPageWidget(
        page,
        CURATED_ASSETS_WIDGET_KEY
      );

      await expect(
        curatedAssetsWidget.getByText('All Entity Types - Initial')
      ).toBeVisible();

      // Delete the widget at the end
      await removeAndCheckWidget(page, {
        widgetKey: 'KnowledgePanel.CuratedAssets',
      });

      await saveCustomizeLayoutPage(page);
    }
  );

  test(
    'Multiple entity types with OR conditions',
    migratedTo.split(
      'src/test/browser/landing-page/CuratedAssets.browser.test.tsx',
      'DocStoreResourceIT#personaLayoutIsReadableThroughPersonaAssignment'
    ),
    async ({ page }) => {
      test.slow(true);

      // Create a new curated asset widget
      await addCuratedAssetPlaceholder({
        page,
        personaName: persona.responseData.name,
      });

      let curatedAssetsWidget = await waitForLandingPageWidget(
        page,
        CURATED_ASSETS_WIDGET_KEY
      );

      await curatedAssetsWidget
        .getByRole('button', { name: 'Create', exact: true })
        .click();

      // Configure widget name
      await page.locator('[data-testid="title-input"]').clear();
      await page
        .locator('[data-testid="title-input"]')
        .fill('Charts and Dashboards Bundle');

      // Select Chart and Dashboard
      await selectAssetTypes(page, ['Chart', 'Dashboard']);

      // Add OR conditions
      const ruleLocator1 = page.getByTestId('query-builder-rule-0');
      await selectRuleControl(
        page,
        ruleLocator1.getByTestId('advanced-search-field-select'),
        'Owners',
        true
      );
      await selectRuleControl(
        page,
        ruleLocator1.getByTestId('advanced-search-operator-select'),
        'Is Set'
      );

      await page.getByRole('button', { name: 'Add New Field' }).click();

      // Switch to OR condition (AND is selected by default, click OR button)
      await page
        .getByTestId('advanced-search-conjunction')
        .getByTestId('advanced-search-conjunction-or')
        .click();

      const ruleLocator2 = page.getByTestId('query-builder-rule-1');
      await selectRuleControl(
        page,
        ruleLocator2.getByTestId('advanced-search-field-select'),
        'Deleted',
        true
      );
      await selectRuleControl(
        page,
        ruleLocator2.getByTestId('advanced-search-operator-select'),
        'Is'
      );
      await ruleLocator2
        .getByTestId('advanced-search-value')
        .locator('label')
        .click();

      const queryResponse = page.waitForResponse(
        (response) =>
          response.url().includes('/api/v1/search/query') &&
          response.url().includes('index=dataAsset') &&
          response.url().includes('entityType%22:%22chart') &&
          response.url().includes('entityType%22:%22dashboard')
      );

      // Wait for save button to be enabled
      await expect(page.locator('[data-testid="saveButton"]')).toBeEnabled();

      await page.locator('[data-testid="saveButton"]').click();

      await queryResponse;

      await waitForLandingPageWidget(page, CURATED_ASSETS_WIDGET_KEY);

      // Wait for auto-save to complete before navigating

      await redirectToHomePage(page);

      await waitForAllLoadersToDisappear(page, 'entity-list-skeleton');

      curatedAssetsWidget = await waitForLandingPageWidget(
        page,
        CURATED_ASSETS_WIDGET_KEY
      );

      await expect(
        curatedAssetsWidget
          .getByTestId('curated-assets-rows')
          .getByRole('listitem')
      ).not.toHaveCount(0);

      // Navigate back, delete the widget and save at the end
      await navigateToCustomizeLandingPage(page, {
        personaName: persona.responseData.name,
      });
      await removeAndCheckWidget(page, {
        widgetKey: 'KnowledgePanel.CuratedAssets',
      });
      await saveCustomizeLayoutPage(page);
    }
  );

  test(
    'Multiple entity types with AND conditions',
    migratedTo.split(
      'src/test/browser/landing-page/CuratedAssets.browser.test.tsx',
      'DocStoreResourceIT#personaLayoutIsReadableThroughPersonaAssignment'
    ),
    async ({ page }) => {
      test.slow(true);

      // Create a new curated asset widget
      await addCuratedAssetPlaceholder({
        page,
        personaName: persona.responseData.name,
      });

      let curatedAssetsWidget = await waitForLandingPageWidget(
        page,
        CURATED_ASSETS_WIDGET_KEY
      );

      await curatedAssetsWidget
        .getByRole('button', { name: 'Create', exact: true })
        .click();

      // Configure widget name
      await page.locator('[data-testid="title-input"]').clear();
      await page
        .locator('[data-testid="title-input"]')
        .fill('Data Processing Assets');

      // Select Pipeline, Topic, and ML Model
      await selectAssetTypes(page, ['Pipeline', 'Topic', 'ML Model']);

      // Configure conditions
      const ruleLocator1 = page.getByTestId('query-builder-rule-0');
      await selectRuleControl(
        page,
        ruleLocator1.getByTestId('advanced-search-field-select'),
        'Deleted',
        true
      );
      await selectRuleControl(
        page,
        ruleLocator1.getByTestId('advanced-search-operator-select'),
        'Is'
      );
      await ruleLocator1
        .getByTestId('advanced-search-value')
        .locator('label')
        .click();

      await page.getByRole('button', { name: 'Add New Field' }).click();
      await page
        .getByTestId('advanced-search-conjunction')
        .getByTestId('advanced-search-conjunction-and')
        .click();

      const ruleLocator2 = page.getByTestId('query-builder-rule-1');
      await selectRuleControl(
        page,
        ruleLocator2.getByTestId('advanced-search-field-select'),
        'Display Name',
        true
      );
      await selectRuleControl(
        page,
        ruleLocator2.getByTestId('advanced-search-operator-select'),
        'Contains'
      );

      // Use a common prefix that should match test entities
      await ruleLocator2
        .getByTestId('advanced-search-value')
        .locator('input')
        .clear();
      await ruleLocator2
        .getByTestId('advanced-search-value')
        .locator('input')
        .fill('pw');

      const queryResponse = page.waitForResponse(
        (response) =>
          response.url().includes('/api/v1/search/query') &&
          response.url().includes('index=dataAsset') &&
          response.url().includes('entityType%22:%22pipeline') &&
          response.url().includes('entityType%22:%22topic') &&
          response.url().includes('entityType%22:%22mlmodel')
      );

      // Wait for save button to be enabled
      await expect(page.locator('[data-testid="saveButton"]')).toBeEnabled();

      await page.locator('[data-testid="saveButton"]').click();
      await queryResponse;

      await waitForAllLoadersToDisappear(page, 'entity-list-skeleton');

      // Verify on customize page: widget and at least one entity item
      curatedAssetsWidget = await waitForLandingPageWidget(
        page,
        CURATED_ASSETS_WIDGET_KEY
      );

      await expect(
        curatedAssetsWidget
          .getByTestId('curated-assets-rows')
          .getByRole('listitem')
      ).not.toHaveCount(0);

      // Wait for auto-save to complete before navigating

      // Navigate to landing page to verify widget
      await redirectToHomePage(page);

      await waitForAllLoadersToDisappear(page, 'entity-list-skeleton');

      curatedAssetsWidget = await waitForLandingPageWidget(
        page,
        CURATED_ASSETS_WIDGET_KEY
      );

      await expect(
        curatedAssetsWidget
          .getByTestId('curated-assets-rows')
          .getByRole('listitem')
      ).not.toHaveCount(0);

      // Navigate back, delete the widget and save at the end
      await navigateToCustomizeLandingPage(page, {
        personaName: persona.responseData.name,
      });
      await removeAndCheckWidget(page, {
        widgetKey: 'KnowledgePanel.CuratedAssets',
      });
      await saveCustomizeLayoutPage(page);
    }
  );

  test(
    'Complex nested groups',
    migratedTo.split(
      'src/test/browser/landing-page/CuratedAssets.browser.test.tsx',
      'DocStoreResourceIT#personaLayoutIsReadableThroughPersonaAssignment'
    ),
    async ({ page }) => {
      test.slow(true);

      // Create a new curated asset widget
      await addCuratedAssetPlaceholder({
        page,
        personaName: persona.responseData.name,
      });

      let curatedAssetsWidget = await waitForLandingPageWidget(
        page,
        CURATED_ASSETS_WIDGET_KEY
      );

      await curatedAssetsWidget
        .getByRole('button', { name: 'Create', exact: true })
        .click();

      // Configure widget name
      await page.locator('[data-testid="title-input"]').clear();
      await page
        .locator('[data-testid="title-input"]')
        .fill('Complex Nested Conditions');

      // Select all entity types
      await selectAssetTypes(page, 'all');

      // Create first group with OR conditions
      const ruleLocator1 = page.getByTestId('query-builder-rule-0');
      await selectRuleControl(
        page,
        ruleLocator1.getByTestId('advanced-search-field-select'),
        'Owners',
        true
      );
      await selectRuleControl(
        page,
        ruleLocator1.getByTestId('advanced-search-operator-select'),
        'Any in'
      );
      await selectOption(
        page,
        ruleLocator1.getByTestId('advanced-search-value'),
        'admin',
        true
      );

      // The owners MultiSelect keeps its popup open, and an open react-aria
      // popup hides the rest of the dialog from the accessibility tree. Close it
      // on the modal title (Escape would also dismiss the modal).
      await page.getByTestId('curated-assets-modal-title').click();
      await page.getByRole('button', { name: 'Add New Field' }).click();

      // Switch first group to OR condition (AND is default)
      await page
        .getByTestId('advanced-search-conjunction')
        .getByTestId('advanced-search-conjunction-or')
        .click();

      const ruleLocator2 = page.getByTestId('query-builder-rule-1');
      await selectRuleControl(
        page,
        ruleLocator2.getByTestId('advanced-search-field-select'),
        'Description Status',
        true
      );
      await selectRuleControl(
        page,
        ruleLocator2.getByTestId('advanced-search-operator-select'),
        'Is'
      );
      await selectOption(
        page,
        ruleLocator2.getByTestId('advanced-search-value'),
        'Incomplete'
      );

      // Add another condition
      await page.getByRole('button', { name: 'Add New Field' }).click();

      const ruleLocator3 = page.getByTestId('query-builder-rule-2');
      await selectRuleControl(
        page,
        ruleLocator3.getByTestId('advanced-search-field-select'),
        'Tier',
        true
      );
      await selectRuleControl(
        page,
        ruleLocator3.getByTestId('advanced-search-operator-select'),
        'Is Not'
      );
      await selectOption(
        page,
        ruleLocator3.getByTestId('advanced-search-value'),
        'Tier.Tier5',
        true
      );

      // Wait for save button to be enabled
      await expect(page.locator('[data-testid="saveButton"]')).toBeEnabled();

      const queryResponse = page.waitForResponse(
        (response) =>
          response.url().includes('/api/v1/search/query') &&
          response.url().includes('index=all') &&
          response.url().toLowerCase().includes('tier.tier5')
      );

      await page.locator('[data-testid="saveButton"]').click();
      await queryResponse;

      await waitForAllLoadersToDisappear(page, 'entity-list-skeleton');

      // Verify on customize page: widget and at least one entity item
      curatedAssetsWidget = await waitForLandingPageWidget(
        page,
        CURATED_ASSETS_WIDGET_KEY
      );

      await expect(
        curatedAssetsWidget
          .getByTestId('curated-assets-rows')
          .getByRole('listitem')
      ).not.toHaveCount(0);

      // Wait for auto-save to complete before navigating

      // Navigate to landing page to verify widget
      await redirectToHomePage(page);

      await waitForAllLoadersToDisappear(page, 'entity-list-skeleton');

      curatedAssetsWidget = await waitForLandingPageWidget(
        page,
        CURATED_ASSETS_WIDGET_KEY
      );

      await expect(
        curatedAssetsWidget
          .getByTestId('curated-assets-rows')
          .getByRole('listitem')
      ).not.toHaveCount(0);

      // Navigate back, delete the widget and save at the end
      await navigateToCustomizeLandingPage(page, {
        personaName: persona.responseData.name,
      });
      await removeAndCheckWidget(page, {
        widgetKey: 'KnowledgePanel.CuratedAssets',
      });
      await saveCustomizeLayoutPage(page);
    }
  );

  // An unconfigured widget used to be dropped from the live page, because the
  // old widget had nothing at all to render without a saved filter. The card
  // that replaced it falls back to the built-in certified/Tier-1 rule, so an
  // unconfigured widget is now a meaningful one -- it is in the default layout
  // for exactly that reason. What must not leak to a reader is the editor-only
  // "Create" prompt.
  test(
    'Unconfigured widget falls back to the built-in rule on the live page',
    migratedTo.split(
      'src/test/browser/landing-page/CuratedAssets.browser.test.tsx',
      'DocStoreResourceIT#personaLayoutIsReadableThroughPersonaAssignment'
    ),
    async ({ page }) => {
      test.slow(true);

      await addCuratedAssetPlaceholder({
        page,
        personaName: persona.responseData.name,
      });

      // Save without creating any widget configuration. Wait for the layout to
      // persist before leaving: navigating away mid-request drops the save, and
      // the live page then renders whatever layout the previous test left.
      await expect(page.locator('[data-testid="save-button"]')).toBeEnabled();
      await saveCustomizeLayoutPage(page);

      await redirectToHomePage(page);

      const curatedAssetsWidget = await waitForLandingPageWidget(
        page,
        CURATED_ASSETS_WIDGET_KEY
      );

      await expect(
        curatedAssetsWidget.getByTestId('widget-empty-state')
      ).toBeHidden();
      // Exact: the empty state below it reads "No assets match this rule yet".
      await expect(
        curatedAssetsWidget.getByText('Rule', { exact: true })
      ).toBeVisible();

      await navigateToCustomizeLandingPage(page, {
        personaName: persona.responseData.name,
      });

      await removeAndCheckWidget(page, {
        widgetKey: CURATED_ASSETS_WIDGET_KEY,
      });

      await saveCustomizeLayoutPage(page);
    }
  );
});
