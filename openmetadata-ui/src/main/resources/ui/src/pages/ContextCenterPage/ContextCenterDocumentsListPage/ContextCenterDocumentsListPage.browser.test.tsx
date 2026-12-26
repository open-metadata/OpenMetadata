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
/*
 * The Documents list in AI mode: numbered pages, the folder picked in the menu
 * and its breadcrumb, the quick preview beside the list, and what a delete, a
 * move and an upload leave in the list. Real page; only the network is mocked.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { serveShellChrome } from '../../../test/browser/app-mode/appMode';
import {
  documentRow,
  FILES_API,
  makeContextFile,
  makeFolder,
  serveDrive,
  ServeDriveOptions,
  shownRowIds,
} from '../../../test/browser/fixtures/contextFiles';
import { many } from '../../../test/browser/fixtures/entities';
import { ADMIN, servePersona } from '../../../test/browser/fixtures/personas';
import { worker } from '../../../test/browser/msw';
import { networkIdle } from '../../../test/browser/network';
import { currentUrl, renderAiApp } from '../../../test/browser/renderWithApp';
import { scaled, suiteTimeout } from '../../../test/browser/timeouts';

const LIST_URL = '/context-center/documents';

const reports = makeFolder(1, { name: 'reports' });
const policies = makeFolder(2, { name: 'policies' });
const rowId = (file: { id: string }) => `document-row-${file.id}`;

const openList = async (
  drive: ServeDriveOptions,
  url = LIST_URL,
  /** Wins over the usual answers. */
  serveMore?: () => void
) => {
  serveShellChrome();
  servePersona(ADMIN);
  const served = serveDrive(drive);
  worker.use(
    http.get('/api/v1/users/:id', () => HttpResponse.json(ADMIN.user)),
    http.get('/api/v1/tags', () =>
      HttpResponse.json({ data: [], paging: { total: 0 } })
    ),
    http.get(`${FILES_API}/:id/download`, ({ params }) =>
      HttpResponse.text(`content of ${params.id}`)
    )
  );
  serveMore?.();
  await renderAiApp(url, ADMIN.user);

  await expect
    .element(page.getByTestId('context-center-documents-page'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  await networkIdle();

  return served;
};

const header = () => page.getByTestId('context-center-header');
const emptyList = () => page.getByTestId('empty-list');
const preview = () => page.getByTestId('document-quick-preview');

describe('Context Center documents list', suiteTimeout(90_000), () => {
  test('shows one numbered page at a time, with the total and no folder panel', async () => {
    const files = many(20, (i) => makeContextFile(i));
    const { sent } = await openList({ files });

    await expect
      .element(page.getByTestId('documents-view-file-count'))
      .toHaveTextContent('20 files');
    expect(shownRowIds()).toEqual(files.slice(0, 15).map(rowId));
    expect(page.getByTestId('document-folder-view').elements()).toHaveLength(0);

    await userEvent.click(page.getByRole('button', { name: 'Page 2' }));

    await expect.poll(shownRowIds).toEqual(files.slice(15).map(rowId));
    expect(sent.fileLists.at(-1)?.searchParams.get('limit')).toBe('15');
  });

  test('a long list steps page by page, and a search in it opens any page', async () => {
    const files = many(170, (i) => makeContextFile(i));
    const { sent } = await openList({ files });

    await expect.element(page.getByText('Page 1 of 12')).toBeVisible();
    expect(
      page.getByRole('button', { name: 'Page 12' }).elements()
    ).toHaveLength(0);

    await userEvent.fill(
      page.getByTestId('search-input').getByRole('textbox'),
      'pw-document'
    );
    await userEvent.click(page.getByRole('button', { name: 'Page 12' }));

    await expect.poll(shownRowIds).toEqual(files.slice(165).map(rowId));
    expect(sent.searches.at(-1)?.searchParams.get('from')).toBe('165');
  });

  test('nothing on it is about domains, which access rules take care of', async () => {
    const file = makeContextFile(1, {
      domains: [{ id: 'finance', type: 'domain', name: 'Finance' }],
    });
    await openList({ files: [file] });

    await expect.poll(shownRowIds).toEqual([rowId(file)]);

    const list = page.getByTestId('context-center-documents-page');

    await expect.element(list.getByText('Owners')).toBeVisible();
    expect(list.getByText(/domain|finance/i).elements()).toHaveLength(0);
  });

  test('a folder in the URL filters the list and its breadcrumb clears it', async () => {
    const inReports = makeContextFile(1, {}, reports);
    const loose = makeContextFile(2);
    await openList(
      { files: [inReports, loose], folders: [reports] },
      `${LIST_URL}?folder=${reports.id}`
    );

    await expect.poll(shownRowIds).toEqual([rowId(inReports)]);
    await expect
      .element(header().getByRole('heading', { name: 'reports' }))
      .toBeVisible();

    await userEvent.click(header().getByRole('link', { name: 'Documents' }));

    await expect.poll(currentUrl).toBe(LIST_URL);
    await expect.poll(shownRowIds).toEqual([inReports, loose].map(rowId));
  });

  test('an empty folder says so and offers an upload into it', async () => {
    await openList(
      { files: [makeContextFile(1)], folders: [reports] },
      `${LIST_URL}?folder=${reports.id}`
    );

    await expect.element(emptyList()).toHaveTextContent('reports is empty');

    await userEvent.click(
      emptyList().getByRole('button', { name: 'Upload File' })
    );

    await expect.element(page.getByRole('dialog')).toBeVisible();
  });

  test('a link to a folder that is gone says so and leads to every document', async () => {
    const file = makeContextFile(1);
    await openList(
      { files: [file], folders: [] },
      `${LIST_URL}?folder=${reports.id}`
    );
    const missing = page.getByTestId('missing-folder');

    await expect
      .element(missing)
      .toHaveTextContent('Couldn’t open this folder');
    await expect.element(emptyList()).not.toBeInTheDocument();

    await userEvent.click(
      missing.getByRole('link', { name: 'View all documents' })
    );

    await expect.poll(shownRowIds).toEqual([rowId(file)]);
  });

  test('a folder that could not be loaded says so and loads when asked again', async () => {
    const inside = makeContextFile(1, {}, reports);
    let isBroken = true;
    await openList(
      { files: [inside], folders: [reports] },
      `${LIST_URL}?folder=${reports.id}`,
      () =>
        worker.use(
          http.get('/api/v1/contextCenter/drive/folders/:id', () =>
            isBroken
              ? HttpResponse.json({ code: 500 }, { status: 500 })
              : undefined
          )
        )
    );
    const reload = page.getByRole('button', { name: 'Reload' });

    await expect.element(reload, { timeout: scaled(30_000) }).toBeVisible();
    await expect
      .element(page.getByTestId('missing-folder'))
      .not.toBeInTheDocument();

    isBroken = false;
    await userEvent.click(reload);

    await expect.poll(shownRowIds).toEqual([rowId(inside)]);
  });

  test('a search the open folder hides offers to leave the folder', async () => {
    const inside = makeContextFile(1, { name: 'sales.txt' }, reports);
    const wanted = makeContextFile(2, { name: 'churn.txt' });
    await openList(
      { files: [inside, wanted], folders: [reports] },
      `${LIST_URL}?folder=${reports.id}`
    );
    await userEvent.fill(
      page.getByTestId('search-input').getByRole('textbox'),
      'churn'
    );

    await expect
      .element(emptyList())
      .toHaveTextContent('No documents match “churn”');

    await userEvent.click(
      emptyList().getByRole('button', { name: /Remove folder: reports/ })
    );

    await expect.poll(shownRowIds).toEqual([rowId(wanted)]);
    expect(currentUrl()).toBe(LIST_URL);
  });

  test('no documents at all offers an upload', async () => {
    await openList({ files: [] });

    await expect.element(emptyList()).toHaveTextContent('No documents yet');
    await expect
      .element(emptyList().getByRole('button', { name: 'Upload File' }))
      .toBeVisible();
  });

  test('a file uploaded from the menu shows in the list', async () => {
    const { sent } = await openList({ files: [makeContextFile(1)] });
    await userEvent.click(page.getByTestId('ask-sub-panel-upload-file'));
    await userEvent.upload(
      page.getByTestId('file-upload-input'),
      new File(['content'], 'from-menu.txt', { type: 'text/plain' })
    );
    await userEvent.click(page.getByRole('button', { name: 'Attach Files' }));

    await expect.poll(() => sent.uploads.length).toBe(1);
    await expect
      .element(
        page
          .getByTestId('context-center-documents-page')
          .getByText('from-menu.txt')
      )
      .toBeVisible();

    await networkIdle();
  });

  test('searching keeps the folder and matches by name', async () => {
    const wanted = makeContextFile(1, { name: 'churn.txt' }, reports);
    const elsewhere = makeContextFile(2, { name: 'churn-copy.txt' });
    const other = makeContextFile(3, { name: 'sales.txt' }, reports);
    await openList(
      { files: [wanted, elsewhere, other], folders: [reports] },
      `${LIST_URL}?folder=${reports.id}`
    );
    await userEvent.fill(
      page.getByTestId('search-input').getByRole('textbox'),
      'churn'
    );

    await expect.poll(shownRowIds).toEqual([rowId(wanted)]);
  });

  test('the eye opens a quick preview that steps through the list and opens the file', async () => {
    const [first, second] = many(2, (i) => makeContextFile(i));
    await openList({ files: [first, second] });
    await userEvent.click(documentRow(first).getByTestId('preview-btn'));

    await expect
      .element(preview().getByTestId('document-preview-content'))
      .toHaveTextContent(`content of ${first.id}`);
    await expect
      .element(preview().getByTestId('previous-document'))
      .toBeDisabled();

    await userEvent.click(preview().getByTestId('next-document'));

    await expect
      .element(preview().getByTestId('document-preview-content'))
      .toHaveTextContent(`content of ${second.id}`);
    await expect.element(preview().getByTestId('next-document')).toBeDisabled();
    expect(currentUrl()).toBe(LIST_URL);

    await userEvent.click(preview().getByTestId('open-document'));

    await expect.poll(currentUrl).toBe(`${LIST_URL}/${second.id}`);

    await networkIdle();
  });

  test('a file name opens the page of the file', async () => {
    const file = makeContextFile(1);
    await openList({ files: [file] });
    await userEvent.click(documentRow(file).getByTestId('document-name'));

    await expect.poll(currentUrl).toBe(`${LIST_URL}/${file.id}`);

    await networkIdle();
  });

  test('deleting a file takes it out of the list and the total', async () => {
    const [first, second] = many(2, (i) => makeContextFile(i));
    const { sent } = await openList({ files: [first, second] });
    await userEvent.click(documentRow(first).getByTestId('manage-button'));
    await userEvent.click(page.getByTestId('delete-btn'));
    await userEvent.click(page.getByTestId('confirm-button'));

    await expect.poll(shownRowIds).toEqual([rowId(second)]);
    await expect
      .element(page.getByTestId('documents-view-file-count'))
      .toHaveTextContent('1 files');
    expect(sent.deletes).toEqual([`${first.id}?hardDelete=false`]);
  });

  test('moving the selected files out of the open folder takes them out of the list', async () => {
    const [first, second, staying] = many(3, (i) =>
      makeContextFile(i, {}, reports)
    );
    const { sent } = await openList(
      { files: [first, second, staying], folders: [reports, policies] },
      `${LIST_URL}?folder=${reports.id}`
    );
    await userEvent.click(documentRow(first).getByTestId('document-checkbox'));
    await userEvent.click(documentRow(second).getByTestId('document-checkbox'));
    await userEvent.click(page.getByTestId('bulk-move-btn'));
    await userEvent.click(page.getByTestId(`move-to-folder-${policies.id}`));

    await expect.poll(shownRowIds).toEqual([rowId(staying)]);
    expect(sent.bulkMoves).toHaveLength(1);
    expect(sent.bulkMoves[0]).toMatchObject({
      folder: { id: policies.id },
      ids: [first.id, second.id],
    });
  });

  test('deleting the open folder returns to all documents', async () => {
    const { sent } = await openList(
      { files: [makeContextFile(1)], folders: [reports] },
      `${LIST_URL}?folder=${reports.id}`
    );
    await userEvent.click(page.getByTestId('delete-folder'));
    await userEvent.click(page.getByTestId('confirm-button'));

    await expect.poll(currentUrl).toBe(LIST_URL);
    expect(sent.folderDeletes).toEqual([reports.id]);

    await networkIdle();
  });

  test('a link that names a file in the list URL opens the page of the file', async () => {
    const file = makeContextFile(1);
    serveShellChrome();
    servePersona(ADMIN);
    serveDrive({ files: [file] });
    worker.use(
      http.get('/api/v1/users/:id', () => HttpResponse.json(ADMIN.user)),
      http.get('/api/v1/tags', () =>
        HttpResponse.json({ data: [], paging: { total: 0 } })
      ),
      http.get(`${FILES_API}/:id/download`, () => HttpResponse.text('content'))
    );
    await renderAiApp(`${LIST_URL}?document=${file.id}`, ADMIN.user);

    await expect
      .element(page.getByTestId('context-center-document-page'), {
        timeout: scaled(60_000),
      })
      .toBeVisible();
    expect(currentUrl()).toBe(`${LIST_URL}/${file.id}`);

    await networkIdle();
  });
});
