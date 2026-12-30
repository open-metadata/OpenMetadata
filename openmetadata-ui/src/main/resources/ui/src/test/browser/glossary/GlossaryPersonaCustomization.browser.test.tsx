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
 * playwright/e2e/Features/Glossary/GlossaryPersonaCustomization.spec.ts:
 * the persona Customize UI lists Relations Graph for glossaries and terms,
 * and saving a term layout untouched keeps every tab, Relations Graph
 * included, on the term page of the persona's user (the regression behind
 * PR #25886, where the editor seeded the layout from an incomplete tab list).
 */
import { http, HttpResponse } from 'msw';
import { afterEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { PageType } from '../../../generated/system/ui/page';
import {
  openCustomizeUI,
  PERSONA_USER,
  savedPage,
  saveLayout,
  serveDocStore,
  switchToPersonaUser,
} from '../customize-page/customizePage';
import { EMPTY_LIST, worker } from '../msw';
import { renderApp } from '../renderWithApp';
import { closeToasts } from '../session';
import { scaled, suiteTimeout } from '../timeouts';
import { glossaryOf, serveGlossaryPage } from './glossaryPage';

const GLOSSARY = glossaryOf('PW_Persona_Glossary', 61);
const TERM_FQN = `${GLOSSARY.fullyQualifiedName}.PW_Persona_Term`;

const GLOSSARY_TABS = ['terms', 'review', 'relations_graph', 'activity_feed'];
const TERM_TABS = [
  'overview',
  'glossary_terms',
  'assets',
  'activity_feed',
  'relations_graph',
  'custom_properties',
  'data_observability',
];

const tabCard = () => page.getByTestId('customize-tab-card');

const editorTabIds = () =>
  [
    ...tabCard()
      .element()
      .querySelectorAll<HTMLElement>('[data-testid^="tab-"]'),
  ].map((tab) => tab.dataset.testid?.replace(/^tab-/, ''));

/** Walks Customize UI > Governance > `label` to the persona's editor. */
const openEditor = async (label: string) => {
  const store = serveDocStore();
  worker.use(
    // The editor previews the glossary widgets on placeholder data: no terms.
    http.get('/api/v1/glossaryTerms', () => HttpResponse.json(EMPTY_LIST))
  );
  const picker = await openCustomizeUI('Governance');
  await userEvent.click(picker.getByText(label, { exact: true }));

  await expect.element(tabCard(), { timeout: scaled(60_000) }).toBeVisible();

  return store;
};

describe('Glossary persona customization', suiteTimeout(150_000), () => {
  afterEach(closeToasts);

  test('Customize UI lists every Glossary Term tab, Relations Graph included', async () => {
    await openEditor('Glossary Term');

    expect(editorTabIds()).toEqual(TERM_TABS);
  });

  test('Customize UI lists Relations Graph at the Glossary level', async () => {
    await openEditor('Glossary');

    expect(editorTabIds()).toEqual(GLOSSARY_TABS);
  });

  test('saving a Glossary Term layout untouched keeps Relations Graph on the term page', async () => {
    const store = await openEditor('Glossary Term');

    await saveLayout('created');

    expect(
      savedPage(store, PageType.GlossaryTerm)?.tabs?.map((tab) => tab.id)
    ).toEqual(TERM_TABS);

    await switchToPersonaUser();
    serveGlossaryPage([
      { glossary: GLOSSARY, terms: [{ name: 'PW_Persona_Term' }] },
    ]);
    worker.use(
      http.get('/api/v1/rdf/status', () =>
        HttpResponse.json({ enabled: false })
      ),
      http.get('/api/v1/metrics', () => HttpResponse.json(EMPTY_LIST))
    );
    await renderApp(`/glossary/${TERM_FQN}`, PERSONA_USER);
    const relationsGraph = page.getByRole('tab', { name: 'Relations Graph' });

    await expect
      .element(relationsGraph, { timeout: scaled(60_000) })
      .toBeVisible();

    for (const name of [
      'Overview',
      'Glossary Terms',
      'Assets',
      'Activity Feeds & Tasks',
      'Custom Properties',
      'Data Observability',
    ]) {
      await expect.element(page.getByRole('tab', { name })).toBeVisible();
    }

    await userEvent.click(relationsGraph);

    // OntologyExplorer is a lazy chunk; cold under coverage it outlasts the default wait.
    await expect
      .element(page.getByTestId('ontology-explorer'), {
        timeout: scaled(60_000),
      })
      .toBeVisible();
  });
});
