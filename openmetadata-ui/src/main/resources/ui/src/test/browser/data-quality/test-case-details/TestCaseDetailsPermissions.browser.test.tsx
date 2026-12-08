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
  makeIncident,
  makeTestCase,
  persona,
  serveTestCasePage,
  TABLE_TESTS_EDITOR,
  TEST_CASE_EDITOR,
  TEST_CASE_VIEWER,
} from '../../fixtures/dataQuality';
import { Persona, servePersona } from '../../fixtures/personas';
import { networkIdle } from '../../network';
import { renderApp } from '../../renderWithApp';
import { scaled, suiteTimeout } from '../../timeouts';

const DEFINITION = makeTestCase(1).testDefinition;
const TEST_CASE = makeTestCase(1, {
  status: TestCaseStatus.Failed,
  testDefinition: {
    ...DEFINITION,
    displayName: 'Table Row Count To Be Between',
  },
});
const INCIDENT = makeIncident(TEST_CASE);

const TABLE_VIEW = [Operation.ViewBasic, Operation.ViewTests];

/** Test case ViewAll, as the Playwright VIEW_RESULTS / VIEW_INCIDENTS policies. */
const TEST_CASE_READER = persona('test_case_reader', 17, {
  [ResourceEntity.TEST_CASE]: [Operation.ViewAll, Operation.ViewBasic],
  [ResourceEntity.TABLE]: TABLE_VIEW,
});

/**
 * Table ViewTests only. Test case ViewBasic is added because the `/test-case/*`
 * route is guarded by test case view permission.
 */
const TABLE_TESTS_READER = persona('table_tests_reader', 18, {
  [ResourceEntity.TEST_CASE]: [Operation.ViewBasic],
  [ResourceEntity.TABLE]: TABLE_VIEW,
});

const byTestId = (id: string) => page.getByTestId(id);

const openTestCase = async (
  user: Persona,
  options: Parameters<typeof serveTestCasePage>[1] = {}
) => {
  queryClient.clear();
  servePersona(user);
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
    { name: 'test case ViewAll', user: TEST_CASE_READER },
    { name: 'table ViewTests', user: TABLE_TESTS_READER },
  ])('$name shows the results', async ({ user }) => {
    await openTestCase(user);

    await expect
      .element(byTestId('test-case-result-tab-container'))
      .toBeVisible();
  });

  test.each([
    { name: 'test case ViewAll', user: TEST_CASE_READER, canEdit: false },
    { name: 'table ViewTests', user: TABLE_TESTS_READER, canEdit: false },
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
});
