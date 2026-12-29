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
 * playwright/e2e/Features/ContextCenterDashboard.spec.ts: the Context Center
 * overview's pillar cards list the newest articles, documents and memories
 * and open each one, Recently Viewed lists the pages the user opened, Most
 * Cited ranks memories by citations, the folders card expands a folder into
 * its files, and the header uploads a file and creates a quick link. Each
 * test asserts what the page shows and the request it sent.
 */
import { RecentlyViewedData } from 'Models';
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { ContextMemoryStatus } from '../../../generated/entity/context/contextMemory';
import { ContextFile } from '../../../generated/entity/data/contextFile';
import { Folder } from '../../../generated/entity/data/folder';
import { usePersistentStorage } from '../../../hooks/currentUserStore/useCurrentUserStore';
import {
  CreateKnowledgePage,
  KnowledgePage,
  PageType,
} from '../../../interface/knowledge-center.interface';
import { queryClient } from '../../../queryClient';
import { serveShellChrome } from '../../../test/browser/app-mode/appMode';
import {
  AUTHOR,
  MEMORIES_API,
  memoryId,
  memoryOf,
  serveMemories,
  userRef,
} from '../../../test/browser/fixtures/contextMemories';
import { uid } from '../../../test/browser/fixtures/entities';
import { ADMIN } from '../../../test/browser/fixtures/personas';
import { serveSearch } from '../../../test/browser/fixtures/search';
import { EMPTY_LIST, worker } from '../../../test/browser/msw';
import { networkIdle } from '../../../test/browser/network';
import {
  currentUrl,
  renderAiApp,
  renderApp,
} from '../../../test/browser/renderWithApp';
import { scaled, suiteTimeout } from '../../../test/browser/timeouts';

const PAGES_API = '/api/v1/contextCenter/pages';
const FILES_API = '/api/v1/contextCenter/drive/files';
const HOUR_MS = 60 * 60 * 1000;

const article = (index: number, displayName: string): KnowledgePage => ({
  id: uid('c0c0b001', index),
  name: `pw_dashboard_article_${index}`,
  fullyQualifiedName: `pw_dashboard_article_${index}`,
  displayName,
  version: 0.1,
  updatedAt: Date.now() - index * HOUR_MS,
  updatedBy: 'admin',
  href: '',
  deleted: false,
  pageType: PageType.ARTICLE,
  page: { publicationDate: new Date(), relatedArticles: [] },
});

const file = (index: number, name: string): ContextFile => ({
  id: uid('c0c0f001', index),
  name,
  fullyQualifiedName: name,
  fileExtension: 'txt',
  updatedAt: Date.now() - index * HOUR_MS,
  updatedBy: 'admin',
});

const ARTICLE = article(1, 'CC Dashboard Article');
const DOCUMENT = file(1, 'cc-dashboard-doc.txt');
const CHILD_FILE = file(2, 'cc-dashboard-folder-file.txt');
const FOLDER: Folder = {
  id: uid('c0c0d001', 1),
  name: 'cc-dashboard-folder',
  fullyQualifiedName: 'cc-dashboard-folder',
  displayName: 'cc-dashboard-folder',
  childrenCount: 1,
};
const MEMORY = memoryOf('cc_memory_dashboard', userRef(ADMIN), memoryId(1), {
  title: 'CC Dashboard Memory',
});
const MOST_CITED = memoryOf('cc_memory_most_cited', AUTHOR, memoryId(2), {
  title: 'CC Most Cited Dashboard',
  outcomes: { appliedCount: 999_999, countedAt: Date.now() },
});
// Cited more than any other, but awaiting review: the server leaves it out of
// a listing that names no statuses.
const PENDING = memoryOf('cc_memory_pending_most_cited', AUTHOR, memoryId(3), {
  title: 'CC Pending Most Cited Dashboard',
  entityStatus: ContextMemoryStatus.Unprocessed,
  outcomes: { appliedCount: 2_000_000, countedAt: Date.now() },
});

const TOPIC_DOC = {
  id: uid('c0c0e001', 1),
  name: 'cc_dashboard_topic',
  displayName: 'CC Dashboard Topic',
  fullyQualifiedName: 'kafka.cc_dashboard_topic',
  entityType: 'topic',
};

/** The newest-first article list, and the quick links the page creates. */
const servePages = (pages: KnowledgePage[]) => {
  const lists: URLSearchParams[] = [];
  const creates: CreateKnowledgePage[] = [];
  worker.use(
    http.get('/api/v1/inlineReviews/page/openCounts', () =>
      HttpResponse.json([])
    ),
    http.get(PAGES_API, ({ request }) => {
      lists.push(new URL(request.url).searchParams);

      return HttpResponse.json({
        data: pages,
        paging: { total: pages.length },
      });
    }),
    http.post(PAGES_API, async ({ request }) => {
      const body = (await request.json()) as CreateKnowledgePage;
      creates.push(body);

      return HttpResponse.json(
        {
          ...article(900, body.displayName ?? ''),
          ...body,
          fullyQualifiedName: body.name,
        },
        { status: 201 }
      );
    })
  );

  return { lists, creates };
};

/** Root files, folders, a folder's files by `folderId`, and uploads. */
const serveDrive = (files: ContextFile[] = [DOCUMENT]) => {
  const childLists: URLSearchParams[] = [];
  const uploads: File[] = [];
  worker.use(
    http.get(FILES_API, ({ request }) => {
      const params = new URL(request.url).searchParams;
      const folderId = params.get('folderId');
      if (folderId) {
        childLists.push(params);
      }
      const data = folderId === FOLDER.id ? [CHILD_FILE] : files;

      return HttpResponse.json({ data, paging: { total: data.length } });
    }),
    http.get('/api/v1/contextCenter/drive/folders', () =>
      HttpResponse.json({ data: [FOLDER], paging: { total: 1 } })
    ),
    http.post(`${FILES_API}/upload`, async ({ request }) => {
      const uploaded = (await request.formData()).get('file') as File;
      uploads.push(uploaded);

      return HttpResponse.json(file(900, uploaded.name), { status: 201 });
    })
  );

  return { childLists, uploads };
};

const serveDashboard = ({
  pages = [ARTICLE],
  files = [DOCUMENT],
  memories = [MEMORY, MOST_CITED, PENDING],
} = {}) => {
  const memoryServer = serveMemories(ADMIN, { memories: [...memories] });
  const found = <T extends { id: string; name: string }>(
    entities: T[],
    match: (entity: T) => boolean
  ) => {
    const entity = entities.find(match);

    return entity
      ? HttpResponse.json(entity)
      : HttpResponse.json({ code: 404 }, { status: 404 });
  };
  // What the pages the dashboard links to read when they open.
  worker.use(
    http.get(`${MEMORIES_API}/name/:name`, ({ params }) =>
      found(memoryServer.memories, (memory) => memory.name === params.name)
    ),
    http.get(`${PAGES_API}/name/:fqn`, ({ params }) =>
      found(pages, (stored) => stored.fullyQualifiedName === params.fqn)
    ),
    http.get(`${MEMORIES_API}/extractedApproval`, () =>
      HttpResponse.json({ approved: 0, needsDecision: [] })
    ),
    http.get(`${FILES_API}/:id`, ({ params }) =>
      found([...files, CHILD_FILE], (driveFile) => driveFile.id === params.id)
    ),
    http.get(`${PAGES_API}/search/hierarchy`, () =>
      HttpResponse.json({
        data: [],
        paging: { total: 0, offset: 0, limit: 100 },
      })
    ),
    // The Articles list's filter options.
    http.get('/api/v1/search/aggregate', () =>
      HttpResponse.json({ aggregations: {} })
    ),
    http.get('/api/v1/tags', () => HttpResponse.json(EMPTY_LIST))
  );

  return { ...servePages(pages), ...serveDrive(files), memoryServer };
};

const openDashboard = async () => {
  await renderApp('/context-center/overview', ADMIN.user);

  await expect
    .element(page.getByTestId('article-detail-card'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();
};

const card = (testId: string) => page.getByTestId(testId);

const path = () => decodeURIComponent(currentUrl());

/**
 * The page the click led to loads its own data; let it finish so its requests
 * meet this test's handlers rather than racing the unmount.
 */
const arrivesAt = async (to: string, read = path) => {
  await expect.poll(read).toBe(to);

  await networkIdle();
};

describe('Context Center dashboard', suiteTimeout(90_000), () => {
  beforeEach(() => {
    queryClient.clear();
  });

  test('the Articles pillar lists the newest articles', async () => {
    const { lists } = serveDashboard();

    await openDashboard();

    await expect
      .element(card('article-detail-card').getByText(ARTICLE.displayName ?? ''))
      .toBeVisible();
    expect(
      lists.map((params) => [params.get('sortBy'), params.get('sortOrder')])
    ).toContainEqual(['updatedAt', 'desc']);
  });

  test('the Documents pillar lists recent files and opens one', async () => {
    serveDashboard();

    await openDashboard();
    await userEvent.click(
      card('document-detail-card').getByText(DOCUMENT.name)
    );

    await arrivesAt(`/context-center/documents?document=${DOCUMENT.id}`);
  });

  test('the Memories pillar lists recent memories and opens one', async () => {
    const { memoryServer } = serveDashboard();

    await openDashboard();
    const memories = card('memory-detail-card');

    await expect
      .element(memories.getByRole('button', { name: 'View All Memories' }))
      .toBeEnabled();
    await expect
      .poll(() =>
        memoryServer.lists.map((url) => url.searchParams.get('sortBy'))
      )
      .toContain('updatedAt');

    await userEvent.click(memories.getByText(MEMORY.title ?? ''));

    await arrivesAt(`/context-center/memories?memory=${MEMORY.name}`);
  });

  test('Recently Viewed lists an article the user opened and reopens it', async () => {
    serveDashboard();
    const viewed = {
      ...article(2, 'CC Recently Viewed'),
      timestamp: Date.now(),
    };
    usePersistentStorage.getState().setUserPreference(ADMIN.user.name, {
      recentlyViewedQuickLinks: [viewed] as unknown as RecentlyViewedData[],
    });

    await openDashboard();
    await userEvent.click(
      card('recently-viewed-card').getByText(viewed.displayName ?? '')
    );

    await arrivesAt(`/context-center/articles/${viewed.fullyQualifiedName}`);
  });

  test('Most Cited leads with the most applied approved memory', async () => {
    const { memoryServer } = serveDashboard();

    await openDashboard();
    const mostCited = card('most-cited-memories-card');

    await expect
      .element(mostCited.getByTestId('most-cited-count').first())
      .toHaveTextContent('Cited 999999 times');
    await expect
      .element(mostCited.getByText(PENDING.title ?? ''))
      .not.toBeInTheDocument();

    const citedRequest = memoryServer.lists.find(
      (url) => url.searchParams.get('sortBy') === 'appliedCount'
    );

    expect(citedRequest?.searchParams.get('sortOrder')).toBe('desc');
    expect(citedRequest?.searchParams.has('statuses')).toBe(false);

    await userEvent.click(mostCited.getByText(MOST_CITED.title ?? ''));

    await arrivesAt(`/context-center/memories?memory=${MOST_CITED.name}`);
  });

  test('the folders card expands a folder into its files and opens one', async () => {
    const { childLists } = serveDashboard();

    await openDashboard();
    const tree = card('dashboard-folders-card').getByRole('treegrid', {
      name: 'Folders',
    });
    const folderRow = tree.getByRole('row', { name: FOLDER.name });

    await expect.element(folderRow).toHaveTextContent('1');

    await userEvent.click(folderRow.getByRole('button', { name: 'Expand' }));

    const childRow = tree.getByRole('row', { name: CHILD_FILE.name });

    await expect.element(childRow).toBeVisible();
    expect(childLists.map((params) => params.get('folderId'))).toEqual([
      FOLDER.id,
    ]);

    await userEvent.click(
      childRow.getByRole('button', { name: CHILD_FILE.name })
    );

    await arrivesAt(`/context-center/documents?document=${CHILD_FILE.id}`);
  });

  test('Upload File uploads the picked file and lists it with the recent documents', async () => {
    const { uploads } = serveDashboard();
    const picked = new File(['dashboard upload fixture'], 'cc-upload.txt', {
      type: 'text/plain',
    });

    await openDashboard();
    await userEvent.click(page.getByRole('button', { name: 'Upload File' }));
    const modal = page.getByRole('dialog', { name: 'Upload Documents' });

    await expect.element(modal).toBeVisible();

    await userEvent.upload(page.getByTestId('file-upload-input'), picked);
    await userEvent.click(modal.getByRole('button', { name: 'Attach Files' }));

    await expect.element(modal).not.toBeInTheDocument();
    await expect
      .element(card('document-detail-card').getByText(picked.name))
      .toBeVisible();
    expect(uploads.map((uploaded) => uploaded.name)).toEqual([picked.name]);
  });

  test('Create > Quick Link posts the link and lists it with the recent articles', async () => {
    const { creates } = serveDashboard();
    serveSearch({ dataAsset: [TOPIC_DOC] });
    const displayName = 'CC Dashboard Quick Link';
    const url = 'https://docs.open-metadata.org';

    await openDashboard();
    await userEvent.click(page.getByTestId('create-knowledge-page-btn'));
    await userEvent.click(page.getByTestId('create-quick-link-btn'));
    const modal = page.getByRole('dialog');

    await expect
      .element(modal.getByRole('heading', { name: 'Add Quick Link' }))
      .toBeVisible();

    await userEvent.fill(
      modal.getByTestId('displayName').getByRole('textbox'),
      displayName
    );
    await userEvent.fill(modal.getByTestId('url').getByRole('textbox'), url);
    const assets = modal
      .getByTestId('related-entities-container')
      .getByRole('combobox');
    await userEvent.click(assets);
    await userEvent.type(assets, TOPIC_DOC.name);
    await userEvent.click(
      page.getByRole('option', { name: TOPIC_DOC.displayName })
    );
    await userEvent.keyboard('{Escape}');

    await expect.element(modal).toBeVisible();

    await userEvent.click(modal.getByRole('button', { name: 'Save' }));

    await expect.element(modal).not.toBeInTheDocument();
    await expect
      .element(card('article-detail-card').getByText(displayName))
      .toBeVisible();
    expect(creates).toHaveLength(1);
    expect(creates[0]).toMatchObject({
      displayName,
      page: { url },
      pageType: PageType.QUICK_LINK,
      relatedEntities: [
        expect.objectContaining({ id: TOPIC_DOC.id, type: 'topic' }),
      ],
    });
  });

  test.each([
    ['article-detail-card', 'View All Articles', '/context-center/articles'],
    ['document-detail-card', 'View All Documents', '/context-center/documents'],
    ['memory-detail-card', 'View All Memories', '/context-center/memories'],
  ])('the %s call to action opens its list page', async (testId, cta, to) => {
    serveDashboard();

    await openDashboard();
    await userEvent.click(card(testId).getByRole('button', { name: cta }));

    await arrivesAt(to, () => currentUrl().split('?')[0]);
  });
});

// AskCollateContextCenter.spec.ts (Collate) runs the same calls to action in
// the AI shell: each must land on its list page inside the shell.
describe('Context Center dashboard in AI mode', suiteTimeout(90_000), () => {
  beforeEach(() => {
    queryClient.clear();
  });

  test.each([
    [
      'article-detail-card',
      'View All Articles',
      '/context-center/articles',
      'context-center-articles-page',
    ],
    [
      'document-detail-card',
      'View All Documents',
      '/context-center/documents',
      'context-center-documents-page',
    ],
    [
      'memory-detail-card',
      'View All Memories',
      '/context-center/memories',
      'context-center-memories-page',
    ],
  ])(
    'the %s call to action opens its list page in the AI shell',
    async (testId, cta, to, destination) => {
      serveShellChrome();
      serveDashboard();
      // The AI sub-nav's bookmarks read the signed-in user.
      worker.use(
        http.get('/api/v1/users/:id', () => HttpResponse.json(ADMIN.user))
      );

      await renderAiApp('/context-center/overview', ADMIN.user);

      await expect
        .element(card(testId), { timeout: scaled(60_000) })
        .toBeVisible();

      await userEvent.click(card(testId).getByRole('button', { name: cta }));

      await arrivesAt(to, () => currentUrl().split('?')[0]);

      await expect
        .element(page.getByTestId(destination), { timeout: scaled(30_000) })
        .toBeVisible();
      await expect.element(page.getByTestId('ask-sidebar')).toBeVisible();
    }
  );
});
