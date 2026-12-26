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
import { expect, test } from '@playwright/test';
import type {
  Location,
  TestCase,
  TestError,
  TestResult,
  TestStep,
} from '@playwright/test/reporter';
import TimeoutDiagnosticsReporter, {
  describeFailingStep,
  findFailingStep,
} from '../reporters/TimeoutDiagnosticsReporter';

type StepFields = {
  title: string;
  duration: number;
  category?: string;
  error?: TestError;
  location?: Location;
  steps?: TestStep[];
};

const makeStep = (fields: StepFields): TestStep =>
  ({
    annotations: [],
    attachments: [],
    category: fields.category ?? 'test.step',
    duration: fields.duration,
    error: fields.error,
    location: fields.location,
    params: {},
    startTime: new Date(0),
    steps: fields.steps ?? [],
    title: fields.title,
  } as unknown as TestStep);

type ResultFields = {
  status?: TestResult['status'];
  steps?: TestStep[];
  errors?: TestError[];
  error?: TestError;
};

const makeResult = (fields: ResultFields): TestResult =>
  ({
    error: fields.error,
    errors: fields.errors ?? [],
    status: fields.status ?? 'timedOut',
    steps: fields.steps ?? [],
  } as unknown as TestResult);

const NO_TEST_CASE = undefined as unknown as TestCase;

test.describe('findFailingStep', () => {
  test('returns the innermost unfinished step when a test hangs in nested steps', () => {
    const steps = [
      makeStep({
        title: 'outer step',
        duration: -1,
        steps: [
          makeStep({
            title: 'inner step',
            duration: -1,
          }),
        ],
      }),
    ];

    expect(findFailingStep(steps)?.title).toBe('inner step');
  });

  test('returns the only unfinished step when a completed step precedes the hang', () => {
    const steps = [
      makeStep({ title: 'quick step', duration: 3 }),
      makeStep({ title: 'hanging step', duration: -1 }),
    ];

    expect(findFailingStep(steps)?.title).toBe('hanging step');
  });

  test('returns undefined when there are no steps', () => {
    expect(findFailingStep([])).toBeUndefined();
  });

  test('returns undefined when no step is unfinished or errored', () => {
    const steps = [
      makeStep({ title: 'a', duration: 5 }),
      makeStep({ title: 'b', duration: 0 }),
    ];

    expect(findFailingStep(steps)).toBeUndefined();
  });

  test('returns the deepest errored step when no step is unfinished', () => {
    const steps = [
      makeStep({
        title: 'outer',
        duration: 10,
        error: { message: 'outer failed' },
        steps: [
          makeStep({
            title: 'inner',
            duration: 20,
            error: { message: 'inner failed' },
          }),
        ],
      }),
    ];

    expect(findFailingStep(steps)?.title).toBe('inner');
  });

  test('breaks ties between errored siblings by duration', () => {
    const steps = [
      makeStep({ title: 'short', duration: 5, error: { message: 'x' } }),
      makeStep({ title: 'long', duration: 20, error: { message: 'y' } }),
    ];

    expect(findFailingStep(steps)?.title).toBe('long');
  });

  test('prefers an unfinished step over a deeper stale errored step', () => {
    const steps = [
      makeStep({
        title: 'setup',
        duration: 5,
        error: { message: 'soft assert failed' },
        steps: [
          makeStep({
            title: 'setup child',
            duration: 8,
            error: { message: 'soft assert child failed' },
          }),
        ],
      }),
      makeStep({ title: 'hang', duration: -1 }),
    ];

    expect(findFailingStep(steps)?.title).toBe('hang');
  });

  test('does not let a stale errored step displace an unfinished one found first', () => {
    const steps = [
      makeStep({ title: 'hang', duration: -1 }),
      makeStep({
        title: 'later errored',
        duration: 9,
        error: { message: 'later failed' },
      }),
    ];

    expect(findFailingStep(steps)?.title).toBe('hang');
  });

  test('treats a step with both duration -1 and an error as unfinished', () => {
    const steps = [
      makeStep({
        title: 'abandoned with error',
        duration: -1,
        error: { message: 'leftover' },
      }),
    ];

    expect(findFailingStep(steps)?.duration).toBe(-1);
  });
});

test.describe('describeFailingStep', () => {
  test('emits the prefix, title, duration and category for an unfinished step', () => {
    const steps = [makeStep({ title: 'inner step', duration: -1 })];

    expect(describeFailingStep(steps)).toBe(
      'Timed out in step: inner step (-1ms, category "test.step")'
    );
  });

  test('includes the source location when present on an unfinished step', () => {
    const steps = [
      makeStep({
        title: 'inner step',
        duration: -1,
        location: { file: 'Flow.spec.ts', line: 42, column: 7 },
      }),
    ];

    expect(describeFailingStep(steps)).toBe(
      'Timed out in step: inner step (-1ms, category "test.step")\n' +
        '  at Flow.spec.ts:42:7'
    );
  });

  test('omits the call log for an unfinished step (no error message)', () => {
    const steps = [
      makeStep({
        title: 'inner step',
        duration: -1,
        location: { file: 'F.spec.ts', line: 1, column: 1 },
      }),
    ];

    expect(describeFailingStep(steps)?.split('\n')).toHaveLength(2);
  });

  test('extracts the call log from an errored step and drops the timeout line', () => {
    const steps = [
      makeStep({
        title: 'click',
        duration: 1000,
        category: 'pw:api',
        error: {
          message:
            'Error: Test timeout of 2000ms exceeded.\nwaiting for locator("button")\nelement was detached from the DOM',
        },
      }),
    ];

    const diagnosis = describeFailingStep(steps);

    expect(diagnosis).toContain('Timed out in step: click (1000ms');
    expect(diagnosis).toContain('waiting for locator("button")');
    expect(diagnosis).toContain('element was detached from the DOM');
    expect(diagnosis).not.toMatch(/Test timeout of 2000ms exceeded/);
  });

  test('returns undefined when there is no failing step', () => {
    expect(describeFailingStep([])).toBeUndefined();
  });
});

test.describe('TimeoutDiagnosticsReporter', () => {
  test('prepends the diagnosis to the first error of a timed-out result', () => {
    const reporter = new TimeoutDiagnosticsReporter();
    const result = makeResult({
      steps: [
        makeStep({
          title: 'outer step',
          duration: -1,
          steps: [makeStep({ title: 'inner step', duration: -1 })],
        }),
      ],
      errors: [{ message: 'Test timeout of 2000ms exceeded.' }],
    });

    reporter.onTestEnd(NO_TEST_CASE, result);

    expect(result.errors[0].message).toMatch(
      /^Timed out in step: inner step \(-1ms, category "test\.step"\)/
    );
    expect(result.errors[0].message).toContain(
      'Test timeout of 2000ms exceeded.'
    );
  });

  test('also prefixes the error stack when present', () => {
    const reporter = new TimeoutDiagnosticsReporter();
    const result = makeResult({
      steps: [makeStep({ title: 'inner step', duration: -1 })],
      errors: [
        {
          message: 'Test timeout of 2000ms exceeded.',
          stack:
            'Error: Test timeout of 2000ms exceeded.\n    at Flow.spec.ts:10:5',
        },
      ],
    });

    reporter.onTestEnd(NO_TEST_CASE, result);

    expect(result.errors[0].stack).toMatch(/^Timed out in step:/);
    expect(result.errors[0].stack).toContain('Flow.spec.ts:10:5');
  });

  test('pushes a new error when the timed-out result has none', () => {
    const reporter = new TimeoutDiagnosticsReporter();
    const result = makeResult({
      steps: [makeStep({ title: 'inner step', duration: -1 })],
      errors: [],
    });

    reporter.onTestEnd(NO_TEST_CASE, result);

    expect(result.errors).toHaveLength(1);
    expect(result.errors[0].message).toMatch(/^Timed out in step:/);
  });

  test('is idempotent when onTestEnd runs more than once', () => {
    const reporter = new TimeoutDiagnosticsReporter();
    const result = makeResult({
      steps: [makeStep({ title: 'inner step', duration: -1 })],
      errors: [{ message: 'Test timeout of 2000ms exceeded.' }],
    });

    reporter.onTestEnd(NO_TEST_CASE, result);
    reporter.onTestEnd(NO_TEST_CASE, result);

    const prefixMatches = (
      result.errors[0].message?.match(/Timed out in step:/g) ?? []
    ).length;

    expect(prefixMatches).toBe(1);
    expect(result.errors[0].message).toContain(
      'Test timeout of 2000ms exceeded.'
    );
  });

  test('leaves non-timed-out results untouched', () => {
    const reporter = new TimeoutDiagnosticsReporter();
    const original = 'Test passed';
    const result = makeResult({
      status: 'passed',
      steps: [makeStep({ title: 'inner step', duration: -1 })],
      errors: [{ message: original }],
    });

    reporter.onTestEnd(NO_TEST_CASE, result);

    expect(result.errors[0].message).toBe(original);
  });

  test('does nothing when a timed-out result has no diagnosable step', () => {
    const reporter = new TimeoutDiagnosticsReporter();
    const original = 'Test timeout of 2000ms exceeded.';
    const result = makeResult({
      steps: [makeStep({ title: 'completed', duration: 5 })],
      errors: [{ message: original }],
    });

    reporter.onTestEnd(NO_TEST_CASE, result);

    expect(result.errors[0].message).toBe(original);
  });

  test('prefixes result.error too when it differs from errors[0]', () => {
    const reporter = new TimeoutDiagnosticsReporter();
    const firstError: TestError = {
      message: 'Test timeout of 2000ms exceeded.',
    };
    const aliasError: TestError = {
      message: 'Test timeout of 2000ms exceeded.',
    };
    const result = makeResult({
      steps: [makeStep({ title: 'inner step', duration: -1 })],
      errors: [firstError],
      error: aliasError,
    });

    reporter.onTestEnd(NO_TEST_CASE, result);

    expect(firstError.message).toMatch(/^Timed out in step:/);
    expect(aliasError.message).toMatch(/^Timed out in step:/);
  });

  test('does not double-prefix when result.error is the same object as errors[0]', () => {
    const reporter = new TimeoutDiagnosticsReporter();
    const shared: TestError = {
      message: 'Test timeout of 2000ms exceeded.',
    };
    const result = makeResult({
      steps: [makeStep({ title: 'inner step', duration: -1 })],
      errors: [shared],
      error: shared,
    });

    reporter.onTestEnd(NO_TEST_CASE, result);

    const prefixMatches = (shared.message?.match(/Timed out in step:/g) ?? [])
      .length;

    expect(prefixMatches).toBe(1);
  });
});
