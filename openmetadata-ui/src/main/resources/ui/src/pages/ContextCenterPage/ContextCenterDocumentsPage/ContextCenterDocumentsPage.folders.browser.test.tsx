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
 * playwright/e2e/Features/ContextCenterDocument.spec.ts, the folder, move and
 * delete tests: the Documents folder tree pages folders and a folder's files,
 * selects a folder to scope the list, creates and deletes folders, and each
 * document moves (alone or in bulk) and deletes (alone or in bulk, into the
 * archive). Each test asserts what the page shows and what it sent.
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { ContextFile } from '../../../generated/entity/data/contextFile';
import { Folder } from '../../../generated/entity/data/folder';
import {
  documentRow as row,
  makeContextFile,
  makeFolder,
  openDocuments,
  reopenAt,
  settledAt,
  shownRowIds,
} from '../../../test/browser/fixtures/contextFiles';
import { many } from '../../../test/browser/fixtures/entities';
import { encodeCursor } from '../../../test/browser/fixtures/paging';
import { ADMIN } from '../../../test/browser/fixtures/personas';
import { scaled, suiteTimeout } from '../../../test/browser/timeouts';

const FOLDER_PAGE_SIZE = 25;
const FOLDER_FILES_PAGE_SIZE = 10;

const tree = () => page.getByRole('treegrid', { name: 'Folders' });
const folderRow = (folder: Pick<Folder, 'name'>) =>
  tree().getByRole('row', { name: folder.name, exact: true });
const treeScroller = () =>
  tree().element().closest('.tw\\:overflow-y-auto') as Element;
const moveTarget = (folder: Pick<Folder, 'id'>) =>
  page.getByTestId(`move-to-folder-${folder.id}`);
const lastMenu = () => page.getByRole('menu').last();

/** In the app the page fills a viewport-high root; the test container has no height of its own. */
const fillViewport = () => {
  const documentsPage = page
    .getByTestId('context-center-documents-page')
    .element() as HTMLElement;
  (documentsPage.parentElement as HTMLElement).style.height = '100vh';
};

const scrollToEnd = async (element: Element) => {
  await expect
    .poll(() => element.scrollHeight > element.clientHeight)
    .toBe(true);

  element.scrollTop = element.scrollHeight;
};

const openMoveMenu = async (file: ContextFile) => {
  await userEvent.click(row(file).getByTestId('manage-button'));
  await userEvent.click(page.getByTestId('move-btn'));
};

const selectRows = async (files: ContextFile[]) => {
  for (const file of files) {
    await userEvent.click(row(file).getByTestId('document-checkbox'));
  }

  await expect
    .element(page.getByText(`${files.length} selected`, { exact: true }))
    .toBeVisible();
};

/** 26 folders sorted by name, so the last one is alone on the second page. */
const pagedFolders = () =>
  many(FOLDER_PAGE_SIZE + 1, (i) =>
    makeFolder(i, {
      name: `zz-folder-pagination-${String(i).padStart(2, '0')}`,
    })
  );

describe('Context Center document folders', suiteTimeout(90_000), () => {
  test('expanding a folder shows 10 files, view more loads the rest, and show less collapses back', async () => {
    const folder = makeFolder(1, { name: 'pagination-folder' });
    const files = many(20, (i) =>
      makeContextFile(i, { name: `pagination-doc-${i}.txt` }, folder)
    );
    const { sent } = await openDocuments({ files, folders: [folder] });
    const badge = page.getByTestId(`folder-file-count-badge-${folder.id}`);

    await expect.element(badge).toHaveTextContent('20');

    await userEvent.hover(folderRow(folder));

    await expect
      .element(page.getByTestId(`delete-folder-btn-${folder.id}`))
      .toBeVisible();
    await expect
      .poll(() => getComputedStyle(badge.element()).opacity)
      .toBe('0');

    const listsBefore = sent.fileLists.length;
    await userEvent.click(
      folderRow(folder).getByRole('button', { name: 'Expand' })
    );
    const toggle = page.getByTestId(`folder-files-toggle-${folder.id}`);
    const fileRows = tree().getByRole('row', { name: /^pagination-doc-/ });

    await expect.element(toggle).toHaveTextContent('Show more');
    await expect.poll(() => fileRows.elements().length).toBe(10);

    const firstPage = sent.fileLists[listsBefore];

    expect(firstPage.searchParams.get('folderId')).toBe(folder.id);
    expect(firstPage.searchParams.get('limit')).toBe(
      String(FOLDER_FILES_PAGE_SIZE)
    );
    expect(firstPage.searchParams.has('after')).toBe(false);

    await userEvent.click(toggle);

    await expect.poll(() => fileRows.elements().length).toBe(20);
    await expect.element(toggle).toHaveTextContent('Show less');
    expect(sent.fileLists.at(-1)?.searchParams.get('after')).toBe(
      encodeCursor(FOLDER_FILES_PAGE_SIZE)
    );

    const listsAfterViewMore = sent.fileLists.length;
    await userEvent.click(toggle);

    await expect.poll(() => fileRows.elements().length).toBe(10);
    await expect.element(toggle).toHaveTextContent('Show more');
    expect(sent.fileLists).toHaveLength(listsAfterViewMore);
  });

  test('scrolling the sidebar folder tree loads the next page and reveals the page-2 folder', async () => {
    const folders = pagedFolders();
    const last = folders[FOLDER_PAGE_SIZE];
    const { sent } = await openDocuments({
      files: many(1, makeContextFile),
      folders,
    });

    await expect.element(folderRow(folders[0])).toBeVisible();
    await expect.element(folderRow(last)).not.toBeInTheDocument();
    expect(sent.folderLists).toHaveLength(1);
    expect(sent.folderLists[0].searchParams.get('limit')).toBe(
      String(FOLDER_PAGE_SIZE)
    );

    fillViewport();
    await scrollToEnd(treeScroller());

    await expect.element(folderRow(last)).toBeVisible();
    expect(sent.folderLists[1].searchParams.get('after')).toBe(
      encodeCursor(FOLDER_PAGE_SIZE)
    );

    await userEvent.click(folderRow(last));

    await expect
      .element(page.getByTestId(`folder-file-count-badge-${last.id}`))
      .toBeVisible();
    await expect
      .poll(() => sent.fileLists.at(-1)?.searchParams.get('folderId'))
      .toBe(last.id);
  });

  test('scrolling the per-file "Move to Folder" submenu loads the next page and reveals the page-2 folder', async () => {
    const folders = pagedFolders();
    const last = folders[FOLDER_PAGE_SIZE];
    const file = makeContextFile(1);
    const { sent } = await openDocuments({ files: [file], folders });

    await openMoveMenu(file);

    await expect.element(moveTarget(folders[0])).toBeVisible();
    await expect.element(moveTarget(last)).not.toBeInTheDocument();

    await scrollToEnd(lastMenu().element());

    await expect.element(moveTarget(last)).toBeVisible();
    expect(sent.folderLists.at(-1)?.searchParams.get('after')).toBe(
      encodeCursor(FOLDER_PAGE_SIZE)
    );

    await userEvent.click(moveTarget(last));

    await expect
      .element(row(file).getByTestId('document-folder-name'))
      .toHaveTextContent(last.name);
    expect(sent.moves).toEqual([
      { id: file.id, body: { folder: { id: last.id, type: 'folder' } } },
    ]);
  });

  test('scrolling the bulk "Move" dropdown loads the next page and reveals the page-2 folder', async () => {
    const folders = pagedFolders();
    const last = folders[FOLDER_PAGE_SIZE];
    const file = makeContextFile(1);
    const { sent } = await openDocuments({ files: [file], folders });

    await selectRows([file]);
    await userEvent.click(page.getByTestId('bulk-move-btn'));

    await expect.element(moveTarget(folders[0])).toBeVisible();
    await expect.element(moveTarget(last)).not.toBeInTheDocument();

    await scrollToEnd(lastMenu().element());

    await expect.element(moveTarget(last)).toBeVisible();

    await userEvent.click(moveTarget(last));

    await expect
      .element(row(file).getByTestId('document-folder-name'))
      .toHaveTextContent(last.name);
    expect(sent.bulkMoves).toEqual([
      { ids: [file.id], folder: { id: last.id, type: 'folder' } },
    ]);

    // The move reads the folders again from the first page, so the tree scrolls to it once more.
    await expect.element(folderRow(last)).not.toBeInTheDocument();

    fillViewport();
    await scrollToEnd(treeScroller());
    await userEvent.click(folderRow(last));

    await expect
      .poll(() => sent.fileLists.at(-1)?.searchParams.get('folderId'))
      .toBe(last.id);
    await expect.poll(shownRowIds).toEqual([`document-row-${file.id}`]);
  });

  test('delete single document from card menu removes it from the list', async () => {
    const files = many(2, makeContextFile);
    const [file, kept] = files;
    const { sent } = await openDocuments({ files });

    await userEvent.click(row(file).getByTestId('manage-button'));
    await userEvent.click(page.getByTestId('delete-btn'));

    await expect.element(page.getByTestId('modal-header')).toBeVisible();

    await userEvent.click(page.getByTestId('confirm-button'));

    await expect.element(row(file)).not.toBeInTheDocument();
    await expect.element(row(kept)).toBeVisible();
    expect(sent.deletes).toEqual([`${file.id}?hardDelete=false`]);

    await settledAt();
  });

  test('create folder appears in sidebar tree and delete folder removes it', async () => {
    const name = 'folder-lifecycle-created';
    const { sent, folders } = await openDocuments({
      files: many(1, makeContextFile),
    });

    await userEvent.click(page.getByTestId('add-folder-btn'));
    await userEvent.fill(
      page.getByTestId('folder-name-input').getByRole('textbox'),
      name
    );
    await userEvent.click(page.getByTestId('create-folder-btn'));

    await expect.element(folderRow({ name })).toBeVisible();
    expect(sent.folderCreates).toEqual([{ name, displayName: name }]);

    const [created] = folders;
    await userEvent.hover(folderRow({ name }));
    await userEvent.click(page.getByTestId(`delete-folder-btn-${created.id}`));

    await expect.element(page.getByTestId('modal-header')).toBeVisible();

    await userEvent.click(page.getByTestId('confirm-button'));

    await expect.element(folderRow({ name })).not.toBeInTheDocument();
    expect(sent.folderDeletes).toEqual([created.id]);

    await settledAt();
  });

  test('moving document to folder shows folder on card; re-opening menu shows current folder selected; clicking it again removes document from folder', async () => {
    const folders = many(2, (i) => makeFolder(i));
    const [folder, other] = folders;
    const file = makeContextFile(1);
    const { sent } = await openDocuments({ files: [file], folders });

    await openMoveMenu(file);
    await userEvent.click(moveTarget(folder));

    await expect
      .element(row(file).getByTestId('document-folder-name'))
      .toHaveTextContent(folder.name);

    await openMoveMenu(file);

    await expect.element(moveTarget(folder)).toBeVisible();
    // The current folder carries a check mark besides its folder icon.
    expect(moveTarget(folder).getByCSS('svg').elements()).toHaveLength(
      moveTarget(other).getByCSS('svg').elements().length + 1
    );

    await userEvent.click(moveTarget(folder));

    await expect
      .element(row(file).getByTestId('document-folder-name'))
      .not.toBeInTheDocument();
    expect(sent.moves).toEqual([
      { id: file.id, body: { folder: { id: folder.id, type: 'folder' } } },
      { id: file.id, body: {} },
    ]);
  });

  test('bulk move moves selected documents to a folder with a single API call and folder name appears on both cards', async () => {
    const name = 'bulk-move-folder';
    const files = many(3, makeContextFile);
    const [first, second] = files;
    const { sent, folders } = await openDocuments({ files });

    await userEvent.click(page.getByTestId('add-folder-btn'));
    await userEvent.fill(
      page.getByTestId('folder-name-input').getByRole('textbox'),
      name
    );
    await userEvent.click(page.getByTestId('create-folder-btn'));

    await expect.element(folderRow({ name })).toBeVisible();

    const [target] = folders;
    await selectRows([first, second]);
    await userEvent.click(page.getByTestId('bulk-move-btn'));
    await userEvent.click(moveTarget(target));

    for (const file of [first, second]) {
      await expect
        .element(row(file).getByTestId('document-folder-name'))
        .toHaveTextContent(name);
    }

    expect(sent.bulkMoves).toHaveLength(1);
    expect(new Set(sent.bulkMoves[0].ids)).toEqual(
      new Set([first.id, second.id])
    );
    expect(sent.bulkMoves[0].folder.id).toBe(target.id);
    await expect
      .element(row(files[2]).getByTestId('document-folder-name'))
      .not.toBeInTheDocument();

    await settledAt();
  });

  test('bulk delete 2 documents removes them from the list and both appear in the archive', async () => {
    const files = many(3, makeContextFile);
    const [first, second, kept] = files;
    const { sent } = await openDocuments({ files });

    await selectRows([first, second]);
    await userEvent.click(page.getByTestId('bulk-delete-btn'));

    await expect
      .element(page.getByTestId('modal-header'))
      .toHaveTextContent('Delete 2 documents');

    await userEvent.click(page.getByTestId('confirm-button'));

    await expect.element(row(first)).not.toBeInTheDocument();
    await expect.element(row(second)).not.toBeInTheDocument();
    await expect.element(row(kept)).toBeVisible();
    expect(sent.bulkDeletes).toHaveLength(1);
    expect(new Set(sent.bulkDeletes[0].ids)).toEqual(
      new Set([first.id, second.id])
    );
    expect(sent.bulkDeletes[0].hardDelete).toBe(false);

    await reopenAt('/context-center/archive');

    await expect
      .element(page.getByRole('tab', { name: 'Created by me' }), {
        timeout: scaled(60_000),
      })
      .toBeVisible();

    await userEvent.click(page.getByRole('tab', { name: 'Created by me' }));

    await expect
      .element(page.getByTestId(`archive-row-${first.id}`))
      .toBeVisible();
    await expect
      .element(page.getByTestId(`archive-row-${second.id}`))
      .toBeVisible();
    await expect
      .element(page.getByTestId(`archive-row-${kept.id}`))
      .not.toBeInTheDocument();
    expect(sent.archiveLists.at(-1)?.searchParams.get('updatedBy')).toBe(
      ADMIN.user.name
    );

    await settledAt('/context-center/archive');
  });

  test('document appears nested in the folder tree after being moved to a folder', async () => {
    const folder = makeFolder(1);
    const file = makeContextFile(1);
    const { sent } = await openDocuments({ files: [file], folders: [folder] });

    await openMoveMenu(file);
    await userEvent.click(moveTarget(folder));

    await expect
      .element(row(file).getByTestId('document-folder-name'))
      .toHaveTextContent(folder.name);
    await expect
      .element(page.getByTestId(`folder-file-count-badge-${folder.id}`))
      .toHaveTextContent('1');

    await userEvent.click(
      folderRow(folder).getByRole('button', { name: 'Expand' })
    );

    await expect
      .element(folderRow(folder))
      .toHaveAttribute('aria-expanded', 'true');
    await expect
      .element(tree().getByRole('row', { name: file.name, exact: true }))
      .toBeVisible();
    expect(sent.fileLists.at(-1)?.searchParams.get('folderId')).toBe(folder.id);
    expect(sent.fileLists.at(-1)?.searchParams.has('after')).toBe(false);
  });

  test('clicking folder in sidebar shows only that folder documents and move menu show the current folder', async () => {
    const folders = many(2, (i) => makeFolder(i));
    const [folder, other] = folders;
    const inFolder = makeContextFile(1, {}, folder);
    const outside = makeContextFile(2);
    const { sent } = await openDocuments({
      files: [inFolder, outside],
      folders,
    });
    const documentsCount = page.getByTestId('documents-view-file-count');
    const folderViewCount = page.getByTestId('folder-view-file-count');

    await expect.element(documentsCount).toHaveTextContent('2 files');
    await expect.element(folderViewCount).toHaveTextContent('2 Files');

    await userEvent.click(folderRow(folder));

    await expect.poll(shownRowIds).toEqual([`document-row-${inFolder.id}`]);
    await expect.element(documentsCount).toHaveTextContent(/^1\s+files?$/);
    // The folder view counts every document, not only the selected folder's.
    await expect.element(folderViewCount).toHaveTextContent('2 Files');
    expect(sent.fileLists.at(-1)?.searchParams.get('folderId')).toBe(folder.id);

    await openMoveMenu(inFolder);

    await expect.element(moveTarget(folder)).toBeVisible();
    expect(moveTarget(folder).getByCSS('svg').elements()).toHaveLength(
      moveTarget(other).getByCSS('svg').elements().length + 1
    );

    await userEvent.keyboard('{Escape}');
  });
});
