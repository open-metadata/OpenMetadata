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
 * The Articles list in AI mode: numbered pages, the folder picked in
 * the menu, the filters, and what creating and deleting leave in the list.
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
import { many } from '../../../test/browser/fixtures/entities';
import {
  makeArticle,
  makeFolderPage,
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
const header = () => page.getByTestId('context-center-header');
const card = (article: KnowledgePage) =>
  listing().getByTestId(`knowledge-card-${article.displayName}`);
const shownTitles = () =>
  listing()
    .getByTestId('knowledge-card-title')
    .elements()
    .map((title) => title.textContent);
const path = () => decodeURIComponent(currentUrl());

const openList = async (
  pages: KnowledgePage[],
  {
    url = LIST_URL,
    persona = ADMIN,
    reviewCounts = [],
  }: { url?: string; persona?: Persona; reviewCounts?: OpenReviewCount[] } = {}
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
    test('shows one numbered page at a time, without folders or an article column', async () => {
      const articles = many(20, (i) => makeArticle(i));
      const server = await openList([policies, ...articles]);

      await expect
        .poll(shownTitles)
        .toEqual(articles.slice(0, 15).map(({ displayName }) => displayName));
      expect(
        page.getByTestId('knowledge-pages-hierarchy').elements()
      ).toHaveLength(0);

      await userEvent.click(page.getByRole('button', { name: 'Page 2' }));

      await expect
        .poll(shownTitles)
        .toEqual(articles.slice(15).map(({ displayName }) => displayName));
      expect(server.lists.at(-1)?.searchParams.get('offset')).toBe('15');
    });

    test('a card says how many comments wait for an answer', async () => {
      const [busy, quiet] = many(2, (i) => makeArticle(i));
      await openList([busy, quiet], {
        reviewCounts: [{ entityId: busy.id, count: 3 }],
      });

      await expect
        .element(card(busy).getByTestId('open-review-count'))
        .toHaveTextContent('Comments 3');
      expect(
        card(quiet).getByTestId('open-review-count').elements()
      ).toHaveLength(0);
    });

    describe('Selected articles', () => {
      const pick = (article: KnowledgePage) =>
        userEvent.click(
          page
            .getByTestId(`article-row-${article.id}`)
            .getByTestId('article-checkbox')
        );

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

      test('cannot be moved or tagged by someone who may not edit all of them', async () => {
        const article = makeArticle(1);
        await openList([article], { persona: DATA_CONSUMER });
        await pick(article);

        await expect
          .element(page.getByTestId('bulk-move-articles'))
          .toBeDisabled();
        await expect
          .element(page.getByTestId('bulk-tag-articles'))
          .toBeDisabled();
      });
    });

    test('deleted articles leave with their sub-articles, and Undo brings them back', async () => {
      const guide = makeArticle(1);
      const chapter = makeInside(guide, 2);
      const other = makeArticle(3);
      const server = await openList([guide, chapter, other]);
      const pick = (article: KnowledgePage) =>
        userEvent.click(
          page
            .getByTestId(`article-row-${article.id}`)
            .getByTestId('article-checkbox')
        );
      await pick(guide);
      await pick(chapter);
      await userEvent.click(page.getByTestId('bulk-delete-articles'));
      await userEvent.click(page.getByTestId('confirm-button'));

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

    test('views narrow the list to what waits for review, is owned or is followed', async () => {
      const me = { id: ADMIN.user.id, type: 'user' };
      await openList([
        makeArticle(1, { entityStatus: EntityStatus.InReview }),
        makeArticle(2, { owners: [me] }),
        makeArticle(3, { followers: [me] }),
      ]);
      const view = (name: string) =>
        userEvent.click(
          page.getByTestId('articles-views').getByRole('tab', { name })
        );

      await view('Needs review');

      await expect.poll(shownTitles).toEqual(['PW Article 1']);

      await view('Mine');

      await expect.poll(shownTitles).toEqual(['PW Article 2']);

      await view('Following');

      await expect.poll(shownTitles).toEqual(['PW Article 3']);
    });

    test('a card names the folder of the article and its status', async () => {
      const article = makeInside(policies, 1, {
        entityStatus: EntityStatus.Approved,
      });
      await openList([policies, article]);

      await expect
        .element(card(article).getByTestId('folder-name'))
        .toHaveTextContent('Policies');
      await expect.element(card(article).getByText('Approved')).toBeVisible();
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

    test('filters by status within the open folder', async () => {
      const approved = makeInside(policies, 1, {
        entityStatus: EntityStatus.Approved,
      });
      const draft = makeInside(policies, 2, {
        entityStatus: EntityStatus.Draft,
      });
      const outside = makeArticle(3, { entityStatus: EntityStatus.Approved });
      await openList([policies, approved, draft, outside], {
        url: `${LIST_URL}?folder=${policies.fullyQualifiedName}`,
      });
      await pickFilter('Status', /approved/i);

      await expect.poll(shownTitles).toEqual(['PW Article 1']);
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
    });

    test('an article created from a folder goes into the folder', async () => {
      const folder = makeFolderPage(1, {
        displayName: 'Policies',
      });
      const server = await openList([folder, makeInside(folder, 1)], {
        url: `${LIST_URL}?folder=${folder.fullyQualifiedName}`,
      });
      await userEvent.click(page.getByTestId('create-knowledge-page-btn'));
      await userEvent.click(page.getByTestId('create-article-btn'));
      await userEvent.click(page.getByTestId('article-template-blank'));

      await expect.poll(() => server.creates.length).toBe(1);
      expect(server.creates[0]).toMatchObject({
        pageType: PageType.ARTICLE,
        parent: { id: folder.id, type: 'page' },
      });

      await networkIdle();
    });

    test('deleting a quick link takes it out of the list', async () => {
      const quickLink = makeArticle(1, {
        displayName: 'Runbooks site',
        pageType: PageType.QUICK_LINK,
        page: { url: 'https://docs.open-metadata.org/' },
      });
      const server = await openList([quickLink, makeArticle(2)]);
      await userEvent.click(
        card(quickLink).getByTestId('delete-quick-link-btn')
      );
      await userEvent.click(page.getByTestId('confirm-button'));

      await expect.poll(shownTitles).toEqual(['PW Article 2']);
      expect(server.current(quickLink.id)).toBeUndefined();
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
        .element(page.getByRole('button', { name: 'New Article' }))
        .toBeVisible();
      expect(page.getByTestId('articles-list-toolbar').elements()).toHaveLength(
        0
      );
    });

    test('a person who may not create sees no Create button', async () => {
      await openList([makeArticle(1)], { persona: DATA_CONSUMER });

      await expect.poll(shownTitles).toEqual(['PW Article 1']);
      expect(
        page.getByTestId('create-knowledge-page-btn').elements()
      ).toHaveLength(0);
    });

    // AskCollateContextCenter.spec.ts (Collate) opens articles from the list in
    // the AI shell and leaves through the breadcrumb; each step stays in the shell.
    test('an article opens from its card and from the menu', async () => {
      const [first, second] = many(2, (i) => makeArticle(i));
      await openList([first, second]);
      await userEvent.click(card(first).getByTestId('knowledge-page-link'));

      await expect.poll(path).toBe(`${LIST_URL}/pw_article_1`);
      await expect.element(page.getByTestId('article-title')).toBeVisible();

      await userEvent.click(page.getByTestId('menu-page-PW Article 2'));

      await expect.poll(path).toBe(`${LIST_URL}/pw_article_2`);
      await expect.element(page.getByTestId('ask-sidebar')).toBeVisible();

      await networkIdle();
    });

    test('the Context Center breadcrumb leads back to the dashboard', async () => {
      await openList([makeArticle(1)]);
      await userEvent.click(
        header()
          .getByTestId('breadcrumb')
          .getByRole('link', { name: 'Context Center' })
      );

      await expect.poll(currentUrl).toBe('/context-center/overview');
      await expect
        .element(page.getByTestId('context-center-dashboard-page'))
        .toBeVisible();
      await expect.element(page.getByTestId('ask-sidebar')).toBeVisible();

      await networkIdle();
    });
  }
);
