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
 * Column Bulk Operations' edit drawer: the tag dropdown and the glossary term
 * picker open above the drawer, and a pick shows in the field.
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { ColumnGridResponse } from '../../../generated/api/data/columnGridResponse';
import { openPicker, setSelected } from '../entity-matrix/entityMatrix';
import { GLOSSARY_TERMS, serveGlossary } from '../fixtures/glossary';
import { serveSearch } from '../fixtures/search';
import { PII_NONE } from '../fixtures/tags';
import { worker } from '../msw';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

const COLUMN = 'pw_bulk_customer_id';

const GRID: ColumnGridResponse = {
  columns: [
    {
      columnName: COLUMN,
      hasVariations: false,
      totalOccurrences: 1,
      groups: [
        {
          groupId: `${COLUMN}-group`,
          dataType: 'INT',
          occurrenceCount: 1,
          occurrences: [
            {
              columnFQN: `svc.db.schema.orders.${COLUMN}`,
              entityFQN: 'svc.db.schema.orders',
              entityType: 'table',
            },
          ],
        },
      ],
    },
  ],
  totalOccurrences: 1,
  totalUniqueColumns: 1,
};

let tagSearches: URLSearchParams[] = [];

const openEditDrawer = async () => {
  const checkbox = page
    .getByCSS(`[data-row-id="${COLUMN}"]`)
    .getByCSS('[slot="selection"]');

  await expect.element(checkbox, { timeout: scaled(60_000) }).toBeVisible();

  await userEvent.click(checkbox);
  const edit = page.getByTestId('edit-button');

  await expect.element(edit).toBeEnabled();

  await userEvent.click(edit);
  const drawer = page.getByTestId('column-bulk-operations-form-drawer');

  await expect.element(drawer).toBeVisible();

  return drawer;
};

describe(
  'Column Bulk Operations edit drawer pickers',
  suiteTimeout(150_000),
  () => {
    beforeEach(async () => {
      worker.use(
        http.get('/api/v1/columns/grid', () => HttpResponse.json(GRID))
      );
      tagSearches = serveSearch({ tag: [PII_NONE] });
      serveGlossary();
      await renderApp('/column-bulk-operations');
    }, scaled(90_000));

    test('selects a classification tag from the dropdown', async () => {
      const tagsField = (await openEditDrawer()).getByTestId('tags-field');
      const input = tagsField.getByTestId('tag-selector').getByCSS('input');
      const option = page.getByTestId(`tag-${PII_NONE.fullyQualifiedName}`);

      await userEvent.click(input);
      await userEvent.fill(input, 'None');

      await expect
        .poll(
          () =>
            tagSearches.some(
              (q) => q.get('index') === 'tag' && q.get('q')?.includes('None')
            ),
          { timeout: 10_000 }
        )
        .toBe(true);
      // Visible above the drawer, so it takes a real click.
      await expect.element(option).toBeVisible();

      await userEvent.click(option);

      await expect
        .element(tagsField.getByCSS('[data-testid^="selected-tag-"]'))
        .toBeVisible();
    });

    test('selects a glossary term from the tree dropdown', async () => {
      const field = (await openEditDrawer()).getByTestId(
        'glossary-terms-field'
      );
      const trigger = field.getByTestId('glossary-terms-picker');
      const [term, other] = GLOSSARY_TERMS;
      const search = page.getByPlaceholder('Search Glossary Terms');

      await openPicker(trigger, search);
      await userEvent.fill(search, term.displayName ?? '');

      // The debounced search replaces the tree; pick only once it has.
      await expect
        .element(page.getByTestId(`tree-node-${other.fullyQualifiedName}`))
        .not.toBeInTheDocument();

      const node = page.getByTestId(`tree-node-${term.fullyQualifiedName}`);

      await expect.element(node).toBeVisible();

      await setSelected(node, true);

      await expect.element(trigger).toHaveTextContent(term.displayName ?? '');
    });
  }
);
