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
 * The incident controls in the test case page header (`/test-case/<fqn>`).
 * The incident APIs accept EditTests or EditAll on the table under test as
 * well as the test case's own grants (TestCaseResolutionStatusResource
 * .buildEditAuthRequests), so a user with table EditTests alone must get the
 * edit controls (issue 39934).
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { ResourceEntity } from '../../../../enums/permissions.enum';
import { Operation } from '../../../../generated/entity/policies/policy';
import { TestCaseStatus } from '../../../../generated/tests/testCase';
import { Severities } from '../../../../generated/tests/testCaseResolutionStatus';
import { queryClient } from '../../../../queryClient';
import {
  makeIncident,
  makeTestCase,
  serveTestCasePage,
} from '../../fixtures/dataQuality';
import { Persona, servePersona } from '../../fixtures/personas';
import { networkIdle } from '../../network';
import { renderApp } from '../../renderWithApp';
import { chooseOption } from '../../settings/platformSettings';
import { scaled } from '../../timeouts';

const testCase = makeTestCase(1, { status: TestCaseStatus.Failed });
const incident = makeIncident(testCase);

const persona = (name: string, i: number, table: Operation[]): Persona => ({
  user: {
    id: `0a8f0c1e-0000-4000-8000-0000000000f${i}`,
    name: `pw_${name}`,
    displayName: `PW ${name}`,
    fullyQualifiedName: `pw_${name}`,
    email: `pw_${name}@open-metadata.org`,
    isAdmin: false,
    isBot: false,
    teams: [],
    roles: [],
  },
  allowed: [Operation.ViewBasic],
  allowedOn: {
    [ResourceEntity.TABLE]: table,
    [ResourceEntity.TEST_CASE]: [Operation.ViewAll],
  },
});

/** The issue's policy: table EditTests, nothing editable on the test case. */
const TABLE_TEST_EDITOR = persona('table_test_editor', 1, [
  Operation.ViewAll,
  Operation.EditTests,
]);

const TEST_CASE_READER = persona('incident_reader', 2, [Operation.ViewAll]);

const openTestCase = async (user: Persona) => {
  queryClient.clear();
  servePersona(user);
  const { incidentPatches: patches } = serveTestCasePage(testCase, {
    incident,
  });
  await renderApp(`/test-case/${testCase.fullyQualifiedName}`, user.user);

  await expect
    .element(page.getByText('Severity 1', { exact: true }), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  await networkIdle();

  return patches;
};

describe('Test case page incident controls', () => {
  test(
    'a user with table EditTests alone can edit the incident',
    async () => {
      const patches = await openTestCase(TABLE_TEST_EDITOR);

      await expect
        .element(page.getByTestId('edit-resolution-icon'))
        .toBeVisible();

      await userEvent.click(page.getByTestId('edit-severity-icon'));
      await chooseOption('severity-select', 'Severity 2');
      await userEvent.click(page.getByRole('button', { name: 'Save' }));

      await expect
        .element(page.getByText('Severity 2', { exact: true }))
        .toBeVisible();

      expect(patches).toEqual([
        [{ op: 'replace', path: '/severity', value: Severities.Severity2 }],
      ]);
    },
    scaled(90_000)
  );

  test(
    'a user with no edit grant on the table or the test case gets no incident controls',
    async () => {
      await openTestCase(TEST_CASE_READER);

      expect(page.getByTestId('edit-resolution-icon').query()).toBeNull();
      expect(page.getByTestId('edit-severity-icon').query()).toBeNull();
    },
    scaled(90_000)
  );
});
