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
 * playwright/e2e/Flow/FrequentlyJoined.spec.ts: a table's joins show as
 * links on the joined column's row and in the Frequently Joined Tables panel.
 * That a join is listed from the joined table too is the server's
 * (TableResourceIT#put_tableJoins_listedOnTheJoinedTablesToo).
 */
import { http } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Table } from '../../../generated/entity/data/table';
import { UNTOUCHED } from '../fixtures/dataAssets';
import { ADMIN } from '../fixtures/personas';
import { makeTable, TABLE_FQN } from '../fixtures/table';
import { worker } from '../msw';
import { currentUrl } from '../renderWithApp';
import { suiteTimeout } from '../timeouts';
import { entityConfig, mountEntityPage } from './entityMatrix';

const DIM_CUSTOMER = 'sample_data.ecommerce_db.shopify.dim_customer';
const FACT_ORDER = 'sample_data.ecommerce_db.shopify.fact_order';
const JOINED_COLUMN = 'order_col_001';

const JOINED: Partial<Table> = {
  joins: {
    startDate: new Date('2026-11-01T00:00:00Z'),
    dayCount: 30,
    columnJoins: [
      {
        columnName: JOINED_COLUMN,
        joinedWith: [
          { fullyQualifiedName: `${DIM_CUSTOMER}.customer_id`, joinCount: 3 },
        ],
      },
    ],
    directTableJoins: [{ fullyQualifiedName: FACT_ORDER, joinCount: 2 }],
  },
};

const OVERFLOW_COLUMN_NAMES = [
  'customer_id',
  'customer_name',
  'customer_email',
  'customer_phone',
  'customer_address',
];

const JOINED_OVERFLOW: Partial<Table> = {
  joins: {
    startDate: new Date('2026-11-01T00:00:00Z'),
    dayCount: 30,
    columnJoins: [
      {
        columnName: JOINED_COLUMN,
        joinedWith: OVERFLOW_COLUMN_NAMES.map((column) => ({
          fullyQualifiedName: `${DIM_CUSTOMER}.${column}`,
          joinCount: 3,
        })),
      },
    ],
    directTableJoins: [],
  },
};

const mount = () =>
  mountEntityPage(
    {
      ...entityConfig('Table'),
      make: () => makeTable({ ...UNTOUCHED, ...JOINED }),
    },
    ADMIN
  );

const mountOverflow = () =>
  mountEntityPage(
    {
      ...entityConfig('Table'),
      make: () => makeTable({ ...UNTOUCHED, ...JOINED_OVERFLOW }),
    },
    ADMIN
  );

describe('Frequently joined', suiteTimeout(60_000), () => {
  test('a joined column links to the column it joins with and opens it', async () => {
    await mount();
    const joined = page
      .getByCSS(`[data-row-key="${TABLE_FQN}.${JOINED_COLUMN}"]`)
      .getByTestId('frequently-joined-columns');

    await expect
      .element(joined)
      .toHaveTextContent(
        'Frequently Joined Columns:ecommerce_db.shopify.dim_customer.customer_id'
      );

    const link = joined.getByRole('link', {
      name: 'ecommerce_db.shopify.dim_customer.customer_id',
    });

    await userEvent.click(link);

    await expect.poll(currentUrl).toBe(`/table/${DIM_CUSTOMER}.customer_id`);
  });

  test('the panel lists each joined table and opens it', async () => {
    await mount();
    // Records each table the page reads by name; the stored table answers.
    const reads: string[] = [];
    worker.use(
      http.get('/api/v1/tables/name/:fqn', ({ params }) => {
        reads.push(String(params.fqn));
      })
    );
    const panel = page.getByTestId('frequently-joint-data-container');
    const customer = panel.getByRole('link', {
      name: 'ecommerce_db.dim_customer',
      exact: true,
    });
    const order = panel.getByRole('link', {
      name: 'ecommerce_db.fact_order',
      exact: true,
    });

    await expect
      .element(customer)
      .toHaveAttribute('href', `/table/${DIM_CUSTOMER}`);
    await expect.element(order).toHaveAttribute('href', `/table/${FACT_ORDER}`);

    await userEvent.click(order);

    await expect.poll(currentUrl).toBe(`/table/${FACT_ORDER}`);
    await expect.poll(() => reads).toContain(FACT_ORDER);
  });

  test('overflow popover links deep-link to the joined column when there are more than 3', async () => {
    await mountOverflow();
    const joined = page
      .getByCSS(`[data-row-key="${TABLE_FQN}.${JOINED_COLUMN}"]`)
      .getByTestId('frequently-joined-columns');

    // The first 3 joined columns render inline; the 4th+ are behind "...".
    await userEvent.click(joined.getByText('...'));

    // The popover renders in a portal. Its links must use the full column FQN
    // (the same form as the inline links), not table-fqn/column-name-as-tab.
    const phoneLink = page.getByRole('link', {
      name: 'ecommerce_db/dim_customer/customer_phone',
    });
    const addressLink = page.getByRole('link', {
      name: 'ecommerce_db/dim_customer/customer_address',
    });

    await expect
      .element(phoneLink)
      .toHaveAttribute('href', `/table/${DIM_CUSTOMER}.customer_phone`);
    await expect
      .element(addressLink)
      .toHaveAttribute('href', `/table/${DIM_CUSTOMER}.customer_address`);
  });
});
