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
/**
 * playwright/e2e/Features/ContextCenterDocument.spec.ts, the list, search,
 * row and preview-panel tests: the Documents list pages on scroll, searches
 * the contextFile index (scoped to the selected folder), shows each row's
 * details, opens a document in the preview panel, copies its link, and offers
 * Extract and Retry to an admin only while extraction can run. Each test
 * asserts what the page shows and what it sent.
 *
 * The test browser denies `navigator.clipboard.readText()`, so a copied link
 * is read from a spy on `navigator.clipboard.writeText`, the browser API the
 * copy button calls (as FieldCopyLink.browser.test.tsx does).
 */
import { toastQueue } from '@openmetadata/ui-core-components';
import { http, HttpResponse } from 'msw';
import { describe, expect, onTestFinished, test, vi } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { ProcessingStatus } from '../../../generated/entity/data/contextFile';
import { serveShellChrome } from '../../../test/browser/app-mode/appMode';
import {
  documentRow as row,
  DOCUMENTS_URL,
  EXTRACTION_OFF,
  makeContextFile,
  makeFolder,
  openDocuments,
  reopenAt,
  serveDrive,
  shownRowIds,
} from '../../../test/browser/fixtures/contextFiles';
import { many } from '../../../test/browser/fixtures/entities';
import { servePages } from '../../../test/browser/fixtures/knowledgePages';
import { encodeCursor } from '../../../test/browser/fixtures/paging';
import {
  ADMIN,
  DATA_CONSUMER,
  servePersona,
} from '../../../test/browser/fixtures/personas';
import { worker } from '../../../test/browser/msw';
import { networkIdle } from '../../../test/browser/network';
import { currentUrl, renderAiApp } from '../../../test/browser/renderWithApp';
import { scaled, suiteTimeout } from '../../../test/browser/timeouts';
import { formatBytes } from '../../../utils/ContextCenterPureUtils';

const EXTRACTION_OFF_MESSAGE =
  'Memory extraction is off — ask an admin to turn it on.';
const CANNOT_START_MESSAGE =
  "Memory extraction is already queued or can't start for this document now.";

const view = () => page.getByTestId('documents-view');
const searchInput = () =>
  page
    .getByTestId('context-center-header')
    .getByPlaceholder('Search Documents');
const panel = () => page.getByTestId('document-preview-panel');

const spyOnClipboard = () => {
  const copy = vi
    .spyOn(navigator.clipboard, 'writeText')
    .mockResolvedValue(undefined);
  onTestFinished(() => copy.mockRestore());

  return () => copy.mock.calls.at(-1)?.[0];
};

const queryFilterOf = (url: URL) =>
  JSON.parse(url.searchParams.get('query_filter') ?? 'null');

describe('Context Center documents', suiteTimeout(90_000), () => {
  test('scrolling to the bottom of the list loads the next page of documents', async () => {
    const files = many(40, (i) => makeContextFile(i));
    const { sent } = await openDocuments({ files });

    const [first] = sent.fileLists;
    const limit = Number(first.searchParams.get('limit'));

    expect(first.searchParams.has('after')).toBe(false);
    expect(first.searchParams.has('folderId')).toBe(false);
    expect(limit).toBeLessThan(files.length / 2);
    expect(shownRowIds()).toHaveLength(limit);

    // In the app the page fills a viewport-high root, so the list is the
    // element that scrolls; the test container has no height of its own.
    const documentsPage = page
      .getByTestId('context-center-documents-page')
      .element() as HTMLElement;
    (documentsPage.parentElement as HTMLElement).style.height = '100vh';
    const list = view().getByCSS('.tw\\:overflow-y-auto').element();

    await expect.poll(() => list.scrollHeight > list.clientHeight).toBe(true);

    list.scrollTop = list.scrollHeight;

    await expect.poll(() => shownRowIds().length).toBe(2 * limit);
    expect(sent.fileLists).toHaveLength(2);
    expect(sent.fileLists[1].searchParams.get('after')).toBe(
      encodeCursor(limit)
    );
    await expect.element(row(files[limit])).toBeInTheDocument();
  });

  test('searching documents filters the list to matching results', async () => {
    const seed = makeContextFile(1, { name: 'seed-document-a.txt' });
    const other = makeContextFile(2);
    const { sent } = await openDocuments({ files: [seed, other] });

    await expect.element(row(other)).toBeVisible();

    await userEvent.fill(searchInput(), 'seed-document');

    await expect.poll(() => shownRowIds()).toEqual([`document-row-${seed.id}`]);
    await expect
      .element(page.getByTestId('documents-view-file-count'))
      .toHaveTextContent('1 files');

    const search = sent.searches.at(-1) as URL;

    expect(search.searchParams.get('index')).toBe('contextFile');
    expect(search.searchParams.get('q')).toContain('seed-document');
    expect(search.searchParams.get('sort_field')).toBe('updatedAt');
    expect(search.searchParams.get('sort_order')).toBe('desc');
  });

  test('searching documents with no match shows empty state', async () => {
    const { sent } = await openDocuments({ files: many(2, makeContextFile) });

    await userEvent.fill(searchInput(), 'zzznomatchzzz_playwright');

    await expect.element(page.getByText('No matching results')).toBeVisible();
    expect(shownRowIds()).toEqual([]);
    expect(sent.searches.at(-1)?.searchParams.get('q')).toContain(
      'zzznomatchzzz_playwright'
    );
  });

  test('clearing document search restores the full list', async () => {
    const files = many(3, makeContextFile);
    const { sent } = await openDocuments({ files });

    await userEvent.fill(searchInput(), 'zzznomatch');

    await expect.element(page.getByText('No matching results')).toBeVisible();

    const listsBefore = sent.fileLists.length;
    await userEvent.clear(searchInput());

    await expect
      .poll(() => shownRowIds())
      .toEqual(files.map((file) => `document-row-${file.id}`));
    expect(sent.fileLists.length).toBeGreaterThan(listsBefore);
    expect(sent.fileLists.at(-1)?.searchParams.has('after')).toBe(false);
  });

  test('searching with folder selected scopes results to that folder only', async () => {
    const token = 'scope7f3a';
    const folder = makeFolder(1, { name: `search-scope-folder-${token}` });
    const inFolder = makeContextFile(
      1,
      { name: `doc-${token}-in.txt` },
      folder
    );
    const outside = makeContextFile(2, { name: `doc-${token}-out.txt` });
    const unrelated = makeContextFile(3);
    const { sent } = await openDocuments({
      files: [inFolder, outside, unrelated],
      folders: [folder],
    });

    await userEvent.fill(searchInput(), token);

    await expect
      .poll(() => shownRowIds())
      .toEqual([`document-row-${inFolder.id}`, `document-row-${outside.id}`]);
    expect(queryFilterOf(sent.searches.at(-1) as URL)).toBeNull();

    await userEvent.clear(searchInput());

    await expect.poll(() => shownRowIds()).toHaveLength(3);

    const tree = page.getByRole('treegrid', { name: 'Folders' });
    await userEvent.click(
      tree.getByRole('row', { name: folder.name, exact: true })
    );

    await expect
      .poll(() => shownRowIds())
      .toEqual([`document-row-${inFolder.id}`]);
    expect(sent.fileLists.at(-1)?.searchParams.get('folderId')).toBe(folder.id);

    const searchesBefore = sent.searches.length;
    await userEvent.fill(searchInput(), token);

    await expect
      .poll(() => sent.searches.length)
      .toBeGreaterThan(searchesBefore);

    const scoped = sent.searches.at(-1) as URL;

    expect(scoped.searchParams.get('q')).toContain(token);
    expect(queryFilterOf(scoped)).toEqual({
      query: { bool: { must: [{ term: { 'folder.id': folder.id } }] } },
    });
    await expect
      .poll(() => shownRowIds())
      .toEqual([`document-row-${inFolder.id}`]);
    await expect.element(row(outside)).not.toBeInTheDocument();
  });

  test('shows header with Upload File button', async () => {
    await openDocuments({ files: many(1, makeContextFile) });
    const header = page.getByTestId('context-center-header');

    await expect.element(header.getByTestId('breadcrumb')).toBeVisible();
    await expect
      .element(header.getByRole('heading'))
      .toHaveTextContent('Documents');
    await expect
      .element(page.getByRole('button', { name: 'Upload File' }))
      .toBeVisible();
  });

  test('uploaded document card shows name, size, updatedBy, updatedAt, and folder', async () => {
    const folder = makeFolder(1, { displayName: 'Card Details Folder' });
    const file = makeContextFile(1, { fileSize: 3_500 }, folder);
    await openDocuments({ files: [file], folders: [folder] });

    await expect
      .element(row(file).getByTestId('document-name'))
      .toHaveTextContent(file.name);
    await expect
      .element(row(file).getByTestId('document-size'))
      .toHaveTextContent(formatBytes(file.fileSize));
    await expect
      .element(row(file).getByTestId('document-updated-by'))
      .toHaveTextContent('admin');
    await expect
      .element(row(file).getByTestId('document-folder-name'))
      .toHaveTextContent('Card Details Folder');
    await expect
      .element(row(file).getByTestId('document-updated-at'))
      .not.toBeInTheDocument();
  });

  test('clicking document row opens preview panel with name, status, size, folder, updatedBy, updatedAt and copy button copies correct link', async () => {
    const folder = makeFolder(1, { displayName: 'Preview Panel Folder' });
    const file = makeContextFile(1, {}, folder);
    await openDocuments({ files: [file], folders: [folder] });
    const copied = spyOnClipboard();

    await userEvent.click(row(file).getByTestId('document-name'));

    await expect
      .element(panel().getByTestId('preview-file-name'))
      .toHaveTextContent(file.name);
    await expect.poll(currentUrl).toBe(`${DOCUMENTS_URL}?document=${file.id}`);

    for (const label of [
      'Status',
      'Size',
      'Folder',
      'Updated by',
      'Updated at',
    ]) {
      await expect
        .element(panel().getByText(label, { exact: true }))
        .toBeVisible();
    }

    await expect
      .element(panel().getByText('Preview Panel Folder'))
      .toBeVisible();
    await expect
      .element(panel().getByTestId('document-status-badge'))
      .toHaveTextContent('Processed');

    await userEvent.click(panel().getByTestId('copy-link-btn'));

    await expect
      .poll(copied)
      .toBe(`${location.origin}${DOCUMENTS_URL}?document=${file.id}`);

    await userEvent.click(panel().getByTestId('close-preview-btn'));

    await expect.element(panel()).not.toBeInTheDocument();
    await expect.poll(currentUrl).toBe(DOCUMENTS_URL);

    await networkIdle();
  });

  test('copy link button on document list row copies URL with correct document id and opening the link shows the preview panel', async () => {
    const files = many(2, makeContextFile);
    const [, file] = files;
    await openDocuments({ files });
    const copied = spyOnClipboard();

    await userEvent.click(row(file).getByTestId('copy-link-btn'));

    await expect.poll(copied).toBeDefined();

    const link = new URL(copied() as string);

    expect(link.searchParams.get('document')).toBe(file.id);
    expect(link.pathname).toBe(DOCUMENTS_URL);

    await reopenAt(`${link.pathname}${link.search}`);

    await expect
      .element(panel().getByTestId('preview-file-name'), {
        timeout: scaled(60_000),
      })
      .toHaveTextContent(file.name);

    await networkIdle();
  });

  test('a document uploaded while extraction is off offers an admin Extract, disabled with the reason, and offers a data consumer nothing', async () => {
    const file = makeContextFile(1, { neverExtracted: true });
    const { sent } = await openDocuments(
      { files: [file], availability: EXTRACTION_OFF },
      `${DOCUMENTS_URL}?document=${file.id}`
    );

    await expect
      .element(panel().getByTestId('document-status-badge'))
      .toHaveTextContent('Not processed');

    const extract = panel().getByTestId('memory-extraction-btn');

    await expect.element(extract).toHaveTextContent('Extract');
    await expect.element(extract).toBeDisabled();

    // Opened by keyboard focus, not hover: React Aria shows a tooltip on keyboard
    // focus at once, while a hover depends on pointer state left by earlier steps.
    const trigger = extract.element().parentElement as HTMLElement;
    trigger.focus();
    await userEvent.keyboard('{Shift>}{Tab}{/Shift}{Tab}');

    expect(document.activeElement).toBe(trigger);

    await expect
      .element(page.getByRole('tooltip', { name: EXTRACTION_OFF_MESSAGE }))
      .toBeVisible();

    await userEvent.click(row(file).getByTestId('manage-button'));
    const item = page.getByTestId('memory-extraction-menu-btn');

    await expect.element(item).toHaveAccessibleName('Extract');
    await expect.element(item).toHaveAttribute('aria-disabled', 'true');
    await expect
      .element(item)
      .toHaveAccessibleDescription(EXTRACTION_OFF_MESSAGE);

    await userEvent.keyboard('{Escape}');

    await expect.element(item).not.toBeInTheDocument();
    expect(sent.extracts).toEqual([]);

    await reopenAt(`${DOCUMENTS_URL}?document=${file.id}`, DATA_CONSUMER);

    await expect
      .element(panel().getByTestId('document-status-badge'), {
        timeout: scaled(60_000),
      })
      .toHaveTextContent('Not processed');
    await expect
      .element(panel().getByTestId('memory-extraction-btn'))
      .not.toBeInTheDocument();

    await networkIdle();
  });

  test('a failed document offers an admin Retry, which reaches the server and shows why it is refused', async () => {
    const file = makeContextFile(1, {
      processingStatus: ProcessingStatus.Failed,
      headContentId: 'c0ffee00-0000-4000-8000-000000000001',
    });
    const availability = { ...EXTRACTION_OFF };
    const { sent } = await openDocuments(
      { files: [file], availability },
      `${DOCUMENTS_URL}?document=${file.id}`
    );
    const badge = panel().getByTestId('document-status-badge');
    const retry = panel().getByTestId('memory-extraction-btn');
    const menuRetry = page.getByTestId('memory-extraction-menu-btn');

    await expect.element(badge).toHaveTextContent('Failed');
    await expect.element(retry).toHaveTextContent('Retry');
    await expect.element(retry).toBeDisabled();

    // A page that reads extraction as on gets a 409 and says the document cannot start now.
    Object.assign(availability, { available: true, reason: undefined });
    await reopenAt(`${DOCUMENTS_URL}?document=${file.id}`);

    await expect.element(retry, { timeout: scaled(60_000) }).toBeEnabled();

    await userEvent.click(retry);

    await expect.element(page.getByText(CANNOT_START_MESSAGE)).toBeVisible();
    expect(sent.extracts).toEqual([file.id]);
    await expect.element(badge).toHaveTextContent('Failed');
    await expect.element(retry).toBeEnabled();

    // The row menu's Retry reaches the server and says the same.
    toastQueue.clear();

    await expect
      .element(page.getByText(CANNOT_START_MESSAGE))
      .not.toBeInTheDocument();

    await userEvent.click(row(file).getByTestId('manage-button'));

    await expect.element(menuRetry).toHaveAccessibleName('Retry');

    await userEvent.click(menuRetry);

    await expect.element(page.getByText(CANNOT_START_MESSAGE)).toBeVisible();
    expect(sent.extracts).toEqual([file.id, file.id]);

    // Once the read after a 409 says extraction is off, Retry is disabled with that reason.
    Object.assign(availability, EXTRACTION_OFF);
    toastQueue.clear();
    await userEvent.click(row(file).getByTestId('manage-button'));
    await userEvent.click(menuRetry);

    await expect.element(page.getByText(EXTRACTION_OFF_MESSAGE)).toBeVisible();
    expect(sent.extracts).toHaveLength(3);

    await userEvent.click(row(file).getByTestId('manage-button'));

    await expect.element(menuRetry).toHaveAttribute('aria-disabled', 'true');
    await expect
      .element(menuRetry)
      .toHaveAccessibleDescription(EXTRACTION_OFF_MESSAGE);

    await userEvent.keyboard('{Escape}');
    await networkIdle();
  });
});

// AskCollateContextCenter.spec.ts (Collate): the Documents breadcrumb keeps
// the AI shell on its way back to the dashboard.
describe('Context Center documents in AI mode', suiteTimeout(90_000), () => {
  test('the Context Center breadcrumb leads back to the dashboard', async () => {
    serveShellChrome();
    servePersona(ADMIN);
    // The sub-nav's counts and bookmarks, and the dashboard's articles.
    const pages = servePages([]);
    worker.use(
      http.get('/api/v1/users/:id', () => HttpResponse.json(ADMIN.user))
    );
    const { sent } = serveDrive({ files: [makeContextFile(1)] });

    await renderAiApp(DOCUMENTS_URL, ADMIN.user);

    await expect
      .element(page.getByTestId('documents-view-file-count'), {
        timeout: scaled(60_000),
      })
      .toBeVisible();
    await expect.element(page.getByTestId('ask-sidebar')).toBeVisible();

    const pageLists = pages.lists.length;
    const fileLists = sent.fileLists.length;
    await userEvent.click(
      page
        .getByTestId('context-center-header')
        .getByTestId('breadcrumb')
        .getByRole('link', { name: 'Context Center' })
    );

    await expect.poll(currentUrl).toBe('/context-center/overview');

    await expect
      .element(page.getByTestId('context-center-dashboard-page'))
      .toBeVisible();
    await expect.poll(() => sent.fileLists.length).toBeGreaterThan(fileLists);
    await expect.poll(() => pages.lists.length).toBeGreaterThan(pageLists);

    await networkIdle();
  });
});
