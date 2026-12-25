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

import { http, HttpResponse } from 'msw';
import { expect } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { InlineReview } from '../../../generated/entity/feed/inlineReview';
import { KnowledgePage } from '../../../interface/knowledge-center.interface';
import { servePickers } from '../entity-matrix/entityMatrix';
import { serveContentDraft } from '../fixtures/contentDrafts';
import { serveInlineReviews } from '../fixtures/inlineReviews';
import { servePages } from '../fixtures/knowledgePages';
import { Persona, servePersona } from '../fixtures/personas';
import { EMPTY_LIST, worker } from '../msw';
import { networkIdle } from '../network';
import { renderAiApp } from '../renderWithApp';
import { withToasts } from '../session';
import { scaled } from '../timeouts';
import { serveShellChrome } from './appMode';

/** Longer than the page waits before it saves what was typed. */
export const AUTOSAVE_WAIT = { timeout: scaled(10_000) };

export const articleBody = () =>
  page.getByLabelText('Content', { exact: true });

/** The first words of a text, which show once the editor has loaded it. */
const getWords = (html: string) =>
  new DOMParser().parseFromString(html, 'text/html').body.firstElementChild
    ?.textContent ?? '';

/** Opens an article in AI mode for a person, with its drafts, comments and suggestions served. */
export const openArticle = async (
  persona: Persona,
  article: KnowledgePage,
  reviews: InlineReview[] = [],
  /** Other pages this one needs before it opens; they win over the usual answers. */
  serveMore?: () => void,
  /** Other articles there are, such as the ones under this one. */
  others: KnowledgePage[] = []
) => {
  serveShellChrome();
  servePickers();
  const pages = servePages([article, ...others]);
  servePersona(persona, () => ({ owners: article.owners }));
  const drafts = serveContentDraft(article);
  const reviewed = serveInlineReviews(article, reviews, drafts.save);
  worker.use(
    http.get('/api/v1/contextCenter/drive/:kind', () =>
      HttpResponse.json(EMPTY_LIST)
    ),
    http.get('/api/v1/users/:id', () => HttpResponse.json(persona.user))
  );
  serveMore?.();
  await renderAiApp(
    `/context-center/articles/${article.fullyQualifiedName}`,
    persona.user,
    withToasts()
  );

  await expect
    .element(page.getByTestId('article-title'), { timeout: scaled(60_000) })
    .toHaveValue(article.displayName ?? '');
  await expect
    .element(articleBody())
    .toHaveTextContent(getWords(article.description ?? ''));

  await networkIdle();

  return { pages, drafts, reviewed };
};

/** Types at the end of the line that was clicked. */
/** The button that says what someone does with the text, and opens the menu to change it. */
export const articleMode = () => page.getByRole('button', { name: /^Mode: / });

export const pickMode = async (name: 'Editing' | 'Suggesting' | 'Viewing') => {
  await userEvent.click(articleMode());
  await userEvent.click(
    page.getByRole('menu', { name: 'Mode' }).getByText(name, { exact: true })
  );
};

export const typeInArticle = async (text: string) => {
  await userEvent.click(articleBody());
  await userEvent.keyboard(`{End}${text}`);
};
