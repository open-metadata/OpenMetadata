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
 * A domain listed among a glossary term's or a tag's assets: the summary
 * panel reads the domain without asking for a `domains` field, which a domain
 * does not have (the server answers 400 for an unknown field).
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page } from 'vitest/browser';
import { DOMAINS } from '../fixtures/domains';
import { uid } from '../fixtures/entities';
import { serveEntity } from '../fixtures/entityPage';
import { PERSONAL_DATA_PERSONAL } from '../fixtures/tags';
import { glossaryOf, serveGlossaryPage } from '../glossary/glossaryPage';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

const [DOMAIN] = DOMAINS;

/**
 * Lists `DOMAIN` as the only asset of any page's Assets tab, and records the
 * `fields` of every domain read by name.
 */
const serveDomainAsAsset = () => {
  const fieldsAsked: string[][] = [];
  worker.use(
    http.get('/api/v1/search/query', ({ request }) =>
      new URL(request.url).searchParams.get('index') === 'all'
        ? HttpResponse.json({
            hits: {
              total: { value: 1 },
              hits: [
                {
                  _index: 'domain_search_index',
                  _id: DOMAIN.id,
                  _source: { ...DOMAIN, entityType: 'domain' },
                },
              ],
            },
            aggregations: {},
          })
        : undefined
    ),
    http.get('/api/v1/domains/name/:fqn', ({ request }) => {
      fieldsAsked.push(
        (new URL(request.url).searchParams.get('fields') ?? '').split(',')
      );

      return HttpResponse.json(DOMAIN);
    })
  );

  return fieldsAsked;
};

describe('A domain in an Assets tab', suiteTimeout(150_000), () => {
  test('a glossary term’s Assets tab reads the domain without a domains field', async () => {
    const glossary = glossaryOf('PW_Assets_Glossary', 41);
    serveGlossaryPage([{ glossary, terms: [{ name: 'PW_Assets_Term' }] }]);
    const fieldsAsked = serveDomainAsAsset();
    await renderApp(
      `/glossary/${glossary.fullyQualifiedName}.PW_Assets_Term/assets`
    );

    await expect
      .element(
        page.getByTestId(`table-data-card_${DOMAIN.fullyQualifiedName}`),
        { timeout: scaled(60_000) }
      )
      .toBeVisible();
    await expect.poll(() => fieldsAsked.length).toBeGreaterThan(0);

    await networkIdle();

    expect(fieldsAsked.flat()).not.toContain('domains');
  });

  test('a tag’s Assets tab reads the domain without a domains field', async () => {
    const tag = PERSONAL_DATA_PERSONAL;
    serveEntity('tags', tag);
    serveEntity('classifications', {
      id: uid('5c4d3e2f', 1),
      name: 'PersonalData',
      fullyQualifiedName: 'PersonalData',
      description: 'Personal data',
    });
    const fieldsAsked = serveDomainAsAsset();
    await renderApp(`/tag/${tag.fullyQualifiedName}/assets`);

    await expect
      .element(
        page.getByTestId(`table-data-card_${DOMAIN.fullyQualifiedName}`),
        { timeout: scaled(60_000) }
      )
      .toBeVisible();
    await expect.poll(() => fieldsAsked.length).toBeGreaterThan(0);

    await networkIdle();

    expect(fieldsAsked.flat()).not.toContain('domains');
  });
});
