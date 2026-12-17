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
 * Shared by the test case form browser tests: a BigQuery table with a column
 * of each data type the definitions filter on, and the add form opened from
 * the table's profiler tabs.
 */
import { http, HttpResponse } from 'msw';
import { expect } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  DatabaseServiceType,
  DataType,
} from '../../../../generated/entity/data/table';
import { TestCase } from '../../../../generated/tests/testCase';
// Registers the `getByCSS` locator.
import '../../entity-matrix/entityMatrix';
import {
  makeBasicTestSuite,
  serveDataQualityReport,
  serveTableProfile,
  serveTestCases,
  serveTestCaseWrites,
  serveTestSuitePipelines,
} from '../../fixtures/dataQuality';
import { serveEntity } from '../../fixtures/entityPage';
import { serveSearch } from '../../fixtures/paging';
import { ADMIN, servePersona } from '../../fixtures/personas';
import { makeColumn, makeTable } from '../../fixtures/table';
import {
  SEEDED_TEST_DEFINITIONS,
  serveTestDefinitions,
} from '../../fixtures/testDefinitions';
import { EMPTY_LIST, worker } from '../../msw';
import { renderApp } from '../../renderWithApp';
import { scaled } from '../../timeouts';

export const SUITE = makeBasicTestSuite();
export const TABLE = makeTable({
  serviceType: DatabaseServiceType.BigQuery,
  columns: [
    makeColumn(1, { name: 'user_id', dataType: DataType.Numeric }),
    makeColumn(2, { name: 'shop_id', dataType: DataType.Int }),
    makeColumn(3, { name: 'name', dataType: DataType.Varchar }),
    makeColumn(4, { name: 'email', dataType: DataType.Varchar }),
    makeColumn(5, { name: 'created_at', dataType: DataType.Timestamp }),
  ],
  testSuite: {
    id: SUITE.id ?? '',
    type: 'testSuite',
    name: SUITE.name,
    fullyQualifiedName: SUITE.fullyQualifiedName,
  },
});

export const byTestId = (id: string) => page.getByTestId(id);
/** Form fields carry `root/<name>` or `testCaseFormV1_params_<name>` ids. */
export const byId = (id: string) => page.getByCSS(`[id="${id}"]`);
export const param = (name: string) => byId(`testCaseFormV1_params_${name}`);
export const option = (name: string) =>
  page.getByRole('option', { name, exact: true });

/**
 * Opens the table page on a profiler tab (`table-profile` or `data-quality`)
 * with no test cases yet. The add form lists the seeded definitions; test case
 * and pipeline writes are recorded and change what later lists return.
 */
export const openTableDataQuality = async (
  tab = 'table-profile',
  table = TABLE
) => {
  const testCases: TestCase[] = [];
  servePersona(ADMIN);
  const tableServer = serveEntity('tables', table);
  serveTableProfile(TABLE);
  serveDataQualityReport();
  serveTestCases(testCases);
  serveTestDefinitions(SEEDED_TEST_DEFINITIONS);
  serveSearch('tag', []);
  const pipelines = serveTestSuitePipelines([SUITE]);
  worker.use(
    http.get('/api/v1/queries', () => HttpResponse.json(EMPTY_LIST)),
    http.get(`/api/v1/tables/${TABLE.id}/tableProfilerConfig`, () =>
      HttpResponse.json(TABLE)
    )
  );
  const server = serveTestCaseWrites(testCases, SEEDED_TEST_DEFINITIONS);
  await renderApp(`/table/${TABLE.fullyQualifiedName}/profiler/${tab}`);

  await expect
    .element(byTestId('profiler-add-table-test-btn'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  return { server, pipelines, testCases, tableServer };
};

export const openAddForm = async () => {
  await userEvent.click(byTestId('profiler-add-table-test-btn'));
  await userEvent.click(page.getByRole('menuitemradio', { name: 'Test case' }));

  await expect.element(byTestId('test-case-form-v1')).toBeVisible();
};

export const pick = async (trigger: ReturnType<typeof byId>, name: string) => {
  await userEvent.click(trigger);
  await userEvent.click(option(name));
};

export const fillParams = async (values: Record<string, string>) => {
  for (const [name, value] of Object.entries(values)) {
    await userEvent.fill(param(name), value);
  }
};
