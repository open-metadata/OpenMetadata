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
import { http, HttpResponse } from 'msw';
import { expect } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { DATA_QUALITY_DIMENSION_INDEX_FIELD } from '../../../../constants/DataQualityDimension.constants';
import { Tag } from '../../../../generated/entity/classification/tag';
import { DataQualityReport } from '../../../../generated/tests/dataQualityReport';
import { DataQualityReportRequest } from '../../../../generated/tests/dataQualityReportBatchRequest';
// Registers the `getByCSS` locator.
import '../../entity-matrix/entityMatrix';
import { serveDataQualityReport } from '../../fixtures/dataQuality';
import { worker } from '../../msw';

const STATUS_FIELD = 'testCaseResult.testCaseStatus';

/** Latest results by dimension, as the dimension aggregation returns them. */
export const DIMENSION_COUNTS: Record<string, Record<string, number>> = {
  Accuracy: { success: 1 },
  Completeness: { aborted: 1 },
  Consistency: { failed: 1 },
  Uniqueness: { failed: 1 },
};

/** The test case result pie: equal slices, so each sits at a known angle. */
export const STATUS_COUNTS = { success: 4, failed: 4, aborted: 4 };

/** Tables with tests, unhealthy ones among them, and all tables. */
export const ASSET_COUNTS = {
  covered: 3,
  unhealthy: 2,
  tables: 6,
  tablesWithTestSuite: 4,
};

const rows = (counts: Record<string, number>, extra = {}) =>
  Object.entries(counts).map(([status, count]) => ({
    ...extra,
    [STATUS_FIELD]: status,
    document_count: String(count),
  }));

const report = (data: DataQualityReport['data']): DataQualityReport => ({
  data,
  metadata: {},
});

/**
 * Answers one dashboard aggregation the way SearchAggregation shapes it:
 * status buckets keyed by the aggregated field, `document_count` per bucket,
 * and a metric (cardinality, value count) keyed by its field. The counts do
 * not follow the filters; which documents a filter selects is
 * TestSuiteResourceIT's job.
 */
export const dashboardReport = ({
  index,
  q = '',
  aggregationQuery,
}: DataQualityReportRequest): DataQualityReport => {
  if (index === 'table') {
    const count = q.includes('testSuite.id')
      ? ASSET_COUNTS.tablesWithTestSuite
      : ASSET_COUNTS.tables;

    return report([{ fullyQualifiedName: String(count) }]);
  }
  if (index !== 'testCase') {
    return report([]);
  }
  if (
    aggregationQuery.includes(`field=${DATA_QUALITY_DIMENSION_INDEX_FIELD}`)
  ) {
    return report(
      Object.entries(DIMENSION_COUNTS).flatMap(([dimension, counts]) =>
        rows(counts, { [DATA_QUALITY_DIMENSION_INDEX_FIELD]: dimension })
      )
    );
  }
  if (aggregationQuery.includes('field=originEntityFQN')) {
    const unhealthy = q.includes('"Failed","Aborted"');

    return report([
      {
        originEntityFQN: String(
          unhealthy ? ASSET_COUNTS.unhealthy : ASSET_COUNTS.covered
        ),
      },
    ]);
  }
  // The No Dimension card's query excludes every dimensioned test case.
  if (q.includes('must_not')) {
    return report([]);
  }

  return report(rows(STATUS_COUNTS));
};

/**
 * The dashboard's reports (`dashboardReport`), with every aggregation in
 * `requests` and the number of batch POSTs and single GETs the page sent.
 */
export const serveDashboardReports = () => {
  const calls = {
    requests: serveDataQualityReport(dashboardReport),
    batches: 0,
    gets: 0,
  };
  // Count, then fall through to serveDataQualityReport, which answers.
  // The coverage chart looks for table suites left with no tests.
  worker.use(
    http.get('/api/v1/search/query', ({ request }) =>
      new URL(request.url).searchParams.get('index') === 'testSuite'
        ? HttpResponse.json({ hits: { total: { value: 0 }, hits: [] } })
        : undefined
    )
  );
  worker.use(
    http.post('/api/v1/dataQuality/testSuites/dataQualityReport/batch', () => {
      calls.batches += 1;
    }),
    http.get('/api/v1/dataQuality/testSuites/dataQualityReport', () => {
      calls.gets += 1;
    })
  );

  return calls;
};

/**
 * The tier, certification and tag filters' option search: `index=tag` with
 * the classification narrowed in `q` (`… AND classification.name:Tier`, or
 * `!classification.name:…` to leave one out), as Elasticsearch's query
 * string applies it. Records each query.
 */
export const serveTagSearch = (tags: Tag[]) => {
  const queries: URLSearchParams[] = [];
  worker.use(
    http.get('/api/v1/search/query', ({ request }) => {
      const params = new URL(request.url).searchParams;
      if (params.get('index') !== 'tag') {
        return undefined;
      }
      queries.push(params);
      const [text, ...filters] = (params.get('q') ?? '').split(' AND ');
      const term = text.replace(/\*/g, '').toLowerCase();
      const hits = tags.filter(
        (tag) =>
          (tag.fullyQualifiedName ?? '').toLowerCase().includes(term) &&
          filters.every((filter) => {
            const [field, value] = filter.replace(/^!/, '').split(':');
            const held =
              field === 'classification.name'
                ? tag.classification?.name
                : String(tag.disabled ?? false);

            return (held === value) !== filter.startsWith('!');
          })
      );

      return HttpResponse.json({
        hits: {
          total: { value: hits.length },
          hits: hits.map((tag) => ({
            _index: 'tag',
            _id: tag.id,
            _source: tag,
          })),
        },
        aggregations: {},
      });
    })
  );

  return queries;
};

/** The three pie charts of the Data Health section, by their wrapper id. */
export const PIE_CHARTS = {
  coverage: 'data-assets-coverage-pie-chart',
  health: 'healthy-data-assets-pie-chart',
  result: 'test-case-result-pie-chart',
} as const;

export const pieChart = (id: string) => page.getByCSS(`#${id}`);

/** Waits until every pie chart shows the counts `dashboardReport` returns. */
export const waitForWidgets = async () => {
  const result = page.getByTestId('test-case-status-pie-chart-widget');

  await expect
    .element(result.getByTestId('legend-count-failed'))
    .toHaveTextContent(String(STATUS_COUNTS.failed));
  await expect
    .element(
      page
        .getByTestId('entity-health-pie-chart-widget')
        .getByTestId('legend-count-unhealthy')
    )
    .toHaveTextContent(String(ASSET_COUNTS.unhealthy));
  await expect
    .element(
      page
        .getByTestId('data-assets-coverage-pie-chart-widget')
        .getByTestId('legend-count-covered')
    )
    .toHaveTextContent(String(ASSET_COUNTS.covered));
};

const slicePaths = (chart: HTMLElement) =>
  [...chart.querySelectorAll('svg path')]
    .map((path) => path.getAttribute('d'))
    .join('|');

/** The point `angle` degrees clockwise from the top, inside the ring (60% to 80% radii). */
const ringPoint = (svg: SVGSVGElement, angle: number) => {
  const { width, height } = svg.getBoundingClientRect();
  const radius = (Math.min(width, height) / 2) * 0.7;
  const radians = (angle * Math.PI) / 180;

  return {
    x: width / 2 + radius * Math.sin(radians),
    y: height / 2 - radius * Math.cos(radians),
  };
};

/**
 * Clicks a pie slice the way a user does. ECharts hit-tests the pointer, so
 * the click lands inside the ring at `angle` degrees clockwise from the top,
 * where slices start. The slices sweep in clockwise on mount over the silent
 * grey track, which ECharts draws first. Two equal samples of the paths alone
 * can come from frames a slow runner has not painted yet, so the click also
 * waits until a slice, not the track, is under that point.
 */
export const clickPieAt = async (id: string, angle: number) => {
  const chart = pieChart(id).element() as HTMLElement;
  let previous = '';

  await expect
    .poll(() => {
      const current = slicePaths(chart);
      const settled = current !== '' && current === previous;
      previous = current;
      const svg = chart.querySelector('svg');
      if (!settled || !svg) {
        return false;
      }
      const { left, top } = svg.getBoundingClientRect();
      const { x, y } = ringPoint(svg, angle);
      const hit = document.elementFromPoint(left + x, top + y);

      return hit instanceof SVGPathElement && hit !== svg.querySelector('path');
    })
    .toBe(true);

  const svg = chart.querySelector('svg') as SVGSVGElement;

  await userEvent.click(svg, { position: ringPoint(svg, angle) });
};
