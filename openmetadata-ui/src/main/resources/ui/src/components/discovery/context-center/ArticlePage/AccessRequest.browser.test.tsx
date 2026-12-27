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
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { serveShellChrome } from '../../../../test/browser/app-mode/appMode';
import {
  makeArticle,
  servePages,
} from '../../../../test/browser/fixtures/knowledgePages';
import {
  ADMIN,
  DATA_CONSUMER,
  Persona,
  servePersona,
} from '../../../../test/browser/fixtures/personas';
import { EMPTY_LIST, worker } from '../../../../test/browser/msw';
import { networkIdle } from '../../../../test/browser/network';
import { renderAiApp } from '../../../../test/browser/renderWithApp';
import { scaled } from '../../../../test/browser/timeouts';

const ARTICLE = makeArticle(1, {
  displayName: 'Chargeback Rules',
  description: '<p>Only Retail may read this.</p>',
});
/** Someone whose rules let them open nothing here. */
const OUTSIDER: Persona = { user: DATA_CONSUMER.user, allowed: [] };
const REQUESTS = '/api/v1/contextCenter/pages/name/:fqn/accessRequests';

const openBlockedArticle = async () => {
  await renderAiApp(
    `/context-center/articles/${ARTICLE.fullyQualifiedName}`,
    OUTSIDER.user
  );

  await expect
    .element(
      page.getByRole('heading', { name: 'You can’t open this article' }),
      {
        timeout: scaled(60_000),
      }
    )
    .toBeVisible();
};

const askFor = async (reason: string) => {
  await userEvent.fill(
    page.getByRole('textbox', { name: 'Why you need access' }),
    reason
  );
  await userEvent.click(page.getByRole('button', { name: 'Request access' }));
};

describe('An article someone may not open', () => {
  beforeEach(() => {
    serveShellChrome();
    servePages([]);
    servePersona(OUTSIDER);
    worker.use(
      http.get('/api/v1/contextCenter/drive/:kind', () =>
        HttpResponse.json(EMPTY_LIST)
      ),
      http.get('/api/v1/users/:id', () => HttpResponse.json(OUTSIDER.user))
    );
  });

  test('is never named, and its owners can be asked for access', async () => {
    const asked: unknown[] = [];
    worker.use(
      http.post(REQUESTS, async ({ request, params }) => {
        asked.push({ fqn: params.fqn, body: await request.json() });

        return new HttpResponse(null, { status: 202 });
      })
    );
    await openBlockedArticle();

    await expect
      .element(page.getByText(ARTICLE.displayName ?? ''))
      .not.toBeInTheDocument();
    await expect
      .element(page.getByRole('button', { name: 'Request access' }))
      .toBeDisabled();

    await askFor('  I audit chargebacks.  ');

    await expect
      .element(page.getByText('Request sent. The owners will decide.'))
      .toBeVisible();
    expect(asked).toEqual([
      {
        fqn: ARTICLE.fullyQualifiedName,
        body: { reason: 'I audit chargebacks.' },
      },
    ]);

    await networkIdle();
  });

  test('keeps the reason when the request could not be sent', async () => {
    worker.use(
      http.post(REQUESTS, () => new HttpResponse(null, { status: 500 }))
    );
    await openBlockedArticle();
    await askFor('I audit chargebacks.');

    await expect
      .element(page.getByRole('button', { name: 'Request access' }))
      .toBeEnabled();
    await expect
      .element(page.getByRole('textbox', { name: 'Why you need access' }))
      .toHaveValue('I audit chargebacks.');

    await networkIdle();
  });

  test('that no longer exists says so to someone who may open articles', async () => {
    servePersona(ADMIN);
    await renderAiApp(
      `/context-center/articles/${ARTICLE.fullyQualifiedName}`,
      ADMIN.user
    );

    await expect
      .element(page.getByText('No Article', { exact: true }), {
        timeout: scaled(60_000),
      })
      .toBeVisible();

    await networkIdle();
  });
});
