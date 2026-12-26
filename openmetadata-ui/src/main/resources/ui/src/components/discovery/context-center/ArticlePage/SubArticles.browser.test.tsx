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

/** What stands at the end of an article: the articles under it, and the way to add one. */
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  clickTwice,
  openArticle,
} from '../../../../test/browser/app-mode/articlePage';
import { serveNoContentDrafts } from '../../../../test/browser/fixtures/contentDrafts';
import {
  childOf,
  makeArticle,
} from '../../../../test/browser/fixtures/knowledgePages';
import {
  ADMIN,
  DENIED_EVERY_OPERATION,
} from '../../../../test/browser/fixtures/personas';
import { networkIdle } from '../../../../test/browser/network';
import { suiteTimeout } from '../../../../test/browser/timeouts';

const ARTICLE = makeArticle(1, {
  displayName: 'Refund Policy',
  description: '<p>Refunds take three days.</p>',
});
const EXCEPTIONS = childOf(
  makeArticle(2, {
    displayName: 'Refund Exceptions',
    fullyQualifiedName: `${ARTICLE.fullyQualifiedName}.exceptions`,
    description: '<p>Gift cards are not refunded.</p>',
  }),
  ARTICLE
);

const subArticles = () => page.getByRole('region', { name: 'Sub-articles' });
const add = () =>
  subArticles().getByRole('button', { name: 'New sub-article' });
const title = () => page.getByTestId('article-title');

describe('The articles under an article', suiteTimeout(120_000), () => {
  beforeEach(() => localStorage.clear());

  test('lists them and opens the one that is clicked', async () => {
    await openArticle(ADMIN, ARTICLE, [], undefined, [EXCEPTIONS]);
    serveNoContentDrafts();
    await userEvent.click(
      subArticles().getByRole('link', { name: 'Refund Exceptions' })
    );

    await expect.element(title()).toHaveValue('Refund Exceptions');

    await networkIdle();
  });

  test('two quick clicks add one', async () => {
    const { pages } = await openArticle(ADMIN, ARTICLE, [], undefined, [
      EXCEPTIONS,
    ]);
    serveNoContentDrafts();
    clickTwice(add());

    await expect.element(title()).toHaveValue('');

    await networkIdle();

    expect(pages.creates).toHaveLength(1);
  });

  test('adds a new one under the article', async () => {
    const { pages } = await openArticle(ADMIN, ARTICLE, [], undefined, [
      EXCEPTIONS,
    ]);
    serveNoContentDrafts();
    await userEvent.click(add());

    await expect.poll(() => pages.creates.length).toBe(1);
    expect(pages.creates[0].parent).toEqual({ id: ARTICLE.id, type: 'page' });
    await expect.element(title()).toHaveValue('');

    await networkIdle();
  });

  test('someone who may not create articles only reads the list', async () => {
    await openArticle(DENIED_EVERY_OPERATION, ARTICLE, [], undefined, [
      EXCEPTIONS,
    ]);

    await expect
      .element(subArticles().getByRole('link', { name: 'Refund Exceptions' }))
      .toBeVisible();
    await expect.element(add()).not.toBeInTheDocument();

    await networkIdle();
  });
});
