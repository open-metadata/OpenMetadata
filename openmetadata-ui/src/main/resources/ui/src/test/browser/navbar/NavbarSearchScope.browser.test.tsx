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
 * playwright/e2e/Flow/Navbar.spec.ts: the navbar's search scope picker sends
 * the typed term to the index of the asset type picked. Real search bar;
 * only the network is mocked.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { GlobalSearchBar } from '../../../components/GlobalSearchBar/GlobalSearchBar';
import { SearchIndex } from '../../../enums/search.enum';
import searchClassBase from '../../../utils/SearchClassBase';
import { serveSearch } from '../fixtures/search';
import { worker } from '../msw';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

// Every scope the picker offers; "All" (no value) searches every data asset.
const SCOPES = searchClassBase
  .getGlobalSearchOptions()
  .map(({ label, value }): [string, string] => [
    label,
    value || SearchIndex.DATA_ASSET,
  ]);

describe('The navbar search scope', suiteTimeout(90_000), () => {
  test.each(SCOPES)('%s searches the %s index', async (label, index) => {
    const queries = serveSearch({});
    // Natural-language search is off, as on a server without it configured.
    worker.use(
      http.get('/api/v1/system/search/nlq', () => HttpResponse.json(false))
    );
    await renderApp('/my-data', undefined, { router: <GlobalSearchBar /> });
    const scope = page.getByTestId('global-search-selector');

    await expect.element(scope, { timeout: scaled(60_000) }).toBeVisible();

    await userEvent.click(scope);
    await userEvent.click(
      page.getByTestId(`global-search-select-option-${label}`)
    );

    await expect.element(scope.getByRole('button')).toHaveTextContent(label);

    await userEvent.fill(page.getByTestId('searchBox'), 'dim');

    await expect
      .poll(() =>
        queries
          .filter((params) => params.get('q') === 'dim')
          .map((params) => params.get('index'))
      )
      .toContain(index);
  });
});
