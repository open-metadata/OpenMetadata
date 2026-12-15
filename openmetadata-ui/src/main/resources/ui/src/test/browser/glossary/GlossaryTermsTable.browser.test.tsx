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
 * The glossary terms table: Expand All on a term's Terms tab, choosing and
 * ordering columns, editing a nested term without losing the expanded tree,
 * and expanding a term that a search already listed.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { cleanup } from 'vitest-browser-react';
import { page, userEvent } from 'vitest/browser';
// Registers the `getByCSS` locator.
import { Glossary } from '../../../generated/entity/data/glossary';
import '../entity-matrix/entityMatrix';
import { servePickers, USERS } from '../entity-matrix/entityMatrix';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import {
  glossaryOf,
  pickFormOption,
  searchTerms,
  sent,
  serveGlossaryPage,
  shownTerms,
  termLink,
  TermNode,
  termsTable,
  waitForTerms,
} from './glossaryPage';

const GLOSSARY = glossaryOf('PW_Table_Glossary', 21);
const NESTED: TermNode[] = [
  {
    name: 'PW_Level_1',
    children: [{ name: 'PW_Level_2', children: [{ name: 'PW_Level_3' }] }],
  },
];

const openGlossary = async (
  terms: TermNode[] = NESTED,
  glossary: Glossary = GLOSSARY
) => {
  const requests = serveGlossaryPage([{ glossary, terms }]);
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
  await waitForTerms(terms[0].name);

  return requests;
};

const expandAll = async () => {
  await userEvent.click(page.getByTestId('expand-collapse-all-button'));
  await networkIdle();
};

const headers = () =>
  termsTable()
    .getByRole('columnheader')
    .elements()
    .map((th) => th.textContent?.trim() ?? '')
    .filter(Boolean);

const rowKeys = () =>
  termsTable()
    .getByCSS('[role="row"][data-row-key]')
    .elements()
    .map((row) => row.dataset.rowKey ?? '');

const openColumns = async () => {
  await userEvent.click(page.getByTestId('column-dropdown'));

  await expect.element(page.getByTestId('column-dropdown-title')).toBeVisible();
};

const closeColumns = async () => {
  await userEvent.keyboard('{Escape}');

  await expect
    .element(page.getByTestId('column-dropdown-title'))
    .not.toBeInTheDocument();
};

const toggleColumns = async (keys: string[]) => {
  await openColumns();
  for (const key of keys) {
    await userEvent.click(page.getByTestId(`column-menu-item-${key}`));
  }
  await closeColumns();
};

/** Unmounts and mounts the page again, as a reload does. */
const reload = async () => {
  await cleanup();
  await renderApp(`/glossary/${GLOSSARY.fullyQualifiedName}`);
  await waitForTerms(NESTED[0].name);
};

describe('Glossary terms table', suiteTimeout(150_000), () => {
  test('Expand All on a term’s Terms tab loads every nested term under it', async () => {
    const requests = serveGlossaryPage([{ glossary: GLOSSARY, terms: NESTED }]);
    const parent = `${GLOSSARY.fullyQualifiedName}.PW_Level_1`;
    await renderApp(`/glossary/${parent}`);
    const tab = page.getByTestId('terms');

    await expect.element(tab, { timeout: scaled(60_000) }).toBeVisible();

    await userEvent.click(tab);
    await waitForTerms('PW_Level_2');

    await expandAll();

    await expect.element(termLink('PW_Level_3')).toBeVisible();

    expect(sent(requests, 'tree')).toHaveLength(1);
    expect(sent(requests, 'tree')[0].params.parent).toBeDefined();
  });

  test('chosen columns are shown and kept across a reload', async () => {
    await openGlossary();

    expect(headers()).toEqual([
      'Terms',
      'Description',
      'Status',
      'Owners',
      'Actions',
    ]);

    await toggleColumns(['reviewers', 'synonyms']);

    await expect
      .poll(headers)
      .toEqual(expect.arrayContaining(['Reviewer', 'Synonyms']));

    await reload();

    await expect
      .poll(headers)
      .toEqual(expect.arrayContaining(['Reviewer', 'Synonyms']));

    await toggleColumns(['reviewers', 'owners']);
    await reload();

    await expect.poll(headers).not.toContain('Reviewer');

    expect(headers()).not.toContain('Owners');
  });

  test('View All shows every column and Hide All leaves only the fixed ones', async () => {
    await openGlossary();

    await openColumns();
    const bulk = page.getByTestId('column-dropdown-action-button');

    await expect.element(bulk).toHaveTextContent('View All');

    await userEvent.click(bulk);
    await closeColumns();

    await expect
      .poll(headers)
      .toEqual([
        'Terms',
        'Description',
        'Status',
        'Reviewer',
        'Synonyms',
        'Owners',
        'Actions',
      ]);

    await reload();
    await openColumns();

    await expect.element(bulk).toHaveTextContent('Hide All');

    await userEvent.click(bulk);
    await closeColumns();

    await expect.poll(headers).toEqual(['Terms', 'Actions']);

    await reload();

    expect(headers()).toEqual(['Terms', 'Actions']);
  });

  test('dragging a column in the menu moves it in the table', async () => {
    await openGlossary();

    await openColumns();
    await userEvent.dragAndDrop(
      page.getByTestId('column-menu-item-owners'),
      page.getByTestId('column-menu-item-status')
    );

    await expect
      .poll(headers)
      .toEqual(['Terms', 'Description', 'Owners', 'Status', 'Actions']);
  });

  test('editing a nested term keeps the expanded tree and shows the change', async () => {
    const requests = await openGlossary();
    await expandAll();
    const fqn = `${GLOSSARY.fullyQualifiedName}.PW_Level_1.PW_Level_2`;
    const row = termsTable().getByCSS(`[data-row-key="${fqn}"]`);

    await expect.element(termLink('PW_Level_3')).toBeVisible();

    await userEvent.hover(row);
    await userEvent.click(row.getByTestId('edit-button'));
    const form = page.getByTestId('add-glossary-term-form');

    await expect
      .element(page.getByTestId('form-heading'))
      .toHaveTextContent('Edit Glossary Term');

    const editor = form.getByCSS('.om-block-editor[contenteditable="true"]');
    await userEvent.fill(editor, 'Updated description');
    await userEvent.click(page.getByTestId('save-glossary-term'));

    await expect.element(form).not.toBeInTheDocument();
    await expect
      .element(row.getByText('Updated description', { exact: true }))
      .toBeVisible();
    await expect.element(termLink('PW_Level_1')).toBeVisible();
    await expect.element(termLink('PW_Level_3')).toBeVisible();

    expect(sent(requests, 'patch')[0].ops).toContainEqual(
      expect.objectContaining({
        path: '/description',
        value: '<p>Updated description</p>',
      })
    );
  });

  test('editing a term’s display name sends only the new display name', async () => {
    const requests = await openGlossary([{ name: 'PW_Rename_Me' }]);
    const fqn = `${GLOSSARY.fullyQualifiedName}.PW_Rename_Me`;
    const row = termsTable().getByCSS(`[data-row-key="${fqn}"]`);

    await userEvent.hover(row);
    await userEvent.click(row.getByTestId('edit-button'));
    const form = page.getByTestId('add-glossary-term-form');
    await userEvent.fill(
      form.getByCSS('[id="root/displayName"]'),
      'PW Renamed Term'
    );
    await userEvent.click(page.getByTestId('save-glossary-term'));

    await expect.element(form).not.toBeInTheDocument();

    // The row is labelled by the display name.
    await expect.element(termLink('PW Renamed Term')).toBeVisible();

    expect(sent(requests, 'patch')[0].ops).toContainEqual({
      op: 'replace',
      path: '/displayName',
      value: 'PW Renamed Term',
    });
  });

  test('expanding a parent a search listed shows its child once, under it', async () => {
    await openGlossary([
      {
        name: 'AcmeParent',
        children: [{ name: 'AcmeChild' }, { name: 'PlatformMetrics' }],
      },
    ]);
    const parent = `${GLOSSARY.fullyQualifiedName}.AcmeParent`;
    const child = `${parent}.AcmeChild`;
    const sibling = `${parent}.PlatformMetrics`;

    await searchTerms('acme');

    await expect
      .poll(rowKeys, { timeout: scaled(10_000) })
      .toEqual([parent, child]);

    await userEvent.click(
      termsTable()
        .getByCSS(`[data-row-key="${parent}"]`)
        .getByTestId('expand-icon')
    );

    await expect.poll(rowKeys).toEqual([parent, child, sibling]);

    await userEvent.click(
      termsTable()
        .getByCSS(`[data-row-key="${parent}"]`)
        .getByTestId('expand-icon')
    );

    await expect.poll(rowKeys).toEqual([parent, child]);
  });

  test('owners and reviewers set from a row’s edit form are sent and listed in the row', async () => {
    servePickers();
    const requests = await openGlossary([{ name: 'PW_Owned_Term' }]);
    const fqn = `${GLOSSARY.fullyQualifiedName}.PW_Owned_Term`;
    const row = termsTable().getByCSS(`[data-row-key="${fqn}"]`);

    await userEvent.hover(row);
    await userEvent.click(row.getByTestId('edit-button'));
    const form = page.getByTestId('add-glossary-term-form');
    await pickFormOption(
      form,
      'owners',
      USERS[0].displayName ?? '',
      USERS[1].displayName ?? ''
    );
    await pickFormOption(
      form,
      'reviewers',
      USERS[2].displayName ?? '',
      USERS[1].displayName ?? ''
    );
    await userEvent.click(page.getByTestId('save-glossary-term'));

    await expect.element(form).not.toBeInTheDocument();

    expect(sent(requests, 'patch')[0].ops?.map((op) => op.path)).toEqual(
      expect.arrayContaining([
        expect.stringMatching(/^\/owners/),
        expect.stringMatching(/^\/reviewers/),
      ])
    );

    await toggleColumns(['reviewers']);

    await expect
      .element(row.getByTestId(USERS[2].displayName ?? ''))
      .toBeVisible();
    await expect
      .element(row.getByTestId(USERS[0].displayName ?? ''))
      .toBeVisible();
  });

  describe('dragging a term', () => {
    const rowOf = (name: string) =>
      termsTable()
        .getByRole('row')
        .filter({ has: page.getByTestId(name) });

    const drag = async (from: string, to: 'header' | string) => {
      await userEvent.dragAndDrop(
        rowOf(from),
        to === 'header'
          ? termsTable().getByRole('columnheader', { name: 'Terms' })
          : rowOf(to)
      );
    };

    const move = async (message: string) => {
      const modal = page.getByTestId('confirmation-modal');

      await expect.element(modal).toHaveTextContent(message);

      await userEvent.click(modal.getByRole('button', { name: 'Move' }));

      await expect.element(modal).not.toBeInTheDocument();

      await networkIdle();
    };

    test('onto another term asks to confirm, then sends that term as its parent', async () => {
      const requests = await openGlossary([
        { name: 'PW_Drag_Me' },
        { name: 'PW_Drop_Here' },
      ]);

      await drag('PW_Drag_Me', 'PW_Drop_Here');
      await move(
        'Click on Confirm if you’d like to move PW_Drag_Me term under PW_Drop_Here term.'
      );

      expect(sent(requests, 'patch')[0].ops).toContainEqual(
        expect.objectContaining({
          path: '/parent',
          value: {
            fullyQualifiedName: `${GLOSSARY.fullyQualifiedName}.PW_Drop_Here`,
          },
        })
      );
    });

    test('onto itself asks nothing and sends nothing', async () => {
      const requests = await openGlossary([
        { name: 'PW_Drag_Me' },
        { name: 'PW_Other' },
      ]);

      await drag('PW_Drag_Me', 'PW_Drag_Me');
      await networkIdle();

      await expect
        .element(page.getByTestId('confirmation-modal'))
        .not.toBeInTheDocument();

      expect(sent(requests, 'patch')).toEqual([]);
      expect(shownTerms()).toEqual(['PW_Drag_Me', 'PW_Other']);
    });

    test('onto a term that cannot hold it lists the problems and keeps Move disabled', async () => {
      const requests = await openGlossary([
        { name: 'PW_Drag_Me' },
        { name: 'PW_Drop_Here' },
      ]);
      const checks: unknown[] = [];
      worker.use(
        http.post(
          '/api/v1/glossaryTerms/:id/moveCheck',
          async ({ request }) => {
            checks.push(await request.json());

            return HttpResponse.json({
              problems: [
                {
                  term: `${GLOSSARY.fullyQualifiedName}.PW_Drag_Me`,
                  property: 'cost_center',
                  kind: 'nameClash',
                },
              ],
              total: 1,
            });
          }
        )
      );

      await drag('PW_Drag_Me', 'PW_Drop_Here');
      const modal = page.getByTestId('confirmation-modal');

      await expect
        .element(modal.getByTestId('glossary-term-move-problems'))
        .toHaveTextContent(
          `${GLOSSARY.fullyQualifiedName}.PW_Drag_Me declares cost_center, and the new parent or glossary already declares a property with that name. Rename one of them first.`
        );
      await expect
        .element(modal.getByRole('button', { name: 'Move' }))
        .toBeDisabled();

      expect(checks).toEqual([
        { parent: expect.objectContaining({ type: 'glossaryTerm' }) },
      ]);

      await networkIdle();

      expect(sent(requests, 'patch')).toEqual([]);
    });

    test('a refused check is shown and keeps Move disabled', async () => {
      await openGlossary([{ name: 'PW_Drag_Me' }, { name: 'PW_Drop_Here' }]);
      worker.use(
        http.post('/api/v1/glossaryTerms/:id/moveCheck', () =>
          HttpResponse.json(
            { code: 400, message: 'Cannot move a term under itself' },
            { status: 400 }
          )
        )
      );

      await drag('PW_Drag_Me', 'PW_Drop_Here');
      const modal = page.getByTestId('confirmation-modal');

      await expect
        .element(modal.getByTestId('glossary-term-move-check-error'))
        .toHaveTextContent('Cannot move a term under itself');
      await expect
        .element(modal.getByRole('button', { name: 'Move' }))
        .toBeDisabled();
    });

    test('cancelling the move confirmation sends nothing', async () => {
      const requests = await openGlossary([
        { name: 'PW_Drag_Me' },
        { name: 'PW_Drop_Here' },
      ]);
      await drag('PW_Drag_Me', 'PW_Drop_Here');
      const modal = page.getByTestId('confirmation-modal');

      await expect.element(modal).toBeVisible();

      await userEvent.click(modal.getByRole('button', { name: 'Cancel' }));

      await expect.element(modal).not.toBeInTheDocument();

      await networkIdle();

      expect(sent(requests, 'patch')).toEqual([]);
      expect(shownTerms()).toEqual(['PW_Drag_Me', 'PW_Drop_Here']);
    });

    test('a nested term onto the header moves it to the top level', async () => {
      const requests = await openGlossary([
        { name: 'PW_Parent', children: [{ name: 'PW_Child' }] },
      ]);
      await expandAll();

      await expect.element(termLink('PW_Child')).toBeVisible();

      await drag('PW_Child', 'header');
      await move(
        `Click on Confirm if you’d like to move PW_Child under ${GLOSSARY.displayName} .`
      );

      expect(sent(requests, 'patch')[0].ops).toContainEqual(
        expect.objectContaining({ path: '/parent', value: null })
      );
    });

    test('a child term onto the header of a term page is checked against its own glossary', async () => {
      const requests = serveGlossaryPage([
        { glossary: GLOSSARY, terms: NESTED },
      ]);
      const checks: unknown[] = [];
      worker.use(
        http.post(
          '/api/v1/glossaryTerms/:id/moveCheck',
          async ({ request }) => {
            checks.push(await request.json());

            return HttpResponse.json({ problems: [], total: 0 });
          }
        )
      );
      await renderApp(`/glossary/${GLOSSARY.fullyQualifiedName}.PW_Level_1`);
      const tab = page.getByTestId('terms');

      await expect.element(tab, { timeout: scaled(60_000) }).toBeVisible();

      await userEvent.click(tab);
      await waitForTerms('PW_Level_2');

      await drag('PW_Level_2', 'header');

      await expect
        .element(
          page
            .getByTestId('confirmation-modal')
            .getByRole('button', { name: 'Move' })
        )
        .toBeEnabled();

      expect(checks).toEqual([
        { parent: { id: GLOSSARY.id, type: 'glossary' } },
      ]);

      await move(
        `Click on Confirm if you’d like to move PW_Level_2 under ${GLOSSARY.displayName} .`
      );

      expect(sent(requests, 'patch')[0].ops).toContainEqual(
        expect.objectContaining({ path: '/parent', value: null })
      );
    });

    test('in a glossary with reviewers the move waits for the status to be confirmed', async () => {
      const reviewed: Glossary = {
        ...GLOSSARY,
        reviewers: [
          {
            id: '0a8f0c1e-0000-4000-8000-000000000901',
            type: 'user',
            name: 'pw_reviewer',
          },
        ],
      };
      const requests = await openGlossary(
        [{ name: 'PW_Drag_Me' }, { name: 'PW_Drop_Here' }],
        reviewed
      );

      await drag('PW_Drag_Me', 'PW_Drop_Here');
      const modal = page.getByTestId('confirmation-modal');
      const confirm = modal.getByRole('button', { name: 'Move' });

      await expect.element(confirm).toBeDisabled();

      await userEvent.click(modal.getByTestId('confirm-status-checkbox'));
      await move(
        'Click on Confirm if you’d like to move PW_Drag_Me term under PW_Drop_Here term.'
      );

      expect(sent(requests, 'patch')).toHaveLength(1);
    });
  });
});
