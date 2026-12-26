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
 * The Articles table in AI mode: numbered pages, sorting, the folder picked in
 * the menu, the filters, and what changing articles leaves in the list.
 * Real page; only the network is mocked.
 */
import { ToastProvider } from '@openmetadata/ui-core-components';
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { OpenReviewCount } from '../../../generated/api/feed/openReviewCount';
import { EntityStatus } from '../../../generated/entity/data/page';
import {
  KnowledgePage,
  PageType,
} from '../../../interface/knowledge-center.interface';
import { serveShellChrome } from '../../../test/browser/app-mode/appMode';
import { serveNoContentDrafts } from '../../../test/browser/fixtures/contentDrafts';
import { DOMAINS, serveDomains } from '../../../test/browser/fixtures/domains';
import { many } from '../../../test/browser/fixtures/entities';
import {
  makeArticle,
  makeFolderPage,
  makeQuickLink,
  PAGES_API,
  servePages,
} from '../../../test/browser/fixtures/knowledgePages';
import {
  ADMIN,
  DATA_CONSUMER,
  Persona,
  servePersona,
} from '../../../test/browser/fixtures/personas';
import { EMPTY_LIST, worker } from '../../../test/browser/msw';
import { networkIdle } from '../../../test/browser/network';
import { currentUrl, renderAiApp } from '../../../test/browser/renderWithApp';
import { scaled, suiteTimeout } from '../../../test/browser/timeouts';

const LIST_URL = '/context-center/articles';

const policies = makeFolderPage(1, { displayName: 'Policies' });
const asParent = (parent: KnowledgePage) => ({
  id: parent.id,
  type: 'page',
  displayName: parent.displayName,
  fullyQualifiedName: parent.fullyQualifiedName,
});
const makeInside = (
  parent: KnowledgePage,
  index: number,
  overrides: Partial<KnowledgePage> = {}
) =>
  makeArticle(index, {
    fullyQualifiedName: `${parent.fullyQualifiedName}.pw_article_${index}`,
    parent: asParent(parent),
    ...overrides,
  });

const listing = () => page.getByTestId('knowledge-page-listing');
const header = () => page.getByTestId('articles-list-header');
const row = (article: KnowledgePage) =>
  listing().getByTestId(`article-row-${article.id}`);
const pick = (article: KnowledgePage) =>
  userEvent.click(row(article).getByTestId('article-checkbox'));
const shownTitles = () =>
  listing()
    .getByTestId('article-name')
    .elements()
    .map((title) => title.textContent);
const emptyList = () => page.getByTestId('empty-list');
const path = () => decodeURIComponent(currentUrl());

const openList = async (
  pages: KnowledgePage[],
  {
    url = LIST_URL,
    persona = ADMIN,
    reviewCounts = [],
    serveMore,
  }: {
    url?: string;
    persona?: Persona;
    reviewCounts?: OpenReviewCount[];
    /** Wins over the usual answers. */
    serveMore?: () => void;
  } = {}
) => {
  serveShellChrome();
  servePersona(persona);
  const server = servePages(pages);
  serveNoContentDrafts();
  worker.use(
    http.get('/api/v1/users/:id', () => HttpResponse.json(persona.user)),
    http.get('/api/v1/inlineReviews/page/openCounts', () =>
      HttpResponse.json(reviewCounts)
    ),
    http.get('/api/v1/contextCenter/drive/files', () =>
      HttpResponse.json(EMPTY_LIST)
    ),
    http.get('/api/v1/contextCenter/drive/folders', () =>
      HttpResponse.json(EMPTY_LIST)
    )
  );
  serveMore?.();
  await renderAiApp(url, persona.user, {
    wrap: (app) => (
      <>
        <ToastProvider />
        {app}
      </>
    ),
  });

  await expect
    .element(page.getByTestId('context-center-articles-page'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  await networkIdle();

  return server;
};

const pickFilter = async (label: string, option: RegExp) => {
  await userEvent.click(page.getByTestId(`search-dropdown-${label}`));
  await userEvent.click(page.getByRole('menuitemcheckbox', { name: option }));
  await userEvent.click(page.getByTestId('update-btn'));
};

describe(
  'Context Center articles list in AI mode',
  suiteTimeout(120_000),
  () => {
    test('shows one numbered page at a time, without folders among the articles', async () => {
      const articles = many(30, (i) => makeArticle(i));
      const server = await openList([policies, ...articles]);

      await expect
        .poll(shownTitles)
        .toEqual(articles.slice(0, 25).map(({ displayName }) => displayName));
      await expect
        .element(page.getByTestId('articles-pager'))
        .toHaveTextContent('1 to 25 of 30');

      await userEvent.click(page.getByRole('button', { name: 'Page 2' }));

      await expect
        .poll(shownTitles)
        .toEqual(articles.slice(25).map(({ displayName }) => displayName));
      expect(server.lists.at(-1)?.searchParams.get('offset')).toBe('25');
    });

    test('a column sorts the list, and turns the order around when picked again', async () => {
      const [b, c, a] = ['Bureau', 'Credit', 'Audit'].map(
        (displayName, index) => makeArticle(index + 1, { displayName })
      );
      await openList([b, c, a]);
      const nameHeader = page.getByRole('columnheader', { name: 'Name' });

      await userEvent.click(nameHeader.getByRole('button'));

      await expect.poll(shownTitles).toEqual(['Audit', 'Bureau', 'Credit']);
      await expect
        .element(nameHeader)
        .toHaveAttribute('aria-sort', 'ascending');

      await userEvent.click(nameHeader.getByRole('button'));

      await expect.poll(shownTitles).toEqual(['Credit', 'Bureau', 'Audit']);
      await expect
        .element(nameHeader)
        .toHaveAttribute('aria-sort', 'descending');
    });

    test('a row says how many comments wait for an answer', async () => {
      const [busy, quiet] = many(2, (i) => makeArticle(i));
      await openList([busy, quiet], {
        reviewCounts: [{ entityId: busy.id, count: 3 }],
      });

      await expect
        .element(row(busy).getByText('Comments 3'))
        .toBeInTheDocument();
      expect(
        row(quiet).getByTestId('open-review-count').elements()
      ).toHaveLength(0);
    });

    test('a row counts again when the list is returned to', async () => {
      const busy = makeArticle(1);
      const reviewCounts = [{ entityId: busy.id, count: 3 }];
      await openList([busy], { reviewCounts });

      await expect
        .element(row(busy).getByText('Comments 3'))
        .toBeInTheDocument();

      await userEvent.click(page.getByTestId('ask-sub-panel-item-documents'));

      await expect.poll(currentUrl).toBe('/context-center/documents');

      reviewCounts[0].count = 2;
      await userEvent.click(page.getByTestId('ask-sub-panel-item-articles'));

      await expect
        .element(row(busy).getByText('Comments 2'))
        .toBeInTheDocument();
    });

    test('a row names every folder above the article, the article it is under, and its status', async () => {
      const country = makeInside(policies, 2, {
        ...makeFolderPage(2, { displayName: 'Country' }),
        fullyQualifiedName: `${policies.fullyQualifiedName}.pw_folder_2`,
        parent: asParent(policies),
      });
      const guide = makeInside(country, 3, {
        entityStatus: EntityStatus.InReview,
      });
      const chapter = makeInside(guide, 4);
      await openList([policies, country, guide, chapter]);

      await expect
        .element(row(chapter).getByTestId('folder-name'))
        .toHaveTextContent('Policies / Country');
      await expect
        .element(row(chapter).getByText('in PW Article 3'))
        .toBeVisible();
      await expect
        .element(row(guide).getByTestId('article-status'))
        .toHaveTextContent('In Review');
    });

    describe('Selected articles', () => {
      test('move into the folder that is picked, and leave the one that is shown', async () => {
        const archive = makeFolderPage(2, { displayName: 'Old policies' });
        const [first, second, third] = [1, 2, 3].map((i) =>
          makeInside(policies, i)
        );
        const server = await openList(
          [policies, archive, first, second, third],
          { url: `${LIST_URL}?folder=${policies.fullyQualifiedName}` }
        );
        await pick(first);
        await pick(second);
        await userEvent.click(page.getByTestId('bulk-move-articles'));
        await userEvent.click(
          page.getByRole('menuitem', { name: archive.displayName })
        );

        await expect.poll(shownTitles).toEqual([third.displayName]);
        expect(
          [first, second].map(({ id }) => server.current(id)?.parent?.id)
        ).toEqual([archive.id, archive.id]);
      });

      test('all go into the domain that is picked', async () => {
        const articles = many(2, (i) => makeArticle(i));
        const server = await openList(articles);
        serveDomains();
        await userEvent.click(page.getByTestId('select-all-articles'));
        await userEvent.click(page.getByTestId('bulk-move-articles'));
        await userEvent.click(
          page.getByRole('menuitem', { name: 'Set domain' })
        );
        await userEvent.click(
          page.getByTestId('set-domain-modal').getByRole('combobox')
        );
        await userEvent.click(page.getByText(DOMAINS[1].displayName ?? ''));
        await userEvent.click(page.getByTestId('set-domain-confirm'));

        await expect
          .poll(() =>
            articles.map(({ id }) => server.current(id)?.domains?.[0]?.id)
          )
          .toEqual([DOMAINS[1].id, DOMAINS[1].id]);
      });

      test('can be tagged but not moved or archived by a Data Consumer', async () => {
        const article = makeArticle(1);
        await openList([article], { persona: DATA_CONSUMER });
        await pick(article);

        // Everything is disabled until permissions are read, so what is allowed comes first.
        await expect
          .element(page.getByTestId('bulk-tag-articles'))
          .toBeEnabled();
        await expect
          .element(page.getByTestId('bulk-move-articles'))
          .toBeDisabled();
        await expect
          .element(page.getByTestId('bulk-archive-articles'))
          .toBeDisabled();
      });
    });

    test('archived articles leave with their sub-articles, and Undo brings them back', async () => {
      const guide = makeArticle(1);
      const chapter = makeInside(guide, 2);
      const other = makeArticle(3);
      const server = await openList([guide, chapter, other]);
      await pick(guide);
      await pick(chapter);
      await userEvent.click(page.getByTestId('bulk-archive-articles'));

      await expect.poll(shownTitles).toEqual([other.displayName]);
      // The guide takes its chapter along, so only the guide is asked for.
      expect(
        server.deletes.map(({ pathname, searchParams }) => [
          pathname.split('/').at(-1),
          searchParams.get('hardDelete'),
        ])
      ).toEqual([[guide.id, 'false']]);

      await userEvent.click(page.getByTestId('undo-archive'));

      await expect.poll(shownTitles).toContain(guide.displayName);
    });

    test('archiving the last page with its sub-articles goes back a page', async () => {
      const articles = many(25, (i) => makeArticle(i));
      const guide = makeArticle(26);
      const chapter = makeInside(guide, 27);
      await openList([...articles, guide, chapter]);
      await userEvent.click(page.getByRole('button', { name: 'Page 2' }));
      await pick(guide);
      await userEvent.click(page.getByTestId('bulk-archive-articles'));

      await expect
        .poll(shownTitles)
        .toEqual(articles.map(({ displayName }) => displayName));
    });

    test('views narrow the list to what waits for review, is owned or is followed', async () => {
      const me = { id: ADMIN.user.id, type: 'user' };
      await openList([
        makeArticle(1, { entityStatus: EntityStatus.InReview }),
        makeArticle(2, { owners: [me] }),
        makeArticle(3, { followers: [me] }),
      ]);
      const view = (name: string) =>
        userEvent.click(
          page.getByTestId('articles-views').getByRole('button', { name })
        );

      await view('Needs review');

      await expect.poll(shownTitles).toEqual(['PW Article 1']);

      await view('Mine');

      await expect.poll(shownTitles).toEqual(['PW Article 2']);

      await view('Following');

      await expect.poll(shownTitles).toEqual(['PW Article 3']);
    });

    test('a folder in the URL lists everything inside it and its breadcrumb clears it', async () => {
      const inside = makeInside(policies, 1);
      const nested = makeInside(inside, 2);
      const loose = makeArticle(3);
      await openList([policies, inside, nested, loose], {
        url: `${LIST_URL}?folder=${policies.fullyQualifiedName}`,
      });

      await expect.poll(shownTitles).toEqual(['PW Article 1', 'PW Article 2']);
      await expect
        .element(header().getByRole('heading', { name: 'Policies' }))
        .toBeVisible();

      await userEvent.click(header().getByRole('link', { name: 'Articles' }));

      await expect.poll(currentUrl).toBe(LIST_URL);
      await expect
        .poll(shownTitles)
        .toEqual(['PW Article 1', 'PW Article 2', 'PW Article 3']);
    });

    test('a folder leads to the folders inside it', async () => {
      const country = makeFolderPage(2, {
        displayName: 'Country',
        fullyQualifiedName: `${policies.fullyQualifiedName}.pw_folder_2`,
        parent: asParent(policies),
      });
      await openList(
        [policies, country, makeInside(policies, 1), makeInside(country, 2)],
        { url: `${LIST_URL}?folder=${policies.fullyQualifiedName}` }
      );
      await userEvent.click(
        page.getByTestId('subfolders').getByRole('link', { name: /Country/ })
      );

      await expect.poll(shownTitles).toEqual(['PW Article 2']);
      await expect
        .element(header().getByRole('link', { name: 'Policies' }))
        .toBeVisible();
    });

    test('filters by status within the open folder, where published text counts as approved', async () => {
      const published = makeInside(policies, 1, {
        entityStatus: EntityStatus.Unprocessed,
      });
      const unpublished = makeInside(policies, 2, {
        description: '',
        entityStatus: EntityStatus.Unprocessed,
      });
      const outside = makeArticle(3, { entityStatus: EntityStatus.Approved });
      await openList([policies, published, unpublished, outside], {
        url: `${LIST_URL}?folder=${policies.fullyQualifiedName}`,
      });
      await pickFilter('Status', /approved/i);

      await expect.poll(shownTitles).toEqual(['PW Article 1']);
      await expect
        .element(row(published).getByTestId('article-status'))
        .toHaveTextContent('Approved');
    });

    test('a search without results says so and can be cleared', async () => {
      await openList([makeArticle(1)]);
      await userEvent.fill(page.getByTestId('articles-search'), 'nowhere');

      await expect
        .element(emptyList())
        .toHaveTextContent(
          'No articles match “nowhere”Check the spelling or try fewer words.'
        );

      await userEvent.click(
        emptyList().getByRole('button', { name: 'Clear search' })
      );

      await expect.poll(shownTitles).toEqual(['PW Article 1']);
      await expect.element(page.getByTestId('articles-search')).toHaveValue('');
    });

    test('a search without results goes on in the search window', async () => {
      await openList([makeArticle(1)]);
      await userEvent.fill(page.getByTestId('articles-search'), 'nowhere');
      await userEvent.click(
        emptyList().getByRole('button', { name: 'Search everything' })
      );

      await expect
        .element(page.getByTestId('global-search-modal').getByRole('combobox'))
        .toHaveValue('nowhere');

      await networkIdle();
    });

    test('a search that a filter and the folder hide offers to remove either, with what would show', async () => {
      const inside = makeInside(policies, 1, {
        displayName: 'Masking rules',
        entityStatus: EntityStatus.Approved,
      });
      const outside = many(2, (i) =>
        makeArticle(i + 1, {
          displayName: `Masking guide ${i}`,
          entityStatus: EntityStatus.Draft,
        })
      );
      await openList([policies, inside, ...outside], {
        url: `${LIST_URL}?folder=${policies.fullyQualifiedName}`,
      });
      await pickFilter('Status', /draft/i);
      await userEvent.fill(page.getByTestId('articles-search'), 'masking');

      await expect
        .element(emptyList())
        .toHaveTextContent('Your filters may be hiding what you need.');
      await expect
        .element(
          emptyList().getByRole('button', { name: 'Remove folder: Policies' })
        )
        .toHaveTextContent('2 articles');

      await userEvent.click(
        emptyList().getByRole('button', { name: 'Remove status: Draft' })
      );

      await expect.poll(shownTitles).toEqual(['Masking rules']);
    });

    test('a view with nothing in it leads back to all articles', async () => {
      await openList([makeArticle(1, { entityStatus: EntityStatus.Approved })]);
      await userEvent.click(page.getByRole('button', { name: 'Needs review' }));

      await expect
        .element(emptyList())
        .toHaveTextContent('Nothing needs review');

      await userEvent.click(
        emptyList().getByRole('button', { name: 'View all articles' })
      );

      await expect.poll(shownTitles).toEqual(['PW Article 1']);
    });

    test('a link to a folder that is gone says so and leads to every article', async () => {
      const article = makeArticle(1);
      await openList([article], { url: `${LIST_URL}?folder=Gone` });
      const missing = page.getByTestId('missing-folder');

      await expect
        .element(missing)
        .toHaveTextContent('Couldn’t open this folder');

      await userEvent.click(
        missing.getByRole('link', { name: 'View all articles' })
      );

      await expect.element(row(article)).toBeVisible();
    });

    test('a folder that could not be loaded says so and loads when asked again', async () => {
      let isBroken = true;
      await openList([policies, makeArticle(1)], {
        url: `${LIST_URL}?folder=${policies.fullyQualifiedName}`,
        serveMore: () =>
          worker.use(
            http.get('/api/v1/contextCenter/pages/name/:fqn', () =>
              isBroken
                ? HttpResponse.json({ code: 500 }, { status: 500 })
                : undefined
            )
          ),
      });
      const reload = page.getByRole('button', { name: 'Reload' });

      await expect.element(reload, { timeout: scaled(30_000) }).toBeVisible();
      await expect
        .element(page.getByTestId('missing-folder'))
        .not.toBeInTheDocument();

      isBroken = false;
      await userEvent.click(reload);

      await expect.element(emptyList()).toHaveTextContent('Policies is empty');
    });

    test('an empty folder offers to write its first article', async () => {
      const server = await openList([policies, makeArticle(1)], {
        url: `${LIST_URL}?folder=${policies.fullyQualifiedName}`,
      });

      await expect.element(emptyList()).toHaveTextContent('Policies is empty');

      await userEvent.click(
        emptyList().getByRole('button', { name: 'New article' })
      );
      await userEvent.click(page.getByTestId('article-template-blank'));

      await expect.poll(() => server.creates.length).toBe(1);
      expect(server.creates[0]).toMatchObject({ parent: { id: policies.id } });

      await networkIdle();
    });

    test('filters by data product', async () => {
      const riskProduct = {
        id: '8e3f4a5b-0000-4000-8000-0000000000d1',
        type: 'dataProduct',
        name: 'Risk',
        displayName: 'Risk',
        fullyQualifiedName: 'Risk',
      };
      await openList([
        makeArticle(1, { dataProducts: [riskProduct] }),
        makeArticle(2),
      ]);
      await pickFilter('Data Products', /risk/i);

      await expect.poll(shownTitles).toEqual(['PW Article 1']);

      await userEvent.click(
        page
          .getByTestId('active-filters')
          .getByRole('button', { name: 'Remove filter: Risk' })
      );

      await expect.poll(shownTitles).toEqual(['PW Article 1', 'PW Article 2']);
    });

    test('an article created from a folder goes into the folder', async () => {
      const folder = makeFolderPage(1, {
        displayName: 'Policies',
      });
      const server = await openList([folder, makeInside(folder, 1)], {
        url: `${LIST_URL}?folder=${folder.fullyQualifiedName}`,
      });
      await userEvent.click(page.getByTestId('create-article-btn'));
      await userEvent.click(page.getByTestId('article-template-blank'));

      await expect.poll(() => server.creates.length).toBe(1);
      expect(server.creates[0]).toMatchObject({
        pageType: PageType.ARTICLE,
        parent: { id: folder.id, type: 'page' },
      });

      await networkIdle();
    });

    test('a quick link leads to its address and is edited from its row', async () => {
      const quickLink = makeQuickLink(1, 'https://docs.open-metadata.org/', {
        displayName: 'Runbooks site',
      });
      await openList([quickLink]);

      await expect
        .element(row(quickLink).getByTestId('article-name'))
        .toHaveAttribute('href', 'https://docs.open-metadata.org/');

      await userEvent.click(row(quickLink).getByTestId('edit-quick-link-btn'));

      await expect.element(page.getByRole('dialog')).toBeVisible();
      await expect
        .element(page.getByRole('dialog').getByLabelText(/name/i))
        .toHaveValue('Runbooks site');
    });

    test('deleting an empty folder returns to all articles', async () => {
      const server = await openList([policies, makeArticle(1)], {
        url: `${LIST_URL}?folder=${policies.fullyQualifiedName}`,
      });
      await userEvent.click(page.getByTestId('delete-folder'));
      await userEvent.click(page.getByTestId('confirm-button'));

      await expect.poll(currentUrl).toBe(LIST_URL);
      // The server refuses a delete that is not recursive while the folder holds articles.
      expect(server.deletes[0].searchParams.get('recursive')).toBe('false');

      await networkIdle();
    });

    test('a list that failed to load offers to try again', async () => {
      let isDown = true;
      const pages = [makeArticle(1)];
      serveShellChrome();
      servePersona(ADMIN);
      servePages(pages);
      serveNoContentDrafts();
      worker.use(
        http.get('/api/v1/users/:id', () => HttpResponse.json(ADMIN.user)),
        http.get('/api/v1/contextCenter/drive/:kind', () =>
          HttpResponse.json(EMPTY_LIST)
        ),
        http.get(PAGES_API, ({ request }) =>
          isDown && new URL(request.url).searchParams.has('sortBy')
            ? HttpResponse.json({ code: 500 }, { status: 500 })
            : undefined
        )
      );
      await renderAiApp(LIST_URL, ADMIN.user);

      await expect
        .element(page.getByRole('button', { name: 'Reload' }), {
          timeout: scaled(60_000),
        })
        .toBeVisible();

      isDown = false;
      await userEvent.click(page.getByRole('button', { name: 'Reload' }));

      await expect.poll(shownTitles).toEqual(['PW Article 1']);
    });

    test('no articles at all shows the introduction with a way to write one', async () => {
      await openList([]);

      await expect
        .element(
          page
            .getByTestId('articles-introduction')
            .getByRole('button', { name: 'New article' })
        )
        .toBeVisible();
      expect(page.getByTestId('articles-toolbar').elements()).toHaveLength(0);
    });

    test('a person who may not create sees no New article button', async () => {
      await openList([makeArticle(1)], { persona: DATA_CONSUMER });

      await expect.poll(shownTitles).toEqual(['PW Article 1']);
      expect(
        header().getByTestId('create-article-btn').elements()
      ).toHaveLength(0);
    });

    // AskCollateContextCenter.spec.ts (Collate) opens articles from the list in
    // the AI shell and leaves through the breadcrumb; each step stays in the shell.
    test('an article opens from its row and from the menu', async () => {
      const [first, second] = many(2, (i) => makeArticle(i));
      await openList([first, second]);
      await userEvent.click(row(first).getByTestId('article-name'));

      await expect.poll(path).toBe(`${LIST_URL}/pw_article_1`);
      await expect.element(page.getByTestId('article-title')).toBeVisible();

      await userEvent.click(page.getByTestId('menu-page-PW Article 2'));

      await expect.poll(path).toBe(`${LIST_URL}/pw_article_2`);
      await expect.element(page.getByTestId('ask-sidebar')).toBeVisible();

      await networkIdle();
    });
  }
);
