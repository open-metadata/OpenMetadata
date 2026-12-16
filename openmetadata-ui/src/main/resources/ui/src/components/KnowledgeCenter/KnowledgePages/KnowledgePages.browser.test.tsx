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
 * The Context Center widget on a table's page:
 * - playwright/e2e/Features/ContextCenterEntityArticleLinking.spec.ts links
 *   and unlinks an article from its picker;
 * - the "related articles are visible on asset page" step of
 *   ContextCenterArticles.spec.ts lists the linked articles and opens all of
 *   them in the Context Center past one page.
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  entityConfig,
  mountEntityPage,
  openPicker,
} from '../../../test/browser/entity-matrix/entityMatrix';
import {
  serveArticleLinks,
  serveArticleSearch,
} from '../../../test/browser/fixtures/articleLinks';
import { makeArticle } from '../../../test/browser/fixtures/knowledgePages';
import { ADMIN } from '../../../test/browser/fixtures/personas';
import { makeTable } from '../../../test/browser/fixtures/table';
import { networkIdle } from '../../../test/browser/network';
import { scaled, suiteTimeout } from '../../../test/browser/timeouts';

const TABLE = makeTable();
const TABLE_REF = { id: TABLE.id, type: 'table' };
const ARTICLES = Array.from({ length: 15 }, (_, i) => makeArticle(i + 1));
const [ARTICLE] = ARTICLES;
const ARTICLE_NAME = ARTICLE.displayName ?? '';

const widget = () => page.getByTestId('knowledge-center');
const trigger = () => widget().getByTestId('edit-linked-articles');
const articleLinks = () => widget().getByTestId('page-link');
const popover = () => page.getByCSS('.article-picker-popover');

/** Opens the picker, finds the article by name, toggles it and saves. */
const toggleArticle = async (searches: URL[]) => {
  await openPicker(trigger(), popover());
  const sent = searches.length;
  await userEvent.fill(popover().getByRole('textbox'), ARTICLE_NAME);

  // The tree debounces its search; picking from the unfiltered first page would race it.
  await expect
    .poll(() =>
      searches
        .slice(sent)
        .some((url) => url.searchParams.get('q') === `*${ARTICLE_NAME}*`)
    )
    .toBe(true);

  await userEvent.click(popover().getByTestId(`tree-node-${ARTICLE.id}`));
  await userEvent.click(popover().getByTestId('update-btn'));
};

describe('Context Center widget on a table page', suiteTimeout(90_000), () => {
  test('admin links and unlinks an article from the table widget', async () => {
    const links = serveArticleLinks(ARTICLES, TABLE.id);
    const { reload } = await mountEntityPage(entityConfig('Table'), ADMIN);
    const searches = serveArticleSearch(ARTICLES);

    await expect.element(widget(), { timeout: scaled(30_000) }).toBeVisible();
    await expect.element(trigger()).toBeVisible();

    expect(articleLinks().all()).toHaveLength(0);
    expect(links.lists[0].searchParams.get('entityType')).toBe('table');

    await toggleArticle(searches);

    await expect
      .element(articleLinks().filter({ hasText: ARTICLE_NAME }))
      .toBeVisible();
    expect(links.links).toEqual([{ id: ARTICLE.id, body: [TABLE_REF] }]);
    await expect
      .element(articleLinks())
      .toHaveAttribute(
        'href',
        `/context-center/articles/${ARTICLE.fullyQualifiedName}`
      );

    // The link is the server's, not the widget's state.
    await reload();

    await expect
      .element(articleLinks().filter({ hasText: ARTICLE_NAME }), {
        timeout: scaled(30_000),
      })
      .toBeVisible();

    await toggleArticle(searches);

    await expect
      .element(articleLinks().filter({ hasText: ARTICLE_NAME }))
      .not.toBeInTheDocument();
    await expect.element(trigger()).toBeVisible();
    expect(links.unlinks).toEqual([{ id: ARTICLE.id, body: [TABLE_REF] }]);
    expect(links.linkedIds()).toEqual([]);
  });

  test('lists the related articles and opens all of them past one page', async () => {
    const links = serveArticleLinks(
      ARTICLES,
      TABLE.id,
      ARTICLES.map((article) => article.id)
    );
    await mountEntityPage(entityConfig('Table'), ADMIN);

    const list = page.getByTestId('knowledge-pages');

    await expect.element(list, { timeout: scaled(30_000) }).toBeVisible();
    await expect
      .element(list.getByText(ARTICLES[9].displayName ?? ''))
      .toBeVisible();

    // The widget reads one page; the rest are a click away.
    expect(articleLinks().all()).toHaveLength(10);

    await userEvent.click(
      widget().getByTestId('view-all-data-asset-related-articles')
    );

    await expect
      .poll(() => window.location.pathname)
      .toBe('/context-center/filter');

    await networkIdle();

    expect(new URLSearchParams(window.location.search).get('entityId')).toBe(
      TABLE.id
    );

    // The filter page reads the asset's articles one 15-card page at a time.
    await expect.poll(() => links.lists.length).toBe(2);

    const filterList = links.lists[1];

    expect(filterList.searchParams.get('limit')).toBe('15');
    expect(filterList.searchParams.get('entityType')).toBe('table');
    expect(filterList.searchParams.get('fields')).toContain('owners');
    await expect
      .element(page.getByText(ARTICLES[14].displayName ?? '', { exact: true }))
      .toBeInTheDocument();
  });
});
