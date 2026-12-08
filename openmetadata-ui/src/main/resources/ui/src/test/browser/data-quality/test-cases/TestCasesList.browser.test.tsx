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
 * The Data Quality test cases list (`/data-quality/test-cases`) served by the
 * shared Data Quality fixtures. It pages the search-backed list by offset.
 */
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { ResourceEntity } from '../../../../enums/permissions.enum';
import { Operation } from '../../../../generated/entity/policies/policy';
import { TestCaseStatus } from '../../../../generated/tests/testCase';
import { queryClient } from '../../../../queryClient';
import {
  makeTestCase,
  serveDataQualityReport,
  serveTestCasePage,
  serveTestCases,
  TEST_CASE_VIEWER,
} from '../../fixtures/dataQuality';
import { many, named } from '../../fixtures/entities';
import { serveSearch } from '../../fixtures/paging';
import { ADMIN, Persona, servePersona } from '../../fixtures/personas';
import { networkIdle } from '../../network';
import { currentUrl, renderAiApp, renderApp } from '../../renderWithApp';
import { scaled } from '../../timeouts';

const TOTAL = 25;
const PAGE_SIZE = 15;

// Every fifth test case failed its last run.
const testCases = many(TOTAL, (i) =>
  makeTestCase(i, {
    status: i % 5 === 0 ? TestCaseStatus.Failed : TestCaseStatus.Success,
  })
);

// Can read every test case (Export) but edit none (no Import). The
// /data-quality routes are guarded by test suite view, so it needs that too.
const TEST_CASE_READER: Persona = {
  ...TEST_CASE_VIEWER,
  user: {
    ...TEST_CASE_VIEWER.user,
    name: 'pw_test_case_reader',
    displayName: 'PW test_case_reader',
    fullyQualifiedName: 'pw_test_case_reader',
    email: 'pw_test_case_reader@open-metadata.org',
  },
  allowedOn: {
    ...TEST_CASE_VIEWER.allowedOn,
    [ResourceEntity.TEST_CASE]: [Operation.ViewAll],
    [ResourceEntity.TEST_SUITE]: [Operation.ViewBasic],
  },
};

const row = (i: number) =>
  page.getByText(named('test_case', i).displayName, { exact: true });

const openList = async (url: string, persona: Persona = ADMIN) => {
  queryClient.clear();
  servePersona(persona);
  const calls = serveTestCases(testCases, persona);
  await renderApp(url, persona.user);
  await networkIdle();

  return calls;
};

beforeEach(() => {
  serveDataQualityReport();
  // The table and tag filter pickers load their first options on mount.
  serveSearch('table', []);
  serveSearch('tag', []);
});

describe('Data Quality test cases list', () => {
  test(
    'pages the list by offset',
    async () => {
      const calls = await openList('/data-quality/test-cases');

      await expect.element(row(1), { timeout: scaled(60_000) }).toBeVisible();

      expect(calls).toHaveLength(1);
      expect(calls[0].searchParams.get('offset')).toBe('0');
      expect(calls[0].searchParams.get('limit')).toBe(String(PAGE_SIZE));
      expect(calls[0].searchParams.get('includeAllTests')).toBe('true');
      expect(row(PAGE_SIZE + 1).query()).toBeNull();

      calls.length = 0;
      await userEvent.click(page.getByTestId('next'));

      await expect.element(row(PAGE_SIZE + 1)).toBeVisible();

      await networkIdle();

      expect(calls.map((call) => call.searchParams.get('offset'))).toEqual([
        String(PAGE_SIZE),
      ]);
      expect(row(1).query()).toBeNull();
    },
    scaled(90_000)
  );

  test(
    'a status in the URL filters the request and the rows',
    async () => {
      const calls = await openList(
        `/data-quality/test-cases?testCaseStatus=${TestCaseStatus.Failed}`
      );

      // Test case 5 is on the unfiltered first page too, so wait for a
      // passing row to be absent rather than reading the DOM once.
      await expect.element(row(5), { timeout: scaled(60_000) }).toBeVisible();
      await expect.element(row(1)).not.toBeInTheDocument();

      await networkIdle();

      expect(calls.length).toBeGreaterThan(0);
      expect(
        calls.map((call) => call.searchParams.get('testCaseStatus'))
      ).toEqual(calls.map(() => TestCaseStatus.Failed));
    },
    scaled(90_000)
  );

  test.each([
    { persona: ADMIN, canImport: true },
    { persona: TEST_CASE_READER, canImport: false },
  ])(
    'Import shows only for a user who can edit every test case ($persona.user.name)',
    async ({ persona, canImport }) => {
      await openList('/data-quality/test-cases', persona);

      await expect.element(row(1), { timeout: scaled(60_000) }).toBeVisible();

      await userEvent.click(page.getByTestId('manage-button'));

      // Export shows for both, so the menu is open before Import is checked.
      await expect.element(page.getByTestId('export-button')).toBeVisible();

      expect(Boolean(page.getByTestId('import-button').query())).toBe(
        canImport
      );
    },
    scaled(90_000)
  );
});

describe('Data Quality test cases list in AI mode', () => {
  test(
    'search sends the term, and a result opens the AI test case page',
    async () => {
      const target = testCases[11];
      servePersona(ADMIN);
      const calls = serveTestCases(testCases);
      serveTestCasePage(target);
      await renderAiApp('/observability/data-quality/test-cases');

      await expect.element(row(1), { timeout: scaled(60_000) }).toBeVisible();

      await userEvent.fill(page.getByTestId('searchbar'), target.name);

      await expect
        .poll(() => calls.at(-1)?.searchParams.get('q') ?? '')
        .toContain(target.name);
      // Row 1 is on the page until the search answers.
      await expect.element(row(1)).not.toBeInTheDocument();

      const link = page.getByTestId(target.name).getByRole('link');

      expect(link.element().getAttribute('href')).toBe(
        `/observability/test-case/${target.fullyQualifiedName}/test-case-results`
      );

      await userEvent.click(link);

      await expect
        .element(page.getByTestId('test-case-detail-page'), {
          timeout: scaled(60_000),
        })
        .toBeVisible();

      expect(currentUrl()).toBe(
        `/observability/test-case/${target.fullyQualifiedName}/test-case-results`
      );
    },
    scaled(90_000)
  );
});
