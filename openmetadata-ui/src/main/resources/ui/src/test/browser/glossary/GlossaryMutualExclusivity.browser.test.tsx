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
 * The glossary term picker on a table page against mutually exclusive
 * glossaries and terms: radio vs checkbox rows, a pick unpicking its
 * exclusive siblings only, and what the page saves.
 * playwright/e2e/Features/Glossary/GlossaryMutualExclusivity.spec.ts.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { cleanup } from 'vitest-browser-react';
import { Locator, page, userEvent } from 'vitest/browser';
import { openPanel, panel } from '../entity-matrix/entityColumnPanel.contract';
import {
  childRow,
  ChildServer,
  entityConfig,
  EntityPage,
  mountEntityPage,
  openChildrenTab,
  openPicker,
  setSelected,
  tagFqns,
} from '../entity-matrix/entityMatrix';
import { ADMIN } from '../fixtures/personas';
import { worker } from '../msw';
import { renderApp } from '../renderWithApp';
import { suiteTimeout } from '../timeouts';
import {
  expectCheckbox,
  expectPicked,
  expectRadio,
  MeTerm,
  serveMeGlossary,
  treeNode,
} from './glossaryMutualExclusivity';
import {
  glossaryOf,
  sent,
  serveGlossaryPage,
  termsTable,
  waitForTerms,
} from './glossaryPage';

const TABLE = entityConfig('Table');
const SEARCH = 'Search Glossary Terms';

const G = 'PW_ME_Glossary';
const at = (...path: string[]) => [G, ...path].join('.');
const children = (prefix: string, count: number) =>
  Array.from({ length: count }, (_, i) => ({ name: `${prefix}${i + 1}` }));

// One ME term and one that is not, side by side in a non-ME glossary.
const MIXED: MeTerm[] = [
  { name: 'MEParent', mutuallyExclusive: true, children: children('A', 3) },
  { name: 'NonMEParent', children: children('B', 3) },
];
const [A1, A2, A3] = ['A1', 'A2', 'A3'].map((n) => at('MEParent', n));
const [B1, B2, B3] = ['B1', 'B2', 'B3'].map((n) => at('NonMEParent', n));

const mountTable = () => mountEntityPage(TABLE, ADMIN);

/**
 * Opens the picker from `trigger` and searches for the glossary; the search
 * has landed once `shown` (a nested term, absent from the collapsed tree) is.
 */
const openAndSearch = async (
  shown: string,
  trigger: Locator = page
    .getByTestId('KnowledgePanel.GlossaryTerms')
    .getByTestId('add-tag')
) => {
  await openPicker(trigger, page.getByPlaceholder(SEARCH));
  await userEvent.fill(page.getByPlaceholder(SEARCH), G);

  await expect.element(treeNode(shown)).toBeVisible();
};

const pick = (fqn: string, picked = true) => setSelected(treeNode(fqn), picked);

describe(
  'Glossary mutual exclusivity in the term picker',
  suiteTimeout(150_000),
  () => {
    test('children of a mutually exclusive term render radios, others checkboxes', async () => {
      await mountTable();
      serveMeGlossary(G, false, MIXED);
      await openAndSearch(A1);

      for (const fqn of [A1, A2, A3]) {
        await expectRadio(fqn);
      }
      for (const fqn of [B1, B2, B3]) {
        await expectCheckbox(fqn);
      }
    });

    test('picking a child of a mutually exclusive term unpicks its sibling', async () => {
      await mountTable();
      serveMeGlossary(G, false, MIXED);
      await openAndSearch(A1);

      await pick(A1);
      await expectPicked([A1], true);

      await pick(A2);
      await expectPicked([A2], true);
      await expectPicked([A1], false);

      await pick(A3);
      await expectPicked([A3], true);
      await expectPicked([A1, A2], false);
    });

    test('every child of a term that is not mutually exclusive can be picked', async () => {
      await mountTable();
      serveMeGlossary(G, false, MIXED);
      await openAndSearch(B1);

      for (const fqn of [B1, B2, B3]) {
        await pick(fqn);
      }

      await expectPicked([B1, B2, B3], true);
    });

    test('a picked child of a mutually exclusive term can be unpicked', async () => {
      await mountTable();
      serveMeGlossary(G, false, MIXED);
      await openAndSearch(A1);

      await pick(A1);
      await expectPicked([A1], true);

      await pick(A1, false);
      await expectPicked([A1], false);
    });

    test('exclusive siblings swap while picks under another parent stay', async () => {
      await mountTable();
      serveMeGlossary(G, false, MIXED);
      await openAndSearch(A1);

      await pick(B1);
      await pick(B2);
      await pick(A1);

      await expectPicked([B1, B2, A1], true);

      await pick(A2);

      await expectPicked([A2, B1, B2], true);
      await expectPicked([A1], false);
    });

    test('applying a child of a mutually exclusive term saves it on the table', async () => {
      const { server } = await mountTable();
      serveMeGlossary(G, false, MIXED);
      await openAndSearch(A1);

      await pick(A1);
      await userEvent.click(page.getByTestId('update-btn'));

      await expect.poll(() => server.patches.length).toBe(1);

      expect(tagFqns(server.current())).toEqual([A1]);

      await expect
        .element(
          page
            .getByTestId('KnowledgePanel.GlossaryTerms')
            .getByTestId(`tag-${A1}`)
        )
        .toBeVisible();
    });

    test('a child of a mutually exclusive term applied from the column panel is saved on the column', async () => {
      // The column panel counts the column's tests and incidents; it has none.
      worker.use(
        http.get('/api/v1/dataQuality/testCases', () =>
          HttpResponse.json({ data: [], paging: { total: 0 } })
        ),
        http.get('/api/v1/dataQuality/testCases/search/list', () =>
          HttpResponse.json({ data: [], paging: { total: 0 } })
        ),
        http.get('/api/v1/dataQuality/testCases/testCaseIncidentStatus', () =>
          HttpResponse.json({ data: [], paging: { total: 0 } })
        )
      );
      const entity: EntityPage = await mountTable();
      const child = entity.child as ChildServer;
      serveMeGlossary(G, false, MIXED);
      await openChildrenTab(TABLE);
      await openPanel(childRow(TABLE), 'column-name');

      await openAndSearch(A1, panel().getByTestId('edit-glossary-terms'));
      await expectRadio(A1);
      await pick(A1);
      await userEvent.click(page.getByTestId('update-btn'));

      await expect.poll(() => tagFqns(child.current())).toEqual([A1]);
      await expect.element(panel().getByTestId(`tag-${A1}`)).toBeVisible();

      expect(child.writes()).toHaveLength(1);
    });

    test('top-level terms of a mutually exclusive glossary render radios and swap', async () => {
      await mountTable();
      serveMeGlossary(G, true, [{ name: 'T1' }, { name: 'T2' }]);
      await openAndSearch(at('T1'));

      await expectRadio(at('T1'));
      await expectRadio(at('T2'));

      await pick(at('T1'));
      await expectPicked([at('T1')], true);

      await pick(at('T2'));
      await expectPicked([at('T2')], true);
      await expectPicked([at('T1')], false);
    });

    test('under a mutually exclusive term, a non-exclusive child’s children stay multi-pick', async () => {
      await mountTable();
      serveMeGlossary(G, false, [
        {
          name: 'GP',
          mutuallyExclusive: true,
          children: [
            { name: 'NonME', children: children('D', 2) },
            {
              name: 'MESib',
              mutuallyExclusive: true,
              children: children('E', 2),
            },
          ],
        },
      ]);
      const [D1, D2] = ['D1', 'D2'].map((n) => at('GP', 'NonME', n));
      const [E1, E2] = ['E1', 'E2'].map((n) => at('GP', 'MESib', n));
      await openAndSearch(D1);

      await expectCheckbox(D1);
      await expectRadio(E1);

      await pick(D1);
      await pick(D2);

      await expectPicked([D1, D2], true);

      await pick(E1);
      await pick(E2);

      await expectPicked([E2, D1, D2], true);
      await expectPicked([E1], false);
    });

    test('a non-exclusive term in a mutually exclusive glossary keeps its children multi-pick', async () => {
      await mountTable();
      serveMeGlossary(G, true, [{ name: 'NonME', children: children('C', 3) }]);
      const picks = ['C1', 'C2', 'C3'].map((n) => at('NonME', n));
      await openAndSearch(picks[0]);

      for (const fqn of picks) {
        await expectCheckbox(fqn);
        await pick(fqn);
      }

      await expectPicked(picks, true);
    });
  }
);

describe(
  'Turning mutual exclusivity on for a term with children',
  suiteTimeout(150_000),
  () => {
    test('the edit form sends the flag; the stored term keeps its children multi-pick', async () => {
      const glossary = glossaryOf('PW_ME_Toggle', 41);
      const requests = serveGlossaryPage([
        {
          glossary,
          terms: [{ name: 'Parent', children: children('Child', 2) }],
        },
      ]);
      // The edit drawer's extras: no intake form, no custom properties.
      worker.use(
        http.get(
          '/api/v1/governance/intakeForms/entityType/:type',
          () => new HttpResponse(null, { status: 404 })
        ),
        http.get('/api/v1/metadata/types/name/:type/customProperties', () =>
          HttpResponse.json([])
        )
      );
      await renderApp(`/glossary/${glossary.fullyQualifiedName}`);
      await waitForTerms('Parent');
      const row = termsTable().getByCSS(
        `[data-row-key="${glossary.fullyQualifiedName}.Parent"]`
      );
      await userEvent.hover(row);
      await userEvent.click(row.getByTestId('edit-button'));
      const form = page.getByTestId('add-glossary-term-form');

      await expect
        .element(page.getByTestId('form-heading'))
        .toHaveTextContent('Edit Glossary Term');

      await userEvent.click(form.getByTestId('mutually-exclusive-button'));

      await expect.element(form.getByTestId('form-item-alert')).toBeVisible();

      await userEvent.click(page.getByTestId('save-glossary-term'));

      await expect.element(form).not.toBeInTheDocument();

      const ops = sent(requests, 'patch')[0].ops ?? [];

      expect(ops).toContainEqual(
        expect.objectContaining({ path: '/mutuallyExclusive', value: true })
      );

      // A term's flag is fixed at creation: the server ignores the PATCH
      // (GlossaryTermResourceIT#patch_mutuallyExclusive_afterCreation_isIgnored),
      // so the picker still reads the children as multi-pick.
      await cleanup();
      await mountTable();
      serveMeGlossary(G, false, [
        {
          name: 'Parent',
          mutuallyExclusive: false,
          children: children('Child', 2),
        },
      ]);
      await openAndSearch(at('Parent', 'Child1'));

      await expectCheckbox(at('Parent', 'Child1'));
      await expectCheckbox(at('Parent', 'Child2'));
    });
  }
);
