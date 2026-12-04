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
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  makeBasicTestSuite,
  makeLogicalTestSuite,
  makeTestCase,
  serveDataQualityReport,
  serveTestSuites,
} from '../../fixtures/dataQuality';
import { named } from '../../fixtures/entities';
import { makeTable } from '../../fixtures/table';
import { networkIdle } from '../../network';
import { renderApp } from '../../renderWithApp';
import { scaled } from '../../timeouts';

const withTests = makeBasicTestSuite(makeTable(), {
  tests: [{ id: makeTestCase(1).id ?? '', type: 'testCase' }],
});
const emptyTable = makeTable({
  ...named('table', 2, 'sample_data.ecommerce_db.shopify'),
});
const empty = makeBasicTestSuite(emptyTable, {
  id: named('suite', 2).id,
});
const bundles = [1, 2].map((i) => makeLogicalTestSuite(i, [makeTestCase(i)]));

beforeEach(() => {
  serveDataQualityReport();
});

describe('Data Quality test suites list', () => {
  test(
    'Table Suites lists table suites with tests; Bundle Suites lists bundles',
    async () => {
      const calls = serveTestSuites([withTests, empty, ...bundles]);
      await renderApp('/data-quality/test-suites');

      await expect
        .element(page.getByText(withTests.basicEntityReference?.name ?? ''), {
          timeout: scaled(60_000),
        })
        .toBeVisible();

      await networkIdle();

      expect(calls.at(-1)?.searchParams.get('testSuiteType')).toBe('basic');
      expect(page.getByText(emptyTable.name).query()).toBeNull();

      await userEvent.click(page.getByTestId('bundle-suite-radio-btn'));

      await expect
        .element(page.getByText(bundles[0].displayName ?? ''))
        .toBeVisible();

      await networkIdle();

      expect(calls.at(-1)?.searchParams.get('testSuiteType')).toBe('logical');
      expect(
        page.getByText(withTests.basicEntityReference?.name ?? '').query()
      ).toBeNull();
    },
    scaled(90_000)
  );
});
