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
import { test as base } from '../../support/fixtures/isolatedUser';
import {
  getApiContext,
  getDescriptionBox,
  getWorkerAdminAPIContext,
  redirectToHomePage,
} from '../../utils/common';
import {
  addAssetToDomainViaApi,
  checkAssetsCount,
  selectDomain,
  waitForDomainAssetsAddCommit,
  waitForDomainAssetsAddDryRun,
} from '../../utils/domain';
import { waitForAllLoadersToDisappear } from '../../utils/entity';
import { sidebarClick } from '../../utils/sidebar';
const test = base.extend<{
  page: Page;
}>({
  page: async ({ browser, isolatedUser }, setPage) => {
    // These cases cover classic domain layouts without changing the shared
    // admin's saved app mode or depending on its cached AI routes.
    const apiContext = await getWorkerAdminAPIContext();
    const preference = await apiContext.put(
      `/api/v1/users/${isolatedUser.responseData.id}/preferences/appMode`,
      { data: { type: 'appMode', config: { value: 'classic' } } }
    );
    expect(preference.ok()).toBeTruthy();
    const page = await browser.newPage();
    try {
      await isolatedUser.signIn(page);
      await setPage(page);
    } finally {
      await page.close();
    }
  },
});

test.use({ isolatedUserOptions: { isAdmin: true } });

test.describe('Domains', () => {
  test.beforeEach('Visit home page', async ({ page }) => {
    await redirectToHomePage(page);
  });

  test(
    'AddDomainForm description preserves typed whitespace',
    migratedTo.browser(
      'src/test/browser/domains/AddDomainForm.browser.test.tsx'
    ),
    async ({ page }) => {
      await sidebarClick(page, SidebarItem.DOMAIN);
      await waitForAllLoadersToDisappear(page);

      await page.getByTestId('add-domain').click();
      await page.getByTestId('add-domain-form').waitFor();

      const description = getDescriptionBox(page);
      const typed = 'hello world ';

      await description.click();
      await description.pressSequentially(typed);

      // eslint-disable-next-line playwright/prefer-web-first-assertions
      expect(await description.textContent()).toBe(typed);
    }
  );

  test('Verify clicking All Domains sets active domain to default value', async ({
    page,
  }) => {
    const { afterAction, apiContext } = await getApiContext(page);
    const domain = new Domain();
    try {
      await domain.create(apiContext);
      await page.reload();
      await sidebarClick(page, SidebarItem.DOMAIN);
      await selectDomain(page, domain.data);

      await page.reload();
      await page.getByTestId('domain-dropdown').click();
      await page
        .getByTestId('domain-dropdown-search')
        .waitFor({ state: 'visible' });
      await page.getByTestId('tree-node-All Domains').click();

      // Picking "All Domains" clears the active scope back to the default,
      // which the navbar trigger reflects as the "All Domains" label.
      await expect(page.getByTestId('domain-dropdown')).toContainText(
        'All Domains'
      );
    } finally {
      await domain.delete(apiContext);
      await afterAction();
    }
  });
});

test.describe('Domain asset dryRun — add confirmation', () => {
  const openDomainAssetsAddModal = async (page: Page, domain: Domain) => {
    await redirectToHomePage(page);
    await sidebarClick(page, SidebarItem.DOMAIN);
    await selectDomain(page, domain.data);
    await page.getByTestId('assets').click();
    await waitForAllLoadersToDisappear(page);

    await page.getByTestId('domain-details-add-button').click();
    const assetRes = page.waitForResponse(
      '/api/v1/search/query?q=&index=all&*'
    );
    await page.getByRole('menuitem', { name: 'Assets', exact: true }).click();
    await assetRes;
  };

  const pickAssetInModal = async (page: Page, table: TableClass) => {
    const name = table.entityResponseData.name ?? '';
    const fqn = table.entityResponseData.fullyQualifiedName ?? '';
    const searchRes = page.waitForResponse(
      `/api/v1/search/query?q=${encodeURIComponent(
        name
      )}&index=all&from=0&size=25&*`
    );
    await page
      .getByTestId('asset-selection-modal')
      .getByTestId('searchbar')
      .fill(name);
    await searchRes;
    await page
      .locator(`[data-testid="table-data-card_${fqn}"]`)
      .getByTestId('asset-checkbox')
      .click();
  };

  test(
    'shows preview modal on cross-domain move and commits on Move Anyway',
    migratedTo.split(
      'src/test/browser/domains/DomainAssetsDryRun.browser.test.tsx',
      'DomainBulkAssetsDryRunIT#test_dryRunAdd_returnsImpactWithoutWriting'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const domainA = new Domain();
      const domainB = new Domain();
      const table = new TableClass();

      try {
        await Promise.all([
          domainA.create(apiContext),
          domainB.create(apiContext),
          table.create(apiContext),
        ]);
        await addAssetToDomainViaApi(apiContext, domainA, {
          id: table.entityResponseData.id ?? '',
          type: 'table',
        });

        await openDomainAssetsAddModal(page, domainB);
        await pickAssetInModal(page, table);

        const dryRunPromise = waitForDomainAssetsAddDryRun(page);
        await page.getByTestId('save-btn').click();
        const dryRunResponse = await dryRunPromise;

        const dryRunBody = JSON.parse(
          dryRunResponse.request().postData() ?? '{}'
        );

        expect(dryRunBody.dryRun).toBe(true);

        const warningModal = page.getByTestId('domain-dry-run-modal');

        await expect(warningModal).toBeVisible();

        const warnings = warningModal.getByTestId('add-dry-run-warnings');

        await expect(warnings).toContainText('will be moved from');
        await expect(warnings).toContainText(
          domainA.data.fullyQualifiedName ?? ''
        );

        const commitPromise = waitForDomainAssetsAddCommit(page);
        await warningModal.getByTestId('save-button').click();
        const commitResponse = await commitPromise;
        const commitBody = JSON.parse(
          commitResponse.request().postData() ?? '{}'
        );

        expect(commitBody.dryRun).not.toBe(true);

        await expect(warningModal).not.toBeVisible();

        await page.reload();
        await waitForAllLoadersToDisappear(page);
        await checkAssetsCount(page, 1);
      } finally {
        await table.delete(apiContext);
        await domainA.delete(apiContext);
        await domainB.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'cancel on preview modal aborts the move',
    migratedTo.split(
      'src/test/browser/domains/DomainAssetsDryRun.browser.test.tsx',
      'DomainBulkAssetsDryRunIT#test_dryRunAdd_returnsImpactWithoutWriting'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const domainA = new Domain();
      const domainB = new Domain();
      const table = new TableClass();

      try {
        await Promise.all([
          domainA.create(apiContext),
          domainB.create(apiContext),
          table.create(apiContext),
        ]);
        await addAssetToDomainViaApi(apiContext, domainA, {
          id: table.entityResponseData.id ?? '',
          type: 'table',
        });

        await openDomainAssetsAddModal(page, domainB);
        await pickAssetInModal(page, table);

        const dryRunPromise = waitForDomainAssetsAddDryRun(page);
        const commitOnCancel = page
          .waitForRequest(
            (req) => {
              if (
                req.method() !== 'PUT' ||
                !/\/api\/v1\/domains\/[^/]+\/assets\/add$/.test(req.url())
              ) {
                return false;
              }
              const body = JSON.parse(req.postData() ?? '{}');

              return body.dryRun !== true;
            },
            { timeout: 2000 }
          )
          .catch(() => null);

        await page.getByTestId('save-btn').click();
        await dryRunPromise;

        const warningModal = page.getByTestId('domain-dry-run-modal');

        await expect(warningModal).toBeVisible();
        await warningModal.getByTestId('cancel').click();
        await expect(warningModal).not.toBeVisible();

        expect(await commitOnCancel).toBeNull();

        await page.reload();
        await waitForAllLoadersToDisappear(page);
        await checkAssetsCount(page, 0);
      } finally {
        await table.delete(apiContext);
        await domainA.delete(apiContext);
        await domainB.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'preview names affected data products when moving across domains',
    migratedTo.split(
      'src/test/browser/domains/DomainAssetsDryRun.browser.test.tsx',
      'DomainBulkAssetsDryRunIT#test_dryRunAdd_includesDataProductWarning'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const domainA = new Domain();
      const domainB = new Domain();
      const table = new TableClass();
      const dataProduct = new DataProduct([domainA]);

      try {
        await Promise.all([
          domainA.create(apiContext),
          domainB.create(apiContext),
          table.create(apiContext),
        ]);
        await addAssetToDomainViaApi(apiContext, domainA, {
          id: table.entityResponseData.id ?? '',
          type: 'table',
        });
        await dataProduct.create(apiContext);
        await dataProduct.addAssets(apiContext, [
          {
            id: table.entityResponseData.id ?? '',
            type: 'table',
          },
        ]);

        await openDomainAssetsAddModal(page, domainB);
        await pickAssetInModal(page, table);

        const dryRunPromise = waitForDomainAssetsAddDryRun(page);
        await page.getByTestId('save-btn').click();
        await dryRunPromise;

        const warningModal = page.getByTestId('domain-dry-run-modal');
        const warnings = warningModal.getByTestId('add-dry-run-warnings');

        await expect(warnings).toContainText(
          'data product relationships will be removed'
        );
        await expect(warnings).toContainText(
          dataProduct.responseData.fullyQualifiedName ?? ''
        );

        const commitPromise = waitForDomainAssetsAddCommit(page);
        await warningModal.getByTestId('save-button').click();
        await commitPromise;
      } finally {
        await dataProduct.delete(apiContext);
        await table.delete(apiContext);
        await domainA.delete(apiContext);
        await domainB.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'first-time add (no current domain) commits without showing the warning modal',
    migratedTo.split(
      'src/test/browser/domains/DomainAssetsDryRun.browser.test.tsx',
      'DomainBulkAssetsDryRunIT#test_dryRunAdd_firstTimeAdd_doesNotFlagSideEffects'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const domain = new Domain();
      const table = new TableClass();

      try {
        await Promise.all([
          domain.create(apiContext),
          table.create(apiContext),
        ]);

        await openDomainAssetsAddModal(page, domain);
        await pickAssetInModal(page, table);

        const dryRunPromise = waitForDomainAssetsAddDryRun(page);
        const commitPromise = waitForDomainAssetsAddCommit(page);
        await page.getByTestId('save-btn').click();

        const dryRunResponse = await dryRunPromise;
        const dryRunBody = JSON.parse(
          dryRunResponse.request().postData() ?? '{}'
        );

        expect(dryRunBody.dryRun).toBe(true);

        const commitResponse = await commitPromise;
        const commitBody = JSON.parse(
          commitResponse.request().postData() ?? '{}'
        );

        expect(commitBody.dryRun).not.toBe(true);

        const warningModal = page.getByTestId('domain-dry-run-modal');

        await expect(warningModal).not.toBeVisible();

        await page.reload();
        await waitForAllLoadersToDisappear(page);
        await checkAssetsCount(page, 1);
      } finally {
        await table.delete(apiContext);
        await domain.delete(apiContext);
        await afterAction();
      }
    }
  );
});
