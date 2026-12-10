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
import { migratedTo } from '../../../constant/migration';
import { SidebarItem } from '../../../constant/sidebar';
import { DataProduct } from '../../../support/domain/DataProduct';
import { Domain } from '../../../support/domain/Domain';
import { SubDomain } from '../../../support/domain/SubDomain';
import { TableClass } from '../../../support/entity/TableClass';
import { TopicClass } from '../../../support/entity/TopicClass';
import { test as base } from '../../../support/fixtures/base';
import { PersonaClass } from '../../../support/persona/PersonaClass';
import { UserClass } from '../../../support/user/UserClass';
import { performAdminLogin } from '../../../utils/admin';
import { redirectToHomePage } from '../../../utils/common';
import {
  addAndVerifyWidget,
  setUserDefaultPersona,
  verifyDataProductCountInDataProductWidget,
  verifyDomainCountInDomainWidget,
  verifyWidgetCountOnCurrentPage,
  waitForLandingPageWidget,
} from '../../../utils/customizeLandingPage';
import {
  addAssetsToDataProduct,
  addAssetsToDomain,
  checkAssetsCount,
  selectDataProduct,
  selectDomain,
} from '../../../utils/domain';
import { waitForAllLoadersToDisappear } from '../../../utils/entity';
import {
  waitForDomainAssetCount,
  waitForEntitySearchable,
} from '../../../utils/search';
import { sidebarClick } from '../../../utils/sidebar';

const adminUser = new UserClass();
// A second owner, so the cards have more than one to show.
const coOwner = new UserClass();

const persona = new PersonaClass();
const widgetEntityId = Date.now().toString(36);
const domain = new Domain({
  name: `0000-pw-domain-${widgetEntityId}`,
  displayName: `0000 PW Domain ${widgetEntityId}`,
  description: 'playwright domain description',
  domainType: 'Aggregate',
});
// Named to sort straight after its parent, so leaving it out of the Domains card
// is the card's scope at work rather than the end of its page.
const subDomain = new SubDomain(domain, `0000-pw-domain-${widgetEntityId}-sub`);
const dataProduct = new DataProduct(
  [domain],
  `0000-pw-data-product-${widgetEntityId}`
);
const table = new TableClass();
const topic = new TopicClass();

const test = base.extend<{ page: Page }>({
  page: async ({ browser }, use) => {
    const page = await browser.newPage();
    await adminUser.signIn(page);
    await use(page);
    await page.close();
  },
});

base.beforeAll('Setup pre-requests', async ({ browser }) => {
  const { afterAction, apiContext } = await performAdminLogin(browser);
  await adminUser.create(apiContext);
  await adminUser.setAdminRole(apiContext);
  await coOwner.create(apiContext);
  await persona.create(apiContext, [adminUser.responseData.id]);
  await domain.create(apiContext);
  await subDomain.create(apiContext);
  await dataProduct.create(apiContext);
  await table.create(apiContext);
  await topic.create(apiContext);

  const owners = [
    { id: adminUser.responseData.id, type: 'user' },
    { id: coOwner.responseData.id, type: 'user' },
  ];
  await domain.patch({
    apiContext,
    patchData: [{ op: 'add', path: '/owners', value: owners }],
  });
  const productOwners = await apiContext.patch(
    `/api/v1/dataProducts/${dataProduct.responseData.id}`,
    {
      data: [{ op: 'add', path: '/owners', value: owners }],
      headers: { 'Content-Type': 'application/json-patch+json' },
    }
  );
  expect(productOwners.ok(), await productOwners.text()).toBe(true);
  await afterAction();
});

base.afterAll('Cleanup', async ({ browser }) => {
  const { apiContext, afterAction } = await performAdminLogin(browser);
  await table.delete(apiContext);
  await topic.delete(apiContext);
  await dataProduct.delete(apiContext);
  await domain.delete(apiContext);
  await persona.delete(apiContext);
  await adminUser.delete(apiContext);
  await coOwner.delete(apiContext);

  await afterAction();
});

test.describe.serial('Domain and Data Product Asset Counts', () => {
  test.beforeEach(async ({ page }, testInfo) => {
    await redirectToHomePage(page, false);
    await waitForAllLoadersToDisappear(page).catch(() => undefined);

    if (testInfo.title !== 'Assign Widgets') {
      await waitForEntitySearchable(
        page,
        'domain',
        domain.responseData.name ?? domain.data.name,
        domain.responseData.id ?? ''
      );
      await waitForEntitySearchable(
        page,
        'dataProduct',
        dataProduct.responseData.name ?? dataProduct.data.name,
        dataProduct.responseData.id ?? ''
      );
      await redirectToHomePage(page, false);
      await waitForAllLoadersToDisappear(page).catch(() => undefined);
    }
  });

  test(
    'Assign Widgets',
    migratedTo.browser(
      'src/test/browser/landing-page/CustomizeLandingPage.browser.test.tsx'
    ),
    async ({ page }) => {
      test.slow(true);
      await setUserDefaultPersona(page, persona.responseData.displayName);
      await addAndVerifyWidget(
        page,
        'KnowledgePanel.Domains',
        persona.responseData.name
      );
      await addAndVerifyWidget(
        page,
        'KnowledgePanel.DataProducts',
        persona.responseData.name
      );
    }
  );

  test(
    'Domains card lists top-level domains only, each with every owner',
    migratedTo.browser(
      'src/test/browser/domains/DomainWidgets.browser.test.tsx'
    ),
    async ({ page }) => {
      const widget = await waitForLandingPageWidget(
        page,
        'KnowledgePanel.Domains'
      );
      const row = widget.getByTestId(`domain-card-${domain.responseData.id}`);

      await expect(row).toBeVisible();
      // The Domains page lists sub-domains under their parent, never beside it.
      await expect(
        widget.getByTestId(`domain-card-${subDomain.responseData.id}`)
      ).toHaveCount(0);
      await expect(
        row.getByTestId('domain-owners').getByTestId('avatar-group-item')
      ).toHaveCount(2);
    }
  );

  test(
    'Data Products card shows every owner of a product',
    migratedTo.browser(
      'src/test/browser/domains/DomainWidgets.browser.test.tsx'
    ),
    async ({ page }) => {
      const widget = await waitForLandingPageWidget(
        page,
        'KnowledgePanel.DataProducts'
      );
      const row = widget.getByTestId(
        `data-product-card-${dataProduct.responseData.id}`
      );

      await expect(row).toBeVisible();
      await expect(
        row.getByTestId('data-product-owner').getByTestId('avatar-group-item')
      ).toHaveCount(2);
    }
  );

  test(
    'Verify Widgets are having 0 count initially',
    migratedTo.browser(
      'src/test/browser/domains/DomainWidgets.browser.test.tsx'
    ),
    async ({ page }) => {
      test.slow();
      await redirectToHomePage(page, false);
      await waitForAllLoadersToDisappear(page).catch(() => undefined);

      await verifyWidgetCountOnCurrentPage(
        page,
        'KnowledgePanel.Domains',
        `[data-testid="domain-card-${
          domain.responseData.id ?? ''
        }"] [data-testid="domain-asset-count"]`,
        0
      );
      await verifyWidgetCountOnCurrentPage(
        page,
        'KnowledgePanel.DataProducts',
        `[data-testid="data-product-card-${
          dataProduct.responseData.id ?? ''
        }"] [data-testid="data-product-asset-count"]`,
        0
      );
    }
  );

  test(
    'Domain asset count should update when assets are added',
    migratedTo.split(
      'src/test/browser/domains/DomainWidgets.browser.test.tsx',
      'DomainSearchAssetsIT#theAssetCountsFollowAssetsAddedAndRemoved'
    ),
    async ({ page }) => {
      test.slow();
      await redirectToHomePage(page);
      await waitForAllLoadersToDisappear(page);
      await sidebarClick(page, SidebarItem.DOMAIN);

      await addAssetsToDomain(page, domain, [table, topic]);
      await checkAssetsCount(page, 2);

      await redirectToHomePage(page);
      await verifyDomainCountInDomainWidget(
        page,
        domain.responseData.id ?? '',
        2
      );
    }
  );

  test(
    'Data Product asset count should update when assets are added',
    migratedTo.split(
      'src/test/browser/domains/DomainWidgets.browser.test.tsx',
      'DomainSearchAssetsIT#theAssetCountsFollowAssetsAddedAndRemoved'
    ),
    async ({ page }) => {
      test.slow(true);
      await redirectToHomePage(page);
      await waitForAllLoadersToDisappear(page);
      await sidebarClick(page, SidebarItem.DATA_PRODUCT);
      await selectDataProduct(page, dataProduct.data);

      await addAssetsToDataProduct(
        page,
        dataProduct.responseData.fullyQualifiedName ?? '',
        [table, topic]
      );

      await redirectToHomePage(page);
      await verifyDataProductCountInDataProductWidget(
        page,
        dataProduct.responseData.id ?? '',
        2
      );
    }
  );

  test(
    'Domain asset count should update when assets are removed',
    migratedTo.split(
      'src/test/browser/domains/DomainWidgets.browser.test.tsx',
      'DomainSearchAssetsIT#theAssetCountsFollowAssetsAddedAndRemoved'
    ),
    async ({ page }) => {
      test.slow();
      await redirectToHomePage(page);
      await waitForAllLoadersToDisappear(page);
      await sidebarClick(page, SidebarItem.DOMAIN);
      await selectDomain(page, domain.data);

      await page.getByTestId('assets').click();
      await checkAssetsCount(page, 2);

      const topicName = topic.entityResponseData.name;
      const topicFqn = topic.entityResponseData.fullyQualifiedName;
      // Narrow the list to just the topic before .check() — the asset
      // card body streams tags/owners/counts after the initial render,
      // and the sibling table's card re-renders shift the topic card's
      // Y-position for the full test timeout. Narrowing to one card
      // eliminates the neighbor and lets the layout settle. Tab wraps
      // `q=*<value>*`, so match the name anywhere in the URL.
      const narrowRes = page.waitForResponse(
        (response) =>
          response.url().includes('/api/v1/search/query') &&
          response.url().includes(topicName)
      );
      await page.getByTestId('searchbar').fill(topicName);
      await narrowRes;
      await waitForAllLoadersToDisappear(page);

      await page
        .locator(`[data-testid="table-data-card_${topicFqn}"]`)
        .getByTestId('asset-checkbox')
        .click();
      // Clear so delete-all's post-flow sees the domain-wide state, not
      // a filtered subset (delete-all acts on selectedItems, but the
      // dry-run modal preview shows the visible list).
      await page.getByTestId('searchbar').clear();
      await waitForAllLoadersToDisappear(page);

      const dryRunRes = page.waitForResponse(
        (r) =>
          r.url().includes('/assets/remove') &&
          r.request().postDataJSON()?.dryRun === true
      );
      await page.getByTestId('delete-all-button').click();
      await dryRunRes;

      const removeRes = page.waitForResponse(
        (r) =>
          r.url().includes('/assets/remove') &&
          !r.request().postDataJSON()?.dryRun
      );
      await page
        .getByTestId('domain-dry-run-modal')
        .getByTestId('save-button')
        .click();
      await removeRes;

      // The remove mutation returns before Elasticsearch is refreshed, and both
      // the assets-tab badge and the landing-page widget read the count exactly
      // once per page load. Wait for the search index to reflect the removal
      // before reloading so those single-shot reads snapshot the updated count.
      await waitForDomainAssetCount(
        page,
        domain.responseData.fullyQualifiedName ?? domain.data.name,
        1
      );

      await page.reload();
      await checkAssetsCount(page, 1);

      await redirectToHomePage(page);
      await verifyDomainCountInDomainWidget(
        page,
        domain.responseData.id ?? '',
        1
      );
    }
  );

  test(
    'Data Product asset count should update when assets are removed',
    migratedTo.split(
      'src/test/browser/domains/DomainWidgets.browser.test.tsx',
      'DomainSearchAssetsIT#theAssetCountsFollowAssetsAddedAndRemoved'
    ),
    async ({ page }) => {
      test.slow();
      await redirectToHomePage(page);
      await waitForAllLoadersToDisappear(page);
      await sidebarClick(page, SidebarItem.DATA_PRODUCT);
      await selectDataProduct(page, dataProduct.data);
      await waitForAllLoadersToDisappear(page);

      const dataProductAssetsResponse = page.waitForResponse(
        (response) =>
          response.url().includes('/api/v1/dataProducts/name/') &&
          response.url().includes('fields=domains%2Cassets') &&
          response.request().method() === 'GET'
      );
      await page.getByTestId('assets').click();
      await dataProductAssetsResponse;

      // Remove every asset currently attached to the data product. The card
      // list paints asynchronously after the assets response resolves, and
      // all() does not auto-wait — so wait for at least one card to render
      // before enumerating, otherwise the loop reads 0 and removes nothing.
      await waitForAllLoadersToDisappear(page);
      const assetCard = page.locator('[data-testid^="table-data-card_"]');
      await expect(assetCard).not.toHaveCount(0);

      for (const card of await assetCard.all()) {
        await card.getByTestId('asset-checkbox').click();
      }

      const removeRes = page.waitForResponse('**/assets/remove');
      await page.getByTestId('delete-all-button').click();
      await removeRes;

      await page.reload();
      await waitForAllLoadersToDisappear(page);
      await checkAssetsCount(page, 0);

      await redirectToHomePage(page);
      await verifyDataProductCountInDataProductWidget(
        page,
        dataProduct.responseData.id ?? '',
        0
      );
    }
  );
});
