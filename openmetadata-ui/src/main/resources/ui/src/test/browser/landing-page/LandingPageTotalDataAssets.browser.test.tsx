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
 * playwright/e2e/Features/LandingPageWidgets/LandingPageTotalDataAssets.spec.ts:
 * the "Total data assets" card reads the `total_data_assets` chart and, when
 * Data Insights has no rows, falls back to a live count by entity type.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { worker } from '../msw';
import { scaled, suiteTimeout } from '../timeouts';
import {
  CHARTS_PATH,
  DAY_MS,
  openLandingPage,
  pickFilter,
  serveLandingPage,
  widgetCell,
  windowDays,
} from './landingPage';

const TOTAL_DATA_ASSETS_KEY = 'KnowledgePanel.TotalAssets';
const TOPIC_KEY = 'totalDataAssets';

/** Rows on the chart's newest day; the older day must not be counted. */
const CHART_ROWS = (now: number) => [
  { day: now - DAY_MS, group: 'table', term: 'table', count: 1 },
  { day: now, group: 'table', term: 'table', count: 40 },
  { day: now, group: 'dashboard', term: 'dashboard', count: 25 },
  { day: now, group: 'topic', term: 'topic', count: 60 },
];

/**
 * The live fallback's buckets. Tags and glossary terms are outside the
 * chart's population, so the card leaves them out.
 */
const LIVE_BUCKETS = [
  { key: 'table', doc_count: 12 },
  { key: 'pipeline', doc_count: 30 },
  { key: 'tag', doc_count: 500 },
  { key: 'glossaryTerm', doc_count: 400 },
];

interface TotalsServer {
  charts: URL[];
  liveCounts: number;
}

const serveTotals = (source: 'chart' | 'live'): TotalsServer => {
  const server: TotalsServer = { charts: [], liveCounts: 0 };
  const now = Date.now();

  worker.use(
    http.get(CHARTS_PATH, ({ request }) => {
      const url = new URL(request.url);
      server.charts.push(url);

      return HttpResponse.json({
        total_data_assets: {
          results: source === 'chart' ? CHART_ROWS(now) : [],
        },
        percentage_of_data_asset_with_description: { results: [] },
      });
    }),
    http.post('/api/v1/search/aggregate', async ({ request }) => {
      const body = (await request.clone().json()) as { fieldName?: string };
      if (body.fieldName !== 'entityType') {
        return undefined;
      }
      server.liveCounts++;

      return HttpResponse.json({
        hits: { total: { value: 0 }, hits: [] },
        aggregations: { 'sterms#entityType': { buckets: LIVE_BUCKETS } },
      });
    })
  );

  return server;
};

const card = () => widgetCell(TOTAL_DATA_ASSETS_KEY);
const toDigits = (text: string | null) => Number(text?.replace(/\D/g, ''));
const rowCounts = () =>
  card()
    .getByTestId('asset-type-count')
    .elements()
    .map((el) => toDigits(el.textContent));

const openTotals = async (source: 'chart' | 'live') => {
  serveLandingPage();
  const server = serveTotals(source);
  await openLandingPage();

  await expect
    .element(card().getByTestId('asset-type-rows'), { timeout: scaled(60_000) })
    .toBeVisible();

  return server;
};

describe('Landing page total data assets', suiteTimeout(120_000), () => {
  test.each([
    ['the newest day of the chart', 'chart' as const, 125, 3],
    ['the live count when the chart is empty', 'live' as const, 42, 2],
  ])(
    'shows the total and one row per asset type from %s',
    async (_, source, total, types) => {
      const server = await openTotals(source);

      await expect
        .poll(() =>
          toDigits(
            card().getByTestId('total-data-assets-total').element().textContent
          )
        )
        .toBe(total);
      await expect
        .poll(
          () =>
            card().getByTestId('asset-type-rows').getByRole('listitem').all()
              .length
        )
        .toBe(types);
      expect(server.liveCounts).toBe(source === 'live' ? 1 : 0);
    }
  );

  test('rows are ordered largest asset type first', async () => {
    await openTotals('chart');

    await expect.poll(rowCounts).toEqual([60, 40, 25]);
  });

  test('changing the range asks for the new window', async () => {
    const server = await openTotals('chart');

    await pickFilter(card(), 'total-data-assets-window-filter', '30');

    await expect
      .poll(() => server.charts.some((url) => windowDays(url) === 30))
      .toBe(true);
    await expect
      .element(card().getByTestId('total-data-assets-window-filter'))
      .toHaveTextContent('Last 30 days');
    await expect
      .element(card().getByTestId(`topic-body-${TOPIC_KEY}`))
      .toHaveAttribute('aria-busy', 'false');
  });
});
