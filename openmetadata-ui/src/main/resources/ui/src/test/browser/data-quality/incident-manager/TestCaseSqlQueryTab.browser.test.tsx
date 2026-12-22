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
 * The SQL Query tab of a test case (`/test-case/<fqn>/sql-query`): the stored
 * inspection query, who may add it to the table as a query, and the add form's
 * own validation. Saving the query, and reading it back from the table's
 * Queries tab, stay in Playwright (IncidentManagerSqlQuery.spec.ts).
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { TestCaseStatus } from '../../../../generated/tests/testCase';
import { queryClient } from '../../../../queryClient';
import {
  makeFailedRowsSample,
  makeTestCase,
  serveTestCasePage,
} from '../../fixtures/dataQuality';
import {
  ADMIN,
  DATA_CONSUMER,
  Persona,
  servePersona,
} from '../../fixtures/personas';
import { TABLE_FQN } from '../../fixtures/table';
import { networkIdle } from '../../network';
import { renderApp } from '../../renderWithApp';
import { scaled, suiteTimeout } from '../../timeouts';

const INSPECTION_QUERY = 'SELECT * FROM test_table /* inspection */\nLIMIT 50;';
const TEST_CASE = makeTestCase(1, {
  status: TestCaseStatus.Failed,
  inspectionQuery: INSPECTION_QUERY,
});

const addToTable = () => page.getByTestId('add-to-table-button');
const queryText = () =>
  page.getByTestId('code-mirror-container').getByRole('textbox');

const openTestCase = async (persona: Persona, tab: string) => {
  queryClient.clear();
  servePersona(persona);
  serveTestCasePage(TEST_CASE, { failedRows: makeFailedRowsSample() });
  await renderApp(
    `/test-case/${TEST_CASE.fullyQualifiedName}/${tab}`,
    persona.user
  );

  await expect
    .element(page.getByTestId('entity-page-header'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  await networkIdle();
};

/** The whole editor text, line breaks included, so a quoted query fails. */
const expectInspectionQuery = () =>
  expect
    .poll(() => (queryText().query() as HTMLElement | null)?.innerText)
    .toBe(INSPECTION_QUERY);

describe('Test case SQL Query tab', suiteTimeout(120_000), () => {
  test('a user who cannot create queries sees the inspection query without Add to table', async () => {
    await openTestCase(DATA_CONSUMER, 'sql-query');

    await expectInspectionQuery();

    expect(addToTable().query()).toBeNull();
  });

  test('Explore with query on the failed rows sample opens the SQL Query tab', async () => {
    await openTestCase(ADMIN, 'test-case-results');

    await userEvent.click(page.getByTestId('explore-with-query'));

    await expect
      .poll(() => location.pathname)
      .toBe(`/test-case/${TEST_CASE.fullyQualifiedName}/sql-query`);

    await expectInspectionQuery();

    await expect.element(addToTable()).toBeVisible();
  });

  test('Add to table prefills a fixed table and will not save an empty query', async () => {
    await openTestCase(ADMIN, 'sql-query');
    await expectInspectionQuery();

    await userEvent.click(addToTable());
    const dialog = page.getByRole('dialog', { name: 'Add New Query' });
    const editor = dialog
      .getByTestId('sql-editor-container')
      .getByRole('textbox');

    await expect
      .poll(() => (editor.query() as HTMLElement | null)?.innerText)
      .toBe(INSPECTION_QUERY);
    await expect.element(dialog.getByTestId('table')).toBeDisabled();
    await expect.element(dialog.getByTestId('table')).toHaveValue(TABLE_FQN);

    await userEvent.fill(editor, '');
    // No POST /queries handler is served: a request would fail the test.
    await userEvent.click(
      dialog.getByRole('button', { name: 'Save', exact: true })
    );

    await expect
      .element(dialog.getByText(/SQL Query.*required/i))
      .toBeVisible();
    await expect.element(dialog).toBeVisible();
  });
});
