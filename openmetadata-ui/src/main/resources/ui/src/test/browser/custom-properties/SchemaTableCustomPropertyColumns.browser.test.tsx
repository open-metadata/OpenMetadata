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
 * A column-level custom property as a column of the table's schema grid,
 * from playwright/e2e/Features/SchemaTableCustomPropertyColumns.spec.ts:
 * hidden until picked in Customize, edited inline from its cell (sent with
 * `PUT /columns/name/{fqn}`), and both still there after a reload. Real
 * page; only the network is mocked.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Column } from '../../../generated/entity/data/table';
import {
  ChildServer,
  entityConfig,
  mountEntityPage,
} from '../entity-matrix/entityMatrix';
import { customProperty, serveEntityType } from '../fixtures/customProperties';
import { ADMIN } from '../fixtures/personas';
import { ALL_COLUMNS } from '../fixtures/table';
import { EMPTY_LIST, worker } from '../msw';
import { suiteTimeout } from '../timeouts';

const PROPERTY = customProperty('string', 'cpColumnString');
const COLUMN_KEY = `columnCustomProperty.${PROPERTY.name}`;
const VALUE = 'schema table inline value';
const [FIRST] = ALL_COLUMNS;

const grid = () => page.getByTestId('entity-table');
const header = () => grid().getByRole('columnheader', { name: PROPERTY.name });
const cell = () =>
  grid()
    .getByCSS('tbody tr')
    .filter({ hasText: FIRST.name })
    .getByTestId(PROPERTY.name);

describe(
  'Schema table column-level custom property columns',
  suiteTimeout(120_000),
  () => {
    test('the property column is hidden by default, toggleable, inline editable and kept', async () => {
      serveEntityType('tableColumn', [PROPERTY]);
      // The grid's data quality counts: no tests.
      worker.use(
        http.get('/api/v1/dataQuality/testCases', () =>
          HttpResponse.json(EMPTY_LIST)
        )
      );
      const entity = await mountEntityPage(entityConfig('Table'), ADMIN);
      const child = entity.child as ChildServer;

      await expect.element(grid().getByText(FIRST.name)).toBeVisible();

      await userEvent.click(page.getByTestId('column-dropdown'));
      const menuItem = page.getByTestId(`column-menu-item-${COLUMN_KEY}`);

      // The property is only offered once its type has loaded; before that
      // the header would be absent whatever the default.
      await expect.element(menuItem).toBeVisible();
      await expect.element(header()).not.toBeInTheDocument();

      await userEvent.click(menuItem);
      await userEvent.keyboard('{Escape}');

      await expect
        .element(page.getByTestId('column-dropdown-title'))
        .not.toBeInTheDocument();
      await expect.element(header()).toBeVisible();
      await expect
        .element(cell().getByTestId('edit-icon'))
        .not.toBeInTheDocument();

      await userEvent.click(cell().getByTestId('add-icon'));
      const modal = page.getByTestId('custom-property-edit-modal');
      await userEvent.fill(modal.getByTestId('value-input'), VALUE);
      await userEvent.click(modal.getByTestId('inline-save-btn'));

      await expect.poll(() => child.writes().length).toBe(1);
      expect(child.writes()[0]).toMatchObject({
        fqn: FIRST.fullyQualifiedName,
      });
      expect((child.current() as Column).extension?.[PROPERTY.name]).toBe(
        VALUE
      );
      await expect.element(modal).not.toBeInTheDocument();
      await expect
        .element(cell().getByTestId('property-value'))
        .toHaveTextContent(VALUE);
      await expect
        .element(cell().getByTestId('add-icon'))
        .not.toBeInTheDocument();
      await expect.element(cell().getByTestId('edit-icon')).toBeVisible();

      await entity.reload();

      await expect.element(header()).toBeVisible();
      await expect
        .element(cell().getByTestId('property-value'))
        .toHaveTextContent(VALUE);
    });
  }
);
