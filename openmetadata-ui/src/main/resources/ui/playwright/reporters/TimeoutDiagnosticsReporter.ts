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

import type {
  Reporter,
  TestCase,
  TestError,
  TestResult,
  TestStep,
} from '@playwright/test/reporter';

/**
 * Put the failing step back into a timed-out test's error message.
 *
 * A test that exhausts its timeout reports exactly one error —
 * `Test timeout of 60000ms exceeded.` — with no file, line, locator or call log,
 * and the `json` reporter serialises a timed-out result with `steps: []`. That is
 * the artifact the merge-queue tooling reads, so the majority of merge-queue
 * flakes arrive undiagnosable: the only way to find out what actually hung is to
 * download the multi-megabyte blob artifact and parse `report.jsonl` by hand.
 * Nobody does that, which is why flakes get retried rather than fixed.
 *
 * The information exists in-process on `TestResult.steps`; it is only lost at the
 * reporter boundary. This reporter finds the innermost step that was still in
 * flight when the clock ran out and prepends its title, source location and
 * Playwright call log to the result's error.
 *
 * Ordering matters: Playwright hands the same `TestResult` object to each
 * reporter in the order they are configured, so this must be listed **before**
 * `json`/`blob`/`html` for them to serialise the enriched message.
 */
class TimeoutDiagnosticsReporter implements Reporter {
  onTestEnd(_test: TestCase, result: TestResult): void {
    if (result.status !== 'timedOut') {
      return;
    }

    const diagnosis = describeFailingStep(result.steps);

    if (!diagnosis) {
      return;
    }

    const prefix = `${diagnosis}\n\n`;
    const [first] = result.errors;

    if (first) {
      applyPrefix(first, prefix);
    } else {
      result.errors.push({ message: prefix.trim() });
    }

    if (result.error && result.error !== first) {
      applyPrefix(result.error, prefix);
    }
  }
}

const applyPrefix = (error: TestError, prefix: string): void => {
  if (error.message?.startsWith(TIMEOUT_DIAGNOSIS_MARKER)) {
    return;
  }

  error.message = `${prefix}${error.message ?? ''}`;

  if (error.stack) {
    error.stack = `${prefix}${error.stack}`;
  }
};

const TIMEOUT_DIAGNOSIS_MARKER = 'Timed out in step:';

/**
 * Find the step that best explains where a timed-out test actually stopped.
 *
 * On a Playwright timeout the runner rejects the timeout promise and abandons
 * the in-flight `test.step` body — its `complete()` is never called, so the step
 * arrives at the reporter with `duration === -1` (Playwright's "stepEnd never
 * arrived" sentinel) and **no `error`**. The timeout error is attached only to
 * `result.errors`, never to any step. Every step still on the stack is left
 * unfinished: from `test.step(...)` down to the individual `locator.click` that
 * never resolved, each carries `duration === -1`.
 *
 * So a step is a candidate when it is unfinished (`duration === -1`) **or**
 * carries an `error` (a stale failure inside an earlier step, e.g. a soft
 * assert). An unfinished step is the real hang point and always wins over an
 * errored one, regardless of depth — otherwise an earlier soft-assert failure
 * would be misreported as the hang. Among the same kind, the innermost step
 * wins; duration breaks ties between errored siblings, since the one that
 * consumed the clock is the one that hung (all unfinished steps share
 * `duration === -1`, so the tie-break is inert for them).
 */
export const findFailingStep = (steps: TestStep[]): TestStep | undefined => {
  let best: { step: TestStep; depth: number } | undefined;

  const beats = (step: TestStep, depth: number): boolean => {
    if (!best) {
      return true;
    }

    const stepUnfinished = step.duration === -1;
    const bestUnfinished = best.step.duration === -1;

    if (stepUnfinished !== bestUnfinished) {
      // An unfinished (in-flight at timeout) step is the real hang point and
      // wins over any stale errored step, regardless of depth.
      return stepUnfinished;
    }

    if (depth !== best.depth) {
      return depth > best.depth;
    }

    return step.duration > best.step.duration;
  };

  const visit = (candidates: TestStep[], depth: number): void => {
    for (const step of candidates) {
      if (step.duration === -1 || step.error) {
        if (beats(step, depth)) {
          best = { step, depth };
        }
      }
      visit(step.steps ?? [], depth + 1);
    }
  };

  visit(steps, 0);

  return best?.step;
};

export const describeFailingStep = (steps: TestStep[]): string | undefined => {
  const step = findFailingStep(steps);

  if (!step) {
    return undefined;
  }

  const lines = [
    `${TIMEOUT_DIAGNOSIS_MARKER} ${step.title} (${step.duration}ms, category "${step.category}")`,
  ];

  if (step.location) {
    lines.push(
      `  at ${step.location.file}:${step.location.line}:${step.location.column}`
    );
  }

  const callLog = extractCallLog(step.error?.message);

  if (callLog) {
    lines.push(callLog);
  }

  return lines.join('\n');
};

/**
 * Keep Playwright's own call log ("waiting for …", "element was detached from
 * the DOM") and drop the `Test timeout of Nms exceeded` line the outer error
 * already carries.
 */
const extractCallLog = (message?: string): string | undefined => {
  if (!message) {
    return undefined;
  }

  const kept = message
    .split('\n')
    .filter(
      (line) =>
        !/^\s*(Error: )?.*Test timeout of \d+ms exceeded\.?\s*$/.test(line)
    )
    .filter((line) => line.trim().length > 0);

  return kept.length > 0 ? kept.join('\n') : undefined;
};

export default TimeoutDiagnosticsReporter;
