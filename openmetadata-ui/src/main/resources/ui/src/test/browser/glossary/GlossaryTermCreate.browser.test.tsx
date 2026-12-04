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
 * Adding a term under another term: from a row's + action on the glossary,
 * and from a term's own Terms tab. The form sends the parent, and the new
 * term is listed under it.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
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
});
