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
import { migratedTo } from '../../constant/migration';
import { SidebarItem } from '../../constant/sidebar';
import { DataProduct } from '../../support/domain/DataProduct';
import { Domain } from '../../support/domain/Domain';
import { TableClass } from '../../support/entity/TableClass';
import { UserClass } from '../../support/user/UserClass';
import { performAdminLogin } from '../../utils/admin';
import { selectOption } from '../../utils/advancedSearch';
import { getApiContext, redirectToHomePage, uuid } from '../../utils/common';
import {
  fillContractAvailabilityTime,
  fillContractName,
  pickContractAutocompleteOption,
  selectContractOwners,
  selectContractStatus,
} from '../../utils/dataContracts';
import { selectDropdownOption } from '../../utils/destination';
import { addAssetsToDataProduct, selectDataProduct } from '../../utils/domain';
import { waitForAllLoadersToDisappear } from '../../utils/entity';
import { sidebarClick } from '../../utils/sidebar';
import { test } from '../fixtures/pages';

const BROWSER_TEST =
  'src/test/browser/data-contracts/DataContractInheritance.browser.test.tsx';

const DATA_PRODUCT_CONTRACT_DETAILS = {
  name: `dp_contract_${uuid()}`,
  description: 'Data Product contract description for inheritance test',
  termsOfService: 'Data Product Terms of Service content for inheritance.',
};

const ASSET_CONTRACT_DETAILS = {
  name: `asset_contract_${uuid()}`,
  description: 'Asset contract description for partial inheritance test',
};

const DATA_PRODUCT_SEMANTICS = {
  name: `dp_semantic_${uuid()}`,
  description: 'Data Product semantic rule',
  rules: [
    {
      field: 'Description',
      operator: 'Is Set',
    },
  ],
};

const ASSET_SEMANTICS = {
  name: `asset_semantic_${uuid()}`,
  description: 'Asset semantic rule',
  rules: [
    {
      field: 'Display Name',
      operator: 'Is Set',
    },
  ],
};

const DATA_PRODUCT_SLA = {
  refreshFrequencyInterval: '5',
  refreshFrequencyUnit: 'Day',
  maxLatencyValue: '10',
  maxLatencyUnit: 'Hour',
  retentionPeriod: '30',
  retentionUnit: 'Day',
  availability: '09:00',
  timezone: 'GMT+00:00 (Europe/London)',
};

const fillContractDetailsForm = async (
  page: Page,
  contractName: string,
  description: string,
  status?: 'Draft' | 'In Review' | 'Approved'
) => {
  await fillContractName(page, contractName);
  await page.fill('.om-block-editor[contenteditable="true"]', description);

  await selectContractOwners(page, ['admin']);

  if (status) {
    await selectContractStatus(page, status);
  }
};

const fillTermsOfServiceForm = async (page: Page, termsContent: string) => {
  await page.getByRole('tab', { name: 'Terms of Service' }).click();
  await page.fill('.om-block-editor .has-focus', termsContent);
};

const fillSemanticsForm = async (
  page: Page,
  semanticsData: typeof DATA_PRODUCT_SEMANTICS
) => {
  await page.getByRole('tab', { name: 'Semantics' }).click();

  await page.fill('#semantics_0_name', semanticsData.name);
  await page.fill('#semantics_0_description', semanticsData.description);

  // The form fills semantics row 0, so scope the builder to that row's card
  // rather than indexing the builders on the page — the same way
  // DataContracts.spec.ts already does it.
  const ruleLocator = page
    .getByTestId('contract-semantics-card-0')
    .getByTestId('query-builder-group-card');
  await selectOption(
    page,
    ruleLocator.getByTestId('advanced-search-field-select'),
    semanticsData.rules[0].field,
    true
  );
  await selectOption(
    page,
    ruleLocator.getByTestId('advanced-search-operator-select'),
    semanticsData.rules[0].operator
  );

  await page.getByTestId('save-semantic-button').click();

  await expect(
    page
      .getByTestId('contract-semantics-card-0')
      .locator('.semantic-form-item-title')
  ).toContainText(semanticsData.name);
};

const fillSLAForm = async (
  page: Page,
  slaData: typeof DATA_PRODUCT_SLA,
  columnName?: string
) => {
  await page.getByRole('tab', { name: 'SLA' }).click();

  await page
    .getByTestId('refresh-frequency-interval-input')
    .locator('input')
    .fill(slaData.refreshFrequencyInterval);
  await page
    .getByTestId('max-latency-value-input')
    .locator('input')
    .fill(slaData.maxLatencyValue);
  await page
    .getByTestId('retention-period-input')
    .locator('input')
    .fill(slaData.retentionPeriod);

  await fillContractAvailabilityTime(page, slaData.availability);
  await pickContractAutocompleteOption(
    page,
    'timezone-select',
    slaData.timezone
  );

  await selectDropdownOption({
    page,
    testId: 'refresh-frequency-unit-select',
    optionName: slaData.refreshFrequencyUnit,
  });
  await selectDropdownOption({
    page,
    testId: 'max-latency-unit-select',
    optionName: slaData.maxLatencyUnit,
  });
  await selectDropdownOption({
    page,
    testId: 'retention-unit-select',
    optionName: slaData.retentionUnit,
  });

  if (columnName) {
    await pickContractAutocompleteOption(page, 'columnName-select', columnName);
  }
};

const saveContract = async (page: Page) => {
  const saveContractResponse = page.waitForResponse('/api/v1/dataContracts*');
  await page.getByTestId('save-contract-btn').click();
  await saveContractResponse;

  await waitForAllLoadersToDisappear(page);
};

const openContractTab = async (page: Page) => {
  await page.click('[data-testid="contract"]');
  await waitForAllLoadersToDisappear(page);
};

const startAddingContract = async (page: Page) => {
  await expect(page.getByTestId('no-data-placeholder')).toBeVisible();
  await expect(page.getByTestId('add-contract-button')).toBeVisible();

  await page.getByTestId('add-contract-button').click();

  // PR #25132 introduced a dropdown menu for adding contracts
  await expect(page.getByTestId('add-contract-menu')).toBeVisible();
  await page.getByTestId('create-contract-button').click();

  await expect(page.getByTestId('add-contract-card')).toBeVisible();
};

test.describe('Data Contract Inheritance', () => {
  const user = new UserClass();
  const domain = new Domain();
  const dataProduct = new DataProduct([domain]);
  const tableWithoutContract = new TableClass();
  const tableWithContract = new TableClass();
  const tableForSLAEditTest = new TableClass();
  const tableForEditInheritedTest = new TableClass();
  const tableForDeleteDisabledTest = new TableClass();
  const tableForRunValidationTest = new TableClass();
  const tableForRemoveAssetTest = new TableClass();
  const tableForDeleteFallbackTest = new TableClass();
  const dataProductForPartialInheritance = new DataProduct([domain]);
  const dataProductForSLAEditTest = new DataProduct([domain]);
  const dataProductForEditInheritedTest = new DataProduct([domain]);
  const dataProductForDeleteDisabledTest = new DataProduct([domain]);
  const dataProductForRunValidationTest = new DataProduct([domain]);
  const dataProductForRemoveAssetTest = new DataProduct([domain]);
  const dataProductForDeleteFallbackTest = new DataProduct([domain]);

  test.beforeAll('Setup pre-requests', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);

    await user.create(apiContext);
    await domain.create(apiContext);
    await dataProduct.create(apiContext);
    await tableWithoutContract.create(apiContext);
    await tableWithContract.create(apiContext);
    await tableForSLAEditTest.create(apiContext);
    await tableForEditInheritedTest.create(apiContext);
    await tableForDeleteDisabledTest.create(apiContext);
    await tableForRunValidationTest.create(apiContext);
    await tableForRemoveAssetTest.create(apiContext);
    await tableForDeleteFallbackTest.create(apiContext);
    await dataProductForPartialInheritance.create(apiContext);
    await dataProductForSLAEditTest.create(apiContext);
    await dataProductForEditInheritedTest.create(apiContext);
    await dataProductForDeleteDisabledTest.create(apiContext);
    await dataProductForRunValidationTest.create(apiContext);
    await dataProductForRemoveAssetTest.create(apiContext);
    await dataProductForDeleteFallbackTest.create(apiContext);

    // Assign tables to domain so they appear in data product asset selection
    await tableWithoutContract.patch({
      apiContext,
      patchData: [
        {
          op: 'add',
          path: '/domains',
          value: [
            {
              id: domain.responseData.id,
              type: 'domain',
            },
          ],
        },
      ],
    });

    await tableWithContract.patch({
      apiContext,
      patchData: [
        {
          op: 'add',
          path: '/domains',
          value: [
            {
              id: domain.responseData.id,
              type: 'domain',
            },
          ],
        },
      ],
    });

    await tableForSLAEditTest.patch({
      apiContext,
      patchData: [
        {
          op: 'add',
          path: '/domains',
          value: [
            {
              id: domain.responseData.id,
              type: 'domain',
            },
          ],
        },
      ],
    });

    await tableForEditInheritedTest.patch({
      apiContext,
      patchData: [
        {
          op: 'add',
          path: '/domains',
          value: [
            {
              id: domain.responseData.id,
              type: 'domain',
            },
          ],
        },
      ],
    });

    await tableForDeleteDisabledTest.patch({
      apiContext,
      patchData: [
        {
          op: 'add',
          path: '/domains',
          value: [
            {
              id: domain.responseData.id,
              type: 'domain',
            },
          ],
        },
      ],
    });

    await tableForRunValidationTest.patch({
      apiContext,
      patchData: [
        {
          op: 'add',
          path: '/domains',
          value: [
            {
              id: domain.responseData.id,
              type: 'domain',
            },
          ],
        },
      ],
    });

    await tableForRemoveAssetTest.patch({
      apiContext,
      patchData: [
        {
          op: 'add',
          path: '/domains',
          value: [
            {
              id: domain.responseData.id,
              type: 'domain',
            },
          ],
        },
      ],
    });

    await tableForDeleteFallbackTest.patch({
      apiContext,
      patchData: [
        {
          op: 'add',
          path: '/domains',
          value: [
            {
              id: domain.responseData.id,
              type: 'domain',
            },
          ],
        },
      ],
    });

    await afterAction();
  });

  test.afterAll('Cleanup', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);

    await tableWithoutContract.delete(apiContext);
    await tableWithContract.delete(apiContext);
    await tableForSLAEditTest.delete(apiContext);
    await tableForEditInheritedTest.delete(apiContext);
    await tableForDeleteDisabledTest.delete(apiContext);
    await tableForRunValidationTest.delete(apiContext);
    await tableForRemoveAssetTest.delete(apiContext);
    await tableForDeleteFallbackTest.delete(apiContext);
    await dataProduct.delete(apiContext);
    await dataProductForPartialInheritance.delete(apiContext);
    await dataProductForSLAEditTest.delete(apiContext);
    await dataProductForEditInheritedTest.delete(apiContext);
    await dataProductForDeleteDisabledTest.delete(apiContext);
    await dataProductForRunValidationTest.delete(apiContext);
    await dataProductForRemoveAssetTest.delete(apiContext);
    await dataProductForDeleteFallbackTest.delete(apiContext);
    await domain.delete(apiContext);
    await user.delete(apiContext);

    await afterAction();
  });

  test.beforeEach('Redirect to Home Page', async ({ page }) => {
    await redirectToHomePage(page);
  });

  test(
    'Full Contract Inheritance - Asset inherits full contract from Data Product',
    migratedTo.split(
      BROWSER_TEST,
      'DataContractInheritanceIT#anAssetWithoutAContractInheritsTheDataProductsWholeContract'
    ),
    async ({ page }) => {
      test.setTimeout(300000);

      await test.step('Navigate to Data Product and add contract', async () => {
        await sidebarClick(page, SidebarItem.DATA_PRODUCT);
        await selectDataProduct(page, dataProduct.data);

        await openContractTab(page);
        await startAddingContract(page);
      });

      await test.step('Fill Data Product contract details', async () => {
        await fillContractDetailsForm(
          page,
          DATA_PRODUCT_CONTRACT_DETAILS.name,
          DATA_PRODUCT_CONTRACT_DETAILS.description,
          'Approved'
        );
      });

      await test.step('Fill Terms of Service', async () => {
        await fillTermsOfServiceForm(
          page,
          DATA_PRODUCT_CONTRACT_DETAILS.termsOfService
        );
      });

      await test.step('Fill Semantics', async () => {
        await fillSemanticsForm(page, DATA_PRODUCT_SEMANTICS);
      });

      await test.step('Fill SLA', async () => {
        // A data product has no columns, so its SLA has no column.
        await fillSLAForm(page, DATA_PRODUCT_SLA);
      });

      await test.step('Save contract', async () => {
        await saveContract(page);
      });

      await test.step('Add asset to Data Product', async () => {
        await addAssetsToDataProduct(
          page,
          dataProduct.responseData.fullyQualifiedName ?? '',
          [tableWithoutContract]
        );
      });

      await test.step('Navigate to asset and verify inherited contract', async () => {
        await tableWithoutContract.visitEntityPage(page);
        await openContractTab(page);

        // Wait for contract to load
        await waitForAllLoadersToDisappear(page);

        // Verify the contract is displayed (inherited from data product)
        await expect(page.getByTestId('contract-title')).toBeVisible();

        // Verify the inherited icon is shown next to contract name
        await expect(
          page.getByTestId('contract-header-container').locator('.inherit-icon')
        ).toBeVisible();

        // Verify Terms of Service has inherited icon
        await expect(
          page
            .locator('.contract-card-items')
            .filter({ hasText: 'Terms of Service' })
        ).toBeVisible();

        // Verify SLA section exists and has inherited icon
        await expect(
          page
            .locator('.contract-card-items')
            .filter({ hasText: 'Service Level Agreement' })
        ).toBeVisible();
        await expect(
          page
            .locator('.contract-card-items')
            .filter({ hasText: 'Service Level Agreement' })
            .locator('.inherit-icon')
        ).toBeVisible();

        // Verify Semantics section exists
        await expect(page.getByTestId('semantics-card')).toBeVisible();

        // Check for inherited icon on semantics rules
        await expect(
          page.getByTestId('semantics-card').locator('.inherit-icon')
        ).toBeVisible();
      });
    }
  );

  test(
    'Partial Contract Inheritance - Asset contract merges with Data Product contract',
    migratedTo.split(
      BROWSER_TEST,
      'DataContractInheritanceIT#anAssetContractKeepsItsOwnPartsAndInheritsTheRest'
    ),
    async ({ page }) => {
      test.setTimeout(300000);

      await test.step('Navigate to asset and add contract with semantics', async () => {
        await tableWithContract.visitEntityPage(page);
        await openContractTab(page);
        await startAddingContract(page);
      });

      await test.step('Fill asset contract details', async () => {
        await fillContractDetailsForm(
          page,
          ASSET_CONTRACT_DETAILS.name,
          ASSET_CONTRACT_DETAILS.description
        );
      });

      await test.step('Fill asset semantics', async () => {
        await fillSemanticsForm(page, ASSET_SEMANTICS);
      });

      await test.step('Save asset contract', async () => {
        await saveContract(page);

        // Verify contract was saved
        await expect(page.getByTestId('contract-title')).toBeVisible();
        await expect(page.getByTestId('semantics-card')).toBeVisible();
      });

      await test.step('Navigate to second Data Product and add contract with different semantics and SLA', async () => {
        await sidebarClick(page, SidebarItem.DATA_PRODUCT);
        await selectDataProduct(page, dataProductForPartialInheritance.data);

        await openContractTab(page);
        await startAddingContract(page);
      });

      await test.step('Fill Data Product contract details', async () => {
        await fillContractDetailsForm(
          page,
          `dp_partial_${uuid()}`,
          'Data Product contract for partial inheritance',
          'Approved'
        );
      });

      await test.step('Fill Data Product Terms of Service', async () => {
        await fillTermsOfServiceForm(
          page,
          'Data Product Terms of Service for partial inheritance test.'
        );
      });

      await test.step('Fill Data Product semantics (different from asset)', async () => {
        await fillSemanticsForm(page, DATA_PRODUCT_SEMANTICS);
      });

      await test.step('Fill Data Product SLA', async () => {
        // A data product has no columns, so its SLA has no column.
        await fillSLAForm(page, DATA_PRODUCT_SLA);
      });

      await test.step('Save Data Product contract', async () => {
        await saveContract(page);
      });

      await test.step('Add asset with contract to Data Product', async () => {
        await addAssetsToDataProduct(
          page,
          dataProductForPartialInheritance.responseData.fullyQualifiedName ??
            '',
          [tableWithContract]
        );
      });

      await test.step('Navigate to asset and verify merged contract', async () => {
        await tableWithContract.visitEntityPage(page);
        await openContractTab(page);

        // Wait for contract to load
        await waitForAllLoadersToDisappear(page);

        // Verify the contract is displayed
        await expect(page.getByTestId('contract-title')).toBeVisible();

        // Contract itself should NOT show inherited icon (asset has its own contract)
        await expect(
          page.getByTestId('contract-header-container').locator('.inherit-icon')
        ).not.toBeVisible();

        // Verify Terms of Service section exists with inherited icon (from Data Product)
        const termsSection = page
          .locator('.contract-card-items')
          .filter({ hasText: 'Terms of Service' });
        await expect(termsSection).toBeVisible();
        await expect(termsSection.locator('.inherit-icon')).toBeVisible();

        // Verify SLA section exists with inherited icon (from Data Product)
        // Using the test ID for SLA card
        await expect(page.getByTestId('contract-sla-card')).toBeVisible();
        await expect(
          page.getByTestId('contract-sla-card').locator('.inherit-icon')
        ).toBeVisible();

        // Verify Semantics section exists
        await expect(page.getByTestId('semantics-card')).toBeVisible();

        // Should have 2 semantic rules - one from asset (no inherited icon) and one from data product (with inherited icon)
        const semanticsSection = page.getByTestId('semantics-card');

        // Verify asset's semantic rule exists (without inherited icon)
        await expect(
          semanticsSection.getByText(ASSET_SEMANTICS.name)
        ).toBeVisible();

        // Verify data product's semantic rule exists (with inherited icon)
        await expect(
          semanticsSection.getByText(DATA_PRODUCT_SEMANTICS.name)
        ).toBeVisible();

        // Count inherited icons in semantics section - should be at least 1 for the data product semantic
        const inheritedIconsCount = await semanticsSection
          .locator('.inherit-icon')
          .count();
        expect(inheritedIconsCount).toBeGreaterThanOrEqual(1);
      });
    }
  );

  test(
    'Edit Asset Contract - Add SLA when inheriting SLA from Data Product (PATCH should use /add not /replace)',
    migratedTo.split(
      BROWSER_TEST,
      'DataContractInheritanceIT#addingAnSlaToAnAssetContractReplacesTheInheritedOne'
    ),
    async ({ page }) => {
      test.setTimeout(300000);

      const ASSET_SLA_EDIT = {
        refreshFrequencyInterval: '2',
        refreshFrequencyUnit: 'Hour',
        maxLatencyValue: '5',
        maxLatencyUnit: 'Minute',
        retentionPeriod: '14',
        retentionUnit: 'Day',
        availability: '10:30',
        timezone: 'GMT+00:00 (Europe/London)',
      };

      await test.step('Navigate to Data Product and add contract with SLA', async () => {
        await sidebarClick(page, SidebarItem.DATA_PRODUCT);
        await selectDataProduct(page, dataProductForSLAEditTest.data);

        await openContractTab(page);
        await startAddingContract(page);
      });

      await test.step('Fill Data Product contract with SLA', async () => {
        await fillContractDetailsForm(
          page,
          `dp_sla_edit_test_${uuid()}`,
          'Data Product contract with SLA for edit test',
          'Approved'
        );
      });

      await test.step('Fill Data Product SLA', async () => {
        // A data product has no columns, so its SLA has no column.
        await fillSLAForm(page, DATA_PRODUCT_SLA);
      });

      await test.step('Save Data Product contract', async () => {
        await saveContract(page);
      });

      await test.step('Add asset to Data Product', async () => {
        await addAssetsToDataProduct(
          page,
          dataProductForSLAEditTest.responseData.fullyQualifiedName ?? '',
          [tableForSLAEditTest]
        );
      });

      await test.step('Navigate to asset and add contract WITHOUT SLA', async () => {
        await tableForSLAEditTest.visitEntityPage(page);
        await openContractTab(page);

        // Wait for contract to load - it should show inherited contract
        await waitForAllLoadersToDisappear(page);

        // Verify inherited SLA is shown
        await expect(
          page
            .locator('.contract-card-items')
            .filter({ hasText: 'Service Level Agreement' })
        ).toBeVisible();

        // Click edit to add asset's own contract
        await page.getByTestId('manage-contract-actions').click();
        await page.getByTestId('contract-action-dropdown').waitFor({
          state: 'visible',
        });
        await page.getByTestId('contract-edit-button').click();

        // Wait for edit form to load
        await expect(page.getByTestId('add-contract-card')).toBeVisible();
      });

      await test.step('Fill asset contract details (without SLA initially)', async () => {
        await fillContractDetailsForm(
          page,
          `asset_sla_edit_${uuid()}`,
          'Asset contract for SLA edit test'
        );
      });

      await test.step('Save asset contract without SLA - should be POST (create new)', async () => {
        // First save should be POST (creating new contract for asset)
        // because asset only has inherited contract, not its own
        const createResponse = page.waitForResponse((response) => {
          return (
            response.url().includes('/api/v1/dataContracts') &&
            response.request().method() === 'POST'
          );
        });

        await page.getByTestId('save-contract-btn').click();
        const response = await createResponse;

        // Verify POST succeeded (201 Created)
        expect(response.status()).toBe(201);

        await waitForAllLoadersToDisappear(page);

        // Verify contract was saved
        await expect(page.getByTestId('contract-title')).toBeVisible();

        // Verify SLA is still shown (inherited from Data Product)
        await expect(page.getByTestId('contract-sla-card')).toBeVisible();
        await expect(
          page.getByTestId('contract-sla-card').locator('.inherit-icon')
        ).toBeVisible();
      });

      await test.step('Edit contract again to ADD its own SLA', async () => {
        // Click edit to modify contract
        await page.getByTestId('manage-contract-actions').click();
        await page.getByTestId('contract-action-dropdown').waitFor({
          state: 'visible',
        });
        await page.getByTestId('contract-edit-button').click();

        // Wait for edit form to load
        await expect(page.getByTestId('add-contract-card')).toBeVisible();
      });

      await test.step('Fill asset own SLA (this tests PATCH uses /add not /replace)', async () => {
        const { apiContext } = await getApiContext(page);
        const tableResponse = await apiContext
          .get(`/api/v1/tables/${tableForSLAEditTest.entityResponseData.id}`)
          .then((res) => res.json());

        const columnName = tableResponse.columns?.[0]?.name ?? 'id';
        await fillSLAForm(page, ASSET_SLA_EDIT, columnName);
      });

      await test.step('Save contract with own SLA - PATCH should succeed', async () => {
        // This is the critical test - if PATCH sends /replace instead of /add, it will fail
        // because the backend expects /add for a new SLA when the contract doesn't have one
        const patchResponse = page.waitForResponse((response) => {
          return (
            response.url().includes('/api/v1/dataContracts/') &&
            response.request().method() === 'PATCH'
          );
        });

        await page.getByTestId('save-contract-btn').click();
        const response = await patchResponse;

        // Verify PATCH succeeded (200 OK)
        expect(response.status()).toBe(200);

        await waitForAllLoadersToDisappear(page);
      });

      await test.step('Verify asset now has its own SLA (no inherited icon)', async () => {
        // Reload to get fresh data
        await page.reload({ waitUntil: 'domcontentloaded' });
        await waitForAllLoadersToDisappear(page);

        // Verify SLA section exists using the correct test ID
        await expect(page.getByTestId('contract-sla-card')).toBeVisible();

        // Verify SLA does NOT have inherited icon (asset has its own SLA now)
        await expect(
          page.getByTestId('contract-sla-card').locator('.inherit-icon')
        ).not.toBeVisible();

        // Verify the asset's SLA values are displayed (freshness interval)
        await expect(
          page.getByText(
            new RegExp(
              `${ASSET_SLA_EDIT.refreshFrequencyInterval}\\s*hour`,
              'i'
            )
          )
        ).toBeVisible();
      });
    }
  );

  test(
    'Edit Inherited Contract - Creates new asset contract instead of modifying parent',
    migratedTo.browser(BROWSER_TEST),
    async ({ page }) => {
      test.setTimeout(300000);

      const NEW_ASSET_CONTRACT_DETAILS = {
        name: `new_asset_contract_${uuid()}`,
        description: 'New contract created from editing inherited contract',
      };

      const DP_CONTRACT_DETAILS = {
        name: `dp_for_edit_inherited_${uuid()}`,
        description: 'Data Product contract that should NOT be modified',
        termsOfService:
          'Original Data Product Terms of Service - should remain unchanged.',
      };

      await test.step('Create Data Product with contract', async () => {
        await sidebarClick(page, SidebarItem.DATA_PRODUCT);
        await selectDataProduct(page, dataProductForEditInheritedTest.data);

        await openContractTab(page);
        await startAddingContract(page);

        await fillContractDetailsForm(
          page,
          DP_CONTRACT_DETAILS.name,
          DP_CONTRACT_DETAILS.description,
          'Approved'
        );

        await fillTermsOfServiceForm(page, DP_CONTRACT_DETAILS.termsOfService);

        await saveContract(page);

        // Verify contract was saved
        await expect(page.getByTestId('contract-title')).toContainText(
          DP_CONTRACT_DETAILS.name
        );
      });

      await test.step('Add asset to Data Product', async () => {
        await addAssetsToDataProduct(
          page,
          dataProductForEditInheritedTest.responseData.fullyQualifiedName ?? '',
          [tableForEditInheritedTest]
        );
      });

      await test.step('Navigate to asset and verify inherited contract', async () => {
        await tableForEditInheritedTest.visitEntityPage(page);
        await openContractTab(page);

        await waitForAllLoadersToDisappear(page);

        // Verify the inherited contract is displayed
        await expect(page.getByTestId('contract-title')).toContainText(
          DP_CONTRACT_DETAILS.name
        );

        // Verify the inherited icon is shown
        await expect(
          page.getByTestId('contract-header-container').locator('.inherit-icon')
        ).toBeVisible();
      });

      await test.step('Click Edit on inherited contract - should open ADD form, not EDIT', async () => {
        await page.getByTestId('manage-contract-actions').click();
        await page.getByTestId('contract-action-dropdown').waitFor({
          state: 'visible',
        });
        await page.getByTestId('contract-edit-button').click();

        // Wait for form to load
        await expect(page.getByTestId('add-contract-card')).toBeVisible();

        // The contract name field should be EMPTY (not pre-filled with DP contract name)
        // because we're creating a NEW contract, not editing the inherited one
        const contractNameInput = page
          .getByTestId('contract-name')
          .locator('input');

        // Contract name should be empty for a new contract
        await expect(contractNameInput).toHaveValue('');
      });

      await test.step('Fill new asset contract details', async () => {
        await fillContractDetailsForm(
          page,
          NEW_ASSET_CONTRACT_DETAILS.name,
          NEW_ASSET_CONTRACT_DETAILS.description
        );
      });

      await test.step('Save new asset contract - should create, not update', async () => {
        // Listen for POST request (create), NOT PATCH (update)
        const createResponse = page.waitForResponse((response) => {
          return (
            response.url().includes('/api/v1/dataContracts') &&
            response.request().method() === 'POST'
          );
        });

        await page.getByTestId('save-contract-btn').click();
        const response = await createResponse;

        // Verify POST succeeded (201 Created)
        expect(response.status()).toBe(201);

        await waitForAllLoadersToDisappear(page);
      });

      await test.step('Verify asset now has its own contract (non-inherited)', async () => {
        // Verify the new contract is displayed
        await expect(page.getByTestId('contract-title')).toContainText(
          NEW_ASSET_CONTRACT_DETAILS.name
        );

        // Verify the inherited icon is NOT shown (asset has its own contract now)
        await expect(
          page.getByTestId('contract-header-container').locator('.inherit-icon')
        ).not.toBeVisible();
      });

      await test.step('Verify Data Product contract was NOT modified', async () => {
        // Navigate back to Data Product
        await sidebarClick(page, SidebarItem.DATA_PRODUCT);
        await selectDataProduct(page, dataProductForEditInheritedTest.data);

        await openContractTab(page);

        await waitForAllLoadersToDisappear(page);

        // Verify the Data Product contract still has its original name
        await expect(page.getByTestId('contract-title')).toContainText(
          DP_CONTRACT_DETAILS.name
        );

        // Verify the Terms of Service content is unchanged
        await expect(
          page
            .locator('.contract-card-items')
            .filter({ hasText: 'Terms of Service' })
        ).toBeVisible();
        await expect(
          page.getByText(DP_CONTRACT_DETAILS.termsOfService)
        ).toBeVisible();
      });
    }
  );

  test(
    'Delete Button Disabled - Fully inherited contracts cannot be deleted',
    migratedTo.browser(BROWSER_TEST),
    async ({ page }) => {
      test.setTimeout(300000);

      const DP_CONTRACT_DETAILS = {
        name: `dp_delete_disabled_${uuid()}`,
        description: 'Data Product contract for delete disabled test',
      };

      await test.step('Create Data Product with contract', async () => {
        await sidebarClick(page, SidebarItem.DATA_PRODUCT);
        await selectDataProduct(page, dataProductForDeleteDisabledTest.data);

        await openContractTab(page);
        await startAddingContract(page);

        await fillContractDetailsForm(
          page,
          DP_CONTRACT_DETAILS.name,
          DP_CONTRACT_DETAILS.description,
          'Approved'
        );

        await saveContract(page);

        await expect(page.getByTestId('contract-title')).toContainText(
          DP_CONTRACT_DETAILS.name
        );
      });

      await test.step('Add asset to Data Product', async () => {
        await addAssetsToDataProduct(
          page,
          dataProductForDeleteDisabledTest.responseData.fullyQualifiedName ??
            '',
          [tableForDeleteDisabledTest]
        );
      });

      await test.step('Navigate to asset and verify delete is disabled for inherited contract', async () => {
        await tableForDeleteDisabledTest.visitEntityPage(page);
        await openContractTab(page);

        await waitForAllLoadersToDisappear(page);

        // Verify the inherited contract is displayed
        await expect(page.getByTestId('contract-title')).toContainText(
          DP_CONTRACT_DETAILS.name
        );

        // Verify the inherited icon is shown
        await expect(
          page.getByTestId('contract-header-container').locator('.inherit-icon')
        ).toBeVisible();

        // Open the contract actions menu
        await page.getByTestId('manage-contract-actions').click();
        await page.getByTestId('contract-action-dropdown').waitFor({
          state: 'visible',
        });

        // Verify delete button is disabled for inherited contract
        const deleteButton = page.getByTestId('delete-contract-button');
        await expect(deleteButton).toBeVisible();

        // The delete button should be disabled for inherited contracts
        await expect(deleteButton).toBeDisabled();
      });
    }
  );

  test(
    'Run Validation - Inherited contract validation uses entity-based validation',
    migratedTo.split(
      BROWSER_TEST,
      'DataContractInheritanceIT#validatingAnAssetThatOnlyInheritsStoresTheResultOnTheAsset'
    ),
    async ({ page }) => {
      test.setTimeout(300000);

      const DP_CONTRACT_DETAILS = {
        name: `dp_run_validation_${uuid()}`,
        description: 'Data Product contract for run validation test',
      };

      await test.step('Create Data Product with contract', async () => {
        await sidebarClick(page, SidebarItem.DATA_PRODUCT);
        await selectDataProduct(page, dataProductForRunValidationTest.data);

        await openContractTab(page);
        await startAddingContract(page);

        await fillContractDetailsForm(
          page,
          DP_CONTRACT_DETAILS.name,
          DP_CONTRACT_DETAILS.description,
          'Approved'
        );

        await saveContract(page);

        await expect(page.getByTestId('contract-title')).toContainText(
          DP_CONTRACT_DETAILS.name
        );
      });

      await test.step('Add asset to Data Product', async () => {
        await addAssetsToDataProduct(
          page,
          dataProductForRunValidationTest.responseData.fullyQualifiedName ?? '',
          [tableForRunValidationTest]
        );
      });

      await test.step('Navigate to asset and run validation on inherited contract', async () => {
        await tableForRunValidationTest.visitEntityPage(page);
        await openContractTab(page);

        await waitForAllLoadersToDisappear(page);

        // Verify the inherited contract is displayed
        await expect(page.getByTestId('contract-title')).toContainText(
          DP_CONTRACT_DETAILS.name
        );

        // Open the contract actions menu
        await page.getByTestId('manage-contract-actions').click();
        await page.getByTestId('contract-action-dropdown').waitFor({
          state: 'visible',
        });

        // Click Run Now - this should trigger entity-based validation for inherited contracts
        const validateResponse = page.waitForResponse((response) => {
          const url = response.url();
          // For inherited contracts, validation should use the entity-based endpoint
          return (
            (url.includes('/api/v1/dataContracts/validate/entity/') ||
              (url.includes('/api/v1/dataContracts/') &&
                url.includes('/validate'))) &&
            response.request().method() === 'POST'
          );
        });

        await page.getByTestId('contract-run-now-button').click();

        const response = await validateResponse;

        // Verify validation request succeeded
        expect(response.status()).toBeLessThan(400);

        // Wait for success toast
        await expect(
          page.getByText(/contract validation.*trigger.*successfully/i)
        ).toBeVisible({ timeout: 10000 });
      });
    }
  );

  test(
    'Remove Asset - Inherited contract no longer shown when asset is removed from Data Product',
    migratedTo.javaIT(
      'DataContractInheritanceIT#removingTheAssetFromTheDataProductDropsTheInheritedContract'
    ),
    async ({ page }) => {
      test.setTimeout(300000);

      const DP_CONTRACT_DETAILS = {
        name: `dp_remove_asset_${uuid()}`,
        description: 'Data Product contract for remove asset test',
      };

      await test.step('Create Data Product with contract', async () => {
        await sidebarClick(page, SidebarItem.DATA_PRODUCT);
        await selectDataProduct(page, dataProductForRemoveAssetTest.data);

        await openContractTab(page);
        await startAddingContract(page);

        await fillContractDetailsForm(
          page,
          DP_CONTRACT_DETAILS.name,
          DP_CONTRACT_DETAILS.description,
          'Approved'
        );

        await saveContract(page);

        await expect(page.getByTestId('contract-title')).toContainText(
          DP_CONTRACT_DETAILS.name
        );
      });

      await test.step('Add asset to Data Product', async () => {
        await addAssetsToDataProduct(
          page,
          dataProductForRemoveAssetTest.responseData.fullyQualifiedName ?? '',
          [tableForRemoveAssetTest]
        );
      });

      await test.step('Verify asset shows inherited contract', async () => {
        // Contract inheritance propagates asynchronously after the /assets/add
        // response returns — the search index and the entity's dataProducts field
        // update on separate event-bus consumers. Reload until the inherited
        // contract surfaces rather than asserting once and burning 300s on a
        // stale first paint (which was cascading the whole shard).
        await expect(async () => {
          await tableForRemoveAssetTest.visitEntityPage(page);
          await openContractTab(page);
          await waitForAllLoadersToDisappear(page);
          await expect(page.getByTestId('contract-title')).toContainText(
            DP_CONTRACT_DETAILS.name,
            { timeout: 5_000 }
          );
        }).toPass({ timeout: 30_000, intervals: [2_000, 3_000, 5_000] });

        // Verify the inherited icon is shown
        await expect(
          page.getByTestId('contract-header-container').locator('.inherit-icon')
        ).toBeVisible();
      });

      await test.step('Remove asset from Data Product', async () => {
        await sidebarClick(page, SidebarItem.DATA_PRODUCT);
        await selectDataProduct(page, dataProductForRemoveAssetTest.data);

        await page.getByTestId('assets').click();
        await waitForAllLoadersToDisappear(page);

        // Select the asset checkbox
        const assetFqn =
          tableForRemoveAssetTest.entityResponseData.fullyQualifiedName;
        await page
          .locator(`[data-testid="table-data-card_${assetFqn}"]`)
          .getByTestId('asset-checkbox')
          .click();

        // Click delete button
        const removeResponse = page.waitForResponse(
          '/api/v1/dataProducts/*/assets/remove'
        );
        await page.getByTestId('delete-all-button').click();
        await removeResponse;
      });

      await test.step('Verify asset no longer shows inherited contract', async () => {
        await tableForRemoveAssetTest.visitEntityPage(page);
        await openContractTab(page);

        await waitForAllLoadersToDisappear(page);

        // Verify no contract is displayed (empty state)
        await expect(page.getByTestId('no-data-placeholder')).toBeVisible();
        await expect(page.getByTestId('add-contract-button')).toBeVisible();
      });
    }
  );

  test(
    'Delete Asset Contract - Falls back to showing inherited contract from Data Product',
    migratedTo.split(
      BROWSER_TEST,
      'DataContractInheritanceIT#deletingTheAssetContractFallsBackToTheInheritedOne'
    ),
    async ({ page }) => {
      test.setTimeout(300000);

      const DP_CONTRACT_DETAILS = {
        name: `dp_delete_fallback_${uuid()}`,
        description: 'Data Product contract for delete fallback test',
        termsOfService:
          'Data Product Terms of Service for delete fallback test.',
      };

      const ASSET_CONTRACT_DETAILS = {
        name: `asset_delete_fallback_${uuid()}`,
        description: 'Asset contract to be deleted for fallback test',
      };

      await test.step('Create Data Product with contract', async () => {
        await sidebarClick(page, SidebarItem.DATA_PRODUCT);
        await selectDataProduct(page, dataProductForDeleteFallbackTest.data);

        await openContractTab(page);
        await startAddingContract(page);

        await fillContractDetailsForm(
          page,
          DP_CONTRACT_DETAILS.name,
          DP_CONTRACT_DETAILS.description,
          'Approved'
        );

        await fillTermsOfServiceForm(page, DP_CONTRACT_DETAILS.termsOfService);

        await saveContract(page);

        await expect(page.getByTestId('contract-title')).toContainText(
          DP_CONTRACT_DETAILS.name
        );
      });

      await test.step('Add asset to Data Product', async () => {
        await addAssetsToDataProduct(
          page,
          dataProductForDeleteFallbackTest.responseData.fullyQualifiedName ??
            '',
          [tableForDeleteFallbackTest]
        );
      });

      await test.step('Create asset own contract', async () => {
        await tableForDeleteFallbackTest.visitEntityPage(page);
        await openContractTab(page);

        await waitForAllLoadersToDisappear(page);

        // Click edit to add asset's own contract
        await page.getByTestId('manage-contract-actions').click();
        await page.getByTestId('contract-action-dropdown').waitFor({
          state: 'visible',
        });
        await page.getByTestId('contract-edit-button').click();

        await expect(page.getByTestId('add-contract-card')).toBeVisible();

        await fillContractDetailsForm(
          page,
          ASSET_CONTRACT_DETAILS.name,
          ASSET_CONTRACT_DETAILS.description
        );

        // First save should be POST (creating new contract for asset)
        const createResponse = page.waitForResponse((response) => {
          return (
            response.url().includes('/api/v1/dataContracts') &&
            response.request().method() === 'POST'
          );
        });

        await page.getByTestId('save-contract-btn').click();
        const response = await createResponse;

        // Verify POST succeeded (201 Created)
        expect(response.status()).toBe(201);

        await waitForAllLoadersToDisappear(page);

        // Verify asset's own contract is displayed
        await expect(page.getByTestId('contract-title')).toContainText(
          ASSET_CONTRACT_DETAILS.name
        );

        // Verify no inherited icon on contract header (asset has its own contract)
        await expect(
          page.getByTestId('contract-header-container').locator('.inherit-icon')
        ).not.toBeVisible();
      });

      await test.step('Delete asset own contract', async () => {
        await page.getByTestId('manage-contract-actions').click();
        await page.getByTestId('contract-action-dropdown').waitFor({
          state: 'visible',
        });

        // Click delete
        const deleteResponse = page.waitForResponse((response) => {
          return (
            response.url().includes('/api/v1/dataContracts/') &&
            response.request().method() === 'DELETE'
          );
        });

        await page.getByTestId('delete-contract-button').click();

        await expect(page.getByTestId('modal-header')).toBeVisible();
        await page.getByTestId('confirm-button').click();

        await deleteResponse;

        await waitForAllLoadersToDisappear(page);
      });

      await test.step('Verify asset now shows inherited contract from Data Product', async () => {
        // Wait for contract to reload after deletion
        await waitForAllLoadersToDisappear(page);

        // Refresh the page to ensure we get the latest contract state
        await page.reload({ waitUntil: 'domcontentloaded' });
        await waitForAllLoadersToDisappear(page);

        // Verify the inherited contract from Data Product is now displayed
        await expect(page.getByTestId('contract-title')).toContainText(
          DP_CONTRACT_DETAILS.name
        );

        // Verify the inherited icon is shown on the contract header
        await expect(
          page.getByTestId('contract-header-container').locator('.inherit-icon')
        ).toBeVisible();

        // Verify Terms of Service from Data Product is shown
        const termsSection = page
          .locator('.contract-card-items')
          .filter({ hasText: 'Terms of Service' });
        await expect(termsSection).toBeVisible();
        await expect(
          page.getByText(DP_CONTRACT_DETAILS.termsOfService)
        ).toBeVisible();
      });
    }
  );
});
