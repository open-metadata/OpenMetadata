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
import { Page } from '@playwright/test';
import { migratedTo } from '../../constant/migration';
import { GlobalSettingOptions } from '../../constant/settings';
import { SidebarItem } from '../../constant/sidebar';
import { expect, test } from '../../support/fixtures/base';
import { Glossary } from '../../support/glossary/Glossary';
import { LearningResourceClass } from '../../support/learning/LearningResourceClass';
import { AdminClass } from '../../support/user/AdminClass';
import {
  createNewPage,
  getApiContext,
  redirectToHomePage,
  selectOptionWithRetry,
  uuid,
} from '../../utils/common';
import { waitForAllLoadersToDisappear } from '../../utils/entity';
import { dismissLineageMapOnboarding } from '../../utils/lineage';
import { settingClick, sidebarClick } from '../../utils/sidebar';

test.use({ storageState: 'playwright/.auth/admin.json' });

async function goToLearningResourcesAdmin(page: Page) {
  const admin = new AdminClass();
  await page.goto('/', { waitUntil: 'domcontentloaded' });
  await page.waitForLoadState('domcontentloaded');

  if (page.url().includes('/signin')) {
    await admin.signIn(page);
  }

  await page.waitForURL(
    (url) => url.pathname === '/' || url.pathname === '/my-data',
    { waitUntil: 'domcontentloaded' }
  );
  await settingClick(page, GlobalSettingOptions.LEARNING_RESOURCES);
  await waitForAllLoadersToDisappear(page);
  await expect(page.getByTestId('learning-resources-page')).toBeVisible();
  await expect(page.getByTestId('learning-resources-table-body')).toBeVisible();
}

async function selectDropdownOption(
  page: Page,
  testId: string,
  optionText: string,
  role: 'button' | 'combobox' = 'button'
) {
  const trigger = page
    .getByTestId('learning-resource-form-drawer')
    .getByTestId(testId)
    .getByRole(role);
  await selectOptionWithRetry(
    trigger,
    page.getByRole('option', { name: new RegExp(`^${optionText}$`, 'i') })
  );
  // A multi-select stays open; Escape would bubble to the drawer and close it.
  if ((await trigger.getAttribute('aria-expanded')) === 'true') {
    await page
      .getByTestId('learning-resource-form-drawer')
      .getByText(/^(Add|Edit) Resource$/)
      .click();
  }
  await expect(trigger).toHaveAttribute('aria-expanded', 'false');
}

async function fillResourceForm(
  page: Page,
  data: {
    resourceName: string;
    description: string;
    type: string;
    category: string;
    context: string;
    url: string;
    status: string;
  }
) {
  const nameInput = page.getByTestId('name-input').getByRole('textbox');
  await expect(nameInput).toBeVisible();
  await nameInput.fill(data.resourceName);

  const descriptionInput = page
    .getByTestId('description-input')
    .getByRole('textbox');
  await expect(descriptionInput).toBeVisible();
  await descriptionInput.fill(data.description);

  await selectDropdownOption(page, 'resource-type-select', data.type);
  await selectDropdownOption(
    page,
    'categories-select',
    data.category,
    'combobox'
  );
  await selectDropdownOption(page, 'contexts-select', data.context, 'combobox');

  const urlInput = page.getByTestId('source-url-input').getByRole('textbox');
  await expect(urlInput).toBeVisible();
  await urlInput.fill(data.url);

  await selectDropdownOption(page, 'status-select', data.status);
}

async function scrollDrawerToShowResource(page: Page, resourceText: string) {
  const drawer = page.getByTestId('learning-drawer');
  await expect(drawer).toBeVisible();
  const targetElement = drawer.getByText(resourceText, { exact: false });
  await targetElement.scrollIntoViewIfNeeded();
  await expect(targetElement).toBeVisible();
}

async function openGlossaryLearningDrawer(page: Page, resourceText: string) {
  await sidebarClick(page, SidebarItem.GLOSSARY);
  await waitForAllLoadersToDisappear(page);

  const learningIcon = page.getByTestId('learning-icon');
  await expect(learningIcon).toBeVisible();
  await learningIcon.click();
  await scrollDrawerToShowResource(page, resourceText);
}

test.describe(
  'Learning Resources Admin Page',
  { tag: ['@Pages', '@Platform'] },
  () => {
    test.beforeEach(async ({ page }) => {
      await goToLearningResourcesAdmin(page);
    });

    test(
      'should validate required fields when creating a resource',
      migratedTo.browser(
        'src/test/browser/learning-resources/LearningResourcesPage.browser.test.tsx'
      ),
      async ({ page }) => {
        await test.step('Open create resource drawer', async () => {
          await page.getByTestId('create-resource').click();
          await expect(
            page.getByTestId('learning-resource-form-drawer')
          ).toBeVisible();
        });

        await test.step('Attempt to save without required fields', async () => {
          const saveButton = page.getByTestId('save-resource');
          await expect(saveButton).toBeVisible();
          await expect(saveButton).toBeEnabled();
          await saveButton.click();

          const errorMessage = page.getByText(
            /name.*required|field.*required.*name/i
          );
          await expect(errorMessage).toBeVisible();
        });

        await test.step('Close drawer', async () => {
          await page.getByTestId('cancel-resource').click();
          await expect(
            page.getByTestId('learning-resource-form-drawer')
          ).not.toBeVisible();
        });
      }
    );

    test(
      'should create a new learning resource',
      migratedTo.split(
        'src/test/browser/learning-resources/LearningResourcesPage.browser.test.tsx',
        'LearningResourceIT#post_learningResourceAllTypes_200_OK'
      ),
      async ({ page }) => {
        const uniqueId = uuid();
        const resourceName = `PW_Create_E2E_${uniqueId}`;
        await page.getByTestId('create-resource').click();
        await expect(
          page.getByTestId('learning-resource-form-drawer')
        ).toBeVisible();

        await fillResourceForm(page, {
          resourceName,
          description: 'E2E test learning resource',
          type: 'Video',
          category: 'Discovery',
          context: 'Glossary',
          url: 'https://www.youtube.com/watch?v=DqIT4vWALGk',
          status: 'Active',
        });

        const createResponse = page.waitForResponse(
          (r) =>
            r.url().includes('/api/v1/learning/resources') &&
            r.request().method() === 'POST'
        );
        await page.getByTestId('save-resource').click();
        await createResponse;

        await expect(
          page.getByTestId('learning-resource-form-drawer')
        ).not.toBeVisible();
        await waitForAllLoadersToDisappear(page);
      }
    );

    test(
      'should create a Link learning resource',
      migratedTo.split(
        'src/test/browser/learning-resources/LearningResourcesPage.browser.test.tsx',
        'LearningResourceIT#post_learningResourceAllTypes_200_OK'
      ),
      async ({ page }) => {
        const resourceName = `PW_Create_Link_${uuid()}`;
        const guideUrl = 'https://docs.example.com/data-seeker-guide';
        const { apiContext, afterAction } = await getApiContext(page);

        await test.step('Fill the form with the Link type', async () => {
          await page.getByTestId('create-resource').click();
          await expect(
            page.getByTestId('learning-resource-form-drawer')
          ).toBeVisible();

          await fillResourceForm(page, {
            resourceName,
            description: 'Internal guidance linked from the learning drawer',
            type: 'Link',
            category: 'Discovery',
            context: 'Domain',
            url: guideUrl,
            status: 'Active',
          });
        });

        await test.step('Save and verify a Link resource is created', async () => {
          const createResponse = page.waitForResponse(
            (r) =>
              r.url().includes('/api/v1/learning/resources') &&
              r.request().method() === 'POST'
          );
          await page.getByTestId('save-resource').click();
          const response = await createResponse;

          expect(response.status()).toBe(201);
          const created = await response.json();
          expect(created.resourceType).toBe('Link');
          expect(created.source.url).toBe(guideUrl);
          await expect(
            page.getByTestId('learning-resource-form-drawer')
          ).not.toBeVisible();

          await apiContext.delete(
            `/api/v1/learning/resources/${created.id}?hardDelete=true`
          );
        });

        await afterAction();
      }
    );

    test(
      'should preview a learning resource by clicking on row',
      migratedTo.browser(
        'src/test/browser/learning-resources/LearningResourcesPage.browser.test.tsx'
      ),
      async ({ page }) => {
        await test.step('Click row and verify player modal opens', async () => {
          await page.getByText('Collate Clues: Automations').click();
          const dialog = page.getByTestId('resource-player-dialog');
          await expect(dialog).toBeVisible();
          await expect(
            dialog.getByText('Collate Clues: Automations')
          ).toBeVisible();
        });

        await test.step('Close preview modal', async () => {
          await page.getByTestId('close-resource-player').click();
          await expect(
            page.getByTestId('resource-player-dialog')
          ).not.toBeVisible();
        });
      }
    );

    test(
      'should toggle between table and card views',
      migratedTo.browser(
        'src/test/browser/learning-resources/LearningResourcesPage.browser.test.tsx'
      ),
      async ({ page }) => {
        await test.step('Verify table view is default', async () => {
          await expect(
            page.getByTestId('learning-resources-table-body')
          ).toBeVisible();
        });

        await test.step('Switch to card view', async () => {
          const cardToggle = page.getByTestId('card-view-toggle');
          await expect(cardToggle).toBeVisible();
          await cardToggle.click();
          await waitForAllLoadersToDisappear(page);

          await expect(
            page.getByTestId('learning-resources-table-body')
          ).not.toBeVisible();
        });

        await test.step('Switch back to table view', async () => {
          const tableToggle = page.getByTestId('table-view-toggle');
          await expect(tableToggle).toBeVisible();
          await tableToggle.click();
          await waitForAllLoadersToDisappear(page);

          await expect(
            page.getByTestId('learning-resources-table-body')
          ).toBeVisible();
        });
      }
    );
  }
);

test.describe(
  'Learning Icon on Pages',
  { tag: ['@Features', '@Platform'] },
  () => {
    const glossaryForLearningTests = new Glossary(
      `PW_Learning_Glossary_${uuid()}`,
      []
    );

    test.beforeAll(async ({ browser }) => {
      const { apiContext, afterAction } = await createNewPage(browser);
      await glossaryForLearningTests.create(apiContext);
      await afterAction();
    });

    test.afterAll(async ({ browser }) => {
      const { apiContext, afterAction } = await createNewPage(browser);
      await glossaryForLearningTests.delete(apiContext);
      await afterAction();
    });

    test(
      'should show correct learning resource in drawer on lineage page',
      migratedTo.split(
        'src/test/browser/learning-resources/LearningDrawer.browser.test.tsx',
        'LearningResourceIT#test_listFilterByPageId_single'
      ),
      async ({ page }) => {
        test.slow();
        await redirectToHomePage(page);

        const { apiContext, afterAction } = await getApiContext(page);
        const displayName = 'PW Lineage Resource';
        const resource = new LearningResourceClass({
          name: `PW_Lineage_Resource_${uuid()}`,
          displayName,
          contexts: [{ pageId: 'lineage' }],
          status: 'Active',
        });

        await resource.create(apiContext);

        await test.step('Navigate to lineage page', async () => {
          const lineageRes = page.waitForResponse('**/api/v1/lineage/scene?*');
          await sidebarClick(page, SidebarItem.LINEAGE);
          await lineageRes;
          await waitForAllLoadersToDisappear(page);
          await dismissLineageMapOnboarding(page);
        });

        await test.step('Open learning drawer and verify resource', async () => {
          const learningIcon = page.getByTestId('learning-icon');
          await expect(learningIcon).toBeVisible();
          await learningIcon.scrollIntoViewIfNeeded();
          await learningIcon.click();

          const drawer = page.getByTestId('learning-drawer');
          await expect(drawer).toBeVisible();
          await scrollDrawerToShowResource(page, displayName);
          await expect(drawer.getByText(displayName)).toBeVisible();
        });

        await test.step('Close drawer', async () => {
          await page.keyboard.press('Escape');
        });

        await resource.delete(apiContext);
        await afterAction();
      }
    );

    test(
      'should open resource player when clicking on resource card in drawer',
      migratedTo.browser(
        'src/test/browser/learning-resources/LearningDrawer.browser.test.tsx'
      ),
      async ({ page }) => {
        await redirectToHomePage(page);

        const { apiContext } = await getApiContext(page);
        const uniqueId = uuid();
        const resource = new LearningResourceClass({
          name: `PW_Player_Resource_${uniqueId}`,
          displayName: `PW Player Resource ${uniqueId}`,
          contexts: [{ pageId: 'glossary' }],
          status: 'Active',
          source: {
            url: 'https://www.youtube.com/watch?v=dQw4w9WgXcQ',
            provider: 'YouTube',
          },
        });

        await resource.create(apiContext);

        await test.step('Navigate to glossary page', async () => {
          await sidebarClick(page, SidebarItem.GLOSSARY);
          await waitForAllLoadersToDisappear(page);
        });

        await test.step('Open learning drawer', async () => {
          const learningIcon = page.getByTestId('learning-icon');
          await expect(learningIcon).toBeVisible();
          await learningIcon.click();

          const drawer = page.getByTestId('learning-drawer');
          await expect(drawer).toBeVisible();
          await scrollDrawerToShowResource(
            page,
            `PW Player Resource ${uniqueId}`
          );
        });

        await test.step('Click resource card and verify player opens', async () => {
          const resourceCard = page.getByTestId(
            `learning-resource-card-PW_Player_Resource_${uniqueId}`
          );
          await expect(resourceCard).toBeVisible();
          await resourceCard.click();

          const playerDialog = page.getByTestId('resource-player-dialog');
          await expect(playerDialog).toBeVisible();
          await expect(
            playerDialog.getByText(`PW Player Resource ${uniqueId}`)
          ).toBeVisible();
        });
      }
    );

    test(
      'should open a Link resource in a new tab from the learning drawer',
      migratedTo.browser(
        'src/test/browser/learning-resources/LearningDrawer.browser.test.tsx'
      ),
      async ({ page }) => {
        await redirectToHomePage(page);

        const { apiContext, afterAction } = await getApiContext(page);
        const uniqueId = uuid();
        const displayName = `PW Link Resource ${uniqueId}`;
        const guideUrl = `https://docs.example.com/pw-link-${uniqueId}`;
        const resource = new LearningResourceClass({
          name: `PW_Link_Resource_${uniqueId}`,
          displayName,
          resourceType: 'Link',
          contexts: [{ pageId: 'glossary' }],
          status: 'Active',
          source: { url: guideUrl },
        });
        await resource.create(apiContext);
        // Serve the linked page locally so the test does not depend on an external host.
        await page.context().route(guideUrl, (route) =>
          route.fulfill({
            status: 200,
            contentType: 'text/html',
            body: '<h1>Data Seeker Guide</h1>',
          })
        );

        await test.step('Open learning drawer on glossary page', async () => {
          await openGlossaryLearningDrawer(page, displayName);
        });

        await test.step('Click Link card and verify it opens in a new tab', async () => {
          const newTabPromise = page.context().waitForEvent('page');
          await page
            .getByTestId(`learning-resource-card-PW_Link_Resource_${uniqueId}`)
            .click();
          const newTab = await newTabPromise;

          await expect(newTab).toHaveURL(guideUrl);
          await expect(
            page.getByTestId('resource-player-dialog')
          ).not.toBeVisible();
          await expect(page.getByTestId('learning-drawer')).toBeVisible();
          await newTab.close();
        });

        await resource.delete(apiContext);
        await afterAction();
      }
    );

    test(
      'should show a PDF resource in the resource player',
      migratedTo.browser(
        'src/test/browser/learning-resources/LearningDrawer.browser.test.tsx'
      ),
      async ({ page }) => {
        await redirectToHomePage(page);

        const { apiContext, afterAction } = await getApiContext(page);
        const uniqueId = uuid();
        const displayName = `PW PDF Resource ${uniqueId}`;
        const pdfUrl = `https://docs.example.com/pw-guide-${uniqueId}.pdf`;
        const resource = new LearningResourceClass({
          name: `PW_PDF_Resource_${uniqueId}`,
          displayName,
          resourceType: 'PDF',
          contexts: [{ pageId: 'glossary' }],
          status: 'Active',
          source: { url: pdfUrl },
        });
        await resource.create(apiContext);

        await test.step('Open learning drawer on glossary page', async () => {
          await openGlossaryLearningDrawer(page, displayName);
        });

        await test.step('Click PDF card and verify the player embeds it', async () => {
          await page
            .getByTestId(`learning-resource-card-PW_PDF_Resource_${uniqueId}`)
            .click();

          const playerDialog = page.getByTestId('resource-player-dialog');
          await expect(playerDialog).toBeVisible();
          await expect(playerDialog.getByTitle(displayName)).toHaveAttribute(
            'src',
            pdfUrl
          );
          await expect(
            playerDialog.getByRole('link', { name: 'Open in New Tab' })
          ).toHaveAttribute('href', pdfUrl);
        });

        await resource.delete(apiContext);
        await afterAction();
      }
    );
  }
);

async function applyLearningResourceFilter(
  page: Page,
  filterLabel: string,
  optionKey: string
) {
  await page.getByTestId(`search-dropdown-${filterLabel}`).click();
  await expect(page.getByTestId('drop-down-menu')).toBeVisible();
  const option = page.getByTestId(optionKey);
  await expect(option).toBeVisible();
  await option.click();

  const filterResponse = page.waitForResponse(
    (r) =>
      r.url().includes('/api/v1/learning/resources') &&
      r.request().method() === 'GET'
  );
  const updateBtn = page.getByTestId('update-btn');
  await expect(updateBtn).toBeVisible();
  await expect(updateBtn).toBeEnabled();
  await updateBtn.click();

  const response = await filterResponse;
  await waitForAllLoadersToDisappear(page);

  return response;
}

test.describe('Learning Resources - Search and Filters', () => {
  const videoResource = new LearningResourceClass({
    resourceType: 'Video',
    categories: ['Discovery'],
    contexts: [{ pageId: 'glossary' }],
    status: 'Active',
  });
  const storylaneResource = new LearningResourceClass({
    resourceType: 'Storylane',
    categories: ['DataGovernance'],
    contexts: [{ pageId: 'lineage' }],
    status: 'Draft',
  });

  test.beforeAll(async ({ browser }) => {
    const { apiContext, afterAction } = await createNewPage(browser);
    await videoResource.create(apiContext);
    await storylaneResource.create(apiContext);
    await afterAction();
  });

  test.afterAll(async ({ browser }) => {
    const { apiContext, afterAction } = await createNewPage(browser);
    await videoResource.delete(apiContext);
    await storylaneResource.delete(apiContext);
    await afterAction();
  });

  test.beforeEach(async ({ page }) => {
    await goToLearningResourcesAdmin(page);
  });

  test(
    'should send correct search param to API when searching',
    migratedTo.split(
      'src/test/browser/learning-resources/LearningResourcesPage.browser.test.tsx',
      'LearningResourceIT#test_listFilterBySearch_matchesName'
    ),
    async ({ page }) => {
      const searchTerm = videoResource.data.name;

      await test.step('Type search term and verify API receives search param', async () => {
        const searchResponse = page.waitForResponse(
          (r) =>
            r.url().includes('/api/v1/learning/resources') &&
            r.url().includes('search=') &&
            r.request().method() === 'GET'
        );

        await page
          .getByRole('textbox', { name: 'Search Resource' })
          .fill(searchTerm);
        const response = await searchResponse;
        await waitForAllLoadersToDisappear(page);

        expect(response.url()).toContain(
          `search=${encodeURIComponent(searchTerm)}`
        );
      });

      await test.step('Verify search result is shown in table', async () => {
        await expect(
          page.getByText(
            videoResource.data.displayName ?? videoResource.data.name
          )
        ).toBeVisible();
      });
    }
  );

  test(
    'should send correct resourceType param when filtering by type',
    migratedTo.split(
      'src/test/browser/learning-resources/LearningResourcesPage.browser.test.tsx',
      'LearningResourceIT#test_listFilterByResourceType_single'
    ),
    async ({ page }) => {
      await test.step('Apply Video type filter and verify API param', async () => {
        const response = await applyLearningResourceFilter(
          page,
          'Type',
          'Video'
        );
        expect(response.url()).toContain('resourceType=Video');
      });

      await test.step('Verify filter chip is shown', async () => {
        await expect(
          page
            .locator('[data-testid^="filter-chip-"]')
            .filter({ hasText: 'Video' })
        ).toBeVisible();
      });
    }
  );

  test(
    'should send correct category param when filtering by category',
    migratedTo.split(
      'src/test/browser/learning-resources/LearningResourcesPage.browser.test.tsx',
      'LearningResourceIT#test_listFilterByCategory_single'
    ),
    async ({ page }) => {
      await test.step('Apply Discovery category filter and verify API param', async () => {
        const response = await applyLearningResourceFilter(
          page,
          'Categories',
          'Discovery'
        );
        expect(response.url()).toContain('category=Discovery');
      });

      await test.step('Verify filter chip is shown', async () => {
        await expect(
          page.getByTestId('filter-chip-category').getByTitle('Discovery')
        ).toBeVisible();
      });
    }
  );

  test(
    'should send correct pageId param when filtering by context',
    migratedTo.split(
      'src/test/browser/learning-resources/LearningResourcesPage.browser.test.tsx',
      'LearningResourceIT#test_listFilterByPageId_single'
    ),
    async ({ page }) => {
      await test.step('Apply Glossary context filter and verify API param', async () => {
        const response = await applyLearningResourceFilter(
          page,
          'Context',
          'glossary'
        );
        expect(response.url()).toContain('pageId=glossary');
      });

      await test.step('Verify filter chip is shown', async () => {
        await expect(
          page.getByTestId('filter-chip-context').getByTitle('Glossary')
        ).toBeVisible();
      });
    }
  );

  test(
    'should send correct status param when filtering by status',
    migratedTo.split(
      'src/test/browser/learning-resources/LearningResourcesPage.browser.test.tsx',
      'LearningResourceIT#test_listFilterByStatus_single'
    ),
    async ({ page }) => {
      await test.step('Apply Active status filter and verify API param', async () => {
        const response = await applyLearningResourceFilter(
          page,
          'Status',
          'Active'
        );
        expect(response.url()).toContain('status=Active');
      });

      await test.step('Verify filter chip is shown', async () => {
        await expect(
          page.getByTestId('filter-chip-status').getByTitle('Active')
        ).toBeVisible();
      });
    }
  );

  test(
    'should clear all filters and reload without filter params',
    migratedTo.browser(
      'src/test/browser/learning-resources/LearningResourcesPage.browser.test.tsx'
    ),
    async ({ page }) => {
      await test.step('Apply a filter first', async () => {
        await applyLearningResourceFilter(page, 'Type', 'Video');
        await expect(
          page.getByTestId('filter-chip-type').getByTitle('Video')
        ).toBeVisible();
      });

      await test.step('Clear all filters and verify clean API call', async () => {
        const clearResponse = page.waitForResponse(
          (r) =>
            r.url().includes('/api/v1/learning/resources') &&
            r.request().method() === 'GET'
        );
        await page.getByRole('button', { name: /clear all/i }).click();
        const response = await clearResponse;
        await waitForAllLoadersToDisappear(page);

        expect(response.url()).not.toContain('resourceType=');
        expect(response.url()).not.toContain('category=');
        expect(response.url()).not.toContain('pageId=');
        expect(response.url()).not.toContain('status=');
        expect(response.url()).not.toContain('search=');
      });

      await test.step('Verify filter chips are gone', async () => {
        await expect(
          page.getByTestId('filter-selection-container')
        ).not.toBeVisible();
      });
    }
  );
});

test.describe(
  'Learning Resources E2E Flow',
  { tag: ['@Flow', '@Platform'] },
  () => {
    test('should create resource via UI and verify learning icon appears on target page', async ({
      page,
    }) => {
      const uniqueId = uuid();
      const resourceName = `PW_Create_E2E_${uniqueId}`;

      await test.step('Navigate to Learning Resources admin page', async () => {
        await goToLearningResourcesAdmin(page);
      });

      await test.step('Open add resource drawer and fill form', async () => {
        await page.getByTestId('create-resource').click();
        await expect(
          page.getByTestId('learning-resource-form-drawer')
        ).toBeVisible();

        await fillResourceForm(page, {
          resourceName,
          description: 'E2E test learning resource',
          type: 'Video',
          category: 'Discovery',
          context: 'Glossary',
          url: 'https://www.youtube.com/watch?v=DqIT4vWALGk',
          status: 'Active',
        });
      });

      await test.step('Save the resource and verify API response', async () => {
        const createResponse = page.waitForResponse(
          (r) =>
            r.url().includes('/api/v1/learning/resources') &&
            r.request().method() === 'POST'
        );
        await page.getByTestId('save-resource').click();
        await createResponse;

        await expect(
          page.getByTestId('learning-resource-form-drawer')
        ).not.toBeVisible();
        await waitForAllLoadersToDisappear(page);
      });

      await test.step('Navigate to Glossary and verify resource in learning drawer', async () => {
        await sidebarClick(page, SidebarItem.GLOSSARY);
        await waitForAllLoadersToDisappear(page);

        const learningIcon = page.getByTestId('learning-icon');
        await expect(learningIcon).toBeVisible();
        await learningIcon.click();

        const drawer = page.getByTestId('learning-drawer');
        await expect(drawer).toBeVisible();
        await scrollDrawerToShowResource(page, resourceName);
        await expect(drawer.getByText(resourceName)).toBeVisible();
        await page.keyboard.press('Escape');
      });
    });
  }
);
