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
 * The Markdown beside an article in AI mode: the same text in another form, edited from both
 * sides. The whole signed-in app is real; only the network is mocked.
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Kind } from '../../../../generated/entity/feed/inlineReview';
import {
  articleBody,
  AUTOSAVE_WAIT,
  openArticle,
  typeInArticle,
} from '../../../../test/browser/app-mode/articlePage';
import {
  makeComment,
  makeSuggestion,
} from '../../../../test/browser/fixtures/inlineReviews';
import { makeArticle } from '../../../../test/browser/fixtures/knowledgePages';
import {
  ADMIN,
  DENIED_EVERY_OPERATION,
} from '../../../../test/browser/fixtures/personas';
import { ADMIN_OWNER } from '../../../../test/browser/fixtures/user';
import { worker } from '../../../../test/browser/msw';
import { networkIdle } from '../../../../test/browser/network';
import { suiteTimeout } from '../../../../test/browser/timeouts';

const METRIC_ID = 'b2f7c1de-0000-4000-8000-000000000001';
const METRIC = {
  id: METRIC_ID,
  name: 'late_rate',
  fullyQualifiedName: 'late_rate',
};

const source = () => page.getByLabelText('Markdown source');
const sourceText = () => (source().element() as HTMLTextAreaElement).value;

const open = async (
  description: string,
  { persona = ADMIN, reviews = [] as Parameters<typeof openArticle>[2] } = {}
) => {
  const served = await openArticle(
    persona,
    makeArticle(1, {
      displayName: 'PII Handling',
      version: 0.5,
      description,
      owners: [ADMIN_OWNER],
    }),
    reviews
  );
  await userEvent.click(page.getByRole('button', { name: 'Markdown' }));

  await expect.element(source()).toBeVisible();

  return served;
};

/** Replaces the Markdown's text, as someone who edits it does. */
const rewrite = (from: string, to: string) =>
  userEvent.fill(source(), sourceText().replace(from, to));

describe('An article as Markdown', suiteTimeout(120_000), () => {
  beforeEach(() => localStorage.clear());

  test('an edit of the Markdown changes the article and is saved', async () => {
    const { drafts } = await open('<p>Mask the date.</p>');
    await rewrite(
      'Mask the date.',
      '## Scope\n\n:::rule{level="never"}\nJoin back\n:::'
    );

    await expect
      .element(articleBody().getByRole('heading', { name: 'Scope' }))
      .toBeVisible();
    await expect
      .poll(() => drafts.saves.at(-1)?.content, AUTOSAVE_WAIT)
      .toBe(
        '<h2>Scope</h2><div data-level="never" data-type="rule">Join back</div>'
      );
  });

  test('typing in the article changes the Markdown', async () => {
    await open('<p>Mask the date.</p>');
    await typeInArticle(' Always.');

    await expect.poll(sourceText).toContain('Mask the date. Always.');
  });

  test('it starts with what the article is', async () => {
    await open('<p>Mask the date.</p>');

    expect(sourceText()).toMatch(
      /^---\ntitle: PII Handling\nstatus: approved\nversion: 0\.5\nowner: .*\nassets: \[.*\]\n---\n\nMask the date\.$/
    );
  });

  test('open comments and suggestions show in it and are not part of the text', async () => {
    const { drafts } = await open('<p>Intro.</p><p>Mask the old date.</p>', {
      reviews: [
        makeSuggestion(1, 'old', 'full'),
        makeComment(2, 'date', { message: 'Which one?' }),
      ],
    });

    await expect
      .poll(sourceText)
      .toMatch(
        /Mask the \{--old--\}\{\+\+full\+\+\} \{==date==\}\{>>.*: Which one\?<<\}\./
      );

    await rewrite('Mask the', 'Hide the');

    await expect
      .poll(() => drafts.saves.at(-1)?.content, AUTOSAVE_WAIT)
      .toBe('<p>Intro.</p><p>Hide the old date.</p>');
  });

  test('a suggestion written in it becomes one people can accept', async () => {
    const { reviewed } = await open('<p>Mask the old date.</p>');
    await rewrite('old', '{--old--}{++full++}');
    await userEvent.click(page.getByTestId('article-title'));

    await expect
      .poll(() => reviewed.creates)
      .toEqual([
        {
          kind: Kind.Suggestion,
          anchor: expect.objectContaining({ quote: 'old', suffix: ' date.' }),
          replacement: 'full',
        },
      ]);
    await expect
      .element(articleBody().getByRole('button', { name: 'Accept change' }))
      .toBeVisible();
  });

  test('leaving it again after a failure adds only the suggestion that is missing', async () => {
    const { reviewed } = await open('<p>Mask the old date and name.</p>');
    worker.use(
      http.post('/api/v1/inlineReviews/page/:id', () => HttpResponse.error(), {
        once: true,
      })
    );
    await rewrite('old', '{--old--}{++full++}');
    await rewrite('name', '{--name--}{++initials++}');
    await userEvent.click(page.getByTestId('article-title'));

    await expect.poll(() => reviewed.creates).toHaveLength(1);

    await userEvent.click(source());
    await userEvent.click(page.getByTestId('article-title'));

    await expect
      .poll(() => reviewed.creates.map(({ replacement }) => replacement).sort())
      .toEqual(['full', 'initials']);
  });

  test('a name in it is looked up in the catalog', async () => {
    worker.use(
      http.get('/api/v1/metrics/name/late_rate', () =>
        HttpResponse.json(METRIC)
      ),
      http.get(`/api/v1/metrics/${METRIC_ID}`, () => HttpResponse.json(METRIC))
    );
    const { drafts } = await open('<p>Rate:</p>');
    await rewrite('Rate:', 'Rate:\n\n::metric{fqn="late_rate"}');

    await expect
      .element(
        articleBody().getByRole('link', { name: 'late_rate', exact: true })
      )
      .toBeVisible();
    await expect
      .poll(() => drafts.saves.at(-1)?.content, AUTOSAVE_WAIT)
      .toContain(`data-id="${METRIC_ID}"`);
  });

  test('looking at it changes nothing, also when a name in the text is found', async () => {
    let lookups = 0;
    worker.use(
      http.get('/api/v1/metrics/name/late_rate', () => {
        lookups++;

        return HttpResponse.json(METRIC);
      })
    );
    const { drafts } = await open('<p>::metric{fqn="late_rate"}</p>');

    await expect.poll(() => lookups).toBeGreaterThan(0);

    await networkIdle();

    await expect
      .element(articleBody())
      .toHaveTextContent('::metric{fqn="late_rate"}');
    expect(drafts.saves).toHaveLength(0);
  });

  test('what it cannot read is reported with its line and kept', async () => {
    worker.use(
      http.get('/api/v1/metrics/name/nope', () =>
        HttpResponse.json({ code: 404 }, { status: 404 })
      )
    );
    await open('<p>Text</p>');
    await rewrite('Text', '::metric{fqn="nope"}\n\n:::chart\nx\n:::');

    await expect
      .element(
        page.getByText(
          'Line 9: nope is not in the catalog. Line 11: unknown component chart'
        )
      )
      .toBeVisible();

    await userEvent.click(page.getByTestId('article-title'));

    await expect
      .poll(sourceText)
      .toContain('::metric{fqn="nope"}\n\n:::chart\nx\n:::');
  });

  test('shows what agents read, as the server gives it to them', async () => {
    worker.use(
      http.get('/api/v1/contextCenter/pages/:id/markdown', () =>
        HttpResponse.text('---\ntitle: PII Handling\n---\n\nApproved text')
      )
    );
    await open('<p>Draft text</p>');
    await userEvent.click(
      page.getByRole('button', { name: 'What agents read' })
    );

    await expect.element(page.getByText('Approved text')).toBeVisible();
    await expect
      .element(page.getByText(/The approved version, v0\.5/))
      .toBeVisible();
  });

  test('someone who may not edit reads it only', async () => {
    await open('<p>Text</p>', { persona: DENIED_EVERY_OPERATION });

    await expect.element(source()).toHaveAttribute('readonly');
  });
});
