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
 * The Context Center articles list, from
 * playwright/e2e/Features/ContextCenterArticles.spec.ts and
 * ContextCenterArticlesFilters.spec.ts: the header and Create menu, creating
 * and deleting an empty article, search with its empty state, quick-link
 * cards, Recently Viewed, infinite-scroll paging, the page tree's expand and
 * collapse, and the filter + sort toolbar's routing between the REST list and
 * the `page` search index. Real page; only the network is mocked.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { PAGE_SIZE_MEDIUM } from '../../../constants/constants';
import { KnowledgePage } from '../../../interface/knowledge-center.interface';
import { serveShellChrome } from '../../../test/browser/app-mode/appMode';
import '../../../test/browser/entity-matrix/entityMatrix';
import { many } from '../../../test/browser/fixtures/entities';
import {
  childOf,
  makeArticle,
  makeQuickLink,
  PagesServer,
  servePages,
} from '../../../test/browser/fixtures/knowledgePages';
import { ADMIN, servePersona } from '../../../test/browser/fixtures/personas';
import { EMPTY_LIST, worker } from '../../../test/browser/msw';
import { networkIdle } from '../../../test/browser/network';
import {
  currentUrl,
  renderAiApp,
  renderApp,
} from '../../../test/browser/renderWithApp';
import { scaled, suiteTimeout } from '../../../test/browser/timeouts';

const ARTICLES = [makeArticle(1), makeArticle(2)];
const QUICK_LINK_URL = 'https://docs.open-metadata.org/';
const DOMAIN_A = {
  id: '8e3f4a5b-0000-4000-8000-0000000000a1',
  type: 'domain',
  name: 'PW_Filter_Domain_A',
  displayName: 'PW Filter Domain A',
  fullyQualifiedName: 'PW_Filter_Domain_A',
};

const listing = () => page.getByTestId('knowledge-page-listing');
const cards = () => listing().getByCSS('.knowledge-card-col');
const card = (article: KnowledgePage) =>
  listing().getByTestId(`knowledge-card-${article.displayName}`);
const searchInput = () =>
  page
    .getByTestId('context-center-header')
    .getByRole('textbox', { name: 'Search Articles' });
const tree = () => page.getByTestId('knowledge-pages-hierarchy');
const node = (article: KnowledgePage) =>
  tree().getByTestId(`page-node-${article.displayName}`);
const path = () => decodeURIComponent(currentUrl().split('?')[0]);

const serve = (pages: KnowledgePage[] = ARTICLES) => {
  servePersona(ADMIN);
  // The bookmarks widget reads what the signed-in user follows.
  worker.use(
    http.get('/api/v1/users/:id', () => HttpResponse.json(ADMIN.user))
  );

  return servePages(pages);
};

const openArticles = async () => {
  const screen = await renderApp('/context-center/articles', ADMIN.user);

  await expect.element(listing(), { timeout: scaled(60_000) }).toBeVisible();

  return screen;
};

/** The page the click led to loads its own data; let it finish against this test's handlers. */
const arrivesAt = async (to: string | RegExp) => {
  await expect.poll(path).toMatch(to);

  await networkIdle();
};

const createArticle = async (server: PagesServer) => {
  await userEvent.click(page.getByTestId('create-knowledge-page-btn'));
  await userEvent.click(page.getByTestId('create-article-btn'));

  await expect.poll(() => server.creates.length).toBe(1);

  const created = server.creates[0];
  await arrivesAt(`/context-center/articles/${created.name}`);

  await expect
    .element(page.getByTestId('entity-header-display-name'))
    .toBeVisible();

  return created;
};

const domainFilter = (server: PagesServer) => {
  worker.use(
    http.get('/api/v1/search/aggregate', ({ request }) => {
      const field = new URL(request.url).searchParams.get('field') ?? '';
      // The Domains filter aggregates `domains.displayName.keyword`.
      const buckets = field.startsWith('domains')
        ? [{ key: DOMAIN_A.displayName, doc_count: 1 }]
        : [];

      return HttpResponse.json({
        hits: { total: { value: 0 }, hits: [] },
        aggregations: { [`sterms#${field}`]: { buckets } },
      });
    })
  );

  return async () => {
    const from = server.searches.length;
    await userEvent.click(page.getByTestId('search-dropdown-Domains'));
    await userEvent.click(
      page.getByRole('menuitemcheckbox', { name: DOMAIN_A.displayName })
    );
    await userEvent.click(page.getByTestId('update-btn'));

    await expect.poll(() => server.searches.length).toBeGreaterThan(from);

    return server.searches[server.searches.length - 1];
  };
};

const selectSort = async (label: string) => {
  await userEvent.click(page.getByTestId('articles-sort-button'));
  await userEvent.click(page.getByRole('menuitemradio', { name: label }));

  await expect
    .element(page.getByTestId('articles-sort-button'))
    .toHaveTextContent(label);
};

describe('Context Center articles list', suiteTimeout(120_000), () => {
  test('Article list basics and creation entrypoints', async () => {
    const server = serve();

    await openArticles();
    const header = page.getByTestId('context-center-header');

    await expect.element(header.getByTestId('breadcrumb')).toBeVisible();
    await expect
      .element(header.getByRole('heading'))
      .toHaveTextContent('Articles');

    await userEvent.click(page.getByTestId('create-knowledge-page-btn'));

    await expect.element(page.getByTestId('create-article-btn')).toBeVisible();
    await expect
      .element(page.getByTestId('create-quick-link-btn'))
      .toBeVisible();

    await userEvent.keyboard('{Escape}');
    const created = await createArticle(server);

    expect(created).toMatchObject({
      displayName: '',
      description: '',
      pageType: 'Article',
      owners: [{ id: ADMIN.user.id, type: 'user' }],
    });
  });

  test('Empty article can be deleted immediately without polluting the list', async () => {
    const server = serve();

    await openArticles();
    const created = await createArticle(server);

    await expect
      .element(page.getByTestId('entity-header-display-name'))
      .toHaveValue('');

    await userEvent.click(page.getByTestId('manage-button'));
    await userEvent.click(page.getByTestId('delete-btn'));
    await userEvent.click(page.getByTestId('confirm-button'));

    await arrivesAt(/^\/context-center\/articles$/);

    expect(server.deletes.map((url) => url.search)).toEqual([
      '?recursive=true&hardDelete=true',
    ]);

    await expect.element(card(ARTICLES[0])).toBeVisible();
    await expect
      .element(page.getByTestId('knowledge-card-Untitled'))
      .not.toBeInTheDocument();
    await expect
      .element(tree().getByText(created.name))
      .not.toBeInTheDocument();
  });

  test('Article listing search filters, clears, and shows empty state', async () => {
    const server = serve();

    await openArticles();
    await userEvent.fill(searchInput(), ARTICLES[1].displayName ?? '');

    await expect
      .poll(() => server.searches.at(-1)?.searchParams.get('q'))
      .toBe(ARTICLES[1].displayName);
    await expect.poll(() => cards().elements().length).toBe(1);
    await expect.element(card(ARTICLES[1])).toBeVisible();

    await userEvent.fill(searchInput(), 'zzznomatchzzz_playwright');

    await expect.element(page.getByText('No matching results')).toBeVisible();

    const lists = server.lists.length;
    await userEvent.clear(searchInput());

    await expect.element(searchInput()).toHaveValue('');
    await expect
      .element(page.getByText('No matching results'))
      .not.toBeInTheDocument();
    await expect.poll(() => cards().elements().length).toBe(ARTICLES.length);
    expect(server.lists.length).toBeGreaterThan(lists);
  });

  test('Quick link card opens the configured url in a new tab', async () => {
    const quickLink = makeQuickLink(1, QUICK_LINK_URL);
    serve([quickLink, ...ARTICLES]);

    await openArticles();
    const link = card(quickLink).getByTestId('knowledge-link');

    await expect.element(link).toHaveAttribute('href', QUICK_LINK_URL);
    await expect.element(link).toHaveAttribute('target', '_blank');
    await expect
      .element(card(ARTICLES[0]).getByTestId('knowledge-page-link'))
      .toHaveAttribute('target', '_self');
  });

  test('Recently viewed widget shows viewed articles', async () => {
    const viewed = makeArticle(1, { description: 'Recently viewed body' });
    serve([viewed, ARTICLES[1]]);

    await openArticles();
    const viewedCard = card(viewed);

    await expect
      .element(viewedCard.getByTestId('knowledge-card-title'))
      .toHaveTextContent(viewed.displayName ?? '');
    await expect
      .element(viewedCard.getByTestId('knowledge-card-description'))
      .toHaveTextContent('Recently viewed body');
    await expect.element(viewedCard.getByTestId('updated-at')).toBeVisible();

    const rightPanel = page.getByTestId('knowledge-center-right-panel');
    const recent = rightPanel.getByTestId(
      `recent-viewed-${viewed.displayName}`
    );

    await expect.element(recent).not.toBeInTheDocument();

    await userEvent.click(viewedCard.getByTestId('knowledge-page-link'));
    await arrivesAt(`/context-center/articles/${viewed.fullyQualifiedName}`);

    await expect
      .element(page.getByTestId('entity-header-display-name'))
      .toHaveValue(viewed.displayName ?? '');

    await userEvent.click(
      page.getByTestId('breadcrumb').getByRole('link', { name: 'Articles' })
    );
    await arrivesAt(/^\/context-center\/articles$/);

    await expect.element(rightPanel.getByText('Recently Viewed')).toBeVisible();
    await expect.element(recent).toBeVisible();

    await userEvent.click(recent);
    await arrivesAt(`/context-center/articles/${viewed.fullyQualifiedName}`);

    await expect
      .element(page.getByTestId('entity-header-display-name'))
      .toHaveValue(viewed.displayName ?? '');
  });

  test('Pagination works for article listing', async () => {
    const articles = many(PAGE_SIZE_MEDIUM + 5, (i) => makeArticle(i));
    const server = serve(articles);

    await openArticles();
    // The listing scrolls inside the page; give the page a viewport's height
    // so the sentinel below the first page starts out of view.
    const pageRoot = page.getByTestId('context-center-articles-page');
    (pageRoot.element().parentElement as HTMLElement).style.height = '100vh';

    await expect.poll(() => cards().elements().length).toBe(PAGE_SIZE_MEDIUM);

    page.getByTestId('observer-element').element().scrollIntoView();

    await expect.poll(() => cards().elements().length).toBe(articles.length);

    // Not the count (`limit=0`) or the quick-links-by-tag reads beside the list.
    const pageRequests = server.lists
      .filter(
        (url) =>
          url.searchParams.get('limit') !== '0' &&
          !url.searchParams.has('tagFQN')
      )
      .map((url) => url.searchParams.get('offset'));

    expect(pageRequests).toEqual(['0', String(PAGE_SIZE_MEDIUM)]);
  });

  test('Left hierarchy pagination and expand collapse actions work', async () => {
    const parent = makeArticle(1, { displayName: 'CC Hierarchy Parent' });
    const child = childOf(
      makeArticle(2, { displayName: 'CC Hierarchy Child' }),
      parent
    );
    const target = makeArticle(3);
    const server = serve([parent, child, target]);

    await openArticles();
    await userEvent.click(node(target));
    await arrivesAt(`/context-center/articles/${target.fullyQualifiedName}`);

    await expect
      .element(page.getByTestId('article-detail-header-skeleton'))
      .not.toBeInTheDocument();
    await expect
      .element(page.getByTestId('entity-header-display-name'))
      .toHaveValue(target.displayName ?? '');
    expect(server.reads.at(-1)?.pathname).toBe(
      `/api/v1/contextCenter/pages/name/${target.fullyQualifiedName}`
    );

    await userEvent.click(
      page.getByTestId('breadcrumb').getByRole('link', { name: 'Articles' })
    );
    await arrivesAt(/^\/context-center\/articles$/);

    await userEvent.click(
      page.getByRole('button', { name: `Expand ${parent.displayName}` })
    );

    await expect.element(node(child)).toBeVisible();
    expect(
      server.hierarchy.map((url) => url.searchParams.get('parent'))
    ).toContain(parent.fullyQualifiedName);

    await userEvent.click(
      page.getByRole('button', { name: `Collapse ${parent.displayName}` })
    );

    await expect.element(node(child)).not.toBeInTheDocument();

    await userEvent.click(page.getByRole('button', { name: 'Expand All' }));

    await expect
      .element(page.getByRole('button', { name: 'Collapse All' }))
      .toBeVisible();
    await expect.element(node(child)).toBeVisible();

    await userEvent.click(page.getByRole('button', { name: 'Collapse All' }));

    await expect.element(node(child)).not.toBeInTheDocument();
  });

  test('Expanding a multi-level hierarchy does not throw and renders no duplicate nodes', async () => {
    const grandparent = makeArticle(1, { displayName: 'CC Deep Grandparent' });
    const parent = childOf(
      makeArticle(2, { displayName: 'CC Deep Parent' }),
      grandparent
    );
    const child = childOf(
      makeArticle(3, { displayName: 'CC Deep Child' }),
      parent
    );
    serve([grandparent, parent, child]);
    const errors: string[] = [];
    const onError = (event: ErrorEvent) => errors.push(event.message);
    window.addEventListener('error', onError);

    try {
      await openArticles();
      const expand = (article: KnowledgePage) =>
        userEvent.click(
          tree()
            .getByRole('row', { name: article.displayName })
            .getByTestId('tree-expand-btn')
        );

      await expand(grandparent);

      await expect.element(node(parent)).toBeVisible();

      await expand(parent);

      await expect.element(node(child)).toBeVisible();

      await userEvent.click(page.getByRole('button', { name: 'Expand All' }));
      await userEvent.click(page.getByRole('button', { name: 'Collapse All' }));
      await userEvent.click(page.getByRole('button', { name: 'Expand All' }));

      await expect
        .element(page.getByRole('button', { name: 'Collapse All' }))
        .toBeVisible();
      await expect.element(node(child)).toBeVisible();

      for (const article of [grandparent, parent, child]) {
        expect(node(article).elements()).toHaveLength(1);
      }

      expect(errors).toEqual([]);
    } finally {
      window.removeEventListener('error', onError);
    }
  });

  describe('Filters & Sort', () => {
    test('renders the filter + sort toolbar', async () => {
      serve();

      await openArticles();
      const toolbar = page.getByTestId('articles-list-toolbar');

      for (const filter of ['Domains', 'Owners', 'Tag', 'Tier']) {
        await expect
          .element(toolbar.getByTestId(`search-dropdown-${filter}`))
          .toBeVisible();
      }

      await expect
        .element(page.getByTestId('articles-sort-button'))
        .toHaveTextContent('Recently updated');
      await expect
        .element(page.getByTestId('clear-articles-filters'))
        .not.toBeInTheDocument();
    });

    test('domain filter narrows the list and Clear resets it', async () => {
      const inDomain = makeArticle(1, { domains: [DOMAIN_A] });
      const server = serve([inDomain, makeArticle(2)]);
      const applyDomainFilter = domainFilter(server);

      await openArticles();
      const search = await applyDomainFilter();

      expect(search.searchParams.get('query_filter')).toContain(
        DOMAIN_A.displayName
      );
      await expect.poll(() => cards().elements().length).toBe(1);
      await expect.element(card(inDomain)).toBeVisible();

      const lists = server.lists.length;
      await userEvent.click(page.getByTestId('clear-articles-filters'));

      await expect.poll(() => cards().elements().length).toBe(2);
      await expect
        .element(page.getByTestId('clear-articles-filters'))
        .not.toBeInTheDocument();
      expect(server.lists.length).toBeGreaterThan(lists);
    });

    test('sort options route to the correct data path', async () => {
      const server = serve();

      await openArticles();

      const lists = server.lists.length;
      await selectSort('Alphabetical');

      await expect
        .poll(() =>
          server.lists.slice(lists).map((url) => url.searchParams.get('sortBy'))
        )
        .toContain('displayName');

      const routes = [
        ['Publication date', 'page.publicationDate'],
        ['Popularity', 'totalVotes'],
      ];
      for (const [label, sortField] of routes) {
        const from = server.searches.length;
        await selectSort(label);

        await expect
          .poll(() =>
            server.searches
              .slice(from)
              .map((url) => url.searchParams.get('sort_field'))
          )
          .toContain(sortField);
      }
    });

    test('filters stay applied and consistent across every sort', async () => {
      const inDomain = makeArticle(1, { domains: [DOMAIN_A] });
      const server = serve([inDomain, makeArticle(2)]);
      const applyDomainFilter = domainFilter(server);

      await openArticles();
      const filtered = await applyDomainFilter();
      const filter = filtered.searchParams.get('query_filter');

      for (const label of [
        'Alphabetical',
        'Publication date',
        'Popularity',
        'Recently updated',
      ]) {
        const lists = server.lists.length;
        const from = server.searches.length;
        await selectSort(label);

        await expect.poll(() => server.searches.length).toBeGreaterThan(from);

        expect(server.searches.at(-1)?.searchParams.get('query_filter')).toBe(
          filter
        );
        expect(server.lists.length).toBe(lists);
        await expect.poll(() => cards().elements().length).toBe(1);
        await expect
          .element(page.getByTestId('clear-articles-filters'))
          .toBeVisible();
      }
    });
  });
});

// AskCollateContextCenter.spec.ts (Collate) opens articles from the list in
// the AI shell and leaves through the breadcrumb; each step stays in the shell.
describe(
  'Context Center articles list in AI mode',
  suiteTimeout(120_000),
  () => {
    const article = ARTICLES[0];
    const detail = `/context-center/articles/${article.fullyQualifiedName}`;

    const serveAi = () => {
      serveShellChrome();
      const server = serve();
      // The sub-nav's counts, and the dashboard the breadcrumb leads to.
      worker.use(
        http.get('/api/v1/contextCenter/drive/files', () =>
          HttpResponse.json(EMPTY_LIST)
        ),
        http.get('/api/v1/contextCenter/drive/folders', () =>
          HttpResponse.json(EMPTY_LIST)
        )
      );

      return server;
    };

    const openAiArticles = async () => {
      await renderAiApp('/context-center/articles', ADMIN.user);

      await expect
        .element(listing(), { timeout: scaled(60_000) })
        .toBeVisible();
      await expect.element(page.getByTestId('ask-sidebar')).toBeVisible();
    };

    const opensDetail = async (server: PagesServer) => {
      await arrivesAt(detail);

      await expect
        .element(page.getByTestId('article-detail-header'))
        .toBeVisible();
      expect(
        server.reads.map((url) => decodeURIComponent(url.pathname))
      ).toContain(
        `/api/v1/contextCenter/pages/name/${article.fullyQualifiedName}`
      );
    };

    test('a page-tree node opens the article', async () => {
      const server = serveAi();

      await openAiArticles();
      await userEvent.click(node(article));

      await opensDetail(server);
    });

    test('an article card opens the article', async () => {
      const server = serveAi();

      await openAiArticles();
      await userEvent.click(card(article).getByTestId('knowledge-page-link'));

      await opensDetail(server);
    });

    test("the list's Context Center breadcrumb leads back to the dashboard", async () => {
      const server = serveAi();

      await openAiArticles();
      const lists = server.lists.length;
      await userEvent.click(
        page
          .getByTestId('context-center-header')
          .getByTestId('breadcrumb')
          .getByRole('link', { name: 'Context Center' })
      );

      await arrivesAt('/context-center/overview');

      await expect
        .element(page.getByTestId('context-center-dashboard-page'))
        .toBeVisible();
      await expect.element(page.getByTestId('ask-sidebar')).toBeVisible();
      // The dashboard loads its newest articles.
      await expect.poll(() => server.lists.length).toBeGreaterThan(lists);
    });
  }
);
