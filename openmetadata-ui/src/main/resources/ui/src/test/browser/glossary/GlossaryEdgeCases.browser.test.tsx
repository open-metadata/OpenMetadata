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
 * playwright/e2e/Features/Glossary/GlossaryP3Tests.spec.ts: names with
 * special and unicode characters, odd searches, browser history, deep
 * nesting, missing glossaries and terms, and the reference URL rule. That the
 * server stores such names and values, and handles concurrent edits, is
 * GlossaryTermResourceIT's and BaseEntityIT's job.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { CreateGlossary } from '../../../generated/api/data/createGlossary';
import { Glossary } from '../../../generated/entity/data/glossary';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { currentUrl, renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import {
  expandRow,
  fillDescription,
  fillName,
  glossaryOf,
  openDrawer,
  searchTerms,
  sent,
  serveGlossaryPage,
  termLink,
  TermNode,
  waitForTerms,
} from './glossaryPage';

const GLOSSARY = glossaryOf('PW_Edge_Glossary', 81);

const serve = (terms: TermNode[] = [{ name: 'PW_Edge_Term' }]) => {
  const glossaries = [{ glossary: GLOSSARY, terms }];
  worker.use(
    http.get(
      '/api/v1/governance/intakeForms/entityType/:type',
      () => new HttpResponse(null, { status: 404 })
    ),
    http.get('/api/v1/metadata/types/name/:type/customProperties', () =>
      HttpResponse.json([])
    )
  );

  return { glossaries, requests: serveGlossaryPage(glossaries) };
};

const open = async (terms?: TermNode[]) => {
  const served = serve(terms);
  await renderApp(`/glossary/${GLOSSARY.fullyQualifiedName}`);
  await waitForTerms(terms?.[0].name ?? 'PW_Edge_Term');

  return served;
};

describe('Glossary edge cases', suiteTimeout(200_000), () => {
  test.each([
    ['special characters', 'Test_Glossary-123'],
    ['unicode characters', 'Glossary_日本語_123'],
  ])('a glossary named with %s is created and opened', async (_, name) => {
    const { glossaries } = serve();
    const creates: CreateGlossary[] = [];
    worker.use(
      http.post('/api/v1/glossaries', async ({ request }) => {
        const body = (await request.json()) as CreateGlossary;
        creates.push(body);
        const created: Glossary = { ...glossaryOf(body.name, 82) };
        glossaries.push({ glossary: created, terms: [] });

        return HttpResponse.json(created, { status: 201 });
      })
    );
    await renderApp(`/glossary/${GLOSSARY.fullyQualifiedName}`);
    await openDrawer(page.getByTestId('add-glossary'), 'Add Glossary');
    const form = page.getByTestId('add-glossary-form');
    await fillName(form, name);
    await fillDescription(form, 'Glossary with a special name');
    await userEvent.click(page.getByTestId('save-glossary'));

    await expect
      .element(page.getByTestId('entity-header-name'), {
        timeout: scaled(30_000),
      })
      .toHaveTextContent(name);

    expect(creates).toEqual([expect.objectContaining({ name })]);
  });

  test('the glossary page loads its list, header, votes and terms', async () => {
    await open();

    await expect.element(page.getByTestId('add-glossary')).toBeVisible();
    await expect
      .element(page.getByTestId('entity-header-name'))
      .toHaveTextContent(GLOSSARY.name);
    await expect.element(page.getByTestId('up-vote-btn')).toBeVisible();
    await expect
      .element(page.getByTestId('up-vote-count'))
      .toHaveTextContent('0');
    await expect.element(termLink('PW_Edge_Term')).toBeVisible();
  });

  test('a search for a special character is sent as typed and finds nothing', async () => {
    const { requests } = await open();
    await searchTerms('@');

    await expect
      .element(page.getByTestId('no-search-results-placeholder'))
      .toBeVisible();

    expect(sent(requests, 'search', { q: '@' })).toHaveLength(1);

    await searchTerms('');

    await expect.element(termLink('PW_Edge_Term')).toBeVisible();
  });

  test('rapid searches settle on the last one, and clearing lists the terms again', async () => {
    const { requests } = await open();
    for (let i = 0; i < 5; i++) {
      await searchTerms(`test${i}`);
    }

    await expect
      .element(page.getByTestId('no-search-results-placeholder'))
      .toBeVisible();
    await expect
      .poll(() => sent(requests, 'search').at(-1)?.params.q)
      .toBe('test4');

    await searchTerms('');

    await expect.element(termLink('PW_Edge_Term')).toBeVisible();
  });

  test('back and forward move between the glossary and a term', async () => {
    await open();
    await userEvent.click(termLink('PW_Edge_Term'));

    await expect
      .element(page.getByTestId('entity-header-display-name'))
      .toHaveTextContent('PW_Edge_Term');

    history.back();

    await expect
      .element(page.getByTestId('entity-header-name'))
      .toHaveTextContent(GLOSSARY.name);
    await expect
      .poll(currentUrl)
      .toBe(`/glossary/${GLOSSARY.fullyQualifiedName}`);

    history.forward();

    await expect
      .element(page.getByTestId('entity-header-display-name'))
      .toHaveTextContent('PW_Edge_Term');
  });

  test('ten nested levels open one level at a time', async () => {
    const nest = (level: number): TermNode => ({
      name: `Level${level}`,
      children: level < 10 ? [nest(level + 1)] : [],
    });
    await open([nest(1)]);

    await expandRow('Level1');

    await expect.element(termLink('Level2')).toBeVisible();

    await expandRow('Level2');

    await expect.element(termLink('Level3')).toBeVisible();

    await networkIdle();
  });

  test.each([
    ['glossary', 'glossaries', 'PW_Missing_Glossary', 'Glossary'],
    [
      'term',
      'glossaryTerms',
      `${GLOSSARY.fullyQualifiedName}.PW_Missing_Term`,
      'Glossary term',
    ],
  ])(
    'a %s that does not exist shows the not-found placeholder',
    async (_, endpoint, fqn, entity) => {
      serve();
      worker.use(
        http.get(`/api/v1/${endpoint}/name/:fqn`, () =>
          HttpResponse.json(
            { code: 404, message: `${endpoint} instance not found` },
            { status: 404 }
          )
        )
      );
      await renderApp(`/glossary/${fqn}`);

      await expect
        .element(page.getByText(`${entity} instance for ${fqn} not found`), {
          timeout: scaled(60_000),
        })
        .toBeVisible();
    }
  );

  test('a reference URL without http(s) is refused when creating a term', async () => {
    const { requests } = await open();
    await openDrawer(
      page.getByTestId('add-new-tag-button-header'),
      'Add Glossary Term'
    );
    const form = page.getByTestId('add-glossary-term-form');
    await fillName(form, 'TestTerm');
    await fillDescription(form, 'Test description');
    await userEvent.click(form.getByTestId('add-reference'));
    await userEvent.fill(form.getByCSS('#name-0'), 'BBC');
    await userEvent.fill(form.getByCSS('#url-0'), 'www.bbc.co.uk');
    await userEvent.click(page.getByTestId('save-glossary-term'));

    await expect
      .element(form.getByText('URL must start with http:// or https://'))
      .toBeVisible();

    expect(sent(requests, 'create')).toEqual([]);

    await userEvent.fill(form.getByCSS('#url-0'), 'https://www.bbc.co.uk');
    await userEvent.click(page.getByTestId('save-glossary-term'));

    await expect.element(form).not.toBeInTheDocument();

    expect(sent(requests, 'create')[0].body?.references).toEqual([
      { name: 'BBC', endpoint: 'https://www.bbc.co.uk' },
    ]);
  });

  test('a reference URL without http(s) is refused when editing a term', async () => {
    const { requests } = await open();
    await userEvent.click(termLink('PW_Edge_Term'));
    await userEvent.click(page.getByTestId('term-references-add-button'));
    const modal = page.getByTestId('glossary-term-references-modal');
    await userEvent.fill(modal.getByCSS('#references_0_name'), 'Wikipedia');
    await userEvent.fill(
      modal.getByCSS('#references_0_endpoint'),
      'en.wikipedia.org'
    );
    await userEvent.click(modal.getByTestId('save-btn'));

    await expect
      .element(modal.getByText('URL must start with http:// or https://'))
      .toBeVisible();

    expect(sent(requests, 'patch')).toEqual([]);

    await userEvent.fill(
      modal.getByCSS('#references_0_endpoint'),
      'https://en.wikipedia.org'
    );
    await userEvent.click(modal.getByTestId('save-btn'));

    await expect
      .element(page.getByTestId('reference-link-Wikipedia'))
      .toBeVisible();

    expect(sent(requests, 'patch')[0].ops).toContainEqual(
      expect.objectContaining({ path: '/references' })
    );
  });
});
