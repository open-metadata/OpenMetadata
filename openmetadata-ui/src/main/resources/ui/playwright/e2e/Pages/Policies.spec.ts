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
import test, { expect, Page } from '@playwright/test';
import { PLAYWRIGHT_BASIC_TEST_TAG_OBJ } from '../../constant/config';
import {
  DEFAULT_POLICIES,
  DESCRIPTION,
  ERROR_MESSAGE_VALIDATION,
  NEW_RULE_DESCRIPTION,
  NEW_RULE_NAME,
  POLICY_NAME,
  RULE_DESCRIPTION,
  RULE_DETAILS,
  RULE_NAME,
  UPDATED_DESCRIPTION,
  UPDATED_POLICY_NAME,
  UPDATED_RULE_NAME,
} from '../../constant/permission';
import { GlobalSettingOptions } from '../../constant/settings';
import {
  PolicyClass,
  PolicyRulesType,
} from '../../support/access-control/PoliciesClass';
import {
  chooseSelectOption,
  closeFirstPopupAlert,
  descriptionBox,
  fillDescriptionBox,
  getApiContext,
  getDescriptionBox,
  redirectToHomePage,
  toastNotification,
} from '../../utils/common';
import { waitForAllLoadersToDisappear } from '../../utils/entity';
import { validateFormNameFieldInput } from '../../utils/form';
import { getElementWithPagination } from '../../utils/roles';
import { settingClick } from '../../utils/sidebar';

test.use({ storageState: 'playwright/.auth/admin.json' });

const addRule = async (
  page: Page,
  rulename: string,
  ruleDescription: string,
  descriptionIndex: number,
  rejectsInvalidCondition = false
) => {
  await page.getByTestId('rule-name').getByRole('textbox').fill(rulename);

  await page
    .locator(descriptionBox)
    .nth(descriptionIndex)
    .fill(ruleDescription);

  // Select "All" resources, then all operations for them. The form's mount-time
  // resource/function fetches rebuild these options, so a plain click can hold a
  // detached option; chooseSelectOption reopens and retries.
  const resources = page.getByTestId('resources');
  await chooseSelectOption(
    resources,
    page.getByRole('option', { name: 'All', exact: true })
  );
  await resources.getByRole('combobox').press('Escape');

  const operations = page.getByTestId('operations');
  await chooseSelectOption(
    operations,
    page.getByRole('option', { name: 'All', exact: true })
  );
  await operations.getByRole('combobox').press('Escape');

  if (rejectsInvalidCondition) {
    const invalidResponse = page.waitForResponse(
      '/api/v1/policies/validation/condition/*'
    );
    await page
      .getByTestId('condition')
      .getByRole('combobox')
      .fill(RULE_DETAILS.inValidCondition);
    await invalidResponse;

    await expect(page.getByTestId('condition-error')).toContainText(
      '❌ Invalid condition'
    );
  }

  // Typing the condition validates it, so the listener goes up first.
  const conditionResponse = page.waitForResponse(
    '/api/v1/policies/validation/condition/*'
  );
  await page
    .getByTestId('condition')
    .getByRole('combobox')
    .fill(RULE_DETAILS.condition);
  await conditionResponse;

  await expect(page.locator('[data-testid="condition-success"]')).toContainText(
    '✅ Valid condition'
  );

  await page.locator('[data-testid="submit-btn"]').click();
};

test.describe(
  'Policy page should work properly',
  PLAYWRIGHT_BASIC_TEST_TAG_OBJ,
  () => {
    test.beforeEach('Visit entity details page', async ({ page }) => {
      await redirectToHomePage(page);
      await settingClick(page, GlobalSettingOptions.POLICIES);
      await waitForAllLoadersToDisappear(page);
    });

    test('Add new policy with invalid condition', async ({ page }) => {
      test.slow(true);

      await test.step('Default Policies and Roles should be displayed', async () => {
        for (const policy of Object.values(DEFAULT_POLICIES)) {
          const policyElement = page.locator('[data-testid="policy-name"]', {
            hasText: policy,
          });

          await getElementWithPagination(page, policyElement, false);
        }
      });

      await test.step('Add new policy', async () => {
        await page.locator('[data-testid="add-policy"]').click();

        await expect(
          page.locator('[data-testid="inactive-link"]')
        ).toBeVisible();

        await page.getByTestId('policy-name').fill(POLICY_NAME);
        await validateFormNameFieldInput({
          page,
          value: POLICY_NAME,
          fieldName: 'Name',
          fieldSelector: '[data-testid="policy-name"]',
          errorDivSelector: '#name_help',
        });

        await getDescriptionBox(page).nth(0).fill(DESCRIPTION);

        await addRule(page, RULE_NAME, RULE_DESCRIPTION, 1, true);

        await expect(page.locator('[data-testid="inactive-link"]')).toHaveText(
          POLICY_NAME
        );

        await expect(page.getByText(RULE_NAME, { exact: true })).toBeVisible();

        await expect(
          page
            .locator(
              '[data-testid="asset-description-container"] [data-testid="viewer-container"]'
            )
            .nth(0)
        ).toContainText(DESCRIPTION);

        await expect(
          page
            .getByTestId('rule-card')
            .filter({ has: page.getByText(RULE_NAME, { exact: true }) })
            .getByTestId('description')
            .getByTestId('markdown-parser')
        ).toContainText(RULE_DESCRIPTION);

        await page.locator('[data-testid="rule-name"]').click();

        await expect(page.locator('[data-testid="resources"]')).toContainText(
          RULE_DETAILS.resources
        );

        await expect(page.locator('[data-testid="operations"]')).toContainText(
          RULE_DETAILS.operations
        );

        await expect(page.locator('[data-testid="effect"]')).toContainText(
          RULE_DETAILS.effect
        );

        await expect(page.locator('[data-testid="condition"]')).toContainText(
          RULE_DETAILS.condition
        );
      });

      await test.step('Edit policy description', async () => {
        await page.locator('[data-testid="edit-description"]').click();

        await fillDescriptionBox(page, `${UPDATED_DESCRIPTION}-${POLICY_NAME}`);

        await page.locator('[data-testid="save"]').click();

        await expect(
          page
            .locator(
              '[data-testid="asset-description-container"] [data-testid="viewer-container"]'
            )
            .nth(0)
        ).toContainText(`${UPDATED_DESCRIPTION}-${POLICY_NAME}`);
      });

      await test.step('Edit policy display name', async () => {
        await page.getByTestId('manage-button').click();
        await page.getByTestId('rename-button-title').click();
        await page.locator('#displayName').click();
        await page.locator('#displayName').fill(UPDATED_POLICY_NAME);
        await page.getByTestId('save-button').click();

        await expect(
          page.getByTestId('entity-header-display-name')
        ).toContainText(UPDATED_POLICY_NAME);
      });

      await test.step('Add new rule', async () => {
        await page.locator('[data-testid="add-rule"]').click();

        await addRule(page, NEW_RULE_NAME, NEW_RULE_DESCRIPTION, 0);

        await expect(
          page.getByText(NEW_RULE_NAME, { exact: true })
        ).toBeVisible();

        await page.getByText(NEW_RULE_NAME, { exact: true }).click();

        await expect(
          page.locator('[data-testid="resources"]').last()
        ).toContainText(RULE_DETAILS.resources);

        await expect(
          page.locator('[data-testid="operations"]').last()
        ).toContainText(RULE_DETAILS.operations);

        await expect(
          page.locator('[data-testid="effect"]').last()
        ).toContainText(RULE_DETAILS.effect);

        await expect(
          page.locator('[data-testid="condition"]').last()
        ).toContainText(RULE_DETAILS.condition);
      });

      await test.step('Edit rule name for created Rule', async () => {
        await page
          .locator(`[data-testid="manage-button-${NEW_RULE_NAME}"]`)
          .click();

        await page.locator('[data-testid="edit-rule"]').click();

        await page
          .getByTestId('rule-name')
          .getByRole('textbox')
          .fill(UPDATED_RULE_NAME);

        await page.locator('[data-testid="submit-btn"]').click();

        await expect(page).toHaveURL(new RegExp(POLICY_NAME));

        await expect(
          page.getByText(UPDATED_RULE_NAME, { exact: true })
        ).toBeVisible();
      });

      await test.step('Delete new rule', async () => {
        await page
          .locator(`[data-testid="manage-button-${UPDATED_RULE_NAME}"]`)
          .click();

        await page.locator('[data-testid="delete-rule"]').click();

        await expect(
          page.getByText(UPDATED_RULE_NAME, { exact: true })
        ).not.toBeVisible();
      });

      await test.step('Delete last rule and validate', async () => {
        await page
          .locator(`[data-testid="manage-button-${RULE_NAME}"]`)
          .click();

        await page.locator('[data-testid="delete-rule"]').click();

        await toastNotification(
          page,
          ERROR_MESSAGE_VALIDATION.lastRuleCannotBeRemoved
        );

        // Close the toast to prevent it from interfering with the next step
        await closeFirstPopupAlert(page);
      });

      await test.step('Delete created policy', async () => {
        await settingClick(page, GlobalSettingOptions.POLICIES);
        await waitForAllLoadersToDisappear(page);
        const policyElement = page.locator('[data-testid="policy-name"]', {
          hasText: UPDATED_POLICY_NAME,
        });
        await getElementWithPagination(page, policyElement, false);

        const deleteButton = page.locator(
          `[data-testid="delete-action-${UPDATED_POLICY_NAME}"]`
        );
        await deleteButton.waitFor({ state: 'visible' });
        await deleteButton.click();

        await expect(page.getByTestId('delete-modal')).toBeVisible();

        await page.locator('[data-testid="confirm-button"]').click();

        await expect(
          page.getByText(UPDATED_POLICY_NAME, { exact: true })
        ).not.toBeVisible();
      });
    });

    test('Policy should have associated rules and teams', async ({ page }) => {
      const policyElement = page.locator('[data-testid="policy-name"]', {
        hasText: DEFAULT_POLICIES.organizationPolicy,
      });
      await getElementWithPagination(page, policyElement, false);

      const policyResponsePromise = page.waitForResponse(
        '/api/v1/policies/name/OrganizationPolicy?fields=owners%2Clocation%2Cteams%2Croles'
      );

      await page
        .getByRole('link', {
          name: DEFAULT_POLICIES.organizationPolicy,
          exact: true,
        })
        .click();

      await policyResponsePromise;

      await expect(
        page.getByText('OrganizationPolicy-NoOwner-Rule')
      ).toBeVisible();

      await expect(
        page.getByText('OrganizationPolicy-Owner-Rule')
      ).toBeVisible();

      await page.getByRole('tab', { name: 'Roles', exact: true }).click();

      await expect(
        page.getByRole('tabpanel', { name: 'Roles', exact: true })
      ).toBeVisible();

      await page.getByRole('tab', { name: 'Teams', exact: true }).click();

      await expect(
        page.getByRole('link', { name: 'Organization', exact: true })
      ).toBeVisible();
    });

    test('Delete policy action from manage button options', async ({
      page,
    }) => {
      // API-create + full page reload + paginated list scan + manage/delete
      // confirmation is 6+ heavy ops in one test. Under merge-queue load a
      // single reload can eat 20 s alone, pushing total past the 60 s default.
      // test.slow() triples the budget so a slow shard finishes cleanly.
      test.slow();

      const { apiContext, afterAction } = await getApiContext(page);

      const policy = new PolicyClass();
      const policyRules: PolicyRulesType[] = [
        {
          name: `${RULE_NAME}`,
          resources: ['bot'],
          operations: ['ViewAll'],
          effect: 'allow',
        },
      ];
      const policyLocator = page.locator(
        `[data-testid="policy-name"][href="/settings/access/policies/${encodeURIComponent(
          policy.data.name
        )}"]`
      );

      await policy.create(apiContext, policyRules);

      await page.reload({ waitUntil: 'domcontentloaded' });

      await waitForAllLoadersToDisappear(page);

      await getElementWithPagination(page, policyLocator);

      await page.getByTestId('manage-button').click();
      await page.getByTestId('delete-button').click();
      const deletePolicy = page.waitForResponse(
        (response) =>
          response.request().method() === 'DELETE' &&
          response.url().includes(`/api/v1/policies/${policy.responseData.id}`)
      );
      await page.locator('[data-testid="confirm-button"]').click();
      expect((await deletePolicy).ok()).toBeTruthy();

      await expect(policyLocator).not.toBeVisible();

      await policy.delete(apiContext);
      await afterAction();
    });
  }
);
