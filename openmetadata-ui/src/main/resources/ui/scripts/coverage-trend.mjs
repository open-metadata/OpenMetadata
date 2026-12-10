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
 * UI line coverage on main per layer (Jest, browser) and combined, for the
 * daily trend that replaced the SonarCloud UI analysis.
 *
 * Combined is the union of executed lines, not a sum: Jest (babel) and
 * vitest (istanbul over vite) instrument differently, so their statement
 * maps differ, but a line either ran in some layer or did not.
 *
 *   node scripts/coverage-trend.mjs --jest <coverage-final.json> \
 *     [--browser <coverage-final.json>] [--previous <trend.json>] \
 *     --out trend.json [--slack slack.txt] >> "$GITHUB_STEP_SUMMARY"
 */
import { existsSync, readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

/** Per file, each line's execution count (its statements' highest). */
export const lineHits = (coverage) =>
  new Map(
    Object.values(coverage).map(({ path, statementMap, s }) => {
      const lines = new Map();
      for (const [id, { start }] of Object.entries(statementMap)) {
        lines.set(start.line, Math.max(lines.get(start.line) ?? 0, s[id]));
      }

      return [path.replace(/.*\/resources\/ui\//, ''), lines];
    })
  );

const totals = (layers) => {
  const lines = new Map();
  for (const hits of layers) {
    for (const [file, fileHits] of hits) {
      const merged = lines.get(file) ?? new Map();
      for (const [line, count] of fileHits) {
        merged.set(line, (merged.get(line) ?? 0) + count);
      }
      lines.set(file, merged);
    }
  }
  let total = 0;
  let covered = 0;
  for (const fileHits of lines.values()) {
    total += fileHits.size;
    covered += [...fileHits.values()].filter((count) => count > 0).length;
  }

  return {
    covered,
    total,
    pct: total ? Math.round((covered / total) * 10000) / 100 : 0,
  };
};

/**
 * Line totals for each layer that wrote coverage, and their union. A layer
 * whose run died before writing a report is left out, not counted as zero.
 */
export const coverageTrend = ({ jest, browser }) => {
  const layers = Object.fromEntries(
    Object.entries({ jest, browser })
      .filter(([, coverage]) => coverage)
      .map(([name, coverage]) => [name, lineHits(coverage)])
  );

  return {
    lines: {
      ...Object.fromEntries(
        Object.entries(layers).map(([name, hits]) => [name, totals([hits])])
      ),
      combined: totals(Object.values(layers)),
    },
  };
};

const delta = (now, before) => {
  if (before === undefined) {
    return '';
  }
  const diff = Math.round((now - before) * 100) / 100;

  return ` (${diff >= 0 ? '+' : ''}${diff} pp)`;
};

const LABELS = { jest: 'Jest', browser: 'Browser', combined: 'Combined' };

const NO_JEST =
  'Jest wrote no coverage report, so Combined covers the browser layer only.';

export const renderSummary = (trend, previous) =>
  [
    '### UI line coverage on main',
    '',
    previous
      ? `Change since ${previous.date} (\`${previous.sha?.slice(0, 7)}\`).`
      : '',
    '',
    '| Layer | Covered / lines | % |',
    '|---|---|---|',
    ...Object.entries(trend.lines).map(
      ([layer, { covered, total, pct }]) =>
        `| ${LABELS[layer]} | ${covered} / ${total} | ${pct}%${delta(
          pct,
          previous?.lines[layer]?.pct
        )} |`
    ),
    trend.lines.browser
      ? `\nBrowser coverage from the full run of ${
          trend.browserSource ?? 'an unknown date'
        }.`
      : '\n_No browser coverage from a full run on main was available._',
    trend.lines.jest ? '' : `\n_${NO_JEST}_`,
    '',
  ].join('\n');

export const renderSlack = (trend, previous, runUrl) =>
  [
    '*Weekly UI coverage on main* (lines)',
    ...Object.entries(trend.lines).map(
      ([layer, { pct }]) =>
        `• ${LABELS[layer]}: ${pct}%${delta(pct, previous?.lines[layer]?.pct)}`
    ),
    previous
      ? `Compared with ${previous.date}.`
      : 'No figure from a week ago to compare with.',
    trend.lines.jest ? '' : NO_JEST,
    runUrl,
  ]
    .filter(Boolean)
    .join('\n');

const main = () => {
  const args = process.argv.slice(2);
  const option = (name) =>
    args.includes(name) ? args[args.indexOf(name) + 1] : undefined;
  const json = (file) =>
    file && existsSync(file)
      ? JSON.parse(readFileSync(file, 'utf8'))
      : undefined;

  const trend = {
    date: new Date().toISOString().slice(0, 10),
    sha: process.env.GITHUB_SHA,
    browserSource: process.env.BROWSER_SOURCE,
    ...coverageTrend({
      jest: json(option('--jest')),
      browser: json(option('--browser')),
    }),
  };
  const previous = json(option('--previous'));
  writeFileSync(option('--out'), JSON.stringify(trend, null, 2));
  if (option('--slack')) {
    writeFileSync(
      option('--slack'),
      renderSlack(trend, previous, process.env.RUN_URL)
    );
  }
  process.stdout.write(renderSummary(trend, previous));
};

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  main();
}
