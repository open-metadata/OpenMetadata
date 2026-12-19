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

/**
 * E2E tests for Context Center → AI Context → [persona] → Rule builder.
 *
 * Coverage:
 *  - Rule CRUD (create / edit / delete)
 *  - Filter validation: a complete condition saves
 *  - Regression for issue #31564 / PR #31565: a fully-filled single-value condition
 *    on a normal field (Description Contains "…") was incorrectly rejected with
 *    "Finish or remove the unfinished condition before saving" before the fix.
 *    Root cause: `elasticSearchFormat` passed raw `config` instead of `extendedConfig`
 *    to `buildEsRule` in the single-value branch, causing widget resolution to fail.
 *  - Entity-type change resets an incomplete filter and unblocks save
 *  - Duplicate name validation
 *  - Match-preview and "View in Explore" link visible in the drawer
 */

import { Locator, Page } from '@playwright/test';
import { expect, test as base } from '../../support/fixtures/base';
import { PersonaClass } from '../../support/persona/PersonaClass';
import { AdminClass } from '../../support/user/AdminClass';
import { performAdminLogin } from '../../utils/admin';
import { selectOption } from '../../utils/advancedSearch';
import { chooseSelectOption, toastNotification } from '../../utils/common';
import { openPersonaAIContext } from '../../utils/personaAIContext';
import { waitForResponseWithStatus } from '../../utils/waitHelpers';

// ---------------------------------------------------------------------------
// Fixtures and shared state
// ---------------------------------------------------------------------------

const persona = new PersonaClass();

const test = base.extend<{ adminPage: Page }>({
  adminPage: async ({ browser }, use) => {
    const admin = new AdminClass();
    const page = await browser.newPage();
    await admin.signIn(page);
    await use(page);
    await page.close();
  },
});

// ---------------------------------------------------------------------------
// Helpers
// ---------------------------------------------------------------------------

// Post antd->core migration each rule field/operator renders a core
// Select.ComboBox (OMFieldSelect). The default "owners" rule leaves an empty,
// hidden `<div class="rule--field">` first in the DOM, so scope to the
// container that actually holds a combobox — the pre-migration
// `[data-testid=advanced-search-field-select] .ant-select` selector filtered these out implicitly.
// The filter this used to carry excluded RAQB's non-combobox field markup.
// The canvas renders one combobox per control, so the testid is exact.
const comboboxField = (scope: Page | Locator, testId: string): Locator =>
  scope.getByTestId(testId);

const openPersonaContext = async (page: Page) =>
  openPersonaAIContext(page, persona.data.name);

/**
 * Opens the Add Rule drawer. Before any rules exist the empty-state button is
 * shown; once rules exist the header button is used instead.
 */
const openAddRuleDrawer = async (page: Page) => {
  const emptyBtn = page.getByTestId('empty-add-context-rule');
  const headerBtn = page.getByTestId('add-context-rule');
  // The header button renders with or without rules, and locator.isVisible()
  // does not wait — so wait for the header before checking the empty state.
  await expect(headerBtn).toBeVisible();
  if (await emptyBtn.isVisible()) {
    await emptyBtn.click();
  } else {
    await headerBtn.click();
  }
  await expect(page.getByTestId('form-heading')).toBeVisible();
};

/** Clicks Save Rule and waits for the API to respond with 200. */
const saveRule = async (page: Page) => {
  const saved = waitForResponseWithStatus(
    page,
    (r) =>
      r.url().includes('/api/v1/personas/') &&
      r.url().includes('/aiContext/rules') &&
      ['POST', 'PUT'].includes(r.request().method()),
    200
  );
  await page.getByRole('button', { name: 'Save Rule' }).click();
  await saved;
};

/** Deletes the rule card whose visible text contains `ruleName`. */
const deleteRuleByName = async (page: Page, ruleName: string) => {
  await page
    .getByTestId('context-rule-card')
    .filter({ hasText: ruleName })
    .getByTestId('delete-context-rule')
    .click();
  await expect(page.getByTestId('delete-modal')).toBeVisible();
  const deleted = waitForResponseWithStatus(
    page,
    (r) =>
      r.url().includes('/api/v1/personas/') &&
      r.url().includes('/aiContext/rules/') &&
      r.request().method() === 'DELETE',
    200
  );
  await page.getByTestId('confirm-button').click();
  await deleted;
};

// ---------------------------------------------------------------------------
// All tests are wrapped in describe.serial because they share a single
// PersonaClass instance. Running tests in parallel would cause the CRUD
// test's "empty state" assertion to race against filter/editor tests that
// concurrently create rules on the same persona, producing flaky failures.
// This matches the pattern used in PersonaAIContext.spec.ts.
// ---------------------------------------------------------------------------

test.describe.serial('Persona AI Context — Rule Builder', () => {
  test.beforeAll(async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    await persona.create(apiContext);
    await afterAction();
  });

  test.afterAll(async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    await persona.delete(apiContext);
    await afterAction();
  });

  // -------------------------------------------------------------------------
  // Rule CRUD — one test with steps because the flow is inherently sequential:
  // edit and delete depend on the rule created in earlier steps.
  // -------------------------------------------------------------------------

  test('Persona AI Context — Rule CRUD: empty state → create → edit → delete', async ({
    adminPage: page,
  }) => {
    const RULE_NAME = 'ai-context-crud-rule';
    const RULE_NAME_EDITED = 'ai-context-crud-rule-edited';

    await openPersonaContext(page);

    await test.step('empty state shows Add Rule button before any rules exist', async () => {
      await expect(page.getByTestId('empty-add-context-rule')).toBeVisible();
      await expect(page.getByText('No AI context rules yet')).toBeVisible();
    });

    await test.step('open Add Rule drawer', async () => {
      await openAddRuleDrawer(page);
      await expect(page.getByTestId('form-heading')).toContainText('Add Rule');
    });

    await test.step('fill in rule name and verify drawer anatomy', async () => {
      await page.getByTestId('context-rule-name').fill(RULE_NAME);
      await expect(
        page.getByTestId('context-rule-match-preview')
      ).toBeVisible();
      await expect(
        page.getByRole('link', { name: 'View in Explore' })
      ).toBeVisible();
    });

    await test.step('save succeeds and rule card appears', async () => {
      await saveRule(page);
      await toastNotification(page, /AI context rule saved\./);
      await expect(
        page.getByTestId('context-rule-card').filter({ hasText: RULE_NAME })
      ).toBeVisible();
    });

    await test.step('edit rule name', async () => {
      await page
        .getByTestId('context-rule-card')
        .filter({ hasText: RULE_NAME })
        .getByTestId('edit-context-rule')
        .click();
      await expect(page.getByTestId('form-heading')).toContainText('Edit Rule');
      await page.getByTestId('context-rule-name').clear();
      await page.getByTestId('context-rule-name').fill(RULE_NAME_EDITED);
      await saveRule(page);
      await toastNotification(page, /AI context rule saved\./);
      await expect(
        page
          .getByTestId('context-rule-card')
          .filter({ hasText: RULE_NAME_EDITED })
      ).toBeVisible();
    });

    await test.step('delete rule and return to empty state', async () => {
      await deleteRuleByName(page, RULE_NAME_EDITED);
      await toastNotification(page, /AI context rule deleted\./);
      await expect(page.getByTestId('empty-add-context-rule')).toBeVisible();
    });
  });

  // -------------------------------------------------------------------------
  // Filter validation
  // -------------------------------------------------------------------------

  test.describe('Persona AI Context — Filter validation', () => {
    /**
     * Regression for issue #31564 / PR #31565.
     *
     * Before the fix, `elasticSearchFormat` forwarded the raw `config` (not
     * `extendedConfig`) to `buildEsRule` in the single-value path, so
     * `getWidgetForFieldOp` returned `undefined` and the rule appeared "empty" to
     * `hasUnfinishedRule`. This caused any fully-completed normal field condition
     * (Description Contains, Service Is, Owner Is, …) to be rejected at save time
     * with the "unfinished condition" message.
     *
     * We use the `Description` field (type: 'text', operator: 'Contains') because
     * its value is a plain text input — no async dropdown fetch — so the test is
     * deterministic across environments regardless of what entities exist.
     */
    test('fully-completed Description Contains condition allows save — regression #31564', async ({
      adminPage: page,
    }) => {
      await openPersonaContext(page);
      await openAddRuleDrawer(page);
      await page
        .getByTestId('context-rule-name')
        .fill('filter-regression-31564');

      await test.step('add a condition row', async () => {
        await page.getByTestId('add-context-condition').click();
        // Wait for the condition row's field selector to appear instead of a fixed delay
        await expect(
          comboboxField(page, 'advanced-search-field-select').filter({
            visible: true,
          })
        ).not.toHaveCount(0);
      });

      await test.step('select the Description field (text type, no async fetch)', async () => {
        // Scope to the container that actually holds a combobox — the default
        // "owners" rule leaves an empty hidden .rule--field first in the DOM.
        await selectOption(
          page,
          comboboxField(page, 'advanced-search-field-select').filter({
            visible: true,
          }),
          'Description',
          true
        );
      });

      await test.step('select Contains operator (required before text widget appears)', async () => {
        // Description field uses match_phrase operators; text widget only renders
        // after an operator is chosen — select "Contains" (match_phrase)
        const operatorLocator = comboboxField(
          page,
          'advanced-search-operator-select'
        ).filter({ visible: true });
        await expect(operatorLocator).toBeVisible({ timeout: 5000 });
        await selectOption(page, operatorLocator, 'Contains', false);
      });

      await test.step('type a value in the text widget', async () => {
        const textInput = page
          .locator(
            '[data-testid=advanced-search-value] input[type="text"]:not([role="combobox"])'
          )
          .filter({ visible: true });
        await textInput.waitFor({ state: 'visible' });
        await textInput.fill('important data asset');
      });

      await test.step('Save Rule must NOT show the filter error — condition is complete', async () => {
        await page.getByRole('button', { name: 'Save Rule' }).click();
        // If the pre-fix bug is present the error testid appears; with the fix it must not.
        await expect(
          page.getByTestId('context-rule-filter-error')
        ).not.toBeVisible();
      });

      await test.step('rule saves successfully', async () => {
        await toastNotification(page, /AI context rule saved\./);
      });

      await deleteRuleByName(page, 'filter-regression-31564');
    });

    test('changing entity type clears an incomplete filter and unblocks save', async ({
      adminPage: page,
    }) => {
      await openPersonaContext(page);
      await openAddRuleDrawer(page);
      await page
        .getByTestId('context-rule-name')
        .fill('entity-type-switch-test');

      await test.step('add an empty condition — save must be blocked', async () => {
        await page.getByTestId('add-context-condition').click();
        // Wait for the condition row's field selector to appear instead of a fixed delay
        await expect(
          comboboxField(page, 'advanced-search-field-select').filter({
            visible: true,
          })
        ).not.toHaveCount(0);
        await page.getByRole('button', { name: 'Save Rule' }).click();
        await expect(
          page.getByTestId('context-rule-filter-error')
        ).toBeVisible();
      });

      await test.step('switch entity type — filter must reset and unblock save', async () => {
        // react-aria can close the listbox mid-click and detach the option,
        // dropping the selection so the filter is never reset and the save stays
        // blocked — the source of this test's flakiness. selectOption
        // re-resolves the trigger's expanded state and reopens the popover before
        // retrying the option click.
        await chooseSelectOption(
          page.getByTestId('context-rule-entity-type'),
          page.getByRole('listbox').locator('[data-key="metric"]'),
          page
            .getByTestId('context-rule-entity-type')
            .getByRole('button', { name: /metric/i })
        );
        await saveRule(page);
        await toastNotification(page, /AI context rule saved\./);
      });

      await deleteRuleByName(page, 'entity-type-switch-test');
    });

    test('duplicate rule name is rejected with a validation error', async ({
      adminPage: page,
    }) => {
      const DUPE_NAME = 'duplicate-name-test';

      await openPersonaContext(page);

      await test.step('create first rule', async () => {
        await openAddRuleDrawer(page);
        await page.getByTestId('context-rule-name').fill(DUPE_NAME);
        await saveRule(page);
        await toastNotification(page, /AI context rule saved\./);
      });

      await test.step('try to create a second rule with the same name', async () => {
        await openAddRuleDrawer(page);
        await page.getByTestId('context-rule-name').fill(DUPE_NAME);
        await page.getByRole('button', { name: 'Save Rule' }).click();
        await expect(page.getByText('Name already exists')).toBeVisible();
      });

      await page.keyboard.press('Escape');
      await deleteRuleByName(page, DUPE_NAME);
    });
  });
});
