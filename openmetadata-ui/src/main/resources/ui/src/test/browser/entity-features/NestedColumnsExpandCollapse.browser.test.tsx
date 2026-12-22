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
 * NestedColumnsExpandCollapse.spec.ts outside the schema tabs (those run in
 * each `NestedChildren.<Type>` file): the table's version page and profiler,
 * and an API endpoint's schema in the Explore right panel. Expanding and
 * collapsing nested columns that share a name shows each row once.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  openPanel,
  openTab,
  panel,
  PanelConfig,
} from '../explore-right-panel/exploreRightPanel.contract';
import {
  serveDataQualityReport,
  serveTableProfile,
} from '../fixtures/dataQuality';
import { worker } from '../msw';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import {
  expandCollapseWithoutDuplicates,
  levels,
  mountNested,
  NAME,
  nestedEntity,
  NESTED_TYPES,
  row,
} from './nestedChildren';

describe('Nested columns with duplicate names', suiteTimeout(150_000), () => {
  test('table version page: expanding and collapsing never duplicates a row', async () => {
    const table = nestedEntity('Table');
    const versions: string[] = [];
    worker.use(
      http.get('/api/v1/tables/name/:fqn', () => HttpResponse.json(table)),
      http.get('/api/v1/tables/:id/versions', () =>
        HttpResponse.json({
          entityType: 'table',
          versions: [JSON.stringify(table)],
        })
      ),
      http.get('/api/v1/tables/:id/versions/:version', ({ params }) => {
        versions.push(String(params.version));

        return HttpResponse.json(table);
      })
    );
    await renderApp(`/table/${table.fullyQualifiedName}/versions/0.1`);
    const tree = {
      levels: levels(NESTED_TYPES.Table, table.fullyQualifiedName),
      // The version page opens every nested level by itself.
      type: { opens: 2 as const },
    };

    await expect
      .element(row(tree.levels.level2.key), { timeout: scaled(60_000) })
      .toBeVisible();

    await expandCollapseWithoutDuplicates(tree);

    expect(versions).toEqual(['0.1']);
  });

  test('table profiler column profile: expanding and collapsing never duplicates a row', async () => {
    serveTableProfile();
    serveDataQualityReport();
    const nested = await mountNested('Table', {
      path: '/profiler/column-profile',
      opens: 0,
    });

    await expandCollapseWithoutDuplicates(nested);
  });

  test('API endpoint schema in the Explore right panel: expanding and collapsing never duplicates a row', async () => {
    const config: PanelConfig = {
      entityType: 'apiEndpoint',
      tab: 'apiEndpoint',
      endpoint: 'apiEndpoints',
      make: () => nestedEntity('ApiEndpoint'),
      tabs: [],
    };
    await openPanel(config);
    await openTab('schema-tab');

    // The panel's tree names each name cell after its expander and field.
    const toggle = (state: 'Expand' | 'Collapse', name: string) =>
      panel()
        .getByRole('rowheader', { name: `${state} ${name}`, exact: true })
        .getByRole('button', { name: state, exact: true });
    const shown = () =>
      panel().getByText(NAME, { exact: true }).elements().length;

    await expect.poll(shown).toBe(1);

    await userEvent.click(toggle('Expand', 'details'));
    await userEvent.click(toggle('Expand', NAME));

    await expect.poll(shown).toBe(3);

    await userEvent.click(toggle('Collapse', NAME));

    await expect.poll(shown).toBe(2);
    await expect.element(toggle('Expand', NAME)).toBeVisible();
    expect(page.getByText('first_name').elements()).toHaveLength(0);
  });
});
