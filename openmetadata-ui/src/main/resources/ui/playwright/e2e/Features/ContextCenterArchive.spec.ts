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
import {
  createNewPage,
  getDefaultAdminAPIContext,
  redirectToHomePage,
  uuid,
} from '../../utils/common';
import {
  ContextCenterFolder,
  createDisposableArchivedDocument,
  getDocumentRowByName,
  getDocumentSearchInput,
  navigateToArchive,
  navigateToDocuments,
  openUploadModal,
  revealFolderRow,
  scrollUntilResponse,
  searchAndGetDocumentRow,
  selectFolderInSidebar,
  softDeleteDocument,
  uploadFileViaModal,
  waitForDocumentAbsentFromSearch,
  waitForDocumentInArchive,
  waitForDocumentPermanentlyDeleted,
} from '../../utils/ContextCenterUtil';
import { test } from '../fixtures/pages';

test.use({ storageState: 'playwright/.auth/admin.json' });
const ARCHIVE_PAGE_SIZE = 15;

// ─── Suite ────────────────────────────────────────────────────────────────────

test.describe('Context Center - Archive Page', () => {
  let documentId = '';
  const folderName = `archive-test-folder-${uuid()}`;
  const documentFileName = `archive-test-${uuid()}.txt`;

  test.beforeAll(async ({ browser }) => {
    const { apiContext, afterAction } = await createNewPage(browser);

    await apiContext.post('/api/v1/contextCenter/drive/folders', {
      data: {
        displayName: folderName,
        name: folderName,
      },
    });

    await afterAction();
  });

  test.beforeEach(async ({ page }) => {
    await redirectToHomePage(page);
  });

  test('full document lifecycle: folder expand icon, upload, delete, restore, and permanent delete', async ({
    browser,
    page,
  }) => {
    test.slow();

    let permanentlyDeletedId = '';

    // ── 1. Navigate to documents page ───────────────────────────────────────

    await test.step('navigate to documents page and verify folder is in sidebar', async () => {
      await navigateToDocuments(page);
      const folderRow = await revealFolderRow(page, folderName);
      await expect(folderRow).toBeVisible();
    });

    // ── 2. Expand icon NOT visible on empty folder ───────────────────────────

    await test.step('expand icon is not visible for an empty folder', async () => {
      const folderRow = await revealFolderRow(page, folderName);
      const expandBtn = folderRow.locator('button[slot="chevron"]');
      await expect(expandBtn).toHaveClass(/tw:invisible/);
    });

    // ── 3. Upload document to folder via UI ──────────────────────────────────

    await test.step('upload document to folder via UI', async () => {
      await selectFolderInSidebar(page, folderName);
      await openUploadModal(page);
      documentId = await uploadFileViaModal(
        page,
        documentFileName,
        'archive lifecycle test content'
      );
    });

    // ── 4. Expand icon IS visible after upload ───────────────────────────────

    await test.step('expand icon is visible after uploading a file to the folder', async () => {
      const folderRow = await revealFolderRow(page, folderName);
      const expandBtn = folderRow.locator('button[slot="chevron"]');
      await expect(expandBtn).not.toHaveClass(/tw:invisible/);
    });

    // ── 5. Folder name visible on document card ──────────────────────────────

    await test.step('folder name is visible on the document card row', async () => {
      const docRow = getDocumentRowByName(page, documentFileName);
      await expect(docRow).toBeVisible();
      await expect(docRow.getByTestId('document-folder-name')).toContainText(
        folderName
      );
    });

    // ── 6. Expand folder in sidebar, file is visible ─────────────────────────

    await test.step('expanding folder in sidebar shows the uploaded file', async () => {
      const folderRow = await revealFolderRow(page, folderName);
      const expandBtn = folderRow.locator('button[slot="chevron"]');
      await expandBtn.click();

      await expect(
        page.getByRole('treegrid').getByRole('row', { name: documentFileName })
      ).toBeVisible();
    });

    // ── 7. Soft delete document ──────────────────────────────────────────────

    await test.step('soft delete the document', async () => {
      await softDeleteDocument(page, `document-row-${documentId}`);
    });

    // ── 8. Expand icon NOT visible after delete ──────────────────────────────

    await test.step('expand icon is not visible after deleting the only file', async () => {
      const folderRow = await revealFolderRow(page, folderName);
      const expandBtn = folderRow.locator('button[slot="chevron"]');
      await expect(expandBtn).toHaveClass(/tw:invisible/);
    });

    // ── 9. Search — document NOT visible ────────────────────────────────────

    await test.step('searching for the deleted document returns no results', async () => {
      const { apiContext, afterAction } = await getDefaultAdminAPIContext(
        browser
      );
      await waitForDocumentAbsentFromSearch(apiContext, documentFileName);
      await afterAction();

      const searchInput = getDocumentSearchInput(page);

      const searchResPromise = page.waitForResponse((response) => {
        const url = new URL(response.url());
        return (
          response.request().method() === 'GET' &&
          url.pathname === '/api/v1/search/query' &&
          url.searchParams.get('index') === 'contextFile' &&
          Boolean(url.searchParams.get('q')?.includes(documentFileName))
        );
      });
      await searchInput.fill('');
      await searchInput.fill(documentFileName);
      expect((await searchResPromise).status()).toBe(200);
      await expect(getDocumentRowByName(page, documentFileName)).toBeHidden();
    });

    // ── 10. Archive page — poll until first document appears ─────────────────

    await test.step('archive API returns the soft-deleted document', async () => {
      const { apiContext, afterAction } = await createNewPage(browser);
      await waitForDocumentInArchive(apiContext, documentId);
      await afterAction();

      await navigateToArchive(page);
      const archiveRow = page.getByTestId(`archive-row-${documentId}`);
      if (!(await archiveRow.isVisible())) {
        await scrollUntilResponse(
          page,
          page.getByTestId('archive-view'),
          archiveRow,
          (res) =>
            res.url().includes('/api/v1/contextCenter/drive/files') &&
            res.url().includes('after=') &&
            res.request().method() === 'GET'
        );
      }
    });

    // ── 11. Restore document ─────────────────────────────────────────────────

    await test.step('restore the archived document', async () => {
      const archiveRow = page.getByTestId(`archive-row-${documentId}`);

      const restoreResPromise = page.waitForResponse(
        (res) =>
          res.url().includes('/api/v1/contextCenter/drive/files/restore') &&
          res.request().method() === 'PUT'
      );
      await archiveRow.getByTestId('restore-btn').click();
      const restoreRes = await restoreResPromise;
      expect(restoreRes.status()).toBe(200);

      await expect(archiveRow).not.toBeVisible();
    });

    // ── 12. Restored document visible on documents page ──────────────────────

    await test.step('restored document is visible on the documents page', async () => {
      await navigateToDocuments(page);
      const documentRow = await searchAndGetDocumentRow(page, documentFileName);
      await expect(documentRow).toBeVisible();
    });

    // ── 13. folder name visible on restored document ───────────────────────────────

    await test.step('restored document has folder name (restored to root)', async () => {
      const docRow = page.getByTestId(`document-row-${documentId}`);
      await expect(docRow.getByTestId('document-folder-name')).toBeVisible();
    });

    // ── 14. Soft delete restored document again ───────────────────────────────

    await test.step('soft delete the restored document', async () => {
      // Stay on step 12's search result: the unfiltered list is paged, and
      // files from parallel workers can push this one off the first page.
      await softDeleteDocument(page, `document-row-${documentId}`);
    });

    // ── 15. Archive page — poll until second delete appears ───────────────────

    await test.step('archive API returns the re-deleted document', async () => {
      const { apiContext, afterAction } = await createNewPage(browser);
      await waitForDocumentInArchive(apiContext, documentId);
      await afterAction();

      await navigateToArchive(page);
      const archiveRow = page.getByTestId(`archive-row-${documentId}`);
      if (!(await archiveRow.isVisible())) {
        await scrollUntilResponse(
          page,
          page.getByTestId('archive-view'),
          archiveRow,
          (res) =>
            res.url().includes('/api/v1/contextCenter/drive/files') &&
            res.url().includes('after=') &&
            res.request().method() === 'GET'
        );
      }
    });

    // ── 16. Permanently delete ────────────────────────────────────────────────

    await test.step('permanently delete the document from the archive', async () => {
      const archiveRow = page.getByTestId(`archive-row-${documentId}`);
      await archiveRow.getByTestId('delete-btn').click();

      const hardDeleteResPromise = page.waitForResponse(
        (res) =>
          res.url().includes(`/contextCenter/drive/files/${documentId}`) &&
          res.url().includes('hardDelete=true')
      );
      await page.getByTestId('confirm-button').click();
      const hardDeleteRes = await hardDeleteResPromise;
      expect([200, 202]).toContain(hardDeleteRes.status());

      permanentlyDeletedId = documentId;
      documentId = '';

      await expect(
        page.getByTestId(`archive-row-${permanentlyDeletedId}`)
      ).not.toBeVisible();
    });

    // ── 17. Verify NOT in archive (API) ──────────────────────────────────────

    await test.step('permanently deleted document is absent from the archive API', async () => {
      const { apiContext, afterAction } = await createNewPage(browser);
      await waitForDocumentPermanentlyDeleted(apiContext, permanentlyDeletedId);
      await afterAction();
    });

    // ── 18. Verify NOT on documents page ─────────────────────────────────────

    await test.step('permanently deleted document is absent from the documents page', async () => {
      await navigateToDocuments(page);
      await expect(
        page.getByTestId(`document-row-${permanentlyDeletedId}`)
      ).not.toBeVisible();
    });

    // ── 19. Verify NOT in documents search ───────────────────────────────────

    await test.step('permanently deleted document is absent from documents search', async () => {
      const { apiContext, afterAction } = await getDefaultAdminAPIContext(
        browser
      );
      await waitForDocumentAbsentFromSearch(apiContext, documentFileName);
      await afterAction();

      const searchInput = getDocumentSearchInput(page);

      const searchResPromise = page.waitForResponse((response) => {
        const url = new URL(response.url());
        return (
          response.request().method() === 'GET' &&
          url.pathname === '/api/v1/search/query' &&
          url.searchParams.get('index') === 'contextFile' &&
          Boolean(url.searchParams.get('q')?.includes(documentFileName))
        );
      });
      await searchInput.fill('');
      await searchInput.fill(documentFileName);
      expect((await searchResPromise).status()).toBe(200);
      await expect(
        page.getByTestId(`document-row-${permanentlyDeletedId}`)
      ).toBeHidden();
    });
  });
});

// ─── Suite: Folder delete — file absent from search and archive ────────────────

test.describe('Context Center - Folder Delete: file absent from search and archive', () => {
  let folder: ContextCenterFolder;
  let documentId = '';
  const folderName = `folder-delete-test-${uuid()}`;
  const documentFileName = `folder-delete-doc-${uuid()}.txt`;

  test.beforeAll(async ({ browser }) => {
    const { apiContext, afterAction } = await createNewPage(browser);

    const folderRes = await apiContext.post(
      '/api/v1/contextCenter/drive/folders',
      {
        data: {
          displayName: folderName,
          name: folderName,
        },
      }
    );
    expect(folderRes.status()).toBe(201);
    folder = (await folderRes.json()) as ContextCenterFolder;

    await afterAction();
  });

  test.beforeEach(async ({ page }) => {
    await redirectToHomePage(page);
  });

  test(
    'file in deleted folder is absent from search and not added to archive',
    migratedTo.javaIT(
      'ContextFileIT#testSoftDeletingAFolderArchivesItsFilesAndDropsThemFromSearch'
    ),
    async ({ browser, page }) => {
      test.slow();

      // ── 1. Navigate to documents page ───────────────────────────────────────

      await test.step('navigate to documents page and verify folder in sidebar', async () => {
        await navigateToDocuments(page);
        const folderRow = await revealFolderRow(page, folderName);
        await expect(folderRow).toBeVisible();
      });

      // ── 2. Upload document to folder via UI ──────────────────────────────────

      await test.step('upload document into folder via UI', async () => {
        await selectFolderInSidebar(page, folderName);
        await openUploadModal(page);
        documentId = await uploadFileViaModal(
          page,
          documentFileName,
          'folder delete archive test content'
        );
      });

      // ── 3. File is visible in the documents list ─────────────────────────────

      await test.step('uploaded file is visible with correct folder label', async () => {
        const docRow = getDocumentRowByName(page, documentFileName);
        await expect(docRow).toBeVisible();
        await expect(docRow.getByTestId('document-folder-name')).toContainText(
          folderName
        );
      });

      // ── 4. Soft-delete the folder via API ────────────────────────────────────

      await test.step('soft-delete the folder via UI', async () => {
        const folderId = folder.id;
        const folderRow = await revealFolderRow(
          page,
          folder?.displayName || folder.name
        );
        await folderRow.hover(); // reveals the hidden delete button

        const deleteFolderBtn = page.getByTestId(
          `delete-folder-btn-${folderId}`
        );
        await deleteFolderBtn.scrollIntoViewIfNeeded();
        await expect(deleteFolderBtn).toBeVisible();
        await deleteFolderBtn.click();

        await expect(page.getByTestId('modal-header')).toBeVisible();

        const folderDeleteResPromise = page.waitForResponse(
          (res) =>
            res
              .url()
              .includes(`/api/v1/contextCenter/drive/folders/${folderId}`) &&
            res.request().method() === 'DELETE'
        );
        await page.getByTestId('confirm-button').click();
        const folderDeleteRes = await folderDeleteResPromise;
        expect(folderDeleteRes.status()).toBe(200);
        await expect(page.getByTestId('document-row-skeleton')).toHaveCount(0);
      });

      // ── 5. File is absent from documents search ──────────────────────────────

      await test.step('file is no longer visible in documents search after folder delete', async () => {
        const { apiContext, afterAction } = await getDefaultAdminAPIContext(
          browser
        );
        await waitForDocumentAbsentFromSearch(apiContext, documentFileName);
        await afterAction();

        const searchInput = getDocumentSearchInput(page);

        const searchResPromise = page.waitForResponse((response) => {
          const url = new URL(response.url());
          return (
            response.request().method() === 'GET' &&
            url.pathname === '/api/v1/search/query' &&
            url.searchParams.get('index') === 'contextFile' &&
            Boolean(url.searchParams.get('q')?.includes(documentFileName))
          );
        });
        await searchInput.fill('');
        await searchInput.fill(documentFileName);
        expect((await searchResPromise).status()).toBe(200);
        await expect(getDocumentRowByName(page, documentFileName)).toBeHidden();
      });

      // ── 6. Archive page UI — file row is absent ───────────────────────────────

      await test.step('file should be visibile in the archive page', async () => {
        const { apiContext, afterAction } = await getDefaultAdminAPIContext(
          browser
        );
        try {
          await waitForDocumentInArchive(apiContext, documentId);
        } finally {
          await afterAction();
        }
        await navigateToArchive(page);
        const archiveRow = page.getByTestId(`archive-row-${documentId}`);
        if (!(await archiveRow.isVisible())) {
          await scrollUntilResponse(
            page,
            page.getByTestId('archive-view'),
            archiveRow,
            (res) =>
              res.url().includes('/api/v1/contextCenter/drive/files') &&
              res.url().includes('after=') &&
              res.request().method() === 'GET'
          );
        }
      });
    }
  );
});

// ─── Suite: Archive lazy-loading (infinite scroll) ──────────────────────────

test.describe('Context Center - Archive Page Lazy Loading', () => {
  test.beforeAll(async ({ browser }) => {
    // Each upload waits up to 90s for context extraction before it can be
    // archived, and 18 queued at once outrun the default 60s hook timeout.
    test.setTimeout(3 * 60 * 1000);
    const namePrefix = `archive-lazy-load-${uuid()}`;
    const { apiContext, afterAction } = await createNewPage(browser);

    const uploads = Array.from({ length: 18 }, (_, i) =>
      createDisposableArchivedDocument(apiContext, `${namePrefix}-${i}`)
    );
    await Promise.all(uploads);

    await afterAction();
  });

  test.beforeEach(async ({ page }) => {
    await redirectToHomePage(page);
  });

  test(
    'archive page lazy-loads more rows on scroll within its own scroll container',
    migratedTo.browser(
      'src/pages/ContextCenterPage/ContextCenterArchivePage/ContextCenterArchivePage.browser.test.tsx'
    ),
    async ({ page }) => {
      test.slow();

      const archiveView = page.getByTestId('archive-view');

      await test.step('navigate to archive and wait for the initial page of results', async () => {
        const listResPromise = page.waitForResponse(
          (res) =>
            res.url().includes('/api/v1/contextCenter/drive/files') &&
            res.url().includes('include=deleted') &&
            res.request().method() === 'GET'
        );
        await navigateToArchive(page);
        const listRes = await listResPromise;
        expect(listRes.status()).toBe(200);

        const body = await listRes.json();
        expect(body.data.length).toBeLessThanOrEqual(ARCHIVE_PAGE_SIZE);
        expect(body.paging.after).toBeTruthy();
      });

      await expect(archiveView).toBeVisible();

      const getRowCount = () =>
        archiveView.locator('[data-testid^="archive-row-"]').count();

      const initialRowCount = await getRowCount();
      expect(initialRowCount).toBeLessThanOrEqual(ARCHIVE_PAGE_SIZE);

      await test.step('scrolling to the bottom of the archive list fetches more rows (after= request) and appends them', async () => {
        const moreResPromise = page.waitForResponse(
          (res) =>
            res.url().includes('/api/v1/contextCenter/drive/files') &&
            res.url().includes('after=') &&
            res.request().method() === 'GET'
        );

        await archiveView.evaluate((element) => {
          element.scrollTop = element.scrollHeight;
          element.dispatchEvent(new Event('scroll', { bubbles: true }));
        });

        const moreRes = await moreResPromise;
        expect(moreRes.status()).toBe(200);

        await expect
          .poll(() => getRowCount(), {
            message: 'row count did not grow after scrolling to load more',
            timeout: 15000,
          })
          .toBeGreaterThan(initialRowCount);
      });
    }
  );
});
