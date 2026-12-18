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
 * AskCollateMyData.spec.ts (Collate): My Data in AI mode opens from the user
 * menu over the current page, shows each stat card with its number, lists
 * what the user owns, and closes back to the page underneath. Which assets
 * the user owns is the search server's concern.
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { DefaultAppMode } from '../../../generated/api/configuration/appConfiguration';
import { usePersonalSpaceStore } from '../../../hooks/usePersonalSpaceStore';
import { mountApp, serveShellChrome } from '../app-mode/appMode';
import { uid } from '../fixtures/entities';
import { makeTable } from '../fixtures/table';
import { ADMIN_USER } from '../fixtures/user';
import { serveLandingPage } from '../landing-page/landingPage';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { currentUrl } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

const TABLE = {
  ...makeTable({
    id: uid('a1da7a00', 1),
    name: 'pw_my_data_orders',
    displayName: 'PW My Data Orders',
    fullyQualifiedName: 'pw_my_data_service.db.schema.pw_my_data_orders',
  }),
  entityType: 'table',
};
const QUERY_COUNT = 7;
const OWNER_TERM = JSON.stringify({ term: { 'owners.id': ADMIN_USER.id } });
const OPEN_INCIDENTS = 2;

const STAT_CARDS = [
  { testId: 'stat-card-assets-owned', label: 'Assets Owned', value: '1' },
  { testId: 'stat-card-data-health', label: 'Data Health Score', value: '100' },
  {
    testId: 'stat-card-open-incidents',
    label: 'Open Incidents',
    value: String(OPEN_INCIDENTS),
  },
  { testId: 'stat-card-queries', label: 'Queries', value: String(QUERY_COUNT) },
];

const hits = (docs: object[], total = docs.length, aggregations = {}) => ({
  hits: {
    total: { value: total },
    hits: docs.map((doc) => ({ _source: doc })),
  },
  aggregations,
});

/**
 * The searches My Data sends, all scoped to the signed-in user: owned assets
 * (with their entity-type breakdown), owned assets with failing tests, owned
 * tables by usage and the queries that use them; and the incidents assigned
 * to the user. Records the query filter of each search scoped to the user.
 */
const serveMyData = () => {
  const ownerFilters: string[] = [];
  worker.use(
    http.get('/api/v1/search/query', ({ request }) => {
      const params = new URL(request.url).searchParams;
      const filter = params.get('query_filter') ?? '';
      if (filter.includes('queryUsedIn.id')) {
        return HttpResponse.json(hits([], QUERY_COUNT));
      }
      if (!filter.includes(OWNER_TERM)) {
        return undefined;
      }
      ownerFilters.push(filter);

      return HttpResponse.json(
        filter.includes('testSuite.summary.failed')
          ? hits([])
          : hits([TABLE], 1, {
              'sterms#entityType': {
                buckets: [{ key: 'table', doc_count: 1 }],
              },
            })
      );
    }),
    http.get('/api/v1/dataQuality/testCases/testCaseIncidentStatus', () =>
      HttpResponse.json({ data: [], paging: { total: OPEN_INCIDENTS } })
    ),
    // The preview panel opens the first listed asset.
    http.get(`/api/v1/tables/name/${TABLE.fullyQualifiedName}`, () =>
      HttpResponse.json(TABLE)
    ),
    http.get('/api/v1/lineage/getPaginationInfo', () =>
      HttpResponse.json({ upstreamDepthInfo: [], downstreamDepthInfo: [] })
    )
  );

  return ownerFilters;
};

const mountHome = async () => {
  mountApp('/', DefaultAppMode.AI);

  await expect
    .element(page.getByTestId('home-landing-page'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  await networkIdle();
};

const openMyData = async () => {
  await userEvent.click(page.getByTestId('ask-ai-user-menu-trigger'));
  await userEvent.click(page.getByTestId('ai-user-menu-my-data'));
  const dialog = page.getByRole('dialog', { name: 'My Data & Following' });

  await expect.element(dialog).toBeVisible();

  return dialog;
};

describe('AI mode My Data', suiteTimeout(120_000), () => {
  beforeEach(() => {
    // The modal's store outlives the unmount.
    usePersonalSpaceStore.setState({ activePanel: null });
    serveShellChrome();
    serveLandingPage();
  });

  test('shows each stat card with its label and number', async () => {
    const ownerFilters = serveMyData();

    await mountHome();
    const dialog = await openMyData();

    for (const { testId, label, value } of STAT_CARDS) {
      await expect.element(dialog.getByTestId(testId)).toHaveTextContent(label);
      await expect
        .element(dialog.getByTestId(`${testId}-value`))
        .toHaveTextContent(value);
    }

    // Owned assets, the list, owned tables by usage and failing-test assets.
    await expect.poll(() => ownerFilters.length).toBeGreaterThanOrEqual(4);
    expect(
      ownerFilters.some((filter) => filter.includes('testSuite.summary.failed'))
    ).toBe(true);
  });

  test('opens from the user menu over the current page and closes back to it', async () => {
    serveMyData();

    await mountHome();
    const before = currentUrl();
    const dialog = await openMyData();

    await expect
      .element(
        dialog.getByTestId(`user-asset-card-${TABLE.fullyQualifiedName}`)
      )
      .toHaveTextContent(TABLE.displayName ?? '');
    expect(currentUrl()).toBe(before);

    await userEvent.click(dialog.getByRole('button', { name: 'Close' }));

    await expect.element(dialog).not.toBeInTheDocument();
    expect(currentUrl()).toBe(before);
    await expect.element(page.getByTestId('home-landing-page')).toBeVisible();
  });
});
