/*
 *  Copyright 2026 Collate.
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

import { expect } from '@playwright/test';
import cryptoRandomString from 'crypto-random-string-with-promisify-polyfill';
import { EXTENDED_TEST_TIMEOUT } from '../../constant/common';
import { SidebarItem } from '../../constant/sidebar';
import { DataProduct } from '../../support/domain/DataProduct';
import { Domain } from '../../support/domain/Domain';
import { EntityTypeEndpoint } from '../../support/entity/Entity.interface';
import { KnowledgeCenterResponseDataType } from '../../support/entity/KnowledgeCenter.interface';
import { KnowledgeCenterClass } from '../../support/entity/KnowledgeCenterClass';
import { TableClass } from '../../support/entity/TableClass';
import { TopicClass } from '../../support/entity/TopicClass';
import { ClassificationClass } from '../../support/tag/ClassificationClass';
import { TagClass } from '../../support/tag/TagClass';
import { UserClass } from '../../support/user/UserClass';
import { okJson } from '../../utils/apiResponse';
import {
  clickIgnoringToasts,
  createNewPage,
  getApiContext,
  redirectToHomePage,
  resolveDescriptionBox,
  uuid,
} from '../../utils/common';
import {
  ARTICLES_URL,
  ARTICLE_DESCRIPTION,
  assertArticleEditorSaved,
  blockArticleAutoSave,
  cleanupCurrentArticle,
  createArticleFromButton,
  createArticleViaApi,
  createMemoryViaApi,
  deleteArticleByFqn,
  expectMemoryExtractionOff,
  expectMemoryExtractionOffTooltip,
  getArticleFqnFromUrl,
  getLoggedInUser,
  getMemoryStatus,
  MEMORIES_API,
  navigateToArticle,
  navigateToArticles,
  navigateToDashboard,
  QUICK_LINK_DESCRIPTION,
  QUICK_LINK_URL,
  readDraftStore,
  scrollHierarchyToNode,
  scrollListingToCard,
  verifyArticleSearch,
  waitForArticleInFollows,
  waitForArticleSearchResponse,
  waitForArticleSettled,
  waitForDraftPersisted,
  waitForDraftSyncedIntoEditor,
  waitForRecentlyViewed,
} from '../../utils/ContextCenterUtil';
import {
  addMultiOwner,
  visitEntityPage,
  waitForAllLoadersToDisappear,
} from '../../utils/entity';
import {
  addTitle,
  createMentionInConversation,
  createQuickLink,
  deletePage,
  toggleKnowledgePageBookmark,
  updateBody,
  updateQuickLink,
  updateTags,
  verifyNotificationAndClick,
  waitForAutoSave,
} from '../../utils/KnowledgeCenter';
import { waitForSearchIndexed } from '../../utils/polling';
import { sidebarClick } from '../../utils/sidebar';
import { waitForResponseWithStatus } from '../../utils/waitHelpers';
import { test } from '../fixtures/pages';
import { navigateToKCEntity } from '../Utils/ExplorePageRightPanelUtils';
import {
  runAdvancedBlocksTest,
  runContentPersistenceTest,
  runEditorOperationsTest,
  runNestedListsTest,
  runSlashCommandsAndBasicBlocksTest,
  runTextFormattingTest,
} from './KnowledgeCenterTextEditor.common';

const RELATED_QUICK_LINK_URL = 'https://docs.open-metadata.org';
const UPDATED_QUICK_LINK_URL = 'https://docs.open-metadata.org/quick-link';
const MIN_CARDS = 10;

let DRAFT_ARTICLE_A_DISPLAY_NAME: string;
let DRAFT_ARTICLE_B_DISPLAY_NAME: string;

let articleEntity: KnowledgeCenterClass;
// Unique part of the article's title: searching the whole title also matches
// every newer "CC Article" from other workers (see verifyArticleSearch). Letters
// only: the page index fuzzy-matches ngrams, and digit grams match thousands of
// pages, pushing this beforeAll-created article off the first "Recently updated" page.
let articleSearchTerm: string;
let articleTagClassification: ClassificationClass;
let articleTags: TagClass[] = [];
let quickLinkTitle = '';
let quickLinkName = '';
let listKnowledgeCenter: KnowledgeCenterClass;
let editorKnowledgeCenter: KnowledgeCenterClass;
let dataConsumerEditorKnowledgeCenter: KnowledgeCenterClass;
let dataStewardEditorKnowledgeCenter: KnowledgeCenterClass;
let relatedKnowledgeCenter: KnowledgeCenterClass;
let dataAsset: TopicClass;
let tableAsset: TableClass;
let user: UserClass;
let domain: Domain;
let dataProduct: DataProduct;
let draftArticleA: KnowledgeCenterResponseDataType;
let draftArticleB: KnowledgeCenterResponseDataType;

test.use({ storageState: 'playwright/.auth/admin.json' });

test.describe('Context Center Articles', () => {
  test.beforeAll(async ({ browser }) => {
    test.setTimeout(EXTENDED_TEST_TIMEOUT);
    const { apiContext, afterAction } = await createNewPage(browser);
    DRAFT_ARTICLE_A_DISPLAY_NAME = `Draft Persist A ${uuid()}`;
    DRAFT_ARTICLE_B_DISPLAY_NAME = `Draft Persist B ${uuid()}`;

    articleSearchTerm = cryptoRandomString({
      length: 8,
      characters: 'abcdefghijklmnopqrstuvwxyz',
    });
    articleEntity = new KnowledgeCenterClass({
      displayName: `CC Article ${articleSearchTerm}`,
      name: `cc_article_${uuid()}`,
      description: ARTICLE_DESCRIPTION,
    });
    await articleEntity.create(apiContext);
    await articleEntity.patch(apiContext, [
      {
        op: 'replace',
        path: '/displayName',
        value: articleEntity.data.displayName,
      },
      { op: 'replace', path: '/description', value: ARTICLE_DESCRIPTION },
    ]);

    articleTagClassification = new ClassificationClass({
      name: `cc_classification_${uuid()}`,
    });
    await articleTagClassification.create(apiContext);
    articleTags = [1, 2, 3].map(
      (index) =>
        new TagClass({
          classification: articleTagClassification.data.name,
          name: `cc_tag_${index}_${uuid()}`,
        })
    );
    await Promise.all(articleTags.map((tag) => tag.create(apiContext)));
    await articleEntity.patch(apiContext, [
      {
        op: 'add',
        path: '/tags',
        value: articleTags.map((tag) => ({
          tagFQN: tag.responseData.fullyQualifiedName,
        })),
      },
    ]);

    quickLinkTitle = `CC QuickLink ${uuid()}`;
    quickLinkName = `cc_quicklink_${uuid()}`;
    await apiContext.post('/api/v1/contextCenter/pages', {
      data: {
        name: quickLinkName,
        displayName: quickLinkTitle,
        description: QUICK_LINK_DESCRIPTION,
        pageType: 'QuickLink',
        page: {
          url: QUICK_LINK_URL,
          publicationDate: Date.now(),
          relatedArticles: [],
        },
      },
    });

    listKnowledgeCenter = new KnowledgeCenterClass();
    editorKnowledgeCenter = new KnowledgeCenterClass();
    dataConsumerEditorKnowledgeCenter = new KnowledgeCenterClass();
    dataStewardEditorKnowledgeCenter = new KnowledgeCenterClass();
    tableAsset = new TableClass();
    dataAsset = new TopicClass();
    user = new UserClass();
    domain = new Domain();
    dataProduct = new DataProduct([domain]);
    relatedKnowledgeCenter = new KnowledgeCenterClass(
      {},
      undefined,
      tableAsset
    );

    await user.create(apiContext);
    await tableAsset.create(apiContext);
    await dataAsset.create(apiContext);
    await domain.create(apiContext);
    await dataProduct.create(apiContext);
    await listKnowledgeCenter.create(apiContext, MIN_CARDS);
    await editorKnowledgeCenter.create(apiContext, 6);
    await dataConsumerEditorKnowledgeCenter.create(apiContext, 6);
    await dataStewardEditorKnowledgeCenter.create(apiContext, 6);
    await relatedKnowledgeCenter.create(apiContext, 15);

    draftArticleA = await createArticleViaApi(apiContext, {
      displayName: DRAFT_ARTICLE_A_DISPLAY_NAME,
      description: 'Original description for draft article A',
    });

    draftArticleB = await createArticleViaApi(apiContext, {
      displayName: DRAFT_ARTICLE_B_DISPLAY_NAME,
      description: 'Original description for draft article B',
    });

    await Promise.all([
      waitForSearchIndexed(
        apiContext,
        articleEntity.responseData.fullyQualifiedName,
        'page'
      ),
      waitForSearchIndexed(
        apiContext,
        draftArticleA.fullyQualifiedName,
        'page'
      ),
      waitForSearchIndexed(
        apiContext,
        draftArticleB.fullyQualifiedName,
        'page'
      ),
      waitForArticleSettled(apiContext, draftArticleA.id),
      waitForArticleSettled(apiContext, draftArticleB.id),
    ]);

    await afterAction();
  });

  test.beforeEach(async ({ page }) => {
    await redirectToHomePage(page);
  });

  test('Empty article can be deleted immediately without polluting the list', async ({
    page,
  }) => {
    await navigateToArticles(page);

    const createResPromise = page.waitForResponse(
      '/api/v1/contextCenter/pages'
    );
    await createArticleFromButton(page);
    const createRes = await createResPromise;
    expect(createRes.status()).toBe(201);

    await expect(page).toHaveURL(/\/context-center\/articles\//);
    await expect(page.getByTestId('entity-header-display-name')).toHaveValue(
      ''
    );

    const fqn = getArticleFqnFromUrl(page);
    await deletePage(page, false, fqn);

    await expect(page).toHaveURL(/\/context-center\/articles$/);
    await expect(page.getByTestId('knowledge-card-Untitled')).not.toBeVisible();
  });

  test('Article list basics and creation entrypoints', async ({ page }) => {
    await test.step('dashboard create article redirects to detail page', async () => {
      await navigateToDashboard(page);

      const createResPromise = page.waitForResponse(
        '/api/v1/contextCenter/pages'
      );
      await createArticleFromButton(page);
      const createRes = await createResPromise;

      expect(createRes.status()).toBe(201);
      await expect(page).toHaveURL(/\/context-center\/articles\//);
      await expect(
        page.getByTestId('entity-header-display-name')
      ).toBeVisible();
      await cleanupCurrentArticle(page);
    });

    await test.step('dashboard view all articles opens article list', async () => {
      await navigateToDashboard(page);
      await page
        .getByTestId('article-detail-card')
        .getByRole('button', { name: 'View All Articles' })
        .click();

      await expect(page).toHaveURL(/\/context-center\/articles/);
    });

    await test.step('articles page renders header and create menu', async () => {
      await navigateToArticles(page);

      const header = page.getByTestId('context-center-header');
      await expect(header).toBeVisible();
      await expect(header.getByTestId('breadcrumb')).toBeVisible();
      await expect(header.getByRole('heading')).toContainText('Articles');

      await page.getByTestId('create-knowledge-page-btn').click();
      await expect(page.getByTestId('create-article-btn')).toBeVisible();
      await expect(page.getByTestId('create-quick-link-btn')).toBeVisible();
    });

    await test.step('articles list create article redirects to detail page', async () => {
      await navigateToArticles(page);

      const createResPromise = page.waitForResponse(
        '/api/v1/contextCenter/pages'
      );
      await createArticleFromButton(page);
      const createRes = await createResPromise;

      expect(createRes.status()).toBe(201);
      await expect(page).toHaveURL(/\/context-center\/articles\//);
      await expect(
        page.getByTestId('entity-header-display-name')
      ).toBeVisible();
      await cleanupCurrentArticle(page);
    });
  });

  test('Article listing search filters, clears, and shows empty state', async ({
    page,
  }) => {
    await navigateToArticles(page);

    const searchInput = await verifyArticleSearch(
      page,
      articleEntity.responseData.displayName,
      articleSearchTerm
    );
    await scrollListingToCard(page, articleEntity.responseData.displayName);

    const noMatchTerm = 'zzznomatchzzz_playwright';
    const noMatchSearchResPromise = waitForArticleSearchResponse(
      page,
      noMatchTerm
    );
    await searchInput.fill(noMatchTerm);
    const noMatchSearchRes = await noMatchSearchResPromise;
    expect(noMatchSearchRes.status()).toBe(200);
    await expect(page.getByText('No matching results')).toBeVisible();

    await searchInput.clear();
    await waitForAllLoadersToDisappear(page);
    await expect(searchInput).toHaveValue('');
    await expect(page.getByText('No matching results')).not.toBeVisible();
    await expect(
      page
        .getByTestId('knowledge-page-listing')
        .locator('[data-testid^="knowledge-card-"]')
        .filter({ visible: true })
    ).not.toHaveCount(0);
  });

  test('Global search and Explore Knowledge Center filter navigate to articles', async ({
    page,
  }) => {
    await test.step('global search opens article detail page', async () => {
      await visitEntityPage({
        page,
        searchTerm: articleEntity.responseData.fullyQualifiedName,
        dataTestId: `${articleEntity.responseData.fullyQualifiedName}-${articleEntity.responseData.fullyQualifiedName}`,
      });

      await expect(
        page.locator('[data-testid="entity-header-display-name"]')
      ).toHaveValue(articleEntity.responseData.displayName);
    });

    await test.step('Explore Knowledge Center filter returns results', async () => {
      await sidebarClick(page, SidebarItem.EXPLORE);
      await waitForAllLoadersToDisappear(page);

      await expect(
        page.getByTestId('explore-tree-title-Context Center')
      ).toContainText('Context Center');

      await page
        .getByTestId('explore-tree')
        .getByRole('row')
        .filter({ has: page.getByTestId('explore-tree-title-Context Center') })
        .getByTestId('tree-expand-btn')
        .click();

      await expect(
        page.getByTestId('explore-tree-title-Articles')
      ).toContainText('Articles');

      const apiRes = page.waitForResponse(
        '/api/v1/search/query?q=&index=dataAsset*'
      );

      await page.getByTestId('explore-tree-title-Articles').click();
      const response = await apiRes;
      const responseData = await response.json();

      expect(responseData.hits.total.value).toBeGreaterThan(0);
      await expect(
        page.getByTestId('search-dropdown-Data Assets')
      ).toContainText('Data Assets');
      await expect(page.getByTestId('filter-count-badge')).toHaveText('1');
      await expect(
        page.getByTestId('search-error-placeholder')
      ).not.toBeVisible();
    });
  });

  test('Article tags added on the article page are visible in the Explore right-panel summary', async ({
    page,
    browser,
  }) => {
    const { apiContext: setupContext, afterAction: setupAfterAction } =
      await createNewPage(browser);
    const article = await createArticleViaApi(setupContext, {
      displayName: `CC Tag Panel Article ${uuid()}`,
      name: `cc_tag_panel_article_${uuid()}`,
    });
    await setupAfterAction();

    const tagDisplayName = 'Article';
    const tagFqn = 'KnowledgeCenter.Article';

    try {
      await test.step('Add tag to article via the article page', async () => {
        await navigateToArticle(page, article.fullyQualifiedName);
        await updateTags(page, { tag: tagDisplayName, tagFqn });
      });

      await test.step('Wait for search index to reflect the update', async () => {
        const { apiContext, afterAction } = await getApiContext(page);
        await waitForSearchIndexed(
          apiContext,
          article.fullyQualifiedName,
          'page'
        );
        await afterAction();
      });

      await test.step('Verify tag is visible in Explore right-panel summary', async () => {
        await navigateToKCEntity(page, article.displayName);

        const summaryPanel = page.locator(
          '[data-testid="entity-summary-panel-container"]'
        );
        await expect(
          summaryPanel
            .locator('.tags-section, [class*="tags"]')
            .getByText(tagDisplayName)
        ).toBeVisible();
      });
    } finally {
      const { apiContext: cleanupContext, afterAction: cleanupAfterAction } =
        await createNewPage(browser);
      await deleteArticleByFqn(cleanupContext, article.fullyQualifiedName);
      await cleanupAfterAction();
    }
  });

  test('Quick link lifecycle validates, creates, edits, and deletes from card', async ({
    page,
  }) => {
    test.slow();
    // Our own tag, indexed before use: the seeded KnowledgeCenter.QuickLink is
    // only searchable if the CI fixture's tag index is complete, and a fixture
    // snapshotted mid-reindex (Oct 25) dropped it, failing every attempt.
    const quickLinkTag = new TagClass({
      classification: articleTagClassification.data.name,
    });
    const { apiContext, afterAction } = await getApiContext(page);
    try {
      await quickLinkTag.create(apiContext);
      await waitForSearchIndexed(
        apiContext,
        quickLinkTag.responseData.fullyQualifiedName,
        'tag'
      );
    } finally {
      await afterAction();
    }

    const testQuickLink = {
      displayName: `CC QL Test ${uuid()}`,
      updatedDisplayName: `CC QL Test Updated ${uuid()}`,
      description: 'Quick link created from Playwright modal',
      updatedDescription: 'Quick link updated from Playwright modal',
      url: RELATED_QUICK_LINK_URL,
      updatedUrl: UPDATED_QUICK_LINK_URL,
      tag: quickLinkTag.data.displayName,
      tagFqn: quickLinkTag.responseData.fullyQualifiedName,
    };

    await navigateToArticles(page);
    await page.getByTestId('create-knowledge-page-btn').click();
    await page.getByTestId('create-quick-link-btn').click();

    const modal = page.locator('.quick-link-form-modal');
    await expect(modal).toBeVisible();

    await modal.locator('[data-testid="url"] input').fill('not-a-valid-url');
    await modal.getByRole('button', { name: 'Save' }).click();
    await expect(modal.getByText(/Invalid URL format/i)).toBeVisible();
    await page.keyboard.press('Escape');

    await createQuickLink(page, testQuickLink, dataAsset);
    await page
      .getByRole('heading', { name: 'Add Quick Link' })
      .waitFor({ state: 'hidden' });

    await verifyArticleSearch(page, testQuickLink.displayName);

    await updateQuickLink(page, testQuickLink);

    const updatedCard = page.getByTestId(
      `knowledge-card-${testQuickLink.updatedDisplayName}`
    );
    await expect(updatedCard).toBeVisible();
    await expect(
      updatedCard.getByTestId('knowledge-card-description')
    ).toHaveText(testQuickLink.updatedDescription);

    await updatedCard.getByTestId('delete-quick-link-btn').click();
    await deletePage(page, true);
    await expect(updatedCard).not.toBeVisible();
  });

  test('Quick link card opens the configured url in a new tab', async ({
    page,
  }) => {
    test.slow();
    await navigateToArticles(page);
    await verifyArticleSearch(page, quickLinkTitle);

    const card = await scrollListingToCard(page, quickLinkTitle);

    const link = card.getByTestId('knowledge-link');
    await expect(link).toHaveAttribute('href', QUICK_LINK_URL);
    await expect(link).toHaveAttribute('target', '_blank');
  });

  test('Article card metadata, widgets, and listing search update from UI edits', async ({
    page,
  }) => {
    test.slow();
    const title = `CC Metadata Article ${uuid()}`;
    const description = 'Article metadata flow description';

    await navigateToArticles(page);
    const createResPromise = page.waitForResponse(
      '/api/v1/contextCenter/pages'
    );
    await createArticleFromButton(page);
    await createResPromise;
    await addTitle(page, title);
    await updateBody(page, description);

    await navigateToArticles(page);
    await verifyArticleSearch(page, title);
    let card = page.getByTestId(`knowledge-card-${title}`);
    await expect(card).toBeVisible();
    await expect(card.getByTestId('knowledge-card-description')).toContainText(
      description
    );
    await expect(card.getByTestId('owner-label')).not.toBeVisible();
    await expect(
      card.locator('[data-testid^="domain-tag-"]')
    ).not.toBeVisible();

    await card.click();
    await page.getByTestId('edit-domain-btn').click();
    await waitForAllLoadersToDisappear(page);

    const searchDomain = page.waitForResponse(
      (response) =>
        response.url().includes('/api/v1/search/query') &&
        response.url().includes(encodeURIComponent(domain.responseData.name))
    );

    await page
      .getByTestId('domain-selectable-tree-search')
      .fill(domain.responseData.name);
    await searchDomain;

    const domainTagSelector = page.getByTestId(
      `tree-node-${domain.responseData.fullyQualifiedName}`
    );
    await domainTagSelector.waitFor({ state: 'visible' });

    const domainPatchReq = page.waitForResponse(
      (req) => req.request().method() === 'PATCH'
    );
    await domainTagSelector.click();
    await domainPatchReq;
    await waitForAllLoadersToDisappear(page);

    await addMultiOwner({
      page,
      ownerNames: [user.responseData.displayName],
      activatorBtnDataTestId: 'edit-owner-btn',
      endpoint: 'contextCenter/pages' as EntityTypeEndpoint,
      type: 'Users',
    });
    await updateTags(page, {
      tag: 'Article',
      tagFqn: 'KnowledgeCenter.Article',
    });
    await page
      .getByTestId('tags-container')
      .getByTestId('edit-button')
      .waitFor({ state: 'visible' });
    await updateTags(page, {
      tag: 'HowToGuide',
      tagFqn: 'KnowledgeCenter.HowToGuide',
    });

    const followBtn = page.getByTestId('follow-btn');
    await toggleKnowledgePageBookmark(page, followBtn);

    const { apiContext: followApiContext, afterAction: followAfterAction } =
      await getApiContext(page);
    const articleFqn = getArticleFqnFromUrl(page);
    const [articleRes, loggedInUser] = await Promise.all([
      followApiContext.get(
        `/api/v1/contextCenter/pages/name/${encodeURIComponent(
          articleFqn
        )}?fields=id`
      ),
      getLoggedInUser(followApiContext),
    ]);
    const { id: articleId } = await articleRes.json();
    await waitForArticleInFollows(followApiContext, loggedInUser.id, articleId);
    await followAfterAction();

    await navigateToArticles(page);
    await verifyArticleSearch(page, title);

    card = page.getByTestId(`knowledge-card-${title}`);
    await expect(card).toBeVisible();
    await expect(card).toContainText(domain.responseData.displayName);
    await expect(card).toContainText(user.responseData.displayName);
    await expect(page.getByTestId(`recent-viewed-${title}`)).toBeVisible();
    await expect(page.getByTestId(`bookmarked-${title}`)).toBeVisible();
    await expect(
      page.getByTestId(`tag-category-KnowledgeCenter.Article-${title}`)
    ).toBeVisible();
    await expect(
      page.getByTestId(`tag-category-KnowledgeCenter.HowToGuide-${title}`)
    ).toBeVisible();

    const { apiContext, afterAction } = await getApiContext(page);
    await deleteArticleByFqn(apiContext, title);
    await afterAction();
  });

  test('Data Products panel shows domain message when no domain and opens selector when domain present', async ({
    page,
  }) => {
    test.slow();

    const dpArticleEntity = new KnowledgeCenterClass({
      displayName: `CC DP Test ${uuid()}`,
    });
    const { apiContext: createCtx, afterAction: createAfter } =
      await getApiContext(page);
    await dpArticleEntity.create(createCtx);
    await createAfter();

    try {
      await test.step('No domain: + button is disabled and card shows informational message', async () => {
        await navigateToArticle(
          page,
          dpArticleEntity.responseData.fullyQualifiedName
        );

        const dpContainer = page
          .getByTestId('KnowledgePanel.DataProducts')
          .getByTestId('data-products-container');

        await expect(dpContainer).toContainText(
          'Select a domain to add data product.'
        );
      });

      await test.step('With domain: + opens selector and data product can be selected and saved', async () => {
        const { apiContext: patchCtx, afterAction: patchAfter } =
          await getApiContext(page);
        await dpArticleEntity.patch(patchCtx, [
          {
            op: 'add',
            path: '/domains',
            value: [
              {
                id: domain.responseData.id,
                type: 'domain',
                name: domain.responseData.name,
                fullyQualifiedName: domain.responseData.fullyQualifiedName,
              },
            ],
          },
        ]);
        await patchAfter();

        await navigateToArticle(
          page,
          dpArticleEntity.responseData.fullyQualifiedName
        );

        const dpContainer = page
          .getByTestId('KnowledgePanel.DataProducts')
          .getByTestId('data-products-container');

        const addBtn = dpContainer.getByTestId('add-data-product');
        await expect(addBtn).toBeEnabled();

        const searchResponse = page.waitForResponse(
          (response) =>
            response.url().includes('/api/v1/search/query') &&
            response.url().includes('dataProduct')
        );
        await addBtn.click();
        await searchResponse;

        const picker = page.getByTestId('drop-down-menu');
        await expect(picker).toBeVisible();

        await picker
          .getByTestId(dataProduct.responseData.fullyQualifiedName ?? '')
          .click();

        const savePatch = page.waitForResponse(
          (response) =>
            response.url().includes('/api/v1/contextCenter/pages/') &&
            response.request().method() === 'PATCH'
        );
        await picker.getByTestId('update-btn').click();
        await savePatch;
        await waitForAllLoadersToDisappear(page);

        await expect(
          dpContainer.getByTestId(
            `data-product-${dataProduct.responseData.fullyQualifiedName}`
          )
        ).toBeVisible();
      });
    } finally {
      const { apiContext: cleanupCtx, afterAction: cleanupAfter } =
        await getApiContext(page);
      await dpArticleEntity.delete(cleanupCtx);
      await cleanupAfter();
    }
  });

  test('Removing a domain from an article sends a valid PATCH and clears the domain', async ({
    page,
  }) => {
    test.slow();

    const domainArticleEntity = new KnowledgeCenterClass({
      displayName: `CC Domain Remove Test ${uuid()}`,
    });
    const { apiContext: createCtx, afterAction: createAfter } =
      await getApiContext(page);
    await domainArticleEntity.create(createCtx);
    await domainArticleEntity.patch(createCtx, [
      {
        op: 'add',
        path: '/domains',
        value: [
          {
            id: domain.responseData.id,
            type: 'domain',
            name: domain.responseData.name,
            fullyQualifiedName: domain.responseData.fullyQualifiedName,
          },
        ],
      },
    ]);
    await createAfter();

    try {
      await test.step('Domain appears in article header', async () => {
        await navigateToArticle(
          page,
          domainArticleEntity.responseData.fullyQualifiedName
        );
        await expect(page.getByTestId('domain-link')).toBeVisible();
      });

      await test.step('Removing the domain sends a valid PATCH (200) and clears the header', async () => {
        await page.getByTestId('edit-domain-btn').click();

        const searchResponse = page.waitForResponse(
          (response) =>
            response.url().includes('/api/v1/search/query') &&
            response
              .url()
              .includes(encodeURIComponent(domain.responseData.name as string))
        );
        await page
          .getByTestId('domain-selectable-tree-search')
          .fill(domain.responseData.name as string);
        await searchResponse;

        const domainTagSelector = page.getByTestId(
          `tree-node-${domain.responseData.fullyQualifiedName}`
        );
        await domainTagSelector.waitFor({ state: 'visible' });

        const removePatch = page.waitForResponse(
          (response) =>
            response.url().includes('/api/v1/contextCenter/pages/') &&
            response.request().method() === 'PATCH'
        );
        await domainTagSelector.click();
        const removeResponse = await removePatch;

        expect(removeResponse.status()).toBe(200);
        await waitForAllLoadersToDisappear(page);
        await expect(page.getByTestId('domain-link')).toHaveText('No Domain');
      });
    } finally {
      const { apiContext: cleanupCtx, afterAction: cleanupAfter } =
        await getApiContext(page);
      await domainArticleEntity.delete(cleanupCtx);
      await cleanupAfter();
    }
  });

  test('Recently viewed widget shows viewed articles', async ({ page }) => {
    await navigateToArticles(page);
    await page.waitForLoadState('domcontentloaded');

    await verifyArticleSearch(
      page,
      articleEntity.responseData.displayName,
      articleSearchTerm
    );
    const viewedCard = page
      .getByTestId('knowledge-page-listing')
      .getByTestId(`knowledge-card-${articleEntity.responseData.displayName}`);
    await expect(viewedCard.getByTestId('knowledge-card-title')).toBeVisible();
    // Description span is hidden when empty — wait for text to hydrate from the search index
    await expect(
      viewedCard.getByTestId('knowledge-card-description')
    ).toContainText(ARTICLE_DESCRIPTION, { timeout: 10000 });
    await expect(viewedCard.getByTestId('updated-at')).toBeVisible();

    const articleResponse = page.waitForResponse((response) =>
      response.url().includes('/api/v1/contextCenter/pages/name/')
    );
    await viewedCard.getByTestId('knowledge-page-link').click();
    await page.waitForURL((url) =>
      url.pathname.includes('/context-center/articles/')
    );
    await articleResponse;
    await waitForAllLoadersToDisappear(page);
    await waitForRecentlyViewed(
      page,
      articleEntity.responseData.displayName as string
    );

    await navigateToArticles(page);
    const rightPanel = page.getByTestId('knowledge-center-right-panel');
    await expect(rightPanel.getByText('Recently Viewed')).toBeVisible();

    const recentlyViewedItem = rightPanel.getByTestId(
      `recent-viewed-${articleEntity.responseData.displayName}`
    );
    await expect(async () => {
      if (!(await recentlyViewedItem.isVisible())) {
        await page.reload();
        await waitForAllLoadersToDisappear(page);
      }
      await expect(recentlyViewedItem).toBeVisible();
    }).toPass({ timeout: 30000 });

    await recentlyViewedItem.click();
    await page.waitForURL((url) =>
      url.pathname.includes('/context-center/articles/')
    );

    await expect(page.getByTestId('entity-header-display-name')).toHaveValue(
      articleEntity.responseData.displayName
    );
  });

  test('Pagination works for article listing', async ({ page }) => {
    await navigateToArticles(page);

    const listing = page.getByTestId('knowledge-page-listing');
    const cards = listing.locator('[data-testid^="knowledge-card-"]');
    const initialCardCount = await cards.count();

    const observerElement = page.getByTestId('observer-element');
    const paginationResponse = page.waitForResponse(
      (response) =>
        response.url().includes('/api/v1/contextCenter/pages') &&
        response.url().includes('offset=')
    );

    await observerElement.scrollIntoViewIfNeeded();
    const resp = await paginationResponse;

    expect(resp.status()).toBe(200);

    const paginationLoader = page.getByTestId('knowledge-page-loader');
    await expect(paginationLoader)
      .toBeVisible({ timeout: 3000 })
      .catch(() => null);
    await paginationLoader.waitFor({ state: 'hidden' });

    await expect.poll(() => cards.count()).toBeGreaterThan(initialCardCount);
  });

  test('Left hierarchy pagination and expand collapse actions work', async ({
    page,
  }) => {
    test.slow();
    await navigateToArticles(page);

    const targetArticle =
      listKnowledgeCenter.knowledgePages[MIN_CARDS - 1].displayName;
    const node = await scrollHierarchyToNode(page, targetArticle);
    const articleLoaded = page.waitForResponse((resp) =>
      resp.url().includes('/api/v1/contextCenter/pages/name/')
    );
    await node.click();
    const articleResponse = await articleLoaded;

    expect(articleResponse.status()).toBe(200);
    await expect(
      page.getByTestId('article-detail-header-skeleton')
    ).not.toBeVisible();

    await expect(page.getByTestId('entity-header-display-name')).toHaveValue(
      targetArticle
    );

    const { apiContext, afterAction } = await getApiContext(page);
    // A fresh parent sorts first (hierarchy is updatedAt desc); a beforeAll
    // article can fall past the first 100-row page once other workers add
    // articles.
    const parent = await createArticleViaApi(apiContext, {
      displayName: `CC Hierarchy Parent ${uuid()}`,
      name: `cc_hierarchy_parent_${uuid()}`,
    });
    try {
      const child = await createArticleViaApi(apiContext, {
        displayName: `CC Hierarchy Child ${uuid()}`,
        name: `cc_hierarchy_child_${uuid()}`,
      });

      await apiContext.patch(`/api/v1/contextCenter/pages/${child.id}`, {
        data: [
          {
            op: 'add',
            path: '/parent',
            value: {
              id: parent.id,
              type: 'page',
              fullyQualifiedName: parent.fullyQualifiedName,
              displayName: parent.displayName,

              name: parent.name,
            },
          },
        ],
        headers: { 'Content-Type': 'application/json-patch+json' },
      });
      await afterAction();

      await navigateToArticles(page);
      await scrollHierarchyToNode(page, parent.displayName);
      const ExpandIcon = page.getByRole('button', {
        name: `Expand ${parent.displayName}`,
      });
      await expect(ExpandIcon).toBeVisible();
      // Expanding lazy-loads the parent's children via a separate
      // /search/hierarchy fetch; the child node only enters the DOM once it
      // resolves. Hoist the listener before the click so scrollHierarchyToNode
      // below does not race (and conclude end-of-list against) an empty tree.
      const childrenLoaded = page.waitForResponse(
        (resp) =>
          resp.url().includes('/search/hierarchy') &&
          resp
            .url()
            .includes(
              `parent=${encodeURIComponent(parent.fullyQualifiedName)}`
            ) &&
          resp.request().method() === 'GET'
      );
      await ExpandIcon.click();
      const childrenResponse = await childrenLoaded;

      expect(childrenResponse.status()).toBe(200);
      // Scroll to the child as well, not just the parent. The hierarchy is an
      // infinite-scroll list, so expanding a node does not guarantee its child
      // is inside the rendered window -- and the more articles the Context
      // Center holds, the further down it lands.
      await scrollHierarchyToNode(page, child.displayName);
      await expect(
        page.getByTestId(`page-node-${child.displayName}`)
      ).toBeVisible();
      const collapseIcon = page.getByRole('button', {
        name: `Collapse ${parent.displayName}`,
      });
      await collapseIcon.click();
      await expect(
        page.getByTestId(`page-node-${child.displayName}`)
      ).not.toBeVisible();

      await page.getByLabel('Expand All').click();
      await expect(page.getByLabel('Collapse All')).toBeVisible();
      await expect(
        page.getByTestId(`page-node-${child.displayName}`)
      ).toBeVisible();
      await page.getByLabel('Collapse All').click();
      await expect(
        page.getByTestId(`page-node-${child.displayName}`)
      ).not.toBeVisible();
    } finally {
      const { apiContext: cleanupContext, afterAction: cleanupAfterAction } =
        await getApiContext(page);
      // Recursive delete also removes the child.
      await deleteArticleByFqn(cleanupContext, parent.fullyQualifiedName);
      await cleanupAfterAction();
    }
  });

  test('Expanding a multi-level hierarchy does not throw and renders no duplicate nodes', async ({
    page,
  }) => {
    test.slow();
    const { apiContext, afterAction } = await getApiContext(page);

    const grandparent = await createArticleViaApi(apiContext, {
      displayName: `CC Deep Grandparent ${uuid()}`,
      name: `cc_deep_grandparent_${uuid()}`,
    });
    const parent = await createArticleViaApi(apiContext, {
      displayName: `CC Deep Parent ${uuid()}`,
      name: `cc_deep_parent_${uuid()}`,
    });
    const child = await createArticleViaApi(apiContext, {
      displayName: `CC Deep Child ${uuid()}`,
      name: `cc_deep_child_${uuid()}`,
    });

    const patchParent = async (
      pageId: string,
      parentEntity: KnowledgeCenterResponseDataType
    ) => {
      await apiContext.patch(`/api/v1/contextCenter/pages/${pageId}`, {
        data: [
          {
            op: 'add',
            path: '/parent',
            value: {
              id: parentEntity.id,
              type: 'page',
              fullyQualifiedName: parentEntity.fullyQualifiedName,
              displayName: parentEntity.displayName,
              name: parentEntity.name,
            },
          },
        ],
        headers: { 'Content-Type': 'application/json-patch+json' },
      });
    };

    await patchParent(parent.id, grandparent);
    await patchParent(child.id, parent);
    await afterAction();

    const pageErrors: string[] = [];
    page.on('pageerror', (error) =>
      pageErrors.push(error.stack ?? error.message)
    );

    await navigateToArticles(page);
    await scrollHierarchyToNode(page, grandparent.displayName);

    // Use the stable data-testid on the expand button rather than its aria-name,
    // which depends on accessibility-tree hydration timing and can miss in CI.
    const expandNode = async (displayName: string) => {
      const hierarchy = page.getByTestId('knowledge-pages-hierarchy');
      const row = hierarchy.locator(
        `[role="row"]:has([data-testid="page-node-${displayName}"])`
      );
      const expandBtn = row.getByTestId('tree-expand-btn');
      const childrenLoaded = page.waitForResponse(
        (res) =>
          res.url().includes('/api/v1/contextCenter') &&
          res.request().method() === 'GET',
        { timeout: 30_000 }
      );
      await expect(expandBtn).toBeVisible({ timeout: 10_000 });
      await expandBtn.click();
      await childrenLoaded;
    };

    await expandNode(grandparent.displayName);
    await expect(
      page.getByTestId(`page-node-${parent.displayName}`)
    ).toBeVisible();

    await expandNode(parent.displayName);
    await expect(
      page.getByTestId(`page-node-${child.displayName}`)
    ).toBeVisible();

    await page.getByLabel('Expand All').click();
    await expect(page.getByLabel('Collapse All')).toBeVisible();
    await page.getByLabel('Collapse All').click();
    await expect(page.getByLabel('Expand All')).toBeVisible();
    await page.getByLabel('Expand All').click();
    await expect(page.getByLabel('Collapse All')).toBeVisible();
    await expect(
      page.getByTestId(`page-node-${child.displayName}`)
    ).toBeVisible();

    for (const displayName of [
      grandparent.displayName,
      parent.displayName,
      child.displayName,
    ]) {
      await expect(page.getByTestId(`page-node-${displayName}`)).toHaveCount(1);
    }

    expect(pageErrors).toEqual([]);
  });

  test('approving extracted memories from an article persists their approved status', async ({
    page,
    browser,
  }) => {
    test.slow();
    const { apiContext, afterAction } = await createNewPage(browser);
    const articleName = `cc_approval_article_${uuid()}`;
    const memoryName = `cc_article_memory_${uuid()}`;
    try {
      const article = await createArticleViaApi(apiContext, {
        name: articleName,
        displayName: `Article approval ${uuid()}`,
      });
      const source = { id: article.id, type: 'page' };
      const memory = await createMemoryViaApi(apiContext, {
        name: memoryName,
        title: 'Article refund policy',
        question: 'What is the refund window?',
        answer: '30 days',
        sourceType: 'PageExtraction',
        sourceEntity: source,
        primaryEntity: source,
        entityStatus: 'Unprocessed',
        shareConfig: { visibility: 'Entity' },
      });

      await navigateToArticle(page, article.fullyQualifiedName);
      const card = page
        .getByTestId('knowledge-page-right-panel')
        .getByTestId('extracted-memories-card');
      await expect(
        card.getByTestId(`extracted-memory-${memory.id}`)
      ).toBeVisible();
      const approve = card.getByTestId('approve-extracted-memories-btn');
      await expect(approve).toHaveText(/\b1 pending\b/);
      const nextApprovalPreview = () =>
        waitForResponseWithStatus(
          page,
          (response) => {
            const url = new URL(response.url());

            return (
              response.request().method() === 'GET' &&
              url.pathname === `${MEMORIES_API}/extractedApproval` &&
              url.searchParams.get('sourceId') === article.id
            );
          },
          200
        ).then((response) => response.json());
      const refreshedApproval = nextApprovalPreview();
      const approved = waitForResponseWithStatus(
        page,
        (response) =>
          response.request().method() === 'PUT' &&
          new URL(response.url()).pathname ===
            `${MEMORIES_API}/extractedApproval`,
        200
      );
      await clickIgnoringToasts(approve);

      expect(await (await approved).json()).toMatchObject({
        approved: 1,
        failed: 0,
        needsDecision: [],
      });
      expect(await getMemoryStatus(apiContext, memory.id)).toBe('Approved');
      // Finish the mutation's refresh before a reload can discard its response body.
      expect(await refreshedApproval).toMatchObject({
        approved: 0,
        approvable: [],
      });
      const reloadedApproval = nextApprovalPreview();
      await page.reload();
      expect(await reloadedApproval).toMatchObject({
        approved: 0,
        approvable: [],
      });
      await expect(
        card.getByTestId(`extracted-memory-${memory.id}`)
      ).toBeVisible();
      await expect(approve).toHaveCount(0);
    } finally {
      try {
        const results = [
          ...(await Promise.allSettled([
            apiContext
              .delete(`${MEMORIES_API}/name/${memoryName}?hardDelete=true`)
              .then(async (response) => {
                expect([200, 404], await response.text()).toContain(
                  response.status()
                );
              }),
          ])),
          ...(await Promise.allSettled([
            deleteArticleByFqn(apiContext, articleName),
          ])),
        ];
        expect(
          results.filter((result) => result.status === 'rejected')
        ).toEqual([]);
      } finally {
        await afterAction();
      }
    }
  });

  // A Collate server runs with memory extraction on, so these states exist only on OSS.
  if (process.env.PLAYWRIGHT_IS_OSS) {
    test('an article written while extraction is off offers an admin Extract, disabled with the reason, and offers a data consumer nothing', async ({
      page,
      browser,
      dataConsumerPage,
    }) => {
      test.slow();
      const { apiContext, afterAction } = await createNewPage(browser);
      const articleName = `cc_not_extracted_article_${uuid()}`;
      try {
        await expectMemoryExtractionOff(apiContext);
        const article = await createArticleViaApi(apiContext, {
          name: articleName,
          displayName: `Not extracted ${uuid()}`,
        });
        const { neverExtracted } = await okJson<{ neverExtracted?: boolean }>(
          await apiContext.get(
            `/api/v1/contextCenter/pages/name/${encodeURIComponent(
              article.fullyQualifiedName
            )}`,
            { params: { fields: 'neverExtracted' } }
          ),
          `Read whether ${article.fullyQualifiedName} was extracted`
        );

        expect(neverExtracted).toBe(true);

        await navigateToArticle(page, article.fullyQualifiedName);
        const panel = page.getByTestId('knowledge-page-right-panel');
        await expect(panel.getByTestId('article-status-badge')).toHaveText(
          'Not processed'
        );
        const extract = panel.getByTestId('memory-extraction-btn');
        await expect(extract).toHaveText('Extract');
        await expect(extract).toBeDisabled();
        await expectMemoryExtractionOffTooltip(page);

        await navigateToArticle(dataConsumerPage, article.fullyQualifiedName);
        const consumerPanel = dataConsumerPage.getByTestId(
          'knowledge-page-right-panel'
        );
        await expect(
          consumerPanel.getByTestId('article-status-badge')
        ).toHaveText('Not processed');
        await expect(
          consumerPanel.getByTestId('memory-extraction-btn')
        ).toHaveCount(0);
      } finally {
        try {
          await deleteArticleByFqn(apiContext, articleName);
        } finally {
          await afterAction();
        }
      }
    });
  }

  test('Article detail layout, drawer, activity tab, and version page work', async ({
    page,
    browser,
  }) => {
    test.slow();
    const { apiContext, afterAction } = await createNewPage(browser);
    const article = await createArticleViaApi(apiContext, {
      displayName: `CC Version Article ${uuid()}`,
      name: `cc_version_article_${uuid()}`,
      description: 'Version page test description',
    });
    await afterAction();

    await navigateToArticle(page, article.fullyQualifiedName);

    const header = page.getByTestId('article-detail-header');
    await expect(header).toBeVisible();
    await expect(header.getByTestId('breadcrumb')).toBeVisible();
    await expect(page.getByTestId('entity-header-display-name')).toHaveValue(
      article.displayName
    );
    await expect(header.getByTestId('version-btn')).toBeVisible();
    await expect(header.getByTestId('manage-button')).toBeVisible();
    await expect(header.getByRole('tab', { name: /content/i })).toBeVisible();
    await expect(header.getByRole('tab', { name: /activity/i })).toBeVisible();

    const rightPanel = page.getByTestId('knowledge-page-right-panel');
    const toggleBtn = header.getByTestId('right-panel-toggle-btn');
    await expect(rightPanel).toBeVisible();
    await toggleBtn.click();
    await expect(rightPanel).not.toBeVisible();
    await toggleBtn.click();
    await expect(rightPanel).toBeVisible();

    const leftPanelToggle = page.getByTestId('left-panel-toggle-btn');
    if (await leftPanelToggle.isVisible()) {
      const leftPanel = page.getByTestId('left-panel');
      await leftPanelToggle.click();
      await expect(leftPanel).not.toBeVisible();
      await leftPanelToggle.click();
      await expect(leftPanel).toBeVisible();
    }

    await header.getByRole('tab', { name: /activity/i }).click();
    await expect(page).toHaveURL(/activity_feed/);

    await navigateToArticle(page, article.fullyQualifiedName);
    const updatedTitle = `${article.displayName} v2`;
    await addTitle(page, updatedTitle);
    await updateBody(page, 'Version page updated body text');

    await header.getByTestId('version-btn').click();
    await expect(page).toHaveURL(/\/versions\//);
    await expect(page.getByTestId('article-version-header')).toBeVisible();
    await expect(page.getByTestId('breadcrumb')).toBeVisible();

    const blockEditor = page.locator('.om-block-editor');
    await expect(blockEditor).toContainText('Version page');
    await expect(blockEditor).toContainText('updated');
    await expect(page.getByTestId('manage-button')).not.toBeVisible();
    await expect(page.getByTestId('right-panel-toggle-btn')).not.toBeVisible();

    const { apiContext: cleanupContext, afterAction: cleanupAfterAction } =
      await createNewPage(browser);
    await deleteArticleByFqn(cleanupContext, article.fullyQualifiedName);
    await cleanupAfterAction();
  });

  test('Article edit persistence and unsaved title behavior are correct', async ({
    page,
    browser,
  }) => {
    test.slow();
    const { apiContext, afterAction } = await createNewPage(browser);
    const article = await createArticleViaApi(apiContext, {
      displayName: `CC Edit Article ${uuid()}`,
      name: `cc_edit_article_${uuid()}`,
      description: 'Initial edit article description',
    });
    await afterAction();

    const updatedTitle = `${article.displayName} Updated`;
    await navigateToArticle(page, article.fullyQualifiedName);
    await addTitle(page, updatedTitle);
    await updateBody(page, 'Updated article body text');
    await updateTags(page, {
      tag: 'Article',
      tagFqn: 'KnowledgeCenter.Article',
    });
    await addMultiOwner({
      page,
      ownerNames: [user.responseData.displayName],
      activatorBtnDataTestId: 'edit-owner-btn',
      endpoint: 'contextCenter/pages' as EntityTypeEndpoint,
      type: 'Users',
    });

    await assertArticleEditorSaved(page);
    await expect(page.getByTestId('entity-header-display-name')).toHaveValue(
      updatedTitle
    );
    await scrollHierarchyToNode(page, updatedTitle);

    await navigateToArticles(page);
    await verifyArticleSearch(page, updatedTitle);
    await expect(
      page.getByTestId(`knowledge-card-${updatedTitle}`)
    ).toBeVisible();

    await navigateToArticle(page, article.fullyQualifiedName);
    const titleInput = page.getByTestId('entity-header-display-name');
    await titleInput.fill(`${updatedTitle} Unsaved`);
    // The unsaved title raises the page's beforeunload prompt. Accept it explicitly, and wait on
    // the document rather than `load`, which can go unreported after the prompt and hang goBack.
    page.once('dialog', (dialog) => dialog.accept());
    await page.goBack({ waitUntil: 'domcontentloaded', timeout: 90_000 });
    await expect(
      page.getByTestId('context-center-articles-page')
    ).toBeVisible();
    await waitForAllLoadersToDisappear(page);
    await verifyArticleSearch(page, updatedTitle);
    await expect(
      page.getByTestId(`knowledge-card-${updatedTitle}`)
    ).toBeVisible();

    await navigateToArticle(page, article.fullyQualifiedName);
    await expect(page.getByTestId('entity-header-display-name')).toContainText(
      updatedTitle
    );

    const { apiContext: cleanupContext, afterAction: cleanupAfterAction } =
      await createNewPage(browser);
    await deleteArticleByFqn(cleanupContext, article.fullyQualifiedName);
    await cleanupAfterAction();
  });

  test('Article copy, delete, and same-name recreate do not preserve stale metadata', async ({
    page,
    browser,
  }) => {
    test.slow();
    const { apiContext, afterAction } = await createNewPage(browser);
    const reusableName = `cc_recreate_article_${uuid()}`;
    const reusableTitle = `CC Recreate Article ${uuid()}`;
    const article = await createArticleViaApi(apiContext, {
      name: reusableName,
      displayName: reusableTitle,
      description: 'Original article description',
      owners: [{ id: user.responseData.id, type: 'user' }],
    });
    await afterAction();

    await navigateToArticle(page, article.fullyQualifiedName);
    await page.getByTestId('copy-btn').click();
    await expect(page.getByTestId('entity-header-display-name')).toHaveValue(
      new RegExp(`${reusableTitle}`)
    );

    await navigateToArticle(page, article.fullyQualifiedName);
    await deletePage(page, false, article.fullyQualifiedName);
    await expect(page).toHaveURL(/\/context-center\/articles$/);

    const { apiContext: recreateContext, afterAction: recreateAfterAction } =
      await createNewPage(browser);
    const recreated = await createArticleViaApi(recreateContext, {
      name: reusableName,
      displayName: reusableTitle,
      description: 'Fresh article description',
    });
    await recreateAfterAction();

    await navigateToArticle(page, recreated.fullyQualifiedName);
    await expect(page.getByText('Fresh article description')).toBeVisible();
    await expect(
      page.getByText('Original article description')
    ).not.toBeVisible();
    await expect(
      page.getByText(user.responseData.displayName)
    ).not.toBeVisible();

    const { apiContext: cleanupContext, afterAction: cleanupAfterAction } =
      await createNewPage(browser);
    await deleteArticleByFqn(cleanupContext, recreated.fullyQualifiedName);
    await cleanupAfterAction();
  });

  test('Related assets, activity feed, user mentions, and article mentions work', async ({
    page,
  }) => {
    test.slow();
    const {
      apiContext: createArticleContext,
      afterAction: createArticleAfterAction,
    } = await getApiContext(page);
    const mentionArticle = await createArticleViaApi(createArticleContext, {
      displayName: `CC Mention Article ${uuid()}`,
      name: `cc_mention_article_${uuid()}`,
    });
    await createArticleAfterAction();

    await test.step('related articles are visible on asset page', async () => {
      const { apiContext, afterAction } = await getApiContext(page);

      for (const knowledgePage of relatedKnowledgeCenter.knowledgePages) {
        await relatedKnowledgeCenter.addDataAssetToPage(
          apiContext,
          knowledgePage.id
        );
      }
      await afterAction();

      const waitForRelatedArticles = page.waitForResponse(
        `/api/v1/contextCenter/pages?*`
      );

      await tableAsset.visitEntityPage(page);
      await waitForRelatedArticles;

      await expect(
        page.locator('[data-testid="knowledge-pages"]')
      ).toBeVisible();

      const filterPagePromise = page.waitForResponse(
        `/api/v1/contextCenter/pages?fields=*&limit=15&entityId=${
          (tableAsset.entityResponseData as { id: string }).id
        }&entityType=table`
      );

      await page
        .locator('[data-testid="view-all-data-asset-related-articles"]')
        .click();
      await filterPagePromise;
    });

    await test.step('activity feed supports create, edit, and delete', async () => {
      const paginationMarker = `Paginated conversation ${uuid()}`;
      const entityLink = `<#E::page::${mentionArticle.fullyQualifiedName}::description>`;
      const { apiContext, afterAction } = await getApiContext(page);
      try {
        const seedResponses = await Promise.all(
          Array.from({ length: 11 }, (_, index) =>
            apiContext.post('/api/v1/conversations', {
              data: {
                about: entityLink,
                message: `${paginationMarker} ${index}`,
              },
            })
          )
        );
        expect(seedResponses.every((response) => response.ok())).toBeTruthy();
      } finally {
        await afterAction();
      }

      const nextConversationPage = page.waitForRequest((request) => {
        const url = new URL(request.url());

        return (
          url.pathname === '/api/v1/conversations' &&
          url.searchParams.has('after')
        );
      });
      await navigateToArticle(page, mentionArticle.fullyQualifiedName);
      await page.locator('[data-testid="conversation"]').click();
      await page.locator('.feed-drawer').waitFor({ state: 'visible' });
      await page.getByRole('tab', { name: 'Conversations' }).click();
      await page.getByTestId('observer-element').scrollIntoViewIfNeeded();
      await nextConversationPage;
      await expect(
        page
          .locator('[data-testid="feed-card-v2-sidebar"]')
          .filter({ hasText: paginationMarker })
      ).toHaveCount(11);

      const conversationMessage = `Test Conversation Message ${uuid()}`;
      await page.getByTestId('add-new-conversation').click();
      const editor = page.locator(
        '[data-testid="editor-wrapper"] [contenteditable="true"]'
      );
      await editor.click();
      await editor.fill(conversationMessage);

      const feedResponse = page.waitForResponse(
        (response) =>
          new URL(response.url()).pathname === '/api/v1/conversations' &&
          response.request().method() === 'POST'
      );
      await page.locator('[data-testid="send-button"]').click();
      const createdConversationResponse = await feedResponse;
      const createdConversation = await createdConversationResponse.json();
      // A card still mounting its preview also holds the text in an sr-only
      // skeleton span, so a page-wide getByText resolves to two elements.
      const mainMessage = page.locator(
        `[data-testid="feed-card-v2-sidebar"][data-conversation-id="${createdConversation.id}"]`
      );
      await expect(mainMessage).toBeVisible();
      await expect(mainMessage).toContainText(conversationMessage);
      await mainMessage.getByTestId('add-reactions').click();
      const reactionResponse = page.waitForResponse(
        (response) =>
          response
            .url()
            .includes(
              `/api/v1/conversations/${createdConversation.id}/reaction/rocket`
            ) && response.request().method() === 'PUT'
      );
      await page
        .getByTestId('feed-reactions-popover')
        .getByRole('button', { name: 'rocket', exact: true })
        .click();
      await reactionResponse;
      await mainMessage.getByTestId('emoji-button').hover();
      await expect(
        page.getByTestId('popover-content').filter({ hasText: /admin/i }).last()
      ).toContainText(/admin/i);

      // The reply count opens the conversation inside the drawer. That view
      // already lists the replies, so it shows no reply count of its own.
      await mainMessage.getByTestId('reply-button').click();
      await expect(page.getByTestId('comments-input-field')).toBeVisible();
      await expect(mainMessage.getByTestId('reply-button')).toHaveCount(0);
      await page.getByTestId('thread-back').click();
      await expect(mainMessage.getByTestId('reply-button')).toBeVisible();

      // In the drawer a conversation's Edit / Delete sit in its menu, which
      // renders in a popover outside the card.
      await mainMessage.getByTestId('conversation-actions').click();
      await page.getByRole('menuitem', { name: 'Edit' }).click();

      const updatedMessage = `Updated Thread Message ${uuid()}`;
      const editForm = mainMessage.getByTestId('edit-message-editor');
      const editEditor = editForm.locator('[contenteditable="true"]');
      await editEditor.click();
      await editEditor.clear();
      await editEditor.fill(updatedMessage);

      const updateThreadPromise = page.waitForResponse(
        (response) =>
          response.url().includes('/api/v1/conversations') &&
          response.request().method() === 'PATCH'
      );
      await editForm.getByTestId('send-button').click();
      await updateThreadPromise;
      await expect(mainMessage).toContainText(updatedMessage);

      await mainMessage.getByTestId('conversation-actions').click();
      await page.getByRole('menuitem', { name: 'Delete' }).click();
      const deletePostPromise = page.waitForResponse(
        (response) =>
          response.url().includes('/api/v1/conversations') &&
          response.request().method() === 'DELETE'
      );
      await page.getByTestId('save-button').click();
      await deletePostPromise;
      await expect(mainMessage).not.toBeVisible();
    });

    await test.step('user mention notification redirects to article', async () => {
      await navigateToArticle(page, mentionArticle.fullyQualifiedName);
      const conversationMessage = `Test Conversation Message with mention ${uuid()}`;
      await createMentionInConversation(page, 'admin', conversationMessage);

      await redirectToHomePage(page);
      await verifyNotificationAndClick(
        page,
        'admin',
        mentionArticle.displayName
      );
      await waitForAllLoadersToDisappear(page);
      await expect(page.getByTestId('entity-header-display-name')).toHaveValue(
        mentionArticle.displayName
      );
    });

    await test.step('article mention in asset description links to article', async () => {
      const { apiContext, afterAction } = await getApiContext(page);
      await relatedKnowledgeCenter.addDataAssetToPage(apiContext);
      await afterAction();

      const waitForRelatedArticles = page.waitForResponse(
        `/api/v1/contextCenter/pages?*`
      );
      await dataAsset.visitEntityPage(page);
      await waitForRelatedArticles;

      await page.getByTestId('edit-description').click();

      const editor = await resolveDescriptionBox(page);

      await editor.click();
      await editor.clear();

      const mentionResponse = page.waitForResponse('/api/v1/search/query?**');
      await editor.fill(
        `#${relatedKnowledgeCenter.knowledgePages[0].displayName}`
      );
      await mentionResponse;

      await page
        .getByTestId(
          `hash-mention-${relatedKnowledgeCenter.knowledgePages[0].displayName}`
        )
        .click();
      await page.getByTestId('save').click();

      await page.waitForSelector(
        '[role="dialog"].description-markdown-editor',
        { state: 'hidden' }
      );

      const element = page.locator(
        `[data-label=${relatedKnowledgeCenter.knowledgePages[0].displayName}]`
      );
      const href = await element.getAttribute('href');

      expect(href).toMatch(
        new RegExp(
          `${ARTICLES_URL}/${relatedKnowledgeCenter.knowledgePages[0].name}$`
        )
      );
    });

    const { apiContext: cleanupContext, afterAction: cleanupAfterAction } =
      await getApiContext(page);
    await deleteArticleByFqn(cleanupContext, mentionArticle.fullyQualifiedName);
    await cleanupAfterAction();
  });

  test('Article body edit by other user is tracked in version history', async ({
    page,
    dataConsumerPage,
  }) => {
    test.slow();
    const {
      apiContext: createArticleContext,
      afterAction: createArticleAfterAction,
    } = await getApiContext(page);
    const article = await createArticleViaApi(createArticleContext, {
      displayName: `CC Editor List Article ${uuid()}`,
      name: `cc_editor_list_article_${uuid()}`,
    });
    await createArticleAfterAction();

    await navigateToArticle(dataConsumerPage, article.fullyQualifiedName);
    await updateBody(dataConsumerPage, `Edited by data consumer ${uuid()}`);

    const { apiContext: dcApiContext, afterAction: dcAfterAction } =
      await getApiContext(dataConsumerPage);
    await expect
      .poll(
        async () => {
          const res = await dcApiContext.get(
            `/api/v1/contextCenter/pages/name/${article.fullyQualifiedName}?fields=editors`
          );
          const data = await res.json();

          return (data.editors ?? []).some((e: { name: string }) =>
            e.name.startsWith('pw-data-consumer')
          );
        },
        { timeout: 15_000, intervals: [1000, 2000, 3000] }
      )
      .toBe(true);
    await dcAfterAction();

    await navigateToArticle(page, article.fullyQualifiedName);

    const versionsListResponse = page.waitForResponse(
      (response) =>
        response.url().includes('/versions') &&
        !response.url().match(/\/versions\/[\d.]+$/) &&
        response.request().method() === 'GET'
    );
    await page.getByTestId('version-btn').click();
    const versionsListRes = await versionsListResponse;
    expect(versionsListRes.ok()).toBeTruthy();
    await waitForAllLoadersToDisappear(page);

    // Editor autosave can land the data consumer's edit as one or several
    // versions, and the governance workflow asynchronously bumps entityStatus
    // as governance-bot, so the newest entry need not be the data consumer's.
    // Pick the newest version the data consumer authored and assert on it.
    const { versions } = await versionsListRes.json();
    const dataConsumerVersion = (versions as string[])
      .map((entry) => JSON.parse(entry))
      .find((entry: { updatedBy?: string }) =>
        entry.updatedBy?.startsWith('pw-data-consumer')
      );

    expect(dataConsumerVersion).toBeDefined();

    await expect(
      page
        .getByTestId('versions-list-container')
        .getByTestId(
          `version-entry-v${parseFloat(dataConsumerVersion.version).toFixed(1)}`
        )
        .getByRole('link', { name: /PW DataConsumer/i })
    ).toBeVisible();

    const { apiContext, afterAction } = await getApiContext(page);
    await deleteArticleByFqn(apiContext, article.fullyQualifiedName);
    await afterAction();
  });

  test.describe('Rich Text Editor - Admin Role', () => {
    test('Slash commands and basic blocks', async ({ page }) => {
      await runSlashCommandsAndBasicBlocksTest(
        page,
        editorKnowledgeCenter.knowledgePages[0]
      );
    });

    test('Text formatting', async ({ page }) => {
      await runTextFormattingTest(
        page,
        editorKnowledgeCenter.knowledgePages[1]
      );
    });

    test('Editor operations', async ({ page }) => {
      await runEditorOperationsTest(
        page,
        editorKnowledgeCenter.knowledgePages[2]
      );
    });

    test('Nested lists', async ({ page }) => {
      await runNestedListsTest(page, editorKnowledgeCenter.knowledgePages[3]);
    });

    test('Content persistence', async ({ page }) => {
      await runContentPersistenceTest(
        page,
        editorKnowledgeCenter.knowledgePages[4]
      );
    });

    test('Advanced blocks', async ({ page }) => {
      await runAdvancedBlocksTest(
        page,
        editorKnowledgeCenter.knowledgePages[5]
      );
    });
  });

  test.describe('Rich Text Editor - Data Consumer Role', () => {
    test('Slash commands and basic blocks', async ({ dataConsumerPage }) => {
      await runSlashCommandsAndBasicBlocksTest(
        dataConsumerPage,
        dataConsumerEditorKnowledgeCenter.knowledgePages[0]
      );
    });

    test('Text formatting', async ({ dataConsumerPage }) => {
      await runTextFormattingTest(
        dataConsumerPage,
        dataConsumerEditorKnowledgeCenter.knowledgePages[1]
      );
    });

    test('Editor operations', async ({ dataConsumerPage }) => {
      await runEditorOperationsTest(
        dataConsumerPage,
        dataConsumerEditorKnowledgeCenter.knowledgePages[2]
      );
    });

    test('Nested lists', async ({ dataConsumerPage }) => {
      await runNestedListsTest(
        dataConsumerPage,
        dataConsumerEditorKnowledgeCenter.knowledgePages[3]
      );
    });

    test('Content persistence', async ({ dataConsumerPage }) => {
      await runContentPersistenceTest(
        dataConsumerPage,
        dataConsumerEditorKnowledgeCenter.knowledgePages[4]
      );
    });

    test('Advanced blocks', async ({ dataConsumerPage }) => {
      await runAdvancedBlocksTest(
        dataConsumerPage,
        dataConsumerEditorKnowledgeCenter.knowledgePages[5]
      );
    });
  });

  test.describe('Rich Text Editor - Data Steward Role', () => {
    test('Slash commands and basic blocks', async ({ dataStewardPage }) => {
      await runSlashCommandsAndBasicBlocksTest(
        dataStewardPage,
        dataStewardEditorKnowledgeCenter.knowledgePages[0]
      );
    });

    test('Text formatting', async ({ dataStewardPage }) => {
      await runTextFormattingTest(
        dataStewardPage,
        dataStewardEditorKnowledgeCenter.knowledgePages[1]
      );
    });

    test('Editor operations', async ({ dataStewardPage }) => {
      await runEditorOperationsTest(
        dataStewardPage,
        dataStewardEditorKnowledgeCenter.knowledgePages[2]
      );
    });

    test('Nested lists', async ({ dataStewardPage }) => {
      await runNestedListsTest(
        dataStewardPage,
        dataStewardEditorKnowledgeCenter.knowledgePages[3]
      );
    });

    test('Content persistence', async ({ dataStewardPage }) => {
      await runContentPersistenceTest(
        dataStewardPage,
        dataStewardEditorKnowledgeCenter.knowledgePages[4]
      );
    });

    test('Advanced blocks', async ({ dataStewardPage }) => {
      await runAdvancedBlocksTest(
        dataStewardPage,
        dataStewardEditorKnowledgeCenter.knowledgePages[5]
      );
    });
  });

  test.describe('Draft Persistence', () => {
    test('description: switching articles does not bleed unsaved content into next article', async ({
      page,
    }) => {
      test.slow();

      const newDescription = `New description ${uuid()}`;
      let unblockAutoSave: () => Promise<void>;

      await test.step('Navigate to draft article A and type new content without saving', async () => {
        await navigateToArticle(page, draftArticleA.fullyQualifiedName);
        // Keep A unsaved until the test returns to it. A save also reloads the
        // hierarchy from its first page, dropping article B while it is scrolled to.
        unblockAutoSave = await blockArticleAutoSave(page, draftArticleA.id);
        await page.fill('.om-block-editor', newDescription);
        await waitForDraftPersisted(page, draftArticleA.id, newDescription);
      });

      await test.step('Navigate to draft article B via left hierarchy', async () => {
        const node = await scrollHierarchyToNode(
          page,
          DRAFT_ARTICLE_B_DISPLAY_NAME
        );
        const articleLoaded = page.waitForResponse((resp) =>
          resp.url().includes('/api/v1/contextCenter/pages/name/')
        );
        await node.click();
        const articleResponse = await articleLoaded;

        expect(articleResponse.status()).toBe(200);
        await expect(
          page.getByTestId('article-detail-header-skeleton')
        ).not.toBeVisible();
        await assertArticleEditorSaved(page);
      });

      await test.step('Article B should show its own content, not Article A unsaved content', async () => {
        const editor = page
          .locator('.ProseMirror[contenteditable="true"]')
          .first();

        await expect(editor).not.toContainText(newDescription);
      });

      await test.step('Navigate back to Article A — should show updated description', async () => {
        await unblockAutoSave();
        await navigateToArticle(page, draftArticleA.fullyQualifiedName);
        await waitForAllLoadersToDisappear(page);
        await waitForDraftSyncedIntoEditor(page, newDescription);
      });

      await test.step('Article list card should reflect updated description', async () => {
        await navigateToArticles(page);
        await verifyArticleSearch(page, DRAFT_ARTICLE_A_DISPLAY_NAME);
        const card = await scrollListingToCard(
          page,
          DRAFT_ARTICLE_A_DISPLAY_NAME
        );

        await expect(
          card.getByTestId('knowledge-card-description')
        ).toContainText(newDescription);
      });
    });

    test('displayName: switching articles does not bleed unsaved title into next article', async ({
      page,
    }) => {
      test.slow();
      const newDisplayName = `Updated Title ${uuid()}`;
      let unblockAutoSave: () => Promise<void>;

      await test.step('Navigate to draft article A and type new display name without saving', async () => {
        await navigateToArticle(page, draftArticleA.fullyQualifiedName);
        // Keep A unsaved until the test returns to it. A save also reloads the
        // hierarchy from its first page, dropping article B while it is scrolled to.
        unblockAutoSave = await blockArticleAutoSave(page, draftArticleA.id);
        await page
          .getByTestId('entity-header-display-name')
          .fill(newDisplayName);
        // The 'Unsaved' badge is the editor's own signal that the edit has been
        // registered, so it is the thing to wait on before navigating away.
        await expect(page.getByTestId('content-change-state')).toHaveText(
          'Unsaved'
        );
        await expect
          .poll(async () => {
            const drafts = await readDraftStore(page);

            return (
              drafts[draftArticleA.id] as { displayName?: string } | undefined
            )?.displayName;
          })
          .toBe(newDisplayName);
        await page
          .getByTestId('breadcrumb')
          .getByRole('link', { name: 'Articles' })
          .click();
      });

      await test.step('Navigate to draft article B via left hierarchy', async () => {
        const node = await scrollHierarchyToNode(
          page,
          DRAFT_ARTICLE_B_DISPLAY_NAME
        );
        const articleLoaded = page.waitForResponse((resp) =>
          resp.url().includes('/api/v1/contextCenter/pages/name/')
        );
        await node.click();
        const articleResponse = await articleLoaded;

        expect(articleResponse.status()).toBe(200);
        await expect(
          page.getByTestId('article-detail-header-skeleton')
        ).not.toBeVisible();
        await assertArticleEditorSaved(page);
      });

      await test.step('Article B should show its own title, not Article A unsaved title', async () => {
        await expect(
          page.getByTestId('entity-header-display-name')
        ).not.toHaveValue(newDisplayName);
      });

      await test.step('Navigate back to Article A — should show updated display name', async () => {
        await unblockAutoSave();
        await navigateToArticle(page, draftArticleA.fullyQualifiedName);
        await waitForAllLoadersToDisappear(page);

        await expect(
          page.getByTestId('entity-header-display-name')
        ).toHaveValue(newDisplayName);
        await assertArticleEditorSaved(page);
      });

      await test.step('Article list card should reflect updated display name', async () => {
        await navigateToArticles(page);
        await verifyArticleSearch(page, newDisplayName);
        const card = await scrollListingToCard(page, newDisplayName);

        await expect(card).toBeVisible();
      });
    });

    test('draft syncs on page reload — skeleton shown, content saved', async ({
      page,
    }) => {
      test.slow();

      const reloadDescription = `Reload draft ${uuid()}`;
      let unblockAutoSave: () => Promise<void>;

      await test.step('Navigate to draft article A and type content without saving', async () => {
        await navigateToArticle(page, draftArticleA.fullyQualifiedName);
        // Hold off the 3s autosave PATCH: this test is specifically about a reload
        // that happens *before* the content is saved, so the save must not land
        // and bump the server version out from under the stashed draft.
        unblockAutoSave = await blockArticleAutoSave(page, draftArticleA.id);
        await page.fill('.om-block-editor', reloadDescription);
        await expect(page.getByTestId('content-change-state')).toHaveText(
          'Unsaved'
        );
        await waitForDraftPersisted(page, draftArticleA.id, reloadDescription);
      });

      await test.step('Reload the page (simulates browser refresh before auto-save)', async () => {
        // Lift the block before reloading: the post-reload draft sync issues its own
        // PATCH, and that one must succeed for the badge to reach "Saved".
        await unblockAutoSave();
        await page.reload();
        await waitForAllLoadersToDisappear(page);
      });

      await test.step('Content should be synced and badge shows Saved', async () => {
        await waitForDraftSyncedIntoEditor(page, reloadDescription);
      });
    });

    test('no spurious sync when content is already saved — no PATCH on clean reload', async ({
      page,
    }) => {
      test.slow();

      const savedDescription = `Already saved ${uuid()}`;

      await test.step('Navigate to draft article A, type content, wait for auto-save', async () => {
        await navigateToArticle(page, draftArticleA.fullyQualifiedName);
        await page.fill('.om-block-editor', savedDescription);
        await waitForAutoSave(page);
      });

      let patchFired = false;
      page.on('response', (response) => {
        if (
          response
            .url()
            .includes(`/api/v1/contextCenter/pages/${draftArticleA.id}`) &&
          response.request().method() === 'PATCH'
        ) {
          patchFired = true;
        }
      });

      await test.step('Reload the same article', async () => {
        await navigateToArticle(page, draftArticleA.fullyQualifiedName);
        await waitForAllLoadersToDisappear(page);
      });

      await test.step('No PATCH should be fired (draft was already cleared after save)', async () => {
        // assertArticleEditorSaved waits up to 15 s for the Saved badge,
        // which is enough time for any spurious sync PATCH to have occurred.
        await assertArticleEditorSaved(page);
        expect(patchFired).toBe(false);
      });
    });

    test('draft cleared from localStorage when article is deleted', async ({
      page,
      browser,
    }) => {
      test.slow();

      let articleToDelete: KnowledgeCenterResponseDataType;

      await test.step('Create a temporary article via API', async () => {
        const { apiContext, afterAction } = await createNewPage(browser);

        articleToDelete = await createArticleViaApi(apiContext, {
          displayName: `Delete Draft Article ${uuid()}`,
          description: 'Article to be deleted with draft',
        });

        await afterAction();
      });

      await test.step('Navigate to the article and type content to create a draft', async () => {
        await navigateToArticle(page, articleToDelete.fullyQualifiedName);
        await page.fill('.om-block-editor', 'This draft should be deleted');
        await expect(page.getByTestId('content-change-state')).toHaveText(
          'Unsaved'
        );
        await waitForDraftPersisted(
          page,
          articleToDelete.id,
          'This draft should be deleted'
        );
      });

      await test.step('Navigate away to ensure draft is persisted in localStorage', async () => {
        await navigateToArticle(page, draftArticleB.fullyQualifiedName);
        await waitForAllLoadersToDisappear(page);

        const drafts = await readDraftStore(page);

        expect(Object.keys(drafts)).toContain(articleToDelete.id);
      });

      await test.step('Delete the article via the manage menu', async () => {
        await navigateToArticle(page, articleToDelete.fullyQualifiedName);

        const deleteResponse = page.waitForResponse(
          `/api/v1/contextCenter/pages/*?recursive=true&hardDelete=true`
        );

        await page.getByTestId('manage-button').first().click();
        await page.getByTestId('delete-btn').click();
        await expect(page.getByTestId('confirm-button')).toBeVisible();
        await page.getByTestId('confirm-button').click();

        const res = await deleteResponse;

        expect(res.status()).toBe(200);
      });

      await test.step('Draft should be removed from localStorage after deletion', async () => {
        const drafts = await readDraftStore(page);

        expect(Object.keys(drafts)).not.toContain(articleToDelete.id);
      });
    });

    test('multiple articles hold independent drafts simultaneously', async ({
      page,
    }) => {
      test.slow();

      const contentA = `Independent draft A ${uuid()}`;
      const contentB = `Independent draft B ${uuid()}`;

      await test.step('Type in draft article A without saving', async () => {
        await navigateToArticle(page, draftArticleA.fullyQualifiedName);
        await page.fill('.om-block-editor', contentA);
        await expect(page.getByTestId('content-change-state')).toHaveText(
          'Unsaved'
        );
        await waitForDraftPersisted(page, draftArticleA.id, contentA);
      });

      await test.step('Navigate to draft article B and type without saving', async () => {
        await navigateToArticle(page, draftArticleB.fullyQualifiedName);
        await page.fill('.om-block-editor', contentB);
        await expect(page.getByTestId('content-change-state')).toHaveText(
          'Unsaved'
        );
        await waitForDraftPersisted(page, draftArticleB.id, contentB);
      });

      await test.step('Reload Article B — its own draft should be synced', async () => {
        await page.reload();
        await waitForAllLoadersToDisappear(page);

        await waitForDraftSyncedIntoEditor(page, contentB);
      });

      await test.step('Navigate to Article A — its independent draft should also be synced', async () => {
        await navigateToArticle(page, draftArticleA.fullyQualifiedName);
        await waitForAllLoadersToDisappear(page);

        await waitForDraftSyncedIntoEditor(page, contentA);
      });
    });
  });
});
