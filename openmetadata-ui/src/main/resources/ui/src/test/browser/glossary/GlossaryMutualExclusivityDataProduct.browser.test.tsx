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
 * The glossary term field of the Add Data Product form against mutually
 * exclusive glossaries and terms, browsed by expanding the lazy tree (each
 * level read by `directChildrenOf`) rather than searched.
 * playwright/e2e/Features/Glossary/GlossaryMutualExclusivityDataProductTree.spec.ts.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  openPicker,
  servePickers,
  setSelected,
} from '../entity-matrix/entityMatrix';
import { DATA_PRODUCTS, DOMAINS } from '../fixtures/domains';
import { worker } from '../msw';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import {
  expectCheckbox,
  expectPicked,
  expectRadio,
  MeTerm,
  serveMeGlossary,
  treeNode,
} from './glossaryMutualExclusivity';

const G = 'PW_ME_DP_Glossary';
const at = (...path: string[]) => [G, ...path].join('.');
const children = (prefix: string, count: number) =>
  Array.from({ length: count }, (_, i) => ({ name: `${prefix}${i + 1}` }));

const popover = () => page.getByTestId('glossary-terms-popover');
const form = () => page.getByTestId('add-domain-form');

/**
 * Opens the Add Data Product drawer with `terms` served, opens its glossary
 * term field and expands `path` (the glossary, then terms) one level at a
 * time. Returns the creates the form sent.
 */
const openTree = async (
  glossaryExclusive: boolean,
  terms: MeTerm[],
  path: string[]
) => {
  servePickers();
  const creates: Record<string, unknown>[] = [];
  worker.use(
    // The Add Data Product form's extras: no intake form, no custom properties.
    http.get(
      '/api/v1/governance/intakeForms/entityType/:type',
      () => new HttpResponse(null, { status: 404 })
    ),
    http.get('/api/v1/metadata/types/name/:type/customProperties', () =>
      HttpResponse.json([])
    ),
    http.post('/api/v1/dataProducts', async ({ request }) => {
      const body = (await request.json()) as Record<string, unknown>;
      creates.push(body);

      return HttpResponse.json(
        { ...DATA_PRODUCTS[0], ...body, id: DATA_PRODUCTS[0].id },
        { status: 201 }
      );
    })
  );
  serveMeGlossary(G, glossaryExclusive, terms);
  await renderApp('/dataProduct');
  const add = page.getByTestId('add-entity-button');

  await expect.element(add, { timeout: scaled(60_000) }).toBeVisible();

  await userEvent.click(add);

  await expect
    .element(page.getByTestId('form-heading'))
    .toHaveTextContent('Add Data Product');
  // A press while the drawer slides in lands on a moving button and is dropped.
  await expect
    .poll(() => document.querySelectorAll('[data-entering]').length)
    .toBe(0);

  await openPicker(
    page.getByTestId('glossary-terms'),
    popover().getByRole('treegrid')
  );
  for (const label of path) {
    const row = popover().getByRole('row', { name: label, exact: true });
    await userEvent.click(row.getByTestId('tree-expand-btn'));

    await expect.element(row).toHaveAttribute('aria-expanded', 'true');
  }

  return creates;
};

const pick = (fqn: string, picked = true) => setSelected(treeNode(fqn), picked);

const ME_PARENT: MeTerm[] = [
  { name: 'Parent', mutuallyExclusive: true, children: children('Child', 3) },
];
const NON_ME_PARENT: MeTerm[] = [
  { name: 'Parent', children: children('Child', 3) },
];
const [C1, C2, C3] = ['Child1', 'Child2', 'Child3'].map((n) => at('Parent', n));

describe(
  'Glossary mutual exclusivity in the Add Data Product form',
  suiteTimeout(150_000),
  () => {
    test('children of a mutually exclusive term render radios', async () => {
      await openTree(false, ME_PARENT, [G, 'Parent']);

      await expectRadio(C1);
      await expectRadio(C2);
    });

    test('children of a term that is not mutually exclusive render checkboxes', async () => {
      await openTree(false, NON_ME_PARENT, [G, 'Parent']);

      await expectCheckbox(C1);
      await expectCheckbox(C2);
    });

    test('picking a child of a mutually exclusive term unpicks its sibling', async () => {
      await openTree(false, ME_PARENT, [G, 'Parent']);

      await pick(C1);
      await expectPicked([C1], true);

      await pick(C2);
      await expectPicked([C2], true);
      await expectPicked([C1], false);

      await pick(C3);
      await expectPicked([C3], true);
      await expectPicked([C1, C2], false);
    });

    test('every child of a term that is not mutually exclusive can be picked', async () => {
      await openTree(false, NON_ME_PARENT, [G, 'Parent']);

      for (const fqn of [C1, C2, C3]) {
        await pick(fqn);
      }

      await expectPicked([C1, C2, C3], true);
    });

    test('a picked child of a mutually exclusive term can be unpicked', async () => {
      await openTree(false, ME_PARENT, [G, 'Parent']);

      await pick(C1);
      await expectPicked([C1], true);

      await pick(C1, false);
      await expectPicked([C1], false);
    });

    test('a picked child of a mutually exclusive term is sent with the new data product', async () => {
      const creates = await openTree(false, ME_PARENT, [G, 'Parent']);

      await pick(C1);
      await userEvent.keyboard('{Escape}');

      await expect.element(popover()).not.toBeInTheDocument();

      await userEvent.fill(form().getByCSS('[id="root/name"]'), 'PW_ME_DP');
      await userEvent.click(
        form().getByCSS('.om-block-editor[contenteditable="true"]')
      );
      await userEvent.keyboard('Data product with an exclusive term');
      const domainInput = page
        .getByTestId('domain-select')
        .getByRole('combobox');
      await userEvent.click(domainInput);
      await userEvent.fill(domainInput, DOMAINS[0].displayName ?? '');
      await userEvent.click(
        page.getByRole('option', { name: DOMAINS[0].displayName })
      );
      await userEvent.keyboard('{Escape}');
      await userEvent.click(page.getByTestId('save-btn'));

      await expect.poll(() => creates.length).toBe(1);

      expect(creates[0]).toEqual(
        expect.objectContaining({
          name: 'PW_ME_DP',
          tags: [expect.objectContaining({ tagFQN: C1, source: 'Glossary' })],
        })
      );
    });

    test('top-level terms of a mutually exclusive glossary render radios and swap', async () => {
      await openTree(true, [{ name: 'T1' }, { name: 'T2' }], [G]);
      const [t1, t2] = [at('T1'), at('T2')];

      await expectRadio(t1);
      await expectRadio(t2);

      await pick(t1);
      await expectPicked([t1], true);

      await pick(t2);
      await expectPicked([t2], true);
      await expectPicked([t1], false);
    });
  }
);
