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
import { get } from 'lodash';
import { migratedTo } from '../../constant/migration';
import { SidebarItem } from '../../constant/sidebar';
import { DataProduct } from '../../support/domain/DataProduct';
import { Domain } from '../../support/domain/Domain';
import { SubDomain } from '../../support/domain/SubDomain';
import {
  EntityTypeEndpoint,
  ENTITY_PATH,
} from '../../support/entity/Entity.interface';
import { EntityDataClass } from '../../support/entity/EntityDataClass';
import { TableClass } from '../../support/entity/TableClass';
import { test as base } from '../../support/fixtures/isolatedUser';
import { Glossary } from '../../support/glossary/Glossary';
import { GlossaryTerm } from '../../support/glossary/GlossaryTerm';
import { ClassificationClass } from '../../support/tag/ClassificationClass';
import { TagClass } from '../../support/tag/TagClass';
import { UserClass } from '../../support/user/UserClass';
import { performAdminLogin } from '../../utils/admin';
import {
  getApiContext,
  getDescriptionBox,
  getWorkerAdminAPIContext,
  redirectToHomePage,
  uuid,
} from '../../utils/common';
import { getCustomPropertyEditButton } from '../../utils/customProperty';
import {
  addAssetsToDataProduct,
  addAssetsToDomain,
  addAssetToDomainViaApi,
  addTagsAndGlossaryToDomain,
  checkAssetsCount,
  createDataProduct,
  createDomain,
  createSubDomain,
  fillDomainForm,
  removeAssetsFromDataProduct,
  renameDomain,
  selectDataProduct,
  selectDomain,
  setupAssetsForDomain,
  verifyDomain,
  verifyDomainOnAssetPages,
  waitForDomainAssetsAddCommit,
  waitForDomainAssetsAddDryRun,
} from '../../utils/domain';
import { assignDomainOnlyAccess } from '../../utils/domainIsolationUtils';
import {
  createAnnouncement,
  deleteAnnouncement,
  editAnnouncement,
  followEntity,
  unFollowEntity,
  validateFollowedEntityToWidget,
  waitForAllLoadersToDisappear,
} from '../../utils/entity';
import { expectBreadcrumbToContainAncestor } from '../../utils/headerBreadcrumbUtils';
import { sidebarClick } from '../../utils/sidebar';
import { selectTagInTagSuggestion } from '../../utils/tag';
import { performUserLogin } from '../../utils/user';
let user: UserClass;
let domain: Domain;
let classification: ClassificationClass;
let tag: TagClass;
let glossary: Glossary;
let glossaryTerm: GlossaryTerm;

const test = base.extend<{
  page: Page;
  userPage: Page;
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
  userPage: async ({ browser }, setPage) => {
    const page = await browser.newPage();
    await user.signIn(page);
    await setPage(page);
    await page.close();
  },
});

test.use({ isolatedUserOptions: { isAdmin: true } });

test.describe('Domains', () => {
  test.beforeAll('Setup pre-requests', async ({ browser }) => {
    test.setTimeout(test.info().timeout * 3);

    user = new UserClass();
    domain = new Domain();
    classification = new ClassificationClass({
      mutuallyExclusive: true,
    });
    tag = new TagClass({ classification: classification.data.name });
    glossary = new Glossary();
    glossaryTerm = new GlossaryTerm(glossary);

    const { apiContext, afterAction } = await performAdminLogin(browser);
    await user.create(apiContext);
    await classification.create(apiContext);
    await tag.create(apiContext);
    await glossary.create(apiContext);
    await glossaryTerm.create(apiContext);
    await domain.create(apiContext);

    await domain.patch({
      apiContext,
      patchData: [
        {
          op: 'add',
          path: '/owners/0',
          value: {
            id: user.responseData.id,
            type: 'user',
          },
        },
      ],
    });

    await afterAction();
  });

  test.afterAll('Cleanup', async ({ browser }) => {
    test.setTimeout(test.info().timeout * 3);

    const { apiContext, afterAction } = await performAdminLogin(browser);
    await domain.delete(apiContext);
    await user.delete(apiContext);
    await tag.delete(apiContext);
    await classification.delete(apiContext);
    await glossaryTerm.delete(apiContext);
    await glossary.delete(apiContext);
    await afterAction();
  });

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

  test('Create domains and add assets', async ({ page }) => {
    const { assets, assetCleanup } = await setupAssetsForDomain(page);
    const domain = new Domain();
    const { apiContext, afterAction } = await getApiContext(page);

    try {
      await test.step('Create domain', async () => {
        await sidebarClick(page, SidebarItem.DOMAIN);

        // Wait for loaders to disappear and verify page is ready
        await waitForAllLoadersToDisappear(page);
        await expect(page.getByTestId('add-domain')).toBeVisible();

        await createDomain(page, domain.data, false);
        await verifyDomain(page, domain.data);
      });

      await test.step('Add assets to domain', async () => {
        const assetsTab = page.getByTestId('assets');
        await expect(assetsTab).toBeVisible();
        await assetsTab.click();
        await addAssetsToDomain(page, domain, assets, false);
      });

      await test.step('Delete domain using delete modal', async () => {
        const manageButton = page.getByTestId('manage-button');
        await expect(manageButton).toBeVisible();
        await manageButton.click();

        const deleteButton = page.getByTestId('delete-button-title');
        await expect(deleteButton).toBeVisible();
        await deleteButton.click();

        // Verify delete modal is visible
        await expect(page.getByTestId('delete-modal')).toBeVisible();

        const deleteRes = page.waitForResponse('/api/v1/domains/*');
        const confirmButton = page.getByTestId('confirm-button');
        await expect(confirmButton).toBeVisible();
        await expect(confirmButton).toBeEnabled();
        await confirmButton.click();

        await deleteRes;

        // Verify UI shows deletion success
        await expect(
          page.getByText(`"${domain.data.displayName}" deleted`)
        ).toBeVisible();
      });
    } finally {
      await domain.delete(apiContext);
      await assetCleanup();
      await afterAction();
    }
  });

  test('Create DataProducts and add remove assets', async ({ page }) => {
    test.slow(true);

    const { afterAction, apiContext } = await getApiContext(page);
    const { assets, assetCleanup } = await setupAssetsForDomain(page);
    const domain = new Domain();
    const dataProduct1 = new DataProduct([domain]);
    const dataProduct2 = new DataProduct([domain]);
    try {
      await domain.create(apiContext);
      await page.reload();

      await test.step('Add assets to domain', async () => {
        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.DOMAIN);
        await addAssetsToDomain(page, domain, assets);
      });

      await test.step('Opening an asset from its card shows the full breadcrumb', async () => {
        // Regression: navigating via the asset card used to pass a truncated
        // breadcrumb in route state, so the asset page dropped the schema and
        // the asset name (only service / database showed). The crumb must match
        // a direct visit: service > database > schema > table.
        const table = assets[0] as TableClass;
        const tableFqn = table.entityResponseData.fullyQualifiedName ?? '';
        // The breadcrumb current crumb renders the entity name, not displayName.
        const tableName = table.entityResponseData.name ?? '';

        const tableRes = page.waitForResponse(
          `/api/v1/tables/name/${encodeURIComponent(tableFqn)}?**`
        );
        await page
          .locator(`[data-testid="table-data-card_${tableFqn}"]`)
          .getByTestId('entity-link')
          .click();
        await tableRes;
        await waitForAllLoadersToDisappear(page);

        // The trail auto-collapses: the schema ancestor sits in the overflow
        // menu while the current crumb (aria-current) stays inline. Both were
        // dropped before the fix.
        await expectBreadcrumbToContainAncestor(page, table.schema.name);
        await expect(
          page.getByTestId('breadcrumb').locator('[aria-current="page"]')
        ).toContainText(tableName);

        // Return to the domain page so the next step can create data products.
        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.DOMAIN);
        await selectDomain(page, domain.data);
      });

      await test.step('Create DataProducts', async () => {
        await createDataProduct(page, dataProduct1.data);
        await waitForAllLoadersToDisappear(page);

        // Verify first data product card is visible
        await expect(
          page.getByTestId(
            `table-data-card_${dataProduct1.data.fullyQualifiedName}`
          )
        ).toBeVisible();

        await createDataProduct(page, dataProduct2.data);
      });

      await test.step('Follow & Un-follow DataProducts', async () => {
        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.DATA_PRODUCT);
        await selectDataProduct(page, dataProduct1.data);
        await followEntity(page, EntityTypeEndpoint.DATA_PRODUCT);

        await validateFollowedEntityToWidget(
          page,
          dataProduct1.data.displayName,
          true
        );

        await sidebarClick(page, SidebarItem.DATA_PRODUCT);
        await selectDataProduct(page, dataProduct1.data);
        await unFollowEntity(page, EntityTypeEndpoint.DATA_PRODUCT);
        await validateFollowedEntityToWidget(
          page,
          dataProduct1.data.displayName,
          false
        );
      });

      await test.step('Verify empty assets message and Add Asset button', async () => {
        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.DATA_PRODUCT);
        await selectDataProduct(page, dataProduct1.data);
        await waitForAllLoadersToDisappear(page);

        const assetsTab = page.getByTestId('assets').getByText('Assets');
        await expect(assetsTab).toBeVisible();
        await assetsTab.click();
        await waitForAllLoadersToDisappear(page);

        // Verify empty state message
        await expect(page.getByTestId('empty-placeholder')).toBeVisible();

        // `CreatePlaceholder` applies the action's `data-assets-add-button` as the
        // button's DOM id, so this CTA has no testid to select it by.
        const addButton = page.locator('#data-assets-add-button');
        await expect(addButton).toBeVisible();
        await addButton.click();

        await waitForAllLoadersToDisappear(page);

        // Verify Add Assets modal is displayed (migrated to the core-ui Dialog
        // `asset-selection-modal`; the old `form-heading` testid no longer applies)
        await expect(page.getByTestId('asset-selection-modal')).toBeVisible();

        await expect(page.getByTestId('cancel-btn')).toBeVisible();
        await expect(page.getByTestId('save-btn')).toBeDisabled();
      });

      await test.step('Add assets to DataProducts', async () => {
        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.DATA_PRODUCT);
        await selectDataProduct(page, dataProduct1.data);
        await addAssetsToDataProduct(
          page,
          dataProduct1.data.fullyQualifiedName ?? '',
          assets
        );
      });

      await test.step('Remove assets from DataProducts', async () => {
        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.DATA_PRODUCT);
        await selectDataProduct(page, dataProduct1.data);
        await removeAssetsFromDataProduct(page, dataProduct1.data, assets);
        await page.reload();
        await waitForAllLoadersToDisappear(page);
        // Verify assets count is 0 after removal
        await checkAssetsCount(page, 0);
      });
    } finally {
      await dataProduct1.delete(apiContext);
      await dataProduct2.delete(apiContext);
      await domain.delete(apiContext);
      await assetCleanup();
      await afterAction();
    }
  });

  test('Follow/unfollow subdomain and create nested sub domain', async ({
    page,
  }) => {
    const { afterAction, apiContext } = await getApiContext(page);
    const domain = new Domain();
    const subDomain = new SubDomain(domain);
    const nestedSubDomain = new SubDomain(subDomain);

    try {
      await domain.create(apiContext);
      await sidebarClick(page, SidebarItem.DOMAIN);
      await selectDomain(page, domain.data);

      // Create sub domain and wait for auto-navigation to subdomains tab
      await Promise.all([
        createSubDomain(page, subDomain.data),
        page.waitForResponse(
          '/api/v1/search/query?q=&index=domain&from=0&size=15&deleted=false*'
        ),
      ]);

      await waitForAllLoadersToDisappear(page);

      // Navigate to subdomain and verify
      const subDomainCard = page.getByTestId(subDomain.data.name);
      await expect(subDomainCard).toBeVisible();

      await Promise.all([
        subDomainCard.click(),
        page.waitForResponse('/api/v1/domains/name/*'),
      ]);

      // Verify subdomain page loaded correctly
      await verifyDomain(page, subDomain.data, domain.data, false);
      // Follow domain
      await followEntity(page, EntityTypeEndpoint.Domain);

      const followingWidget = await validateFollowedEntityToWidget(
        page,
        subDomain.data.displayName,
        true
      );

      const subDomainRes = page.waitForResponse('/api/v1/domains/name/*');
      const followingLink = followingWidget.getByText(
        subDomain.data.displayName
      );
      await expect(followingLink).toBeVisible();
      await followingLink.click();

      await subDomainRes;

      // Unfollow domain
      await unFollowEntity(page, EntityTypeEndpoint.Domain);
      await validateFollowedEntityToWidget(
        page,
        subDomain.data.displayName,
        false
      );

      await sidebarClick(page, SidebarItem.DOMAIN);

      await selectDomain(page, domain.data);

      const subDomainApiRes1 = page.waitForResponse(
        '/api/v1/search/query?q=&index=domain&from=0&size=15&deleted=false*'
      );

      // Create new sub domain under the existing sub domain
      await createSubDomain(page, nestedSubDomain.data);

      await subDomainApiRes1;
      await waitForAllLoadersToDisappear(page);

      // Navigate to nested subdomain and verify
      const nestedSubDomainCard = page.getByTestId(nestedSubDomain.data.name);
      await expect(nestedSubDomainCard).toBeVisible();

      await Promise.all([
        nestedSubDomainCard.click(),
        page.waitForResponse('/api/v1/domains/name/*'),
      ]);

      // Verify nested subdomain page loaded
      await verifyDomain(page, nestedSubDomain.data, domain.data, false);
    } finally {
      await nestedSubDomain.delete(apiContext);
      await subDomain.delete(apiContext);
      await domain.delete(apiContext);
      await afterAction();
    }
  });

  test('Domain owner should able to edit description of domain', async ({
    page,
    userPage,
  }) => {
    const { afterAction, apiContext } = await getApiContext(page);
    try {
      await sidebarClick(userPage, SidebarItem.DOMAIN);
      await selectDomain(userPage, domain.data);

      await expect(userPage.getByTestId('edit-description')).toBeInViewport();

      await userPage.getByTestId('edit-description').click();

      await expect(userPage.getByTestId('editor')).toBeInViewport();

      const descriptionInputBox = '.om-block-editor[contenteditable="true"]';

      // clear existing description to avoid flakiness
      await userPage.fill(descriptionInputBox, '');

      await userPage.fill(descriptionInputBox, 'test description');

      const saveResponse = userPage.waitForResponse(
        (req) =>
          req.request().method() === 'PATCH' &&
          req.request().url().includes('/api/v1/domains/')
      );

      await userPage.getByTestId('save').click();

      await saveResponse;

      const descriptionBox = '.om-block-editor[contenteditable="false"]';

      await expect(userPage.locator(descriptionBox)).toHaveText(
        'test description'
      );
    } finally {
      await domain?.delete(apiContext);
      await user.delete(apiContext);
    }
    await afterAction();
  });

  test('Verify domain and subdomain asset count accuracy', async ({ page }) => {
    test.slow();
    const { afterAction, apiContext } = await getApiContext(page);
    const domain = new Domain();
    const { assets: domainAssets, assetCleanup: domainAssetCleanup } =
      await setupAssetsForDomain(page);
    const { assets: subDomainAssets, assetCleanup: subDomainAssetCleanup } =
      await setupAssetsForDomain(page);

    let subDomain!: SubDomain;

    try {
      await test.step('Create domain and subdomain via API', async () => {
        await domain.create(apiContext);
        subDomain = new SubDomain(domain);
        await subDomain.create(apiContext);
      });

      await test.step('Add assets to domain', async () => {
        await page.reload();
        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.DOMAIN);
        await selectDomain(page, domain.data);
        await page.getByTestId('assets').click();
        await addAssetsToDomain(page, domain, domainAssets, false);
      });

      await test.step('Add assets to subdomain', async () => {
        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.DOMAIN);
        await selectDomain(page, domain.data);

        const subDomainsTab = page
          .getByTestId('subdomains')
          .getByText('Sub Domains');
        await expect(subDomainsTab).toBeVisible();
        await subDomainsTab.click();
        await waitForAllLoadersToDisappear(page);

        const subDomainCard = page.getByTestId(subDomain.data.name);
        await expect(subDomainCard).toBeVisible();

        await Promise.all([
          subDomainCard.click(),
          page.waitForResponse('/api/v1/domains/name/*'),
        ]);

        await waitForAllLoadersToDisappear(page);

        const assetsTab = page.getByTestId('assets');
        await expect(assetsTab).toBeVisible();
        await assetsTab.click();

        await addAssetsToDomain(
          page,
          subDomain as unknown as Domain,
          subDomainAssets,
          false
        );
      });

      await test.step('Verify domain asset count matches displayed cards', async () => {
        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.DOMAIN);
        await selectDomain(page, domain.data);

        const assetsTab = page.getByTestId('assets');
        await expect(assetsTab).toBeVisible();
        await assetsTab.click();

        await waitForAllLoadersToDisappear(page);

        const assetCountElement = page
          .getByTestId('assets')
          .getByTestId('count');
        const totalCount = domainAssets.length + subDomainAssets.length;
        const assetCards = page.locator('[data-testid*="table-data-card_"]');

        await expect(assetCountElement).toHaveText(String(totalCount));
        await expect(assetCards).toHaveCount(totalCount);
      });

      await test.step('Verify subdomain asset count matches displayed cards', async () => {
        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.DOMAIN);
        await selectDomain(page, domain.data);

        const subDomainsTab = page
          .getByTestId('subdomains')
          .getByText('Sub Domains');
        await expect(subDomainsTab).toBeVisible();
        await subDomainsTab.click();
        await waitForAllLoadersToDisappear(page);

        const subDomainCard = page.getByTestId(subDomain.data.name);
        await expect(subDomainCard).toBeVisible();

        await Promise.all([
          subDomainCard.click(),
          page.waitForResponse('/api/v1/domains/name/*'),
        ]);

        const assetsTab = page.getByTestId('assets');
        await expect(assetsTab).toBeVisible();
        await assetsTab.click();

        await waitForAllLoadersToDisappear(page);

        const assetCountElement = page
          .getByTestId('assets')
          .getByTestId('count');
        const assetCards = page.locator('[data-testid*="table-data-card_"]');

        await expect(assetCountElement).toHaveText(
          String(subDomainAssets.length)
        );
        await expect(assetCards).toHaveCount(subDomainAssets.length);
      });
    } finally {
      await subDomain?.delete(apiContext);
      await domain.delete(apiContext);
      await domainAssetCleanup();
      await subDomainAssetCleanup();
      await afterAction();
    }
  });

  test('Verify domain tags and glossary terms', async ({ page }) => {
    const { afterAction, apiContext } = await getApiContext(page);
    const domain = new Domain();
    try {
      await domain.create(apiContext);
      await page.reload();
      await sidebarClick(page, SidebarItem.DOMAIN);
      await waitForAllLoadersToDisappear(page);
      await selectDomain(page, domain.data);
      await waitForAllLoadersToDisappear(page);

      await addTagsAndGlossaryToDomain(page, {
        tagFqn: tag.responseData.fullyQualifiedName,
        glossaryTermFqn: glossaryTerm.responseData.fullyQualifiedName,
        glossaryTermName:
          glossaryTerm.responseData.displayName ??
          glossaryTerm.responseData.name,
      });

      await redirectToHomePage(page);
      await sidebarClick(page, SidebarItem.DOMAIN);
      await waitForAllLoadersToDisappear(page);
      await selectDomain(page, domain.data);

      // Verify tag is visible
      await expect(
        page.locator(
          `[data-testid="tag-${tag.responseData.fullyQualifiedName}"]`
        )
      ).toBeVisible();
      await expect(
        page
          .getByTestId('glossary-container')
          .getByTestId(`tag-${glossaryTerm.responseData.fullyQualifiedName}`)
      ).toBeVisible();
    } finally {
      await domain.delete(apiContext);
      await afterAction();
    }
  });

  test('Create domain with tags using TagSuggestion', async ({ page }) => {
    const { afterAction, apiContext } = await getApiContext(page);
    const testDomain = new Domain();

    try {
      await test.step('Navigate to add domain', async () => {
        await sidebarClick(page, SidebarItem.DOMAIN);
        await waitForAllLoadersToDisappear(page);
        await page.click('[data-testid="add-domain"]');
        await page.getByTestId('form-heading').waitFor({
          state: 'visible',
        });
      });

      await test.step('Fill domain form', async () => {
        await fillDomainForm(page, testDomain.data);
      });

      await test.step('Search and select tag via TagSuggestion', async () => {
        await selectTagInTagSuggestion(page, {
          searchTerm: tag.data.displayName,
          tagFqn: tag.responseData.fullyQualifiedName,
        });

        await expect(
          page
            .getByTestId('add-domain-form')
            .getByTestId('filter-chip')
            .getByText(tag.data.displayName)
        ).toBeVisible();
      });

      await test.step('Save domain and verify tag is applied', async () => {
        const domainRes = page.waitForResponse('/api/v1/domains');
        await page.getByRole('button', { name: 'Save' }).click();
        await domainRes;
        await selectDomain(page, testDomain.data);

        await expect(
          page.locator(
            `[data-testid="tag-${tag.responseData.fullyQualifiedName}"]`
          )
        ).toBeVisible();
      });
    } finally {
      await testDomain.delete(apiContext);
      await afterAction();
    }
  });

  test('Verify data product tags and glossary terms', async ({ page }) => {
    const { afterAction, apiContext } = await getApiContext(page);
    const domain1 = new Domain();
    const dataProduct = new DataProduct([domain1]);
    try {
      await domain1.create(apiContext);
      await redirectToHomePage(page);
      await sidebarClick(page, SidebarItem.DOMAIN);
      await selectDomain(page, domain1.data);
      await createDataProduct(page, dataProduct.data);
      await sidebarClick(page, SidebarItem.DATA_PRODUCT);
      await selectDataProduct(page, dataProduct.data);

      await addTagsAndGlossaryToDomain(page, {
        tagFqn: tag.responseData.fullyQualifiedName,
        glossaryTermFqn: glossaryTerm.responseData.fullyQualifiedName,
        glossaryTermName:
          glossaryTerm.responseData.displayName ??
          glossaryTerm.responseData.name,
        isDomain: false,
      });

      await redirectToHomePage(page);
      await sidebarClick(page, SidebarItem.DATA_PRODUCT);
      await selectDataProduct(page, dataProduct.data);

      await expect(
        page
          .getByTestId('tags-container')
          .getByTestId(`tag-${tag.responseData.fullyQualifiedName}`)
      ).toBeVisible();
      await expect(
        page
          .getByTestId('glossary-container')
          .getByTestId(`tag-${glossaryTerm.responseData.fullyQualifiedName}`)
      ).toBeVisible();
    } finally {
      await dataProduct.delete(apiContext);
      await domain1.delete(apiContext);
      await afterAction();
    }
  });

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

  test('Verify redirect path on data product delete', async ({ page }) => {
    test.slow();
    const { afterAction, apiContext } = await getApiContext(page);
    const domain = new Domain();
    const dataProduct = new DataProduct([domain]);

    await domain.create(apiContext);
    await dataProduct.create(apiContext);

    await page.reload();
    await redirectToHomePage(page);

    await sidebarClick(page, SidebarItem.DATA_PRODUCT);
    await selectDataProduct(page, dataProduct.data);

    const manageButton = page.getByTestId('manage-button');
    await expect(manageButton).toBeVisible();
    await manageButton.click();

    const deleteButton = page.getByTestId('delete-button-title');
    await expect(deleteButton).toBeVisible();
    await deleteButton.click();

    const dpListRes = page.waitForResponse(
      '/api/v1/search/query?q=&index=dataProduct*'
    );
    const deleteRes = page.waitForResponse('/api/v1/dataProducts/*');

    const confirmButton = page.getByTestId('confirm-button');
    await expect(confirmButton).toBeVisible();
    await expect(confirmButton).toBeEnabled();
    await confirmButton.click();

    await deleteRes;
    await dpListRes;

    // Verify deletion success message and redirect
    await expect(
      page.getByText(`"Data Product" deleted successfully!`)
    ).toBeVisible();

    await expect(page.getByTestId('add-entity-button')).toBeVisible();

    await afterAction();
  });

  test('Verify domain custom property value persistence', async ({ page }) => {
    test.slow(true);

    const { afterAction, apiContext } = await getApiContext(page);
    const domain = new Domain();
    const stringCP = EntityDataClass.customProperties['domain']?.['string'] as
      | { name: string }
      | undefined;
    const propertyName = stringCP?.name ?? '';
    const customPropertyValue = 'Test Domain Property Value';

    try {
      await domain.create(apiContext);
      await page.reload();

      await test.step('Navigate to domain and assign custom property value', async () => {
        await sidebarClick(page, SidebarItem.DOMAIN);

        await selectDomain(page, domain.data);

        const customPropertiesTab = page.getByTestId('custom_properties');
        await expect(customPropertiesTab).toBeVisible();
        await customPropertiesTab.click();

        await waitForAllLoadersToDisappear(page);

        const propertyCard = page.getByTestId(
          `custom-property-${propertyName}-card`
        );
        await expect(propertyCard).toBeVisible();

        const editIcon = getCustomPropertyEditButton(propertyCard);
        await expect(editIcon).toBeVisible();
        await editIcon.click();

        const valueInput = page.getByTestId('value-input');
        await expect(valueInput).toBeVisible();
        await valueInput.fill(customPropertyValue);

        const saveResponse = page.waitForResponse('/api/v1/domains/*');
        const saveButton = page.getByTestId('inline-save-btn');
        await expect(saveButton).toBeVisible();
        await expect(saveButton).toBeEnabled();
        await saveButton.click();
        await saveResponse;

        await expect(
          page.getByTestId(`custom-property-${propertyName}-card`)
        ).toContainText(customPropertyValue);
      });

      await test.step('Reload and verify custom property value persists', async () => {
        await page.reload();

        await sidebarClick(page, SidebarItem.DOMAIN);
        await selectDomain(page, domain.data);

        const customPropertiesTab = page.getByTestId('custom_properties');
        await expect(customPropertiesTab).toBeVisible();
        await customPropertiesTab.click();

        await waitForAllLoadersToDisappear(page);

        await expect(
          page.getByTestId(`custom-property-${propertyName}-card`)
        ).toContainText(customPropertyValue);
      });
    } finally {
      await domain.delete(apiContext);
      await afterAction();
    }
  });

  test('Domain announcement create, edit & delete', async ({ page }) => {
    test.slow(true);

    const { afterAction, apiContext } = await getApiContext(page);
    const domain = new Domain();

    try {
      await domain.create(apiContext);
      await page.reload();
      await sidebarClick(page, SidebarItem.DOMAIN);
      await selectDomain(page, domain.data);

      await createAnnouncement(
        page,
        {
          title: 'Domain Announcement Test',
          description: 'Domain Announcement Description',
        },
        false
      );

      await editAnnouncement(page, {
        title: 'Edited Domain Announcement',
        description: 'Updated Domain Announcement Description',
      });

      await deleteAnnouncement(page);
    } finally {
      await domain.delete(apiContext);
      await afterAction();
    }
  });
});

test.describe('Domain Rename Comprehensive Tests', () => {
  test.beforeEach('Visit home page', async ({ page }) => {
    await redirectToHomePage(page);
  });

  test('Subdomain rename does not affect parent domain and updates nested children', async ({
    page,
  }) => {
    const { afterAction, apiContext } = await getApiContext(page);
    const domain = new Domain();

    try {
      await domain.create(apiContext);

      // Create nested hierarchy: domain -> subDomain1 -> subDomain2
      const subDomain1 = new SubDomain(domain);
      await subDomain1.create(apiContext);

      const subDomain2 = new SubDomain(subDomain1);
      await subDomain2.create(apiContext);

      // Navigate to domain
      await sidebarClick(page, SidebarItem.DOMAIN);
      await selectDomain(page, domain.data);

      // Navigate to subDomain1
      const subdomainSearchResponse1 = page.waitForResponse(
        (response) =>
          response.url().includes('/api/v1/search/query') &&
          response.url().includes('index=domain') &&
          response.status() === 200
      );

      const subDomainsTab = page
        .getByTestId('subdomains')
        .getByText('Sub Domains');
      await expect(subDomainsTab).toBeVisible();
      await subDomainsTab.click();
      await subdomainSearchResponse1;

      await waitForAllLoadersToDisappear(page);

      const subDomain1Card = page.getByTestId(subDomain1.data.name);
      await expect(subDomain1Card).toBeVisible();

      await Promise.all([
        subDomain1Card.click(),
        page.waitForResponse('/api/v1/domains/name/*'),
      ]);

      // Verify subDomain2 exists under subDomain1 before rename
      const subdomainSearchResponse2 = page.waitForResponse(
        (response) =>
          response.url().includes('/api/v1/search/query') &&
          response.url().includes('index=domain') &&
          response.status() === 200
      );

      const subDomainsTab2 = page
        .getByTestId('subdomains')
        .getByText('Sub Domains');
      await expect(subDomainsTab2).toBeVisible();
      await subDomainsTab2.click();
      await subdomainSearchResponse2;

      await waitForAllLoadersToDisappear(page);

      const subDomain2Card = page.getByTestId(subDomain2.data.name);
      await expect(subDomain2Card).toBeVisible();

      // Navigate back to documentation tab for rename
      await page.getByTestId('documentation').click();

      // Perform rename on subDomain1
      const newSubDomainName = `renamed-subdomain-${uuid()}`;
      await renameDomain(page, newSubDomainName);

      // Verify subdomain name changed
      await expect(page.getByTestId('entity-header-name')).toContainText(
        newSubDomainName
      );

      // Verify subDomain2 is still accessible after parent subdomain rename
      const subdomainSearchResponse3 = page.waitForResponse(
        (response) =>
          response.url().includes('/api/v1/search/query') &&
          response.url().includes('index=domain') &&
          response.status() === 200
      );

      const subDomainsTab3 = page
        .getByTestId('subdomains')
        .getByText('Sub Domains');
      await expect(subDomainsTab3).toBeVisible();
      await subDomainsTab3.click();
      await subdomainSearchResponse3;

      await waitForAllLoadersToDisappear(page);

      // Wait for search results to populate - subdomain card visibility check below will wait

      const subDomain2CardAfterRename = page.getByTestId(subDomain2.data.name);
      await expect(subDomain2CardAfterRename).toBeVisible();

      await Promise.all([
        subDomain2CardAfterRename.click(),
        page.waitForResponse('/api/v1/domains/name/*'),
      ]);

      // Verify subdomain2 page loaded correctly
      await expect(
        page.getByTestId('entity-header-display-name')
      ).toContainText(subDomain2.data.displayName);

      // Navigate back to parent domain to verify it's unchanged
      await sidebarClick(page, SidebarItem.DOMAIN);
      await selectDomain(page, domain.data);

      await expect(page.getByTestId('entity-header-name')).toContainText(
        domain.responseData.name
      );
    } finally {
      await domain.delete(apiContext);
      await afterAction();
    }
  });

  test('Comprehensive domain rename with ALL relationships preserved', async ({
    page,
  }) => {
    test.slow();

    const { afterAction, apiContext } = await getApiContext(page);
    const { assets, assetCleanup } = await setupAssetsForDomain(page);
    const domain = new Domain();
    const testClassification = new ClassificationClass({
      provider: 'system',
      mutuallyExclusive: false,
    });
    const testTag = new TagClass({
      classification: testClassification.data.name,
    });
    const testGlossary = new Glossary();
    const testGlossaryTerm = new GlossaryTerm(testGlossary);
    const ownerUser = new UserClass();

    let currentDomainName = '';
    let subDomain: SubDomain | undefined;
    let dataProduct: DataProduct | undefined;

    try {
      // Setup all entities
      await testClassification.create(apiContext);
      await testTag.create(apiContext);
      await testGlossary.create(apiContext);
      await testGlossaryTerm.create(apiContext);
      await ownerUser.create(apiContext);
      await domain.create(apiContext);
      currentDomainName = domain.responseData.name;

      // Create subdomain
      subDomain = new SubDomain(domain);
      await subDomain.create(apiContext);

      // Create data product
      dataProduct = new DataProduct([domain]);
      await dataProduct.create(apiContext);

      // Add owner to domain
      await domain.patch({
        apiContext,
        patchData: [
          {
            op: 'add',
            path: '/owners/0',
            value: {
              id: ownerUser.responseData.id,
              type: 'user',
            },
          },
        ],
      });

      // Navigate to domain and add assets
      await sidebarClick(page, SidebarItem.DOMAIN);
      await addAssetsToDomain(page, domain, assets);

      // Navigate back to documentation to add tags
      await page.getByTestId('documentation').click();

      await addTagsAndGlossaryToDomain(page, {
        tagFqn: testTag.responseData.fullyQualifiedName,
        glossaryTermFqn: testGlossaryTerm.responseData.fullyQualifiedName,
        glossaryTermName:
          testGlossaryTerm.responseData.displayName ??
          testGlossaryTerm.responseData.name,
      });

      // Verify all relationships before rename
      await checkAssetsCount(page, assets.length);
      await expect(
        page.locator(
          `[data-testid="tag-${testTag.responseData.fullyQualifiedName}"]`
        )
      ).toBeVisible();
      await expect(
        page.getByTestId(ownerUser.responseData.displayName)
      ).toBeVisible();

      // Verify subdomain count
      await expect(
        page.getByTestId('subdomains').getByTestId('count')
      ).toContainText('1');

      // Verify data products count
      await expect(
        page.getByTestId('data_products').getByTestId('count')
      ).toContainText('1');

      // Perform rename
      const newDomainName = `renamed-comprehensive-${uuid()}`;
      await renameDomain(page, newDomainName);

      currentDomainName = newDomainName;

      // Verify domain name changed
      await expect(page.getByTestId('entity-header-name')).toContainText(
        newDomainName
      );

      // Verify ALL relationships are preserved after rename

      // 1. Verify assets by visiting each asset page and clicking domain link
      await verifyDomainOnAssetPages(
        page,
        assets,
        domain.responseData.displayName,
        newDomainName
      );

      // 2. Verify subdomain
      const subdomainSearchResponse = page.waitForResponse(
        (response) =>
          response.url().includes('/api/v1/search/query') &&
          response.url().includes('index=domain') &&
          response.status() === 200
      );

      const subDomainsTab = page
        .getByTestId('subdomains')
        .getByText('Sub Domains');
      await expect(subDomainsTab).toBeVisible();
      await subDomainsTab.click();
      await subdomainSearchResponse;

      await waitForAllLoadersToDisappear(page);

      const subDomainCard = page.getByTestId(subDomain.data.name);
      await expect(subDomainCard).toBeVisible();

      // 3. Verify data products
      const dataProductsTab = page.getByTestId('data_products');
      await expect(dataProductsTab).toBeVisible();
      await dataProductsTab.click();

      await waitForAllLoadersToDisappear(page);

      await expect(
        page.getByTestId('data_products').getByTestId('count')
      ).toContainText('1');

      // 4. Verify tags still visible (navigate back to documentation)
      const documentationTab = page.getByTestId('documentation');
      await expect(documentationTab).toBeVisible();
      await documentationTab.click();

      await expect(
        page.locator(
          `[data-testid="tag-${testTag.responseData.fullyQualifiedName}"]`
        )
      ).toBeVisible();

      // 5. Verify owner still visible
      await expect(
        page.getByTestId(ownerUser.responseData.displayName)
      ).toBeVisible();
    } finally {
      try {
        await dataProduct?.delete(apiContext);
      } catch {
        // Ignore
      }
      try {
        await apiContext.delete(
          `/api/v1/domains/name/${encodeURIComponent(
            currentDomainName
          )}?hardDelete=true&recursive=true`
        );
      } catch {
        try {
          await domain.delete(apiContext);
        } catch {
          // Ignore cleanup errors
        }
      }
      await assetCleanup();
      await testGlossaryTerm.delete(apiContext);
      await testGlossary.delete(apiContext);
      await testTag.delete(apiContext);
      await testClassification.delete(apiContext);
      await ownerUser.delete(apiContext);
      await afterAction();
    }
  });
});

test.describe('Domains Rbac', () => {
  let domain1: Domain;
  let domain2: Domain;
  let domain3: Domain;
  let user1: UserClass;

  test.beforeAll('Setup pre-requests', async ({ browser }) => {
    domain1 = new Domain();
    domain2 = new Domain();
    domain3 = new Domain();
    user1 = new UserClass();
    test.setTimeout(test.info().timeout * 3);

    const { apiContext, afterAction } = await performAdminLogin(browser);
    await Promise.all([
      domain1.create(apiContext),
      domain2.create(apiContext),
      domain3.create(apiContext),
      user1.create(apiContext),
    ]);

    // Bind the DomainOnlyAccessRole plus domain1 and domain3 to the user in a
    // single API patch. This previously drove the user profile UI (edit roles
    // popover + combobox), which flaked in beforeAll.
    await assignDomainOnlyAccess(apiContext, user1, [domain1, domain3]);

    await afterAction();
  });

  test('Domain Rbac', async ({ browser }) => {
    test.slow(true);

    const { page, afterAction, apiContext } = await performAdminLogin(browser, {
      navigate: true,
    });
    const { page: userPage, afterAction: afterActionUser1 } =
      await performUserLogin(browser, user1);

    const { assets: domainAssset1, assetCleanup: assetCleanup1 } =
      await setupAssetsForDomain(page);
    const { assets: domainAssset2, assetCleanup: assetCleanup2 } =
      await setupAssetsForDomain(page);

    await test.step('Assign assets to domains', async () => {
      // Add assets to domain 1
      await redirectToHomePage(page);
      await sidebarClick(page, SidebarItem.DOMAIN);
      await addAssetsToDomain(page, domain1, domainAssset1);

      // Add assets to domain 2
      await redirectToHomePage(page);
      await sidebarClick(page, SidebarItem.DOMAIN);
      await addAssetsToDomain(page, domain2, domainAssset2);
    });

    await test.step('User with access to multiple domains', async () => {
      // Visit explore page and verify if domain is passed in the query
      const queryRes = userPage.waitForResponse(
        '/api/v1/search/query?*index=dataAsset*'
      );
      await sidebarClick(userPage, SidebarItem.EXPLORE);
      await queryRes.then(async (res) => {
        const queryString = new URL(res.request().url()).search;
        const urlParams = new URLSearchParams(queryString);
        const qParam = urlParams.get('q');

        expect(qParam).toEqual('');
      });

      for (const asset of domainAssset2) {
        const fqn = encodeURIComponent(
          get(asset, 'entityResponseData.fullyQualifiedName', '')
        );

        const assetData = userPage.waitForResponse(
          `/api/v1/permissions/${
            ENTITY_PATH[asset.endpoint as keyof typeof ENTITY_PATH]
          }/name/${fqn}*`
        );
        await userPage.goto(
          `/${ENTITY_PATH[asset.endpoint as keyof typeof ENTITY_PATH]}/${fqn}`
        );
        await assetData;

        await expect(
          userPage.getByTestId('permission-error-placeholder')
        ).toHaveText(
          /You don't have necessary permissions\. Please check with the admin to get the .* permission\./
        );
      }

      await afterActionUser1();
    });

    await Promise.all([
      domain1.delete(apiContext),
      domain2.delete(apiContext),
      domain3.delete(apiContext),
      user1.delete(apiContext),
    ]);

    await assetCleanup1();
    await assetCleanup2();
    await afterAction();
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

  test('shows preview modal on cross-domain move and commits on Move Anyway', async ({
    page,
  }) => {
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
  });

  test('cancel on preview modal aborts the move', async ({ page }) => {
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
  });

  test('preview names affected data products when moving across domains', async ({
    page,
  }) => {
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
  });

  test('first-time add (no current domain) commits without showing the warning modal', async ({
    page,
  }) => {
    const { apiContext, afterAction } = await getApiContext(page);
    const domain = new Domain();
    const table = new TableClass();

    try {
      await Promise.all([domain.create(apiContext), table.create(apiContext)]);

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
  });
});
