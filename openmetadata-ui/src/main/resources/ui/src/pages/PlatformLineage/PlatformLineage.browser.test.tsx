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
 * The platform Lineage page's entity search. Replaces the error-handling
 * search check of LineageControls.spec.ts.
 */
import { http, HttpResponse } from 'msw';
import { afterEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { searchPage } from '../../test/browser/fixtures/paging';
import { worker } from '../../test/browser/msw';
import { currentUrl, renderApp } from '../../test/browser/renderWithApp';
import { scaled } from '../../test/browser/timeouts';

const ONBOARDING_COOKIE = 'lineageMapsOnboardingSeen';
const NO_SUCH_FQN = 'invalid_fqn_does_not_exist_12345';

/** The Lineage page with nothing picked: an empty scene. */
const serveEmptyLineage = () => {
  const searches: URL[] = [];
  worker.use(
    http.get('/api/v1/lineage/scene', () =>
      HttpResponse.json({
        band: 'ASSET',
        lens: 'service',
        breadcrumb: [],
        nodes: [],
        edges: [],
      })
    ),
    http.get('/api/v1/search/query', ({ request }) => {
      const url = new URL(request.url);
      searches.push(url);

      return HttpResponse.json(searchPage([], url));
    })
  );

  return searches;
};

afterEach(() => {
  document.cookie = `${ONBOARDING_COOKIE}=; path=/; max-age=0`;
});

describe('Platform lineage search', () => {
  test(
    'a search that matches no entity says so and stays on the platform view',
    async () => {
      const searches = serveEmptyLineage();
      // The user has already dismissed the lineage map's onboarding dialog.
      document.cookie = `${ONBOARDING_COOKIE}=true; path=/`;

      await renderApp('/lineage');

      const search = page
        .getByTestId('search-entity-select')
        .getByRole('combobox');

      await expect.element(search, { timeout: scaled(60_000) }).toBeVisible();

      await userEvent.fill(search, NO_SUCH_FQN);

      await expect
        .poll(() => searches.map((url) => url.searchParams.get('q')))
        .toContainEqual(expect.stringContaining(NO_SUCH_FQN));
      // react-aria draws a list's empty state as its one option.
      await expect
        .element(page.getByRole('option'))
        .toHaveTextContent('No data found');
      expect(currentUrl()).toBe('/lineage');
    },
    scaled(90_000)
  );
});
