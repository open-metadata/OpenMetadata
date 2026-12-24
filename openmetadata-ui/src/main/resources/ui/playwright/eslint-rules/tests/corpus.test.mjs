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

import assert from 'node:assert';
import fs from 'node:fs';
import path from 'node:path';
import test from 'node:test';

const SUPPRESSIONS = path.join(
  import.meta.dirname,
  '../../../eslint-suppressions.json'
);

test('the suppressions baseline matches its recorded state exactly', () => {
  const suppressions = JSON.parse(fs.readFileSync(SUPPRESSIONS, 'utf8'));

  const actual = {};
  // Only playwright/ entries carry suppressions; src/ is not suppressed.
  const playwrightFiles = Object.entries(suppressions)
    .filter(([path]) => path.startsWith('playwright/'))
    .map(([, file]) => file);
  for (const file of playwrightFiles) {
    for (const [ruleId, entry] of Object.entries(file)) {
      actual[ruleId] = (actual[ruleId] ?? 0) + entry.count;
    }
  }

  // Exact equality, not a ceiling: a `total <= CEILING` bound accumulates
  // headroom as burn-down PRs land, and that slack absorbs new suppressions
  // with CI green. Lower a number when you fix violations and commit the
  // pruned eslint-suppressions.json with it; raising one is almost always
  // wrong. Either direction is an explicit edit a reviewer sees.
  //
  // Known gap: counts are per file+rule, so swapping one violation for another
  // of the same rule in the same file stays invisible here.
  const EXPECTED = {
    // Deleting the Governance tests migrated to browser tests that change nothing
    // removes the Domains.spec.ts whitespace check's disable, 1 more.
    'om-playwright/justified-rule-disable': 2,
    // The merged fixes target named elements in replyAnnouncement,
    // DomainFilterQueryFilter, ActivityFeed, and SearchExport; the core
    // Popover/Dropdown migration also removed a positional locator.
    // Removing the S3 sample-data storage tests and scoping
    // ChangeSummaryBadge's button lookup remove three more positional locators,
    // the profile-menu helper no longer hovers the first avatar, the Glossary
    // language switch targets the core language selector by test id, and the
    // core assignee/schema-field selectors in the task and incident specs
    // remove three more. Scoping the Policies rule description to its rule
    // card removes one more, and scoping the Context Center draft editor to
    // `.om-block-editor` instead of `.ProseMirror...first()` removes four. The
    // landing page's FeedWidget, Data Assets and My Tasks suites went with the
    // widgets they drove, taking six more with them, and the Data Contract
    // core-components migration removes three more. The Classic Observability
    // migration's core-component selectors in the Data Quality, Profiler and
    // Profiler Configuration specs remove five more. The antd Form / Select /
    // Input migration (standalone controls, settings forms) removes five more.
    // Targeting the core TreeSelect popovers and team picker by test id in the
    // UserDetails and team-editor specs removes more, pinning
    // customize-navigation switches to their tree rows removes four more, the
    // Data Marketplace announcements carousel spec dropped its `.first()` item
    // lookup, picking the bulk-import entity type by its option role removes
    // one more, editor-scoped bulk tag selection removes another
    // positional fallback, scoping the Topic nested copy-link button to its
    // row removes two more, deleting the unused task-count helper removes
    // two more, moving the IngestionBot spec's checks to
    // DomainIsolationIT removes one more, and deleting the unused antd
    // reply-announcement helper removes two more. Moving Ontology Studio to
    // Collate drops the navigation spec's Studio sidebar check, one more.
    // The incident spec targets the resolution editor by its accessible name.
    // Deleting the Pagination and DataProductDomainMigration tests migrated to
    // browser tests and Java ITs removes ten more. Picking the test type
    // through selectTestType in the DataContracts, AddTestCaseNewFlow,
    // Dimensionality, TableLevelTests and TestSuiteMultiPipeline specs removes
    // five more. The task workflow helper targets the transition comment by
    // its accessible name, one more. Deleting the tests migrated to Java ITs only
    // migrated to browser tests and Java ITs removes 1 more.
    // Deleting the migrated Search, Explore, Permissions and SSO tests removes
    // 6 more.
    // Deleting the Glossary, Domain and Data Product tests migrated to browser tests and Java ITs (Waves 1, 1b, 2a, 2b) removes 39 more.
    // Deleting the Persona and Workflow tests migrated to browser tests and Java ITs (Wave 2e) removes 18 more.
    // Deleting the Task, Activity Feed and Announcement tests migrated to browser tests and Java ITs (Wave 2d) removes 24 more.
    // Deleting the Tag, Classification, Data Contract, Policy and Custom Property tests migrated to browser tests and Java ITs (Wave 2c) removes 11 more.
    // Deleting the Platform UI activity, lineage and settings tests migrated to browser tests and Java ITs removes 25 more.
    // Deleting the Platform UI entity, column, logs and editor tests migrated to browser tests and Java ITs (round 2) removes 16 more.
    // Bringing back the Policies write tests (ADR:2026-12-16-ui-write-flows-and-shipped-role-checks-stay-in-playwright) restores its 8.
    // The IncidentManager spec drives the shared task panel by test id, which removes 4 more.
    'om-playwright/no-positional-locator': 288,
    'om-playwright/require-assertion-per-test': 1,
    'playwright/no-skipped-test': 1,
    'playwright/no-wait-for-selector': 9,
  };

  assert.deepStrictEqual(
    actual,
    EXPECTED,
    'The suppressions baseline no longer matches the counts recorded in this ' +
      'test. If you fixed violations, run `yarn lint:playwright:suppressions` ' +
      'and lower the matching numbers here. If a count went up, a new ' +
      'violation was suppressed instead of fixed — fix it.'
  );
});

test('the playwright corpus stays TypeScript-only', () => {
  const ROOT = path.join(import.meta.dirname, '../..');
  // eslint-rules/ is the linter plugin itself — plain ESM .mjs, matching the
  // repo's other rule plugins; doc-generator/ is lint-ignored tooling. Neither
  // is a test, and neither is collected by Playwright.
  const EXEMPT = new Set([
    'eslint-rules',
    'doc-generator',
    'output',
    'test-data',
  ]);

  // An allowlist, not a list of banned extensions: Playwright's default
  // testMatch collects .js/.jsx/.mjs/.cjs/.mts/.cts as well as .ts/.tsx, while
  // the guardrail globs cover only .js/.jsx/.ts/.tsx. So .mjs/.cjs/.mts/.cts
  // would run unlinted, and .js/.jsx are linted but still do not belong here.
  // Naming what is permitted keeps any future module extension closed too.
  const MODULE_EXTENSION = /\.[cm]?[jt]sx?$/;
  const ALLOWED_EXTENSION = /\.tsx?$/;

  const offenders = [];
  const walk = (dir, relative) => {
    for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
      const rel = relative ? `${relative}/${entry.name}` : entry.name;

      if (entry.isDirectory()) {
        if (!EXEMPT.has(rel)) {
          walk(path.join(dir, entry.name), rel);
        }
      } else if (
        MODULE_EXTENSION.test(entry.name) &&
        !ALLOWED_EXTENSION.test(entry.name)
      ) {
        offenders.push(rel);
      }
    }
  };

  walk(ROOT, '');

  assert.deepStrictEqual(
    offenders,
    [],
    `Specs must be .ts/.tsx; found: ${offenders.join(', ')}. ` +
      'Playwright collects all of these. .mjs/.cjs/.mts/.cts fall outside the ' +
      'guardrail globs entirely and would run unlinted; .js/.jsx are linted but ' +
      'the corpus is TypeScript by convention. Convert them to .ts/.tsx.'
  );
});
