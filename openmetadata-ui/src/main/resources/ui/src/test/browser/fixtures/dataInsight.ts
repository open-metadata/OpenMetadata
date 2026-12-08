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
import { applyPatch, Operation } from 'fast-json-patch';
import { omit } from 'lodash';
import { http, HttpResponse } from 'msw';
import { CreateKpiRequest } from '../../../generated/api/dataInsight/kpi/createKpiRequest';
import { DataInsightChartType } from '../../../generated/dataInsight/dataInsightChartResult';
import { Kpi, KpiTargetType } from '../../../generated/dataInsight/kpi/kpi';
import { CHARTS_PATH, DAY_MS } from '../landing-page/landingPage';
import { worker } from '../msw';
import { uid } from './entities';

/** A percentage KPI on one of the two KPI charts, as the server returns it. */
export const makeKpi = (
  i: number,
  chart: 'description' | 'owner',
  displayName: string
): Kpi & { displayName: string } => {
  const name = `${chart}_coverage_${i}`;
  const chartName = `percentage_of_data_asset_with_${chart}_kpi`;

  return {
    id: uid('c0ffee00', i),
    name,
    displayName,
    fullyQualifiedName: name,
    description: `${displayName} description`,
    startDate: Date.now() - 10 * DAY_MS,
    endDate: Date.now() + 20 * DAY_MS,
    targetValue: 60,
    metricType: KpiTargetType.Percentage,
    dataInsightChart: {
      id: uid('c4a27000', i),
      type: 'dataInsightCustomChart',
      name: chartName,
      fullyQualifiedName: chartName,
    },
  };
};

export interface KpiServer {
  kpis: Kpi[];
  lists: URL[];
  results: URL[];
  posts: CreateKpiRequest[];
  patches: Operation[][];
  deletes: URL[];
}

/**
 * KPIs as the server keeps them: the list and by-name reads serve the stored
 * KPIs, POST creates one, PATCH applies the JSON patch, DELETE removes it.
 * Every KPI has two days of results, the latest below its target.
 */
export const serveKpis = (initial: Kpi[] = []): KpiServer => {
  const server: KpiServer = {
    kpis: [...initial],
    lists: [],
    results: [],
    posts: [],
    patches: [],
    deletes: [],
  };
  const notFound = (key: unknown) =>
    HttpResponse.json(
      { code: 404, message: `kpi instance for ${key} not found` },
      { status: 404 }
    );
  const byFqn = (fqn: unknown) =>
    server.kpis.find((kpi) => kpi.fullyQualifiedName === fqn);

  worker.use(
    http.get('/api/v1/kpi', ({ request }) => {
      server.lists.push(new URL(request.url));

      return HttpResponse.json({
        data: server.kpis,
        paging: { total: server.kpis.length },
      });
    }),
    http.get('/api/v1/kpi/name/:fqn', ({ params }) => {
      const kpi = byFqn(params.fqn);

      return kpi ? HttpResponse.json(kpi) : notFound(params.fqn);
    }),
    http.get('/api/v1/kpi/:fqn/kpiResult', ({ request }) => {
      server.results.push(new URL(request.url));

      return HttpResponse.json({
        results: [
          { day: Date.now() - DAY_MS, count: 40 },
          { day: Date.now(), count: 45 },
        ],
      });
    }),
    http.get('/api/v1/kpi/:fqn/latestKpiResult', ({ params }) => {
      const kpi = byFqn(params.fqn);

      return kpi
        ? HttpResponse.json({
            kpiFqn: kpi.fullyQualifiedName,
            timestamp: Date.now(),
            targetResult: [{ name: kpi.name, value: '45', targetMet: false }],
          })
        : notFound(params.fqn);
    }),
    http.post('/api/v1/kpi', async ({ request }) => {
      const body = (await request.json()) as CreateKpiRequest;
      server.posts.push(body);
      // A create request names its domains; the entity references them.
      const created: Kpi = {
        ...omit(body, 'domains'),
        id: uid('c0ffee00', 900 + server.posts.length),
        fullyQualifiedName: body.name,
        dataInsightChart: {
          id: uid('c4a27000', 900 + server.posts.length),
          type: 'dataInsightCustomChart',
          name: body.dataInsightChart,
          fullyQualifiedName: body.dataInsightChart,
        },
      };
      server.kpis.push(created);

      return HttpResponse.json(created, { status: 201 });
    }),
    http.patch('/api/v1/kpi/:id', async ({ params, request }) => {
      const ops = (await request.json()) as Operation[];
      server.patches.push(ops);
      const index = server.kpis.findIndex(({ id }) => id === params.id);
      if (index === -1) {
        return notFound(params.id);
      }
      server.kpis[index] = applyPatch(
        structuredClone(server.kpis[index]),
        ops
      ).newDocument;

      return HttpResponse.json(server.kpis[index]);
    }),
    http.delete('/api/v1/kpi/:id', ({ params, request }) => {
      server.deletes.push(new URL(request.url));
      const kpi = server.kpis.find(({ id }) => id === params.id);
      if (!kpi) {
        return notFound(params.id);
      }
      server.kpis = server.kpis.filter((item) => item !== kpi);

      return HttpResponse.json(kpi);
    })
  );

  return server;
};

/** One row of a system chart: a day, an entity type and its value. */
const point = (daysAgo: number, group: string, count: number) => ({
  day: Date.now() - daysAgo * DAY_MS,
  group,
  term: group,
  count,
});

/** The values the summary cards (`listChartData`) read, by chart name. */
export const SUMMARY_CARDS: Record<string, number> = {
  total_data_assets_summary_card: 12,
  data_assets_with_description_summary_card: 75,
  data_assets_with_owner_summary_card: 50,
  total_data_assets_with_tier_summary_card: 25,
};

export const MOST_VIEWED_FQN = 'svc.db.schema.orders';
export const MOST_ACTIVE_USER = 'jane';

/** Web analytics as `charts/aggregate` returns them, by chart. */
const AGGREGATES: Partial<Record<DataInsightChartType, unknown[]>> = {
  [DataInsightChartType.MostViewedEntities]: [
    {
      entityFqn: MOST_VIEWED_FQN,
      entityType: 'table',
      pageViews: 12,
      entityHref: `http://localhost/table/${MOST_VIEWED_FQN}`,
    },
  ],
  [DataInsightChartType.PageViewsByEntities]: [
    { timestamp: Date.now() - DAY_MS, entityType: 'table', pageViews: 5 },
    { timestamp: Date.now(), entityType: 'table', pageViews: 7 },
  ],
  [DataInsightChartType.DailyActiveUsers]: [
    { timestamp: Date.now() - DAY_MS, activeUsers: 2 },
    { timestamp: Date.now(), activeUsers: 4 },
  ],
  [DataInsightChartType.MostActiveUsers]: [
    {
      userName: MOST_ACTIVE_USER,
      team: 'Data',
      pageViews: 30,
      sessions: 4,
      sessionDuration: 300,
      avgSessionDuration: 75,
      lastSession: Date.now() - 60_000,
    },
  ],
};

export interface ChartServer {
  /** Every system chart request (`/system/charts/name/:name/data`). */
  charts: URL[];
  /** Every web analytics request (`/charts/aggregate`). */
  aggregates: URL[];
}

/**
 * The Data Insight charts with two days of data each: every system chart
 * splits into tables and metrics, the summary cards (`listChartData`) read
 * `SUMMARY_CARDS` and web analytics read `AGGREGATES`.
 */
export const serveDataInsightCharts = (): ChartServer => {
  const server: ChartServer = { charts: [], aggregates: [] };

  worker.use(
    http.get(
      '/api/v1/analytics/dataInsights/system/charts/name/:name/data',
      ({ request }) => {
        server.charts.push(new URL(request.url));

        return HttpResponse.json({
          results: [
            point(1, 'table', 40),
            point(1, 'metric', 20),
            point(0, 'table', 50),
            point(0, 'metric', 25),
          ],
        });
      }
    ),
    http.get(CHARTS_PATH, ({ request }) =>
      HttpResponse.json(
        Object.fromEntries(
          (new URL(request.url).searchParams.get('chartNames') ?? '')
            .split(',')
            .map((name) => [
              name,
              { results: [{ count: SUMMARY_CARDS[name] ?? 0 }] },
            ])
        )
      )
    ),
    http.get(
      '/api/v1/analytics/dataInsights/charts/aggregate',
      ({ request }) => {
        const url = new URL(request.url);
        server.aggregates.push(url);
        const chartType = url.searchParams.get(
          'dataInsightChartName'
        ) as DataInsightChartType;

        return HttpResponse.json({
          chartType,
          data: AGGREGATES[chartType] ?? [],
        });
      }
    )
  );

  return server;
};
