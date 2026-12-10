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
import { http, HttpResponse, JsonBodyType } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { EntityType } from '../../../enums/entity.enum';
import { worker } from '../../../test/browser/msw';
import { renderWithApp } from '../../../test/browser/renderWithApp';
import { scaled } from '../../../test/browser/timeouts';
import EntityPopOverCard from './EntityPopOverCard';

const ALEC = {
  id: '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0401',
  type: 'user',
  name: 'alec_kane4',
  displayName: 'Alec Kane',
};
const TEST_CASE_FQN = 'svc.db.shop.dim_address.zip.zip_in_range';
const TEST_CASE_REF = {
  id: '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0402',
  type: 'testCase',
  name: 'zip_in_range',
  fullyQualifiedName: TEST_CASE_FQN,
};
const NOW = Date.now();
// View more shows only under a description the card clamps.
const LONG_DESCRIPTION =
  'Checks the shape of the data before it reaches the reports. '.repeat(6);

/** Records each request's query string. */
const serve = (route: string, body: JsonBodyType, status = 200) => {
  const requests: URLSearchParams[] = [];

  worker.use(
    http.get(route, ({ request }) => {
      requests.push(new URL(request.url).searchParams);

      return HttpResponse.json(body, { status });
    })
  );

  return requests;
};

const openCard = async (type: string, fqn: string) => {
  renderWithApp(
    <EntityPopOverCard entityFQN={fqn} entityType={type}>
      <a href="#entity">{fqn}</a>
    </EntityPopOverCard>,
    { url: '/', path: '/' }
  );
  await userEvent.hover(page.getByRole('link', { name: fqn }));

  await expect
    .element(page.getByTestId('context-card'), { timeout: scaled(5_000) })
    .toBeVisible();
};

const card = () => page.getByTestId('context-card');

const expectViewMore = (href: string) =>
  expect
    .element(page.getByTestId('context-card-view-more'))
    .toHaveAttribute('href', href);

/** Each entry is `Label:value`; the card draws the two in separate spans. */
const expectPills = async (pills: string[]) => {
  for (const text of pills.flatMap((pill) => pill.split(':'))) {
    await expect
      .element(page.getByTestId('context-card-pills'))
      .toHaveTextContent(text);
  }
};

const expectNoPills = () =>
  expect
    .element(page.getByTestId('context-card-pills'))
    .not.toBeInTheDocument();

const expectStatus = async (text: string, tone?: string) => {
  await expect
    .element(page.getByTestId('context-card-status'))
    .toHaveTextContent(text);

  if (tone) {
    await expect.element(card()).toHaveAttribute('data-tone', tone);
  }
};

describe('quality hover cards', () => {
  test('a failed test case: red, table › column, Expected, Found, Failed rows, Incident and Assignee', async () => {
    const requests = serve('/api/v1/dataQuality/testCases/name/:fqn', {
      id: '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0410',
      name: 'zip_in_range',
      fullyQualifiedName: TEST_CASE_FQN,
      entityLink: '<#E::table::svc.db.shop.dim_address::columns::zip>',
      testDefinition: { id: ALEC.id, type: 'testDefinition' },
      testSuite: { id: ALEC.id, type: 'testSuite' },
      parameterValues: [
        { name: 'minValue', value: '90001' },
        { name: 'maxValue', value: '96162' },
      ],
      testCaseResult: {
        timestamp: NOW - 40 * 60_000,
        testCaseStatus: 'Failed',
        testResultValue: [{ name: 'min', value: '1001' }],
        failedRows: 3,
      },
      incidentStatus: {
        testCaseResolutionStatusType: 'Assigned',
        testCaseResolutionStatusDetails: { assignee: ALEC },
      },
    });
    await openCard(EntityType.TEST_CASE, TEST_CASE_FQN);

    await expectStatus('Failed', 'error');

    await expect
      .element(page.getByTestId('context-card-status'))
      .toHaveTextContent('40 min. ago');
    await expect
      .element(page.getByTestId('context-card-path'))
      .toHaveTextContent('dim_address');
    await expect
      .element(page.getByTestId('context-card-path'))
      .toHaveTextContent('zip');

    await expectPills([
      'Expected:90,001 – 96,162',
      'Found:1,001',
      'Failed Rows:3',
      'Incident:Assigned',
    ]);

    await expect
      .element(page.getByTestId('context-card-row-assignee'))
      .toBeVisible();
    expect(requests.map((params) => params.get('fields'))).toEqual([
      'testCaseResult,incidentStatus',
    ]);
    expect(requests[0].get('include')).toBe('all');
  });

  test('a test case that never ran: the family wash, no status, pills or rows', async () => {
    const requests = serve('/api/v1/dataQuality/testCases/name/:fqn', {
      id: '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0411',
      name: 'not_run',
      entityLink: '<#E::table::svc.db.shop.orders>',
      testDefinition: { id: ALEC.id, type: 'testDefinition' },
      testSuite: { id: ALEC.id, type: 'testSuite' },
    });
    await openCard(EntityType.TEST_CASE, 'svc.db.shop.orders.not_run');

    await expect
      .element(page.getByTestId('context-card-title'))
      .toHaveTextContent('not_run');

    await expectNoPills();

    expect(page.getByTestId('context-card-status').query()).toBeNull();
    expect(page.getByTestId('context-card-rows').query()).toBeNull();
    await expect.element(card()).toHaveAttribute('data-family', 'quality');
    expect(card().element().hasAttribute('data-tone')).toBe(false);
    expect(requests).toHaveLength(1);
  });

  test("a table's test suite: amber, named after the table, pass rate, Tests and the pipeline's schedule", async () => {
    const requests = serve('/api/v1/dataQuality/testSuites/name/:fqn', {
      id: '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0420',
      name: 'svc.db.shop.dim_address.testSuite',
      description: LONG_DESCRIPTION,
      basic: true,
      basicEntityReference: {
        id: ALEC.id,
        type: 'table',
        fullyQualifiedName: 'svc.db.shop.dim_address',
      },
      summary: { total: 12, success: 10, failed: 2, aborted: 0 },
      pipelines: [
        {
          id: ALEC.id,
          type: 'ingestionPipeline',
          fullyQualifiedName: 'svc.dim_address_tests',
        },
      ],
    });
    const pipelineRequests = serve(
      '/api/v1/services/ingestionPipelines/name/:fqn',
      { airflowConfig: { scheduleInterval: '30 6 * * *' } }
    );
    await openCard(EntityType.TEST_SUITE, 'svc.db.shop.dim_address.testSuite');

    await expect
      .element(page.getByTestId('context-card-title'))
      .toHaveTextContent('dim_address tests');

    await expectStatus('2 of 12 failing', 'warning');

    await expect
      .element(page.getByTestId('context-card-progress'))
      .toHaveTextContent('Pass Rate');
    await expect
      .element(page.getByTestId('context-card-progress'))
      .toHaveTextContent('10 of 12 passed');
    await expect
      .element(page.getByRole('progressbar'))
      .toHaveAttribute('aria-valuenow', '10');

    await expectPills(['Tests:12', 'Schedule:At 06:30 AM']);

    await expectViewMore(
      '/table/svc.db.shop.dim_address/profiler/data-quality'
    );

    expect(requests[0].get('fields')).toBe('summary,pipelines');
    expect(pipelineRequests).toHaveLength(1);
  });

  test('a test suite that never ran: no status, no bar, no schedule request', async () => {
    const requests = serve('/api/v1/dataQuality/testSuites/name/:fqn', {
      id: '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0421',
      name: 'Logical',
      description: LONG_DESCRIPTION,
    });
    const pipelineRequests = serve(
      '/api/v1/services/ingestionPipelines/name/:fqn',
      {}
    );
    await openCard(EntityType.TEST_SUITE, 'Logical');

    await expect
      .element(page.getByTestId('context-card-title'))
      .toHaveTextContent('Logical');

    await expectNoPills();

    expect(page.getByTestId('context-card-status').query()).toBeNull();
    expect(page.getByTestId('context-card-progress').query()).toBeNull();
    expect(requests).toHaveLength(1);
    expect(pipelineRequests).toHaveLength(0);

    await expectViewMore('/test-suites/Logical');
  });

  test('an enabled test definition: green, Dimension, Data types, Platforms', async () => {
    const requests = serve('/api/v1/dataQuality/testDefinitions/name/:fqn', {
      id: '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0430',
      name: 'columnValuesToBeBetween',
      displayName: 'Column Values To Be Between',
      description: LONG_DESCRIPTION,
      enabled: true,
      dataQualityDimension: 'Accuracy',
      supportedDataTypes: ['INT', 'BIGINT', 'DOUBLE', 'STRING'],
      testPlatforms: ['OpenMetadata', 'dbt'],
    });
    await openCard(EntityType.TEST_DEFINITION, 'columnValuesToBeBetween');

    await expect
      .element(page.getByTestId('context-card-title'))
      .toHaveTextContent('Column Values To Be Between');

    await expectStatus('Enabled', 'success');
    await expectPills([
      'Dimension:Accuracy',
      'Data Types:INT, BIGINT +2',
      'Platforms:OpenMetadata, dbt',
    ]);

    expect(requests[0].get('include')).toBe('all');
    expect(page.getByTestId('context-card-view-more').query()).toBeNull();
  });

  test('a disabled test definition: a gray status, the family wash, no pills', async () => {
    serve('/api/v1/dataQuality/testDefinitions/name/:fqn', {
      id: '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0431',
      name: 'custom',
      enabled: false,
      testPlatforms: [],
    });
    await openCard(EntityType.TEST_DEFINITION, 'custom');

    await expectStatus('Disabled');
    await expectNoPills();

    expect(card().element().hasAttribute('data-tone')).toBe(false);
  });

  test('an assigned incident: amber since it opened, its severity, Failure, Assignee and Test case', async () => {
    const STATE_ID = '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0440';
    serve(`/api/v1/dataQuality/testCases/testCaseIncidentStatus/stateId/:id`, {
      data: [
        {
          stateId: STATE_ID,
          timestamp: NOW - 40 * 60_000,
          testCaseResolutionStatusType: 'New',
          testCaseReference: TEST_CASE_REF,
          failureSummary: '3 rows out of range',
        },
        {
          stateId: STATE_ID,
          timestamp: NOW - 5 * 60_000,
          testCaseResolutionStatusType: 'Assigned',
          severity: 'Severity2',
          testCaseReference: TEST_CASE_REF,
          testCaseResolutionStatusDetails: { assignee: ALEC },
        },
      ],
      paging: { total: 2 },
    });
    await openCard(EntityType.INCIDENT, STATE_ID);

    await expect
      .element(page.getByTestId('context-card-title'))
      .toHaveTextContent('zip_in_range Failed');

    await expectStatus('Assigned', 'warning');

    await expect
      .element(page.getByTestId('context-card-status'))
      .toHaveTextContent('40 min. ago');
    await expect
      .element(page.getByTestId('context-card-visual'))
      .toHaveTextContent('Severity 2');

    await expectPills(['Failure:3 rows out of range']);

    await expect
      .element(page.getByTestId('context-card-row-assignee'))
      .toBeVisible();
    await expect
      .element(page.getByTestId('context-card-row-test-case'))
      .toHaveTextContent('zip_in_range');
  });

  test('a new incident with nothing else: red, no severity, pills or assignee', async () => {
    const STATE_ID = '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0441';
    serve(`/api/v1/dataQuality/testCases/testCaseIncidentStatus/stateId/:id`, {
      data: [
        {
          stateId: STATE_ID,
          timestamp: NOW - 60_000,
          testCaseResolutionStatusType: 'New',
          testCaseReference: TEST_CASE_REF,
        },
      ],
      paging: { total: 1 },
    });
    await openCard(EntityType.INCIDENT, STATE_ID);

    await expectStatus('New', 'error');
    await expectNoPills();

    expect(page.getByTestId('context-card-visual').query()).toBeNull();
    expect(page.getByTestId('context-card-row-assignee').query()).toBeNull();
  });

  test('an incident that cannot be read is named "Incident", never its stateId', async () => {
    const STATE_ID = '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0442';
    serve(
      '/api/v1/dataQuality/testCases/testCaseIncidentStatus/stateId/:id',
      { code: 403, message: 'denied' },
      403
    );
    await openCard(EntityType.INCIDENT, STATE_ID);

    await expect
      .element(page.getByTestId('context-card-title'))
      .toHaveTextContent('Incident');

    expect(
      page.getByTestId('context-card-title').element()
    ).not.toHaveTextContent(STATE_ID);
  });

  test('a KPI behind target: amber, a 62% amber ring, Target and Ends', async () => {
    const requests = serve('/api/v1/kpi/name/:fqn', {
      id: '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0450',
      name: 'description-coverage',
      displayName: 'Description coverage',
      description: '',
      dataInsightChart: { id: ALEC.id, type: 'dataInsightChart' },
      metricType: 'PERCENTAGE',
      targetValue: 80,
      startDate: 0,
      endDate: Date.UTC(2099, 11, 31),
      kpiResult: {
        timestamp: NOW - 60 * 60_000,
        targetResult: [{ name: 'coverage', value: '62', targetMet: false }],
      },
    });
    await openCard(EntityType.KPI, 'description-coverage');

    await expect
      .element(page.getByTestId('context-card-title'))
      .toHaveTextContent('Description coverage');

    await expectStatus('Behind target', 'warning');

    await expect
      .element(page.getByTestId('context-card-progress'))
      .toHaveTextContent('62%');

    await expectPills(['Target:80%', 'Ends:Dec 31, 2099']);

    await expect
      .element(page.getByRole('progressbar', { name: '62%' }))
      .toHaveAttribute('aria-valuenow', '62');

    expect(
      page.getByRole('progressbar').element().querySelectorAll('circle')[1]
    ).toHaveClass('tw:stroke-fg-warning-primary');
    expect(requests[0].get('fields')).toBe('kpiResult');
  });

  test('a KPI with no result yet: no status and no bar', async () => {
    serve('/api/v1/kpi/name/:fqn', {
      id: '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0451',
      name: 'new-kpi',
      description: '',
      dataInsightChart: { id: ALEC.id, type: 'dataInsightChart' },
      metricType: 'NUMBER',
      targetValue: 1500,
      startDate: 0,
      endDate: Date.UTC(2099, 0, 1),
    });
    await openCard(EntityType.KPI, 'new-kpi');

    await expectPills(['Target:1,500']);

    expect(page.getByTestId('context-card-status').query()).toBeNull();
    expect(page.getByTestId('context-card-progress').query()).toBeNull();
  });

  test('an enabled alert: green, Trigger, each destination once, Filters', async () => {
    const requests = serve('/api/v1/events/subscriptions/name/:fqn', {
      id: '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0460',
      name: 'failed-tests',
      displayName: 'Failed tests to #data-quality',
      description: LONG_DESCRIPTION,
      alertType: 'Observability',
      enabled: true,
      filteringRules: { resources: ['testCase'] },
      input: { filters: [{ name: 'a' }, { name: 'b' }] },
      destinations: [
        { category: 'External', type: 'Slack' },
        { category: 'Owners', type: 'Email' },
        { category: 'Admins', type: 'Email' },
      ],
    });
    await openCard(EntityType.EVENT_SUBSCRIPTION, 'failed-tests');

    await expect
      .element(page.getByTestId('context-card-title'))
      .toHaveTextContent('Failed tests to #data-quality');

    await expectStatus('Enabled', 'success');
    await expectPills([
      'Trigger:Test case',
      'Destinations:Slack, Email',
      'Filters:2',
    ]);

    await expectViewMore('/observability/alert/failed-tests/configuration');

    expect(requests[0].get('fields')).toBe('filteringRules');
  });

  test('a disabled alert with no destinations: gray, only its trigger', async () => {
    serve('/api/v1/events/subscriptions/name/:fqn', {
      id: '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0461',
      name: 'quiet',
      alertType: 'Notification',
      enabled: false,
      destinations: [],
      filteringRules: { resources: ['all'] },
    });
    await openCard(EntityType.EVENT_SUBSCRIPTION, 'quiet');

    await expectStatus('Disabled');
    await expectPills(['Trigger:All']);

    await expect
      .element(page.getByTestId('context-card-pills'))
      .not.toHaveTextContent('Destinations');
  });

  test('a system Data Insights chart: its name in words and a Data Insights badge, with no request', async () => {
    const requests: string[] = [];
    worker.events.on('request:start', ({ request }) => {
      requests.push(request.url);
    });
    await openCard(EntityType.DATA_INSIGHT_CUSTOM_CHART, 'assets_with_owners');

    await expect
      .element(page.getByTestId('context-card-title'))
      .toHaveTextContent('Assets with owners');
    await expect
      .element(page.getByRole('img', { name: 'Data Insight Chart' }))
      .toBeVisible();
    await expect
      .element(page.getByTestId('context-card-visual'))
      .toHaveTextContent('Data Insights');
    await expect.element(card()).toHaveAttribute('data-family', 'quality');

    expect(requests.filter((url) => url.includes('dataInsights'))).toEqual([]);

    worker.events.removeAllListeners('request:start');
  });

  test('a custom chart keeps its name and is badged Custom', async () => {
    await openCard(
      EntityType.DATA_INSIGHT_CUSTOM_CHART,
      'Owner coverage by team'
    );

    await expect
      .element(page.getByTestId('context-card-title'))
      .toHaveTextContent('Owner coverage by team');
    await expect
      .element(page.getByTestId('context-card-visual'))
      .toHaveTextContent('Custom');
    expect(page.getByTestId('context-card-pills').query()).toBeNull();
  });
});
