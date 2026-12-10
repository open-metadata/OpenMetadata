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
import { Page, Response } from '@playwright/test';
import { migratedTo } from '../../constant/migration';
import { SidebarItem } from '../../constant/sidebar';
import { DatabaseSchemaClass } from '../../support/entity/DatabaseSchemaClass';
import { EntityTypeEndpoint } from '../../support/entity/Entity.interface';
import { TableClass } from '../../support/entity/TableClass';
import { expect, test } from '../../support/fixtures/base';
import { ClassificationClass } from '../../support/tag/ClassificationClass';
import { TagClass } from '../../support/tag/TagClass';
import { UserClass } from '../../support/user/UserClass';
import {
  clickIgnoringToasts,
  clickOutside,
  createNewPage,
  fillDescriptionBox,
  getDescriptionBox,
  NAME_VALIDATION_ERROR,
  redirectToHomePage,
  uuid,
} from '../../utils/common';
import {
  addMultiOwner,
  escapeESReservedCharacters,
  openClassificationTagPicker,
  removeOwner,
  waitForAllLoadersToDisappear,
} from '../../utils/entity';
import { clickBreadcrumbAncestor } from '../../utils/headerBreadcrumbUtils';
import { sidebarClick } from '../../utils/sidebar';
import {
  addTagToTableColumn,
  setTagDisabled,
  submitForm,
  validateForm,
} from '../../utils/tag';
import {
  waitForTaskCreateResponse,
  waitForTaskResolveResponse,
} from '../../utils/task';

const NEW_CLASSIFICATION = {
  name: `PlaywrightClassification-${uuid()}`,
  displayName: `PlaywrightClassification-${uuid()}`,
  description: 'This is the PlaywrightClassification',
};
const NEW_TAG = {
  name: `PlaywrightTag-${uuid()}`,
  displayName: `PlaywrightTag-${uuid()}`,
  renamedName: `PlaywrightTag-${uuid()}`,
  description: 'This is the PlaywrightTag',
  color: '#F14C75',
  icon: 'Cube01',
};
const tagFqn = `${NEW_CLASSIFICATION.name}.${NEW_TAG.name}`;

const permanentDeleteModal = async (page: Page, entity: string) => {
  await page.getByTestId('modal-footer').waitFor({ state: 'visible' });

  await expect(page.locator('[data-testid="modal-header"]')).toContainText(
    `Delete ${entity}`
  );

  await page.click('[data-testid="confirm-button"]');
};

// use the admin user to login
test.use({ storageState: 'playwright/.auth/admin.json' });

// The task flow tags the table's schema, so it owns one rather than tagging
// the shard's shared schema.
const table = new TableClass({ schema: new DatabaseSchemaClass() });
const classification = new ClassificationClass({
  provider: 'system',
});
const tag = new TagClass({
  classification: classification.data.name,
});

const classification1 = new ClassificationClass();
const tag1 = new TagClass({
  classification: classification1.data.name,
});
const user1 = new UserClass();

test.beforeAll(async ({ browser }) => {
  const { apiContext, afterAction } = await createNewPage(browser);
  await table.create(apiContext);
  await classification.create(apiContext);
  await classification1.create(apiContext);
  await tag.create(apiContext);
  await tag1.create(apiContext);
  await user1.create(apiContext);
  await afterAction();
});

test.afterAll(async ({ browser }) => {
  const { apiContext, afterAction } = await createNewPage(browser);
  await table.delete(apiContext);
  await classification.delete(apiContext);
  await classification1.delete(apiContext);
  await tag.delete(apiContext);
  await tag1.delete(apiContext);
  await user1.delete(apiContext);
  await afterAction();
});

test.beforeEach(async ({ page }) => {
  await redirectToHomePage(page);
});

// Stays in Playwright: a cross-page journey that applies the new tag to a table and through a real request-tags task on a schema.
test('Classification Page', async ({ page }) => {
  test.slow();

  await test.step('Should render basic elements on page', async () => {
    const getTags = page.waitForResponse('/api/v1/tags*');
    await sidebarClick(page, SidebarItem.TAGS);
    await getTags;

    await expect(
      page.locator('[data-testid="add-classification"]')
    ).toBeVisible();
    await expect(
      page.locator('[data-testid="add-new-tag-button"]')
    ).toBeVisible();
    await expect(page.locator('[data-testid="manage-button"]')).toBeVisible();
    await expect(
      page.locator('[data-testid="description-container"]')
    ).toBeVisible();
    await expect(page.locator('[data-testid="table"]')).toBeVisible();

    await expect(page.locator('thead > tr > th')).toHaveText([
      'Enabled',
      'Tag',
      'Display Name',
      'Usage',
      'Description',
      'Actions',
    ]);
  });

  await test.step('Disabled system tags should not render', async () => {
    const classificationResponse = page.waitForResponse(
      `/api/v1/tags?*parent=${classification.responseData.name}*`
    );
    await page
      .locator(`[data-testid="side-panel-classification"]`)
      .filter({ hasText: classification.responseData.displayName })
      .click();
    await classificationResponse;

    await page.click('[data-testid="manage-button"]');

    const disabledTag = page.waitForResponse('/api/v1/classifications/*');
    await page.click('[data-testid="enable-disable-title"]');
    await disabledTag;

    await expect(
      page.locator(
        `[data-testid="classification-${classification.responseData.name}"] [data-testid="disabled"]`
      )
    ).toBeVisible();

    await expect(
      page.locator('[data-testid="add-new-tag-button"]')
    ).toBeDisabled();

    // Verify that the "Add Domain" and "Add Owner" icon buttons are not visible
    // on both the Classification and Tag pages when Classification is disabled.

    await expect(page.getByTestId('add-domain')).not.toBeVisible();
    await expect(page.getByTestId('add-owner')).not.toBeVisible();

    const tagDetailResponseDisable = page.waitForResponse(
      (response) =>
        response.url().includes('/api/v1/tags') &&
        response.url().includes(tag.responseData.name) &&
        response.request().method() === 'GET'
    );
    await page.getByTestId(tag.responseData.name).click();
    await tagDetailResponseDisable;
    await waitForAllLoadersToDisappear(page);

    await expect(page.getByTestId('disabled')).toBeVisible();
    // The domain widget is lazy; until it mounts, not.toBeVisible passes vacuously.
    await expect(page.getByTestId('KnowledgePanel.Domain')).toContainText(
      /domain/i
    );
    await expect(page.getByTestId('add-domain')).not.toBeVisible();
    await expect(page.getByTestId('add-owner')).not.toBeVisible();

    // Check if the disabled Classification tag is not visible in the table
    await table.visitEntityPage(page);

    const disabledTrigger = page.locator(
      '[data-testid="classification-tags-0"] [data-testid="add-tag"]'
    );
    await openClassificationTagPicker(page, disabledTrigger);

    const tagResponse = page.waitForResponse(
      `/api/v1/search/query?q=*${encodeURIComponent(
        escapeESReservedCharacters(tag.responseData.displayName)
      )}*`
    );
    await page
      .getByTestId('classification-tag-picker-search')
      .fill(tag.responseData.displayName);
    await tagResponse;

    await expect(
      page.getByTestId(`tree-node-${tag.responseData.fullyQualifiedName}`)
    ).not.toBeVisible();

    await expect(page.getByText('No Tags are available')).toBeVisible();

    // Re-enable the disabled Classification
    await classification.visitPage(page);

    await page.click('[data-testid="manage-button"]');

    const enableTagResponse = page.waitForResponse('/api/v1/classifications/*');
    await page.click('[data-testid="enable-disable-title"]');
    await enableTagResponse;

    await expect(
      page.locator('[data-testid="add-new-tag-button"]')
    ).not.toBeDisabled();

    await expect(
      page.locator(
        `[data-testid="classification-${classification.responseData.name}"] [data-testid="disabled"]`
      )
    ).not.toBeVisible();

    // Verify that the "Add Domain" and "Add Owner" icon buttons are visible
    // on both the Classification and Tag pages when Classification is enabled.
    await expect(page.getByTestId('add-domain')).toBeVisible();
    await expect(page.getByTestId('add-owner')).toBeVisible();

    const tagDetailResponse = page.waitForResponse(
      (response) =>
        response.url().includes('/api/v1/tags') &&
        response.url().includes(tag.responseData.name) &&
        response.request().method() === 'GET'
    );
    await page.getByTestId(tag.responseData.name).click();
    await tagDetailResponse;
    await waitForAllLoadersToDisappear(page);

    await expect(page.getByTestId('disabled')).not.toBeVisible();
    await expect(page.getByTestId('add-domain')).toBeVisible();
    await expect(page.getByTestId('add-owner')).toBeVisible();

    /* This code test will be fix in this PR  https://github.com/open-metadata/OpenMetadata/pull/18333  */
    // await table.visitEntityPage(page);
    // await addTagToTableColumn(page, {
    //   tagName: tag.responseData.name,
    //   tagFqn: tag.responseData.fullyQualifiedName,
    //   tagDisplayName: tag.responseData.displayName,
    //   tableId: table.entityResponseData?.['id'],
    //   columnNumber: 1,
    //   rowName: 'shop_id numeric',
    // });
  });

  await test.step('Create classification with validation checks', async () => {
    await redirectToHomePage(page);
    await classification.visitPage(page);
    await page.click('[data-testid="add-classification"]');

    await expect(page.getByTestId('tags-form')).toBeVisible();

    await validateForm(page);

    await page
      .getByTestId('name')
      .getByRole('textbox')
      .fill(NEW_CLASSIFICATION.name);
    await page
      .getByTestId('displayName')
      .getByRole('textbox')
      .fill(NEW_CLASSIFICATION.displayName);
    await fillDescriptionBox(page, NEW_CLASSIFICATION.description);
    await page.click('[data-testid="mutually-exclusive-button"]');

    const createTagCategoryResponse = page.waitForResponse(
      'api/v1/classifications'
    );
    await submitForm(page);
    await createTagCategoryResponse;

    await expect(
      page.locator('[data-testid="modal-container"]')
    ).not.toBeVisible();
    await expect(
      page.locator('[data-testid="data-summary-container"]')
    ).toContainText(NEW_CLASSIFICATION.displayName);
  });

  await test.step('Create tag with validation checks', async () => {
    await page.click(`text=${NEW_CLASSIFICATION.displayName}`);

    await expect(
      page.locator('[data-testid="tags-left-panel"] [aria-current="page"]')
    ).toContainText(NEW_CLASSIFICATION.displayName);

    await page.click('[data-testid="add-new-tag-button"]');

    await expect(page.getByTestId('tags-form')).toBeVisible();

    await validateForm(page);
    await page.getByTestId('name').getByRole('textbox').fill(NEW_TAG.name);
    await page
      .getByTestId('displayName')
      .getByRole('textbox')
      .fill(NEW_TAG.displayName);
    await fillDescriptionBox(page, NEW_TAG.description);
    await page.getByTestId('icon-picker-btn').click();
    await page.getByRole('button', { name: NEW_TAG.icon }).click();
    await page
      .getByRole('button', { name: `Select color ${NEW_TAG.color}` })
      .click();

    const createTagResponse = page.waitForResponse('api/v1/tags');
    await submitForm(page);
    await createTagResponse;

    await expect(page.locator('[data-testid="table"]')).toContainText(
      NEW_TAG.name
    );
  });

  await test.step('Verify classification term count', async () => {
    // Find the classification in the left panel and verify term count
    const classificationElement = page
      .locator(`[data-testid="side-panel-classification"]`)
      .filter({ hasText: NEW_CLASSIFICATION.displayName });

    // Check if term count is displayed as (1) since we created one tag
    await expect(classificationElement).toContainText(
      `${NEW_CLASSIFICATION.displayName}1`
    );

    // Click on the classification to verify
    await classificationElement.click();

    // Verify the tag is listed
    await expect(page.locator('[data-testid="table"]')).toContainText(
      NEW_TAG.name
    );
  });

  await test.step(`Assign tag to table`, async () => {
    const columnResponse = page.waitForResponse(
      `/api/v1/tables/name/${table.entityResponseData?.['fullyQualifiedName']}/columns?*`
    );
    await table.visitEntityPage(page);
    const columnData = await columnResponse.then((res) => res.json());
    const { name, displayName } = NEW_TAG;

    await addTagToTableColumn(page, {
      tagName: name,
      tagFqn,
      tagDisplayName: displayName,
      columnNumber: 0,
      rowName: columnData.data?.[0]?.name,
    });
  });

  await test.step('Assign tag using Task & Suggestion flow to DatabaseSchema', async () => {
    const entity = table.schema;
    const tag = 'Personal';
    const assignee = 'admin';

    const databaseSchemaPage = page.waitForResponse(
      'api/v1/databaseSchemas/name/*'
    );
    const permissions = page.waitForResponse(
      'api/v1/permissions/databaseSchema/name/*'
    );
    // The schema crumb may auto-collapse into the breadcrumb overflow menu on
    // narrow viewports, so navigate through the overflow-aware helper.
    await clickBreadcrumbAncestor(page, entity.name);

    await databaseSchemaPage;
    await permissions;

    await page.click('[data-testid="request-entity-tags"]');

    await page.click('[data-testid="select-assignee"] input');
    const assigneeResponse = page.waitForResponse(
      '/api/v1/search/query?q=*&index=user*team*'
    );
    await page.keyboard.type(assignee);
    await page.click(`[data-testid="${assignee}"]`);
    await assigneeResponse;

    await clickOutside(page);

    const suggestTag = page.waitForResponse(
      'api/v1/search/query?q=*&index=tag*'
    );
    await page.click('[data-testid="tag-selector"]');
    await page.keyboard.type(tag);
    await suggestTag;
    await page.click('[data-testid="tag-PersonalData.Personal"]');
    await clickOutside(page);
    const taskCreated = waitForTaskCreateResponse(page);
    await page.click('[data-testid="submit-tag-request"]');
    await taskCreated;

    const acceptSuggestion = waitForTaskResolveResponse(page);

    await clickIgnoringToasts(page.getByTestId('approve-button').first());
    await acceptSuggestion;
    await page.click('[data-testid="table"]');

    const databaseSchemasPage = page.waitForResponse(
      'api/v1/databaseSchemas/name/*'
    );
    await page.reload();
    await databaseSchemasPage;

    await waitForAllLoadersToDisappear(page);

    await expect(page.locator('[data-testid="tags-container"]')).toContainText(
      tag
    );

    await openClassificationTagPicker(page, page.getByTestId('edit-button'));

    const searchRemove = page.waitForResponse(
      `/api/v1/search/query?q=*${encodeURIComponent('Personal')}*`
    );
    await page.getByTestId('classification-tag-picker-search').fill('Personal');
    await searchRemove;

    await page.getByTestId('tree-node-PersonalData.Personal').click();

    await page.getByTestId('update-btn').waitFor({ state: 'visible' });

    const removeTags = page.waitForResponse(
      (response) =>
        response.request().method() === 'PATCH' &&
        response.url().includes('/api/v1/databaseSchemas/')
    );
    await expect(page.getByTestId('update-btn')).toBeEnabled();
    await page.getByTestId('update-btn').click();
    await removeTags;
  });

  await test.step('Delete tag', async () => {
    const getTags = page.waitForResponse('/api/v1/tags*');
    await sidebarClick(page, SidebarItem.TAGS);
    await getTags;
    const classificationResponse = page.waitForResponse(
      `/api/v1/tags?*parent=${encodeURIComponent(NEW_CLASSIFICATION.name)}*`
    );
    await page
      .locator(`[data-testid="side-panel-classification"]`)
      .filter({ hasText: NEW_CLASSIFICATION.displayName })
      .click();
    await classificationResponse;

    await expect(
      page.locator('[data-testid="tags-left-panel"] [aria-current="page"]')
    ).toContainText(NEW_CLASSIFICATION.displayName);

    await expect(page.locator('[data-testid="table"]')).toContainText(
      NEW_TAG.name
    );

    await page.click('[data-testid="table"] [data-testid="delete-tag"]');
    await page.getByTestId('confirm-button').waitFor({ state: 'visible' });
    const deleteTag = page.waitForResponse(
      (response) =>
        response.request().method() === 'DELETE' &&
        response.url().includes('/api/v1/tags/')
    );
    await permanentDeleteModal(page, NEW_TAG.name);
    await deleteTag;

    await expect(
      page.locator('[data-testid="empty-placeholder"]')
    ).toBeVisible();

    // Verify term count is now 0 after deleting the tag
    await page.reload();

    await waitForAllLoadersToDisappear(page);

    await expect(
      page.getByTestId('side-panel-classification').filter({ visible: true })
    ).not.toHaveCount(0);

    // Find the classification and verify term count is 0
    const classificationElement = page
      .locator(`[data-testid="side-panel-classification"]`)
      .filter({ hasText: NEW_CLASSIFICATION.displayName });

    // Check if term count is displayed as (0) since we deleted the tag
    await expect(classificationElement).toContainText(
      `${NEW_CLASSIFICATION.displayName}0`
    );
  });

  await test.step('Remove classification', async () => {
    await expect(page.getByTestId('entity-header-display-name')).toContainText(
      NEW_CLASSIFICATION.displayName
    );

    await page.click('[data-testid="manage-button"]');

    await page.click('[data-testid="delete-button"]');

    const deleteClassification = page.waitForResponse(
      (response) =>
        response.request().method() === 'DELETE' &&
        response.url().includes('/api/v1/classifications/')
    );
    await page.click('[data-testid="confirm-button"]');
    await deleteClassification;

    await expect(
      page
        .locator('[data-testid="data-summary-container"]')
        .filter({ hasText: NEW_CLASSIFICATION.name })
    ).not.toBeVisible();
  });
});

test(
  'Search tag using classification display name should work',
  migratedTo.javaIT(
    'TagResourceIT#search_tagIndex_findsATagByItsClassificationDisplayName'
  ),
  async ({ page }) => {
    const displayNameToSearch = tag.responseData.classification.displayName;

    await table.visitEntityPage(page);

    // The picker loads its tag list on first open, so this is the open's own request.
    const initialQueryResponse = page.waitForResponse(
      '/api/v1/search/query?q=*index=tag*'
    );

    const displayNameTrigger = page
      .getByTestId('KnowledgePanel.Tags')
      .getByTestId('tags-container')
      .getByTestId('add-tag')
      .first();

    await openClassificationTagPicker(page, displayNameTrigger);

    expect((await initialQueryResponse).status()).toBe(200);

    const tagSearchResponse = page.waitForResponse(
      `/api/v1/search/query?q=*${encodeURIComponent(
        escapeESReservedCharacters(displayNameToSearch)
      )}*`
    );

    // Enter the display name in the search box
    await page
      .getByTestId('classification-tag-picker-search')
      .fill(displayNameToSearch);

    const response = await tagSearchResponse;
    const searchResults = await response.json();

    // Verify that we got search results
    expect(searchResults.hits.hits.length).toBeGreaterThan(0);

    // Verify that the classification display name is shown in search input
    await expect(
      page.getByTestId('classification-tag-picker-search')
    ).toHaveValue(displayNameToSearch);

    // Verify that the tag with matching display name is shown in the tree
    await expect(
      page.getByTestId(`tree-node-${tag.responseData.fullyQualifiedName}`)
    ).toBeVisible();

    // Verify the tag is selectable in the tree
    await expect(
      page.getByTestId(`tree-node-${tag.responseData.fullyQualifiedName}`)
    ).toBeVisible();
  }
);

test(
  'Verify system classification term counts',
  migratedTo.split(
    'src/test/browser/tags/ClassificationPage.browser.test.tsx',
    'ClassificationResourceIT#list_withTermCount_countsTheSeededSystemTags'
  ),
  async ({ page }) => {
    const classificationsResponse = page.waitForResponse(
      (response) =>
        response.url().includes('/api/v1/classifications') &&
        response.url().includes('fields=termCount')
    );

    const getTags = page.waitForResponse('/api/v1/tags*');
    await sidebarClick(page, SidebarItem.TAGS);
    await getTags;

    await classificationsResponse;

    await expect(
      page.getByTestId('side-panel-classification').filter({ visible: true })
    ).not.toHaveCount(0);

    // Get all classification elements
    const classificationElements = await page
      .locator('[data-testid="side-panel-classification"]')
      .all();

    // Find and verify Tier classification
    let tierFound = false;
    let piiFound = false;

    for (const element of classificationElements) {
      const text = await element.textContent();
      const filterCountText = await element
        .getByTestId('filter-count')
        .textContent();
      const filterCount = parseInt(filterCountText?.trim() || '0', 10);
      if (text?.includes('Tier') && filterCount > 0) {
        tierFound = true;
      }
      if (text?.includes('PII') && filterCount > 0) {
        piiFound = true;
      }
    }

    expect(tierFound).toBeTruthy();
    expect(piiFound).toBeTruthy();

    // Alternative: verify specific classifications have the expected count
    const tierElement = page
      .locator('[data-testid="side-panel-classification"]')
      .filter({ hasText: 'Tier' });

    const tierCountText = await tierElement
      .getByTestId('filter-count')
      .textContent();
    const tierCount = parseInt(tierCountText?.trim() || '0');

    expect(tierCount).toBeGreaterThanOrEqual(5);

    const piiElement = page
      .locator('[data-testid="side-panel-classification"]')
      .filter({ hasText: 'PII' });

    const piiCountText = await piiElement
      .getByTestId('filter-count')
      .textContent();
    const piiCount = parseInt(piiCountText?.trim() || '0');

    expect(piiCount).toBeGreaterThanOrEqual(3);
  }
);

test(
  'Verify Owner Add Delete',
  migratedTo.split(
    'src/test/browser/tags/ClassificationPage.browser.test.tsx',
    'TagResourceIT#patch_classificationOwner_isInheritedByItsExistingTags'
  ),
  async ({ page }) => {
    await classification1.visitPage(page);
    const OWNER1 = user1.getUserDisplayName();

    await addMultiOwner({
      page,
      ownerNames: [OWNER1],
      activatorBtnDataTestId: 'add-owner',
      resultTestId: 'classification-owner-name',
      endpoint: EntityTypeEndpoint.Classification,
      isSelectableInsideForm: false,
      type: 'Users',
    });

    await page.getByTestId(tag1.data.name).click();

    await expect(
      page.locator(`[data-testid="owner-link"]`).getByTestId(OWNER1)
    ).toBeVisible();

    await classification1.visitPage(page);

    await removeOwner({
      page,
      endpoint: EntityTypeEndpoint.Classification,
      ownerName: OWNER1,
      type: 'Users',
      dataTestId: 'classification-owner-name',
    });
  }
);

test(
  'Disabled tag should not allow adding assets from Assets tab',
  migratedTo.browser('src/test/browser/tags/TagPage.browser.test.tsx'),
  async ({ browser, page }) => {
    const { apiContext, afterAction } = await createNewPage(browser);

    try {
      // Disable the tag via API
      await setTagDisabled(apiContext, tag1.responseData.id, true);

      // Visit the disabled tag page
      await tag1.visitPage(page);

      await waitForAllLoadersToDisappear(page.getByTestId('tags-container'));

      // Verify the disabled badge is visible
      await expect(page.getByTestId('disabled')).toBeVisible();

      // Go to Assets tab
      await page.getByTestId('assets').click();

      // Verify the "Add Assets" button is NOT visible for disabled tag
      await expect(
        page.getByTestId('data-classification-add-button')
      ).not.toBeVisible();
    } finally {
      // Re-enable the tag for cleanup
      await setTagDisabled(apiContext, tag1.responseData.id, false);
      await afterAction();
    }
  }
);

test(
  'Adds one tag and removes another in the same save preserves appliedBy on the kept tag',
  migratedTo.split(
    'src/test/browser/tags/TagPickerSave.browser.test.tsx',
    'TableResourceIT#patch_addOneTagRemoveAnother_keepsAppliedByOnTheKeptTag'
  ),
  async ({ browser, page }) => {
    const { apiContext, afterAction } = await createNewPage(browser);
    const fixtureTable = new TableClass();
    const addedTag = new TagClass({ classification: classification.data.name });

    try {
      await fixtureTable.create(apiContext);
      await addedTag.create(apiContext);

      const keptTagFqn = tag.responseData.fullyQualifiedName;
      const removedTagFqn = tag1.responseData.fullyQualifiedName;
      const addedTagFqn = addedTag.responseData.fullyQualifiedName;

      await fixtureTable.patch({
        apiContext,
        patchData: [
          {
            op: 'add',
            path: '/tags',
            value: [
              {
                tagFQN: keptTagFqn,
                source: 'Classification',
                labelType: 'Manual',
                state: 'Confirmed',
              },
              {
                tagFQN: removedTagFqn,
                source: 'Classification',
                labelType: 'Manual',
                state: 'Confirmed',
              },
            ],
          },
        ],
      });

      const seededResponse = await apiContext.get(
        `/api/v1/tables/${fixtureTable.entityResponseData?.id}?fields=tags`
      );
      const seededBody = await seededResponse.json();
      const seededKept = (
        seededBody.tags as { tagFQN: string; appliedBy?: string }[]
      ).find((t) => t.tagFQN === keptTagFqn);

      expect(seededKept?.appliedBy).toBeTruthy();

      await fixtureTable.visitEntityPage(page);

      const tagsPanel = page
        .getByTestId('KnowledgePanel.Tags')
        .getByTestId('tags-container');

      await expect(tagsPanel.getByTestId(`tag-${keptTagFqn}`)).toBeVisible();
      await expect(tagsPanel.getByTestId(`tag-${removedTagFqn}`)).toBeVisible();

      await openClassificationTagPicker(
        page,
        tagsPanel.getByTestId('edit-button').first()
      );

      // Search for and uncheck the tag to remove
      const searchRemove = page.waitForResponse(
        (response) =>
          response.url().includes('/api/v1/search/query') &&
          response
            .url()
            .includes(
              encodeURIComponent(escapeESReservedCharacters(removedTagFqn))
            ) &&
          response.request().method() === 'GET'
      );
      await page
        .getByTestId('classification-tag-picker-search')
        .fill(removedTagFqn);
      await searchRemove;
      await page.getByTestId(`tree-node-${removedTagFqn}`).click();

      // Now search for and select the tag to add
      const searchAdd = page.waitForResponse(
        (response) =>
          response.url().includes('/api/v1/search/query') &&
          response
            .url()
            .includes(
              encodeURIComponent(escapeESReservedCharacters(addedTag.data.name))
            )
      );
      await page
        .getByTestId('classification-tag-picker-search')
        .fill(addedTag.data.name);
      await searchAdd;
      await page.getByTestId(`tree-node-${addedTagFqn}`).click();

      await page.getByTestId('update-btn').waitFor({ state: 'visible' });

      const patchResponse = page.waitForResponse(
        (response) =>
          response.url().includes('/api/v1/tables/') &&
          response.request().method() === 'PATCH'
      );

      await expect(page.getByTestId('update-btn')).toBeEnabled();
      await page.getByTestId('update-btn').click();

      const response = await patchResponse;

      expect(response.status()).toBe(200);

      const patchedTable = await response.json();
      const patchedTags = (patchedTable.tags ?? []) as {
        tagFQN: string;
        appliedBy?: string;
      }[];
      const patchedFqns = patchedTags.map((t) => t.tagFQN);

      expect(patchedFqns).toContain(keptTagFqn);
      expect(patchedFqns).toContain(addedTagFqn);
      expect(patchedFqns).not.toContain(removedTagFqn);

      const survivingTag = patchedTags.find((t) => t.tagFQN === keptTagFqn);

      expect(survivingTag?.appliedBy).toBe(seededKept?.appliedBy);

      await expect(tagsPanel.getByTestId(`tag-${keptTagFqn}`)).toBeVisible();
      await expect(tagsPanel.getByTestId(`tag-${addedTagFqn}`)).toBeVisible();
      await expect(
        tagsPanel.getByTestId(`tag-${removedTagFqn}`)
      ).not.toBeVisible();
    } finally {
      await addedTag.delete(apiContext);
      await fixtureTable.delete(apiContext);
      await afterAction();
    }
  }
);

test(
  'Should reject double-colon tag names and allow creating and editing colon-separated tag names (#37908)',
  migratedTo.split(
    'src/test/browser/tags/ClassificationPage.browser.test.tsx',
    'TagResourceIT#post_colonSeparatedName_isCreatedReadAndEdited_doubleColonIsRefused'
  ),
  async ({ browser, page }) => {
    const { apiContext, afterAction } = await createNewPage(browser);
    const isolatedClassification = new ClassificationClass();
    const colonTagName = `ABC:DEF/SC:${uuid()}`;
    const initialDescription = 'Initial description for colon-separated tag';
    const updatedDescription = 'Updated description for colon-separated tag';

    try {
      await isolatedClassification.create(apiContext);
      await isolatedClassification.visitPage(page);

      const classificationName =
        isolatedClassification.responseData.name ??
        isolatedClassification.data.name;
      const isClassificationTagsRefresh = (response: Response) =>
        response.url().includes('/api/v1/tags') &&
        response.request().method() === 'GET' &&
        decodeURIComponent(response.url()).includes(
          `parent=${classificationName}`
        );

      const tagFormDrawer = page.getByTestId('tag-form-drawer');
      const nameInput = tagFormDrawer.getByTestId('name').getByRole('textbox');

      await test.step('Reject double-colon tag name on Add Tag form', async () => {
        await page.getByTestId('add-new-tag-button').click();
        await expect(tagFormDrawer).toBeVisible();

        await nameInput.fill('ABC::DEF');
        await fillDescriptionBox(tagFormDrawer, initialDescription);
        await submitForm(page);

        await expect(
          tagFormDrawer.getByText(NAME_VALIDATION_ERROR)
        ).toBeVisible();
        await expect(tagFormDrawer).toBeVisible();
      });

      await test.step('Create colon-separated tag name via Add Tag form', async () => {
        await nameInput.clear();
        await nameInput.fill(colonTagName);

        const createTagResponse = page.waitForResponse(
          (response) =>
            response.url().includes('/api/v1/tags') &&
            response.request().method() === 'POST'
        );
        const refreshTagsResponse = page.waitForResponse(
          isClassificationTagsRefresh
        );
        await submitForm(page);

        const createdResponse = await createTagResponse;
        expect(createdResponse.status()).toBe(201);
        expect((await refreshTagsResponse).status()).toBe(200);

        await expect(tagFormDrawer).toBeHidden();
        await expect(
          page.getByTestId('table').getByTestId(colonTagName)
        ).toBeVisible();
      });

      await test.step('Edit colon-separated tag description via TagFormDrawer', async () => {
        const tagRow = page
          .getByTestId('table')
          .locator('tbody tr')
          .filter({ has: page.getByTestId(colonTagName) });

        await tagRow.getByTestId('edit-button').click();
        await expect(tagFormDrawer).toBeVisible();
        await expect(nameInput).toHaveValue(colonTagName);

        const editor = getDescriptionBox(tagFormDrawer);
        await expect(editor).toHaveCount(1);
        await editor.clear();
        await editor.fill(updatedDescription);

        const patchTagResponse = page.waitForResponse(
          (response) =>
            response.url().includes('/api/v1/tags/') &&
            response.request().method() === 'PATCH'
        );
        const refreshTagsResponse = page.waitForResponse(
          isClassificationTagsRefresh
        );
        await submitForm(page);

        const patchedResponse = await patchTagResponse;
        expect(patchedResponse.status()).toBe(200);
        expect((await refreshTagsResponse).status()).toBe(200);

        await expect(tagFormDrawer).toBeHidden();
        await expect(tagRow).toContainText(updatedDescription);
      });

      await test.step('Navigate to TagPage for the created tag and verify GET by encoded FQN succeeds', async () => {
        const tagDetailResponse = page.waitForResponse(
          (response) =>
            response.url().includes('/api/v1/tags/name/') &&
            response.request().method() === 'GET' &&
            decodeURIComponent(response.url()).includes(colonTagName)
        );
        await page.getByTestId('table').getByTestId(colonTagName).click();

        expect((await tagDetailResponse).status()).toBe(200);
        await waitForAllLoadersToDisappear(page);

        await expect(page.getByTestId('entity-header-name')).toContainText(
          colonTagName
        );
        await expect(page.getByTestId('viewer-container')).toContainText(
          updatedDescription
        );
      });
    } finally {
      try {
        if (isolatedClassification.responseData?.id) {
          await isolatedClassification.delete(apiContext);
        }
      } finally {
        await afterAction();
      }
    }
  }
);
