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
 * The test-connection dialog on Add Database Service (Mysql), from
 * playwright/e2e/Flow/TestConnectionModal.spec.ts: validation before a test
 * runs, the gate and capability sections, the success and failure states, the
 * long-trace cap and the raw log. The workflow round trip is mocked the way
 * the server answers it; the dialog, the form and the page are real.
 */
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  TestConnectionStepResult,
  WorkflowStatus,
} from '../../../generated/entity/automations/workflow';
import { scaled, suiteTimeout } from '../timeouts';
import {
  connectionDialog,
  field,
  openAddDatabaseService,
  overlaySettled,
  serveNoServiceNamed,
  serveTestConnection,
  WORKFLOW_ID,
} from './serviceConnection';

const DEFINITION_STEPS = [
  {
    name: 'CheckAccess',
    mandatory: true,
    description: 'Check database connectivity',
  },
  { name: 'GetDatabases', mandatory: true, description: 'Get databases' },
];

const PASSED: TestConnectionStepResult[] = [
  { name: 'CheckAccess', passed: true, mandatory: true },
  { name: 'GetDatabases', passed: true, mandatory: true },
];

const accessFailed = (
  errorLog: string,
  message?: string
): TestConnectionStepResult[] => [
  { name: 'CheckAccess', passed: false, mandatory: true, message, errorLog },
];

// A driver that dumps a full stack trace (teradatasql, JDBC, ...).
const LONG_TRACE = Array.from(
  { length: 40 },
  (_, index) => `  at some/driver/frame.method StackFrame.go:${index}`
).join('\n');

/** Names the service and fills the two required Mysql fields. */
const fillMysqlForm = async () => {
  await userEvent.fill(page.getByTestId('service-name'), 'pw_tc_modal');
  await userEvent.fill(field('root/username'), 'test-user');
  await userEvent.fill(field('root/hostPort'), 'localhost:3306');
};

/** Runs the test and waits for the dialog to open. */
const runTest = async () => {
  await userEvent.click(page.getByTestId('test-connection-btn'));

  await expect.element(connectionDialog()).toBeVisible();

  await overlaySettled();
};

/** A trace block is capped and scrolls rather than growing or truncating. */
const expectScrollableTrace = (trace: HTMLElement) => {
  expect(trace.getBoundingClientRect().height).toBeLessThanOrEqual(240);
  expect(trace.scrollHeight).toBeGreaterThan(trace.clientHeight);
};

describe('Test connection dialog', suiteTimeout(120_000), () => {
  beforeEach(async () => {
    serveNoServiceNamed();
    await openAddDatabaseService('Mysql');
  }, scaled(90_000));

  test('an empty form shows every required field error and runs no test', async () => {
    const server = serveTestConnection(DEFINITION_STEPS, PASSED);
    await userEvent.click(page.getByTestId('test-connection-btn'));

    await expect
      .element(page.getByText('Service Name is required.'))
      .toBeVisible();
    await expect.element(page.getByText('Username is required.')).toBeVisible();
    await expect
      .element(page.getByText('Host Port is required.'))
      .toBeVisible();
    expect(server.created).toEqual([]);
  });

  test('with only the name filled it shows the connection field errors', async () => {
    const server = serveTestConnection(DEFINITION_STEPS, PASSED);
    await userEvent.fill(page.getByTestId('service-name'), 'pw_tc_modal');
    await userEvent.click(page.getByTestId('test-connection-btn'));

    await expect.element(page.getByText('Username is required.')).toBeVisible();
    await expect
      .element(page.getByText('Host Port is required.'))
      .toBeVisible();
    await expect
      .element(page.getByText('Service Name is required.'))
      .not.toBeInTheDocument();
    expect(server.created).toEqual([]);
  });

  test('a passing test shows the gate and capability checks, then Done only', async () => {
    const server = serveTestConnection(DEFINITION_STEPS, PASSED);
    await fillMysqlForm();
    await runTest();

    await expect
      .element(page.getByTestId('connection-gate-phase'))
      .toBeVisible();
    await expect
      .element(page.getByTestId('capability-checks-phase'))
      .toBeVisible();
    await expect
      .element(page.getByRole('button', { name: /done/i }))
      .toBeVisible();
    await expect
      .element(page.getByTestId('edit-connection-button'))
      .not.toBeInTheDocument();
    await expect
      .element(page.getByTestId('retry-test-button'))
      .not.toBeInTheDocument();
    expect(server.created[0].request).toMatchObject({
      connectionType: 'Mysql',
      serviceType: 'Database',
      connection: {
        config: { username: 'test-user', hostPort: 'localhost:3306' },
      },
    });
    expect(server.triggered).toEqual([WORKFLOW_ID]);
    await expect.poll(() => server.deletes).toEqual(['?hardDelete=true']);
  });

  test('editing the form after a passing test resets the result', async () => {
    serveTestConnection(DEFINITION_STEPS, PASSED);
    await fillMysqlForm();
    await runTest();
    await userEvent.click(page.getByRole('button', { name: /done/i }));

    await expect.element(connectionDialog()).not.toBeInTheDocument();
    await expect
      .element(page.getByTestId('test-connection-card-Successful'))
      .toBeVisible();
    await expect
      .element(page.getByTestId('test-connection-btn'))
      .toHaveTextContent('Re-test Connection');

    await userEvent.fill(field('root/hostPort'), 'localhost:3307');

    await expect
      .element(page.getByTestId('test-connection-card-ready-to-test'))
      .toBeVisible();
    await expect
      .element(page.getByTestId('test-connection-card-Successful'))
      .not.toBeInTheDocument();
    await expect
      .element(page.getByTestId('test-connection-btn'))
      .toHaveTextContent('Test Connection');
  });

  test('a failed test offers Edit Connection, Retry and the remediation card', async () => {
    serveTestConnection(
      DEFINITION_STEPS,
      accessFailed('Connection refused: localhost:3306'),
      WorkflowStatus.Failed
    );
    await fillMysqlForm();
    await runTest();

    await expect
      .element(page.getByTestId('edit-connection-button'))
      .toBeVisible();
    await expect.element(page.getByTestId('retry-test-button')).toBeVisible();
    await expect
      .element(page.getByTestId('connection-remediation-card'))
      .toBeVisible();
  });

  test('a long stack trace scrolls inside the remediation card', async () => {
    serveTestConnection(
      DEFINITION_STEPS,
      accessFailed(`OperationalError: connection failed\n${LONG_TRACE}`),
      WorkflowStatus.Failed
    );
    await fillMysqlForm();
    await runTest();
    const card = page.getByTestId('connection-remediation-card');

    await expect.element(card).toBeVisible();

    expectScrollableTrace(card.getByCSS('pre').element() as HTMLElement);
  });

  test('a long stack trace scrolls inside an expanded capability check', async () => {
    serveTestConnection(
      DEFINITION_STEPS,
      [
        { name: 'CheckAccess', passed: true, mandatory: true },
        {
          name: 'GetDatabases',
          passed: false,
          mandatory: true,
          errorLog: `OperationalError: permission denied\n${LONG_TRACE}`,
        },
      ],
      WorkflowStatus.Failed
    );
    await fillMysqlForm();
    await runTest();

    // The row cannot expand while the test is still running.
    await expect
      .element(page.getByTestId('connection-remediation-card'))
      .toBeVisible();

    await userEvent.click(
      page.getByTestId('test-connection-step-GetDatabases')
    );
    const trace = page.getByTestId('capability-checks-phase').getByCSS('pre');

    await expect.element(trace).toBeVisible();

    expectScrollableTrace(trace.element() as HTMLElement);
  });

  test('Edit Connection closes the dialog', async () => {
    serveTestConnection(
      DEFINITION_STEPS,
      accessFailed('Auth failed'),
      WorkflowStatus.Failed
    );
    await fillMysqlForm();
    await runTest();
    await userEvent.click(page.getByTestId('edit-connection-button'));

    await expect.element(connectionDialog()).not.toBeInTheDocument();
    await expect
      .element(page.getByTestId('connection-gate-phase'))
      .not.toBeInTheDocument();
  });

  test('the raw connection log shows and hides', async () => {
    serveTestConnection(
      DEFINITION_STEPS,
      accessFailed('Connection refused: localhost:3306', 'Connection failed'),
      WorkflowStatus.Failed
    );
    await fillMysqlForm();
    await runTest();
    await userEvent.click(page.getByText(/show.*raw.*connection.*log/i));

    await expect
      .element(page.getByTestId('raw-connection-log'))
      .toHaveTextContent('Connection refused: localhost:3306');

    await userEvent.click(page.getByText(/hide.*raw.*connection.*log/i));

    await expect
      .element(page.getByTestId('raw-connection-log'))
      .not.toBeInTheDocument();
  });
});
