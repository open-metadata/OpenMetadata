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

import { Page } from '@playwright/test';
import { migratedTo } from '../../constant/migration';
import { DataProduct } from '../../support/domain/DataProduct';
import { Domain } from '../../support/domain/Domain';
import { TableClass } from '../../support/entity/TableClass';
import { expect, test as base } from '../../support/fixtures/base';
import { performAdminLogin } from '../../utils/admin';
import { getApiContext } from '../../utils/common';
import {
  addAssetToDomainViaApi,
  checkAssetsCount,
  waitForDomainAssetsRemoveCommit,
  waitForDomainAssetsRemoveDryRun,
} from '../../utils/domain';
import { waitForAllLoadersToDisappear } from '../../utils/entity';

const test = base.extend<{
  page: Page;
}>({
  page: async ({ browser }, use) => {
    const { page, afterAction } = await performAdminLogin(browser, {
      navigate: true,
    });
    await use(page);
    await afterAction();
  },
});

test.describe('Domain asset dryRun — remove confirmation', () => {
  const navigateToDomainAssets = async (page: Page, domain: Domain) => {
    // Navigate to domain directly by URL. Going through the sidebar +
    // search-backed listing is flaky: the just-created domain can be missing
    // from the eventually-consistent search index when the row is clicked.
    const domainFqn =
      domain.responseData.fullyQualifiedName ?? domain.responseData.name;
    await page.goto(`/domain/${encodeURIComponent(domainFqn)}`);
    await waitForAllLoadersToDisappear(page);
    await page.getByTestId('assets').click();
    await waitForAllLoadersToDisappear(page);
  };

  const selectAssetCardCheckbox = async (page: Page, table: TableClass) => {
    const name = table.entityResponseData.name ?? '';
    const fqn = table.entityResponseData.fullyQualifiedName ?? '';

    // Narrow the list to this one card first — under SharedInfra the
    // domain asset tab lists every table on the shard, and toggling a
    // checkbox reflows enough that a subsequent target scrolls under
    // the pointer and .check() retries out. The tab wraps the search
    // into `*<value>*`, so match the name anywhere in the URL. Between
    // consecutive selectAssetCardCheckbox calls, the next fill overwrites
    // — no inter-call clear needed.
    const searchRes = page.waitForResponse(
      (response) =>
        response.url().includes('/api/v1/search/query') &&
        response.url().includes(name)
    );
    await page.getByTestId('searchbar').fill(name);
    await searchRes;
    // Loader wait before check defeats the reflow race between response
    // arrival and React swapping the list to a single card.
    await waitForAllLoadersToDisappear(page);

    await page
      .locator(`[data-testid="table-data-card_${fqn}"]`)
      .getByTestId('asset-checkbox')
      .click();
  };

  test(
    'single-asset remove with linked data product shows preview and commits on Remove Anyway',
    migratedTo.split(
      'src/test/browser/domains/DomainAssetsDryRun.browser.test.tsx',
      'DomainBulkAssetsDryRunIT#test_dryRunRemove_includesDataProductWarning'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const domain = new Domain();
      const table = new TableClass();
      const dataProduct = new DataProduct([domain]);

      try {
        await Promise.all([
          domain.create(apiContext),
          table.create(apiContext),
        ]);
        await addAssetToDomainViaApi(apiContext, domain, {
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

        await navigateToDomainAssets(page, domain);
        await selectAssetCardCheckbox(page, table);

        const dryRunPromise = waitForDomainAssetsRemoveDryRun(page);
        await page.getByTestId('delete-all-button').click();
        const dryRunResponse = await dryRunPromise;
        const dryRunBody = JSON.parse(
          dryRunResponse.request().postData() ?? '{}'
        );

        expect(dryRunBody.dryRun).toBe(true);

        const warningModal = page.getByTestId('domain-dry-run-modal');

        await expect(warningModal).toBeVisible();

        const warnings = warningModal.getByTestId('remove-dry-run-warnings');

        await expect(warnings).toContainText(
          'data product relationships will also be removed'
        );
        await expect(warnings).toContainText(
          dataProduct.responseData.fullyQualifiedName ?? ''
        );

        const commitPromise = waitForDomainAssetsRemoveCommit(page);
        await warningModal.getByTestId('save-button').click();
        const commitResponse = await commitPromise;
        const commitBody = JSON.parse(
          commitResponse.request().postData() ?? '{}'
        );

        expect(commitBody.dryRun).not.toBe(true);
        await expect(warningModal).not.toBeVisible();

        await page.reload({ waitUntil: 'domcontentloaded' });
        await waitForAllLoadersToDisappear(page);
        await checkAssetsCount(page, 0);
      } finally {
        await dataProduct.delete(apiContext);
        await table.delete(apiContext);
        await domain.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'cancel on remove warning modal keeps the asset in the domain',
    migratedTo.split(
      'src/test/browser/domains/DomainAssetsDryRun.browser.test.tsx',
      'DomainBulkAssetsDryRunIT#test_dryRunRemove_returnsImpactWithoutWriting'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const domain = new Domain();
      const table = new TableClass();
      const dataProduct = new DataProduct([domain]);

      try {
        await Promise.all([
          domain.create(apiContext),
          table.create(apiContext),
        ]);
        await addAssetToDomainViaApi(apiContext, domain, {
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

        await navigateToDomainAssets(page, domain);
        await selectAssetCardCheckbox(page, table);

        const dryRunPromise = waitForDomainAssetsRemoveDryRun(page);
        const commitOnCancel = page
          .waitForRequest(
            (req) => {
              if (
                req.method() !== 'PUT' ||
                !/\/api\/v1\/domains\/[^/]+\/assets\/remove$/.test(req.url())
              ) {
                return false;
              }
              const body = JSON.parse(req.postData() ?? '{}');

              return body.dryRun !== true;
            },
            { timeout: 2000 }
          )
          .catch(() => null);

        await page.getByTestId('delete-all-button').click();
        await dryRunPromise;

        const warningModal = page.getByTestId('domain-dry-run-modal');

        await expect(warningModal).toBeVisible();
        await warningModal.getByTestId('cancel').click();
        await expect(warningModal).not.toBeVisible();

        expect(await commitOnCancel).toBeNull();

        await page.reload({ waitUntil: 'domcontentloaded' });
        await waitForAllLoadersToDisappear(page);
        await checkAssetsCount(page, 1);
      } finally {
        await dataProduct.delete(apiContext);
        await table.delete(apiContext);
        await domain.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'bulk remove with linked data product shows preview and commits on Remove Anyway',
    migratedTo.split(
      'src/test/browser/domains/DomainAssetsDryRun.browser.test.tsx',
      'DomainBulkAssetsDryRunIT#test_dryRunRemove_includesDataProductWarning'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const domain = new Domain();
      const tableA = new TableClass();
      const tableB = new TableClass();
      const dataProduct = new DataProduct([domain]);

      try {
        await Promise.all([
          domain.create(apiContext),
          tableA.create(apiContext),
          tableB.create(apiContext),
        ]);
        await Promise.all([
          addAssetToDomainViaApi(apiContext, domain, {
            id: tableA.entityResponseData.id ?? '',
            type: 'table',
          }),
          addAssetToDomainViaApi(apiContext, domain, {
            id: tableB.entityResponseData.id ?? '',
            type: 'table',
          }),
        ]);
        await dataProduct.create(apiContext);
        await dataProduct.addAssets(apiContext, [
          {
            id: tableA.entityResponseData.id ?? '',
            type: 'table',
          },
        ]);

        await navigateToDomainAssets(page, domain);
        await selectAssetCardCheckbox(page, tableA);
        await selectAssetCardCheckbox(page, tableB);

        const dryRunPromise = waitForDomainAssetsRemoveDryRun(page);
        await page.getByTestId('delete-all-button').click();
        await dryRunPromise;

        const warningModal = page.getByTestId('domain-dry-run-modal');
        const warnings = warningModal.getByTestId('remove-dry-run-warnings');

        await expect(warnings).toContainText(
          'data product relationships will also be removed'
        );
        await expect(warnings).toContainText(
          dataProduct.responseData.fullyQualifiedName ?? ''
        );

        const commitPromise = waitForDomainAssetsRemoveCommit(page);
        await warningModal.getByTestId('save-button').click();
        await commitPromise;

        await page.reload({ waitUntil: 'domcontentloaded' });
        await waitForAllLoadersToDisappear(page);
        await checkAssetsCount(page, 0);
      } finally {
        await dataProduct.delete(apiContext);
        await tableA.delete(apiContext);
        await tableB.delete(apiContext);
        await domain.delete(apiContext);
        await afterAction();
      }
    }
  );
});
