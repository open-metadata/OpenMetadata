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
 * playwright/e2e/Pages/DataInsight.spec.ts: the Data assets, App analytics
 * and KPIs tabs show their filters, summaries and charts; the no-description
 * and no-owner links open Explore with their filter; a KPI is added, edited
 * and deleted from the KPI tab. Real pages; only the network is mocked. That
 * the server stores what the forms send is KpiResourceIT's concern.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Kpi } from '../../../generated/dataInsight/kpi/kpi';
import { serveExplore } from '../advanced-search/queryBuilder';
import { pickDate } from '../entity-matrix/entityMatrix';
import {
  makeKpi,
  MOST_ACTIVE_USER,
  MOST_VIEWED_FQN,
  serveDataInsightCharts,
  serveKpis,
} from '../fixtures/dataInsight';
import { uid } from '../fixtures/entities';
import { serveSearch } from '../fixtures/search';
import { serveTiers, TIERS } from '../fixtures/tags';
import { DAY_MS, windowDays } from '../landing-page/landingPage';
import { worker } from '../msw';
import { currentUrl } from '../renderWithApp';
import { closeToastsAfterEach, renderWithToasts } from '../session';
import { scaled, suiteTimeout } from '../timeouts';

closeToastsAfterEach();

const DESCRIPTION_KPI = makeKpi(1, 'description', 'Description coverage');
const OWNER_KPI = makeKpi(2, 'owner', 'Owner coverage');

// null: no chart at all, as the server sends a KPI whose chart was deleted.
const onChart = <T extends Kpi>(kpi: T, chartFqn: string | null): T => ({
  ...kpi,
  dataInsightChart:
    chartFqn === null
      ? (undefined as unknown as Kpi['dataInsightChart'])
      : { ...kpi.dataInsightChart, fullyQualifiedName: chartFqn },
});

const TEAM = {
  id: uid('7ea30000', 1),
  name: 'data_platform',
  displayName: 'Data Platform',
  fullyQualifiedName: 'data_platform',
  entityType: 'team',
};

const SIX_CHARTS = [
  'total_data_assets',
  'percentage_of_data_asset_with_description',
  'percentage_of_data_asset_with_owner',
  'percentage_of_service_with_description',
  'percentage_of_service_with_owner',
  'total_data_assets_by_tier',
];

const serveDataInsight = (kpis = [DESCRIPTION_KPI, OWNER_KPI]) => {
  serveSearch({ team: [TEAM] });
  serveTiers();
  worker.use(
    http.get('/api/v1/teams/name/Organization', () =>
      HttpResponse.json({
        id: uid('7ea30000', 0),
        name: 'Organization',
        displayName: 'Organization',
        fullyQualifiedName: 'Organization',
      })
    ),
    // The most active user's avatar card reads the user.
    http.get('/api/v1/users/name/:name', ({ params }) =>
      HttpResponse.json({
        id: uid('05e70000', 1),
        name: params.name,
        fullyQualifiedName: params.name,
        email: `${params.name}@example.com`,
      })
    )
  );

  return { kpi: serveKpis(kpis), charts: serveDataInsightCharts() };
};

const openDataInsight = async (tab = 'data-assets') => {
  await page.viewport(1440, 4000);
  await renderWithToasts(`/data-insights/${tab}`);

  await expect
    .element(page.getByTestId('data-insight-container'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();
};

const openTab = async (tab: string) => {
  await userEvent.click(page.getByTestId(`data-insight-tab-${tab}`));

  await expect.poll(currentUrl).toBe(`/data-insights/${tab}`);
};

const pickLast60Days = async () => {
  await userEvent.click(page.getByTestId('date-picker-menu'));
  await userEvent.click(page.getByRole('menuitem', { name: 'Last 60 days' }));

  await expect
    .element(page.getByTestId('date-picker-menu'))
    .toHaveTextContent('Last 60 days');
};

const kpiRow = (name: string) => page.getByCSS(`[data-row-key="${name}"]`);
const menu = () => page.getByTestId('drop-down-menu');

describe('Data Insight page', suiteTimeout(150_000), () => {
  test('Data assets: filters, summary, KPI card and the six charts over the last 60 days', async () => {
    const { charts } = serveDataInsight();
    await openDataInsight();

    for (const chart of SIX_CHARTS) {
      await expect.element(page.getByTestId(`${chart}-graph`)).toBeVisible();
    }

    await expect
      .element(page.getByTestId('summary-card'))
      .toHaveTextContent(/12[\s\S]*75\s*%[\s\S]*50\s*%[\s\S]*25\s*%/);
    await expect
      .element(page.getByTestId('kpi-card'))
      .toHaveTextContent(DESCRIPTION_KPI.displayName);

    const before = charts.charts.length;
    await pickLast60Days();

    await expect
      .poll(() =>
        charts.charts
          .slice(before)
          .map((url) => Math.round(windowDays(url)))
          .includes(60)
      )
      .toBe(true);

    await userEvent.click(page.getByTestId('search-dropdown-Team'));

    await expect
      .element(menu().getByTestId(TEAM.name))
      .toHaveTextContent(TEAM.displayName);

    await userEvent.keyboard('{Escape}');
    await userEvent.click(page.getByTestId('search-dropdown-Tier'));
    await userEvent.click(menu().getByTestId('Tier.Tier1'));
    const beforeTier = charts.charts.length;
    await userEvent.click(menu().getByTestId('update-btn'));

    await expect
      .poll(() =>
        charts.charts
          .slice(beforeTier)
          .some((url) =>
            url.searchParams
              .get('filter')
              ?.includes('"tier.keyword":"Tier.Tier1"')
          )
      )
      .toBe(true);
  });

  test('Tier search lists every tier again when the text is shortened', async () => {
    serveDataInsight();
    await openDataInsight();
    await userEvent.click(page.getByTestId('search-dropdown-Tier'));
    const search = menu().getByTestId('search-input');
    await userEvent.fill(search, 'tier1');

    await expect
      .element(menu().getByTestId('Tier.Tier2'))
      .not.toBeInTheDocument();
    await expect.element(menu().getByTestId('Tier.Tier1')).toBeVisible();

    await userEvent.keyboard('{Backspace}');

    await expect.element(search).toHaveValue('tier');

    for (const tier of TIERS) {
      await expect
        .element(menu().getByTestId(tier.fullyQualifiedName ?? tier.name))
        .toBeVisible();
    }
  });

  test.each([
    ['description', "descriptionStatus = 'INCOMPLETE'"],
    ['owner', 'ownerDisplayName IS NULL'],
  ])(
    'the no-%s link opens Explore tables with its filter',
    async (field, filterText) => {
      serveDataInsight();
      serveExplore();
      await openDataInsight();
      await userEvent.click(page.getByTestId(`explore-asset-with-no-${field}`));

      await expect
        .element(page.getByTestId('advance-search-filter-text'), {
          timeout: scaled(60_000),
        })
        .toHaveTextContent(filterText);

      expect(currentUrl()).toMatch(/^\/explore\/tables\?/);
    }
  );

  test('App analytics: summary, most viewed assets, page views, active users and most active users', async () => {
    const { charts } = serveDataInsight();
    await openDataInsight();
    await openTab('app-analytics');
    const before = charts.aggregates.length;
    await pickLast60Days();

    await expect
      .poll(() =>
        charts.aggregates
          .slice(before)
          .some((url) => Math.round(windowDays(url, 'startTs', 'endTs')) === 60)
      )
      .toBe(true);

    const summaryValues = page
      .getByTestId('summary-card-content')
      .getByTestId('app-analytics-summary')
      .getByTestId('summary-card-description');

    // Page views add up (5 + 7); daily active users average ((2 + 4) / 2).
    await expect.element(summaryValues.first()).toHaveTextContent(/^\s*12\s*$/);
    await expect.element(summaryValues.nth(1)).toHaveTextContent(/^\s*3\s*$/);

    const cards = page.getByTestId('entity-summary-card-percentage');

    await expect
      .element(cards.filter({ hasText: 'Most Viewed Data Assets' }))
      .toHaveTextContent(MOST_VIEWED_FQN);
    await expect
      .element(cards.filter({ hasText: 'Most Active Users' }))
      .toHaveTextContent(MOST_ACTIVE_USER);
    await expect
      .element(page.getByTestId('entity-page-views-card'))
      .toBeVisible();
    await expect
      .element(page.getByTestId('entity-active-user-card'))
      .toBeVisible();
  });

  test('App analytics: summary cards show 0 and Most Active User shows -- once the picked range has no activity', async () => {
    serveDataInsight();
    await openDataInsight('app-analytics');
    const mostActiveUser = page
      .getByTestId('summary-item-MostActiveUsers')
      .getByTestId('summary-card-description');
    const summaryValues = page
      .getByTestId('summary-card-content')
      .getByTestId('app-analytics-summary')
      .getByTestId('summary-card-description');

    await expect.element(mostActiveUser).toHaveTextContent(MOST_ACTIVE_USER);
    await expect.element(summaryValues.first()).toHaveTextContent(/^\s*12\s*$/);
    await expect.element(summaryValues.nth(1)).toHaveTextContent(/^\s*3\s*$/);

    const emptyRange: URL[] = [];
    worker.use(
      http.get(
        '/api/v1/analytics/dataInsights/charts/aggregate',
        ({ request }) => {
          const url = new URL(request.url);
          emptyRange.push(url);

          return HttpResponse.json({
            chartType: url.searchParams.get('dataInsightChartName'),
            data: [],
          });
        }
      )
    );
    await pickLast60Days();

    await expect
      .poll(() =>
        emptyRange.some(
          (url) =>
            url.searchParams.get('dataInsightChartName') ===
              'MostActiveUsers' &&
            Math.round(windowDays(url, 'startTs', 'endTs')) === 60
        )
      )
      .toBe(true);
    await expect.element(mostActiveUser).toHaveTextContent(/^\s*--\s*$/);
    // Page views sum to 0 on their own; the daily-active-users average must not be NaN.
    await expect.element(summaryValues.first()).toHaveTextContent(/^\s*0\s*$/);
    await expect.element(summaryValues.nth(1)).toHaveTextContent(/^\s*0\s*$/);
  });

  test.each([
    ['the owner chart', 'Owner KPI', 'percentage_of_data_asset_with_owner_kpi'],
    ['a chart that is not a KPI chart', 'KPI', 'tier_coverage'],
    ['no chart', 'KPI', null],
  ])(
    'an overdue KPI on %s says when it ended and calls itself the %s',
    async (_, kpiLabel, chartFqn) => {
      const end = Date.now() - 3 * DAY_MS;
      const overdue = {
        ...onChart(makeKpi(3, 'owner', 'Owner coverage overdue'), chartFqn),
        endDate: end,
      };
      serveDataInsight([overdue]);
      await openDataInsight();
      const row = page.getByTestId('kpi-card').getByTestId(overdue.name);

      await expect
        .element(row.getByTestId('kpi-days-remaining'))
        .toHaveTextContent('0');

      // react-aria opens a tooltip on hover only once a pointer has been used on
      // the page; a press on the KPI's name stands in for that.
      await userEvent.click(row.getByText(overdue.displayName));
      await userEvent.hover(row.getByTestId('kpi-result-info'));

      await expect.element(page.getByRole('tooltip')).toHaveTextContent(
        `The ${kpiLabel} ended on ${new Date(end).toLocaleDateString('en-US', {
          month: 'short',
          day: 'numeric',
          year: 'numeric',
        })} without meeting its target.`
      );
    }
  );

  test('KPIs tab lists one row per KPI', async () => {
    serveDataInsight();
    await openDataInsight();
    await openTab('kpi');

    await expect.element(page.getByTestId('kpi-card')).toBeVisible();
    await expect
      .element(kpiRow(DESCRIPTION_KPI.name))
      .toHaveTextContent(DESCRIPTION_KPI.displayName);
    await expect
      .element(kpiRow(OWNER_KPI.name))
      .toHaveTextContent(OWNER_KPI.displayName);
  });

  test.each([
    [
      'Description KPI',
      'Description KPI target',
      'percentage_of_data_asset_with_description_kpi',
      'description-kpi-target-description-percentage',
    ],
    [
      'Owner KPI',
      'Owner KPI target',
      'percentage_of_data_asset_with_owner_kpi',
      'owner-kpi-target-owner-percentage',
    ],
    // Unnamed KPIs on different charts must not share a name.
    [
      'Description KPI',
      '',
      'percentage_of_data_asset_with_description_kpi',
      'description-percentage',
    ],
    [
      'Owner KPI',
      '',
      'percentage_of_data_asset_with_owner_kpi',
      'owner-percentage',
    ],
    // Only spaces is no display name either.
    [
      'Description KPI',
      '   ',
      'percentage_of_data_asset_with_description_kpi',
      'description-percentage',
    ],
  ])(
    'adds a %s named "%s" with a past start',
    async (chartLabel, displayName, chartName, kpiName) => {
      const { kpi } = serveDataInsight([]);
      await openDataInsight('kpi');
      await userEvent.click(page.getByTestId('add-kpi-btn'));

      await expect
        .element(page.getByTestId('add-kpi-container'), {
          timeout: scaled(30_000),
        })
        .toBeVisible();

      const start = new Date(Date.now() - 40 * DAY_MS);
      const end = new Date(Date.now() + DAY_MS);
      await userEvent.click(page.getByTestId('chartType').getByRole('button'));
      await userEvent.click(
        page.getByRole('option', { name: chartLabel, exact: true })
      );
      // An unnamed KPI leaves the optional field untouched, as a user would.
      if (displayName) {
        await userEvent.fill(page.getByTestId('displayName'), displayName);
      }
      await userEvent.fill(
        page.getByRole('spinbutton', { name: 'Metric Value' }),
        '100'
      );
      await pickDate(page.getByTestId('start-date').getByRole('button'), start);
      await pickDate(page.getByTestId('end-date').getByRole('button'), end);
      await userEvent.click(
        page.getByCSS('.om-block-editor[contenteditable="true"]')
      );
      await userEvent.keyboard('Coverage target');
      await userEvent.click(page.getByTestId('submit-btn'));

      await expect.poll(() => kpi.posts.length).toBe(1);

      // A blank display name is left out, not stored as ''.
      expect(kpi.posts[0]).toEqual({
        name: kpiName,
        displayName: displayName.trim() || undefined,
        dataInsightChart: chartName,
        metricType: 'PERCENTAGE',
        targetValue: 100,
        startDate: new Date(start).setHours(0, 0, 0, 0),
        endDate: new Date(end).setHours(23, 59, 59, 999),
        description: expect.stringContaining('Coverage target'),
      });

      await expect.poll(currentUrl).toBe('/data-insights/kpi');
      await expect
        .element(kpiRow(kpi.posts[0].name))
        .toHaveTextContent(displayName.trim() || kpiName);
    }
  );

  test.each(['', '   '])(
    'labels a KPI with the display name "%s" by its name',
    async (displayName) => {
      const unnamed = makeKpi(3, 'description', displayName);
      serveDataInsight([unnamed]);
      await openDataInsight();

      await expect
        .element(
          page
            .getByTestId('kpi-latest-result-container')
            .getByTestId(unnamed.name)
        )
        .toHaveTextContent(unnamed.name);
    }
  );

  test('edits a KPI target to 50', async () => {
    const { kpi } = serveDataInsight();
    await openDataInsight('kpi');
    await userEvent.click(
      page.getByTestId(`edit-action-${OWNER_KPI.displayName}`)
    );

    const target = page.getByRole('spinbutton', { name: 'Metric Value' });

    await expect
      .element(target, { timeout: scaled(30_000) })
      .toHaveValue(OWNER_KPI.targetValue);
    await expect
      .element(page.getByTestId('chartType').getByRole('button'))
      .toHaveTextContent('Owner KPI');

    await userEvent.fill(target, '50');
    await userEvent.click(page.getByTestId('submit-btn'));

    await expect.poll(() => kpi.patches.length).toBe(1);

    expect(kpi.patches[0]).toContainEqual({
      op: 'replace',
      path: '/targetValue',
      value: 50,
    });

    await expect.poll(currentUrl).toBe('/data-insights/kpi');
    await expect.element(kpiRow(OWNER_KPI.name)).toHaveTextContent(/50%/);
  });

  test.each([
    ['a chart that is not a KPI chart', 'tier_coverage'],
    ['no chart', null],
  ])('saves an edit to a KPI on %s', async (_, chartFqn) => {
    const tierKpi = onChart(makeKpi(4, 'owner', 'Tier coverage'), chartFqn);
    const { kpi } = serveDataInsight([tierKpi]);
    await openDataInsight('kpi');
    await userEvent.click(
      page.getByTestId(`edit-action-${tierKpi.displayName}`)
    );

    const target = page.getByRole('spinbutton', { name: 'Metric Value' });

    await expect
      .element(target, { timeout: scaled(30_000) })
      .toHaveValue(tierKpi.targetValue);

    await userEvent.fill(target, '50');
    await userEvent.click(page.getByTestId('submit-btn'));

    await expect.poll(() => kpi.patches.length).toBe(1);
  });

  test("clearing a KPI's display name removes it and lists the KPI by name", async () => {
    const { kpi } = serveDataInsight();
    await openDataInsight('kpi');
    await userEvent.click(
      page.getByTestId(`edit-action-${OWNER_KPI.displayName}`)
    );

    const displayName = page.getByTestId('displayName');

    await expect
      .element(displayName, { timeout: scaled(30_000) })
      .toHaveValue(OWNER_KPI.displayName);

    await userEvent.fill(displayName, '');
    await userEvent.click(page.getByTestId('submit-btn'));

    await expect.poll(() => kpi.patches.length).toBe(1);

    expect(kpi.patches[0]).toEqual([{ op: 'remove', path: '/displayName' }]);

    await expect.poll(currentUrl).toBe('/data-insights/kpi');
    await expect
      .element(kpiRow(OWNER_KPI.name))
      .toHaveTextContent(OWNER_KPI.name);
  });

  test("moves an existing KPI's start and end dates to past days", async () => {
    const { kpi } = serveDataInsight();
    await openDataInsight('kpi');
    await userEvent.click(
      page.getByTestId(`edit-action-${OWNER_KPI.displayName}`)
    );

    await expect
      .element(page.getByRole('spinbutton', { name: 'Metric Value' }), {
        timeout: scaled(30_000),
      })
      .toHaveValue(OWNER_KPI.targetValue);

    const start = new Date(Date.now() - 40 * DAY_MS);
    const end = new Date(Date.now() - 5 * DAY_MS);
    await pickDate(page.getByTestId('start-date').getByRole('button'), start);
    await pickDate(page.getByTestId('end-date').getByRole('button'), end);
    await userEvent.click(page.getByTestId('submit-btn'));

    await expect.poll(() => kpi.patches.length).toBe(1);

    expect(kpi.patches[0]).toEqual(
      expect.arrayContaining([
        {
          op: 'replace',
          path: '/startDate',
          value: new Date(start).setHours(0, 0, 0, 0),
        },
        {
          op: 'replace',
          path: '/endDate',
          value: new Date(end).setHours(23, 59, 59, 999),
        },
      ])
    );
  });

  test('deletes a KPI after confirming', async () => {
    const { kpi } = serveDataInsight();
    await openDataInsight('kpi');
    await userEvent.click(
      page.getByTestId(`delete-action-${OWNER_KPI.displayName}`)
    );
    await userEvent.click(page.getByTestId('confirm-button'));

    await expect.poll(() => kpi.deletes.length).toBe(1);

    expect(kpi.deletes[0].pathname).toBe(`/api/v1/kpi/${OWNER_KPI.id}`);
    expect(kpi.deletes[0].searchParams.get('hardDelete')).toBe('true');

    await expect.element(kpiRow(OWNER_KPI.name)).not.toBeInTheDocument();
    await expect.element(kpiRow(DESCRIPTION_KPI.name)).toBeVisible();
  });
});
