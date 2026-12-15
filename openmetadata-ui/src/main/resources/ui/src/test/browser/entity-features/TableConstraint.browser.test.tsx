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
 * playwright/e2e/Features/TableConstraint.spec.ts: an admin adds primary,
 * foreign, unique, dist and sort key constraints to a table in the
 * constraints modal, sees them on the page (with the composite unique badge
 * on the column), then removes them in two saves. Each save is asserted on
 * the PATCH the page sent and on what the page shows after the round trip.
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  ConstraintType,
  RelationshipType,
  Table,
  TableConstraint,
} from '../../../generated/entity/data/table';
import { pickSelect } from '../advanced-search/queryBuilder';
import {
  entityConfig,
  EntityLike,
  mountEntityPage,
} from '../entity-matrix/entityMatrix';
import { UNTOUCHED } from '../fixtures/dataAssets';
import { EntityServer } from '../fixtures/entityPage';
import { ADMIN } from '../fixtures/personas';
import { ALL_COLUMNS, makeColumn, makeTable } from '../fixtures/table';
import { worker } from '../msw';
import { scaled, suiteTimeout } from '../timeouts';

const [COLUMN_1, COLUMN_2, COLUMN_3, COLUMN_4] = ALL_COLUMNS.slice(0, 4).map(
  (column) => column.name
);
const SERVICE = 'sample_data';
const RELATED_TABLE_FQN = `${SERVICE}.ecommerce_db.shopify.dim_customer`;
const RELATED_COLUMN_FQN = `${RELATED_TABLE_FQN}.customer_id`;

const RELATED_TABLE: Table = makeTable({
  id: '8f6b4c2e-1d1a-4c55-9a43-2f4f0f2d9a12',
  name: 'dim_customer',
  fullyQualifiedName: RELATED_TABLE_FQN,
  columns: [
    makeColumn(1, {
      name: 'customer_key',
      fullyQualifiedName: `${RELATED_TABLE_FQN}.customer_key`,
    }),
    makeColumn(2, {
      name: 'customer_id',
      fullyQualifiedName: RELATED_COLUMN_FQN,
    }),
  ],
});

const modal = () => page.getByTestId('table-constraint-modal');
const constraintType = () => page.getByTestId('constraint-type-select');

/**
 * Picks each column into a key-constraint multi-select: types it so it is the
 * only suggestion, picks it and waits for its chip.
 */
const addKeyColumns = async (testId: string, columns: string[]) => {
  const field = page.getByTestId(testId);
  const suggestions = page.getByRole('listbox', { name: 'Suggestions' });
  for (const column of columns) {
    await userEvent.fill(field.getByRole('combobox'), column);

    await expect
      .poll(() => suggestions.getByRole('option').all().length)
      .toBe(1);

    await userEvent.click(
      suggestions.getByRole('option', { name: column, exact: true })
    );

    await expect
      .element(
        field.getByTestId('autocomplete-selected-item').filter({
          hasText: column,
        })
      )
      .toBeVisible();
  }
  await userEvent.keyboard('{Escape}');
};

const removeKeyColumns = async (testId: string, columns: string[]) => {
  const field = page.getByTestId(testId);
  for (const column of columns) {
    const chip = field
      .getByTestId('autocomplete-selected-item')
      .filter({ hasText: column });
    await userEvent.click(chip.getByRole('button'));

    await expect.element(chip).not.toBeInTheDocument();
  }
};

/** Saves the modal and waits for the PATCH to land and the modal to close. */
const save = async (server: EntityServer<EntityLike>) => {
  const sent = server.patches.length;
  await userEvent.click(page.getByTestId('save-btn'));

  await expect.poll(() => server.patches.length).toBe(sent + 1);
  await expect.element(modal()).not.toBeInTheDocument();

  // The page patches the constraints and nothing else.
  expect(server.patches[sent].map((op) => op.path.split('/')[1])).toEqual(
    server.patches[sent].map(() => 'tableConstraints')
  );
};

const constraintsOf = (server: EntityServer<EntityLike>) =>
  (server.current() as Table).tableConstraints;

/** Picks the foreign key's column, relationship and (searched) related column. */
const addForeignKey = async (searches: URLSearchParams[]) => {
  await pickSelect(page.getByTestId('0-column-type-select'), COLUMN_1);
  await pickSelect(
    page.getByTestId('0-relationship-type-select'),
    'One to One'
  );

  await userEvent.fill(
    page.getByTestId('0-related-column-select').getByRole('combobox'),
    RELATED_COLUMN_FQN
  );

  // The related column comes from a table search scoped to the table's service.
  await expect
    .poll(() =>
      searches.some(
        (params) =>
          params.get('index') === 'table' &&
          (params.get('q') ?? '')
            .replace(/\\(.)/g, '$1')
            .includes(RELATED_COLUMN_FQN) &&
          (params.get('query_filter') ?? '').includes(SERVICE)
      )
    )
    .toBe(true);

  await userEvent.click(page.getByTestId(`option-label-${RELATED_COLUMN_FQN}`));
};

const ADDED: TableConstraint[] = [
  { columns: [COLUMN_1, COLUMN_2], constraintType: ConstraintType.PrimaryKey },
  { columns: [COLUMN_1, COLUMN_2], constraintType: ConstraintType.DistKey },
  { columns: [COLUMN_3, COLUMN_4], constraintType: ConstraintType.SortKey },
  { columns: [COLUMN_3, COLUMN_4], constraintType: ConstraintType.Unique },
  {
    columns: [COLUMN_1],
    relationshipType: RelationshipType.OneToOne,
    referredColumns: [RELATED_COLUMN_FQN],
    constraintType: ConstraintType.ForeignKey,
  },
];

describe('Table constraints', suiteTimeout(90_000), () => {
  let server: EntityServer<EntityLike>;
  let searches: URLSearchParams[];

  beforeEach(async () => {
    searches = [];
    const config = entityConfig('Table');
    ({ server } = await mountEntityPage(
      {
        ...config,
        make: () =>
          makeTable({
            ...UNTOUCHED,
            service: {
              id: '0b6b4c2e-1d1a-4c55-9a43-2f4f0f2d9a99',
              type: 'databaseService',
              name: SERVICE,
              fullyQualifiedName: SERVICE,
            },
          }),
        serveExtras: (entityServer) => {
          const child = config.serveExtras(entityServer);
          // The related-column picker's table search; other indexes fall
          // through to the pickers' search.
          worker.use(
            http.get('/api/v1/search/query', ({ request }) => {
              const params = new URL(request.url).searchParams;
              if (params.get('index') !== 'table') {
                return undefined;
              }
              searches.push(params);
              const hits = (params.get('q') ?? '')
                .replace(/\\(.)/g, '$1')
                .includes(RELATED_COLUMN_FQN)
                ? [RELATED_TABLE]
                : [];

              return HttpResponse.json({
                hits: {
                  total: { value: hits.length },
                  hits: hits.map((doc) => ({
                    _index: 'table_search_index',
                    _id: doc.id,
                    _source: doc,
                  })),
                },
                aggregations: {},
              });
            })
          );

          return child;
        },
      },
      ADMIN
    ));
  }, scaled(90_000));

  test('add every constraint type, see them, then remove them in two saves', async () => {
    await userEvent.click(page.getByTestId('table-constraints-add-button'));

    await expect.element(modal()).toBeVisible();
    await expect.element(constraintType()).toHaveTextContent('Primary key');

    await addKeyColumns('primary-constraint-type-select', [COLUMN_1, COLUMN_2]);

    await pickSelect(constraintType(), 'Foreign key');
    await addForeignKey(searches);

    await pickSelect(constraintType(), 'Unique');
    await addKeyColumns('unique-constraint-type-select', [COLUMN_3, COLUMN_4]);

    await pickSelect(constraintType(), 'Dist key');
    await addKeyColumns('dist-constraint-type-select', [COLUMN_1, COLUMN_2]);

    await pickSelect(constraintType(), 'Sort key');
    await addKeyColumns('sort-constraint-type-select', [COLUMN_3, COLUMN_4]);

    await save(server);

    expect(server.patches[0]).toEqual([
      { op: 'add', path: '/tableConstraints', value: ADDED },
    ]);

    await expect
      .element(page.getByTestId('table-constraints-add-button'))
      .not.toBeInTheDocument();
    await expect
      .element(page.getByTestId('edit-table-constraint-button'))
      .toBeVisible();

    // In the order the page sent them: the real server sorts constraint
    // columns (EntityUtil.sortConstraintPairs), the mock keeps them as sent.
    const shown: Array<[string, string]> = [
      ['PRIMARY_KEY', `${COLUMN_1}${COLUMN_2}`],
      ['FOREIGN_KEY', `${COLUMN_1}${RELATED_COLUMN_FQN}`],
      ['UNIQUE', `${COLUMN_3}${COLUMN_4}`],
      ['SORT_KEY', `${COLUMN_3}${COLUMN_4}`],
      ['DIST_KEY', `${COLUMN_1}${COLUMN_2}`],
    ];
    for (const [type, text] of shown) {
      await expect
        .element(page.getByTestId(`${type}-container`))
        .toHaveTextContent(text);
      await expect
        .element(page.getByTestId(`${type}-icon`).first())
        .toBeVisible();
    }

    // The two-column unique key marks its columns as composite group A.
    const composite = page
      .getByTestId('column-name-cell')
      .filter({ hasText: COLUMN_3 })
      .getByRole('button', { name: /Composite unique constraint A:/ });

    await expect.element(composite).toHaveTextContent('A');

    await userEvent.hover(composite);
    const tooltip = page.getByRole('tooltip');

    await expect
      .element(tooltip)
      .toHaveTextContent(`${COLUMN_3} + ${COLUMN_4}`);
    await expect
      .element(tooltip)
      .toHaveTextContent('individual column values may repeat');

    await userEvent.unhover(composite);
    await userEvent.keyboard('{Escape}');

    await expect.element(tooltip).not.toBeInTheDocument();

    await userEvent.click(page.getByTestId('edit-table-constraint-button'));
    await removeKeyColumns('primary-constraint-type-select', [
      COLUMN_1,
      COLUMN_2,
    ]);
    await pickSelect(constraintType(), 'Foreign key');
    await userEvent.click(page.getByTestId('0-delete-constraint-button'));
    await pickSelect(constraintType(), 'Unique');
    await removeKeyColumns('unique-constraint-type-select', [
      COLUMN_3,
      COLUMN_4,
    ]);
    await save(server);

    // A diff of the five-item list against the two that remain: the trailing
    // three go, and the first two are rewritten in place as the dist and sort
    // keys.
    expect(server.patches[1]).toEqual([
      { op: 'remove', path: '/tableConstraints/4' },
      { op: 'remove', path: '/tableConstraints/3' },
      { op: 'remove', path: '/tableConstraints/2' },
      {
        op: 'replace',
        path: '/tableConstraints/1/constraintType',
        value: ConstraintType.SortKey,
      },
      { op: 'replace', path: '/tableConstraints/1/columns/1', value: COLUMN_4 },
      { op: 'replace', path: '/tableConstraints/1/columns/0', value: COLUMN_3 },
      {
        op: 'replace',
        path: '/tableConstraints/0/constraintType',
        value: ConstraintType.DistKey,
      },
    ]);
    expect(constraintsOf(server)).toEqual([
      { columns: [COLUMN_1, COLUMN_2], constraintType: ConstraintType.DistKey },
      { columns: [COLUMN_3, COLUMN_4], constraintType: ConstraintType.SortKey },
    ]);
    await expect
      .element(page.getByTestId('SORT_KEY-container'))
      .toHaveTextContent(`${COLUMN_3}${COLUMN_4}`);
    await expect
      .element(page.getByTestId('DIST_KEY-container'))
      .toHaveTextContent(`${COLUMN_1}${COLUMN_2}`);
    await expect
      .element(page.getByTestId('PRIMARY_KEY-container'))
      .not.toBeInTheDocument();

    await userEvent.click(page.getByTestId('edit-table-constraint-button'));

    await expect.element(modal()).toBeVisible();

    await pickSelect(constraintType(), 'Dist key');
    await removeKeyColumns('dist-constraint-type-select', [COLUMN_1, COLUMN_2]);
    await pickSelect(constraintType(), 'Sort key');
    await removeKeyColumns('sort-constraint-type-select', [COLUMN_3, COLUMN_4]);
    await save(server);

    expect(server.patches[2]).toEqual([
      { op: 'remove', path: '/tableConstraints/1' },
      { op: 'remove', path: '/tableConstraints/0' },
    ]);
    expect(constraintsOf(server)).toEqual([]);
    await expect
      .element(page.getByTestId('table-constraints-add-button'))
      .toBeVisible();
    await expect
      .element(page.getByTestId('edit-table-constraint-button'))
      .not.toBeInTheDocument();
  });
});
