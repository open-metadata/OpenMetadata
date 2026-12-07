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
 * Custom properties of an article, from
 * playwright/e2e/Features/ArticleCustomProperties.spec.ts: the Custom
 * Properties tab takes the full width (no page tree, no properties panel), a
 * string value set there is sent as the article's `extension` and shown after
 * a reload, and the content tab keeps the tree and the panel. Defining and
 * deleting the property is the same settings page for every entity
 * (customPropertySettings.contract.tsx). Real page; only the network is
 * mocked.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Page, PageType } from '../../../generated/entity/data/page';
import { customProperty, serveEntityType } from '../fixtures/customProperties';
import { serveEntity } from '../fixtures/entityPage';
import { ADMIN, servePersona } from '../fixtures/personas';
import { EMPTY_LIST, worker } from '../msw';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { expectCardShows, setValue } from './customPropertyEditors';

const PROPERTY = customProperty('string', 'cpArticle');
const VALUE = 'churn-playbook';
const ARTICLE = {
  id: '0a8f0c1e-0000-4000-8000-00000000a001',
  name: 'pw_article',
  displayName: 'PW Article',
  fullyQualifiedName: 'pw_article',
  pageType: PageType.Article,
  description: 'An article with custom properties',
  owners: [],
  tags: [],
  followers: [],
  version: 0.1,
  deleted: false,
} as unknown as Page & { id: string };

const card = () => page.getByTestId(`custom-property-${PROPERTY.name}-card`);
const tree = () => page.getByRole('treegrid', { name: 'Articles' });

const mount = async () => {
  const screen = await renderApp(
    `/context-center/articles/${ARTICLE.fullyQualifiedName}`,
    ADMIN.user
  );

  await expect
    .element(page.getByTestId('custom_properties'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  return screen;
};

describe('Article custom properties', suiteTimeout(120_000), () => {
  test('set and read a string custom property on an article', async () => {
    serveEntityType('page', [PROPERTY]);
    servePersona(ADMIN);
    const server = serveEntity<Page & { id: string }>(
      'contextCenter/pages',
      ARTICLE
    );
    worker.use(
      // The page tree beside the article: just this one.
      http.get('/api/v1/contextCenter/pages/search/hierarchy', () =>
        HttpResponse.json({
          data: [{ ...ARTICLE, children: [] }],
          paging: { total: 1, offset: 0, limit: 100 },
        })
      ),
      // No inline attachments, memories or extracted memories to approve.
      http.get('/api/v1/attachments/fqn/:fqn/:type', () =>
        HttpResponse.json([])
      ),
      http.get('/api/v1/contextCenter/memories', () =>
        HttpResponse.json(EMPTY_LIST)
      ),
      http.get('/api/v1/contextCenter/memories/extractedApproval', () =>
        HttpResponse.json({ approved: 0, needsDecision: [] })
      )
    );
    const screen = await mount();
    await userEvent.click(page.getByTestId('custom_properties'));

    await expect.element(card()).toBeVisible();
    await expect.element(tree()).not.toBeInTheDocument();
    await expect
      .element(page.getByTestId('right-panel-toggle-btn'))
      .not.toBeInTheDocument();

    await setValue(card(), PROPERTY, VALUE);

    await expect.poll(() => server.patches.length).toBe(1);
    expect(
      (server.current() as { extension?: Record<string, unknown> }).extension
    ).toEqual({ [PROPERTY.name]: VALUE });

    await screen.unmount();
    await mount();
    await userEvent.click(page.getByTestId('custom_properties'));

    await expectCardShows(card(), 'string', VALUE);

    await userEvent.click(page.getByTestId('overview'));

    await expect.element(tree()).toBeVisible();
    await expect
      .element(page.getByTestId('right-panel-toggle-btn'))
      .toBeVisible();
  });
});
