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
 * playwright/e2e/Features/LandingPageWidgets/LandingPageContextCenter.spec.ts:
 * the "Context Center" card lists the newest pages the server returned,
 * capped and in its order, opens an article from its row and the Context
 * Center from its footer, and offers the first article when there is none.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { userEvent } from 'vitest/browser';
import {
  KnowledgePage,
  PageType,
} from '../../../interface/knowledge-center.interface';
import { many, uid } from '../fixtures/entities';
import { servePages as serveContextCenter } from '../fixtures/knowledgePages';
import { EMPTY_LIST, worker } from '../msw';
import { networkIdle } from '../network';
import { currentUrl } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { openLandingPage, serveLandingPage, widgetCell } from './landingPage';

const CONTEXT_CENTER_KEY = 'KnowledgePanel.KnowledgeCenter';
const TOPIC_KEY = 'contextCenter';
/** ContextCenterWidget#MAX_VISIBLE_ROWS. */
const MAX_VISIBLE_ROWS = 6;
const HOUR_MS = 60 * 60 * 1000;

const article = (index: number): KnowledgePage => ({
  id: uid('c0c0a001', index),
  name: `pw_landing_article_${index}`,
  fullyQualifiedName: `pw_landing_article_${index}`,
  displayName: `PW landing article ${index}`,
  version: 0.1,
  updatedAt: Date.now() - index * HOUR_MS,
  updatedBy: 'admin',
  href: '',
  deleted: false,
  pageType: PageType.ARTICLE,
  page: { publicationDate: new Date(), relatedArticles: [] },
});

/** More pages than the card shows, newest first as the server sorts them. */
const PAGES = many(MAX_VISIBLE_ROWS + 2, article);

const servePages = (pages: KnowledgePage[]) => {
  const requests: URLSearchParams[] = [];
  worker.use(
    http.get('/api/v1/contextCenter/pages', ({ request }) => {
      requests.push(new URL(request.url).searchParams);

      return HttpResponse.json({
        data: pages,
        paging: { total: pages.length },
      });
    })
  );

  return requests;
};

/**
 * What the Context Center articles pages read once a row or the footer opens
 * them: the page tree and the tag filter, both empty.
 */
const serveArticlesPage = () =>
  worker.use(
    http.get('/api/v1/contextCenter/pages/search/hierarchy', () =>
      HttpResponse.json({
        data: [],
        paging: { total: 0, offset: 0, limit: 100 },
      })
    ),
    http.get('/api/v1/tags', () => HttpResponse.json(EMPTY_LIST))
  );

/** Waits for the route, then for the page it opened to finish loading. */
const arrivesAt = async (to: string) => {
  await expect
    .poll(() => decodeURIComponent(currentUrl().split('?')[0]))
    .toBe(to);

  await networkIdle();
};

const widget = () => widgetCell(CONTEXT_CENTER_KEY);

const openWithPages = async (pages: KnowledgePage[]) => {
  serveLandingPage();
  const requests = servePages(pages);
  await openLandingPage();

  await expect
    .element(widget().getByTestId(`topic-body-${TOPIC_KEY}`), {
      timeout: scaled(30_000),
    })
    .toBeVisible();

  return requests;
};

const rowIds = () =>
  widget()
    .getByTestId('context-center-rows')
    .getByCSS(':scope > li')
    .elements()
    .map((row) => row.getAttribute('data-testid'));

describe('Landing page Context Center', suiteTimeout(150_000), () => {
  test(
    'lists the most recently updated pages, newest first',
    async () => {
      const requests = await openWithPages(PAGES);

      await expect
        .poll(rowIds)
        .toEqual(
          PAGES.slice(0, MAX_VISIBLE_ROWS).map(
            (knowledgePage) => `context-page-${knowledgePage.id}`
          )
        );
      await expect
        .element(widget().getByTestId(`context-page-${PAGES[0].id}`))
        .toHaveTextContent(PAGES[0].displayName ?? '');
      expect(
        requests.map((params) => [
          params.get('sortBy'),
          params.get('sortOrder'),
        ])
      ).toContainEqual(['updatedAt', 'desc']);
    },
    scaled(90_000)
  );

  test(
    'opens an article from its row',
    async () => {
      await openWithPages(PAGES);
      // The article route reads the page by name, unlike the footer's list.
      const server = serveContextCenter(PAGES);

      await userEvent.click(
        widget().getByTestId(`context-page-open-${PAGES[1].id}`)
      );

      await arrivesAt(
        `/context-center/articles/${PAGES[1].fullyQualifiedName}`
      );

      await expect
        .poll(() => server.reads.map((url) => url.pathname))
        .toContain(
          `/api/v1/contextCenter/pages/name/${PAGES[1].fullyQualifiedName}`
        );
    },
    scaled(90_000)
  );

  test(
    'the footer opens the Context Center',
    async () => {
      await openWithPages(PAGES);
      serveArticlesPage();

      await userEvent.click(widget().getByTestId(`topic-action-${TOPIC_KEY}`));

      await arrivesAt('/context-center/articles');
    },
    scaled(90_000)
  );

  test(
    'says when nothing has been published, and offers the first article',
    async () => {
      await openWithPages([]);
      const card = widget().getByTestId(`topic-card-${TOPIC_KEY}`);

      await expect
        .element(card.getByTestId(`topic-empty-${TOPIC_KEY}`))
        .toHaveTextContent('No articles yet');
      await expect
        .element(card.getByTestId('context-center-rows'))
        .not.toBeInTheDocument();
      // Waiting on the first article is not a setup gap, so no header chip;
      // the footer link into an empty list gives way to the empty state's own
      // call to action.
      await expect
        .element(card.getByTestId(`topic-status-${TOPIC_KEY}`))
        .not.toBeInTheDocument();
      await expect
        .element(card.getByTestId(`topic-action-${TOPIC_KEY}`))
        .not.toBeInTheDocument();
      await expect
        .element(card.getByTestId(`topic-empty-action-${TOPIC_KEY}`))
        .toBeVisible();
    },
    scaled(90_000)
  );
});
