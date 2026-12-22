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
 * The table's Data Quality tab: tests added from it go to the table's suite,
 * and only the first one schedules the suite's pipeline.
 */
import { http } from 'msw';
import { describe, expect, test } from 'vitest';
import { userEvent } from 'vitest/browser';
import { worker } from '../../msw';
import { networkIdle } from '../../network';
import { suiteTimeout } from '../../timeouts';
import {
  byId,
  byTestId,
  fillParams,
  openAddForm,
  openTableDataQuality,
  option,
  pick,
  TABLE,
} from '../test-case-form/testCaseForm';

/** A table with no tests yet has no suite; its first test creates one. */
const NEW_TABLE = { ...TABLE, testSuite: undefined };

const addTest = async (name: string, label: string) => {
  await userEvent.fill(byTestId('test-case-name').getByRole('textbox'), name);
  await userEvent.fill(byId('root/testType'), label);
  await userEvent.click(option(label));
};

describe('Table Data Quality tab', suiteTimeout(120_000), () => {
  test('the first test added schedules the suite pipeline, later ones do not', async () => {
    const { server, pipelines, tableServer } = await openTableDataQuality(
      'data-quality',
      NEW_TABLE
    );
    worker.use(
      // Falls through to the create handler once the table holds its suite.
      http.post('/api/v1/dataQuality/testCases', () => {
        tableServer.replace(TABLE);
      })
    );
    await openAddForm();

    await expect
      .element(byTestId('selectedTable'))
      .toHaveTextContent(TABLE.fullyQualifiedName ?? '');

    await addTest('tableRowCountToEqual_test_case', 'Table Row Count To Equal');
    await fillParams({ value: '10' });

    await expect.element(byTestId('scheduler-card')).toBeVisible();

    await userEvent.click(byTestId('create-btn'));

    await expect.element(byTestId('test-case-form-v1')).not.toBeInTheDocument();
    expect(pipelines.created).toHaveLength(1);

    await openAddForm();
    await userEvent.click(
      byTestId('select-table-card').getByText('Column Level')
    );
    await pick(byId('root/column'), 'user_id');
    await addTest(
      'columnValuesToBeUnique_test_case',
      'Column Values To Be Unique'
    );

    // The form asks whether the suite already has a pipeline; read the card once it has the answer.
    await networkIdle();

    expect(byTestId('scheduler-card').query()).toBeNull();

    await userEvent.click(byTestId('create-btn'));

    await expect.element(byTestId('test-case-form-v1')).not.toBeInTheDocument();
    expect(server.created).toHaveLength(2);
    expect(pipelines.created).toHaveLength(1);

    await expect
      .element(byTestId('test-cases').getByTestId('count'))
      .toHaveTextContent('2');
    await expect
      .element(byTestId('pipeline').getByTestId('count'))
      .toHaveTextContent('1');
  });
});
