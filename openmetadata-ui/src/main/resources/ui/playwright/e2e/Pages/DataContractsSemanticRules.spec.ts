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
import { DateTime } from 'luxon';
import {
  DATA_CONTRACT_SEMANTICS1,
  DATA_CONTRACT_SEMANTIC_OPERATIONS,
} from '../../constant/dataContracts';
import { migratedTo } from '../../constant/migration';
import { DataProduct } from '../../support/domain/DataProduct';
import { Domain } from '../../support/domain/Domain';
import { EntityTypeEndpoint } from '../../support/entity/Entity.interface';
import { TableClass } from '../../support/entity/TableClass';
import { TeamClass } from '../../support/team/TeamClass';
import { UserClass } from '../../support/user/UserClass';
import { performAdminLogin } from '../../utils/admin';
import { selectOption, selectRange } from '../../utils/advancedSearch';
import {
  assignDataProduct,
  getApiContext,
  redirectToHomePage,
  removeDataProduct,
} from '../../utils/common';
import {
  clickEditContractButton,
  performInitialStepForRules,
  reloadContractPage,
  saveAndTriggerDataContractValidation,
  triggerContractValidation,
} from '../../utils/dataContracts';
import { setDomain } from '../../utils/domainPicker';
import {
  addOwner,
  removeOwnersFromList,
  updateDescription,
  updateDisplayNameForEntity,
  updateOwner,
  waitForAllLoadersToDisappear,
} from '../../utils/entity';
import { test } from '../fixtures/pages';

/**
 * Clearing a description through the editor is not reliable: ProseMirror can
 * move its caret back over the selection Playwright sets, so the Delete key
 * removes nothing and the old text is saved again. These tests are about the
 * contract rules, not the editor, so remove the description through the API.
 */
const removeTableDescription = async (page: Page, table: TableClass) => {
  const { apiContext, afterAction } = await getApiContext(page);
  const { entity } = await table.patch({
    apiContext,
    patchData: [{ op: 'remove', path: '/description' }],
  });
  await afterAction();

  expect(entity.description).toBeUndefined();
};

test.describe('Data Contracts Semantics Rule Owner', () => {
  const user = new UserClass();
  const user2 = new UserClass();
  const team = new TeamClass();
  const team2 = new TeamClass();

  test.beforeAll('Setup pre-requests', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    await user.create(apiContext);
    await user2.create(apiContext);
    await afterAction();
  });

  test(
    'Validate Owner Rule Is',
    migratedTo.split(
      'src/test/browser/data-contracts/DataContractSemantics.Owner.browser.test.tsx',
      'DataContractSemanticsRuleIT#ownerIs'
    ),
    async ({ page, browser }) => {
      let contractId: string | undefined;

      test.slow();

      const { apiContext, afterAction } = await performAdminLogin(browser);
      const table = new TableClass();
      await table.create(apiContext);
      await team.create(apiContext);
      await team2.create(apiContext);

      await afterAction();

      await test.step('Open contract section and start adding contract', async () => {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);

        await addOwner({
          page,
          owner: team.responseData.displayName,
          type: 'Teams',
          endpoint: EntityTypeEndpoint.Table,
          dataTestId: 'data-assets-header',
        });

        await performInitialStepForRules(page);
      });

      await test.step('Owner with is condition should passed with same team owner', async () => {
        await page.getByRole('tab', { name: 'Semantics' }).click();

        await page.fill('#semantics_0_name', DATA_CONTRACT_SEMANTICS1.name);
        await page.fill(
          '#semantics_0_description',
          DATA_CONTRACT_SEMANTICS1.description
        );

        const ruleLocator = page.getByTestId('query-builder-group-card');
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-field-select'),
          'Owners',
          true
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-operator-select'),
          DATA_CONTRACT_SEMANTIC_OPERATIONS.is
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-value'),
          team.responseData.displayName,
          true
        );

        // save and trigger contract validation
        contractId = (
          (await saveAndTriggerDataContractValidation(page, true)) as {
            id?: string;
          }
        )?.id;
        expect(contractId).toBeTruthy();

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Passed');
        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).not.toBeVisible();
      });

      await test.step('Owner with is condition should failed with different owner', async () => {
        await updateOwner({
          page,
          owner: team2.responseData.displayName,
          type: 'Teams',
          endpoint: EntityTypeEndpoint.Table,
          dataTestId: 'data-assets-header',
        });

        await triggerContractValidation(page, contractId);

        await reloadContractPage(page);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Failed');

        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).toContainText('Contract Failed');
      });
    }
  );

  test(
    'Validate Owner Rule Is_Not',
    migratedTo.split(
      'src/test/browser/data-contracts/DataContractSemantics.Owner.browser.test.tsx',
      'DataContractSemanticsRuleIT#ownerIsNot'
    ),
    async ({ page, browser }) => {
      let contractId: string | undefined;

      test.slow();

      const { apiContext, afterAction } = await performAdminLogin(browser);
      const table = new TableClass();
      await table.create(apiContext);
      await afterAction();

      await test.step('Open contract section and start adding contract', async () => {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);

        await addOwner({
          page,
          owner: user2.getUserDisplayName(),
          type: 'Users',
          endpoint: EntityTypeEndpoint.Table,
          dataTestId: 'data-assets-header',
        });

        await performInitialStepForRules(page);
      });

      await test.step('Owner with is not condition should passed with different owner', async () => {
        await page.getByRole('tab', { name: 'Semantics' }).click();

        await page.fill('#semantics_0_name', DATA_CONTRACT_SEMANTICS1.name);
        await page.fill(
          '#semantics_0_description',
          DATA_CONTRACT_SEMANTICS1.description
        );

        const ruleLocator = page.getByTestId('query-builder-group-card');
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-field-select'),
          'Owners',
          true
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-operator-select'),
          DATA_CONTRACT_SEMANTIC_OPERATIONS.is_not
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-value'),
          user.getUserDisplayName(),
          true
        );

        // save and trigger contract validation
        contractId = (
          (await saveAndTriggerDataContractValidation(page, true)) as {
            id?: string;
          }
        )?.id;
        expect(contractId).toBeTruthy();

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Passed');
        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).not.toBeVisible();
      });

      await test.step('Owner with is not condition should failed with same owner', async () => {
        await removeOwnersFromList({
          page,
          ownerNames: [user2.getUserDisplayName()],
          endpoint: EntityTypeEndpoint.Table,
          dataTestId: 'data-assets-header',
        });

        await updateOwner({
          page,
          owner: user.getUserDisplayName(),
          type: 'Users',
          endpoint: EntityTypeEndpoint.Table,
          dataTestId: 'data-assets-header',
        });

        await triggerContractValidation(page, contractId);

        await reloadContractPage(page);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Failed');

        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).toContainText('Contract Failed');
      });
    }
  );

  test(
    'Validate Owner Rule Any_In',
    migratedTo.split(
      'src/test/browser/data-contracts/DataContractSemantics.Owner.browser.test.tsx',
      'DataContractSemanticsRuleIT#ownerAnyIn'
    ),
    async ({ page, browser }) => {
      let contractId: string | undefined;

      test.slow();

      const { apiContext, afterAction } = await performAdminLogin(browser);
      const table = new TableClass();
      await table.create(apiContext);
      await afterAction();

      await test.step('Open contract section and start adding contract', async () => {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);

        await addOwner({
          page,
          owner: user2.getUserDisplayName(),
          type: 'Users',
          endpoint: EntityTypeEndpoint.Table,
          dataTestId: 'data-assets-header',
        });

        await performInitialStepForRules(page);
      });

      await test.step("Should Failed since entity owner doesn't make the list of any_in", async () => {
        await page.getByRole('tab', { name: 'Semantics' }).click();

        await page.fill('#semantics_0_name', DATA_CONTRACT_SEMANTICS1.name);
        await page.fill(
          '#semantics_0_description',
          DATA_CONTRACT_SEMANTICS1.description
        );

        const ruleLocator = page.getByTestId('query-builder-group-card');
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-field-select'),
          'Owners',
          true
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-operator-select'),
          DATA_CONTRACT_SEMANTIC_OPERATIONS.any_in
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-value'),
          user.getUserDisplayName(),
          true
        );

        // save and trigger contract validation
        contractId = (
          (await saveAndTriggerDataContractValidation(page, true)) as {
            id?: string;
          }
        )?.id;

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Failed');

        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).toContainText('Contract Failed');
      });

      await test.step('Should Passed since entity owner present in the list of any_in', async () => {
        await removeOwnersFromList({
          page,
          ownerNames: [user2.getUserDisplayName()],
          endpoint: EntityTypeEndpoint.Table,
          dataTestId: 'data-assets-header',
        });

        await updateOwner({
          page,
          owner: user.getUserDisplayName(),
          type: 'Users',
          endpoint: EntityTypeEndpoint.Table,
          dataTestId: 'data-assets-header',
        });

        await triggerContractValidation(page, contractId);

        await reloadContractPage(page);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Passed');
        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).not.toBeVisible();
      });
    }
  );

  test(
    'Validate Owner Rule Not_In',
    migratedTo.split(
      'src/test/browser/data-contracts/DataContractSemantics.Owner.browser.test.tsx',
      'DataContractSemanticsRuleIT#ownerNotIn'
    ),
    async ({ page, browser }) => {
      let contractId: string | undefined;

      test.slow();

      const { apiContext, afterAction } = await performAdminLogin(browser);
      const table = new TableClass();
      await table.create(apiContext);
      await afterAction();

      await test.step('Open contract section and start adding contract', async () => {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);

        await addOwner({
          page,
          owner: user2.getUserDisplayName(),
          type: 'Users',
          endpoint: EntityTypeEndpoint.Table,
          dataTestId: 'data-assets-header',
        });

        await performInitialStepForRules(page);
      });

      await test.step("Should Passed since entity owner doesn't make the list of not_in", async () => {
        await page.getByRole('tab', { name: 'Semantics' }).click();

        await page.fill('#semantics_0_name', DATA_CONTRACT_SEMANTICS1.name);
        await page.fill(
          '#semantics_0_description',
          DATA_CONTRACT_SEMANTICS1.description
        );

        const ruleLocator = page.getByTestId('query-builder-group-card');
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-field-select'),
          'Owners',
          true
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-operator-select'),
          DATA_CONTRACT_SEMANTIC_OPERATIONS.not_in
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-value'),
          user.getUserDisplayName(),
          true
        );

        // save and trigger contract validation
        contractId = (
          (await saveAndTriggerDataContractValidation(page, true)) as {
            id?: string;
          }
        )?.id;
        expect(contractId).toBeTruthy();

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Passed');
        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).not.toBeVisible();
      });

      await test.step('Should Failed since entity owner present in the list of not_in', async () => {
        await removeOwnersFromList({
          page,
          ownerNames: [user2.getUserDisplayName()],
          endpoint: EntityTypeEndpoint.Table,
          dataTestId: 'data-assets-header',
        });

        await updateOwner({
          page,
          owner: user.getUserDisplayName(),
          type: 'Users',
          endpoint: EntityTypeEndpoint.Table,
          dataTestId: 'data-assets-header',
        });

        await triggerContractValidation(page, contractId);

        await reloadContractPage(page);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Failed');

        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).toContainText('Contract Failed');
      });
    }
  );

  test(
    'Validate Owner Rule Is_Set',
    migratedTo.split(
      'src/test/browser/data-contracts/DataContractSemantics.Owner.browser.test.tsx',
      'DataContractSemanticsRuleIT#ownerIsSet'
    ),
    async ({ page, browser }) => {
      let contractId: string | undefined;

      test.slow();

      const { apiContext, afterAction } = await performAdminLogin(browser);
      const table = new TableClass();
      await table.create(apiContext);
      await afterAction();

      await test.step('Open contract section and start adding contract', async () => {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);

        await performInitialStepForRules(page);
      });

      await test.step("Should Failed since entity don't have owner", async () => {
        await page.getByRole('tab', { name: 'Semantics' }).click();

        await page.fill('#semantics_0_name', DATA_CONTRACT_SEMANTICS1.name);
        await page.fill(
          '#semantics_0_description',
          DATA_CONTRACT_SEMANTICS1.description
        );

        const ruleLocator = page.getByTestId('query-builder-group-card');
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-field-select'),
          'Owners',
          true
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-operator-select'),
          DATA_CONTRACT_SEMANTIC_OPERATIONS.is_set
        );

        // save and trigger contract validation
        contractId = (
          (await saveAndTriggerDataContractValidation(page, true)) as {
            id?: string;
          }
        )?.id;

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Failed');

        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).toContainText('Contract Failed');
      });

      await test.step('Should Passed since entity has owner', async () => {
        await addOwner({
          page,
          owner: user2.getUserDisplayName(),
          type: 'Users',
          endpoint: EntityTypeEndpoint.Table,
          dataTestId: 'data-assets-header',
        });

        await triggerContractValidation(page, contractId);

        await reloadContractPage(page);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Passed');
        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).not.toBeVisible();
      });
    }
  );

  test(
    'Validate Owner Rule Is_Not_Set',
    migratedTo.split(
      'src/test/browser/data-contracts/DataContractSemantics.Owner.browser.test.tsx',
      'DataContractSemanticsRuleIT#ownerIsNotSet'
    ),
    async ({ page, browser }) => {
      let contractId: string | undefined;

      test.slow();

      const { apiContext, afterAction } = await performAdminLogin(browser);
      const table = new TableClass();
      await table.create(apiContext);
      await afterAction();

      await test.step('Open contract section and start adding contract', async () => {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);

        await performInitialStepForRules(page);
      });

      await test.step("Should Passed since entity don't have owner", async () => {
        await page.getByRole('tab', { name: 'Semantics' }).click();

        await page.fill('#semantics_0_name', DATA_CONTRACT_SEMANTICS1.name);
        await page.fill(
          '#semantics_0_description',
          DATA_CONTRACT_SEMANTICS1.description
        );

        const ruleLocator = page.getByTestId('query-builder-group-card');
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-field-select'),
          'Owners',
          true
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-operator-select'),
          DATA_CONTRACT_SEMANTIC_OPERATIONS.is_not_set
        );

        // save and trigger contract validation
        contractId = (
          (await saveAndTriggerDataContractValidation(page, true)) as {
            id?: string;
          }
        )?.id;
        expect(contractId).toBeTruthy();

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Passed');
        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).not.toBeVisible();
      });

      await test.step('Should Failed since entity has owner', async () => {
        await addOwner({
          page,
          owner: user2.getUserDisplayName(),
          type: 'Users',
          endpoint: EntityTypeEndpoint.Table,
          dataTestId: 'data-assets-header',
        });

        await triggerContractValidation(page, contractId);

        await reloadContractPage(page);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Failed');

        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).toContainText('Contract Failed');
      });
    }
  );
});

test.describe('Data Contracts Semantics Rule Description', () => {
  test(
    'Validate Description Rule Contains',
    migratedTo.split(
      'src/test/browser/data-contracts/DataContractSemantics.Description.browser.test.tsx',
      'DataContractSemanticsRuleIT#descriptionContains'
    ),
    async ({ page, browser }) => {
      let contractId: string | undefined;

      test.slow();

      const { apiContext, afterAction } = await performAdminLogin(browser);
      const table = new TableClass();
      await table.create(apiContext);
      await afterAction();

      await test.step('Open contract section and start adding contract', async () => {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);
        await performInitialStepForRules(page);
      });

      await test.step('Description with contains condition should passed', async () => {
        await page.getByRole('tab', { name: 'Semantics' }).click();

        await page.fill('#semantics_0_name', DATA_CONTRACT_SEMANTICS1.name);
        await page.fill(
          '#semantics_0_description',
          DATA_CONTRACT_SEMANTICS1.description
        );

        const ruleLocator = page.getByTestId('query-builder-group-card');
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-field-select'),
          'Description',
          true
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-operator-select'),
          DATA_CONTRACT_SEMANTIC_OPERATIONS.contains
        );

        const inputElement = ruleLocator.locator(
          '[data-testid=advanced-search-value] input[type="text"]:not([role="combobox"])'
        );
        await inputElement.fill('description');

        // save and trigger contract validation
        contractId = (
          (await saveAndTriggerDataContractValidation(page, true)) as {
            id?: string;
          }
        )?.id;
        expect(contractId).toBeTruthy();

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Passed');
        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).not.toBeVisible();
      });

      await test.step('Description with contains and wrong value should failed', async () => {
        // Move to Schema Tab
        await page.getByTestId('schema').click();

        await waitForAllLoadersToDisappear(page);

        await updateDescription(page, 'New Contract Rules Setting');

        await page.click('[data-testid="contract"]');
        await waitForAllLoadersToDisappear(page);

        await triggerContractValidation(page, contractId);

        await reloadContractPage(page);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Failed');

        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).toContainText('Contract Failed');
      });
    }
  );

  test(
    'Validate Description Rule Not Contains',
    migratedTo.split(
      'src/test/browser/data-contracts/DataContractSemantics.Description.browser.test.tsx',
      'DataContractSemanticsRuleIT#descriptionNotContains'
    ),
    async ({ page, browser }) => {
      let contractId: string | undefined;

      test.slow();

      const { apiContext, afterAction } = await performAdminLogin(browser);
      const table = new TableClass();
      await table.create(apiContext);
      await afterAction();

      await test.step('Open contract section and start adding contract', async () => {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);

        await performInitialStepForRules(page);
      });

      await test.step('Description with not_contains condition should failed', async () => {
        await page.getByRole('tab', { name: 'Semantics' }).click();

        await page.fill('#semantics_0_name', DATA_CONTRACT_SEMANTICS1.name);
        await page.fill(
          '#semantics_0_description',
          DATA_CONTRACT_SEMANTICS1.description
        );

        const ruleLocator = page.getByTestId('query-builder-group-card');
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-field-select'),
          'Description',
          true
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-operator-select'),
          DATA_CONTRACT_SEMANTIC_OPERATIONS.not_contains
        );
        const inputElement = ruleLocator.locator(
          '[data-testid=advanced-search-value] input[type="text"]:not([role="combobox"])'
        );
        await inputElement.fill('description');

        // save and trigger contract validation
        contractId = (
          (await saveAndTriggerDataContractValidation(page, true)) as {
            id?: string;
          }
        )?.id;
        expect(contractId).toBeTruthy();

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Failed');

        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).toContainText('Contract Failed');
      });

      await test.step('Description with not_contains condition should passed', async () => {
        // Move to Schema Tab
        await page.getByTestId('schema').click();

        await waitForAllLoadersToDisappear(page);

        await updateDescription(page, 'New Contract Rules Setting');

        await page.click('[data-testid="contract"]');
        await waitForAllLoadersToDisappear(page);
        await triggerContractValidation(page, contractId);

        await reloadContractPage(page);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Passed');
        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).not.toBeVisible();
      });
    }
  );

  test(
    'Validate Description Rule Is_Set',
    migratedTo.split(
      'src/test/browser/data-contracts/DataContractSemantics.Description.browser.test.tsx',
      'DataContractSemanticsRuleIT#descriptionIsSet'
    ),
    async ({ page, browser }) => {
      let contractId: string | undefined;

      test.slow();

      const { apiContext, afterAction } = await performAdminLogin(browser);
      const table = new TableClass();
      await table.create(apiContext);
      await afterAction();

      await test.step('Open contract section and start adding contract', async () => {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);

        await performInitialStepForRules(page);
      });

      await test.step('Description with is_set condition should passed', async () => {
        await page.getByRole('tab', { name: 'Semantics' }).click();

        await page.fill('#semantics_0_name', DATA_CONTRACT_SEMANTICS1.name);
        await page.fill(
          '#semantics_0_description',
          DATA_CONTRACT_SEMANTICS1.description
        );

        const ruleLocator = page.getByTestId('query-builder-group-card');
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-field-select'),
          'Description',
          true
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-operator-select'),
          DATA_CONTRACT_SEMANTIC_OPERATIONS.is_set
        );

        // save and trigger contract validation
        contractId = (
          (await saveAndTriggerDataContractValidation(page, true)) as {
            id?: string;
          }
        )?.id;

        await expect(async () => {
          await reloadContractPage(page);
          await expect(
            page.getByTestId('contract-status-card-item-semantics-status')
          ).toContainText('Passed', { timeout: 5_000 });
        }).toPass({ timeout: 30_000, intervals: [5_000, 10_000] });

        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).not.toBeVisible();
      });

      await test.step('Description with is_set condition should failed', async () => {
        await removeTableDescription(page, table);

        await triggerContractValidation(page, contractId);

        await reloadContractPage(page);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Failed');

        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).toContainText('Contract Failed');
      });
    }
  );

  test(
    'Validate Description Rule Is_Not_Set',
    migratedTo.split(
      'src/test/browser/data-contracts/DataContractSemantics.Description.browser.test.tsx',
      'DataContractSemanticsRuleIT#descriptionIsNotSet'
    ),
    async ({ page, browser }) => {
      let contractId: string | undefined;

      test.slow();

      const { apiContext, afterAction } = await performAdminLogin(browser);
      const table = new TableClass();
      await table.create(apiContext);
      await afterAction();

      await test.step('Open contract section and start adding contract', async () => {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);

        await performInitialStepForRules(page);
      });

      await test.step('Description with is_not_set condition should failed', async () => {
        await page.getByRole('tab', { name: 'Semantics' }).click();

        await page.fill('#semantics_0_name', DATA_CONTRACT_SEMANTICS1.name);
        await page.fill(
          '#semantics_0_description',
          DATA_CONTRACT_SEMANTICS1.description
        );

        const ruleLocator = page.getByTestId('query-builder-group-card');
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-field-select'),
          'Description',
          true
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-operator-select'),
          DATA_CONTRACT_SEMANTIC_OPERATIONS.is_not_set
        );

        // save and trigger contract validation
        contractId = (
          (await saveAndTriggerDataContractValidation(page, true)) as {
            id?: string;
          }
        )?.id;

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Failed');

        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).toContainText('Contract Failed');
      });

      await test.step('Description with is_not_set condition should passed', async () => {
        await removeTableDescription(page, table);

        await triggerContractValidation(page, contractId);

        await reloadContractPage(page);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Passed');
        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).not.toBeVisible();
      });
    }
  );
});

test.describe('Data Contracts Semantics Rule Domain', () => {
  let domain1: Domain;
  let domain2: Domain;

  test.beforeAll('Setup pre-requests', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    domain1 = new Domain();
    domain2 = new Domain();

    // When a test is retried on a new worker the beforeAll re-runs with the
    // same domain objects (same UUID in data.name). If the first run already
    // created them the POST returns 409; in that case fetch the existing entity
    // so responseData is populated and the tests can proceed normally.
    for (const domain of [domain1, domain2]) {
      try {
        await domain.create(apiContext);
      } catch (err) {
        if ((err as Error).message?.includes('409')) {
          const encodedName = encodeURIComponent(
            domain.data.fullyQualifiedName ?? domain.data.name
          );
          const res = await apiContext.get(
            `/api/v1/domains/name/${encodedName}`
          );
          if (res.ok()) {
            domain.responseData = await res.json();
          } else {
            throw err;
          }
        } else {
          throw err;
        }
      }
    }

    await afterAction();
  });

  test.afterAll('Cleanup domains', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    await domain1.delete(apiContext).catch(() => {});
    await domain2.delete(apiContext).catch(() => {});
    await afterAction();
  });

  test(
    'Validate Domain Rule Is',
    migratedTo.split(
      'src/test/browser/data-contracts/DataContractSemantics.Domain.browser.test.tsx',
      'DataContractSemanticsRuleIT#domainIs'
    ),
    async ({ page, browser }) => {
      let contractId: string | undefined;

      test.slow();

      const { apiContext, afterAction } = await performAdminLogin(browser);
      const table = new TableClass();
      await table.create(apiContext);
      await afterAction();

      await test.step('Open contract section and start adding contract', async () => {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);

        await setDomain(page, domain1.responseData);

        await performInitialStepForRules(page);
      });

      await test.step('Domain with Is condition should passed', async () => {
        await page.getByRole('tab', { name: 'Semantics' }).click();

        await page.fill('#semantics_0_name', DATA_CONTRACT_SEMANTICS1.name);
        await page.fill(
          '#semantics_0_description',
          DATA_CONTRACT_SEMANTICS1.description
        );

        const ruleLocator = page.getByTestId('query-builder-group-card');
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-field-select'),
          'Domain',
          true
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-operator-select'),
          DATA_CONTRACT_SEMANTIC_OPERATIONS.is
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-value'),
          domain1.responseData.name,
          true
        );

        // save and trigger contract validation
        contractId = (
          (await saveAndTriggerDataContractValidation(page, true)) as {
            id?: string;
          }
        )?.id;
        expect(contractId).toBeTruthy();

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Passed');
        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).not.toBeVisible();
      });

      await test.step('Domain with Is condition should failed', async () => {
        await setDomain(page, domain1.responseData, { verify: 'cleared' });
        await setDomain(page, domain2.responseData);

        await triggerContractValidation(page, contractId);

        await reloadContractPage(page);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Failed');

        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).toContainText('Contract Failed');
      });
    }
  );

  test(
    'Validate Domain Rule Is Not',
    migratedTo.split(
      'src/test/browser/data-contracts/DataContractSemantics.Domain.browser.test.tsx',
      'DataContractSemanticsRuleIT#domainIsNot'
    ),
    async ({ page, browser }) => {
      let contractId: string | undefined;

      test.slow();

      const { apiContext, afterAction } = await performAdminLogin(browser);
      const table = new TableClass();
      await table.create(apiContext);
      await afterAction();

      await test.step('Open contract section and start adding contract', async () => {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);
        await setDomain(page, domain1.responseData);

        await performInitialStepForRules(page);
      });

      await test.step('Domain with IsNot condition should passed', async () => {
        await page.getByRole('tab', { name: 'Semantics' }).click();

        await page.fill('#semantics_0_name', DATA_CONTRACT_SEMANTICS1.name);
        await page.fill(
          '#semantics_0_description',
          DATA_CONTRACT_SEMANTICS1.description
        );

        const ruleLocator = page.getByTestId('query-builder-group-card');
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-field-select'),
          'Domain',
          true
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-operator-select'),
          DATA_CONTRACT_SEMANTIC_OPERATIONS.is_not
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-value'),
          domain2.responseData.name,
          true
        );

        // save and trigger contract validation
        contractId = (
          (await saveAndTriggerDataContractValidation(page, true)) as {
            id?: string;
          }
        )?.id;
        expect(contractId).toBeTruthy();

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Passed');
        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).not.toBeVisible();
      });

      await test.step('Domain with IsNot condition should failed', async () => {
        await setDomain(page, domain1.responseData, { verify: 'cleared' });
        await setDomain(page, domain2.responseData);

        await triggerContractValidation(page, contractId);

        await reloadContractPage(page);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Failed');

        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).toContainText('Contract Failed');
      });
    }
  );

  test(
    'Validate Domain Rule Any_In',
    migratedTo.split(
      'src/test/browser/data-contracts/DataContractSemantics.Domain.browser.test.tsx',
      'DataContractSemanticsRuleIT#domainAnyIn'
    ),
    async ({ page, browser }) => {
      let contractId: string | undefined;

      test.slow();

      const { apiContext, afterAction } = await performAdminLogin(browser);
      const table = new TableClass();
      await table.create(apiContext);
      await afterAction();

      await test.step('Open contract section and start adding contract', async () => {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);

        await setDomain(page, domain1.responseData);

        await performInitialStepForRules(page);
      });

      await test.step('Domain with AnyIn condition should passed', async () => {
        await page.getByRole('tab', { name: 'Semantics' }).click();

        await page.fill('#semantics_0_name', DATA_CONTRACT_SEMANTICS1.name);
        await page.fill(
          '#semantics_0_description',
          DATA_CONTRACT_SEMANTICS1.description
        );

        const ruleLocator = page.getByTestId('query-builder-group-card');
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-field-select'),
          'Domain',
          true
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-operator-select'),
          DATA_CONTRACT_SEMANTIC_OPERATIONS.any_in
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-value'),
          domain1.responseData.name,
          true
        );

        // save and trigger contract validation
        contractId = (
          (await saveAndTriggerDataContractValidation(page, true)) as {
            id?: string;
          }
        )?.id;
        expect(contractId).toBeTruthy();

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Passed');
        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).not.toBeVisible();
      });

      await test.step('Domain with AnyIn condition should failed', async () => {
        await setDomain(page, domain1.responseData, { verify: 'cleared' });
        await setDomain(page, domain2.responseData);

        await triggerContractValidation(page, contractId);

        await reloadContractPage(page);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Failed');

        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).toContainText('Contract Failed');
      });
    }
  );

  test(
    'Validate Domain Rule Not_In',
    migratedTo.split(
      'src/test/browser/data-contracts/DataContractSemantics.Domain.browser.test.tsx',
      'DataContractSemanticsRuleIT#domainNotIn'
    ),
    async ({ page, browser }) => {
      let contractId: string | undefined;

      test.slow();

      const { apiContext, afterAction } = await performAdminLogin(browser);
      const table = new TableClass();
      await table.create(apiContext);
      await afterAction();

      await test.step('Open contract section and start adding contract', async () => {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);
        await setDomain(page, domain2.responseData);
        await performInitialStepForRules(page);
      });

      await test.step('Domain with NotIn condition should passed', async () => {
        await page.getByRole('tab', { name: 'Semantics' }).click();

        await page.fill('#semantics_0_name', DATA_CONTRACT_SEMANTICS1.name);
        await page.fill(
          '#semantics_0_description',
          DATA_CONTRACT_SEMANTICS1.description
        );

        const ruleLocator = page.getByTestId('query-builder-group-card');
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-field-select'),
          'Domain',
          true
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-operator-select'),
          DATA_CONTRACT_SEMANTIC_OPERATIONS.not_in
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-value'),
          domain1.responseData.name,
          true
        );

        // save and trigger contract validation
        contractId = (
          (await saveAndTriggerDataContractValidation(page, true)) as {
            id?: string;
          }
        )?.id;
        expect(contractId).toBeTruthy();

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Passed');
        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).not.toBeVisible();
      });

      await test.step('Domain with NotIn condition should failed', async () => {
        await setDomain(page, domain2.responseData, { verify: 'cleared' });
        await setDomain(page, domain1.responseData);

        await triggerContractValidation(page, contractId);

        await reloadContractPage(page);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Failed');

        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).toContainText('Contract Failed');
      });
    }
  );

  test(
    'Validate Domain Rule Is_Set',
    migratedTo.split(
      'src/test/browser/data-contracts/DataContractSemantics.Domain.browser.test.tsx',
      'DataContractSemanticsRuleIT#domainIsSet'
    ),
    async ({ page, browser }) => {
      let contractId: string | undefined;

      test.slow();

      const { apiContext, afterAction } = await performAdminLogin(browser);
      const table = new TableClass();
      await table.create(apiContext);
      await afterAction();

      await test.step('Open contract section and start adding contract', async () => {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);
        await setDomain(page, domain1.responseData);
        await performInitialStepForRules(page);
      });

      await test.step('Domain with IsSet condition should passed', async () => {
        await page.getByRole('tab', { name: 'Semantics' }).click();

        await page.fill('#semantics_0_name', DATA_CONTRACT_SEMANTICS1.name);
        await page.fill(
          '#semantics_0_description',
          DATA_CONTRACT_SEMANTICS1.description
        );

        const ruleLocator = page.getByTestId('query-builder-group-card');
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-field-select'),
          'Domain',
          true
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-operator-select'),
          DATA_CONTRACT_SEMANTIC_OPERATIONS.is_set
        );

        // save and trigger contract validation
        contractId = (
          (await saveAndTriggerDataContractValidation(page, true)) as {
            id?: string;
          }
        )?.id;
        expect(contractId).toBeTruthy();

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Passed');
        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).not.toBeVisible();
      });

      await test.step('Domain with IsSet condition should failed', async () => {
        await setDomain(page, domain1.responseData, { verify: 'cleared' });

        await triggerContractValidation(page, contractId);

        await reloadContractPage(page);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Failed');

        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).toContainText('Contract Failed');
      });
    }
  );

  test(
    'Validate Domain Rule Is_Not_Set',
    migratedTo.split(
      'src/test/browser/data-contracts/DataContractSemantics.Domain.browser.test.tsx',
      'DataContractSemanticsRuleIT#domainIsNotSet'
    ),
    async ({ page, browser }) => {
      let contractId: string | undefined;

      test.slow();

      const { apiContext, afterAction } = await performAdminLogin(browser);
      const table = new TableClass();
      await table.create(apiContext);
      await afterAction();

      await test.step('Open contract section and start adding contract', async () => {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);
        await performInitialStepForRules(page);
      });

      await test.step('Domain with IsNotSet condition should passed', async () => {
        await page.getByRole('tab', { name: 'Semantics' }).click();

        await page.fill('#semantics_0_name', DATA_CONTRACT_SEMANTICS1.name);
        await page.fill(
          '#semantics_0_description',
          DATA_CONTRACT_SEMANTICS1.description
        );

        const ruleLocator = page.getByTestId('query-builder-group-card');
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-field-select'),
          'Domain',
          true
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-operator-select'),
          DATA_CONTRACT_SEMANTIC_OPERATIONS.is_not_set
        );

        // save and trigger contract validation
        contractId = (
          (await saveAndTriggerDataContractValidation(page, true)) as {
            id?: string;
          }
        )?.id;
        expect(contractId).toBeTruthy();

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Passed');
        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).not.toBeVisible();
      });

      await test.step('Domain with IsNotSet condition should failed', async () => {
        await setDomain(page, domain1.responseData);

        await triggerContractValidation(page, contractId);

        await reloadContractPage(page);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Failed');

        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).toContainText('Contract Failed');
      });
    }
  );
});

// Version comparison tests use extreme thresholds (0.01 / 99.9) so results are
// deterministic regardless of how many background version bumps CI introduces.
test.describe('Data Contracts Semantics Rule Version', () => {
  test(
    'Validate Entity Version Is',
    migratedTo.split(
      'src/test/browser/data-contracts/DataContractSemantics.Version.browser.test.tsx',
      'DataContractSemanticsRuleIT#versionIs'
    ),
    async ({ page, browser }) => {
      let contractId: string | undefined;

      test.slow();

      const { apiContext, afterAction } = await performAdminLogin(browser);
      const table = new TableClass();
      const domain = new Domain();
      await table.create(apiContext);
      await domain.create(apiContext);
      await afterAction();

      await test.step('Open contract section and start adding contract', async () => {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);
        await performInitialStepForRules(page);
      });

      await test.step('Correct entity version should passed', async () => {
        await page.getByRole('tab', { name: 'Semantics' }).click();

        await page.fill('#semantics_0_name', DATA_CONTRACT_SEMANTICS1.name);
        await page.fill(
          '#semantics_0_description',
          DATA_CONTRACT_SEMANTICS1.description
        );

        const ruleLocator = page.getByTestId('query-builder-group-card');
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-field-select'),
          'Version',
          true
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-operator-select'),
          DATA_CONTRACT_SEMANTIC_OPERATIONS.is
        );

        // Save with a placeholder value first. The entity version cannot be
        // hardcoded because saving a contract and running validation each bump
        // the entity version, and session consolidation (same user, same entity,
        // rapid updates) may merge those into fewer bumps depending on execution
        // speed. The actual post-save version is read from the UI after reload.
        // Use 99.9 so the placeholder never collides with the real entity version
        // (which starts at 0.1), ensuring the second edit always produces a diff
        // and the save button stays enabled.
        await ruleLocator
          .locator(
            '[data-testid=advanced-search-value] input[data-testid="qb-number-input"]'
          )
          .fill('99.9');

        contractId = (
          (await saveAndTriggerDataContractValidation(page, true)) as {
            id?: string;
          }
        )?.id;

        // After the reload inside saveAndTriggerDataContractValidation, the
        // version button in the header reflects the entity's current version.
        // Read it from the UI so the rule always matches regardless of how many
        // bumps session consolidation produced.
        const actualVersionText = await page
          .getByTestId('version-button')
          .textContent();
        // eslint-disable-next-line playwright/prefer-web-first-assertions
        expect(
          actualVersionText,
          'Could not read current entity version from version-button'
        ).toBeTruthy();
        const actualVersion = actualVersionText!.trim();

        // Edit the contract to set the rule to the actual entity version, then
        // re-validate to confirm the IS check now passes.
        await clickEditContractButton(page);
        await page.getByRole('tab', { name: 'Semantics' }).click();

        const versionInput = page
          .getByTestId('query-builder-group-card')
          .first()
          .locator(
            '[data-testid=advanced-search-value] input[data-testid="qb-number-input"]'
          );
        await versionInput.clear();
        await versionInput.fill(actualVersion);

        await saveAndTriggerDataContractValidation(page);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Passed');
        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).not.toBeVisible();
      });

      await test.step('Non-Correct entity version should failed', async () => {
        await setDomain(page, domain.responseData);

        await triggerContractValidation(page, contractId);

        await reloadContractPage(page);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Failed');

        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).toContainText('Contract Failed');
      });
    }
  );

  test(
    'Validate Entity Version Is Not',
    migratedTo.split(
      'src/test/browser/data-contracts/DataContractSemantics.Version.browser.test.tsx',
      'DataContractSemanticsRuleIT#versionIsNot'
    ),
    async ({ page, browser }) => {
      let contractId: string | undefined;

      test.slow();

      const { apiContext, afterAction } = await performAdminLogin(browser);
      const table = new TableClass();
      const domain = new Domain();
      await table.create(apiContext);
      await domain.create(apiContext);
      await afterAction();

      await test.step('Open contract section and start adding contract', async () => {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);
        await performInitialStepForRules(page);
      });

      await test.step('Contract with is_not condition for version should passed', async () => {
        await page.getByRole('tab', { name: 'Semantics' }).click();

        await page.fill('#semantics_0_name', DATA_CONTRACT_SEMANTICS1.name);
        await page.fill(
          '#semantics_0_description',
          DATA_CONTRACT_SEMANTICS1.description
        );

        const ruleLocator = page.getByTestId('query-builder-group-card');
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-field-select'),
          'Version',
          true
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-operator-select'),
          DATA_CONTRACT_SEMANTIC_OPERATIONS.is_not
        );

        // Save with a placeholder value first. The entity version cannot be
        // hardcoded because saving a contract and running validation each bump
        // the entity version, and session consolidation (same user, same entity,
        // rapid updates) may merge those into fewer bumps depending on execution
        // speed. The actual post-save version is read from the UI after reload.
        // Use 99.9 so the placeholder never collides with the real entity version
        // (which starts at 0.1), ensuring the second edit always produces a diff
        // and the save button stays enabled.
        await ruleLocator
          .locator(
            '[data-testid=advanced-search-value] input[data-testid="qb-number-input"]'
          )
          .fill('99.9');

        contractId = (
          (await saveAndTriggerDataContractValidation(page, true)) as {
            id?: string;
          }
        )?.id;

        // After the reload inside saveAndTriggerDataContractValidation, the
        // version button in the header reflects the entity's current version.
        // The next step assigns a domain which bumps the version by 0.1, so
        // set the IS NOT rule to that future version — when the domain is
        // assigned the entity version will equal the rule value, causing the
        // IS NOT check to fail as expected.
        const currentVersionText = await page
          .getByTestId('version-button')
          .textContent();
        // eslint-disable-next-line playwright/prefer-web-first-assertions
        expect(
          currentVersionText,
          'Could not read current entity version from version-button'
        ).toBeTruthy();
        const currentVersion = currentVersionText!;
        const domainBumpedVersion = (
          Math.round((Number.parseFloat(currentVersion) + 0.1) * 10) / 10
        ).toFixed(1);

        // Edit the contract to target the post-domain version, then re-validate
        // to confirm the IS NOT check still passes at the current version.
        await clickEditContractButton(page);
        await page.getByRole('tab', { name: 'Semantics' }).click();

        const versionInput = page
          .getByTestId('query-builder-group-card')
          .first()
          .locator(
            '[data-testid=advanced-search-value] input[data-testid="qb-number-input"]'
          );
        await versionInput.clear();
        await versionInput.fill(domainBumpedVersion);

        await saveAndTriggerDataContractValidation(page);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Passed');
        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).not.toBeVisible();
      });

      await test.step('Contract with is_not condition for version should failed', async () => {
        await setDomain(page, domain.responseData);

        await triggerContractValidation(page, contractId);

        await reloadContractPage(page);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Failed');

        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).toContainText('Contract Failed');
      });
    }
  );

  test(
    'Validate Entity Version Less than <',
    migratedTo.split(
      'src/test/browser/data-contracts/DataContractSemantics.Version.browser.test.tsx',
      'DataContractSemanticsRuleIT#versionLessThan'
    ),
    async ({ page, browser }) => {
      test.slow();

      const { apiContext, afterAction } = await performAdminLogin(browser);
      const table = new TableClass();
      await table.create(apiContext);
      await afterAction();

      await test.step('Open contract section and start adding contract', async () => {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);
        await performInitialStepForRules(page);
      });

      await test.step('Contract with < condition for version should passed', async () => {
        await page.getByRole('tab', { name: 'Semantics' }).click();

        await page.fill('#semantics_0_name', DATA_CONTRACT_SEMANTICS1.name);
        await page.fill(
          '#semantics_0_description',
          DATA_CONTRACT_SEMANTICS1.description
        );

        const ruleLocator = page.getByTestId('query-builder-group-card');
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-field-select'),
          'Version',
          true
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-operator-select'),
          DATA_CONTRACT_SEMANTIC_OPERATIONS.less
        );

        // Use 99.9 — any realistic entity version is always below this, so the
        // check passes regardless of how many version bumps CI introduces.
        await ruleLocator
          .locator(
            '[data-testid=advanced-search-value] input[data-testid="qb-number-input"]'
          )
          .fill('99.9');

        await saveAndTriggerDataContractValidation(page, true);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Passed');
        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).not.toBeVisible();
      });

      await test.step('Contract with < condition for version should failed', async () => {
        // Lower the threshold to 0.01 — any realistic entity version always
        // exceeds this, making the < check fail regardless of version bumps.
        await clickEditContractButton(page);
        await page.getByRole('tab', { name: 'Semantics' }).click();

        const versionInput = page
          .getByTestId('query-builder-group-card')
          .first()
          .locator(
            '[data-testid=advanced-search-value] input[data-testid="qb-number-input"]'
          );
        await versionInput.clear();
        await versionInput.fill('0.01');

        await saveAndTriggerDataContractValidation(page);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Failed');

        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).toContainText('Contract Failed');
      });
    }
  );

  test(
    'Validate Entity Version Greater than >',
    migratedTo.split(
      'src/test/browser/data-contracts/DataContractSemantics.Version.browser.test.tsx',
      'DataContractSemanticsRuleIT#versionGreaterThan'
    ),
    async ({ page, browser }) => {
      test.slow();

      const { apiContext, afterAction } = await performAdminLogin(browser);
      const table = new TableClass();
      await table.create(apiContext);
      await afterAction();

      await test.step('Open contract section and start adding contract', async () => {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);
        await performInitialStepForRules(page);
      });

      await test.step('Contract with > condition for version should failed', async () => {
        await page.getByRole('tab', { name: 'Semantics' }).click();

        await page.fill('#semantics_0_name', DATA_CONTRACT_SEMANTICS1.name);
        await page.fill(
          '#semantics_0_description',
          DATA_CONTRACT_SEMANTICS1.description
        );

        const ruleLocator = page.getByTestId('query-builder-group-card');
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-field-select'),
          'Version',
          true
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-operator-select'),
          DATA_CONTRACT_SEMANTIC_OPERATIONS.greater
        );

        // Use 99.9 — any realistic entity version is always below this, so
        // entity_version > 99.9 always fails regardless of version bumps in CI.
        await ruleLocator
          .locator(
            '[data-testid=advanced-search-value] input[data-testid="qb-number-input"]'
          )
          .fill('99.9');

        await saveAndTriggerDataContractValidation(page, true);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Failed');

        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).toContainText('Contract Failed');
      });

      await test.step('Contract with > condition for version should passed', async () => {
        // Lower the threshold to 0.01 — any realistic entity version always
        // exceeds this, making the > check pass regardless of version bumps.
        await clickEditContractButton(page);
        await page.getByRole('tab', { name: 'Semantics' }).click();

        const versionInput = page
          .getByTestId('query-builder-group-card')
          .first()
          .locator(
            '[data-testid=advanced-search-value] input[data-testid="qb-number-input"]'
          );
        await versionInput.clear();
        await versionInput.fill('0.01');

        await saveAndTriggerDataContractValidation(page);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Passed');
        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).not.toBeVisible();
      });
    }
  );

  test(
    'Validate Entity Version Less than equal <=',
    migratedTo.split(
      'src/test/browser/data-contracts/DataContractSemantics.Version.browser.test.tsx',
      'DataContractSemanticsRuleIT#versionLessThanOrEqual'
    ),
    async ({ page, browser }) => {
      test.slow();

      const { apiContext, afterAction } = await performAdminLogin(browser);
      const table = new TableClass();
      await table.create(apiContext);
      await afterAction();

      await test.step('Open contract section and start adding contract', async () => {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);
        await performInitialStepForRules(page);
      });

      await test.step('Contract with <= condition for version should passed', async () => {
        await page.getByRole('tab', { name: 'Semantics' }).click();

        await page.fill('#semantics_0_name', DATA_CONTRACT_SEMANTICS1.name);
        await page.fill(
          '#semantics_0_description',
          DATA_CONTRACT_SEMANTICS1.description
        );

        const ruleLocator = page.getByTestId('query-builder-group-card');
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-field-select'),
          'Version',
          true
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-operator-select'),
          DATA_CONTRACT_SEMANTIC_OPERATIONS.less_equal
        );

        // Use 99.9 — any realistic entity version is always below this, so
        // entity_version <= 99.9 always passes regardless of version bumps in CI.
        await ruleLocator
          .locator(
            '[data-testid=advanced-search-value] input[data-testid="qb-number-input"]'
          )
          .fill('99.9');

        await saveAndTriggerDataContractValidation(page, true);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Passed');
        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).not.toBeVisible();
      });

      await test.step('Contract with <= condition for version should failed', async () => {
        // Lower the threshold to 0.01 — any realistic entity version always
        // exceeds this, making the <= check fail regardless of version bumps.
        await clickEditContractButton(page);
        await page.getByRole('tab', { name: 'Semantics' }).click();

        const versionInput = page
          .getByTestId('query-builder-group-card')
          .first()
          .locator(
            '[data-testid=advanced-search-value] input[data-testid="qb-number-input"]'
          );
        await versionInput.clear();
        await versionInput.fill('0.01');

        await saveAndTriggerDataContractValidation(page);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Failed');

        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).toContainText('Contract Failed');
      });
    }
  );

  test(
    'Validate Entity Version Greater than equal >=',
    migratedTo.split(
      'src/test/browser/data-contracts/DataContractSemantics.Version.browser.test.tsx',
      'DataContractSemanticsRuleIT#versionGreaterThanOrEqual'
    ),
    async ({ page, browser }) => {
      test.slow();

      const { apiContext, afterAction } = await performAdminLogin(browser);
      const table = new TableClass();
      await table.create(apiContext);
      await afterAction();

      await test.step('Open contract section and start adding contract', async () => {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);
        await performInitialStepForRules(page);
      });

      await test.step('Contract with >= condition for version should failed', async () => {
        await page.getByRole('tab', { name: 'Semantics' }).click();

        await page.fill('#semantics_0_name', DATA_CONTRACT_SEMANTICS1.name);
        await page.fill(
          '#semantics_0_description',
          DATA_CONTRACT_SEMANTICS1.description
        );

        const ruleLocator = page.getByTestId('query-builder-group-card');
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-field-select'),
          'Version',
          true
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-operator-select'),
          DATA_CONTRACT_SEMANTIC_OPERATIONS.greater_equal
        );

        // Use 99.9 — any realistic entity version is always below this, so
        // entity_version >= 99.9 always fails regardless of version bumps in CI.
        await ruleLocator
          .locator(
            '[data-testid=advanced-search-value] input[data-testid="qb-number-input"]'
          )
          .fill('99.9');

        await saveAndTriggerDataContractValidation(page, true);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Failed');
        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).toContainText('Contract Failed');
      });

      await test.step('Contract with >= condition for version should passed', async () => {
        // Lower the threshold to 0.01 — any realistic entity version always
        // exceeds this, making the >= check pass regardless of version bumps.
        await clickEditContractButton(page);
        await page.getByRole('tab', { name: 'Semantics' }).click();

        const versionInput = page
          .getByTestId('query-builder-group-card')
          .first()
          .locator(
            '[data-testid=advanced-search-value] input[data-testid="qb-number-input"]'
          );
        await versionInput.clear();
        await versionInput.fill('0.01');

        await saveAndTriggerDataContractValidation(page);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Passed');

        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).not.toBeVisible();
      });
    }
  );
});

test.describe('Data Contracts Semantics Rule DataProduct', () => {
  test.describe.configure({ mode: 'default' });

  const domain = new Domain();
  const testDataProducts = [
    new DataProduct([domain]),
    new DataProduct([domain]),
  ];
  const createdDataProducts: DataProduct[] = [];

  test.beforeAll('Setup pre-requests', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    await domain.create(apiContext);
    for (const dp of testDataProducts) {
      await dp.create(apiContext);
      createdDataProducts.push(dp);
    }
    await afterAction();
  });

  test(
    'Validate DataProduct Rule Is',
    migratedTo.split(
      'src/test/browser/data-contracts/DataContractSemantics.DataProduct.browser.test.tsx',
      'DataContractSemanticsRuleIT#dataProductIs'
    ),
    async ({ page, browser }) => {
      let contractId: string | undefined;

      test.slow();

      const { apiContext, afterAction } = await performAdminLogin(browser);
      const table = new TableClass();
      await table.create(apiContext);
      await afterAction();

      await test.step('Open contract section and start adding contract', async () => {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);
        await setDomain(page, domain.responseData);
        await assignDataProduct(page, domain.responseData, [
          createdDataProducts[0].responseData,
        ]);
        await performInitialStepForRules(page);
      });

      await test.step('DataProduct with Is condition should passed', async () => {
        await page.getByRole('tab', { name: 'Semantics' }).click();

        await page.fill('#semantics_0_name', DATA_CONTRACT_SEMANTICS1.name);
        await page.fill(
          '#semantics_0_description',
          DATA_CONTRACT_SEMANTICS1.description
        );

        const ruleLocator = page.getByTestId('query-builder-group-card');
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-field-select'),
          'Data Product',
          true
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-operator-select'),
          DATA_CONTRACT_SEMANTIC_OPERATIONS.is
        );

        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-value'),
          createdDataProducts[0].responseData.name,
          true
        );

        // save and trigger contract validation
        contractId = (
          (await saveAndTriggerDataContractValidation(page, true)) as {
            id?: string;
          }
        )?.id;
        expect(contractId).toBeTruthy();

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Passed');
        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).not.toBeVisible();
      });

      await test.step('DataProduct with Is condition should failed', async () => {
        // Move to Schema Tab
        await page.getByTestId('schema').click();

        await waitForAllLoadersToDisappear(page);

        await removeDataProduct(page, createdDataProducts[0].responseData);
        await assignDataProduct(page, domain.responseData, [
          createdDataProducts[1].responseData,
        ]);

        await page.click('[data-testid="contract"]');
        await waitForAllLoadersToDisappear(page);

        await triggerContractValidation(page, contractId);

        await reloadContractPage(page);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Failed');

        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).toContainText('Contract Failed');
      });
    }
  );

  test(
    'Validate DataProduct Rule Is Not',
    migratedTo.split(
      'src/test/browser/data-contracts/DataContractSemantics.DataProduct.browser.test.tsx',
      'DataContractSemanticsRuleIT#dataProductIsNot'
    ),
    async ({ page, browser }) => {
      let contractId: string | undefined;

      test.slow();

      const { apiContext, afterAction } = await performAdminLogin(browser);
      const table = new TableClass();
      await table.create(apiContext);
      await afterAction();

      await test.step('Open contract section and start adding contract', async () => {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);
        await setDomain(page, domain.responseData);
        await assignDataProduct(page, domain.responseData, [
          createdDataProducts[1].responseData,
        ]);
        await performInitialStepForRules(page);
      });

      await test.step('DataProduct with Is Not condition should passed', async () => {
        await page.getByRole('tab', { name: 'Semantics' }).click();

        await page.fill('#semantics_0_name', DATA_CONTRACT_SEMANTICS1.name);
        await page.fill(
          '#semantics_0_description',
          DATA_CONTRACT_SEMANTICS1.description
        );

        const ruleLocator = page.getByTestId('query-builder-group-card');
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-field-select'),
          'Data Product',
          true
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-operator-select'),
          DATA_CONTRACT_SEMANTIC_OPERATIONS.is_not
        );

        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-value'),
          createdDataProducts[0].responseData.name,
          true
        );

        // save and trigger contract validation
        contractId = (
          (await saveAndTriggerDataContractValidation(page, true)) as {
            id?: string;
          }
        )?.id;
        expect(contractId).toBeTruthy();

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Passed');
        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).not.toBeVisible();
      });

      await test.step('DataProduct with Is Not condition should passed', async () => {
        // Move to Schema Tab
        await page.getByTestId('schema').click();

        await waitForAllLoadersToDisappear(page);

        await removeDataProduct(page, createdDataProducts[1].responseData);
        await assignDataProduct(page, domain.responseData, [
          createdDataProducts[0].responseData,
        ]);

        await page.click('[data-testid="contract"]');
        await waitForAllLoadersToDisappear(page);

        await triggerContractValidation(page, contractId);

        await reloadContractPage(page);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Failed');

        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).toContainText('Contract Failed');
      });
    }
  );

  test(
    'Validate DataProduct Rule Any_In',
    migratedTo.split(
      'src/test/browser/data-contracts/DataContractSemantics.DataProduct.browser.test.tsx',
      'DataContractSemanticsRuleIT#dataProductAnyIn'
    ),
    async ({ page, browser }) => {
      let contractId: string | undefined;

      test.slow();

      const { apiContext, afterAction } = await performAdminLogin(browser);
      const table = new TableClass();
      await table.create(apiContext);
      await afterAction();

      await test.step('Open contract section and start adding contract', async () => {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);
        await setDomain(page, domain.responseData);
        await assignDataProduct(page, domain.responseData, [
          createdDataProducts[1].responseData,
        ]);
        await performInitialStepForRules(page);
      });

      await test.step('DataProduct with Any In condition should failed', async () => {
        await page.getByRole('tab', { name: 'Semantics' }).click();

        await page.fill('#semantics_0_name', DATA_CONTRACT_SEMANTICS1.name);
        await page.fill(
          '#semantics_0_description',
          DATA_CONTRACT_SEMANTICS1.description
        );

        const ruleLocator = page.getByTestId('query-builder-group-card');
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-field-select'),
          'Data Product',
          true
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-operator-select'),
          DATA_CONTRACT_SEMANTIC_OPERATIONS.any_in
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-value'),
          createdDataProducts[0].responseData.name,
          true
        );

        // save and trigger contract validation
        contractId = (
          (await saveAndTriggerDataContractValidation(page, true)) as {
            id?: string;
          }
        )?.id;

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Failed');

        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).toContainText('Contract Failed');
      });

      await test.step('DataProduct with Any In condition should passed', async () => {
        // Move to Schema Tab
        await page.getByTestId('schema').click();

        await waitForAllLoadersToDisappear(page);

        await removeDataProduct(page, createdDataProducts[1].responseData);
        await assignDataProduct(page, domain.responseData, [
          createdDataProducts[0].responseData,
        ]);

        await page.click('[data-testid="contract"]');
        await waitForAllLoadersToDisappear(page);

        await triggerContractValidation(page, contractId);

        await reloadContractPage(page);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Passed');
        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).not.toBeVisible();
      });
    }
  );

  test(
    'Validate DataProduct Rule Not_In',
    migratedTo.split(
      'src/test/browser/data-contracts/DataContractSemantics.DataProduct.browser.test.tsx',
      'DataContractSemanticsRuleIT#dataProductNotIn'
    ),
    async ({ page, browser }) => {
      let contractId: string | undefined;

      test.slow();

      const { apiContext, afterAction } = await performAdminLogin(browser);
      const table = new TableClass();
      await table.create(apiContext);
      await afterAction();

      await test.step('Open contract section and start adding contract', async () => {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);
        await setDomain(page, domain.responseData);
        await assignDataProduct(page, domain.responseData, [
          createdDataProducts[1].responseData,
        ]);
        await performInitialStepForRules(page);
      });

      await test.step('DataProduct with Not In condition should passed', async () => {
        await page.getByRole('tab', { name: 'Semantics' }).click();

        await page.fill('#semantics_0_name', DATA_CONTRACT_SEMANTICS1.name);
        await page.fill(
          '#semantics_0_description',
          DATA_CONTRACT_SEMANTICS1.description
        );

        const ruleLocator = page.getByTestId('query-builder-group-card');
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-field-select'),
          'Data Product',
          true
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-operator-select'),
          DATA_CONTRACT_SEMANTIC_OPERATIONS.not_in
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-value'),
          createdDataProducts[0].responseData.name,
          true
        );

        // save and trigger contract validation
        contractId = (
          (await saveAndTriggerDataContractValidation(page, true)) as {
            id?: string;
          }
        )?.id;
        expect(contractId).toBeTruthy();

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Passed');
        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).not.toBeVisible();
      });

      await test.step('DataProduct with Not In condition should failed with excluded product', async () => {
        // Move to Schema Tab
        await page.getByTestId('schema').click();

        await waitForAllLoadersToDisappear(page);

        await removeDataProduct(page, createdDataProducts[1].responseData);
        await assignDataProduct(page, domain.responseData, [
          createdDataProducts[0].responseData,
        ]);

        await page.click('[data-testid="contract"]');
        await waitForAllLoadersToDisappear(page);

        await triggerContractValidation(page, contractId);

        await reloadContractPage(page);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Failed');

        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).toContainText('Contract Failed');
      });

      await test.step('DataProduct with Not In condition should failed when table has multiple products one of which is excluded', async () => {
        // Table currently has createdDataProducts[0] (the excluded one).
        // Assign createdDataProducts[1] as well so the table has both products.
        // The rule still excludes createdDataProducts[0], so validation must fail
        // even though createdDataProducts[1] is not excluded.
        await page.getByTestId('schema').click();

        await waitForAllLoadersToDisappear(page);

        await assignDataProduct(
          page,
          domain.responseData,
          [createdDataProducts[1].responseData],
          'Edit'
        );

        await page.click('[data-testid="contract"]');
        await waitForAllLoadersToDisappear(page);

        await triggerContractValidation(page, contractId);

        await reloadContractPage(page);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Failed');

        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).toContainText('Contract Failed');
      });
    }
  );

  test(
    'Validate DataProduct Rule Is_Set',
    migratedTo.split(
      'src/test/browser/data-contracts/DataContractSemantics.DataProduct.browser.test.tsx',
      'DataContractSemanticsRuleIT#dataProductIsSet'
    ),
    async ({ page, browser }) => {
      let contractId: string | undefined;

      test.slow();

      const { apiContext, afterAction } = await performAdminLogin(browser);
      const table = new TableClass();
      await table.create(apiContext);
      await afterAction();

      await test.step('Open contract section and start adding contract', async () => {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);
        await setDomain(page, domain.responseData);
        await assignDataProduct(page, domain.responseData, [
          createdDataProducts[1].responseData,
        ]);
        await performInitialStepForRules(page);
      });

      await test.step('DataProduct with IsSet condition should passed', async () => {
        await page.getByRole('tab', { name: 'Semantics' }).click();

        await page.fill('#semantics_0_name', DATA_CONTRACT_SEMANTICS1.name);
        await page.fill(
          '#semantics_0_description',
          DATA_CONTRACT_SEMANTICS1.description
        );

        const ruleLocator = page.getByTestId('query-builder-group-card');
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-field-select'),
          'Data Product',
          true
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-operator-select'),
          DATA_CONTRACT_SEMANTIC_OPERATIONS.is_set
        );

        // save and trigger contract validation
        contractId = (
          (await saveAndTriggerDataContractValidation(page, true)) as {
            id?: string;
          }
        )?.id;
        expect(contractId).toBeTruthy();

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Passed');
        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).not.toBeVisible();
      });

      await test.step('Domain with IsSet condition should failed', async () => {
        // Move to Schema Tab
        await page.getByTestId('schema').click();

        await waitForAllLoadersToDisappear(page);

        await removeDataProduct(page, createdDataProducts[1].responseData);

        await page.click('[data-testid="contract"]');
        await waitForAllLoadersToDisappear(page);

        await triggerContractValidation(page, contractId);

        await reloadContractPage(page);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Failed');

        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).toContainText('Contract Failed');
      });
    }
  );

  test(
    'Validate DataProduct Rule Is_Not_Set',
    migratedTo.split(
      'src/test/browser/data-contracts/DataContractSemantics.DataProduct.browser.test.tsx',
      'DataContractSemanticsRuleIT#dataProductIsNotSet'
    ),
    async ({ page, browser }) => {
      let contractId: string | undefined;

      test.slow();

      const { apiContext, afterAction } = await performAdminLogin(browser);
      const table = new TableClass();
      await table.create(apiContext);
      await afterAction();

      await test.step('Open contract section and start adding contract', async () => {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);
        await performInitialStepForRules(page);
      });

      await test.step('DataProduct with IsNotSet condition should passed', async () => {
        await page.getByRole('tab', { name: 'Semantics' }).click();

        await page.fill('#semantics_0_name', DATA_CONTRACT_SEMANTICS1.name);
        await page.fill(
          '#semantics_0_description',
          DATA_CONTRACT_SEMANTICS1.description
        );

        const ruleLocator = page.getByTestId('query-builder-group-card');
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-field-select'),
          'Data Product',
          true
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-operator-select'),
          DATA_CONTRACT_SEMANTIC_OPERATIONS.is_not_set
        );

        // save and trigger contract validation
        contractId = (
          (await saveAndTriggerDataContractValidation(page, true)) as {
            id?: string;
          }
        )?.id;
        expect(contractId).toBeTruthy();

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Passed');
        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).not.toBeVisible();
      });

      await test.step('DataProduct with IsNotSet condition should failed', async () => {
        // Move to Schema Tab
        await page.getByTestId('schema').click();

        await waitForAllLoadersToDisappear(page);

        await setDomain(page, domain.responseData);

        await assignDataProduct(page, domain.responseData, [
          createdDataProducts[1].responseData,
        ]);

        await page.click('[data-testid="contract"]');
        await waitForAllLoadersToDisappear(page);

        await triggerContractValidation(page, contractId);

        await reloadContractPage(page);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Failed');

        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).toContainText('Contract Failed');
      });
    }
  );
});

test.describe('Data Contracts Semantics Rule DisplayName', () => {
  test(
    'Validate DisplayName Rule Is',
    migratedTo.split(
      'src/test/browser/data-contracts/DataContractSemantics.DisplayName.browser.test.tsx',
      'DataContractSemanticsRuleIT#displayNameIs'
    ),
    async ({ page, browser }) => {
      let contractId: string | undefined;

      test.slow();

      const { apiContext, afterAction } = await performAdminLogin(browser);
      const table = new TableClass();
      await table.create(apiContext);
      await afterAction();

      await test.step('Open contract section and start adding contract', async () => {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);
        await performInitialStepForRules(page);
      });

      await test.step('DisplayName with Is condition should passed', async () => {
        await page.getByRole('tab', { name: 'Semantics' }).click();

        await page.fill('#semantics_0_name', DATA_CONTRACT_SEMANTICS1.name);
        await page.fill(
          '#semantics_0_description',
          DATA_CONTRACT_SEMANTICS1.description
        );

        const ruleLocator = page.getByTestId('query-builder-group-card');
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-field-select'),
          'Display Name',
          true
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-operator-select'),
          DATA_CONTRACT_SEMANTIC_OPERATIONS.is
        );

        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-value'),
          table.entityResponseData.displayName || '',
          true
        );

        // save and trigger contract validation
        contractId = (
          (await saveAndTriggerDataContractValidation(page, true)) as {
            id?: string;
          }
        )?.id;
        expect(contractId).toBeTruthy();

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Passed');
        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).not.toBeVisible();
      });

      await test.step('DisplayName with Is condition should failed', async () => {
        await updateDisplayNameForEntity(
          page,
          `new displayName updated`,
          EntityTypeEndpoint.Table
        );

        await page.click('[data-testid="contract"]');
        await waitForAllLoadersToDisappear(page);

        await triggerContractValidation(page, contractId);

        await reloadContractPage(page);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Failed');

        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).toContainText('Contract Failed');
      });
    }
  );

  test(
    'Validate DisplayName Rule Is Not',
    migratedTo.split(
      'src/test/browser/data-contracts/DataContractSemantics.DisplayName.browser.test.tsx',
      'DataContractSemanticsRuleIT#displayNameIsNot'
    ),
    async ({ page, browser }) => {
      let contractId: string | undefined;

      test.slow();

      const { apiContext, afterAction } = await performAdminLogin(browser);
      const table = new TableClass();
      await table.create(apiContext);
      await afterAction();

      await test.step('Open contract section and start adding contract', async () => {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);
        await performInitialStepForRules(page);
      });

      await test.step('DisplayName with Is Not condition should failed', async () => {
        await page.getByRole('tab', { name: 'Semantics' }).click();

        await page.fill('#semantics_0_name', DATA_CONTRACT_SEMANTICS1.name);
        await page.fill(
          '#semantics_0_description',
          DATA_CONTRACT_SEMANTICS1.description
        );

        const ruleLocator = page.getByTestId('query-builder-group-card');
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-field-select'),
          'Display Name',
          true
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-operator-select'),
          DATA_CONTRACT_SEMANTIC_OPERATIONS.is_not
        );

        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-value'),
          table.entityResponseData.displayName || '',
          true
        );

        // save and trigger contract validation
        contractId = (
          (await saveAndTriggerDataContractValidation(page, true)) as {
            id?: string;
          }
        )?.id;

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Failed');

        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).toContainText('Contract Failed');
      });

      await test.step('DisplayName with Is Not condition should passed', async () => {
        await updateDisplayNameForEntity(
          page,
          `new displayName updated`,
          EntityTypeEndpoint.Table
        );

        await page.click('[data-testid="contract"]');
        await waitForAllLoadersToDisappear(page);

        await triggerContractValidation(page, contractId);

        await reloadContractPage(page);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Passed');
        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).not.toBeVisible();
      });
    }
  );

  test(
    'Validate DisplayName Rule Any_In',
    migratedTo.split(
      'src/test/browser/data-contracts/DataContractSemantics.DisplayName.browser.test.tsx',
      'DataContractSemanticsRuleIT#displayNameAnyIn'
    ),
    async ({ page, browser }) => {
      let contractId: string | undefined;

      test.slow();

      const { apiContext, afterAction } = await performAdminLogin(browser);
      const table = new TableClass();
      await table.create(apiContext);
      await afterAction();

      await test.step('Open contract section and start adding contract', async () => {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);
        await performInitialStepForRules(page);
      });

      await test.step('DisplayName with Any In condition should passed', async () => {
        await page.getByRole('tab', { name: 'Semantics' }).click();

        await page.fill('#semantics_0_name', DATA_CONTRACT_SEMANTICS1.name);
        await page.fill(
          '#semantics_0_description',
          DATA_CONTRACT_SEMANTICS1.description
        );

        const ruleLocator = page.getByTestId('query-builder-group-card');
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-field-select'),
          'Display Name',
          true
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-operator-select'),
          DATA_CONTRACT_SEMANTIC_OPERATIONS.any_in
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-value'),
          table.entityResponseData.displayName || '',
          true
        );

        // save and trigger contract validation
        contractId = (
          (await saveAndTriggerDataContractValidation(page, true)) as {
            id?: string;
          }
        )?.id;
        expect(contractId).toBeTruthy();

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Passed');
        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).not.toBeVisible();
      });

      await test.step('DisplayName with Any In condition should failed', async () => {
        await updateDisplayNameForEntity(
          page,
          `new displayName updated`,
          EntityTypeEndpoint.Table
        );

        await page.click('[data-testid="contract"]');
        await waitForAllLoadersToDisappear(page);

        await triggerContractValidation(page, contractId);

        await reloadContractPage(page);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Failed');

        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).toContainText('Contract Failed');
      });
    }
  );

  test(
    'Validate DisplayName Rule Not_In',
    migratedTo.split(
      'src/test/browser/data-contracts/DataContractSemantics.DisplayName.browser.test.tsx',
      'DataContractSemanticsRuleIT#displayNameNotIn'
    ),
    async ({ page, browser }) => {
      let contractId: string | undefined;

      test.slow();

      const { apiContext, afterAction } = await performAdminLogin(browser);
      const table = new TableClass();
      await table.create(apiContext);
      await afterAction();

      await test.step('Open contract section and start adding contract', async () => {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);
        await performInitialStepForRules(page);
      });

      await test.step('DisplayName with Not In condition should failed', async () => {
        await page.getByRole('tab', { name: 'Semantics' }).click();

        await page.fill('#semantics_0_name', DATA_CONTRACT_SEMANTICS1.name);
        await page.fill(
          '#semantics_0_description',
          DATA_CONTRACT_SEMANTICS1.description
        );

        const ruleLocator = page.getByTestId('query-builder-group-card');
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-field-select'),
          'Display Name',
          true
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-operator-select'),
          DATA_CONTRACT_SEMANTIC_OPERATIONS.not_in
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-value'),
          table.entityResponseData.displayName || '',
          true
        );

        // save and trigger contract validation
        contractId = (
          (await saveAndTriggerDataContractValidation(page, true)) as {
            id?: string;
          }
        )?.id;

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Failed');

        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).toContainText('Contract Failed');
      });

      await test.step('DisplayName with Not In condition should passed', async () => {
        await updateDisplayNameForEntity(
          page,
          `New displayName updated`,
          EntityTypeEndpoint.Table
        );

        await page.click('[data-testid="contract"]');
        await waitForAllLoadersToDisappear(page);

        await triggerContractValidation(page, contractId);

        await reloadContractPage(page);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Passed');
        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).not.toBeVisible();
      });
    }
  );

  test(
    'Validate DisplayName Rule Is_Set',
    migratedTo.split(
      'src/test/browser/data-contracts/DataContractSemantics.DisplayName.browser.test.tsx',
      'DataContractSemanticsRuleIT#displayNameIsSet'
    ),
    async ({ page, browser }) => {
      let contractId: string | undefined;

      test.slow();

      const { apiContext, afterAction } = await performAdminLogin(browser);
      const table = new TableClass();
      await table.create(apiContext);
      await afterAction();

      await test.step('Open contract section and start adding contract', async () => {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);
        await performInitialStepForRules(page);
      });

      await test.step('DisplayName with IsSet condition should passed', async () => {
        await page.getByRole('tab', { name: 'Semantics' }).click();

        await page.fill('#semantics_0_name', DATA_CONTRACT_SEMANTICS1.name);
        await page.fill(
          '#semantics_0_description',
          DATA_CONTRACT_SEMANTICS1.description
        );

        const ruleLocator = page.getByTestId('query-builder-group-card');
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-field-select'),
          'Display Name',
          true
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-operator-select'),
          DATA_CONTRACT_SEMANTIC_OPERATIONS.is_set
        );

        // save and trigger contract validation
        contractId = (
          (await saveAndTriggerDataContractValidation(page, true)) as {
            id?: string;
          }
        )?.id;
        expect(contractId).toBeTruthy();

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Passed');
        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).not.toBeVisible();
      });

      await test.step('DisplayName with IsSet condition should failed', async () => {
        await updateDisplayNameForEntity(
          page,
          ``,
          EntityTypeEndpoint.Table,
          true
        );

        await page.click('[data-testid="contract"]');
        await waitForAllLoadersToDisappear(page);

        await triggerContractValidation(page, contractId);

        await reloadContractPage(page);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Failed');

        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).toContainText('Contract Failed');
      });
    }
  );

  test(
    'Validate DisplayName Rule Is_Not_Set',
    migratedTo.split(
      'src/test/browser/data-contracts/DataContractSemantics.DisplayName.browser.test.tsx',
      'DataContractSemanticsRuleIT#displayNameIsNotSet'
    ),
    async ({ page, browser }) => {
      let contractId: string | undefined;

      test.slow();

      const { apiContext, afterAction } = await performAdminLogin(browser);
      const table = new TableClass();
      await table.create(apiContext);
      await afterAction();

      await test.step('Open contract section and start adding contract', async () => {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);
        await performInitialStepForRules(page);
      });

      await test.step('DisplayName with IsNotSet condition should failed', async () => {
        await page.getByRole('tab', { name: 'Semantics' }).click();

        await page.fill('#semantics_0_name', DATA_CONTRACT_SEMANTICS1.name);
        await page.fill(
          '#semantics_0_description',
          DATA_CONTRACT_SEMANTICS1.description
        );

        const ruleLocator = page.getByTestId('query-builder-group-card');
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-field-select'),
          'Display Name',
          true
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-operator-select'),
          DATA_CONTRACT_SEMANTIC_OPERATIONS.is_not_set
        );

        // save and trigger contract validation
        contractId = (
          (await saveAndTriggerDataContractValidation(page, true)) as {
            id?: string;
          }
        )?.id;

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Failed');

        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).toContainText('Contract Failed');
      });

      await test.step('DisplayName with IsNotSet condition should passed', async () => {
        await updateDisplayNameForEntity(
          page,
          ``,
          EntityTypeEndpoint.Table,
          true
        );

        await page.click('[data-testid="contract"]');
        await waitForAllLoadersToDisappear(page);

        await triggerContractValidation(page, contractId);

        await reloadContractPage(page);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Passed');
        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).not.toBeVisible();
      });
    }
  );
});

test.describe('Data Contracts Semantics Rule Updated on', () => {
  // The rule's date-only input is serialized as UTC midnight
  // (`moment.utc(value)` in JSONLogicSearchClassBase), so thresholds are taken
  // from the UTC calendar day of the table's own `updatedAt`, not from the
  // runner's local date. The two-day margins keep every threshold clear of
  // that timestamp, even if a run crosses UTC midnight.
  const getUpdatedOnDates = (table: TableClass) => {
    const { updatedAt } = table.entityResponseData;

    expect(updatedAt, 'The created table should report updatedAt').toEqual(
      expect.any(Number)
    );

    const updatedOnDay = DateTime.fromMillis(updatedAt as number, {
      zone: 'utc',
    }).startOf('day');
    const formatDay = (days: number) =>
      updatedOnDay.plus({ days }).toFormat('yyyy-MM-dd');

    return {
      past: formatDay(-2),
      future: formatDay(2),
      rangeEnd: formatDay(5),
    };
  };

  test(
    'Validate UpdatedOn Rule Between',
    migratedTo.split(
      'src/test/browser/data-contracts/DataContractSemantics.UpdatedOn.browser.test.tsx',
      'DataContractSemanticsRuleIT#updatedOnBetween'
    ),
    async ({ page, browser }) => {
      test.slow();

      const { apiContext, afterAction } = await performAdminLogin(browser);
      const table = new TableClass();
      await table.create(apiContext);
      const dates = getUpdatedOnDates(table);
      await afterAction();

      await test.step('Open contract section and start adding contract', async () => {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);
        await performInitialStepForRules(page);
      });

      await test.step('UpdatedOn with Between condition should passed', async () => {
        await page.getByRole('tab', { name: 'Semantics' }).click();

        await page.fill('#semantics_0_name', DATA_CONTRACT_SEMANTICS1.name);
        await page.fill(
          '#semantics_0_description',
          DATA_CONTRACT_SEMANTICS1.description
        );

        const ruleLocator = page.getByTestId('query-builder-group-card');
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-field-select'),
          'Updated on',
          true
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-operator-select'),
          DATA_CONTRACT_SEMANTIC_OPERATIONS.between
        );

        await selectRange(page, ruleLocator, dates.past, dates.rangeEnd);

        // save and trigger contract validation
        await saveAndTriggerDataContractValidation(page, true);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Passed');
        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).not.toBeVisible();
      });

      await test.step('UpdatedOn with Between condition should failed', async () => {
        await page.getByTestId('manage-contract-actions').click();

        await page.getByTestId('contract-action-dropdown').waitFor({
          state: 'visible',
        });

        await page.getByTestId('contract-edit-button').click();

        await page.getByRole('tab', { name: 'Semantics' }).click();

        await page.getByTestId('query-date-value-0').fill(dates.future);

        // save and trigger contract validation
        await saveAndTriggerDataContractValidation(page, true);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Failed');

        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).toContainText('Contract Failed');
      });
    }
  );

  test(
    'Validate UpdatedOn Rule Not_Between',
    migratedTo.split(
      'src/test/browser/data-contracts/DataContractSemantics.UpdatedOn.browser.test.tsx',
      'DataContractSemanticsRuleIT#updatedOnNotBetween'
    ),
    async ({ page, browser }) => {
      test.slow();

      const { apiContext, afterAction } = await performAdminLogin(browser);
      const table = new TableClass();
      await table.create(apiContext);
      const dates = getUpdatedOnDates(table);
      await afterAction();

      await test.step('Open contract section and start adding contract', async () => {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);
        await performInitialStepForRules(page);
      });

      await test.step('UpdatedOn with Between condition should failed', async () => {
        await page.getByRole('tab', { name: 'Semantics' }).click();

        await page.fill('#semantics_0_name', DATA_CONTRACT_SEMANTICS1.name);
        await page.fill(
          '#semantics_0_description',
          DATA_CONTRACT_SEMANTICS1.description
        );

        const ruleLocator = page.getByTestId('query-builder-group-card');
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-field-select'),
          'Updated on',
          true
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-operator-select'),
          DATA_CONTRACT_SEMANTIC_OPERATIONS.not_between
        );

        await selectRange(page, ruleLocator, dates.past, dates.rangeEnd);

        // save and trigger contract validation
        await saveAndTriggerDataContractValidation(page, true);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Failed');

        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).toContainText('Contract Failed');
      });

      await test.step('UpdatedOn with Between condition should passed', async () => {
        await page.getByTestId('manage-contract-actions').click();

        await page.getByTestId('contract-action-dropdown').waitFor({
          state: 'visible',
        });

        await page.getByTestId('contract-edit-button').click();

        await page.getByRole('tab', { name: 'Semantics' }).click();

        await page.getByTestId('query-date-value-0').fill(dates.future);

        // save and trigger contract validation
        await saveAndTriggerDataContractValidation(page, true);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Passed');
        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).not.toBeVisible();
      });
    }
  );

  test(
    'Validate UpdatedOn Rule Less than',
    migratedTo.split(
      'src/test/browser/data-contracts/DataContractSemantics.UpdatedOn.browser.test.tsx',
      'DataContractSemanticsRuleIT#updatedOnLessThan'
    ),
    async ({ page, browser }) => {
      test.slow();

      const { apiContext, afterAction } = await performAdminLogin(browser);
      const table = new TableClass();
      await table.create(apiContext);
      const dates = getUpdatedOnDates(table);
      await afterAction();

      await test.step('Open contract section and start adding contract', async () => {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);
        await performInitialStepForRules(page);
      });

      await test.step('UpdatedOn with Less than condition should failed', async () => {
        await page.getByRole('tab', { name: 'Semantics' }).click();

        await page.fill('#semantics_0_name', DATA_CONTRACT_SEMANTICS1.name);
        await page.fill(
          '#semantics_0_description',
          DATA_CONTRACT_SEMANTICS1.description
        );

        const ruleLocator = page.getByTestId('query-builder-group-card');
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-field-select'),
          'Updated on',
          true
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-operator-select'),
          DATA_CONTRACT_SEMANTIC_OPERATIONS.less
        );

        const date = dates.past;

        await ruleLocator
          .locator('[data-testid=advanced-search-value] input[type="date"]')
          .fill(date);

        // save and trigger contract validation
        await saveAndTriggerDataContractValidation(page, true);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Failed');

        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).toContainText('Contract Failed');
      });

      await test.step('UpdatedOn with Less than condition should passed', async () => {
        await page.getByTestId('manage-contract-actions').click();

        await page.getByTestId('contract-action-dropdown').waitFor({
          state: 'visible',
        });

        await page.getByTestId('contract-edit-button').click();

        await page.getByRole('tab', { name: 'Semantics' }).click();

        const newDate = dates.future;

        await page
          .getByTestId('query-builder-group-card')
          .locator('[data-testid=advanced-search-value] input[type="date"]')
          .fill(newDate);

        // save and trigger contract validation
        await saveAndTriggerDataContractValidation(page, true);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Passed');
        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).not.toBeVisible();
      });
    }
  );

  test(
    'Validate UpdatedOn Rule Greater than',
    migratedTo.split(
      'src/test/browser/data-contracts/DataContractSemantics.UpdatedOn.browser.test.tsx',
      'DataContractSemanticsRuleIT#updatedOnGreaterThan'
    ),
    async ({ page, browser }) => {
      test.slow();

      const { apiContext, afterAction } = await performAdminLogin(browser);
      const table = new TableClass();
      await table.create(apiContext);
      const dates = getUpdatedOnDates(table);
      await afterAction();

      await test.step('Open contract section and start adding contract', async () => {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);
        await performInitialStepForRules(page);
      });

      await test.step('UpdatedOn with Greater than condition should failed', async () => {
        await page.getByRole('tab', { name: 'Semantics' }).click();

        await page.fill('#semantics_0_name', DATA_CONTRACT_SEMANTICS1.name);
        await page.fill(
          '#semantics_0_description',
          DATA_CONTRACT_SEMANTICS1.description
        );

        const ruleLocator = page.getByTestId('query-builder-group-card');
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-field-select'),
          'Updated on',
          true
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-operator-select'),
          DATA_CONTRACT_SEMANTIC_OPERATIONS.greater
        );

        const date = dates.future;

        await ruleLocator
          .locator('[data-testid=advanced-search-value] input[type="date"]')
          .fill(date);

        // save and trigger contract validation
        await saveAndTriggerDataContractValidation(page, true);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Failed');

        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).toContainText('Contract Failed');
      });

      await test.step('UpdatedOn with Greater than condition should passed', async () => {
        await page.getByTestId('manage-contract-actions').click();

        await page.getByTestId('contract-action-dropdown').waitFor({
          state: 'visible',
        });

        await page.getByTestId('contract-edit-button').click();

        await page.getByRole('tab', { name: 'Semantics' }).click();

        const newDate = dates.past;

        await page
          .getByTestId('query-builder-group-card')
          .locator('[data-testid=advanced-search-value] input[type="date"]')
          .fill(newDate);

        // save and trigger contract validation
        await saveAndTriggerDataContractValidation(page, true);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Passed');
        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).not.toBeVisible();
      });
    }
  );

  test(
    'Validate UpdatedOn Rule Less than Equal',
    migratedTo.split(
      'src/test/browser/data-contracts/DataContractSemantics.UpdatedOn.browser.test.tsx',
      'DataContractSemanticsRuleIT#updatedOnLessThanOrEqual'
    ),
    async ({ page, browser }) => {
      test.slow();

      const { apiContext, afterAction } = await performAdminLogin(browser);
      const table = new TableClass();
      await table.create(apiContext);
      const dates = getUpdatedOnDates(table);
      await afterAction();

      await test.step('Open contract section and start adding contract', async () => {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);
        await performInitialStepForRules(page);
      });

      await test.step('UpdatedOn with LessThanEqual condition should passed', async () => {
        await page.getByRole('tab', { name: 'Semantics' }).click();

        await page.fill('#semantics_0_name', DATA_CONTRACT_SEMANTICS1.name);
        await page.fill(
          '#semantics_0_description',
          DATA_CONTRACT_SEMANTICS1.description
        );

        const ruleLocator = page.getByTestId('query-builder-group-card');
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-field-select'),
          'Updated on',
          true
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-operator-select'),
          DATA_CONTRACT_SEMANTIC_OPERATIONS.less_equal
        );

        const date = dates.future;

        await ruleLocator
          .locator('[data-testid=advanced-search-value] input[type="date"]')
          .fill(date);

        // save and trigger contract validation
        await saveAndTriggerDataContractValidation(page, true);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Passed');
        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).not.toBeVisible();
      });

      await test.step('UpdatedOn with Less than condition should failed', async () => {
        await page.getByTestId('manage-contract-actions').click();

        await page.getByTestId('contract-action-dropdown').waitFor({
          state: 'visible',
        });

        await page.getByTestId('contract-edit-button').click();

        await page.getByRole('tab', { name: 'Semantics' }).click();

        const newDate = dates.past;

        await page
          .getByTestId('query-builder-group-card')
          .locator('[data-testid=advanced-search-value] input[type="date"]')
          .fill(newDate);

        // save and trigger contract validation
        await saveAndTriggerDataContractValidation(page, true);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Failed');

        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).toContainText('Contract Failed');
      });
    }
  );

  test(
    'Validate UpdatedOn Rule Greater Than Equal',
    migratedTo.split(
      'src/test/browser/data-contracts/DataContractSemantics.UpdatedOn.browser.test.tsx',
      'DataContractSemanticsRuleIT#updatedOnGreaterThanOrEqual'
    ),
    async ({ page, browser }) => {
      test.slow();

      const { apiContext, afterAction } = await performAdminLogin(browser);
      const table = new TableClass();
      await table.create(apiContext);
      const dates = getUpdatedOnDates(table);
      await afterAction();

      await test.step('Open contract section and start adding contract', async () => {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);
        await performInitialStepForRules(page);
      });

      await test.step('UpdatedOn with GreaterThanEqual condition should passed', async () => {
        await page.getByRole('tab', { name: 'Semantics' }).click();

        await page.fill('#semantics_0_name', DATA_CONTRACT_SEMANTICS1.name);
        await page.fill(
          '#semantics_0_description',
          DATA_CONTRACT_SEMANTICS1.description
        );

        const ruleLocator = page.getByTestId('query-builder-group-card');
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-field-select'),
          'Updated on',
          true
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-operator-select'),
          DATA_CONTRACT_SEMANTIC_OPERATIONS.greater_equal
        );

        const date = dates.past;

        await ruleLocator
          .locator('[data-testid=advanced-search-value] input[type="date"]')
          .fill(date);

        // save and trigger contract validation
        await saveAndTriggerDataContractValidation(page, true);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Passed');
        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).not.toBeVisible();
      });

      await test.step('UpdatedOn with GreaterThanEqual condition should failed', async () => {
        await page.getByTestId('manage-contract-actions').click();

        await page.getByTestId('contract-action-dropdown').waitFor({
          state: 'visible',
        });

        await page.getByTestId('contract-edit-button').click();

        await page.getByRole('tab', { name: 'Semantics' }).click();

        const newDate = dates.future;

        await page
          .getByTestId('query-builder-group-card')
          .locator('[data-testid=advanced-search-value] input[type="date"]')
          .fill(newDate);

        // save and trigger contract validation
        await saveAndTriggerDataContractValidation(page, true);

        await expect(
          page.getByTestId('contract-status-card-item-semantics-status')
        ).toContainText('Failed');

        await expect(
          page.getByTestId('data-contract-latest-result-btn')
        ).toContainText('Contract Failed');
      });
    }
  );
});

test.describe('Data Contract - Semantics Fields Validation', () => {
  const table = new TableClass();

  test.beforeAll('Setup', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    await table.create(apiContext);
    await afterAction();
  });

  test(
    'Validate semantics fields',
    migratedTo.browser(
      'src/test/browser/data-contracts/DataContractSemanticsEditor.browser.test.tsx'
    ),
    async ({ page }) => {
      await test.step('Navigate to semantics tab', async () => {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);
        await performInitialStepForRules(page);
        await page.getByRole('tab', { name: 'Semantics' }).click();
      });

      await test.step('Click save and verify rule error is shown', async () => {
        await page.getByTestId('save-semantic-button').click();

        await expect(page.getByText(/rule is required/i)).toBeVisible();
        await expect(page.getByText(/name is required/i)).toBeVisible();
        await expect(page.getByText(/description is required/i)).toBeVisible();
      });

      await test.step('Verify delete button is not visible with only one rule', async () => {
        await expect(
          page.getByTestId('delete-condition-button')
        ).not.toBeVisible();
      });

      await test.step('fill the first rule completely', async () => {
        await page.fill('#semantics_0_name', DATA_CONTRACT_SEMANTICS1.name);
        await page.fill(
          '#semantics_0_description',
          DATA_CONTRACT_SEMANTICS1.description
        );

        const ruleLocator = page.getByTestId('query-builder-group-card');
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-field-select'),
          'Owners',
          true
        );
        await selectOption(
          page,
          ruleLocator.getByTestId('advanced-search-operator-select'),
          'Is Set'
        );
      });

      await test.step('Add a second rule condition', async () => {
        await page.getByTestId('add-new-rule-btn').click();

        // Two rules means two delete buttons — asserting the count states what
        // the step actually proves, and no longer depends on DOM order.
        await expect(page.getByTestId('delete-condition-button')).toHaveCount(
          2
        );
      });

      await test.step('Delete the filled rule condition and verify rule error is shown', async () => {
        const deleteButtons = page.getByTestId('delete-condition-button');
        await deleteButtons.first().click();

        await expect(
          page.getByTestId('delete-condition-button')
        ).not.toBeVisible();
        await expect(page.getByText(/rule is required/i)).toBeVisible();
      });

      await test.step('select Is Set operator and error is hidden', async () => {
        await selectOption(
          page,
          page.getByTestId('advanced-search-field-select'),
          'Owners',
          true
        );
        await selectOption(
          page,
          page.getByTestId('advanced-search-operator-select'),
          'Is Set'
        );
        await expect(page.getByText(/rule is required/i)).not.toBeVisible();
      });
    }
  );
});
