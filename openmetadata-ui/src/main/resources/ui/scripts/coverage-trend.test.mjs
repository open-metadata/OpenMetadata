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
import assert from 'node:assert/strict';
import { test } from 'node:test';
import {
  coverageTrend,
  renderSlack,
  renderSummary,
} from './coverage-trend.mjs';

const file = (root, path, lines) => ({
  [`${root}/resources/ui/${path}`]: {
    path: `${root}/resources/ui/${path}`,
    statementMap: Object.fromEntries(
      Object.keys(lines).map((line, i) => [
        i,
        { start: { line: Number(line) } },
      ])
    ),
    s: Object.fromEntries(Object.values(lines).map((hits, i) => [i, hits])),
  },
});

// Jest runs lines 1-2 of a.ts; the browser runs line 3, on another runner path.
const jest = {
  ...file('/w1', 'src/a.ts', { 1: 2, 2: 1, 3: 0, 4: 0 }),
  ...file('/w1', 'src/b.ts', { 1: 0 }),
};
const browser = file('/w2', 'src/a.ts', { 1: 0, 3: 5, 4: 0 });

test('combined coverage is the union of lines executed by either layer', () => {
  const { lines } = coverageTrend({ jest, browser });

  assert.deepEqual(lines.jest, { covered: 2, total: 5, pct: 40 });
  assert.deepEqual(lines.browser, { covered: 1, total: 3, pct: 33.33 });
  assert.deepEqual(lines.combined, { covered: 3, total: 5, pct: 60 });
});

test('without browser coverage only Jest and combined are reported', () => {
  const trend = coverageTrend({ jest });

  assert.deepEqual(Object.keys(trend.lines), ['jest', 'combined']);
  assert.match(renderSummary(trend), /No browser coverage/);
});

test('summary and Slack show the change against the previous figure', () => {
  const trend = coverageTrend({ jest, browser });
  const previous = {
    date: '2026-11-26',
    sha: 'abcdef0123',
    lines: { jest: { pct: 42.5 }, combined: { pct: 60 } },
  };

  assert.match(
    renderSummary(trend, previous),
    /\| Jest \| 2 \/ 5 \| 40% \(-2.5 pp\) \|/
  );
  assert.match(
    renderSummary(trend, previous),
    /\| Browser \| 1 \/ 3 \| 33.33% \|/
  );
  assert.match(renderSlack(trend, previous), /Combined: 60% \(\+0 pp\)/);
  assert.match(
    renderSummary({ ...trend, browserSource: '2026-12-02 (run x)' }),
    /Browser coverage from the full run of 2026-12-02 \(run x\)/
  );
  assert.match(renderSlack(trend), /No figure from a week ago/);
});

test('a layer that wrote no coverage is left out and the summary says so', () => {
  const trend = coverageTrend({ browser });

  assert.deepEqual(Object.keys(trend.lines), ['browser', 'combined']);
  assert.deepEqual(trend.lines.combined, { covered: 1, total: 3, pct: 33.33 });
  assert.match(renderSummary(trend), /Jest wrote no coverage report/);
  assert.match(renderSlack(trend), /Jest wrote no coverage report/);
});
