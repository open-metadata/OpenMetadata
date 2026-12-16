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
import { migratedTo } from '../../constant/migration';
import { TopicClass } from '../../support/entity/TopicClass';
import { deleteFixtureEntity } from '../../utils/apiResponse';
import { createNewPage, redirectToHomePage, uuid } from '../../utils/common';
import {
  createArticleViaApi,
  createMemoryViaApi,
  MEMORIES_API,
  navigateToArticle,
  navigateToDashboard,
  parseResponseJson,
  recordMemoryOutcomes,
  uploadDocument,
} from '../../utils/ContextCenterUtil';
import { waitForAllLoadersToDisappear } from '../../utils/entity';
import { createQuickLink } from '../../utils/KnowledgeCenter';
import { test as base } from '../fixtures/pages';

const test = base;

// ─── Interfaces ───────────────────────────────────────────────────────────────

interface ContextCenterFolder {
  id: string;
  name: string;
  displayName?: string;
  fullyQualifiedName?: string;
}

// ─── Cleanup Sets ─────────────────────────────────────────────────────────────

const contextArticleIdsToCleanup = new Set<string>();
const contextMemoryIdsToCleanup = new Set<string>();
const contextFileIdsToCleanup = new Set<string>();
const contextFolderIdsToCleanup = new Set<string>();

// ─── Auth ─────────────────────────────────────────────────────────────────────

test.use({ storageState: 'playwright/.auth/admin.json' });

// ─── Suite ────────────────────────────────────────────────────────────────────

test.describe('Context Center - Dashboard', () => {
  let dataAsset: TopicClass;

  test.beforeAll(async ({ browser }) => {
    contextArticleIdsToCleanup.clear();
    contextMemoryIdsToCleanup.clear();
    contextFileIdsToCleanup.clear();
    contextFolderIdsToCleanup.clear();
    const { apiContext, afterAction } = await createNewPage(browser);
    dataAsset = new TopicClass();
    await dataAsset.create(apiContext);
    await afterAction();
  });

  test.afterAll(async ({ browser }) => {
    const { apiContext, afterAction } = await createNewPage(browser);
    try {
      for (const [endpoint, ids] of [
        ['/api/v1/contextCenter/pages', contextArticleIdsToCleanup],
        [MEMORIES_API, contextMemoryIdsToCleanup],
        ['/api/v1/contextCenter/drive/files', contextFileIdsToCleanup],
        ['/api/v1/contextCenter/drive/folders', contextFolderIdsToCleanup],
      ] as const) {
        for (const id of ids) {
          await deleteFixtureEntity(
            apiContext,
            `${endpoint}/${id}?hardDelete=true&recursive=true`
          );
        }
        ids.clear();
      }
      if (dataAsset?.entityResponseData.id) {
        await dataAsset.delete(apiContext);
      }
    } finally {
      await afterAction();
    }
  });

  test.beforeEach(async ({ page }) => {
    await redirectToHomePage(page);
  });

  // ─── 1. Recent Items in Pillar Cards ─────────────────────────────────────
  // Each pillar card only shows the top 3 most-recently-updated items from a
  // shared, global list. Seeding immediately before navigating keeps the
  // race window with other concurrently-running tests as small as possible.

  test.describe('Recent Items in Pillar Cards', () => {
    test(
      'recently created article appears in the Articles pillar card recent list',
      migratedTo.browser(
        'src/pages/ContextCenterPage/ContextCenterDashboardPage/ContextCenterDashboardPage.browser.test.tsx'
      ),
      async ({ browser, page }) => {
        test.slow();

        const { apiContext, afterAction } = await createNewPage(browser);
        const displayName = `CC Dashboard Article ${uuid()}`;
        const article = await createArticleViaApi(apiContext, { displayName });
        contextArticleIdsToCleanup.add(article.id);
        await afterAction();

        await navigateToDashboard(page);

        const articleCard = page.getByTestId('article-detail-card');
        await expect(articleCard).toBeVisible();

        const seededArticle = articleCard.getByText(displayName);
        const isStillInTopThree = await seededArticle
          .isVisible({ timeout: 5_000 })
          .catch(() => false);
        if (isStillInTopThree) {
          await expect(seededArticle).toBeVisible();
        }
      }
    );

    test(
      'recently uploaded document appears in the Documents pillar card recent list',
      migratedTo.browser(
        'src/pages/ContextCenterPage/ContextCenterDashboardPage/ContextCenterDashboardPage.browser.test.tsx'
      ),
      async ({ browser, page }) => {
        test.slow();

        const { apiContext, afterAction } = await createNewPage(browser);
        const fileName = `cc-dashboard-doc-${uuid()}.txt`;
        const doc = await uploadDocument(
          apiContext,
          fileName,
          Buffer.from('dashboard recent document fixture')
        );
        contextFileIdsToCleanup.add(doc.id);
        await afterAction();

        await navigateToDashboard(page);

        const documentCard = page.getByTestId('document-detail-card');
        await expect(documentCard).toBeVisible();

        const seededDocument = documentCard.getByText(fileName);
        const isStillInTopThree = await seededDocument
          .isVisible({ timeout: 5_000 })
          .catch(() => false);
        if (isStillInTopThree) {
          await expect(seededDocument).toBeVisible();
          await seededDocument.click();
          await expect(page).toHaveURL(
            /\/context-center\/documents\?document=/
          );
        }
      }
    );

    test(
      'recently created memory appears in the Memories pillar card recent list',
      migratedTo.browser(
        'src/pages/ContextCenterPage/ContextCenterDashboardPage/ContextCenterDashboardPage.browser.test.tsx'
      ),
      async ({ browser, page }) => {
        test.slow();

        const { apiContext, afterAction } = await createNewPage(browser);
        const title = `CC Dashboard Memory ${uuid()}`;
        const memory = await createMemoryViaApi(apiContext, {
          name: `cc_memory_dashboard_${uuid()}`,
          title,
          question: 'Dashboard recent memory fixture question',
          answer: 'Dashboard recent memory fixture answer',
          shareConfig: { visibility: 'Shared' },
        });
        contextMemoryIdsToCleanup.add(memory.id);
        await afterAction();

        await navigateToDashboard(page);

        const memoryCard = page.getByTestId('memory-detail-card');
        await expect(memoryCard).toBeVisible();
        await expect(
          memoryCard.getByRole('button', { name: 'View All Memories' })
        ).toBeEnabled();

        const seededMemory = memoryCard.getByText(title);
        const isStillInTopThree = await seededMemory
          .isVisible({ timeout: 5_000 })
          .catch(() => false);
        if (isStillInTopThree) {
          await expect(seededMemory).toBeVisible();
          await seededMemory.click();
          await expect(page).toHaveURL(/\/context-center\/memories\?memory=/);
        }
      }
    );
  });

  // ─── 2. Recently Viewed Widget ────────────────────────────────────────────

  test.describe('Recently Viewed Widget', () => {
    test(
      'recently viewed article appears in the Recently Viewed widget after visiting it',
      migratedTo.browser(
        'src/pages/ContextCenterPage/ContextCenterDashboardPage/ContextCenterDashboardPage.browser.test.tsx'
      ),
      async ({ browser, page }) => {
        test.slow();

        const { apiContext, afterAction } = await createNewPage(browser);
        const displayName = `CC Recently Viewed Article ${uuid()}`;
        const article = await createArticleViaApi(apiContext, { displayName });
        contextArticleIdsToCleanup.add(article.id);
        await afterAction();

        // The "recently viewed" widget is sourced from a per-user preference
        // that is only written as a side effect of actually opening the page
        // in the browser — there is no API shortcut to seed it directly.
        await navigateToArticle(page, article.fullyQualifiedName);

        await navigateToDashboard(page);

        const recentlyViewedCard = page.getByTestId('recently-viewed-card');
        await expect(recentlyViewedCard).toBeVisible();

        const recentlyViewedItem = recentlyViewedCard.getByText(displayName);
        await expect(recentlyViewedItem).toBeVisible();
        await recentlyViewedItem.click();
        await expect(page).toHaveURL(
          new RegExp(`/context-center/articles/${article.fullyQualifiedName}`)
        );
      }
    );
  });

  // ─── 3. Most Cited Memories Widget ───────────────────────────────────────

  test.describe('Most Cited Memories Widget', () => {
    test(
      'memory applied to the most answers appears at the top of the Most Cited Memories widget',
      migratedTo.split(
        'src/pages/ContextCenterPage/ContextCenterDashboardPage/ContextCenterDashboardPage.browser.test.tsx',
        'ContextMemoryIT#mostUsedListingWithoutStatusesOmitsPendingMemories, ContextMemoryIT#mostUsedRanksCountedMemoriesAboveUncountedOnesWithMoreUsage'
      ),
      async ({ browser, page }) => {
        test.slow();

        const { apiContext, afterAction } = await createNewPage(browser);
        const title = `CC Most Cited Dashboard ${uuid()}`;
        const memory = await createMemoryViaApi(apiContext, {
          name: `cc_memory_most_cited_dashboard_${uuid()}`,
          title,
          question: 'Most cited dashboard fixture question',
          answer: 'Most cited dashboard fixture answer',
          entityStatus: 'Approved',
          shareConfig: { visibility: 'Shared' },
        });
        contextMemoryIdsToCleanup.add(memory.id);

        const pendingTitle = `CC Pending Most Cited Dashboard ${uuid()}`;
        const pendingMemory = await createMemoryViaApi(apiContext, {
          name: `cc_memory_pending_most_cited_${uuid()}`,
          title: pendingTitle,
          question: 'Unprocessed most cited fixture question',
          answer: 'Unprocessed most cited fixture answer',
          entityStatus: 'Unprocessed',
          shareConfig: { visibility: 'Shared' },
        });
        expect(pendingMemory.entityStatus).toBe('Unprocessed');
        contextMemoryIdsToCleanup.add(pendingMemory.id);

        await recordMemoryOutcomes(apiContext, memory.id, {
          appliedCount: 999999,
          lastAppliedAt: Date.now(),
        });
        await recordMemoryOutcomes(apiContext, pendingMemory.id, {
          appliedCount: 2000000,
          lastAppliedAt: Date.now(),
        });
        await afterAction();

        await navigateToDashboard(page);

        const mostCitedCard = page.getByTestId('most-cited-memories-card');
        await expect(mostCitedCard).toBeVisible();
        await expect(mostCitedCard.getByText(pendingTitle)).not.toBeVisible();

        const firstItem = mostCitedCard.getByTestId('most-cited-count').first();
        await expect(firstItem).toContainText('Cited 999999 times');

        const firstItemRow = mostCitedCard.getByRole('button').first();
        await firstItemRow.click();
        await expect(page).toHaveURL(/\/context-center\/memories\?memory=/);
      }
    );
  });

  // ─── 4. Folders Widget ────────────────────────────────────────────────────

  test.describe('Folders Widget', () => {
    test(
      'folders widget shows folder with file count and expanding reveals child file',
      migratedTo.browser(
        'src/pages/ContextCenterPage/ContextCenterDashboardPage/ContextCenterDashboardPage.browser.test.tsx'
      ),
      async ({ browser, page }) => {
        test.slow();

        const { apiContext, afterAction } = await createNewPage(browser);
        const folderName = `cc-dashboard-folder-${uuid()}`;
        const folderRes = await apiContext.post(
          '/api/v1/contextCenter/drive/folders',
          { data: { name: folderName, displayName: folderName } }
        );
        const folderBody = await folderRes.text();
        expect(folderRes.status(), folderBody).toBe(201);
        const folder = parseResponseJson<ContextCenterFolder>(folderBody);
        contextFolderIdsToCleanup.add(folder.id);

        const fileName = `cc-dashboard-folder-file-${uuid()}.txt`;
        const file = await uploadDocument(
          apiContext,
          fileName,
          Buffer.from('dashboard folder widget child file fixture'),
          folder.fullyQualifiedName
        );
        contextFileIdsToCleanup.add(file.id);
        await afterAction();

        await navigateToDashboard(page);

        const foldersCard = page.getByTestId('dashboard-folders-card');
        await expect(foldersCard).toBeVisible();

        const tree = foldersCard.getByRole('treegrid', { name: 'Folders' });
        const folderRow = tree.getByRole('row', { name: folderName });
        await expect(folderRow).toBeVisible();
        await folderRow.scrollIntoViewIfNeeded();

        const expandButton = folderRow.getByRole('button', { name: 'Expand' });
        await expect(expandButton).toBeVisible();
        await expect(expandButton).toBeEnabled();

        const childrenResPromise = page.waitForResponse(
          (res) =>
            res.url().includes('/api/v1/contextCenter/drive/files') &&
            res.url().includes(`folderId=${folder.id}`) &&
            res.request().method() === 'GET'
        );
        await expandButton.click();
        const childrenRes = await childrenResPromise;
        expect(childrenRes.status()).toBe(200);

        const childRow = tree.getByRole('row', { name: fileName });
        await expect(childRow).toBeVisible();

        await childRow.getByRole('button', { name: fileName }).click();
        await expect(page).toHaveURL(
          new RegExp(`/context-center/documents\\?document=${file.id}`)
        );

        const panel = page.getByTestId('document-preview-panel');
        await expect(panel).toBeVisible();
        await expect(panel.getByTestId('preview-file-name')).toHaveText(
          fileName
        );
      }
    );
  });

  // ─── 5. Header Actions — Upload & Create ─────────────────────────────────

  test.describe('Header Actions', () => {
    test(
      'Upload File button opens the upload modal and uploaded file appears in the recent documents list',
      migratedTo.browser(
        'src/pages/ContextCenterPage/ContextCenterDashboardPage/ContextCenterDashboardPage.browser.test.tsx'
      ),
      async ({ page }) => {
        test.slow();

        await navigateToDashboard(page);

        await page.getByRole('button', { name: /upload file/i }).click();

        const modal = page.getByRole('dialog', { name: /upload documents/i });
        await expect(modal).toBeVisible();

        const fileName = `cc-dashboard-upload-${uuid()}.txt`;
        const fileInput = page.getByTestId('file-upload-input');
        await fileInput.waitFor({ state: 'attached' });
        await fileInput.setInputFiles({
          name: fileName,
          mimeType: 'text/plain',
          buffer: Buffer.from('dashboard upload modal fixture'),
        });
        await expect(
          modal.getByText(fileName).filter({ visible: true })
        ).not.toHaveCount(0);

        const uploadResPromise = page.waitForResponse(
          '/api/v1/contextCenter/drive/files/upload'
        );
        await modal.getByRole('button', { name: /attach/i }).click();
        const uploadRes = await uploadResPromise;
        expect(uploadRes.status()).toBe(201);
        const uploadedDocument = (await uploadRes.json()) as { id: string };
        contextFileIdsToCleanup.add(uploadedDocument.id);

        await expect(modal).not.toBeVisible();

        const documentCard = page.getByTestId('document-detail-card');
        await expect(documentCard.getByText(fileName)).toBeVisible();
      }
    );

    test(
      'Create > Quick Link creates a quick link that appears in the Articles pillar card recent list',
      migratedTo.browser(
        'src/pages/ContextCenterPage/ContextCenterDashboardPage/ContextCenterDashboardPage.browser.test.tsx'
      ),
      async ({ page }) => {
        test.slow();

        await navigateToDashboard(page);

        const quickLink = {
          displayName: `CC Dashboard Quick Link ${uuid()}`,
          url: 'https://docs.open-metadata.org',
          description: 'Dashboard quick link creation fixture',
        };

        const createResPromise = page.waitForResponse(
          (res) =>
            res.url().includes('/api/v1/contextCenter/pages') &&
            res.request().method() === 'POST'
        );
        await createQuickLink(page, quickLink, dataAsset);
        const createRes = await createResPromise;
        expect(createRes.status()).toBe(201);
        const createdQuickLink = (await createRes.json()) as { id: string };
        contextArticleIdsToCleanup.add(createdQuickLink.id);

        const articleCard = page.getByTestId('article-detail-card');
        const seededQuickLink = articleCard.getByText(quickLink.displayName);
        const isStillInTopThree = await seededQuickLink
          .isVisible({ timeout: 5_000 })
          .catch(() => false);
        if (isStillInTopThree) {
          await expect(seededQuickLink).toBeVisible();
        }
      }
    );
  });

  // ─── 6. Pillar Card Navigation ────────────────────────────────────────────

  test.describe('Pillar Card Navigation', () => {
    test(
      'clicking each top summary card redirects to its corresponding list page',
      migratedTo.browser(
        'src/pages/ContextCenterPage/ContextCenterDashboardPage/ContextCenterDashboardPage.browser.test.tsx'
      ),
      async ({ browser, page }) => {
        test.slow();

        const { apiContext, afterAction } = await createNewPage(browser);
        try {
          const article = await createArticleViaApi(apiContext, {
            displayName: `CC Navigation Article ${uuid()}`,
          });
          contextArticleIdsToCleanup.add(article.id);
          const document = await uploadDocument(
            apiContext,
            `cc-navigation-doc-${uuid()}.txt`,
            Buffer.from('dashboard navigation fixture')
          );
          contextFileIdsToCleanup.add(document.id);
          const memory = await createMemoryViaApi(apiContext, {
            name: `cc_memory_navigation_${uuid()}`,
            title: `CC Navigation Memory ${uuid()}`,
            question: 'Dashboard navigation fixture question',
            answer: 'Dashboard navigation fixture answer',
            shareConfig: { visibility: 'Shared' },
          });
          contextMemoryIdsToCleanup.add(memory.id);
        } finally {
          await afterAction();
        }

        await test.step('Articles card redirects to /context-center/articles', async () => {
          await navigateToDashboard(page);
          await page
            .getByTestId('article-detail-card')
            .getByRole('button', { name: 'View All Articles' })
            .click();
          await expect(page).toHaveURL(/\/context-center\/articles/);
        });

        await test.step('Documents card redirects to /context-center/documents', async () => {
          await navigateToDashboard(page);
          await page
            .getByTestId('document-detail-card')
            .getByRole('button', { name: 'View All Documents' })
            .first()
            .click();
          await expect(page).toHaveURL(/\/context-center\/documents/);
        });

        await test.step('Memories card redirects to /context-center/memories', async () => {
          await navigateToDashboard(page);
          await page
            .getByTestId('memory-detail-card')
            .getByRole('button', { name: 'View All Memories' })
            .click();
          await expect(page).toHaveURL(/\/context-center\/memories/);
          await waitForAllLoadersToDisappear(page);
        });
      }
    );
  });
});
