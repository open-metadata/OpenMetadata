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
 * playwright/e2e/Features/LandingPageWidgets/LandingPageDataEstate.spec.ts:
 * the "Your data estate" card's total, its split by connector and its range
 * filter. The connector split is the `serviceType` aggregate over the
 * data-asset index; the range drives the Data Insights charts request.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { MAX_NAMED_CONNECTORS } from '../../../hooks/useDataEstate';
import { worker } from '../msw';
import { networkIdle } from '../network';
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

const DATA_ESTATE_KEY = 'KnowledgePanel.DataEstate';
const TOPIC_KEY = 'dataEstate';

/** Eight connectors, largest first: more than the card names. */
const EIGHT_CONNECTORS: [string, number][] = [
  ['Mysql', 50],
  ['BigQuery', 40],
  ['Snowflake', 30],
  ['Redshift', 20],
  ['Postgres', 10],
  ['Looker', 8],
  ['Kafka', 5],
  ['Airflow', 2],
];
const THREE_CONNECTORS = EIGHT_CONNECTORS.slice(0, 3);

/**
 * Entity types the card must never list under "by connector": the totals
 * chart groups by them, and the card used to read its split off that chart.
 */
const ENTITY_TYPE_ROWS: [string, number][] = [
  ['table', 800],
  ['chart', 120],
  ['databaseSchema', 83],
];

interface EstateServer {
  aggregates: number;
  charts: URL[];
  /** Holds every chart answer for that window until `release` is called. */
  hold: (days: number) => () => void;
}

/**
 * The connector aggregate as the search engine answers it (its name prefixed
 * with the aggregation type) and the two estate charts, with one row per
 * entity type on each of two days.
 */
const serveEstate = (connectors: [string, number][]): EstateServer => {
  const holds = new Map<number, Promise<void>>();
  const server: EstateServer = {
    aggregates: 0,
    charts: [],
    hold: (days) => {
      let release = () => undefined as void;
      holds.set(
        days,
        new Promise<void>((resolve) => {
          release = resolve;
        })
      );

      return () => release();
    },
  };
  const now = Date.now();

  worker.use(
    http.post('/api/v1/search/aggregate', async ({ request }) => {
      const body = (await request.clone().json()) as {
        fieldName?: string;
        index?: string;
      };
      if (body.fieldName !== 'serviceType' || body.index !== 'dataAsset') {
        return undefined;
      }
      server.aggregates++;

      return HttpResponse.json({
        hits: { total: { value: 0 }, hits: [] },
        aggregations: {
          'sterms#serviceType': {
            buckets: connectors.map(([key, count]) => ({
              key,
              doc_count: count,
            })),
          },
        },
      });
    }),
    http.get(CHARTS_PATH, async ({ request }) => {
      const url = new URL(request.url);
      server.charts.push(url);
      await holds.get(Math.round(windowDays(url)));
      const rows = [now - DAY_MS, now].flatMap((day) =>
        ENTITY_TYPE_ROWS.map(([group, count]) => ({
          day,
          group,
          term: group,
          count,
        }))
      );

      return HttpResponse.json({
        total_data_assets: { results: rows },
        percentage_of_data_asset_with_description: { results: [] },
      });
    })
  );

  return server;
};

const toDigits = (text: string | null) => Number(text?.replace(/\D/g, ''));
const card = () => widgetCell(DATA_ESTATE_KEY);
const texts = (testId: string) =>
  card()
    .getByTestId('connector-breakdown')
    .getByTestId(testId)
    .elements()
    .map((el) => el.textContent ?? '');

const openEstate = async (connectors: [string, number][]) => {
  serveLandingPage();
  const server = serveEstate(connectors);
  await openLandingPage();

  await expect
    .element(card().getByTestId('connector-breakdown'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  return server;
};

describe('Landing page data estate', suiteTimeout(120_000), () => {
  test('reports the estate size as the sum of its connectors', async () => {
    await openEstate(EIGHT_CONNECTORS);

    const sum = EIGHT_CONNECTORS.reduce((total, [, count]) => total + count, 0);

    await expect
      .poll(() =>
        toDigits(card().getByTestId('data-estate-total').element().textContent)
      )
      .toBe(sum);
  });

  test.each([
    ['folds the tail into Other', EIGHT_CONNECTORS],
    ['names every connector when they fit', THREE_CONNECTORS],
  ])('splits the estate by connector: %s', async (_, connectors) => {
    await openEstate(connectors);

    const counts = connectors.map(([, count]) => count);
    const legend =
      counts.length > MAX_NAMED_CONNECTORS
        ? [
            ...counts.slice(0, MAX_NAMED_CONNECTORS - 1),
            counts
              .slice(MAX_NAMED_CONNECTORS - 1)
              .reduce((total, count) => total + count, 0),
          ]
        : counts;

    await expect
      .poll(() => texts('connector-count').map(toDigits))
      .toEqual(legend);
    expect(texts('connector-entry')).toHaveLength(legend.length);
    expect(texts('connector-name').filter((name) => name === 'Other')).toEqual(
      counts.length > MAX_NAMED_CONNECTORS ? ['Other'] : []
    );
    // "Across N connectors" counts every connector holding assets, not the
    // entries the bar names: folding must not shrink it.
    await expect
      .element(card().getByTestId(`topic-card-${TOPIC_KEY}`))
      .toHaveTextContent(`across ${connectors.length} connectors`);
  });

  test('never lists an entity type as a connector', async () => {
    await openEstate(EIGHT_CONNECTORS);

    await expect.poll(() => texts('connector-name').length).toBeGreaterThan(0);

    // Spaces stripped and case folded: the card formats service types
    // (`Big Query`), and a leaking entity type could read `Database Schema`.
    const normalise = (name: string) => name.replace(/\s+/g, '').toLowerCase();
    const entityTypes = new Set(
      ENTITY_TYPE_ROWS.map(([type]) => normalise(type))
    );

    expect(
      texts('connector-name')
        .map(normalise)
        .filter((name) => entityTypes.has(name))
    ).toEqual([]);
  });

  // The range drives the charts request, not just the label. The connector
  // split and the header that sums it are a live count, so they survive the
  // switch, and the card dims rather than dropping back to its skeleton.
  test('widening the range refetches the window and keeps the estate on screen', async () => {
    const server = await openEstate(EIGHT_CONNECTORS);
    const body = card().getByTestId(`topic-body-${TOPIC_KEY}`);
    const total = card().getByTestId('data-estate-total');

    await expect.poll(() => texts('connector-count').length).toBeGreaterThan(0);

    await networkIdle();
    const namesBefore = texts('connector-name');
    const totalBefore = total.element().textContent ?? '';
    const aggregatesBefore = server.aggregates;
    const release = server.hold(90);

    try {
      await pickFilter(card(), 'data-estate-window-filter', '90');

      await expect
        .poll(() => server.charts.some((url) => windowDays(url) === 90))
        .toBe(true);

      const ninety = server.charts.find((url) => windowDays(url) === 90);

      expect(
        Math.abs(Number(ninety?.searchParams.get('end')) - Date.now())
      ).toBeLessThan(5 * 60 * 1000);

      await expect
        .element(card().getByTestId('data-estate-window-filter'))
        .toHaveTextContent('Last 90 days');
      await expect.element(body).toHaveAttribute('aria-busy', 'true');
      await expect
        .element(card().getByTestId(`topic-body-skeleton-${TOPIC_KEY}`))
        .not.toBeInTheDocument();
      await expect.element(total).toHaveTextContent(totalBefore);
    } finally {
      release();
    }

    await expect.element(body).toHaveAttribute('aria-busy', 'false');
    await expect.element(total).toHaveTextContent(totalBefore);
    expect(texts('connector-name')).toEqual(namesBefore);

    await networkIdle();

    expect(server.aggregates).toBe(aggregatesBefore);
  });
});
