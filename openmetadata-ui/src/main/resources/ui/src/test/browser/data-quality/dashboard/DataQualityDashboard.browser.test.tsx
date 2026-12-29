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
 * The Data Quality dashboard (`/data-quality/dashboard`): its filter bar,
 * what each filter puts into the batched report request, the one batch every
 * widget shares, and where its cards and pie slices lead. Also the Data
 * Quality tab chips a failed test's incident shows, and a certification
 * tag's Data Observability tab. Which test cases a filter counts is
 * TestSuiteResourceIT's job.
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { DataQualityReportRequest } from '../../../../generated/tests/dataQualityReportBatchRequest';
import { TestCaseStatus } from '../../../../generated/tests/testCase';
import { TestCaseResolutionStatusTypes } from '../../../../generated/tests/testCaseResolutionStatus';
import { queryClient } from '../../../../queryClient';
import { serveShellChrome } from '../../app-mode/appMode';
import {
  entityConfig,
  mountEntityPage,
  openOwnerPicker,
  openPicker,
  pickGlossaryTerm,
  servePickers,
  USERS,
} from '../../entity-matrix/entityMatrix';
import {
  makeIncident,
  makeTestCase,
  serveDataQualityReport,
  serveTableProfile,
  serveTestCases,
  serveTestSuites,
} from '../../fixtures/dataQuality';
import { DATA_PRODUCTS } from '../../fixtures/domains';
import { GLOSSARY_TERMS } from '../../fixtures/glossary';
import { ADMIN, servePersona } from '../../fixtures/personas';
import {
  CERTIFICATIONS,
  CLASSIFICATION_TAGS,
  TIERS,
} from '../../fixtures/tags';
import { EMPTY_LIST, worker } from '../../msw';
import { networkIdle } from '../../network';
import { currentUrl, renderAiApp, renderApp } from '../../renderWithApp';
import { classificationOf, serveTagPage, tagOf } from '../../tags/tagPage';
import { scaled, suiteTimeout } from '../../timeouts';
import {
  clickPieAt,
  dashboardReport,
  PIE_CHARTS,
  serveDashboardReports,
  serveTagSearch,
  waitForWidgets,
} from './dashboard';

const [TIER] = TIERS;
const [GOLD] = CERTIFICATIONS;
const [TAG] = CLASSIFICATION_TAGS;
const [TERM] = GLOSSARY_TERMS;
const [DATA_PRODUCT] = DATA_PRODUCTS;
const [OWNER] = USERS;

const byTestId = (id: string) => page.getByTestId(id);

const openDashboard = async () => {
  servePickers();
  const tagSearches = serveTagSearch([
    ...TIERS,
    ...CERTIFICATIONS,
    ...CLASSIFICATION_TAGS,
  ]);
  const reports = serveDashboardReports();
  await renderApp('/data-quality/dashboard');

  await expect
    .element(byTestId('dq-dashboard-container'), { timeout: scaled(60_000) })
    .toBeVisible();

  await waitForWidgets();
  await networkIdle();

  return { reports, tagSearches };
};

/** Picks `value` in a flat filter (tier, certification, tag, data product) and applies it. */
const applyFilter = async (key: string, value: string) => {
  await userEvent.click(byTestId(`search-dropdown-${key}`));
  await userEvent.click(byTestId(value));
  await userEvent.click(byTestId('update-btn'));
};

/** The aggregations the filter change sent, once its batch has gone out. */
const sentAfter = async (
  requests: DataQualityReportRequest[],
  from: number,
  value: string
) => {
  await expect
    .poll(() => requests.slice(from).some(({ q }) => q?.includes(value)))
    .toBe(true);

  await networkIdle();

  return requests.slice(from);
};

/** The clauses of a report query's `bool.must`. */
const mustOf = ({ q }: DataQualityReportRequest): unknown[] =>
  JSON.parse(q ?? '{}').query.bool.must;

const testCaseIndex = (requests: DataQualityReportRequest[]) =>
  requests.filter(({ index }) => index === 'testCase');

describe('Data Quality dashboard', suiteTimeout(150_000), () => {
  test('the filter bar lists Owner, Tier, Certification, Tag, Glossary Term and Data Product in that order', async () => {
    await openDashboard();

    const filters = [
      'owner',
      'Tier',
      'Certification',
      'Tag',
      'Glossary Term',
      'Data Product',
    ].map((key) => `search-dropdown-${key}`);
    // querySelectorAll lists matches in document order.
    const shown = [
      ...document.querySelectorAll('[data-testid^="search-dropdown-"]'),
    ].map((element) => element.getAttribute('data-testid') ?? '');

    expect(shown.filter((id) => filters.includes(id))).toEqual(filters);
  });

  test('every widget aggregation goes out in one batch request, with no per-widget GET', async () => {
    const { reports } = await openDashboard();

    expect(reports.batches).toBe(1);
    expect(reports.gets).toBe(0);
    // Coverage, health, result, dimensions, three status trends, four incident cards.
    expect(reports.requests.length).toBeGreaterThanOrEqual(10);

    const accuracy = byTestId('status-data-widget').filter({
      hasText: 'Accuracy',
    });

    await expect
      .element(accuracy.getByTestId('total-value'))
      .toHaveTextContent('1');
    await expect
      .element(accuracy.getByTestId('success-count'))
      .toHaveTextContent('1');
  });

  test('the owner filter sends the owner name on every test case query', async () => {
    const { reports } = await openDashboard();
    const from = reports.requests.length;

    await openOwnerPicker('Users', 'search-dropdown-owner');
    await userEvent.fill(
      byTestId('owner-select-users-search-bar'),
      OWNER.displayName
    );
    await userEvent.click(
      byTestId('owner-option').filter({ hasText: OWNER.displayName })
    );

    const sent = await sentAfter(reports.requests, from, OWNER.name);

    expect(testCaseIndex(sent).length).toBeGreaterThan(0);

    for (const request of testCaseIndex(sent)) {
      expect(request.q).toContain(
        JSON.stringify({ term: { 'owners.name': OWNER.name } })
      );
    }
  });

  test('the tier filter queries tier.tagFQN, not tags.tagFQN', async () => {
    const { reports } = await openDashboard();
    const from = reports.requests.length;

    await applyFilter('tier', TIER.fullyQualifiedName ?? '');

    const sent = await sentAfter(
      reports.requests,
      from,
      TIER.fullyQualifiedName ?? ''
    );

    expect(testCaseIndex(sent).length).toBeGreaterThan(0);

    for (const request of testCaseIndex(sent)) {
      expect(request.q).toContain(
        JSON.stringify({ term: { 'tier.tagFQN': TIER.fullyQualifiedName } })
      );
    }
    for (const request of sent) {
      expect(request.q).not.toContain('tags.tagFQN');
    }
  });

  test('the tag filter queries tags.tagFQN', async () => {
    const { reports } = await openDashboard();
    const from = reports.requests.length;

    await applyFilter('tag', TAG.fullyQualifiedName ?? '');

    const sent = await sentAfter(
      reports.requests,
      from,
      TAG.fullyQualifiedName ?? ''
    );

    expect(testCaseIndex(sent).length).toBeGreaterThan(0);

    for (const request of testCaseIndex(sent)) {
      expect(request.q).toContain(
        JSON.stringify({ match: { 'tags.tagFQN': TAG.fullyQualifiedName } })
      );
    }
  });

  test('tier and tag filters go into separate must clauses', async () => {
    const { reports } = await openDashboard();

    await applyFilter('tier', TIER.fullyQualifiedName ?? '');
    await networkIdle();
    const from = reports.requests.length;
    await applyFilter('tag', TAG.fullyQualifiedName ?? '');

    const sent = await sentAfter(
      reports.requests,
      from,
      TAG.fullyQualifiedName ?? ''
    );
    const combined = testCaseIndex(sent);

    expect(combined.length).toBeGreaterThan(0);

    for (const request of combined) {
      const clauses = mustOf(request).map((clause) => JSON.stringify(clause));

      expect(clauses.filter((c) => c.includes('tier.tagFQN'))).toHaveLength(1);
      expect(clauses.filter((c) => c.includes('tags.tagFQN'))).toHaveLength(1);
      expect(
        clauses.some(
          (c) => c.includes('tier.tagFQN') && c.includes('tags.tagFQN')
        )
      ).toBe(false);
    }
  });

  test('the certification filter queries certification.tagLabel.tagFQN on the table and test case indexes', async () => {
    const { reports } = await openDashboard();
    const from = reports.requests.length;

    await applyFilter('certification', GOLD.fullyQualifiedName ?? '');

    const sent = (
      await sentAfter(reports.requests, from, GOLD.fullyQualifiedName ?? '')
    ).filter(({ q }) => q?.includes(GOLD.fullyQualifiedName ?? ''));

    expect(new Set(sent.map(({ index }) => index))).toEqual(
      new Set(['table', 'testCase'])
    );

    for (const request of sent) {
      expect(request.q).toContain(
        JSON.stringify({
          term: { 'certification.tagLabel.tagFQN': GOLD.fullyQualifiedName },
        })
      );
      expect(request.q).not.toContain('testCase.certification');
      expect(request.q).not.toContain('tags.tagFQN');
    }
  });

  test('the Tag filter leaves out the Tier and Certification classifications', async () => {
    const { tagSearches } = await openDashboard();

    // Options load when a dropdown opens, never on page load.
    expect(tagSearches).toHaveLength(0);

    await userEvent.click(byTestId('search-dropdown-tag'));

    await expect.element(byTestId(TAG.fullyQualifiedName ?? '')).toBeVisible();

    expect(byTestId(GOLD.fullyQualifiedName ?? '').query()).toBeNull();
    expect(byTestId(TIER.fullyQualifiedName ?? '').query()).toBeNull();

    // The Tier and Certification filters search their own classification.
    const tagFilterSearches = tagSearches
      .map((params) => params.get('q') ?? '')
      .filter((q) => !/ AND classification\.name:/.test(q));

    expect(tagFilterSearches.length).toBeGreaterThan(0);

    for (const q of tagFilterSearches) {
      expect(q).toContain(
        '!classification.name:Tier AND !classification.name:Certification'
      );
    }
  });

  test('the glossary term filter queries tags.tagFQN with the term', async () => {
    const { reports } = await openDashboard();
    const from = reports.requests.length;

    await pickGlossaryTerm(byTestId('search-dropdown-Glossary Term'), TERM);

    const sent = await sentAfter(
      reports.requests,
      from,
      TERM.fullyQualifiedName ?? ''
    );

    expect(testCaseIndex(sent).length).toBeGreaterThan(0);

    for (const request of testCaseIndex(sent)) {
      expect(request.q).toContain(
        JSON.stringify({ match: { 'tags.tagFQN': TERM.fullyQualifiedName } })
      );
    }
  });

  test('the data product filter queries dataProducts.fullyQualifiedName', async () => {
    const { reports } = await openDashboard();
    const from = reports.requests.length;

    await applyFilter('dataProduct', DATA_PRODUCT.fullyQualifiedName ?? '');

    const sent = await sentAfter(
      reports.requests,
      from,
      DATA_PRODUCT.fullyQualifiedName ?? ''
    );

    expect(testCaseIndex(sent).length).toBeGreaterThan(0);

    for (const request of testCaseIndex(sent)) {
      expect(request.q).toContain(
        JSON.stringify({
          term: {
            'dataProducts.fullyQualifiedName': DATA_PRODUCT.fullyQualifiedName,
          },
        })
      );
    }
  });
});

/** The lists a card or slice opens, with nothing in them. */
const serveLinkTargets = () => {
  serveTestSuites([]);
  worker.use(
    http.get('/api/v1/dataQuality/dimensions', () =>
      HttpResponse.json(EMPTY_LIST)
    ),
    http.get('/api/v1/metadata/types/customProperties', () =>
      HttpResponse.json([])
    )
  );
};

describe('Data Quality dashboard links', suiteTimeout(150_000), () => {
  beforeEach(serveLinkTargets);

  test.each([
    ['Accuracy', 'Accuracy'],
    ['Completeness', 'Completeness'],
    ['Consistency', 'Consistency'],
    ['Integrity', 'Integrity'],
    ['SQL', 'SQL'],
    ['Uniqueness', 'Uniqueness'],
    ['Validity', 'Validity'],
    ['No Dimension', 'NoDimension'],
  ])(
    'the %s card opens the test cases of that dimension',
    async (title, dimension) => {
      await openDashboard();

      await userEvent.click(
        byTestId('status-data-widget').filter({
          has: byTestId('status-title').filter({ hasText: title }),
        })
      );

      await expect.poll(currentUrl).toMatch(/^\/data-quality\/test-cases\?/);

      const params = new URLSearchParams(currentUrl().split('?')[1]);

      expect(params.get('dataQualityDimension')).toBe(dimension);
      // The card keeps the dashboard's date range.
      expect(params.get('lastRunRange[startTs]')).not.toBeNull();
    }
  );

  test('the Unhealthy slice opens the failed and aborted test cases', async () => {
    await openDashboard();

    // Healthy 1 of 3 runs from the top to 120°; Unhealthy fills the rest.
    await clickPieAt(PIE_CHARTS.health, 240);

    await expect.poll(currentUrl).toMatch(/^\/data-quality\/test-cases\?/);

    expect(
      new URLSearchParams(currentUrl().split('?')[1]).getAll('testCaseStatus[]')
    ).toEqual([TestCaseStatus.Failed, TestCaseStatus.Aborted]);
  });

  test.each([
    [TestCaseStatus.Success, 60],
    [TestCaseStatus.Failed, 180],
    [TestCaseStatus.Aborted, 300],
  ])(
    'the %s slice of the test case results opens those test cases',
    async (status, angle) => {
      await openDashboard();

      await clickPieAt(PIE_CHARTS.result, angle);

      await expect.poll(currentUrl).toMatch(/^\/data-quality\/test-cases\?/);

      expect(
        new URLSearchParams(currentUrl().split('?')[1]).get('testCaseStatus')
      ).toBe(status);
    }
  );

  test('the Covered slice opens the test suites', async () => {
    await openDashboard();

    // Covered 3 of 6 is the right half.
    await clickPieAt(PIE_CHARTS.coverage, 90);

    await expect.poll(currentUrl).toMatch(/^\/data-quality\/test-suites/);
  });

  test('the Not run slice opens the test suites', async () => {
    await openDashboard();

    // 1 of 6 has a test suite but no result: the arc from 180 to 240 degrees.
    await clickPieAt(PIE_CHARTS.coverage, 210);

    await expect.poll(currentUrl).toMatch(/^\/data-quality\/test-suites/);
  });

  test('the Not covered slice opens Explore on tables without a test suite', async () => {
    await openDashboard();

    await clickPieAt(PIE_CHARTS.coverage, 300);

    await expect.poll(currentUrl).toMatch(/^\/explore\/tables\?/);

    const quickFilter = JSON.parse(
      new URLSearchParams(currentUrl().split('?')[1]).get('quickFilter') ?? '{}'
    );

    expect(quickFilter.query.bool.must_not).toEqual([
      { exists: { field: 'testSuite.id' } },
    ]);
    await expect
      .element(byTestId('remove-chip-entityType.keyword-table'))
      .toBeVisible();
  });
});

describe(
  'Incident chips on the table Data Quality tab',
  suiteTimeout(150_000),
  () => {
    test('a failed test shows Failed with its incident Assigned or Resolved', async () => {
      const assigned = makeTestCase(1, { status: TestCaseStatus.Failed });
      const resolved = makeTestCase(2, { status: TestCaseStatus.Failed });
      queryClient.clear();
      serveDataQualityReport();
      serveTableProfile();
      serveTestCases([
        {
          ...assigned,
          incidentStatus: makeIncident(
            assigned,
            TestCaseResolutionStatusTypes.Assigned,
            {
              testCaseResolutionStatusDetails: {
                assignee: { id: OWNER.id, type: 'user', name: OWNER.name },
              },
            }
          ),
        },
        {
          ...resolved,
          incidentStatus: makeIncident(
            resolved,
            TestCaseResolutionStatusTypes.Resolved
          ),
        },
      ]);
      await mountEntityPage(entityConfig('Table'), ADMIN);

      await userEvent.click(byTestId('profiler'));
      await userEvent.click(byTestId('data-quality'));

      for (const [testCase, incident] of [
        [assigned, 'Assigned'],
        [resolved, 'Resolved'],
      ] as const) {
        await expect
          .element(byTestId(`status-badge-${testCase.name}`), {
            timeout: scaled(30_000),
          })
          .toHaveTextContent('Failed');
        await expect
          .element(byTestId(`${testCase.name}-status`))
          .toHaveTextContent(incident);
      }

      await networkIdle();
    });
  }
);

describe(
  'Data Observability tab of a certification tag',
  suiteTimeout(150_000),
  () => {
    test('filters the dashboard by certification.tagLabel.tagFQN, not tags.tagFQN', async () => {
      const certification = classificationOf('Certification', 3);
      const tag = tagOf(certification, 'PwGold', 3);
      serveTagPage(tag, certification, ADMIN);
      const reports = serveDashboardReports();
      await renderApp(`/tag/${tag.fullyQualifiedName}/data_observability`);

      await expect
        .element(byTestId('dq-dashboard-container'), {
          timeout: scaled(60_000),
        })
        .toBeVisible();

      await waitForWidgets();
      await networkIdle();

      const scoped = reports.requests.filter(({ q }) =>
        q?.includes(tag.fullyQualifiedName ?? '')
      );

      expect(new Set(scoped.map(({ index }) => index))).toEqual(
        new Set(['table', 'testCase'])
      );

      for (const request of scoped) {
        expect(request.q).toContain('certification.tagLabel.tagFQN');
        expect(request.q).not.toContain('tags.tagFQN');
      }
    });
  }
);

const openAiDashboard = async () => {
  serveShellChrome();
  servePersona(ADMIN);
  servePickers();
  const reports = serveDataQualityReport(dashboardReport);
  await renderAiApp('/observability/data-quality/dashboard');

  await expect
    .element(page.getByTestId('dq-filter-bar'), { timeout: scaled(60_000) })
    .toBeVisible();

  await waitForWidgets();

  return reports;
};

describe('Data Quality dashboard in AI mode', () => {
  test(
    'the three Data Health cards share one height',
    async () => {
      await openAiDashboard();

      // Test Case Results carries a third legend row (Aborted), which made it
      // taller than its neighbours when each card sized to its content.
      await expect
        .element(page.getByTestId('legend-count-aborted'))
        .toBeVisible();

      const heights = page
        .getByCSS('.data-quality-dashboard-pie-chart')
        .elements()
        .map((card) => Math.round(card.getBoundingClientRect().height));

      expect(heights).toHaveLength(3);
      expect(new Set(heights).size).toBe(1);
    },
    scaled(90_000)
  );

  test(
    'the owner picker closes once an owner is picked, and the reports filter by it',
    async () => {
      const [owner] = USERS;
      const reports = await openAiDashboard();
      const from = reports.length;

      await openPicker(
        page.getByTestId('search-dropdown-owner'),
        page.getByTestId('select-owner-tabs')
      );
      await userEvent.click(
        page
          .getByTestId('select-owner-tabs')
          .getByRole('tab', { name: 'Users' })
      );
      await userEvent.click(
        page.getByTestId('owner-option').filter({ hasText: owner.displayName })
      );

      await expect
        .element(page.getByTestId('select-owner-tabs'))
        .not.toBeInTheDocument();
      await expect
        .element(
          page
            .getByTestId('search-dropdown-owner')
            .getByTestId('filter-count-badge')
        )
        .toHaveTextContent('1');
      await expect
        .poll(() =>
          reports
            .slice(from)
            .some(({ q }) =>
              q?.includes(
                JSON.stringify({ term: { 'owners.name': owner.name } })
              )
            )
        )
        .toBe(true);
    },
    scaled(90_000)
  );
});
