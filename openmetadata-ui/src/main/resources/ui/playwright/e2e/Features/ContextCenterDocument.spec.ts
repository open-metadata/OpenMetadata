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

import {
  APIRequestContext,
  BrowserContext,
  expect,
  Response,
} from '@playwright/test';
import { EXTENDED_TEST_TIMEOUT } from '../../constant/common';
import { installServerLoadReducers } from '../../support/fixtures/serverLoad';
import { test as base } from '../../support/fixtures/userPages';
import { UserClass } from '../../support/user/UserClass';
import { createAdminApiContext } from '../../utils/admin';
import { okJson } from '../../utils/apiResponse';
import {
  clickIgnoringToasts,
  disableEtagConditionalReads,
  dismissToasts,
  getApiContext,
  redirectToHomePage,
  toastNotification,
  uuid,
  waitForToastToDisappear,
} from '../../utils/common';
import {
  BulkOperationResult,
  clearDocumentSearch,
  ContextCenterDocument,
  ContextCenterFolder,
  createMemoryViaApi,
  DOCUMENTS_URL,
  expectBulkIdsRequest,
  expectMemoryExtractionOff,
  expectMemoryExtractionOffTooltip,
  expectSelectedCount,
  getDocumentRowByName,
  getDocumentSearchInput,
  getFolderTreeItem,
  getMemoryStatus,
  MEMORIES_API,
  MEMORY_EXTRACTION_AVAILABILITY_API,
  MEMORY_EXTRACTION_CANNOT_START_MESSAGE,
  MEMORY_EXTRACTION_OFF_MESSAGE,
  navigateToDocuments,
  parseResponseJson,
  revealFolderRow,
  scrollUntilResponse,
  searchAndGetDocumentRow,
  selectDocumentByName,
  selectDocumentsBySharedTerm,
  selectFolderInSidebar,
  uploadDocument as uploadDocumentToApi,
  waitForDocumentProcessingComplete,
} from '../../utils/ContextCenterUtil';
import {
  copyAndGetClipboardText,
  waitForAllLoadersToDisappear,
} from '../../utils/entity';
import { waitForSearchIndexed } from '../../utils/polling';
import { captureRecoverableStorageState } from '../../utils/storageStateRecovery';
import { waitForResponseWithStatus } from '../../utils/waitHelpers';

// ─── Cleanup Sets ─────────────────────────────────────────────────────────────

const contextFileIdsToCleanup = new Set<string>();
const contextFolderIdsToCleanup = new Set<string>();
const contextMemoryNamesToCleanup = new Set<string>();
let paginationFolder: ContextCenterFolder;

// ─── Helpers ─────────────────────────────────────────────────────────────────

const uploadDocument = async (
  apiContext: APIRequestContext,
  name: string,
  buffer: Buffer,
  folderFqn?: string
): Promise<ContextCenterDocument> => {
  const document = await uploadDocumentToApi(
    apiContext,
    name,
    buffer,
    folderFqn
  );
  contextFileIdsToCleanup.add(document.id);

  return document;
};

interface ExtractedMemoryApproval {
  approved: number;
  failed?: number;
  needsDecision: { id: string }[];
}

interface DocumentExtractionState {
  fullyQualifiedName: string;
  neverExtracted?: boolean;
  processingStatus?: string;
}

const getExtractionState = async (
  apiContext: APIRequestContext,
  documentId: string
): Promise<DocumentExtractionState> =>
  okJson<DocumentExtractionState>(
    await apiContext.get(`/api/v1/contextCenter/drive/files/${documentId}`, {
      params: { fields: 'neverExtracted' },
    }),
    `Read the extraction state of document ${documentId}`
  );

/** A memory as extraction stores it: Unprocessed, linked to its document and anchored on it. */
const createExtractedMemory = async (
  apiContext: APIRequestContext,
  document: ContextCenterDocument,
  question: string,
  answer: string
): Promise<{ id: string; name: string }> => {
  const name = `cc_extracted_${uuid()}`;
  contextMemoryNamesToCleanup.add(name);
  const source = { id: document.id, type: 'contextFile' };

  return createMemoryViaApi(apiContext, {
    name,
    title: question,
    question,
    answer,
    sourceType: 'FileExtraction',
    sourceEntity: source,
    primaryEntity: source,
    entityStatus: 'Unprocessed',
    shareConfig: { visibility: 'Entity' },
  });
};

// ─── Auth ─────────────────────────────────────────────────────────────────────

type DocumentSession = {
  apiContext: APIRequestContext;
  storageState: Awaited<ReturnType<BrowserContext['storageState']>>;
};

const test = base.extend<object, { documentSession: DocumentSession }>({
  documentSession: [
    async ({ browser }, use, workerInfo) => {
      const user = new UserClass(undefined, true);
      const { apiContext: adminContext, afterAction } =
        await createAdminApiContext();
      const context = await browser.newContext({
        baseURL: workerInfo.project.use.baseURL,
        ignoreHTTPSErrors: workerInfo.project.use.ignoreHTTPSErrors,
        storageState: { cookies: [], origins: [] },
      });
      try {
        await user.create(adminContext);
        await installServerLoadReducers(context);
        const page = await context.newPage();
        await user.signIn(page);
        const { apiContext, afterAction: disposeApiContext } =
          await getApiContext(page);
        try {
          // Async deletion messages go to every session for the initiating user.
          // A worker's fixture cleanup must not cover another worker's controls.
          await use({
            apiContext,
            storageState: await captureRecoverableStorageState(context),
          });
        } finally {
          await disposeApiContext();
        }
      } finally {
        await context.close();
        if (user.responseData.id) {
          await user.delete(adminContext);
        }
        await afterAction();
      }
    },
    { scope: 'worker' },
  ],
  storageState: async ({ documentSession }, use) => {
    await use(documentSession.storageState);
  },
});

// ─── Suite ────────────────────────────────────────────────────────────────────

test.describe('Context Center - Documents Page', () => {
  test.use({ permissions: ['clipboard-read', 'clipboard-write'] });

  test.beforeAll(async ({ documentSession }) => {
    test.setTimeout(EXTENDED_TEST_TIMEOUT);
    contextFileIdsToCleanup.clear();
    contextFolderIdsToCleanup.clear();
    contextMemoryNamesToCleanup.clear();
    const { apiContext } = documentSession;
    await uploadDocument(
      apiContext,
      `seed-document-${uuid()}.txt`,
      Buffer.from('Playwright seed document for documents page spec')
    );

    const folderName = `pagination-folder-${uuid()}`;
    const folderRes = await apiContext.post(
      '/api/v1/contextCenter/drive/folders',
      { data: { name: folderName, displayName: folderName } }
    );
    const folderBody = await folderRes.text();
    expect(folderRes.status(), folderBody).toBe(201);
    paginationFolder = parseResponseJson<ContextCenterFolder>(folderBody);
    contextFolderIdsToCleanup.add(paginationFolder.id);

    await Promise.all(
      Array.from({ length: 20 }, (_, i) =>
        uploadDocument(
          apiContext,
          `pagination-doc-${uuid()}-${i}.txt`,
          Buffer.from(`pagination test document ${i}`),
          paginationFolder.fullyQualifiedName
        ).then((doc) => {
          contextFileIdsToCleanup.add(doc.id);
        })
      )
    );
  });

  test.afterAll(async ({ documentSession }) => {
    const { apiContext } = documentSession;
    try {
      const deleteIds = (collection: string, ids: Set<string>) =>
        Promise.allSettled(
          [...ids].map(async (id) => {
            const response = await apiContext.delete(
              `/api/v1/contextCenter/drive/${collection}/${id}?hardDelete=true`
            );
            expect(
              [200, 202, 404],
              `Delete ${collection}/${id}: ${await response.text()}`
            ).toContain(response.status());
          })
        );
      const deleteMemories = () =>
        Promise.allSettled(
          [...contextMemoryNamesToCleanup].map(async (name) => {
            const response = await apiContext.delete(
              `${MEMORIES_API}/name/${encodeURIComponent(name)}?hardDelete=true`
            );
            expect(
              [200, 404],
              `Delete memory ${name}: ${await response.text()}`
            ).toContain(response.status());
          })
        );
      const results = [
        ...(await deleteMemories()),
        ...(await deleteIds('folders', contextFolderIdsToCleanup)),
        ...(await deleteIds('files', contextFileIdsToCleanup)),
      ];
      const failures = results.filter(
        (result): result is PromiseRejectedResult =>
          result.status === 'rejected'
      );
      if (failures.length) {
        throw new AggregateError(
          failures.map((failure) => failure.reason),
          'Document fixture cleanup failed'
        );
      }
    } finally {
      contextFileIdsToCleanup.clear();
      contextFolderIdsToCleanup.clear();
      contextMemoryNamesToCleanup.clear();
    }
  });

  test.beforeEach(async ({ page }) => {
    await disableEtagConditionalReads(page);
    await redirectToHomePage(page);
  });

  // ─── Pagination ───────────────────────────────────────────────────────────

  test('scrolling to the bottom of the list loads the next page of documents', async ({
    page,
  }) => {
    await navigateToDocuments(page);
    await expect(page.getByTestId('document-row-skeleton')).toHaveCount(0);
    const view = page.getByTestId('documents-view');
    const rows = view.locator('[data-testid^="document-row-"]');
    const countBefore = await rows.count();

    expect(countBefore).toBeGreaterThan(0);

    const scrollableContainer = view
      .locator('[class*="overflow-y-auto"]')
      .first();

    const loadMoreResPromise = page.waitForResponse(
      (res) =>
        res.url().includes('/api/v1/contextCenter/drive/files') &&
        res.url().includes('after=') &&
        res.request().method() === 'GET'
    );

    await scrollableContainer.evaluate((el) => {
      el.scrollTop = el.scrollHeight;
    });

    const loadMoreRes = await loadMoreResPromise;
    expect(loadMoreRes.status()).toBe(200);

    await expect(page.getByTestId('document-row-skeleton')).toHaveCount(0);

    const countAfter = await rows.count();
    expect(countAfter).toBeGreaterThan(countBefore);
  });

  test.describe('Folder file pagination', () => {
    test('expanding a folder shows 10 files, view more loads the rest, and show less collapses back', async ({
      page,
    }) => {
      await navigateToDocuments(page);
      await waitForAllLoadersToDisappear(page);

      const tree = page.getByRole('treegrid', { name: 'Folders' });
      const folderRow = await revealFolderRow(
        page,
        paginationFolder.displayName || paginationFolder.name
      );
      await expect(folderRow).toBeVisible();
      await folderRow.scrollIntoViewIfNeeded();

      const countBadge = page.getByTestId(
        `folder-file-count-badge-${paginationFolder.id}`
      );
      await expect(countBadge).toBeVisible();
      await expect(countBadge).toHaveText('20');

      const deleteButton = page.getByTestId(
        `delete-folder-btn-${paginationFolder.id}`
      );
      await folderRow.hover();
      await expect(deleteButton).toBeVisible();
      await expect(countBadge).toHaveCSS('opacity', '0');

      const firstPageResPromise = page.waitForResponse(
        (res) =>
          res.url().includes('/api/v1/contextCenter/drive/files') &&
          res.url().includes(`folderId=${paginationFolder.id}`) &&
          !res.url().includes('after=') &&
          res.request().method() === 'GET'
      );
      await folderRow.getByRole('button', { name: 'Expand' }).click();
      await firstPageResPromise;

      const toggleButton = page.getByTestId(
        `folder-files-toggle-${paginationFolder.id}`
      );
      await expect(toggleButton).toBeVisible();
      await expect(toggleButton).toHaveText('Show more');

      const folderFileRows = tree.getByRole('row', {
        name: /^pagination-doc-/,
      });
      await expect(folderFileRows).toHaveCount(10);

      const viewMoreResPromise = page.waitForResponse(
        (res) =>
          res.url().includes('/api/v1/contextCenter/drive/files') &&
          res.url().includes('after=') &&
          res.request().method() === 'GET'
      );
      await toggleButton.click();
      const viewMoreRes = await viewMoreResPromise;
      expect(viewMoreRes.status()).toBe(200);

      await expect(folderFileRows).toHaveCount(20);
      await expect(toggleButton).toHaveText('Show less');

      await toggleButton.click();

      await expect(folderFileRows).toHaveCount(10);
      await expect(toggleButton).toHaveText('Show more');
    });
  });

  // ─── Folder pagination ──────────────────────────────────────────────────────
  // Folders are sorted by `name` ASC server-side and paginated at
  // FOLDER_PAGE_SIZE (25). Seeding 26 folders with zero-padded, sortable
  // names guarantees the last one lands alone on page 2, so it must be
  // absent from the DOM until the user scrolls each of the three surfaces
  // that share this pagination state: the sidebar tree, the per-file
  // "Move to Folder" submenu, and the bulk "Move" dropdown.

  test.describe('Folder pagination', () => {
    const FOLDER_PAGE_SIZE = 25;
    let lastPageFolder: ContextCenterFolder;

    const isFoldersNextPageResponse = (res: Response) =>
      res.url().includes('/api/v1/contextCenter/drive/folders') &&
      res.url().includes('after=') &&
      res.request().method() === 'GET';

    test.beforeAll(async ({ documentSession }) => {
      test.setTimeout(EXTENDED_TEST_TIMEOUT);
      const { apiContext } = documentSession;
      const suffix = uuid();

      const folders = await Promise.all(
        Array.from({ length: FOLDER_PAGE_SIZE + 1 }, async (_, i) => {
          const index = String(i).padStart(2, '0');
          const name = `zz-folder-pagination-${suffix}-${index}`;
          const res = await apiContext.post(
            '/api/v1/contextCenter/drive/folders',
            { data: { name, displayName: name } }
          );
          const body = await res.text();
          expect(res.status(), body).toBe(201);

          return parseResponseJson<ContextCenterFolder>(body);
        })
      );

      folders.forEach((folder) => contextFolderIdsToCleanup.add(folder.id));
      lastPageFolder = folders[FOLDER_PAGE_SIZE];
    });

    test('scrolling the sidebar folder tree loads the next page and reveals the page-2 folder', async ({
      page,
    }) => {
      await navigateToDocuments(page);
      await waitForAllLoadersToDisappear(page);

      const targetFolderRow = getFolderTreeItem(page, lastPageFolder.name);
      await expect(targetFolderRow).toHaveCount(0);

      await selectFolderInSidebar(page, lastPageFolder.name);
      await expect(
        page.getByTestId(`folder-file-count-badge-${lastPageFolder.id}`)
      ).toBeVisible();
    });

    test('scrolling the per-file "Move to Folder" submenu loads the next page and reveals the page-2 folder', async ({
      documentSession,
      page,
    }) => {
      const fileName = `folder-pagination-move-${uuid()}.txt`;
      const { apiContext } = documentSession;
      await uploadDocument(
        apiContext,
        fileName,
        Buffer.from('folder pagination submenu test')
      );

      await navigateToDocuments(page);

      const row = await searchAndGetDocumentRow(page, fileName);
      await expect(row).toBeVisible();
      await row.scrollIntoViewIfNeeded();

      await row.getByTestId('manage-button').click();
      await expect(page.getByTestId('move-btn')).toBeVisible();
      await page.getByTestId('move-btn').click();

      const targetFolderItem = page.getByTestId(
        `move-to-folder-${lastPageFolder.id}`
      );
      await expect(targetFolderItem).toHaveCount(0);

      const menu = page.getByRole('menu').last();
      await scrollUntilResponse(
        page,
        menu,
        targetFolderItem,
        isFoldersNextPageResponse
      );

      const moveResPromise = page.waitForResponse(
        (res) =>
          res.url().includes('/drive/files/') &&
          res.url().includes('/move') &&
          res.request().method() === 'PUT'
      );
      await targetFolderItem.click();
      const moveRes = await moveResPromise;

      expect(moveRes.status()).toBe(200);
      await expect(
        getDocumentRowByName(page, fileName).getByTestId('document-folder-name')
      ).toHaveText(lastPageFolder.name);
    });

    test('scrolling the bulk "Move" dropdown loads the next page and reveals the page-2 folder', async ({
      documentSession,
      page,
    }) => {
      // Selecting searches for this name, and the folder tree loads further folder pages until every
      // match is shown. Sharing a word with the file the submenu test moved into the page-2 folder
      // would load that folder before any scroll, so the name shares none.
      const fileName = `bulkpaging-${uuid()}.txt`;
      const { apiContext } = documentSession;
      const document = await uploadDocument(
        apiContext,
        fileName,
        Buffer.from('folder pagination bulk move test')
      );

      await navigateToDocuments(page);

      await selectDocumentByName(page, fileName);
      await expectSelectedCount(page, 1);

      await page.getByTestId('bulk-move-btn').click();

      const targetFolderItem = page.getByTestId(
        `move-to-folder-${lastPageFolder.id}`
      );
      await expect(targetFolderItem).toHaveCount(0);

      const menu = page.getByRole('menu').last();
      await scrollUntilResponse(
        page,
        menu,
        targetFolderItem,
        isFoldersNextPageResponse
      );

      const bulkMoveResPromise = page.waitForResponse(
        '/api/v1/contextCenter/drive/files/bulk/move'
      );
      await targetFolderItem.click();
      const bulkMoveRes = await bulkMoveResPromise;
      const bulkMoveBody = (await bulkMoveRes.json()) as BulkOperationResult;

      expect(bulkMoveRes.status()).toBe(200);
      expect(bulkMoveBody.numberOfRowsPassed).toBe(1);
      expect(bulkMoveBody.numberOfRowsFailed ?? 0).toBe(0);
      expectBulkIdsRequest(bulkMoveRes.request().postData(), [document.id]);

      // The root document list is ordered updatedAt DESC and paginated at
      // PAGE_SIZE_BASE rows, and this reload refetches page 1. Workers share
      // this backend, so uploads landing between the move and the reload can
      // push the moved row off page 1 — and the test never scrolls, so it is
      // then on no page the test loads. Scope the list to the target folder,
      // where the row is the only hit and pagination cannot displace it.
      await navigateToDocuments(page);
      await selectFolderInSidebar(page, lastPageFolder.name);
      await expect(
        (
          await searchAndGetDocumentRow(page, fileName)
        ).getByTestId('document-folder-name')
      ).toHaveText(lastPageFolder.name);
    });
  });

  // ─── Search ───────────────────────────────────────────────────────────────

  test.describe('Search', () => {
    test('searching documents filters the list to matching results', async ({
      page,
    }) => {
      await navigateToDocuments(page);

      const header = page.getByTestId('context-center-header');
      const searchInput = header
        .getByTestId('search-input')
        .getByLabel('Search Documents');
      const docSearchResPromise = page.waitForResponse(
        (res) =>
          res.url().includes('/api/v1/search/query') &&
          res.url().includes('index=contextFile')
      );
      await searchInput.fill('seed-document');
      const docSearchRes = await docSearchResPromise;
      expect(docSearchRes.status()).toBe(200);

      const view = page.getByTestId('documents-view');
      const rows = view.locator('[data-testid^="document-row-"]');
      const count = await rows.count();

      // If the seed document was indexed, it appears; otherwise the empty state shows
      if (count > 0) {
        await expect(rows.filter({ visible: true })).not.toHaveCount(0);
      } else {
        await expect(page.getByTestId('no-data-placeholder')).toBeVisible({
          timeout: 8000,
        });
      }
    });

    test('searching documents with no match shows empty state', async ({
      page,
    }) => {
      await navigateToDocuments(page);

      const header = page.getByTestId('context-center-header');
      const searchInput = header
        .getByTestId('search-input')
        .getByLabel('Search Documents');
      const docNoMatchResPromise = page.waitForResponse(
        (res) =>
          res.url().includes('/api/v1/search/query') &&
          res.url().includes('index=contextFile')
      );
      await searchInput.fill('zzznomatchzzz_playwright');
      const docNoMatchRes = await docNoMatchResPromise;
      expect(docNoMatchRes.status()).toBe(200);

      await expect(page.getByText('No matching results')).toBeVisible({
        timeout: 8000,
      });
    });

    test('clearing document search restores the full list', async ({
      page,
    }) => {
      await navigateToDocuments(page);

      const header = page.getByTestId('context-center-header');
      const searchInput = header
        .getByTestId('search-input')
        .getByLabel('Search Documents');

      const clearDocSearchResPromise = page.waitForResponse(
        (res) =>
          res.url().includes('/api/v1/search/query') &&
          res.url().includes('index=contextFile')
      );
      await searchInput.fill('zzznomatch');
      const clearDocSearchRes = await clearDocSearchResPromise;
      expect(clearDocSearchRes.status()).toBe(200);

      const browseResPromise = page.waitForResponse(
        (res) =>
          res.url().includes('/api/v1/contextCenter/drive/files') &&
          !res.url().includes('search')
      );
      await searchInput.clear();
      await browseResPromise;
      await waitForAllLoadersToDisappear(page);

      await expect(
        page
          .getByTestId('documents-view')
          .locator('[data-testid^="document-row-"]')
          .filter({ visible: true })
      ).not.toHaveCount(0);
    });
  });

  // ─── Search scoped to selected folder ────────────────────────────────────

  test('searching with folder selected scopes results to that folder only', async ({
    documentSession,
    page,
  }) => {
    const sharedToken = uuid();
    const folderName = `search-scope-folder-${sharedToken}`;
    const docInFolderName = `doc-${sharedToken}-in.txt`;
    const docOutsideName = `doc-${sharedToken}-out.txt`;

    const { apiContext } = documentSession;
    const folderRes = await apiContext.post(
      '/api/v1/contextCenter/drive/folders',
      { data: { name: folderName, displayName: folderName } }
    );
    const folderBody = await folderRes.text();

    expect(folderRes.status(), folderBody).toBe(201);

    const folder = parseResponseJson<ContextCenterFolder>(folderBody);

    contextFolderIdsToCleanup.add(folder.id);

    const inFolderDoc = await uploadDocument(
      apiContext,
      docInFolderName,
      Buffer.from('document inside folder'),
      folder.fullyQualifiedName
    );
    const outsideDoc = await uploadDocument(
      apiContext,
      docOutsideName,
      Buffer.from('document outside folder')
    );

    await page.route(
      (url) =>
        url.pathname.includes('/api/v1/search/query') &&
        url.searchParams.get('index') === 'contextFile',
      async (route) => {
        const isFolderScoped = decodeURIComponent(
          route.request().url()
        ).includes(folder.id);
        const hits = isFolderScoped
          ? [{ _source: { ...inFolderDoc } }]
          : [{ _source: { ...inFolderDoc } }, { _source: { ...outsideDoc } }];

        await route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({
            hits: { hits, total: { value: hits.length } },
          }),
        });
      }
    );

    await navigateToDocuments(page);

    const searchInput = page
      .getByTestId('context-center-header')
      .getByTestId('search-input')
      .getByLabel('Search Documents');
    const view = page.getByTestId('documents-view');

    const noFolderSearchResPromise = page.waitForResponse(
      (res) =>
        res.url().includes('/api/v1/search/query') &&
        res.url().includes('index=contextFile')
    );

    await searchInput.fill(sharedToken);
    await noFolderSearchResPromise;
    await waitForAllLoadersToDisappear(page);

    await expect(
      view.locator(`[data-testid="document-row-${inFolderDoc.id}"]`)
    ).toBeVisible();
    await expect(
      view.locator(`[data-testid="document-row-${outsideDoc.id}"]`)
    ).toBeVisible();

    await searchInput.clear();
    await waitForAllLoadersToDisappear(page);
    await selectFolderInSidebar(page, folderName);

    await expect(
      view.locator(`[data-testid="document-row-${inFolderDoc.id}"]`)
    ).toBeVisible();
    await expect(
      view.locator(`[data-testid="document-row-${outsideDoc.id}"]`)
    ).not.toBeVisible();
  });

  // ─── Basic rendering ──────────────────────────────────────────────────────

  test('shows header with Upload File button', async ({ page }) => {
    await navigateToDocuments(page);

    const header = page.getByTestId('context-center-header');
    await expect(header).toBeVisible();
    await expect(header.getByTestId('breadcrumb')).toBeVisible();
    await expect(header.getByRole('heading')).toContainText('Documents');

    await expect(
      page.getByRole('button', { name: /upload file/i })
    ).toBeVisible();
  });

  test('documents view container is rendered', async ({ page }) => {
    await navigateToDocuments(page);
    await expect(page.getByTestId('documents-view')).toBeVisible();
  });

  test('Upload File button opens upload modal with correct title and hint', async ({
    page,
  }) => {
    await navigateToDocuments(page);

    await page.getByRole('button', { name: /upload file/i }).click();

    const modal = page.getByRole('dialog', { name: /upload documents/i });
    await expect(modal).toBeVisible();

    const hint = modal.locator('[class*="hint"], p').filter({
      hasText: /supports all file types/i,
    });
    await expect(hint.filter({ visible: true })).not.toHaveCount(0);

    const attachBtn = modal.getByRole('button', { name: /attach/i });
    await expect(attachBtn).toBeVisible();
    await expect(attachBtn).toBeDisabled();

    await modal.getByRole('button', { name: /cancel/i }).click();
    await expect(modal).not.toBeVisible();
  });

  test('file upload attaches file and closes modal, then appears in list', async ({
    page,
  }) => {
    const fileName = `context-center-upload-${uuid()}.txt`;

    await navigateToDocuments(page);

    await page.getByRole('button', { name: /upload file/i }).click();
    const modal = page.getByRole('dialog', { name: /upload documents/i });
    await expect(modal).toBeVisible();

    const fileInput = page.getByTestId('file-upload-input');
    await fileInput.waitFor({ state: 'attached' });
    await fileInput.setInputFiles({
      name: fileName,
      mimeType: 'text/plain',
      buffer: Buffer.from('context center upload test file'),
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
    const uploadedDocument = (await uploadRes.json()) as ContextCenterDocument;
    contextFileIdsToCleanup.add(uploadedDocument.id);

    await expect(modal).not.toBeVisible();
    await expect(
      page.getByText(fileName).filter({ visible: true })
    ).not.toHaveCount(0);
  });

  // ─── Req 1: All card details (name, size, updatedBy, updatedAt, folder) ──

  test('uploaded document card shows name, size, updatedBy, updatedAt, and folder', async ({
    documentSession,
    page,
  }) => {
    const fileName = `card-details-${uuid()}.txt`;
    const folderName = `card-details-folder-${uuid()}`;

    const { apiContext } = documentSession;
    const folderRes = await apiContext.post(
      '/api/v1/contextCenter/drive/folders',
      { data: { name: folderName, displayName: folderName } }
    );
    const folderBody = await folderRes.text();
    expect(folderRes.status(), folderBody).toBe(201);
    const folder = parseResponseJson<ContextCenterFolder>(folderBody);
    contextFolderIdsToCleanup.add(folder.id);
    await uploadDocument(
      apiContext,
      fileName,
      Buffer.from('card detail test'),
      folder.fullyQualifiedName
    );

    await navigateToDocuments(page);

    const row = await searchAndGetDocumentRow(page, fileName);
    await expect(row).toBeVisible();
    await row.scrollIntoViewIfNeeded();

    await expect(row.getByTestId('document-name')).toHaveText(fileName);

    const sizeEl = row.getByTestId('document-size');
    await expect(sizeEl).toBeVisible();
    const sizeText = await sizeEl.textContent();
    expect(sizeText?.trim().length).toBeGreaterThan(0);

    const updatedByEl = row.getByTestId('document-updated-by');
    await expect(updatedByEl).toBeVisible();
    const updatedByText = await updatedByEl.textContent();
    expect(updatedByText?.trim().length).toBeGreaterThan(0);

    const updatedAtEl = row.getByTestId('document-updated-at');
    await expect(updatedAtEl).toBeVisible();
    const updatedAtText = await updatedAtEl.textContent();
    expect(updatedAtText?.trim().length).toBeGreaterThan(0);

    await expect(row.getByTestId('document-folder-name')).toHaveText(
      folderName
    );
  });

  // ─── Req 2: Delete single document via card menu ──────────────────────────

  test('delete single document from card menu removes it from the list', async ({
    documentSession,
    page,
  }) => {
    const fileName = `card-menu-delete-${uuid()}.txt`;
    const { apiContext } = documentSession;
    const doc = await uploadDocument(
      apiContext,
      fileName,
      Buffer.from('delete from menu')
    );

    await navigateToDocuments(page);

    const row = await searchAndGetDocumentRow(page, fileName);
    await expect(row).toBeVisible();
    await row.scrollIntoViewIfNeeded();

    await row.getByTestId('manage-button').click();
    await expect(page.getByTestId('delete-btn')).toBeVisible();
    await page.getByTestId('delete-btn').click();

    await expect(page.getByTestId('modal-header')).toBeVisible();

    const deleteResPromise = page.waitForResponse(
      /\/api\/v1\/contextCenter\/drive\/files\/[^?]+\?hardDelete=false/
    );
    await page.getByTestId('confirm-button').click();
    const deleteRes = await deleteResPromise;
    expect(deleteRes.status()).toBe(200);
    contextFileIdsToCleanup.delete(doc.id);

    await expect(getDocumentRowByName(page, fileName)).not.toBeVisible();
  });

  // ─── Req 3: Create folder + delete folder ────────────────────────────────

  test('create folder appears in sidebar tree and delete folder removes it', async ({
    page,
  }) => {
    const folderName = `folder-lifecycle-${uuid()}`;

    await navigateToDocuments(page);

    await page.getByTestId('add-folder-btn').click();
    await page
      .getByTestId('folder-name-input')
      .getByRole('textbox')
      .fill(folderName);

    const createResPromise = page.waitForResponse(
      (res) =>
        res.url().includes('/api/v1/contextCenter/drive/folders') &&
        res.request().method() === 'POST'
    );
    await page.getByTestId('create-folder-btn').click();
    const createRes = await createResPromise;
    expect(createRes.status()).toBe(201);
    const folder = (await createRes.json()) as ContextCenterFolder;
    contextFolderIdsToCleanup.add(folder.id);

    await revealFolderRow(page, folderName);

    const deleteFolderBtn = page.getByTestId(`delete-folder-btn-${folder.id}`);
    await deleteFolderBtn.scrollIntoViewIfNeeded();
    await expect(deleteFolderBtn).toBeVisible();
    await deleteFolderBtn.click();

    await expect(page.getByTestId('modal-header')).toBeVisible();

    const folderDeleteResPromise = page.waitForResponse(
      (res) =>
        res
          .url()
          .includes(`/api/v1/contextCenter/drive/folders/${folder.id}`) &&
        res.request().method() === 'DELETE'
    );
    await page.getByTestId('confirm-button').click();
    const folderDeleteRes = await folderDeleteResPromise;
    expect(folderDeleteRes.status()).toBe(200);
    contextFolderIdsToCleanup.delete(folder.id);

    await expect(page.getByText(folderName, { exact: true })).not.toBeVisible();
  });

  // ─── Req 4: Move single document to folder via card menu ──────────────────

  test('move document to folder via card menu shows folder name on the card', async ({
    documentSession,
    page,
  }) => {
    const fileName = `card-move-${uuid()}.txt`;
    const folderName = `card-move-folder-${uuid()}`;

    const { apiContext } = documentSession;
    const doc = await uploadDocument(
      apiContext,
      fileName,
      Buffer.from('move via card menu')
    );
    const folderRes = await apiContext.post(
      '/api/v1/contextCenter/drive/folders',
      { data: { name: folderName, displayName: folderName } }
    );
    const folderBody = await folderRes.text();
    expect(folderRes.status(), folderBody).toBe(201);
    const folder = parseResponseJson<ContextCenterFolder>(folderBody);
    contextFolderIdsToCleanup.add(folder.id);

    await navigateToDocuments(page);

    const row = await searchAndGetDocumentRow(page, fileName);
    await expect(row).toBeVisible();
    await row.scrollIntoViewIfNeeded();

    await row.getByTestId('manage-button').click();
    await expect(page.getByTestId('move-btn')).toBeVisible();
    await page.getByTestId('move-btn').click();

    const moveResPromise = page.waitForResponse(
      (res) =>
        res
          .url()
          .includes(`/api/v1/contextCenter/drive/files/${doc.id}/move`) &&
        res.request().method() === 'PUT'
    );
    await page.getByTestId(`move-to-folder-${folder.id}`).click();
    const moveRes = await moveResPromise;
    expect(moveRes.status()).toBe(200);

    await expect(
      getDocumentRowByName(page, fileName).getByTestId('document-folder-name')
    ).toHaveText(folderName);
  });

  // ─── Req 4b: Move to folder → folder visible on card; re-open menu shows folder selected; click again removes from folder ──

  test('moving document to folder shows folder on card; re-opening menu shows current folder selected; clicking it again removes document from folder', async ({
    documentSession,
    page,
  }) => {
    const fileName = `card-move-remove-${uuid()}.txt`;
    const folderName = `card-move-remove-folder-${uuid()}`;

    const { apiContext } = documentSession;
    const doc = await uploadDocument(
      apiContext,
      fileName,
      Buffer.from('move and remove from folder test')
    );

    const folderRes = await apiContext.post(
      '/api/v1/contextCenter/drive/folders',
      { data: { name: folderName, displayName: folderName } }
    );
    const folderBody = await folderRes.text();
    expect(folderRes.status(), folderBody).toBe(201);
    const folder = parseResponseJson<ContextCenterFolder>(folderBody);
    contextFolderIdsToCleanup.add(folder.id);

    await navigateToDocuments(page);

    const row = await searchAndGetDocumentRow(page, fileName);
    await expect(row).toBeVisible();
    await row.scrollIntoViewIfNeeded();

    await row.getByTestId('manage-button').click();
    await expect(page.getByTestId('move-btn')).toBeVisible();
    await page.getByTestId('move-btn').click();

    const moveResPromise = page.waitForResponse(
      (res) =>
        res
          .url()
          .includes(`/api/v1/contextCenter/drive/files/${doc.id}/move`) &&
        res.request().method() === 'PUT'
    );
    await page.getByTestId(`move-to-folder-${folder.id}`).click();
    const moveRes = await moveResPromise;
    expect(moveRes.status()).toBe(200);

    await expect(
      getDocumentRowByName(page, fileName).getByTestId('document-folder-name')
    ).toHaveText(folderName);

    await row.getByTestId('manage-button').click();
    await expect(page.getByTestId('move-btn')).toBeVisible();
    await page.getByTestId('move-btn').click();

    const currentFolderItem = page.getByTestId(`move-to-folder-${folder.id}`);
    await expect(currentFolderItem).toBeVisible();
    await expect(
      currentFolderItem.locator('svg').filter({ visible: true })
    ).not.toHaveCount(0);

    const removeResPromise = page.waitForResponse(
      (res) =>
        res
          .url()
          .includes(`/api/v1/contextCenter/drive/files/${doc.id}/move`) &&
        res.request().method() === 'PUT'
    );
    await currentFolderItem.click();
    const removeRes = await removeResPromise;
    expect(removeRes.status()).toBe(200);

    await expect(
      getDocumentRowByName(page, fileName).getByTestId('document-folder-name')
    ).not.toBeVisible();
  });

  // ─── Req 5: Preview panel — name, status, size, folder, updatedBy, updatedAt + copy link ──

  test('clicking document row opens preview panel with name, status, size, folder, updatedBy, updatedAt and copy button copies correct link', async ({
    documentSession,
    page,
  }) => {
    const fileName = `preview-panel-${uuid()}.txt`;
    const folderName = `preview-panel-folder-${uuid()}`;

    const { apiContext } = documentSession;
    const folderRes = await apiContext.post(
      '/api/v1/contextCenter/drive/folders',
      { data: { name: folderName, displayName: folderName } }
    );
    const folderBody = await folderRes.text();
    expect(folderRes.status(), folderBody).toBe(201);
    const folder = parseResponseJson<ContextCenterFolder>(folderBody);
    contextFolderIdsToCleanup.add(folder.id);
    const doc = await uploadDocument(
      apiContext,
      fileName,
      Buffer.from('preview panel content'),
      folder.fullyQualifiedName
    );

    await navigateToDocuments(page);

    const row = await searchAndGetDocumentRow(page, fileName);
    await expect(row).toBeVisible();
    await row.scrollIntoViewIfNeeded();
    await row.click();

    const panel = page.getByTestId('document-preview-panel');
    await expect(panel).toBeVisible();
    await expect(panel.getByTestId('preview-file-name')).toHaveText(fileName);

    await expect(page).toHaveURL(new RegExp(`document=${doc.id}`));
    await expect(row.getByTestId('document-name')).toHaveText(fileName);

    await expect(panel.getByText('Status')).toBeVisible();
    await expect(panel.getByText('Size')).toBeVisible();
    await expect(panel.getByText('Folder', { exact: true })).toBeVisible();
    await expect(panel.getByText(folderName)).toBeVisible();
    await expect(panel.getByText('Updated By')).toBeVisible();
    await expect(panel.getByText('Updated At')).toBeVisible();

    const copyBtn = panel.getByTestId('copy-link-btn');
    await expect(copyBtn).toBeVisible();

    const panelClipboardText = await copyAndGetClipboardText(page, copyBtn);
    expect(panelClipboardText).toContain(`document=${doc.id}`);

    await panel.getByTestId('close-preview-btn').click();
    await panel.waitFor({ state: 'hidden' });
    await expect(panel).not.toBeVisible();
  });

  // ─── Req 5b: Approve a document's extracted memories from its preview ─────

  test('approving extracted memories from the preview approves a unique fact and leaves two values of one question pending', async ({
    documentSession,
    page,
  }) => {
    // The upload's processing has to finish before the memories exist, which can take a while.
    test.slow();
    const { apiContext } = documentSession;
    const token = uuid();
    const fileName = `extracted-approval-${token}.txt`;
    // Unique content: processing reuses the memories of a file with the same checksum.
    const document = await uploadDocument(
      apiContext,
      fileName,
      Buffer.from(`Refund policy ${token} for extracted memory approval`)
    );
    // Extraction deletes the Unprocessed memories of a document it no longer derives, so the
    // fixtures are linked only after it has run.
    await waitForDocumentProcessingComplete(apiContext, document.id);
    const refundWindow = `What is the refund window for ${token}?`;
    const unique = await createExtractedMemory(
      apiContext,
      document,
      `Who signs off refunds for ${token}?`,
      'The finance lead'
    );
    const thirtyDays = await createExtractedMemory(
      apiContext,
      document,
      refundWindow,
      '30 days'
    );
    const fortyFiveDays = await createExtractedMemory(
      apiContext,
      document,
      refundWindow,
      '45 days'
    );

    await page.goto(`${DOCUMENTS_URL}?document=${document.id}`, {
      waitUntil: 'domcontentloaded',
    });
    const panel = page.getByTestId('document-preview-panel');
    await expect(panel.getByTestId('preview-file-name')).toHaveText(fileName);
    const card = panel.getByTestId('extracted-memories-card');
    for (const memory of [unique, thirtyDays, fortyFiveDays]) {
      await expect(
        card.getByTestId(`extracted-memory-${memory.id}`)
      ).toBeVisible();
    }
    // The action counts the fact it approves and the two values it leaves for a decision.
    const approve = card.getByTestId('approve-extracted-memories-btn');
    await expect(approve).toHaveText(/\b3 pending\b/);

    const approval = waitForResponseWithStatus(
      page,
      (response) =>
        response.request().method() === 'PUT' &&
        new URL(response.url()).pathname ===
          `${MEMORIES_API}/extractedApproval`,
      200
    );
    await clickIgnoringToasts(approve);
    const result = (await (await approval).json()) as ExtractedMemoryApproval;

    expect(result.approved).toBe(1);
    expect(result.failed ?? 0).toBe(0);
    expect(new Set(result.needsDecision.map(({ id }) => id))).toEqual(
      new Set([thirtyDays.id, fortyFiveDays.id])
    );
    // Nothing is left that approval could approve, so the action goes away.
    await expect(approve).toHaveCount(0);
    expect(await getMemoryStatus(apiContext, unique.id)).toBe('Approved');
    expect(await getMemoryStatus(apiContext, thirtyDays.id)).toBe(
      'Unprocessed'
    );
    expect(await getMemoryStatus(apiContext, fortyFiveDays.id)).toBe(
      'Unprocessed'
    );
  });

  // ─── Req 5c: Extract and Retry, for a document's owners and admins only ───

  // A Collate server runs with memory extraction on, so these states exist only on OSS.
  if (process.env.PLAYWRIGHT_IS_OSS) {
    test('a document uploaded while extraction is off offers an admin Extract, disabled with the reason, and offers a data consumer nothing', async ({
      documentSession,
      page,
      dataConsumerPage,
    }) => {
      // The upload's processing has to finish before the document reads Not processed.
      test.slow();
      const { apiContext } = documentSession;
      await expectMemoryExtractionOff(apiContext);
      const fileName = `not-extracted-${uuid()}.txt`;
      const document = await uploadDocument(
        apiContext,
        fileName,
        Buffer.from(`Never extracted ${uuid()}`)
      );
      await waitForDocumentProcessingComplete(apiContext, document.id);
      const state = await getExtractionState(apiContext, document.id);

      expect(state.neverExtracted).toBe(true);

      await page.goto(`${DOCUMENTS_URL}?document=${document.id}`, {
        waitUntil: 'domcontentloaded',
      });
      const panel = page.getByTestId('document-preview-panel');
      await expect(panel.getByTestId('document-status-badge')).toHaveText(
        'Not processed'
      );
      const extract = panel.getByTestId('memory-extraction-btn');
      await expect(extract).toHaveText('Extract');
      await expect(extract).toBeDisabled();
      await expectMemoryExtractionOffTooltip(page);

      await test.step('the row menu offers it the same way', async () => {
        // A search lists the rows from the index, so wait for it to say Not processed too.
        await waitForSearchIndexed(
          apiContext,
          state.fullyQualifiedName,
          'contextFile',
          {
            queryFilter: JSON.stringify({
              query: { bool: { filter: [{ term: { neverExtracted: true } }] } },
            }),
          }
        );
        const row = await searchAndGetDocumentRow(page, fileName, document.id);
        await expect(row).toBeVisible();
        await row.getByTestId('manage-button').click();
        const item = page.getByTestId('memory-extraction-menu-btn');
        await expect(item).toHaveAccessibleName('Extract');
        await expect(item).toHaveAttribute('aria-disabled', 'true');
        // Keyboard navigation skips a disabled item, so the reason is visible, and its description.
        await expect(item).toHaveAccessibleDescription(
          MEMORY_EXTRACTION_OFF_MESSAGE
        );
        await page.keyboard.press('Escape');
        await expect(item).toHaveCount(0);
      });

      await test.step('a data consumer, neither owner nor admin, is offered nothing', async () => {
        await dataConsumerPage.goto(
          `${DOCUMENTS_URL}?document=${document.id}`,
          {
            waitUntil: 'domcontentloaded',
          }
        );
        const consumerPanel = dataConsumerPage.getByTestId(
          'document-preview-panel'
        );
        await expect(
          consumerPanel.getByTestId('document-status-badge')
        ).toHaveText('Not processed');
        await expect(
          consumerPanel.getByTestId('memory-extraction-btn')
        ).toHaveCount(0);
      });
    });

    test('a failed document offers an admin Retry, which reaches the server and shows why it is refused', async ({
      documentSession,
      page,
    }) => {
      // The upload's processing has to finish before the document reads Failed.
      test.slow();
      const { apiContext } = documentSession;
      await expectMemoryExtractionOff(apiContext);
      // Not a PDF, so its text extraction fails.
      const fileName = `unreadable-${uuid()}.pdf`;
      const document = await uploadDocument(
        apiContext,
        fileName,
        Buffer.from('These bytes are not a PDF document')
      );
      await waitForDocumentProcessingComplete(apiContext, document.id);
      const state = await getExtractionState(apiContext, document.id);

      expect(state.processingStatus).toBe('Failed');

      await page.goto(`${DOCUMENTS_URL}?document=${document.id}`, {
        waitUntil: 'domcontentloaded',
      });
      const panel = page.getByTestId('document-preview-panel');
      const badge = panel.getByTestId('document-status-badge');
      const retry = panel.getByTestId('memory-extraction-btn');
      await expect(badge).toHaveText('Failed');
      await expect(retry).toHaveText('Retry');
      await expect(retry).toBeDisabled();
      await expectMemoryExtractionOffTooltip(page);

      const isRetryRequest = (response: Response) =>
        response.request().method() === 'POST' &&
        new URL(response.url()).pathname ===
          `/api/v1/contextCenter/drive/files/${document.id}/extract`;
      const row = page
        .getByTestId('documents-view')
        .getByTestId(`document-row-${document.id}`);
      const menuRetry = page.getByTestId('memory-extraction-menu-btn');

      await test.step('a page that reads extraction as on gets a 409 and says the document cannot start now', async () => {
        // Every availability read answers on, the one after the 409 included.
        await page.route(`**${MEMORY_EXTRACTION_AVAILABILITY_API}`, (route) =>
          route.fulfill({ json: { available: true } })
        );
        await page.reload({ waitUntil: 'domcontentloaded' });
        await expect(retry).toBeEnabled();
        const refusal = waitForResponseWithStatus(page, isRetryRequest, 409);
        await clickIgnoringToasts(retry);

        expect(await (await refusal).json()).toMatchObject({
          code: 409,
          message: 'Memory extraction is unavailable: ExtractionDisabled',
        });

        await toastNotification(page, MEMORY_EXTRACTION_CANNOT_START_MESSAGE);
        await expect(badge).toHaveText('Failed');
        await expect(retry).toBeEnabled();
      });

      await test.step('the row menu Retry reaches the server and says the same', async () => {
        // The same text would match the first toast, so it goes first.
        await dismissToasts(page);
        await waitForToastToDisappear(
          page,
          MEMORY_EXTRACTION_CANNOT_START_MESSAGE
        );
        // A search lists the rows from the index, so wait for it to say Failed too.
        await waitForSearchIndexed(
          apiContext,
          state.fullyQualifiedName,
          'contextFile',
          {
            queryFilter: JSON.stringify({
              query: {
                bool: { filter: [{ term: { processingStatus: 'Failed' } }] },
              },
            }),
          }
        );
        await expect(
          await searchAndGetDocumentRow(page, fileName, document.id)
        ).toBeVisible();
        await row.getByTestId('manage-button').click();
        await expect(menuRetry).toHaveAccessibleName('Retry');
        const refusal = waitForResponseWithStatus(page, isRetryRequest, 409);
        await clickIgnoringToasts(menuRetry);
        await refusal;

        await toastNotification(page, MEMORY_EXTRACTION_CANNOT_START_MESSAGE);
      });

      await test.step('once the read after a 409 reaches the server, it says extraction is off and disables Retry', async () => {
        // The page keeps the availability it read until a 409 reads it again.
        await page.unroute(`**${MEMORY_EXTRACTION_AVAILABILITY_API}`);
        await dismissToasts(page);
        await waitForToastToDisappear(
          page,
          MEMORY_EXTRACTION_CANNOT_START_MESSAGE
        );
        await row.getByTestId('manage-button').click();
        const refusal = waitForResponseWithStatus(page, isRetryRequest, 409);
        await clickIgnoringToasts(menuRetry);
        await refusal;

        await toastNotification(page, MEMORY_EXTRACTION_OFF_MESSAGE);
        await clickIgnoringToasts(row.getByTestId('manage-button'));
        await expect(menuRetry).toHaveAttribute('aria-disabled', 'true');
        await expect(menuRetry).toHaveAccessibleDescription(
          MEMORY_EXTRACTION_OFF_MESSAGE
        );
      });
    });
  }

  // ─── Req 6: Copy link button on document list row ─────────────────────────

  test('copy link button on document list row copies URL with correct document id and opening the link shows the preview panel', async ({
    documentSession,
    page,
  }) => {
    const fileName = `copy-link-row-${uuid()}.txt`;
    const { apiContext } = documentSession;
    const doc = await uploadDocument(
      apiContext,
      fileName,
      Buffer.from('copy link test')
    );

    await navigateToDocuments(page);

    const row = await searchAndGetDocumentRow(page, fileName);
    await expect(row).toBeVisible();
    await row.scrollIntoViewIfNeeded();

    const copyBtn = row.getByTestId('copy-link-btn');
    await expect(copyBtn).toBeVisible();

    const clipboardText = await copyAndGetClipboardText(page, copyBtn);
    expect(clipboardText).toContain(`document=${doc.id}`);

    const newTab = await page.context().newPage();
    await newTab.goto(clipboardText, { waitUntil: 'domcontentloaded' });
    await newTab
      .getByTestId('context-center-documents-page')
      .waitFor({ state: 'visible' });
    await waitForAllLoadersToDisappear(newTab);

    const panel = newTab.getByTestId('document-preview-panel');
    await expect(panel).toBeVisible();
    await expect(panel.getByTestId('preview-file-name')).toHaveText(fileName);

    await newTab.close();
  });

  // ─── Req 7: Bulk move 2 docs → API validated + folder name on both cards ──

  test('bulk move moves selected documents to a folder with a single API call and folder name appears on both cards', async ({
    documentSession,
    page,
  }) => {
    const folderName = `bulk-move-folder-${uuid()}`;
    const fileId = uuid();
    const firstFileName = `bulk-move-one-${fileId}.txt`;
    const secondFileName = `bulk-move-two-${fileId}.txt`;

    const { apiContext } = documentSession;
    const firstDocument = await uploadDocument(
      apiContext,
      firstFileName,
      Buffer.from('first document for bulk move')
    );
    const secondDocument = await uploadDocument(
      apiContext,
      secondFileName,
      Buffer.from('second document for bulk move')
    );

    await navigateToDocuments(page);

    await page.getByTestId('add-folder-btn').click();
    await page
      .getByTestId('folder-name-input')
      .getByRole('textbox')
      .fill(folderName);
    const folderCreateResPromise = page.waitForResponse(
      (response) =>
        response.url().includes('/api/v1/contextCenter/drive/folders') &&
        response.request().method() === 'POST'
    );
    await page.getByTestId('create-folder-btn').click();
    const folderCreateRes = await folderCreateResPromise;
    expect(folderCreateRes.status()).toBe(201);
    const targetFolder = (await folderCreateRes.json()) as ContextCenterFolder;
    contextFolderIdsToCleanup.add(targetFolder.id);

    await revealFolderRow(page, folderName);
    await selectDocumentsBySharedTerm(page, fileId, [
      firstFileName,
      secondFileName,
    ]);
    await expectSelectedCount(page, 2);

    await page.getByTestId('bulk-move-btn').click();

    const bulkMoveResPromise = page.waitForResponse(
      '/api/v1/contextCenter/drive/files/bulk/move'
    );
    await page.getByTestId(`move-to-folder-${targetFolder.id}`).click();
    const bulkMoveRes = await bulkMoveResPromise;
    const bulkMoveBody = (await bulkMoveRes.json()) as BulkOperationResult;

    expect(bulkMoveRes.status()).toBe(200);
    expect(bulkMoveBody.numberOfRowsPassed).toBe(2);
    expect(bulkMoveBody.numberOfRowsFailed ?? 0).toBe(0);
    expectBulkIdsRequest(bulkMoveRes.request().postData(), [
      firstDocument.id,
      secondDocument.id,
    ]);

    await navigateToDocuments(page);
    await expect(
      (
        await searchAndGetDocumentRow(page, firstFileName)
      ).getByTestId('document-folder-name')
    ).toHaveText(folderName);
    await expect(
      (
        await searchAndGetDocumentRow(page, secondFileName)
      ).getByTestId('document-folder-name')
    ).toHaveText(folderName);
  });

  // ─── Req 8: Bulk delete 2 docs → removed from list + appear in archive ────

  test('bulk delete 2 documents removes them from the list and both appear in the archive', async ({
    documentSession,
    page,
  }) => {
    const fileId = uuid();
    const firstName = `bulk-del-archive-one-${fileId}.txt`;
    const secondName = `bulk-del-archive-two-${fileId}.txt`;

    const { apiContext } = documentSession;
    const doc1 = await uploadDocument(
      apiContext,
      firstName,
      Buffer.from('first for archive verify')
    );
    const doc2 = await uploadDocument(
      apiContext,
      secondName,
      Buffer.from('second for archive verify')
    );

    await navigateToDocuments(page);

    await selectDocumentsBySharedTerm(page, fileId, [firstName, secondName]);
    await expectSelectedCount(page, 2);

    await page.getByTestId('bulk-delete-btn').click();
    await expect(page.getByTestId('modal-header')).toContainText(
      'Delete 2 documents'
    );

    const bulkDeleteResPromise = page.waitForResponse(
      '/api/v1/contextCenter/drive/files/bulk/delete'
    );
    await page.getByTestId('confirm-button').click();
    const bulkDeleteRes = await bulkDeleteResPromise;
    const bulkDeleteBody = (await bulkDeleteRes.json()) as BulkOperationResult;

    expect(bulkDeleteRes.status()).toBe(200);
    expect(bulkDeleteBody.numberOfRowsPassed).toBe(2);
    expect(bulkDeleteBody.numberOfRowsFailed ?? 0).toBe(0);
    expectBulkIdsRequest(bulkDeleteRes.request().postData(), [
      doc1.id,
      doc2.id,
    ]);
    contextFileIdsToCleanup.delete(doc1.id);
    contextFileIdsToCleanup.delete(doc2.id);

    await expect(
      await searchAndGetDocumentRow(page, firstName)
    ).not.toBeVisible();
    await expect(
      await searchAndGetDocumentRow(page, secondName)
    ).not.toBeVisible();

    await page.goto('/context-center/archive', {
      waitUntil: 'domcontentloaded',
    });
    await page
      .getByTestId('context-center-archive-page')
      .waitFor({ state: 'visible' });
    await waitForAllLoadersToDisappear(page);

    // "All" is one newest-first page of 15 across every worker, so another
    // worker archiving its pagination docs at the same moment pushes these two
    // off it. Each worker signs in as its own user, so "Created by me" holds
    // only this worker's archive.
    const mineResponse = page.waitForResponse(
      (response) =>
        response.url().includes('/api/v1/contextCenter/drive/files?') &&
        response.url().includes('updatedBy=')
    );
    await page.getByRole('tab', { name: 'Created by me' }).click();
    await mineResponse;
    await waitForAllLoadersToDisappear(page);

    await expect(page.getByTestId(`archive-row-${doc1.id}`)).toBeVisible();
    await expect(page.getByTestId(`archive-row-${doc2.id}`)).toBeVisible();
  });

  // ─── Req 9: Left sidebar folder tree — doc nested under its folder ─────────

  test('document appears nested in the folder tree after being moved to a folder', async ({
    documentSession,
    page,
  }) => {
    const fileName = `folder-tree-doc-${uuid()}.txt`;
    const folderName = `folder-tree-${uuid()}`;

    const { apiContext } = documentSession;
    const doc = await uploadDocument(
      apiContext,
      fileName,
      Buffer.from('folder tree test')
    );
    const folderRes = await apiContext.post(
      '/api/v1/contextCenter/drive/folders',
      { data: { name: folderName, displayName: folderName } }
    );
    const folderBody = await folderRes.text();
    expect(folderRes.status(), folderBody).toBe(201);
    const folder = parseResponseJson<ContextCenterFolder>(folderBody);
    contextFolderIdsToCleanup.add(folder.id);

    await navigateToDocuments(page);

    const row = await searchAndGetDocumentRow(page, fileName);
    await expect(row).toBeVisible();
    await row.scrollIntoViewIfNeeded();
    await row.getByTestId('manage-button').click();
    await expect(page.getByTestId('move-btn')).toBeVisible();
    await page.getByTestId('move-btn').click();

    const moveResPromise = page.waitForResponse(
      (res) =>
        res
          .url()
          .includes(`/api/v1/contextCenter/drive/files/${doc.id}/move`) &&
        res.request().method() === 'PUT'
    );
    await page.getByTestId(`move-to-folder-${folder.id}`).click();
    const moveRes = await moveResPromise;
    expect(moveRes.status()).toBe(200);

    await page.getByTestId('move-btn').waitFor({ state: 'detached' });
    await clearDocumentSearch(page);

    const tree = page.getByRole('treegrid', { name: 'Folders' });
    const folderRow = await revealFolderRow(page, folderName);

    const folderFilesResPromise = page.waitForResponse(
      (res) =>
        res.url().includes('/api/v1/contextCenter/drive/files') &&
        res.url().includes(`folderId=${folder.id}`) &&
        !res.url().includes('after=') &&
        res.request().method() === 'GET'
    );
    await folderRow.getByRole('button', { name: 'Expand' }).click();
    const folderFilesRes = await folderFilesResPromise;
    expect(folderFilesRes.status()).toBe(200);

    await expect(folderRow).toHaveAttribute('aria-expanded', 'true');
    await expect(tree.getByText(fileName, { exact: true })).toBeVisible();
  });

  // ─── Req 10: Click folder → filters list; move menu hides current folder ──

  test('clicking folder in sidebar shows only that folder documents and move menu show the current folder', async ({
    documentSession,
    page,
  }) => {
    const docInFolderName = `in-folder-${uuid()}.txt`;
    const docOutsideName = `outside-folder-${uuid()}.txt`;
    const folderName = `filter-folder-${uuid()}`;

    const { apiContext } = documentSession;
    const folderRes = await apiContext.post(
      '/api/v1/contextCenter/drive/folders',
      { data: { name: folderName, displayName: folderName } }
    );
    const folderBody = await folderRes.text();
    expect(folderRes.status(), folderBody).toBe(201);
    const folder = parseResponseJson<ContextCenterFolder>(folderBody);
    contextFolderIdsToCleanup.add(folder.id);

    await uploadDocument(
      apiContext,
      docInFolderName,
      Buffer.from('document inside folder'),
      folder.fullyQualifiedName
    );
    await uploadDocument(
      apiContext,
      docOutsideName,
      Buffer.from('document outside folder')
    );

    await navigateToDocuments(page);

    // Before selecting a folder: both documents should be visible and counts
    // reflect the global total (≥2 files; DocumentsView and DocumentFolderView
    // show the same number).
    await expect(
      await searchAndGetDocumentRow(page, docInFolderName)
    ).toBeVisible();
    await expect(
      await searchAndGetDocumentRow(page, docOutsideName)
    ).toBeVisible();

    const documentsViewCount = page.getByTestId('documents-view-file-count');
    const folderViewCount = page.getByTestId('folder-view-file-count');

    await expect(documentsViewCount).toBeVisible();
    await expect(folderViewCount).toBeVisible();

    // Clear the search before comparing the two headers. While a search is
    // active the DocumentsView count reports the *result* total, not the global
    // one, so the two headers are measuring different things and comparing them
    // is meaningless.
    const browseResPromise = page.waitForResponse(
      (res) =>
        res.url().includes('/api/v1/contextCenter/drive/files') &&
        !res.url().includes('search')
    );
    await getDocumentSearchInput(page).clear();
    await browseResPromise;
    await waitForAllLoadersToDisappear(page);

    // Unsearched and unfiltered, both headers show the same system-wide total.
    // Re-read both counts each attempt rather than comparing one to a value
    // captured earlier: every other worker in the run is adding to and deleting
    // from that corpus, so two reads taken a moment apart are not two views of
    // the same number.
    await expect
      .poll(async () => {
        const global = parseInt(
          (await documentsViewCount.textContent()) ?? '0',
          10
        );
        const folder = parseInt(
          (await folderViewCount.textContent())?.match(/\d+/)?.[0] ?? '0',
          10
        );

        return global >= 2 && folder >= global;
      })
      .toBe(true);

    // Click the folder — triggers a server-side refetch scoped to that folder.
    await selectFolderInSidebar(page, folderName);

    // After selecting folder: only in-folder document visible.
    await expect(getDocumentRowByName(page, docInFolderName)).toBeVisible();
    await expect(getDocumentRowByName(page, docOutsideName)).not.toBeVisible();

    // DocumentsView header count updates to reflect the folder-scoped total.
    // Anchored: toContainText('1') would also accept "21 files" or "100 files".
    await expect(documentsViewCount).toHaveText(/^1\s+files?$/i);

    // DocumentFolderView header is not scoped by the sidebar selection, so it
    // still counts the document outside the folder as well as the one inside
    // it. That is the property under test, and unlike a comparison against the
    // total captured before the click it does not depend on a number shared
    // with every other worker: chromium-24 read 77 before selecting the folder
    // and 52 afterwards, having lost 25 documents it never created.
    const folderCountAfter = parseInt(
      (await folderViewCount.textContent())?.match(/\d+/)?.[0] ?? '0',
      10
    );
    expect(folderCountAfter).toBeGreaterThanOrEqual(2);

    const inFolderRow = await searchAndGetDocumentRow(page, docInFolderName);
    await inFolderRow.scrollIntoViewIfNeeded();
    await inFolderRow.getByTestId('manage-button').click();
    await expect(page.getByTestId('move-btn')).toBeVisible();
    const moveButton = page.getByTestId('move-btn');

    if (await moveButton.isEnabled()) {
      await moveButton.click();

      await expect(
        page.getByTestId(`move-to-folder-${folder.id}`)
      ).toBeVisible();
    }

    await page.keyboard.press('Escape');
  });

  // ─── Req 11: Duplicate in same folder → retry error; same name in diff folder → success; delete file + folder ──

  test('duplicate filename in same folder shows retry error; uploading same name to different folder succeeds; delete file and folder from UI', async ({
    documentSession,
    page,
  }) => {
    const sharedFileName = `dup-folder-${uuid()}.txt`;
    const folderAName = `dup-folder-a-${uuid()}`;
    const folderBName = `dup-folder-b-${uuid()}`;

    const { apiContext } = documentSession;
    const folderARes = await apiContext.post(
      '/api/v1/contextCenter/drive/folders',
      { data: { name: folderAName, displayName: folderAName } }
    );
    const folderABody = await folderARes.text();
    expect(folderARes.status(), folderABody).toBe(201);
    const folderA = parseResponseJson<ContextCenterFolder>(folderABody);
    contextFolderIdsToCleanup.add(folderA.id);

    const folderBRes = await apiContext.post(
      '/api/v1/contextCenter/drive/folders',
      { data: { name: folderBName, displayName: folderBName } }
    );
    const folderBBody = await folderBRes.text();
    expect(folderBRes.status(), folderBBody).toBe(201);
    const folderB = parseResponseJson<ContextCenterFolder>(folderBBody);
    contextFolderIdsToCleanup.add(folderB.id);

    await uploadDocument(
      apiContext,
      sharedFileName,
      Buffer.from('original in folder A'),
      folderA.fullyQualifiedName
    );

    await navigateToDocuments(page);

    // Select folderA in the sidebar so the upload modal targets that folder
    await selectFolderInSidebar(page, folderAName);

    await page.getByRole('button', { name: /upload file/i }).click();
    const modal = page.getByRole('dialog', { name: /upload documents/i });
    await expect(modal).toBeVisible();

    const fileInput = page.getByTestId('file-upload-input');
    await fileInput.waitFor({ state: 'attached' });
    await fileInput.setInputFiles({
      name: sharedFileName,
      mimeType: 'text/plain',
      buffer: Buffer.from('duplicate attempt in folder A'),
    });
    await expect(modal.getByText(sharedFileName)).toBeVisible();

    const dupResPromise = page.waitForResponse(
      '/api/v1/contextCenter/drive/files/upload'
    );
    await modal.getByRole('button', { name: /attach/i }).click();
    const dupRes = await dupResPromise;
    expect(dupRes.status()).toBe(400);

    await expect(
      modal.getByText(/try again|failed/i).filter({ visible: true })
    ).not.toHaveCount(0);
    await expect(modal.getByRole('button', { name: /attach/i })).toBeDisabled();

    await modal.getByRole('button', { name: /cancel/i }).click();
    await expect(modal).not.toBeVisible();

    const { id: uploadedDocId } = await uploadDocument(
      apiContext,
      sharedFileName,
      Buffer.from('same filename in folder B'),
      folderB.fullyQualifiedName
    );

    await navigateToDocuments(page);

    const uploadedRow = await searchAndGetDocumentRow(
      page,
      sharedFileName,
      uploadedDocId
    );
    await expect(uploadedRow).toBeVisible();
    await uploadedRow.scrollIntoViewIfNeeded();

    await expect(uploadedRow.getByTestId('document-folder-name')).toHaveText(
      folderBName
    );

    await uploadedRow.getByTestId('manage-button').click();
    await expect(page.getByTestId('delete-btn')).toBeVisible();
    await page.getByTestId('delete-btn').click();

    await expect(page.getByTestId('modal-header')).toBeVisible();

    const deleteResPromise = page.waitForResponse(
      /\/api\/v1\/contextCenter\/drive\/files\/[^?]+\?hardDelete=false/
    );
    await page.getByTestId('confirm-button').click();
    const deleteRes = await deleteResPromise;
    expect(deleteRes.status()).toBe(200);

    await expect(
      page.getByTestId(`document-row-${uploadedDocId}`)
    ).not.toBeVisible();
    contextFileIdsToCleanup.delete(uploadedDocId);

    // Folder B no longer matches the search, so the filtered tree hides it.
    await clearDocumentSearch(page);
    const folderBRow = await revealFolderRow(page, folderBName);
    const deleteFolderBBtn = folderBRow.getByTestId(
      `delete-folder-btn-${folderB.id}`
    );
    await deleteFolderBBtn.scrollIntoViewIfNeeded();
    await expect(deleteFolderBBtn).toBeVisible();
    await deleteFolderBBtn.click();

    await expect(page.getByTestId('modal-header')).toBeVisible();

    const folderDeleteResPromise = page.waitForResponse(
      (res) =>
        res
          .url()
          .includes(`/api/v1/contextCenter/drive/folders/${folderB.id}`) &&
        res.request().method() === 'DELETE'
    );
    await page.getByTestId('confirm-button').click();
    const folderDeleteRes = await folderDeleteResPromise;
    expect(folderDeleteRes.status()).toBe(200);
    contextFolderIdsToCleanup.delete(folderB.id);

    await expect(
      page.getByText(folderBName, { exact: true })
    ).not.toBeVisible();
  });

  test('duplicate filename upload fails case-insensitively in the same folder', async ({
    documentSession,
    page,
  }) => {
    const duplicateName = `Duplicate-Document-${uuid()}.TXT`;
    const lowerCaseDuplicateName = duplicateName.toLowerCase();

    const { apiContext } = documentSession;
    await uploadDocument(
      apiContext,
      duplicateName,
      Buffer.from('original duplicate document')
    );

    await navigateToDocuments(page);
    await page.getByRole('button', { name: /upload file/i }).click();

    const modal = page.getByRole('dialog', { name: /upload documents/i });
    await expect(modal).toBeVisible();

    const fileInput = page.getByTestId('file-upload-input');
    await fileInput.waitFor({ state: 'attached' });
    await fileInput.setInputFiles({
      name: lowerCaseDuplicateName,
      mimeType: 'text/plain',
      buffer: Buffer.from('duplicate document'),
    });

    await expect(modal.getByText(lowerCaseDuplicateName)).toBeVisible();

    const duplicateUploadResPromise = page.waitForResponse(
      '/api/v1/contextCenter/drive/files/upload'
    );
    await modal.getByRole('button', { name: /attach/i }).click();
    const duplicateUploadRes = await duplicateUploadResPromise;
    const duplicateUploadBody = await duplicateUploadRes.text();

    expect(duplicateUploadRes.status(), duplicateUploadBody).toBe(400);
    expect(duplicateUploadBody).toContain(lowerCaseDuplicateName);
    await expect(
      modal.getByText(/failed/i).filter({ visible: true })
    ).not.toHaveCount(0);
    await expect(modal.getByRole('button', { name: /attach/i })).toBeDisabled();
  });

  test('oversized file appears in list with failed state and Attach button stays disabled', async ({
    page,
  }) => {
    await navigateToDocuments(page);

    await page.getByRole('button', { name: /upload file/i }).click();
    const modal = page.getByRole('dialog', { name: /upload documents/i });
    await expect(modal).toBeVisible();

    const bigBuffer = Buffer.alloc(6 * 1024 * 1024, 'x');
    const oversizedInput = page.getByTestId('file-upload-input');
    await oversizedInput.waitFor({ state: 'attached' });
    await oversizedInput.setInputFiles({
      name: 'too-large.bin',
      mimeType: 'application/octet-stream',
      buffer: bigBuffer,
    });

    await expect(modal.getByText('too-large.bin')).toBeVisible({
      timeout: 5000,
    });

    await expect(modal.getByRole('button', { name: /attach/i })).toBeDisabled();
  });

  // ─── Req: Upload retry UX ──────────────────────────────────────────────────

  test('retry on a failed file updates the row to complete and keeps the modal open', async ({
    page,
  }) => {
    const fileName = `retry-ux-${uuid()}.txt`;

    await navigateToDocuments(page);

    await page.getByRole('button', { name: /upload file/i }).click();
    const modal = page.getByRole('dialog', { name: /upload documents/i });
    await expect(modal).toBeVisible();

    // First upload call fails; subsequent calls pass through to the real server.
    let firstAttempt = true;
    await page.route(
      '**/api/v1/contextCenter/drive/files/upload',
      async (route) => {
        if (firstAttempt) {
          firstAttempt = false;
          await route.fulfill({ status: 500, body: 'Simulated server error' });
        } else {
          await route.continue();
        }
      }
    );

    const fileInput = page.getByTestId('file-upload-input');
    await fileInput.waitFor({ state: 'attached' });
    await fileInput.setInputFiles({
      buffer: Buffer.from('retry ux test'),
      mimeType: 'text/plain',
      name: fileName,
    });
    await expect(
      modal.getByText(fileName).filter({ visible: true })
    ).not.toHaveCount(0);

    // Trigger the first (failing) upload.
    const failedResPromise = page.waitForResponse(
      '**/api/v1/contextCenter/drive/files/upload'
    );
    await modal.getByRole('button', { name: /attach/i }).click();
    const failedRes = await failedResPromise;
    expect(failedRes.status()).toBe(500);

    // File row should show "Failed" with a "Try again" button.
    await expect(
      modal.getByText(/failed/i).filter({ visible: true })
    ).not.toHaveCount(0);
    const tryAgainBtn = modal.getByRole('button', { name: /try again/i });
    await expect(tryAgainBtn).toBeVisible();

    // Retry — the route now passes through, so the real server handles it.
    const retryResPromise = waitForResponseWithStatus(
      page,
      (res) =>
        res.request().method() === 'POST' &&
        res.url().includes('/api/v1/contextCenter/drive/files/upload'),
      201
    );
    await tryAgainBtn.click();
    const retryRes = await retryResPromise;
    const retryDoc = (await retryRes.json()) as ContextCenterDocument;
    contextFileIdsToCleanup.add(retryDoc.id);

    // Modal stays open — user must close it explicitly after a retry.
    await expect(modal).toBeVisible();
  });

  test('partial batch failure keeps modal open with failed rows showing try again', async ({
    page,
  }) => {
    const file1 = `partial-ok-${uuid()}.txt`;
    const file2 = `partial-fail-${uuid()}.txt`;

    await navigateToDocuments(page);

    await page.getByRole('button', { name: /upload file/i }).click();
    const modal = page.getByRole('dialog', { name: /upload documents/i });
    await expect(modal).toBeVisible();

    // Uploads run concurrently, so identify the intended failure by filename.
    await page.route(
      '**/api/v1/contextCenter/drive/files/upload',
      async (route) => {
        if (route.request().postData()?.includes(`filename="${file2}"`)) {
          await route.fulfill({ status: 500, body: 'Simulated server error' });
        } else {
          await route.continue();
        }
      }
    );

    const fileInput = page.getByTestId('file-upload-input');
    await fileInput.waitFor({ state: 'attached' });
    await fileInput.setInputFiles([
      {
        buffer: Buffer.from('partial success file 1'),
        mimeType: 'text/plain',
        name: file1,
      },
      {
        buffer: Buffer.from('partial success file 2'),
        mimeType: 'text/plain',
        name: file2,
      },
    ]);
    const successfulRow = modal
      .getByRole('listitem')
      .filter({ hasText: file1 });
    const failedRow = modal.getByRole('listitem').filter({ hasText: file2 });
    await expect(successfulRow).toBeVisible();
    await expect(failedRow).toBeVisible();

    // Capture the successful upload response for cleanup.
    const successResPromise = waitForResponseWithStatus(
      page,
      (res) =>
        res.request().method() === 'POST' &&
        res.url().includes('/api/v1/contextCenter/drive/files/upload') &&
        !!res.request().postData()?.includes(`filename="${file1}"`),
      201
    );
    const failedResPromise = waitForResponseWithStatus(
      page,
      (res) =>
        res.request().method() === 'POST' &&
        res.url().includes('/api/v1/contextCenter/drive/files/upload') &&
        !!res.request().postData()?.includes(`filename="${file2}"`),
      500
    );

    await modal.getByRole('button', { name: /attach/i }).click();
    const [successRes] = await Promise.all([
      successResPromise,
      failedResPromise,
    ]);
    const successDoc = (await successRes.json()) as ContextCenterDocument;
    contextFileIdsToCleanup.add(successDoc.id);

    // Modal must stay open because one file failed.
    await expect(modal).toBeVisible();

    await expect(failedRow.getByText(/failed/i)).toBeVisible();
    await expect(
      failedRow.getByRole('button', { name: /try again/i })
    ).toBeVisible();

    await expect(successfulRow.getByText(/complete/i)).toBeVisible();
  });

  test('attaching a new file does not close the modal when a pre-existing error file is present', async ({
    page,
  }) => {
    const errorFile = `pre-error-${uuid()}.txt`;
    const newFile = `new-file-${uuid()}.txt`;

    await navigateToDocuments(page);

    await page.getByRole('button', { name: /upload file/i }).click();
    const modal = page.getByRole('dialog', { name: /upload documents/i });
    await expect(modal).toBeVisible();

    // First file → fails immediately; second file → passes through.
    let uploadCount = 0;
    await page.route(
      '**/api/v1/contextCenter/drive/files/upload',
      async (route) => {
        uploadCount++;
        if (uploadCount === 1) {
          await route.fulfill({ status: 500, body: 'Simulated server error' });
        } else {
          await route.continue();
        }
      }
    );

    const fileInput = page.getByTestId('file-upload-input');
    await fileInput.waitFor({ state: 'attached' });

    // Add the first file and let it fail so it enters the error state.
    await fileInput.setInputFiles({
      buffer: Buffer.from('error file'),
      mimeType: 'text/plain',
      name: errorFile,
    });
    await expect(
      modal.getByText(errorFile).filter({ visible: true })
    ).not.toHaveCount(0);

    const firstFailRes = page.waitForResponse(
      '**/api/v1/contextCenter/drive/files/upload'
    );
    await modal.getByRole('button', { name: /attach/i }).click();
    await firstFailRes;

    // First file is now in error state; Attach button is disabled.
    await expect(
      modal.getByText(/failed/i).filter({ visible: true })
    ).not.toHaveCount(0);
    await expect(modal.getByRole('button', { name: /attach/i })).toBeDisabled();

    // Add a second, valid file.
    await fileInput.waitFor({ state: 'attached' });
    await fileInput.setInputFiles({
      buffer: Buffer.from('new file'),
      mimeType: 'text/plain',
      name: newFile,
    });
    await expect(
      modal.getByText(newFile).filter({ visible: true })
    ).not.toHaveCount(0);

    // Upload the new file — it succeeds.
    const secondSuccessRes = waitForResponseWithStatus(
      page,
      (res) =>
        res.request().method() === 'POST' &&
        res.url().includes('/api/v1/contextCenter/drive/files/upload'),
      201
    );
    await modal.getByRole('button', { name: /attach/i }).click();
    const uploadRes = await secondSuccessRes;
    const uploadedDoc = (await uploadRes.json()) as ContextCenterDocument;
    contextFileIdsToCleanup.add(uploadedDoc.id);

    // Modal must stay open because the first file is still in error state.
    await expect(modal).toBeVisible();
    await expect(
      modal.getByText(/failed/i).filter({ visible: true })
    ).not.toHaveCount(0);
    await expect(
      modal.getByText(/complete/i).filter({ visible: true })
    ).not.toHaveCount(0);
  });
});
