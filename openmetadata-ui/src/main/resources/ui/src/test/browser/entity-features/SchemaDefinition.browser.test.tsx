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
 * playwright/e2e/Features/SchemaDefinition.spec.ts: a table with a schema
 * definition shows it, read-only, in the code editor of its Schema
 * Definition tab.
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { entityConfig, mountEntityPage } from '../entity-matrix/entityMatrix';
import { UNTOUCHED } from '../fixtures/dataAssets';
import { ADMIN } from '../fixtures/personas';
import { makeTable } from '../fixtures/table';
import { suiteTimeout } from '../timeouts';

const QUERY =
  'CREATE TABLE dim_address(address_id NUMERIC PRIMARY KEY, shop_id NUMERIC)';

describe('Schema definition', suiteTimeout(90_000), () => {
  test('the Schema Definition tab shows the table definition in the code editor', async () => {
    await mountEntityPage(
      {
        ...entityConfig('Table'),
        make: () => makeTable({ ...UNTOUCHED, schemaDefinition: QUERY }),
      },
      ADMIN
    );

    await userEvent.click(page.getByTestId('schema_definition'));

    const editor = page.getByCSS('.cm-content');

    await expect.element(editor).toBeVisible();
    await expect
      .poll(() => editor.getByCSS('.cm-line').all().length)
      .toBeGreaterThan(0);
    await expect.element(editor).toHaveTextContent(QUERY);

    await expect.element(editor).toHaveAttribute('aria-readonly', 'true');

    await userEvent.click(editor);
    await userEvent.keyboard('typed');

    await expect.element(editor).toHaveTextContent(QUERY);
    await expect.element(editor).not.toHaveTextContent('typed');
  });
});
