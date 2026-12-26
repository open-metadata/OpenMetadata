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
import { ToastProvider } from '@openmetadata/ui-core-components';
import { http, HttpResponse } from 'msw';
import { createElement, Fragment, ReactNode } from 'react';
import { expect } from 'vitest';
import { cleanup } from 'vitest-browser-react';
import { page } from 'vitest/browser';
import {
  ExtractionAvailability,
  Reason,
} from '../../../generated/api/context/extractionAvailability';
import {
  ContextFile,
  ProcessingStatus,
} from '../../../generated/entity/data/contextFile';
import { Folder } from '../../../generated/entity/data/folder';
import { User } from '../../../generated/entity/teams/user';
import { BulkOperationResult } from '../../../generated/type/bulkOperationResult';
// Registers the `getByCSS` locator.
import '../entity-matrix/entityMatrix';
import { EMPTY_LIST, worker } from '../msw';
import { networkIdle } from '../network';
import { currentUrl, renderApp } from '../renderWithApp';
import { scaled } from '../timeouts';
import { uid } from './entities';
import { cursorPage } from './paging';
import { ADMIN, Persona, servePersona } from './personas';
import { matchesQueryFilter } from './search';

export const DOCUMENTS_URL = '/context-center/documents';
export const FILES_API = '/api/v1/contextCenter/drive/files';
export const FOLDERS_API = '/api/v1/contextCenter/drive/folders';
export const EXTRACTION_AVAILABILITY_API =
  '/api/v1/contextCenter/memories/extractionAvailability';

export const EXTRACTION_OFF: ExtractionAvailability = {
  available: false,
  reason: Reason.ExtractionDisabled,
};

/** A folder named `name` throughout; its `childrenCount` is what the folder list computes from the files it holds. */
export const makeFolder = (i: number, overrides: Partial<Folder> = {}) => {
  const name = overrides.name ?? `pw-folder-${String(i).padStart(2, '0')}`;

  return {
    id: uid('f01de500', i),
    name,
    fullyQualifiedName: name,
    displayName: name,
    ...overrides,
  } satisfies Folder;
};

export const folderRef = (folder: Folder) => ({
  id: folder.id,
  name: folder.name,
  displayName: folder.displayName,
  fullyQualifiedName: folder.fullyQualifiedName,
  type: 'folder',
});

/** A processed text file named `name` throughout, newest first by index, in `folder` when one is given. */
export const makeContextFile = (
  i: number,
  overrides: Partial<ContextFile> = {},
  folder?: Folder
): ContextFile => {
  const name =
    overrides.name ?? `pw-document-${String(i).padStart(2, '0')}.txt`;

  return {
    id: uid('d0c0f11e', i),
    name,
    fullyQualifiedName: folder ? `${folder.fullyQualifiedName}.${name}` : name,
    displayName: name,
    fileExtension: 'txt',
    contentType: 'text/plain',
    fileSize: 2048,
    processingStatus: ProcessingStatus.Processed,
    updatedBy: 'admin',
    updatedAt: 1_778_756_959_299 - i * 60_000,
    version: 0.1,
    ...(folder ? { folder: folderRef(folder) } : {}),
    ...overrides,
  };
};

const bulkResult = (ids: string[]): BulkOperationResult => ({
  numberOfRowsPassed: ids.length,
  numberOfRowsFailed: 0,
  numberOfRowsProcessed: ids.length,
  successRequest: ids.map((request) => ({ request, status: 200 })),
});

const matchesText = (file: ContextFile, q: string | null) => {
  const term = (q ?? '').replaceAll('*', '').toLowerCase();

  return !term || file.name.toLowerCase().includes(term);
};

export interface ServeDriveOptions {
  files?: ContextFile[];
  folders?: Folder[];
  /** What the extraction availability read answers; tests may change it between reads. */
  availability?: ExtractionAvailability;
  /** Answers an upload with this status instead of storing it; return undefined to store it. */
  failUpload?: (fileName: string, folderFqn?: string) => number | undefined;
}

/**
 * The Documents page's drive: the file list (by `folderId`, cursor paged, `limit=0` for the
 * count, `include=deleted` for the archive), one file by id, the folder list with each folder's
 * live file count, folder create/delete, single and bulk move and delete, uploads (a name
 * already in the target folder answers 400, as the server does), the contextFile search with its
 * query filter, the folder match counts, the updaters' profiles and what the preview panel reads. `files` and `folders`
 * are live: every write changes what the next read returns. The arrays returned record what the
 * page sent.
 */
export const serveDrive = ({
  files = [],
  folders = [],
  availability = { available: true },
  failUpload = () => undefined,
}: ServeDriveOptions = {}) => {
  const archived: ContextFile[] = [];
  const sent = {
    fileLists: [] as URL[],
    archiveLists: [] as URL[],
    folderLists: [] as URL[],
    searches: [] as URL[],
    folderCreates: [] as unknown[],
    folderDeletes: [] as string[],
    deletes: [] as string[],
    moves: [] as { id: string; body: unknown }[],
    bulkMoves: [] as { ids: string[]; folder: { id: string } }[],
    bulkDeletes: [] as { ids: string[]; hardDelete: boolean }[],
    uploads: [] as { name: string; folder?: string; status: number }[],
    extracts: [] as string[],
    availabilityReads: 0,
  };
  const folderOf = (id?: string) => folders.find((folder) => folder.id === id);
  const subfoldersOf = (id: string) =>
    folders.filter((folder) => folder.parent?.id === id);
  const withCount = (folder: Folder): Folder => ({
    ...folder,
    children: subfoldersOf(folder.id).map(folderRef),
    childrenCount: files.filter((file) => file.folder?.id === folder.id).length,
  });
  /** One level of the folder tree, or every folder when neither parameter is sent. */
  const folderLevel = (params: URLSearchParams) => {
    const parentId = params.get('parentId');
    const isTopLevelOnly = params.get('root') === 'true';

    return parentId
      ? subfoldersOf(parentId)
      : folders.filter((folder) => !isTopLevelOnly || !folder.parent);
  };
  const moveTo = (file: ContextFile, folderId?: string) => {
    const target = folderOf(folderId);
    file.folder = target ? folderRef(target) : undefined;
  };
  const archive = (ids: string[]) =>
    ids.forEach((id) => {
      const index = files.findIndex((file) => file.id === id);
      if (index >= 0) {
        archived.unshift({ ...files[index], deleted: true });
        files.splice(index, 1);
      }
    });

  worker.use(
    http.get(FILES_API, ({ request }) => {
      const url = new URL(request.url);
      const params = url.searchParams;
      if (params.get('include') === 'deleted') {
        const updatedBy = params.get('updatedBy');
        sent.archiveLists.push(url);

        return HttpResponse.json(
          cursorPage(
            archived.filter(
              (file) => !updatedBy || file.updatedBy === updatedBy
            ),
            url
          )
        );
      }
      if (params.get('limit') !== '0') {
        sent.fileLists.push(url);
      }
      const folderId = params.get('folderId');

      return HttpResponse.json(
        cursorPage(
          files.filter((file) => !folderId || file.folder?.id === folderId),
          url
        )
      );
    }),
    http.get(`${FILES_API}/:id`, ({ params }) => {
      const file = files.find(({ id }) => id === params.id);

      return file
        ? HttpResponse.json(file)
        : HttpResponse.json({ code: 404 }, { status: 404 });
    }),
    http.delete(`${FILES_API}/:id`, ({ params, request }) => {
      sent.deletes.push(`${params.id}${new URL(request.url).search}`);
      archive([String(params.id)]);

      return HttpResponse.json({});
    }),
    http.put(`${FILES_API}/restore`, async ({ request }) => {
      const { id } = (await request.json()) as { id: string };
      const index = archived.findIndex((file) => file.id === id);
      const [restored] = archived.splice(index, 1);
      files.unshift({ ...restored, deleted: false });

      return HttpResponse.json(files[0]);
    }),
    // Before `:id/move`, which would read `bulk` as an id.
    http.put(`${FILES_API}/bulk/move`, async ({ request }) => {
      const body = (await request.json()) as {
        ids: string[];
        folder: { id: string };
      };
      sent.bulkMoves.push(body);
      files
        .filter((file) => body.ids.includes(file.id))
        .forEach((file) => moveTo(file, body.folder.id));

      return HttpResponse.json(bulkResult(body.ids));
    }),
    http.put(`${FILES_API}/:id/move`, async ({ params, request }) => {
      const body = (await request.json()) as { folder?: { id: string } };
      sent.moves.push({ id: String(params.id), body });
      const file = files.find(({ id }) => id === params.id);
      if (file) {
        moveTo(file, body.folder?.id);
      }

      return HttpResponse.json({});
    }),
    http.post(`${FILES_API}/bulk/delete`, async ({ request }) => {
      const body = (await request.json()) as {
        ids: string[];
        hardDelete: boolean;
      };
      sent.bulkDeletes.push(body);
      archive(body.ids);

      return HttpResponse.json(bulkResult(body.ids));
    }),
    http.post(`${FILES_API}/upload`, async ({ request }) => {
      const form = await request.formData();
      const picked = form.get('file') as File;
      const folderFqn = (form.get('folder') as string | null) ?? undefined;
      const folder = folders.find(
        ({ fullyQualifiedName }) => fullyQualifiedName === folderFqn
      );
      const isDuplicate = files.some(
        (file) => file.name === picked.name && file.folder?.id === folder?.id
      );
      const status =
        failUpload(picked.name, folderFqn) ?? (isDuplicate ? 400 : 201);
      sent.uploads.push({ name: picked.name, folder: folderFqn, status });
      if (status !== 201) {
        return HttpResponse.json(
          { code: status, message: `Upload of ${picked.name} failed` },
          { status }
        );
      }
      const uploaded = makeContextFile(
        900 + sent.uploads.length,
        { name: picked.name, displayName: picked.name, fileSize: picked.size },
        folder
      );
      files.unshift(uploaded);

      return HttpResponse.json(uploaded, { status });
    }),
    http.post(`${FILES_API}/:id/extract`, ({ params }) => {
      sent.extracts.push(String(params.id));

      return HttpResponse.json(
        {
          code: 409,
          message: 'Memory extraction is unavailable: ExtractionDisabled',
        },
        { status: 409 }
      );
    }),
    http.get(FOLDERS_API, ({ request }) => {
      const url = new URL(request.url);
      sent.folderLists.push(url);

      return HttpResponse.json(
        cursorPage(folderLevel(url.searchParams).map(withCount), url)
      );
    }),
    http.get(`${FOLDERS_API}/:id`, ({ params }) => {
      const folder = folderOf(String(params.id));

      return folder
        ? HttpResponse.json(withCount(folder))
        : HttpResponse.json({ code: 404 }, { status: 404 });
    }),
    http.post(FOLDERS_API, async ({ request }) => {
      const body = (await request.json()) as { name: string };
      sent.folderCreates.push(body);
      const created = makeFolder(500 + sent.folderCreates.length, {
        name: body.name,
        displayName: body.name,
        fullyQualifiedName: body.name,
      });
      folders.unshift(created);

      return HttpResponse.json(created, { status: 201 });
    }),
    http.delete(`${FOLDERS_API}/:id`, ({ params }) => {
      sent.folderDeletes.push(String(params.id));
      const index = folders.findIndex(({ id }) => id === params.id);
      folders.splice(index, 1);

      return HttpResponse.json({});
    }),
    http.get('/api/v1/search/query', ({ request }) => {
      const url = new URL(request.url);
      if (url.searchParams.get('index') !== 'contextFile') {
        return undefined;
      }
      sent.searches.push(url);
      const params = url.searchParams;
      const from = Number(params.get('from') ?? 0);
      const size = Number(params.get('size') ?? 10);
      const hits = files
        .filter((file) => matchesText(file, params.get('q')))
        .filter((file) => matchesQueryFilter(file, params.get('query_filter')));

      return HttpResponse.json({
        hits: {
          total: { value: hits.length, relation: 'eq' },
          hits: hits.slice(from, from + size).map((file) => ({
            _index: 'contextFile',
            _id: file.id,
            _source: file,
          })),
        },
        aggregations: {},
      });
    }),
    // The folder tree's match counts while a search is active.
    http.post('/api/v1/search/aggregate', async ({ request }) => {
      const body = (await request.json()) as {
        index?: string;
        fieldName?: string;
        queryText?: string;
      };
      const hits =
        body.index === 'contextFile' && body.fieldName === 'folder.id'
          ? files.filter((file) => matchesText(file, body.queryText ?? null))
          : [];
      const counts = new Map<string, number>();
      hits.forEach(
        ({ folder }) =>
          folder && counts.set(folder.id, (counts.get(folder.id) ?? 0) + 1)
      );

      return HttpResponse.json({
        hits: { total: { value: hits.length }, hits: [] },
        aggregations: {
          'sterms#folder.id': {
            buckets: [...counts].map(([key, doc_count]) => ({
              key,
              doc_count,
            })),
          },
        },
      });
    }),
    http.get(EXTRACTION_AVAILABILITY_API, () => {
      sent.availabilityReads += 1;

      return HttpResponse.json(availability);
    }),
    // Each row's "updated by" chip reads the user's profile.
    http.get('/api/v1/users/name/:name', ({ params }) => {
      const name = String(params.name);
      const profile: User = {
        id: uid('05e40000', 1),
        name,
        fullyQualifiedName: name,
        email: `${name}@open-metadata.org`,
      };

      return HttpResponse.json(profile);
    }),
    // The preview panel's extracted memories: none.
    http.get('/api/v1/contextCenter/memories', () =>
      HttpResponse.json(EMPTY_LIST)
    ),
    http.get('/api/v1/contextCenter/memories/extractedApproval', () =>
      HttpResponse.json({ approved: 0, needsDecision: [] })
    )
  );

  return { files, folders, archived, sent };
};

export const documentRow = (file: ContextFile) =>
  page.getByTestId('documents-view').getByTestId(`document-row-${file.id}`);

/** The test ids of the rows the documents list shows, in order. */
export const shownRowIds = () =>
  page
    .getByTestId('documents-view')
    .getByCSS('[data-testid^="document-row-"]')
    .elements()
    .map((element) => element.getAttribute('data-testid'))
    .filter((testId) => testId !== 'document-row-skeleton');

// The app's toast host (AppContainer) is outside the router renderApp mounts.
const withToasts = {
  wrap: (app: ReactNode) =>
    createElement(Fragment, null, createElement(ToastProvider), app),
};

/** Serves the drive and the persona, then opens `url` once the list has loaded. */
export const openDocuments = async (
  drive: ServeDriveOptions = {},
  url = DOCUMENTS_URL,
  persona: Persona = ADMIN
) => {
  servePersona(persona);
  const server = serveDrive(drive);
  await renderApp(url, persona.user, withToasts);

  await expect
    .element(page.getByTestId('documents-view-file-count'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  return server;
};

/** Mounts the app again at `url` on the same drive, as opening a link in a new tab does. */
export const reopenAt = async (url: string, persona: Persona = ADMIN) => {
  await networkIdle();
  await cleanup();
  servePersona(persona);
  await renderApp(url, persona.user, withToasts);
};

/** Waits for the page to stay at `url` and for its requests to finish, after a dialog closes. */
export const settledAt = async (url = DOCUMENTS_URL) => {
  await expect.poll(currentUrl).toBe(url);
  await networkIdle();
};
