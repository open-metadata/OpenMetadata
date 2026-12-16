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
 * Natural-language search in the AI-mode search modal, in a real browser:
 * jsdom keeps the caret at the end of a programmatically set value and lets
 * focus stay put, so it cannot show where typing after a suggestion lands.
 * Real modal and panel; only the network is mocked.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { worker } from '../../../../test/browser/msw';
import { renderApp } from '../../../../test/browser/renderWithApp';
import { scaled, suiteTimeout } from '../../../../test/browser/timeouts';
import GlobalSearchModal from './GlobalSearchModal';
import { useGlobalSearchStore } from './useGlobalSearchStore';

describe('AI-mode natural-language search', suiteTimeout(90_000), () => {
  test('a picked suggestion can be refined and searches nothing while typed', async () => {
    const searches: string[] = [];
    worker.use(
      http.get('/api/v1/system/search/nlq', () => HttpResponse.json(true)),
      http.get('/api/v1/search/*', ({ request }) => {
        searches.push(request.url);

        return HttpResponse.json({ hits: { total: { value: 0 }, hits: [] } });
      })
    );
    await renderApp('/', undefined, { router: <GlobalSearchModal /> });
    useGlobalSearchStore.getState().openSearch('all');
    const toggle = page.getByTestId('global-search-nlp-toggle');

    await expect.element(toggle, { timeout: scaled(60_000) }).toBeVisible();

    await userEvent.click(toggle);
    await userEvent.click(page.getByText('Tables owned by marketing'));
    await userEvent.keyboard(' and finance');

    await expect
      .element(page.getByTestId('global-search-input'))
      .toHaveValue('Tables owned by marketing and finance');
    await expect
      .element(page.getByTestId('global-search-tab-all'))
      .not.toBeInTheDocument();
    expect(searches).toEqual([]);
  });
});
