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
 * Coverage: Rule CRUD (create / edit / delete) against the real server. Filter
 * validation, the #31564 regression, entity-type reset and duplicate-name checks
 * are page behaviour, covered in PersonaAIContextRules.browser.test.tsx.
 */

import { Page } from '@playwright/test';
import { expect, test as base } from '../../support/fixtures/base';
import { PersonaClass } from '../../support/persona/PersonaClass';
import { AdminClass } from '../../support/user/AdminClass';
import { performAdminLogin } from '../../utils/admin';
import { toastNotification } from '../../utils/common';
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
});
