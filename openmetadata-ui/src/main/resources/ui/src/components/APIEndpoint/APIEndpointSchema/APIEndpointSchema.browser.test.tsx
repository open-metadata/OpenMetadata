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
 * The API endpoint's schema table sorts its fields by name. Replaces the API
 * Endpoint schema test of Features/TableSorting.spec.ts.
 */
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { queryClient } from '../../../queryClient';
import {
  entityConfig,
  mountEntityPage,
} from '../../../test/browser/entity-matrix/entityMatrix';
import { makeApiEndpoint } from '../../../test/browser/fixtures/dataAssets';
import { ADMIN } from '../../../test/browser/fixtures/personas';
import { suiteTimeout } from '../../../test/browser/timeouts';

const fieldNames = () =>
  Array.from(document.querySelectorAll('tbody tr[data-row-key]')).map(
    (row) => row.getAttribute('data-row-key')?.split('.').pop() ?? ''
  );

beforeEach(() => {
  queryClient.clear();
});

describe('API endpoint schema', suiteTimeout(120_000), () => {
  test('sorting by Name orders the fields ascending, descending, then as served', async () => {
    // Served unsorted: order_id before customer_id.
    const served = (makeApiEndpoint().requestSchema?.schemaFields ?? []).map(
      (field) => field.name
    );
    await mountEntityPage(entityConfig('ApiEndpoint'), ADMIN);
    const header = page.getByRole('columnheader', { name: /^Name/ });

    await expect.poll(fieldNames).toEqual(served);

    await userEvent.click(header);

    await expect.element(header).toHaveAttribute('aria-sort', 'ascending');
    await expect.poll(fieldNames).toEqual([...served].sort());

    await userEvent.click(header);

    await expect.element(header).toHaveAttribute('aria-sort', 'descending');
    await expect.poll(fieldNames).toEqual([...served].sort().reverse());

    await userEvent.click(header);

    await expect.element(header).not.toHaveAttribute('aria-sort', /cending/);
    await expect.poll(fieldNames).toEqual(served);
  });
});
