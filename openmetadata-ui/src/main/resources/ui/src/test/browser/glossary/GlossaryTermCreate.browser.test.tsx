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
 * Adding a term: under another term (from a row's + action and from a term's
 * Terms tab), and with the optional fields filled in. The form sends what was
 * entered, and the new term is listed.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { servePickers, USERS } from '../entity-matrix/entityMatrix';
import { GLOSSARY_TERMS } from '../fixtures/glossary';
import { PERSONAL_DATA_PERSONAL, PII_NONE } from '../fixtures/tags';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import {
  expandRow,
  fillDescription,
  fillName,
  glossaryOf,
  openDrawer,
  sent,
  serveGlossaryPage,
  termLink,
  termsTable,
  waitForTerms,
} from './glossaryPage';

const GLOSSARY = glossaryOf('PW_Create_Glossary', 31);
const PARENT = `${GLOSSARY.fullyQualifiedName}.PW_Parent`;

const serve = () => {
  const requests = serveGlossaryPage([
    { glossary: GLOSSARY, terms: [{ name: 'PW_Parent' }] },
  ]);
  // No intake form or custom properties configured.
  worker.use(
    http.get(
      '/api/v1/governance/intakeForms/entityType/:type',
      () => new HttpResponse(null, { status: 404 })
    ),
    http.get('/api/v1/metadata/types/name/:type/customProperties', () =>
      HttpResponse.json([])
    )
  );

  return requests;
};

const fillAndSave = async () => {
  const form = page.getByTestId('add-glossary-term-form');
  await fillName(form, 'PW_Child');
  await fillDescription(form, 'Child term');
  await userEvent.click(page.getByTestId('save-glossary-term'));

  await expect.element(form).not.toBeInTheDocument();

  await networkIdle();
};

describe('Adding a child glossary term', suiteTimeout(150_000), () => {
  test('a row’s + action adds the term under that row’s term', async () => {
    const requests = serve();
    await renderApp(`/glossary/${GLOSSARY.fullyQualifiedName}`);
    await waitForTerms('PW_Parent');

    await openDrawer(
      termsTable()
        .getByCSS(`[data-row-key="${PARENT}"]`)
        .getByTestId('add-classification'),
      'Add Glossary Term'
    );
    await fillAndSave();

    expect(sent(requests, 'create')[0].body).toEqual(
      expect.objectContaining({
        name: 'PW_Child',
        glossary: GLOSSARY.fullyQualifiedName,
        parent: PARENT,
      })
    );

    await expandRow('PW_Parent');

    await expect.element(termLink('PW_Child')).toBeVisible();
  });

  test('a term’s Terms tab adds the term under that term', async () => {
    const requests = serve();
    await renderApp(`/glossary/${PARENT}`);
    const tab = page.getByTestId('terms');

    await expect.element(tab, { timeout: scaled(60_000) }).toBeVisible();

    await userEvent.click(tab);

    const add = page.getByTestId('glossary-term-add-button-menu');

    await expect.element(add).toBeVisible();

    await userEvent.click(add);
    await openDrawer(
      page.getByRole('menuitem', { name: 'Glossary Term' }),
      'Add Glossary Term'
    );
    await fillAndSave();

    expect(sent(requests, 'create')[0].body).toEqual(
      expect.objectContaining({ name: 'PW_Child', parent: PARENT })
    );

    await expect.element(termLink('PW_Child')).toBeVisible();
  });

  test('synonyms entered in the form are sent with the term', async () => {
    const requests = serve();
    await renderApp(`/glossary/${GLOSSARY.fullyQualifiedName}`);
    await openDrawer(
      page.getByTestId('add-new-tag-button-header'),
      'Add Glossary Term'
    );
    const form = page.getByTestId('add-glossary-term-form');
    const synonyms = form.getByTestId('synonyms');
    for (const synonym of ['PW_Syn_1', 'PW_Syn_2']) {
      await userEvent.fill(synonyms.getByRole('combobox'), synonym);
      await userEvent.keyboard('{Enter}');

      await expect.element(synonyms).toHaveTextContent(synonym);
    }
    await fillAndSave();

    expect(sent(requests, 'create')[0].body?.synonyms).toEqual([
      'PW_Syn_1',
      'PW_Syn_2',
    ]);
  });

  test('references entered in the form are sent with the term', async () => {
    const requests = serve();
    await renderApp(`/glossary/${GLOSSARY.fullyQualifiedName}`);
    await openDrawer(
      page.getByTestId('add-new-tag-button-header'),
      'Add Glossary Term'
    );
    const form = page.getByTestId('add-glossary-term-form');
    const references = [
      { name: 'PW_Ref_1', endpoint: 'https://example.com/ref-1' },
      { name: 'PW_Ref_2', endpoint: 'https://example.com/ref-2' },
    ];
    for (const [i, reference] of references.entries()) {
      await userEvent.click(form.getByTestId('add-reference'));
      await userEvent.fill(form.getByCSS(`#name-${i}`), reference.name);
      await userEvent.fill(form.getByCSS(`#url-${i}`), reference.endpoint);
    }
    await fillAndSave();

    expect(sent(requests, 'create')[0].body?.references).toEqual(references);
  });

  test('related terms, tags and owners picked in the form are sent with the term', async () => {
    servePickers();
    const requests = serve();
    await renderApp(`/glossary/${GLOSSARY.fullyQualifiedName}`);
    await openDrawer(
      page.getByTestId('add-new-tag-button-header'),
      'Add Glossary Term'
    );
    const form = page.getByTestId('add-glossary-term-form');

    await userEvent.click(form.getByTestId('tags-container'));
    const menu = page.getByTestId('drop-down-menu');
    await userEvent.fill(
      menu.getByTestId('search-input'),
      PERSONAL_DATA_PERSONAL.fullyQualifiedName ?? ''
    );

    // Each picker searches after a debounce and replaces its list: wait for
    // the search to land (the other options leave) before picking.
    await expect
      .element(menu.getByTestId(PII_NONE.fullyQualifiedName ?? ''))
      .not.toBeInTheDocument();

    await userEvent.click(
      menu.getByTestId(PERSONAL_DATA_PERSONAL.fullyQualifiedName ?? '')
    );
    await userEvent.keyboard('{Escape}');

    await expect.element(menu).not.toBeInTheDocument();

    const related = GLOSSARY_TERMS[0];
    await userEvent.click(form.getByTestId('related-terms'));
    await userEvent.fill(
      page.getByPlaceholder('Search Glossary Terms'),
      related.displayName ?? ''
    );

    await expect
      .element(
        page.getByTestId(`tree-node-${GLOSSARY_TERMS[1].fullyQualifiedName}`)
      )
      .not.toBeInTheDocument();

    await userEvent.click(
      page.getByTestId(`tree-node-${related.fullyQualifiedName}`)
    );
    await userEvent.keyboard('{Escape}');

    const owner = USERS[0];
    await userEvent.fill(
      form.getByTestId('owners').getByRole('combobox'),
      owner.displayName ?? ''
    );

    await expect
      .element(page.getByRole('option', { name: USERS[1].displayName }))
      .not.toBeInTheDocument();

    await userEvent.click(
      page.getByRole('option', { name: owner.displayName, exact: false })
    );

    await fillAndSave();

    const body = sent(requests, 'create')[0].body;

    expect(body?.tags?.map((t) => t.tagFQN)).toEqual([
      PERSONAL_DATA_PERSONAL.fullyQualifiedName,
    ]);
    expect(body?.relatedTerms).toEqual([related.fullyQualifiedName]);
    expect(body?.owners).toEqual([
      expect.objectContaining({ id: owner.id, type: 'user' }),
    ]);
  });
});
