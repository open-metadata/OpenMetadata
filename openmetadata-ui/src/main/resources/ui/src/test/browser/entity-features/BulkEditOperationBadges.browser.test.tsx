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
 * The bulk edit grid's operation badges, summary and search, ported from
 * playwright/e2e/Features/BulkEditOperationBadges.spec.ts, for a glossary and
 * a database service. The page exports the entity's CSV (an async job whose
 * result arrives over the websocket), shows each row with its operation, and
 * re-labels a row once a cell is edited. Real page; only the network is mocked.
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { activeCell, selectCell, withCsvJobs } from '../bulk-import/bulkImport';
import '../entity-matrix/entityMatrix';
import {
  csvOf,
  ENTITY_UPDATED,
  pushSocket,
  RECURSIVE_HEADER,
  serveCsvExport,
  serveCsvImport,
} from '../fixtures/csvImport';
import { serveEntity } from '../fixtures/entityPage';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

/** glossaryCsvDocumentation.json's headers. */
const GLOSSARY_HEADER = [
  'parent',
  'name*',
  'displayName',
  'description',
  'synonyms',
  'relatedTerms',
  'references',
  'tags',
  'reviewers',
  'owner',
  'glossaryStatus',
  'color',
  'iconURL',
  'domains',
  'extension',
];

const glossaryRow = (name: string) =>
  GLOSSARY_HEADER.map(
    (column) =>
      ({
        'name*': name,
        displayName: `${name} display`,
        description: `${name} description`,
        glossaryStatus: 'Approved',
      }[column] ?? '')
  );

const serviceRow = (name: string, entityType: string, fqn: string) =>
  RECURSIVE_HEADER.map(
    (column) =>
      ({
        'name*': name,
        'entityType*': entityType,
        fullyQualifiedName: fqn,
      }[column] ?? '')
  );

const TERMS = ['pw_term_alpha', 'pw_term_beta'];
const SERVICE = 'pw_db_service';
const DATABASE = 'pw_bulk_database';

const TARGETS = {
  glossary: {
    url: '/bulk/edit/glossary/pw_glossary',
    endpoint: 'glossaries',
    name: 'pw_glossary',
    header: GLOSSARY_HEADER,
    csv: csvOf(GLOSSARY_HEADER, TERMS.map(glossaryRow)),
  },
  databaseService: {
    url: `/bulk/edit/databaseService/${SERVICE}`,
    endpoint: 'services/databaseServices',
    name: SERVICE,
    header: RECURSIVE_HEADER,
    csv: csvOf(RECURSIVE_HEADER, [
      serviceRow(DATABASE, 'database', `${SERVICE}.${DATABASE}`),
      serviceRow(
        'pw_bulk_schema',
        'databaseSchema',
        `${SERVICE}.${DATABASE}.pw_bulk_schema`
      ),
    ]),
  },
};

const rows = () => page.getByCSS('.rdg-row');
const count = (operation: string) =>
  page.getByCSS(`.bulk-edit-operation-summary-count-${operation}`);
const badges = (operation: string) =>
  page.getByCSS(`.bulk-edit-operation-badge-${operation}`);
const searchInput = () =>
  page.getByTestId('bulk-edit-search').getByCSS('input');

/** Opens the bulk edit page of `target`; its export lands in the grid. */
const open = async (target: (typeof TARGETS)[keyof typeof TARGETS]) => {
  const socket = pushSocket();
  serveCsvImport(target.header, () => ENTITY_UPDATED, socket);
  serveEntity(target.endpoint, {
    id: '7c2e3f90-0000-4000-8000-000000000901',
    name: target.name,
    fullyQualifiedName: target.name,
  });
  const exports = serveCsvExport(socket, () => target.csv);
  await renderApp(target.url, undefined, { wrap: withCsvJobs(socket) });

  await expect
    .element(page.getByCSS('.rdg-header-row'), { timeout: scaled(60_000) })
    .toBeVisible();
  await expect.poll(() => rows().elements().length).toBeGreaterThan(1);

  return exports;
};

/** Types `text` into the glossary row's Display Name cell, as a user would. */
const editDisplayName = async (text: string) => {
  // The grid leads with the Operation column, then Name and Parent.
  await selectCell(
    ['operation', 'name', 'parent', 'displayName'],
    0,
    'displayName'
  );
  await userEvent.keyboard('{Enter}');
  const box = page.getByCSS('.rdg-editor-container').getByRole('textbox');
  await userEvent.fill(box, text);
  await userEvent.keyboard('{Enter}');

  await expect.element(box).not.toBeInTheDocument();
  await expect.element(activeCell()).toHaveTextContent(text);
};

describe('Bulk edit operation badges and search', suiteTimeout(150_000), () => {
  test('glossary: every unchanged row shows No change, and the summary counts them', async () => {
    const exports = await open(TARGETS.glossary);

    await expect.poll(() => badges('no_change').elements()).toHaveLength(2);
    await expect
      .element(page.getByTestId('bulk-edit-operation-summary'))
      .toBeVisible();
    await expect.element(count('no_change')).toHaveTextContent('2');
    await expect.element(count('update')).toHaveTextContent('0');
    expect(exports[0].pathname).toBe(
      '/api/v1/glossaries/name/pw_glossary/exportAsync'
    );
  });

  test('glossary: editing a cell marks its row Update and moves the count', async () => {
    await open(TARGETS.glossary);
    await editDisplayName('PW Updated Glossary Term Display');

    await expect.poll(() => badges('update').elements()).toHaveLength(1);
    await expect.element(count('update')).toHaveTextContent('1');
    await expect.element(count('no_change')).toHaveTextContent('1');
  });

  test('glossary: Revert Changes puts every row back to No change', async () => {
    await open(TARGETS.glossary);
    await editDisplayName('PW Revert Test Display');

    await expect.element(count('update')).toHaveTextContent('1');

    await userEvent.click(page.getByRole('button', { name: 'Revert Changes' }));

    await expect.poll(() => badges('update').elements()).toHaveLength(0);
    await expect.poll(() => badges('no_change').elements()).toHaveLength(2);
    await expect.element(count('update')).toHaveTextContent('0');
    await expect
      .element(rows().first())
      .not.toHaveTextContent('PW Revert Test Display');
  });

  test('glossary: a search with no match empties the grid, clearing it restores the rows', async () => {
    await open(TARGETS.glossary);
    await userEvent.fill(searchInput(), 'zzz_no_match_pw_abc');

    await expect.poll(() => rows().elements()).toHaveLength(0);

    await userEvent.fill(searchInput(), '');

    for (const term of TERMS) {
      await expect.element(page.getByText(term, { exact: true })).toBeVisible();
    }
  });

  test('database service: every row shows No change, and the summary counts none updated', async () => {
    const exports = await open(TARGETS.databaseService);

    await expect
      .element(page.getByTestId('bulk-edit-operation-summary'))
      .toBeVisible();
    await expect.poll(() => badges('no_change').elements()).toHaveLength(2);
    await expect.element(count('update')).toHaveTextContent('0');
    expect(exports[0].pathname).toBe(
      `/api/v1/services/databaseServices/name/${SERVICE}/exportAsync`
    );
  });

  test('database service: a search with no match empties the grid, clearing it restores the rows', async () => {
    await open(TARGETS.databaseService);
    await userEvent.fill(searchInput(), 'zzz_no_match_pw_abc');

    await expect.poll(() => rows().elements()).toHaveLength(0);

    await userEvent.fill(searchInput(), '');

    await expect
      .element(page.getByText(DATABASE, { exact: true }))
      .toBeVisible();
  });
});
