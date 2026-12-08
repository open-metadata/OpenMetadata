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
import { Operation as PatchOperation } from 'fast-json-patch';
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { ResourceEntity } from '../../../../enums/permissions.enum';
import { Operation } from '../../../../generated/entity/policies/policy';
import {
  Task,
  TaskCategory,
  TaskStatus,
  TaskType,
} from '../../../../generated/entity/tasks/task';
import { TestCaseStatus } from '../../../../generated/tests/testCase';
import {
  Severities,
  TestCaseResolutionStatus,
} from '../../../../generated/tests/testCaseResolutionStatus';
import { TestDefinition } from '../../../../generated/tests/testDefinition';
import { queryClient } from '../../../../queryClient';
import { makeIncident, makeTestCase } from '../../fixtures/dataQuality';
import { serveEntity } from '../../fixtures/entityPage';
import { Persona, servePersona } from '../../fixtures/personas';
import { worker } from '../../msw';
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

const incidentTask: Task = {
  id: incident.stateId ?? '',
  taskId: 'TASK-00001',
  name: 'TASK-00001',
  category: TaskCategory.Incident,
  type: TaskType.IncidentResolution,
  status: TaskStatus.Open,
  createdBy: { id: TABLE_TEST_EDITOR.user.id, type: 'user' },
};

const testDefinition: TestDefinition = {
  ...testCase.testDefinition,
  name: testCase.testDefinition.name ?? '',
  testPlatforms: [],
  parameterDefinition: [],
};

/**
 * Serves the test case page's incident reads, and records each JSON patch the
 * page sends for the incident status, applying it like the server does.
 */
const serveIncident = () => {
  let stored: TestCaseResolutionStatus = { ...incident };
  const patches: PatchOperation[][] = [];
  worker.use(
    http.get(
      '/api/v1/dataQuality/testCases/testCaseIncidentStatus/stateId/:stateId',
      () => HttpResponse.json({ data: [stored], paging: { total: 1 } })
    ),
    http.patch(
      '/api/v1/dataQuality/testCases/testCaseIncidentStatus/:id',
      async ({ request }) => {
        const ops = (await request.json()) as PatchOperation[];
        patches.push(ops);
        const severity = ops.find((op) => op.path === '/severity');
        if (severity && 'value' in severity) {
          stored = { ...stored, severity: severity.value as Severities };
        }

        return HttpResponse.json(stored);
      }
    ),
    http.get('/api/v1/tasks/:id', () => HttpResponse.json(incidentTask)),
    http.get('/api/v1/dataQuality/testCases/testCaseResults/:fqn', () =>
      HttpResponse.json({ data: [], paging: { total: 0 } })
    ),
    http.get('/api/v1/dataQuality/testDefinitions/:id', () =>
      HttpResponse.json(testDefinition)
    ),
    // TestCaseResource answers 404 when the test case has no failed rows sample.
    http.get('/api/v1/dataQuality/testCases/:id/failedRowsSample', () =>
      HttpResponse.json({ code: 404 }, { status: 404 })
    )
  );

  return patches;
};

const openTestCase = async (user: Persona) => {
  queryClient.clear();
  servePersona(user);
  serveEntity('dataQuality/testCases', {
    ...testCase,
    id: testCase.id ?? '',
    incidentId: incident.stateId,
  });
  const patches = serveIncident();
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
