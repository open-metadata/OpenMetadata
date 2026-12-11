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
 * Writes the browser-test report for the job summary: what ran and why, and the results with
 * each failed test's error.
 *
 *   node scripts/browser-tests-report.mjs --selection selection.json \
 *     --junit src/test/browser/junit.xml >> "$GITHUB_STEP_SUMMARY"
 */
import { existsSync, readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

const unescape = (text) =>
  text
    .replace(/&lt;/g, '<')
    .replace(/&gt;/g, '>')
    .replace(/&quot;/g, '"')
    .replace(/&apos;/g, "'")
    .replace(/&amp;/g, '&');

const ANSI = new RegExp(String.fromCharCode(27) + '\\[[0-9;]*m', 'g');

/** The first lines of a failure, without colour codes. */
const firstLines = (text, max = 20) => {
  const lines = unescape(text).replace(ANSI, '').trim().split('\n');

  return lines.length > max
    ? [...lines.slice(0, max), `… ${lines.length - max} more lines`].join('\n')
    : lines.join('\n');
};

/** Totals, and each failed test with its file and error, from a JUnit report. */
export const junitResults = (xml) => {
  const count = (name) =>
    [...xml.matchAll(new RegExp(`<testsuite [^>]*\\b${name}="(\\d+)"`, 'g'))]
      .map((m) => Number(m[1]))
      .reduce((sum, n) => sum + n, 0);
  const failed = [
    ...xml.matchAll(/<testcase ([^>]*?)(?:\/>|>([\s\S]*?)<\/testcase>)/g),
  ].flatMap(([, attrs, body = '']) => {
    const failure = body.match(
      /<(failure|error)([^>]*?)(?:\/>|>([\s\S]*?)<\/\1>)/
    );
    if (!failure) {
      return [];
    }
    const attr = (text, name) =>
      text.match(new RegExp(`\\b${name}="([^"]*)"`))?.[1] ?? '';
    const [, , failureAttrs, detail = ''] = failure;

    return [
      {
        file: unescape(attr(attrs, 'classname')),
        name: unescape(attr(attrs, 'name')),
        error: firstLines(
          detail.trim() ? detail : attr(failureAttrs, 'message')
        ),
      },
    ];
  });

  return {
    tests: count('tests'),
    failures: count('failures') + count('errors'),
    skipped: count('skipped'),
    failed,
  };
};

/** Text safe inside the summary's HTML. */
const html = (text) =>
  text.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');

export const renderComment = ({ selection, results }) => {
  const out = ['### UI browser tests', ''];
  const ran =
    selection.mode === 'all'
      ? `all test files (${selection.reason})`
      : selection.reason;
  out.push(`**Ran:** ${ran}`, '');

  if (results) {
    const passed = results.tests - results.failures - results.skipped;
    out.push(
      results.failures
        ? `**Result:** ❌ ${results.failures} failed · ${passed} passed · ${results.skipped} skipped`
        : `**Result:** ✅ ${passed} passed · ${results.skipped} skipped`,
      ''
    );
    if (results.failed.length) {
      out.push('#### Failed tests', '');
      for (const { file, name, error } of results.failed.slice(0, 30)) {
        out.push(
          `<details open><summary><b>${html(
            file.split('/').pop()
          )}</b> › ${html(name)}</summary>`,
          '',
          `\`${file}\``,
          '',
          '```',
          error,
          '```',
          '',
          '</details>',
          ''
        );
      }
      if (results.failed.length > 30) {
        out.push(`…and ${results.failed.length - 30} more failed tests.`, '');
      }
    }
  }

  return out.join('\n');
};

const main = () => {
  const args = process.argv.slice(2);
  const option = (name) =>
    args.includes(name) ? args[args.indexOf(name) + 1] : undefined;
  const read = (file, fallback) =>
    file && existsSync(file) ? readFileSync(file, 'utf8') : fallback;

  const selection = JSON.parse(
    read(option('--selection'), '{"mode":"all","reason":"full run"}')
  );
  const xml = read(option('--junit'));

  process.stdout.write(
    renderComment({
      selection,
      results: xml ? junitResults(xml) : undefined,
    })
  );
};

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  main();
}
