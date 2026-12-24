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
 * The results tab of the test case details page: the result history (chart,
 * tiles, run details card, the failure threshold a run was judged against) in
 * AI mode, as the Playwright specs it replaces open it, and the failed-rows
 * sample on the classic page.
 */
import { toastQueue } from '@openmetadata/ui-core-components';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  TestCase,
  TestCaseResult,
  TestCaseStatus,
  ThresholdUnit,
} from '../../../../generated/tests/testCase';
import {
  makeFailedRowsSample,
  makeTestCase,
  makeTestCaseResult,
  serveTestCasePage,
  TestCasePageOptions,
} from '../../fixtures/dataQuality';
import { ADMIN, servePersona } from '../../fixtures/personas';
import { networkIdle } from '../../network';
import { renderAiApp, renderApp } from '../../renderWithApp';
import { scaled, suiteTimeout } from '../../timeouts';

const MINUTE = 60_000;
const HOUR = 60 * MINUTE;
const DAY = 24 * HOUR;

const byTestId = (id: string) => page.getByTestId(id);

/** A table row count test that expects exactly 10,000 rows. */
const rowCountToEqual = (i: number, latest?: TestCaseResult): TestCase =>
  makeTestCase(i, {
    testDefinition: {
      id: '7e5d0000-0000-4000-8000-000000000003',
      type: 'testDefinition',
      name: 'tableRowCountToEqual',
      fullyQualifiedName: 'tableRowCountToEqual',
    },
    parameterValues: [{ name: 'value', value: '10000' }],
    testCaseStatus: latest?.testCaseStatus,
    testCaseResult: latest,
  });

const ROW_COUNT_TO_EQUAL: TestCasePageOptions['testDefinition'] = {
  parameterDefinition: [{ name: 'value', displayName: 'Count' }],
};

/** A run that measured `rowCount`. */
const measured = (
  timestamp: number,
  testCaseStatus: TestCaseStatus,
  value: number,
  overrides: Partial<TestCaseResult> = {}
) =>
  makeTestCaseResult(timestamp, testCaseStatus, {
    result: `Found rowCount=${value} vs. the expected 10000`,
    testResultValue: [{ name: 'value', value: String(value) }],
    ...overrides,
  });

/** A run that stopped before measuring anything. */
const aborted = (timestamp: number, overrides: Partial<TestCaseResult> = {}) =>
  makeTestCaseResult(timestamp, TestCaseStatus.Aborted, {
    result: 'The query timed out before a row count could be taken',
    ...overrides,
  });

/** A not-null test on `user_id`, whose current threshold is 50% of rows. */
const notNull = (latest: TestCaseResult): TestCase =>
  makeTestCase(1, {
    column: 'user_id',
    status: latest.testCaseStatus,
    testDefinition: {
      id: '7e5d0000-0000-4000-8000-000000000001',
      type: 'testDefinition',
      name: 'columnValuesToBeNotNull',
      fullyQualifiedName: 'columnValuesToBeNotNull',
    },
    parameterValues: [
      { name: 'threshold', value: '50' },
      { name: 'thresholdUnit', value: ThresholdUnit.Percentage },
    ],
    testCaseResult: latest,
  });

/**
 * The results tab in AI mode, with `results` as the run history of
 * `testCase`, a row count test by default.
 */
const openResults = async (
  results: TestCaseResult[],
  options: Omit<TestCasePageOptions, 'results'> = {},
  testCase = rowCountToEqual(1, results[results.length - 1])
) => {
  servePersona(ADMIN);
  const server = serveTestCasePage(testCase, {
    testDefinition: ROW_COUNT_TO_EQUAL,
    results,
    ...options,
  });
  await renderAiApp(
    `/observability/test-case/${testCase.fullyQualifiedName}/test-case-results`
  );

  await expect
    .element(byTestId('test-summary-container'), { timeout: scaled(60_000) })
    .toBeVisible();

  return server;
};

const tile = (key: string) =>
  byTestId(`run-summary-${key}`).element().querySelector('[data-value]');

const runDetails = () => byTestId('run-details-card');

describe('Test case result history', suiteTimeout(180_000), () => {
  test('plots the expectation line, the aborted run and the selection', async () => {
    const now = Date.now();
    // An aborted run in the middle, so the chart places a run with no value
    // between measured ones.
    const runs = [9980, 10020, undefined, 9990, 10010].map((value, index) => {
      const at = now - (5 - index) * HOUR;

      return value === undefined
        ? aborted(at)
        : measured(at, TestCaseStatus.Success, value);
    });
    await openResults(runs);

    const chart = byTestId('graph-container');

    await expect
      .element(chart.getByText('Expected 10,000', { exact: true }))
      .toBeVisible();

    // The runs are listed in a screen-reader-only list beside the chart.
    expect(
      chart
        .element()
        .querySelectorAll(
          '[data-testid="test-summary-point-value"][data-status="Aborted"]'
        )
    ).toHaveLength(1);
    // A single series draws no legend.
    expect(chart.getByText(/^value$/).query()).toBeNull();

    // The card opens on the newest run, which succeeded.
    await expect
      .element(runDetails())
      .toHaveAttribute('data-status', 'Success');

    // The aborted run is two before the newest, last one.
    chart.getByRole('group', { name: 'Test Case Results' }).element().focus();
    await userEvent.keyboard('{End}{ArrowLeft}{ArrowLeft}{Enter}');

    await expect
      .element(runDetails())
      .toHaveAttribute('data-status', 'Aborted');
  });

  test('captions the chart and recounts the tiles for a new range', async () => {
    const now = Date.now();
    const startOfToday = new Date(now).setHours(0, 0, 0, 0);
    // Runs a few minutes ago, kept inside today even just after midnight.
    const today = (minutesAgo: number) =>
      Math.max(now - minutesAgo * MINUTE, startOfToday + (10 - minutesAgo));
    const server = await openResults([
      aborted(now - 12 * DAY),
      measured(now - 10 * DAY, TestCaseStatus.Success, 10000),
      measured(today(3), TestCaseStatus.Success, 10000),
      measured(today(2), TestCaseStatus.Failed, 9000),
      measured(today(1), TestCaseStatus.Success, 10000),
    ]);

    const history = byTestId('test-summary-container');

    await expect
      .element(history.getByRole('heading', { name: 'Result history' }))
      .toBeVisible();
    await expect
      .element(history.getByTestId('result-history-caption'))
      .toHaveTextContent('Row count vs. expected 10,000');

    // The default window is the last 30 days.
    await expect.poll(() => tile('runs')?.textContent).toBe('5');

    expect(tile('passed')?.textContent).toBe('3');
    expect(tile('failed')?.textContent).toBe('1');
    expect(tile('aborted')?.textContent).toBe('1');
    expect(tile('success-rate')?.textContent).toBe('60%');

    await networkIdle();
    server.resultRequests.length = 0;

    await userEvent.click(
      history.getByRole('button', { name: 'Calendar Date range picker' })
    );
    await userEvent.click(
      page.getByRole('button', { name: 'Today', exact: true })
    );
    await userEvent.click(
      page.getByRole('button', { name: 'Apply', exact: true })
    );

    await expect.poll(() => tile('runs')?.textContent).toBe('3');

    expect(tile('passed')?.textContent).toBe('2');
    expect(tile('failed')?.textContent).toBe('1');
    expect(tile('aborted')?.textContent).toBe('0');
    expect(tile('success-rate')?.textContent).toBe('66.7%');

    expect(server.resultRequests).toHaveLength(1);

    const [request] = server.resultRequests;

    expect(Number(request.searchParams.get('startTs'))).toBe(startOfToday);
    expect(Number(request.searchParams.get('endTs'))).toBeGreaterThanOrEqual(
      now
    );
  });

  test('shows a failed run against its expectation', async () => {
    await openResults([
      measured(Date.now() - MINUTE, TestCaseStatus.Failed, 110, {
        duration: 2600,
      }),
    ]);

    const card = runDetails();

    await expect
      .element(card.getByRole('heading', { name: 'Run details' }))
      .toBeVisible();
    await expect.element(card).toHaveAttribute('data-status', 'Failed');
    await expect
      .element(card.getByTestId('run-details-duration'))
      .toHaveTextContent('2.6s');
    await expect
      .element(card.getByTestId('run-details-definition'))
      .toHaveTextContent('tableRowCountToEqual');
    await expect
      .element(card.getByTestId('run-details-expected'))
      .toHaveTextContent('10,000');
    await expect
      .element(card.getByTestId('run-details-found'))
      .toHaveTextContent('110');
    await expect
      .element(card.getByTestId('run-details-difference'))
      .toHaveTextContent('-9,890 (-98.9%)');
    await expect
      .element(card.getByTestId('run-details-comparison'))
      .toBeVisible();
  });

  test('shows an aborted run as an execution error and still charts it', async () => {
    const error = {
      duration: 30000,
      result: 'Error computing tableRowCountToEqual',
      testResultValue: [],
      errorDetails: {
        errorType: 'QueryCanceled',
        message: 'canceling statement due to statement timeout',
        stackTrace: [
          'Traceback (most recent call last):',
          '  File "/ingestion/validator.py", line 42, in run',
          '    rows = session.execute(query)',
          'psycopg2.errors.QueryCanceled: canceling statement due to statement timeout',
        ].join('\n'),
      },
    };
    await openResults([
      aborted(Date.now() - 3 * MINUTE, error),
      aborted(Date.now() - MINUTE, error),
    ]);

    const card = runDetails();

    await expect.element(card).toHaveAttribute('data-status', 'Aborted');
    await expect
      .element(card.getByTestId('run-details-duration'))
      .toHaveTextContent('30.0s (timeout)');
    await expect
      .element(card.getByTestId('run-details-found'))
      .toHaveTextContent('—');

    expect(card.getByTestId('run-details-comparison').query()).toBeNull();

    await expect
      .element(card.getByTestId('run-execution-error-type'))
      .toHaveTextContent('QueryCanceled');
    await expect
      .element(card.getByTestId('run-execution-error-message'))
      .toHaveTextContent('canceling statement due to statement timeout');
    await expect
      .element(card.getByTestId('run-execution-error-traceback'))
      .toHaveTextContent(
        /psycopg2\.errors\.QueryCanceled: canceling statement due to statement timeout/
      );

    // Both aborted runs get a point on the chart despite recording no value.
    expect(
      byTestId('graph-container')
        .element()
        .querySelectorAll(
          '[data-testid^="test-summary-point-"][data-status="Aborted"]'
        )
    ).toHaveLength(2);
  });

  test.each([
    {
      name: 'a strict run fails with no tolerance',
      status: TestCaseStatus.Failed,
      applied: { applied: true, value: 0, unit: ThresholdUnit.Absolute },
      threshold: 'No tolerance',
      failed: '3 row(s) (3.00%)',
    },
    {
      name: 'a relative run passes within 5% of rows',
      status: TestCaseStatus.Success,
      applied: { applied: true, value: 5, unit: ThresholdUnit.Percentage },
      threshold: '5% of rows',
      failed: '3.00% (3 row(s))',
    },
  ])(
    'shows the threshold the run recorded: $name',
    async ({ status, applied, threshold, failed }) => {
      // 3 null rows in 100. The card reads the run's own threshold, not the
      // test's current 50%.
      const run = makeTestCaseResult(Date.now() - MINUTE, status, {
        result: 'Found 3 null rows out of 100 evaluated (3.00%).',
        appliedThreshold: applied,
        failedRows: 3,
        passedRows: 97,
        failedRowsPercentage: 3,
        passedRowsPercentage: 97,
        testResultValue: [{ name: 'nullCount', value: '3' }],
      });
      await openResults(
        [run],
        { testDefinition: { parameterDefinition: [] } },
        notNull(run)
      );

      const card = runDetails();

      await expect.element(card).toHaveAttribute('data-status', status);
      await expect
        .element(card.getByTestId('run-details-threshold'))
        .toHaveTextContent(threshold);
      await expect
        .element(card.getByTestId('run-details-failed'))
        .toHaveTextContent(failed);
      await expect
        .element(card.getByTestId('run-details-evaluated'))
        .toHaveTextContent('100 row(s)');
    }
  );

  test('shows a failed results request as an error, and loads the run on Retry', async () => {
    const run = measured(Date.now() - MINUTE, TestCaseStatus.Failed, 110);
    const testCase = rowCountToEqual(1, run);
    servePersona(ADMIN);
    const server = serveTestCasePage(testCase, {
      testDefinition: ROW_COUNT_TO_EQUAL,
      results: [run],
    });
    server.failResults = true;
    await renderAiApp(
      `/observability/test-case/${testCase.fullyQualifiedName}/test-case-results`
    );

    const history = byTestId('test-summary-container');
    const loadError = history.getByTestId('test-summary-load-error');

    // The failure reads as one, not as an empty range.
    await expect
      .element(loadError, { timeout: scaled(60_000) })
      .toHaveTextContent(/Error while fetching Test Case Results/);

    expect(history.getByTestId('run-summary-tiles').query()).toBeNull();

    server.failResults = false;
    await userEvent.click(loadError.getByRole('button', { name: 'Retry' }));

    await expect.poll(() => tile('runs')?.textContent).toBe('1');
    await expect.element(loadError).not.toBeInTheDocument();
  });
});

describe('Failed rows sample', suiteTimeout(180_000), () => {
  /** The classic results tab of a test case on the `amount` column. */
  const openSample = async (
    i: number,
    latest: TestCaseResult,
    options: TestCasePageOptions = {}
  ) => {
    const testCase = makeTestCase(i, {
      column: 'amount',
      status: latest.testCaseStatus,
      testCaseResult: latest,
    });
    servePersona(ADMIN);
    const server = serveTestCasePage(testCase, options);
    await renderApp(
      `/test-case/${testCase.fullyQualifiedName}/test-case-results`
    );

    await expect
      .element(byTestId('test-case-result-tab-container'), {
        timeout: scaled(60_000),
      })
      .toBeVisible();

    await networkIdle();

    return server;
  };

  test('highlights the failed column, and Delete removes the sample', async () => {
    const sample = makeFailedRowsSample();
    const server = await openSample(
      1,
      makeTestCaseResult(Date.now(), TestCaseStatus.Failed),
      { failedRows: sample }
    );

    const table = byTestId('sample-data-table');

    await expect.element(table).toBeVisible();

    // Every cell of the tested column is marked failed, and nothing else.
    const failed = [
      ...table.element().querySelectorAll('.failed-sample-data-column'),
    ];

    expect(failed.map((cell) => cell.textContent)).toEqual(
      sample.rows?.map(([, amount]) => amount)
    );

    await userEvent.click(byTestId('sample-data-manage-button'));
    await userEvent.click(byTestId('delete-button'));

    await expect.element(byTestId('delete-modal')).toBeVisible();

    await userEvent.click(byTestId('confirm-button'));

    await expect.poll(() => server.deletedSamples).toHaveLength(1);
    await expect.element(table).not.toBeInTheDocument();

    expect(byTestId('sample-data-manage-button').query()).toBeNull();
  });

  test('fetches the sample for a passing run that stayed within its threshold', async () => {
    const sample = makeFailedRowsSample();
    const server = await openSample(
      2,
      makeTestCaseResult(Date.now(), TestCaseStatus.Success, {
        failedRows: 7,
      }),
      { failedRows: sample }
    );

    const table = byTestId('sample-data-table');

    await expect.element(table).toBeVisible();

    expect(server.sampleRequests).toBe(1);
    expect(table.getByRole('row').elements()).toHaveLength(
      (sample.rows?.length ?? 0) + 1
    );

    for (const column of sample.columns ?? []) {
      await expect
        .element(table.getByRole('columnheader', { name: column, exact: true }))
        .toBeVisible();
    }
  });

  test('does not request a sample for a passing run without failed rows', async () => {
    const server = await openSample(
      3,
      makeTestCaseResult(Date.now(), TestCaseStatus.Success),
      { failedRows: makeFailedRowsSample() }
    );

    await expect
      .element(byTestId('test-case-last-run-banner-success'))
      .toBeVisible();

    expect(server.sampleRequests).toBe(0);
    expect(byTestId('sample-data-table').query()).toBeNull();
  });

  test('takes a 404 for a failed run without a sample as no sample, without an error', async () => {
    const server = await openSample(
      4,
      makeTestCaseResult(Date.now(), TestCaseStatus.Failed)
    );

    await expect
      .element(byTestId('test-case-last-run-banner-failed'))
      .toBeVisible();

    expect(server.sampleRequests).toBe(1);
    expect(byTestId('sample-data-table').query()).toBeNull();
    expect(toastQueue.visibleToasts).toEqual([]);
  });
});
