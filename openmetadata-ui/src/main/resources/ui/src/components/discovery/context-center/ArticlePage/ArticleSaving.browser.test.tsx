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
 * What an article in AI mode does with text that did not simply save, and with drafts nobody needs.
 * The whole signed-in app is real; only the network is mocked.
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  articleBody,
  AUTOSAVE_WAIT,
  goToArticle,
  openArticle,
  pickMode,
  typeInArticle,
} from '../../../../test/browser/app-mode/articlePage';
import { failContentDrafts } from '../../../../test/browser/fixtures/contentDrafts';
import { makeSuggestion } from '../../../../test/browser/fixtures/inlineReviews';
import {
  makeArticle,
  makeQuickLink,
  PAGES_API,
} from '../../../../test/browser/fixtures/knowledgePages';
import { ADMIN } from '../../../../test/browser/fixtures/personas';
import { ADMIN_OWNER } from '../../../../test/browser/fixtures/user';
import { worker } from '../../../../test/browser/msw';
import { scaled, suiteTimeout } from '../../../../test/browser/timeouts';
import { createLocalTextStore } from './localTextStore.utils';

const ARTICLE = makeArticle(1, {
  displayName: 'Refunds',
  description: '<p>Refunds take five days.</p>',
  owners: [ADMIN_OWNER],
});

const recoveredNote = () => page.getByTestId('recovered-note');
const button = (name: string) => page.getByRole('button', { name });
const status = () => page.getByTestId('article-status');

describe(
  'Unsaved and unwanted text of an article',
  suiteTimeout(120_000),
  () => {
    beforeEach(() => localStorage.clear());

    test('text left on this device comes back, and can be dropped again', async () => {
      createLocalTextStore(ADMIN.user.id).write(ARTICLE.id, {
        content: '<p>Refunds take nine days.</p>',
        base: 'published-0',
        typedAt: new Date(2026, 11, 20, 9, 30).getTime(),
      });
      await openArticle(ADMIN, {
        ...ARTICLE,
        description: '<p>Refunds take</p>',
      });

      await expect.element(articleBody()).toHaveTextContent('take nine days.');
      await expect
        .element(recoveredNote())
        .toHaveTextContent(/^Your unsent draft from Dec 20, 2026.* is back\./);

      await userEvent.click(button('Discard draft'));

      await expect.element(articleBody()).toHaveTextContent(/^Refunds take$/);
      await expect.element(recoveredNote()).not.toBeInTheDocument();
    });

    test('a draft dropped while suggesting is gone from the text and from what is saved next', async () => {
      createLocalTextStore(ADMIN.user.id).write(ARTICLE.id, {
        content: '<p>Refunds take nine days.</p>',
        base: 'published-0',
        typedAt: new Date(2026, 11, 20, 9, 30).getTime(),
      });
      const { drafts } = await openArticle(ADMIN, {
        ...ARTICLE,
        description: '<p>Refunds take</p>',
      });

      await expect.element(articleBody()).toHaveTextContent('take nine days.');

      await pickMode('Suggesting');
      await userEvent.click(button('Discard draft'));

      await expect.element(articleBody()).toHaveTextContent(/^Refunds take$/);

      await pickMode('Editing');
      await typeInArticle(' long');

      await expect
        .poll(() => drafts.saves.at(-1)?.content, AUTOSAVE_WAIT)
        .toBe('<p>Refunds take long</p>');
    });

    test('the version chosen while suggesting is the text from then on', async () => {
      const { drafts } = await openArticle(ADMIN, ARTICLE);
      drafts.saveElsewhere('<p>Refunds take two days.</p>');
      await typeInArticle(' Really.');

      await expect
        .element(page.getByTestId('other-text'), AUTOSAVE_WAIT)
        .toHaveTextContent('two');

      await pickMode('Suggesting');
      await userEvent.click(button('Use this one'));

      await expect
        .element(articleBody())
        .toHaveTextContent(/^Refunds take two days\.$/);

      await pickMode('Editing');
      await typeInArticle(' Yes.');

      await expect
        .poll(() => drafts.saves.at(-1)?.content, AUTOSAVE_WAIT)
        .toBe('<p>Refunds take two days. Yes.</p>');
    });

    test('two edits to the same text show side by side and the chosen one is saved', async () => {
      const { drafts } = await openArticle(ADMIN, ARTICLE);
      drafts.saveElsewhere('<p>Refunds take two days.</p>');
      await typeInArticle(' Really.');

      await expect
        .element(page.getByTestId('my-text'), AUTOSAVE_WAIT)
        .toHaveTextContent('five');
      await expect
        .element(page.getByTestId('other-text'))
        .toHaveTextContent('two');
      await expect.element(articleBody()).not.toBeVisible();

      drafts.saveElsewhere('<p>Refunds take three days.</p>');
      await userEvent.click(button('Use this one'));

      await expect
        .element(page.getByText('The other version changed again.'))
        .toBeVisible();
      await expect
        .element(page.getByTestId('other-text'))
        .toHaveTextContent('three');

      await userEvent.click(button('Use this one'));

      await expect
        .element(articleBody())
        .toHaveTextContent(/^Refunds take three days\.$/);
      await expect
        .poll(() => drafts.saves.at(-1)?.content)
        .toBe('<p>Refunds take three days.</p>');
    });

    test('a draft with two edits to choose from cannot be published yet', async () => {
      const { drafts } = await openArticle(ADMIN, ARTICLE);
      const publish = page.getByTestId('publish-article');
      await typeInArticle(' Really.');

      await expect.element(publish, AUTOSAVE_WAIT).toBeEnabled();

      drafts.saveElsewhere('<p>Refunds take two days.</p>');
      await typeInArticle(' Yes.');

      await expect
        .element(page.getByTestId('my-text'), AUTOSAVE_WAIT)
        .toBeVisible();
      await expect.element(publish).toBeDisabled();

      await userEvent.click(button('Use this one'));

      await expect.element(publish).toBeEnabled();
    });

    test('the address of a quick link shows where it leads instead of an editor', async () => {
      const quickLink = makeQuickLink(2, 'https://docs.example.com/refunds', {
        displayName: 'Refund handbook',
      });
      await goToArticle(ADMIN, quickLink);

      await expect
        .element(page.getByTestId('open-quick-link'), {
          timeout: scaled(60_000),
        })
        .toHaveAttribute('href', 'https://docs.example.com/refunds');
      await expect
        .element(page.getByTestId('quick-link-page'))
        .toHaveTextContent('Refund handbook');
      await expect.element(articleBody()).not.toBeInTheDocument();
    });

    test('an article whose draft cannot be loaded says so instead of loading for ever', async () => {
      await goToArticle(ADMIN, ARTICLE, [], failContentDrafts);

      await expect
        .element(button('Reload'), { timeout: scaled(60_000) })
        .toBeVisible();
      await expect.element(articleBody()).not.toBeInTheDocument();
    });

    test('the status counts the suggestions accepted into the draft', async () => {
      const description = '<p>Refunds</p><p>They take five days.</p>';
      await openArticle(ADMIN, { ...ARTICLE, description }, [
        makeSuggestion(1, 'five', 'six'),
      ]);
      await userEvent.click(button('Accept').first());

      await expect
        .element(status(), AUTOSAVE_WAIT)
        .toHaveTextContent(/^Draft, 1 accepted/);
    });

    test('linked articles are listed, and one the reader may not open has no name', async () => {
      const serveLinked = () =>
        worker.use(
          http.get(`${PAGES_API}/name/Secret`, () =>
            HttpResponse.json({ code: 403, message: 'No' }, { status: 403 })
          ),
          http.get(`${PAGES_API}/name/Policies`, () =>
            HttpResponse.json(
              makeArticle(2, {
                displayName: 'All policies',
                fullyQualifiedName: 'Policies',
              })
            )
          )
        );
      const link = (name: string) =>
        `<a href="/context-center/articles/${name}">here</a>`;
      const description = `<p>See ${link('Policies')} and ${link(
        'Secret'
      )}</p>`;
      await openArticle(ADMIN, { ...ARTICLE, description }, [], serveLinked);
      const linked = page.getByRole('region', { name: 'Linked articles' });

      await expect
        .element(linked.getByRole('link', { name: 'All policies' }))
        .toHaveAttribute('href', '/context-center/articles/Policies');
      await expect
        .element(linked.getByText('Article in another domain'))
        .toBeVisible();
      await expect.element(linked).not.toHaveTextContent('Secret');
    });
  }
);
