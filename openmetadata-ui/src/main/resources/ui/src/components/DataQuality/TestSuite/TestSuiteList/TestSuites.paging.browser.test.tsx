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
 * Regression for the paging-keys-treated-as-filters bug on the Test Suites
 * list. `usePaging` writes `currentPage`/`pageSize` into the same query
 * string the page parses its filters from, so a bookmarked/shared paginated
 * URL must not flip the empty state to the filtered placeholder or hide the
 * bundle-suite creation CTA.
 */
import { describe, expect, test } from 'vitest';
import { page } from 'vitest/browser';
import {
  serveDataQualityReport,
  serveTestSuites,
} from '../../../../test/browser/fixtures/dataQuality';
import { serveSearch } from '../../../../test/browser/fixtures/search';
import { renderApp } from '../../../../test/browser/renderWithApp';
import { scaled } from '../../../../test/browser/timeouts';

describe('Test Suites paging vs filters empty state', () => {
  test(
    'shows the no-data (not filtered) empty state on a paging-only URL',
    async () => {
      serveTestSuites([]);
      serveDataQualityReport();
      serveSearch({});

      await renderApp(
        '/data-quality/test-suites/table-suites?currentPage=2&pageSize=15'
      );

      await expect
        .element(page.getByText('No table suites yet'), {
          timeout: scaled(60_000),
        })
        .toBeVisible();
      expect(page.getByText('No matching suites').query()).toBeNull();
    },
    scaled(90_000)
  );

  test(
    'keeps the New Bundle Suite CTA on a paging-only bundle-suites URL',
    async () => {
      serveTestSuites([]);
      serveDataQualityReport();
      serveSearch({});

      await renderApp(
        '/data-quality/test-suites/bundle-suites?currentPage=2&pageSize=15'
      );

      // The core EmptyPlaceholder renders the action as a Button whose
      // accessible name is the localized "New Bundle Suite" label.
      await expect
        .element(page.getByRole('button', { name: 'New Bundle Suite' }), {
          timeout: scaled(60_000),
        })
        .toBeVisible();
      expect(page.getByText('No matching suites').query()).toBeNull();
    },
    scaled(90_000)
  );

  test(
    'shows the filtered empty state when a real filter is set with paging params',
    async () => {
      serveTestSuites([]);
      serveDataQualityReport();
      serveSearch({});

      await renderApp(
        '/data-quality/test-suites/table-suites?searchValue=nomatch&currentPage=2&pageSize=15'
      );

      await expect
        .element(page.getByText('No matching suites'), {
          timeout: scaled(60_000),
        })
        .toBeVisible();
      expect(page.getByText('No table suites yet').query()).toBeNull();
    },
    scaled(90_000)
  );
});
