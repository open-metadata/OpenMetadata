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
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { ResourceEntity } from '../../../../enums/permissions.enum';
import { Operation } from '../../../../generated/entity/policies/policy';
import { TestCaseStatus } from '../../../../generated/tests/testCase';
import { queryClient } from '../../../../queryClient';
import {
  makeFailedRowsSample,
  makeIncident,
  makeTestCase,
  persona,
  serveTestCasePage,
  TABLE_TESTS_EDITOR,
  TEST_CASE_EDITOR,
  TEST_CASE_VIEWER,
} from '../../fixtures/dataQuality';
import { DATA_CONSUMER, Persona, servePersona } from '../../fixtures/personas';
import { networkIdle } from '../../network';
import { renderApp } from '../../renderWithApp';
import { scaled, suiteTimeout } from '../../timeouts';

const DEFINITION = makeTestCase(1).testDefinition;
const TEST_CASE = makeTestCase(1, {
  status: TestCaseStatus.Failed,
  parameterValues: [
    { name: 'minValue', value: '10' },
    { name: 'maxValue', value: '100' },
  ],
  testDefinition: {
    ...DEFINITION,
    displayName: 'Table Row Count To Be Between',
  },
});
const INCIDENT = makeIncident(TEST_CASE);

/**
 * Test case ViewAll, as the Playwright VIEW_RESULTS / VIEW_INCIDENTS policies,
 * and no table ViewTests.
 */
const TEST_CASE_READER = persona('test_case_reader', 17, {
  [ResourceEntity.TEST_CASE]: [Operation.ViewAll, Operation.ViewBasic],
  [ResourceEntity.TABLE]: [Operation.ViewBasic],
});

const byTestId = (id: string) => page.getByTestId(id);

const openTestCase = async (
  user: Persona,
  options: Parameters<typeof serveTestCasePage>[1] = {},
  owned = false
) => {
  queryClient.clear();
  servePersona(user, () => ({
    owners: owned ? [{ id: user.user.id, type: 'user' }] : [],
  }));
  const server = serveTestCasePage(TEST_CASE, options);
  await renderApp(`/test-case/${TEST_CASE.fullyQualifiedName}`, user.user);

  await expect
    .element(byTestId('entity-page-header'), { timeout: scaled(60_000) })
    .toBeVisible();

  await networkIdle();

  return server;
};

describe('Test case details permissions', suiteTimeout(120_000), () => {
  test('test case ViewBasic shows the header and the test definition', async () => {
    await openTestCase(TEST_CASE_VIEWER);

    await expect
      .element(byTestId('test-definition-name'))
      .toHaveTextContent(/Table Row Count To Be Between/i);
  });

  test.each([
    { name: 'test case ViewAll', user: TEST_CASE_READER, canEdit: false },
    { name: 'table ViewTests', user: TEST_CASE_VIEWER, canEdit: false },
    { name: 'test case EditAll', user: TEST_CASE_EDITOR, canEdit: true },
    { name: 'table EditTests', user: TABLE_TESTS_EDITOR, canEdit: true },
  ])(
    '$name: incident listed, status editable $canEdit',
    async ({ user, canEdit }) => {
      await openTestCase(user, { incident: INCIDENT });

      await expect
        .element(page.getByText('Severity 1', { exact: true }))
        .toBeVisible();

      if (canEdit) {
        await expect.element(byTestId('edit-resolution-icon')).toBeVisible();
      } else {
        expect(byTestId('edit-resolution-icon').query()).toBeNull();
      }

      await userEvent.click(page.getByRole('tab', { name: /Incident/i }));

      await expect.element(byTestId('issue-tab-container')).toBeVisible();
      await expect.element(byTestId('open-task')).toBeVisible();
      await expect.element(byTestId('closed-task')).toBeVisible();
    }
  );

  test('test case EditAll edits parameters but cannot delete the failed-rows sample', async () => {
    await openTestCase(TEST_CASE_EDITOR, {
      failedRows: makeFailedRowsSample(),
    });

    // The sample must be on screen, or a hidden Delete would pass vacuously.
    await expect.element(byTestId('sample-data-table')).toBeVisible();
    // Parameter edit comes from the same test case permission that gates Delete,
    // so the absence below is checked once that permission has applied.
    await expect.element(byTestId('edit-parameter-icon')).toBeVisible();
    expect(byTestId('sample-data-manage-button').query()).toBeNull();
  });

  test('the owner deletes the failed-rows sample', async () => {
    const server = await openTestCase(
      DATA_CONSUMER,
      { failedRows: makeFailedRowsSample() },
      true
    );

    await expect.element(byTestId('sample-data-table')).toBeVisible();

    await userEvent.click(byTestId('sample-data-manage-button'));
    await userEvent.click(byTestId('delete-button'));
    await userEvent.click(byTestId('confirm-button'));

    await expect.poll(() => server.deletedSamples).toEqual([TEST_CASE.id]);
    await expect.element(byTestId('sample-data-table')).not.toBeInTheDocument();
  });
});
