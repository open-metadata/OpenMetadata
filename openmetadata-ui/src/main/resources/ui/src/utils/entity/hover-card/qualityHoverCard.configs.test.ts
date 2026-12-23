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
import type { TFunction } from 'i18next';
import { EntityType } from '../../../enums/entity.enum';
import { Kpi, KpiTargetType } from '../../../generated/dataInsight/kpi/kpi';
import {
  AlertType,
  EventSubscription,
  SubscriptionCategory,
  SubscriptionType,
} from '../../../generated/events/eventSubscription';
import { TestCase, TestCaseStatus } from '../../../generated/tests/testCase';
import {
  Severities,
  TestCaseResolutionStatus,
  TestCaseResolutionStatusTypes,
} from '../../../generated/tests/testCaseResolutionStatus';
import {
  TestDefinition,
  TestPlatform,
} from '../../../generated/tests/testDefinition';
import type { TestSuite } from '../../../generated/tests/testSuite';
import { getAlertsFromName } from '../../../rest/alertsAPI';
import { getListTestCaseIncidentByStateId } from '../../../rest/incidentManagerAPI';
import { getIngestionPipelineByFqn } from '../../../rest/ingestionPipelineAPI';
import { getKPIByName } from '../../../rest/KpiAPI';
import {
  getTestCaseByFqn,
  getTestDefinitionByName,
  getTestSuiteByName,
} from '../../../rest/testAPI';
import { HOVER_CARD_CONFIGS } from './hoverCard.configs';
import { HOVER_CARD_FAMILY_BY_TYPE } from './hoverCard.constants';
import type { HoverCardView } from './hoverCard.types';
import { getHoverCardViewMoreHref } from './hoverCardViewMore.utils';
import {
  ALERT_HOVER_CARD_CONFIG,
  DATA_INSIGHT_CHART_HOVER_CARD_CONFIG,
  INCIDENT_HOVER_CARD_CONFIG,
  KPI_HOVER_CARD_CONFIG,
  TEST_CASE_HOVER_CARD_CONFIG,
  TEST_DEFINITION_HOVER_CARD_CONFIG,
  TEST_SUITE_HOVER_CARD_CONFIG,
  toIncidentHoverCardEntity,
  type DataInsightChartHoverCardEntity,
} from './qualityHoverCard.configs';

jest.mock('../../../rest/alertsAPI', () => ({ getAlertsFromName: jest.fn() }));
jest.mock('../../../rest/incidentManagerAPI', () => ({
  getListTestCaseIncidentByStateId: jest.fn(),
}));
jest.mock('../../../rest/ingestionPipelineAPI', () => ({
  getIngestionPipelineByFqn: jest.fn(),
}));
jest.mock('../../../rest/KpiAPI', () => ({ getKPIByName: jest.fn() }));
jest.mock('../../../rest/testAPI', () => ({
  getTestCaseByFqn: jest.fn(),
  getTestDefinitionByName: jest.fn(),
  getTestSuiteByName: jest.fn(),
}));
jest.mock('../../date-time/DateTimeUtils', () => ({
  ...jest.requireActual('../../date-time/DateTimeUtils'),
  ensureCronstrueLoaded: jest.fn().mockResolvedValue(undefined),
  getCronDescription: jest.fn((cron: string) => `cron:${cron}`),
}));

// Keys stay readable, with their interpolation values.
const t = ((key: string, options?: Record<string, unknown>) =>
  options ? `${key}${JSON.stringify(options)}` : key) as unknown as TFunction;

const pillValues = (view: HoverCardView) =>
  Object.fromEntries(view.pills.map((pill) => [pill.id, pill.value]));

const ALEC = {
  id: 'u1',
  type: 'user',
  name: 'alec_kane',
  displayName: 'Alec Kane',
};
const TEST_CASE_REF = {
  id: 'tc1',
  type: 'testCase',
  name: 'zip_in_range',
  fullyQualifiedName: 'svc.db.shop.dim_address.zip.zip_in_range',
};

const QUALITY_TYPES = [
  EntityType.TEST_CASE,
  EntityType.TEST_SUITE,
  EntityType.TEST_DEFINITION,
  EntityType.INCIDENT,
  EntityType.KPI,
  EntityType.EVENT_SUBSCRIPTION,
  EntityType.DATA_INSIGHT_CUSTOM_CHART,
];

describe('quality hover-card configs', () => {
  beforeEach(() => jest.clearAllMocks());

  it('registers seven types in the quality family; the legacy Data Insight chart takes the family alone', () => {
    for (const type of QUALITY_TYPES) {
      expect(HOVER_CARD_CONFIGS[type]).toBeDefined();
      expect(HOVER_CARD_FAMILY_BY_TYPE[type]).toBe('quality');
    }

    expect(HOVER_CARD_CONFIGS[EntityType.DATA_INSIGHT_CHART]).toBeUndefined();
    expect(HOVER_CARD_FAMILY_BY_TYPE[EntityType.DATA_INSIGHT_CHART]).toBe(
      'quality'
    );
  });

  describe('test case', () => {
    const FAILED: TestCase = {
      name: 'zip_in_range',
      fullyQualifiedName: TEST_CASE_REF.fullyQualifiedName,
      entityLink: '<#E::table::svc.db.shop.dim_address::columns::zip>',
      testDefinition: { id: 'd1', type: 'testDefinition' },
      testSuite: { id: 's1', type: 'testSuite' },
      parameterValues: [
        { name: 'minValue', value: '90001' },
        { name: 'maxValue', value: '96162' },
      ],
      testCaseResult: {
        timestamp: 1_765_000_000_000,
        testCaseStatus: TestCaseStatus.Failed,
        testResultValue: [{ name: 'min', value: '1001' }],
        failedRows: 3,
      },
      incidentStatus: {
        testCaseResolutionStatusType: TestCaseResolutionStatusTypes.Assigned,
        testCaseResolutionStatusDetails: { assignee: ALEC },
      },
    };

    it('full: Failed with its time, table › column, Expected, Found in red, Failed rows, Incident, Assignee', () => {
      const view = TEST_CASE_HOVER_CARD_CONFIG.toCard(
        FAILED,
        FAILED.fullyQualifiedName ?? '',
        t
      );

      expect(view.status).toEqual({
        status: 'error',
        label: 'label.failed',
        time: 1_765_000_000_000,
      });
      expect(view.tintByStatus).toBe(true);
      expect(view.path).toEqual(['dim_address', 'zip']);
      expect(pillValues(view)).toEqual({
        expected: '90,001 – 96,162',
        found: '1,001',
        'failed-rows': 3,
        incident: 'label.assigned',
      });
      expect(view.pills.find((pill) => pill.id === 'found')?.tone).toBe(
        'error'
      );
      expect(view.rows).toEqual([
        {
          kind: 'people',
          id: 'assignee',
          label: 'label.assignee',
          people: [ALEC],
        },
      ]);
    });

    it('a queued run has no found value yet, and a passing run is not red', () => {
      const queued = TEST_CASE_HOVER_CARD_CONFIG.toCard(
        {
          ...FAILED,
          testCaseResult: {
            timestamp: 1,
            testCaseStatus: TestCaseStatus.Queued,
          },
        },
        'fqn',
        t
      );
      const passed = TEST_CASE_HOVER_CARD_CONFIG.toCard(
        {
          ...FAILED,
          testCaseResult: {
            ...FAILED.testCaseResult,
            timestamp: 1,
            testCaseStatus: TestCaseStatus.Success,
          },
        },
        'fqn',
        t
      );

      expect(queued.status?.status).toBe('gray');
      expect(pillValues(queued).found).toBeUndefined();
      expect(passed.status?.label).toBe('label.passed');
      expect(passed.pills.find((pill) => pill.id === 'found')?.tone).toBe(
        undefined
      );
    });

    it('sparse: never run, no incident: no status and no values', () => {
      const view = TEST_CASE_HOVER_CARD_CONFIG.toCard(
        {
          name: 'not_run',
          entityLink: '<#E::table::svc.db.shop.orders>',
          testDefinition: { id: 'd1', type: 'testDefinition' },
          testSuite: { id: 's1', type: 'testSuite' },
        },
        'svc.db.shop.orders.not_run',
        t
      );

      expect(view.status).toBeUndefined();
      expect(view.path).toEqual(['orders']);
      expect(pillValues(view)).toEqual({ incident: undefined });
      expect(view.rows[0]).toEqual(expect.objectContaining({ people: [] }));
    });

    it('reads the result and incident, deleted ones too', async () => {
      await TEST_CASE_HOVER_CARD_CONFIG.fetch?.(
        'a.b',
        TEST_CASE_HOVER_CARD_CONFIG.fields
      );

      expect(getTestCaseByFqn).toHaveBeenCalledWith('a.b', {
        fields: ['testCaseResult', 'incidentStatus'],
        include: 'all',
      });
    });
  });

  describe('test suite', () => {
    const SUITE: TestSuite = {
      name: 'svc.db.shop.dim_address.testSuite',
      basic: true,
      basicEntityReference: {
        id: 't1',
        type: 'table',
        fullyQualifiedName: 'svc.db.shop.dim_address',
      },
      summary: { total: 12, success: 10, failed: 2, aborted: 0 },
      testCaseResultSummary: [
        { testCaseName: 'a', timestamp: 100 },
        { testCaseName: 'b', timestamp: 300 },
      ],
      pipelines: [
        {
          id: 'p1',
          type: 'ingestionPipeline',
          fullyQualifiedName: 'svc.dim_address_tests',
        },
      ],
    };

    it('full: "2 of 12 failing" in amber with the newest run, the pass rate, Tests, named after its table', () => {
      const view = TEST_SUITE_HOVER_CARD_CONFIG.toCard(SUITE, SUITE.name, t);

      expect(view.title).toBe('message.entity-tests{"entity":"dim_address"}');
      expect(view.status).toEqual({
        status: 'warning',
        label: 'message.count-of-total-failing{"count":2,"total":12}',
        time: 300,
      });
      expect(view.progress).toEqual({
        id: 'pass-rate',
        label: 'label.pass-rate',
        value: 10,
        max: 12,
        valueText: 'message.count-of-total-passed{"count":10,"total":12}',
        tone: 'success',
      });
      expect(pillValues(view)).toEqual({ tests: 12 });
    });

    it('all passing is green; a suite that never ran has no line and no bar', () => {
      const green = TEST_SUITE_HOVER_CARD_CONFIG.toCard(
        { name: 'Logical', summary: { total: 3, success: 3 } },
        'Logical',
        t
      );
      const never = TEST_SUITE_HOVER_CARD_CONFIG.toCard(
        { name: 'Empty' },
        'Empty',
        t
      );

      expect(green.title).toBe('Logical');
      expect(green.status?.status).toBe('success');
      expect(never.status).toBeUndefined();
      expect(never.progress).toBeUndefined();
    });

    it("View more opens a table's own suite on the table, a logical suite on its page", () => {
      expect(
        TEST_SUITE_HOVER_CARD_CONFIG.viewMoreHref?.(SUITE.name, SUITE)
      ).toBe('/table/svc.db.shop.dim_address/profiler/data-quality');
      expect(
        TEST_SUITE_HOVER_CARD_CONFIG.viewMoreHref?.('Logical', {
          name: 'Logical',
        })
      ).toBe('/test-suites/Logical');
      expect(
        TEST_SUITE_HOVER_CARD_CONFIG.viewMoreHref?.(SUITE.name)
      ).toBeUndefined();
    });

    it('reads the schedule from its pipeline, and has none without one', async () => {
      (getIngestionPipelineByFqn as jest.Mock).mockResolvedValue({
        airflowConfig: { scheduleInterval: '30 6 * * *' },
      });
      const fact = TEST_SUITE_HOVER_CARD_CONFIG.liveFacts?.[0];

      await expect(fact?.load(SUITE, SUITE.name, t)).resolves.toEqual({
        pills: [
          {
            id: 'schedule',
            label: 'label.schedule',
            value: 'cron:30 6 * * * (UTC)',
            tone: undefined,
          },
        ],
      });
      expect(getIngestionPipelineByFqn).toHaveBeenCalledWith(
        'svc.dim_address_tests'
      );
      expect(fact?.load({ name: 'x' }, 'x', t)).toBeNull();
    });

    it("names the zone its pipeline's schedule stores", async () => {
      (getIngestionPipelineByFqn as jest.Mock).mockResolvedValue({
        airflowConfig: {
          scheduleInterval: '30 6 * * *',
          pipelineTimezone: 'Asia/Kolkata',
        },
      });
      const fact = TEST_SUITE_HOVER_CARD_CONFIG.liveFacts?.[0];

      await expect(fact?.load(SUITE, SUITE.name, t)).resolves.toEqual({
        pills: [
          {
            id: 'schedule',
            label: 'label.schedule',
            value: 'cron:30 6 * * * (UTC+05:30)',
            tone: undefined,
          },
        ],
      });
    });

    it('shows no schedule for a suite with several pipelines', () => {
      const pipeline = (fqn: string) => ({
        id: fqn,
        type: 'ingestionPipeline',
        fullyQualifiedName: fqn,
      });
      const fact = TEST_SUITE_HOVER_CARD_CONFIG.liveFacts?.[0];

      expect(
        fact?.load(
          { ...SUITE, pipelines: [pipeline('a'), pipeline('b')] },
          SUITE.name,
          t
        )
      ).toBeNull();
      expect(getIngestionPipelineByFqn).not.toHaveBeenCalled();
    });

    it('asks for the summary and pipelines', async () => {
      await TEST_SUITE_HOVER_CARD_CONFIG.fetch?.(
        'x',
        TEST_SUITE_HOVER_CARD_CONFIG.fields
      );

      expect(getTestSuiteByName).toHaveBeenCalledWith('x', {
        fields: 'summary,pipelines',
        include: 'all',
      });
    });
  });

  describe('test definition', () => {
    const DEFINITION: TestDefinition = {
      name: 'columnValuesToBeBetween',
      displayName: 'Column Values To Be Between',
      enabled: true,
      dataQualityDimension: 'Accuracy',
      supportedDataTypes: ['INT', 'BIGINT', 'DOUBLE', 'STRING'] as never,
      testPlatforms: [TestPlatform.OpenMetadata, TestPlatform.Dbt],
    };

    it('full: Enabled, Dimension, the first three data types and a count, Platforms', () => {
      const view = TEST_DEFINITION_HOVER_CARD_CONFIG.toCard(
        DEFINITION,
        DEFINITION.name,
        t
      );

      expect(view.title).toBe('Column Values To Be Between');
      expect(view.status).toEqual({
        status: 'success',
        label: 'label.enabled',
      });
      expect(pillValues(view)).toEqual({
        dimension: 'Accuracy',
        'data-types': 'INT, BIGINT +2',
        platforms: 'OpenMetadata, dbt',
      });
    });

    it('sparse: disabled, nothing else; and no View more (no page)', () => {
      const view = TEST_DEFINITION_HOVER_CARD_CONFIG.toCard(
        { name: 'custom', enabled: false, testPlatforms: [] },
        'custom',
        t
      );

      expect(view.status).toEqual({ status: 'gray', label: 'label.disabled' });
      expect(Object.values(pillValues(view)).filter(Boolean)).toEqual([]);
      expect(
        getHoverCardViewMoreHref(
          EntityType.TEST_DEFINITION,
          'custom',
          HOVER_CARD_CONFIGS[EntityType.TEST_DEFINITION]
        )
      ).toBeUndefined();
      expect(
        getHoverCardViewMoreHref(
          EntityType.INCIDENT,
          's1',
          HOVER_CARD_CONFIGS[EntityType.INCIDENT]
        )
      ).toBeUndefined();
    });

    it('reads the definition by name', async () => {
      await TEST_DEFINITION_HOVER_CARD_CONFIG.fetch?.(
        'custom',
        TEST_DEFINITION_HOVER_CARD_CONFIG.fields
      );

      expect(getTestDefinitionByName).toHaveBeenCalledWith('custom', {
        include: 'all',
      });
    });
  });

  describe('incident', () => {
    const OPENED: TestCaseResolutionStatus = {
      stateId: 's1',
      timestamp: 1_000,
      testCaseResolutionStatusType: TestCaseResolutionStatusTypes.New,
      testCaseReference: TEST_CASE_REF,
      failureSummary: '3 rows out of range',
    };
    const ASSIGNED: TestCaseResolutionStatus = {
      stateId: 's1',
      timestamp: 5_000,
      testCaseResolutionStatusType: TestCaseResolutionStatusTypes.Assigned,
      severity: Severities.Severity2,
      testCaseReference: TEST_CASE_REF,
      testCaseResolutionStatusDetails: { assignee: ALEC },
    };

    it('reads an incident as opened by its first record, in the state of its newest', () => {
      expect(toIncidentHoverCardEntity([ASSIGNED, OPENED])).toEqual({
        latest: ASSIGNED,
        openedAt: 1_000,
        failureSummary: '3 rows out of range',
      });
      expect(toIncidentHoverCardEntity([])).toBeNull();
    });

    it('full: "<test> Failed", Assigned since it opened, Severity 2, Failure, Assignee and Test case rows', () => {
      const view = INCIDENT_HOVER_CARD_CONFIG.toCard(
        toIncidentHoverCardEntity([OPENED, ASSIGNED]) as never,
        's1',
        t
      );

      expect(view.title).toBe('label.entity-failed{"entity":"zip_in_range"}');
      expect(view.typeLabel).toBe('label.incident');
      expect(view.path).toEqual([]);
      expect(view.status).toEqual({
        status: 'warning',
        label: 'label.assigned',
        time: 1_000,
      });
      expect(view.badges).toEqual([
        { id: 'severity', label: 'label.severity 2', color: 'error' },
      ]);
      expect(pillValues(view)).toEqual({ failure: '3 rows out of range' });
      expect(view.rows.map((row) => row.id)).toEqual(['assignee', 'test-case']);
    });

    it('sparse: a new incident with no severity, summary or assignee', () => {
      const view = INCIDENT_HOVER_CARD_CONFIG.toCard(
        toIncidentHoverCardEntity([
          { ...OPENED, failureSummary: undefined },
        ]) as never,
        's1',
        t
      );

      expect(view.status?.status).toBe('error');
      expect(view.badges).toBeUndefined();
      expect(pillValues(view)).toEqual({ failure: undefined });
    });

    it('reads its records by state id, and fails when there are none', async () => {
      (getListTestCaseIncidentByStateId as jest.Mock).mockResolvedValueOnce({
        data: [OPENED],
      });

      await expect(
        INCIDENT_HOVER_CARD_CONFIG.fetch?.('s1', '')
      ).resolves.toEqual(expect.objectContaining({ latest: OPENED }));

      (getListTestCaseIncidentByStateId as jest.Mock).mockResolvedValueOnce({
        data: [],
      });

      await expect(
        INCIDENT_HOVER_CARD_CONFIG.fetch?.('s2', '')
      ).rejects.toThrow('s2');
    });
  });

  describe('KPI', () => {
    const KPI: Kpi = {
      name: 'description-coverage',
      displayName: 'Description coverage',
      description: '',
      dataInsightChart: { id: 'c1', type: 'dataInsightChart' },
      metricType: KpiTargetType.Percentage,
      targetValue: 80,
      startDate: 0,
      endDate: Date.UTC(2099, 11, 31),
      kpiResult: {
        timestamp: 500,
        targetResult: [{ name: 'coverage', value: '62.4', targetMet: false }],
      },
    };

    it('full: Behind target, a 62% bar, Target 80%, Ends', () => {
      const view = KPI_HOVER_CARD_CONFIG.toCard(KPI, KPI.name, t);

      expect(view.status).toEqual({
        status: 'warning',
        label: 'label.behind-target',
        time: 500,
      });
      expect(view.progress).toEqual({
        id: 'progress',
        value: 62.4,
        max: 100,
        valueText: '62%',
        tone: 'warning',
        shape: 'circle',
      });
      expect(pillValues(view)).toEqual({
        target: '80%',
        ends: expect.stringContaining('2099'),
      });
    });

    it('met is green; past its end and unmet is red; a number KPI fills to its target', () => {
      const met = KPI_HOVER_CARD_CONFIG.toCard(
        {
          ...KPI,
          kpiResult: {
            timestamp: 1,
            targetResult: [{ name: 'x', value: '85', targetMet: true }],
          },
        },
        'k',
        t
      );
      const missed = KPI_HOVER_CARD_CONFIG.toCard(
        { ...KPI, endDate: 1 },
        'k',
        t
      );
      const count = KPI_HOVER_CARD_CONFIG.toCard(
        {
          ...KPI,
          metricType: KpiTargetType.Number,
          targetValue: 1500,
          kpiResult: {
            timestamp: 1,
            targetResult: [{ name: 'x', value: '1200', targetMet: false }],
          },
        },
        'k',
        t
      );

      expect(met.status?.label).toBe('label.target-met');
      expect(met.progress?.tone).toBe('success');
      expect(missed.status).toEqual(
        expect.objectContaining({ status: 'error', label: 'label.missed' })
      );
      expect(missed.progress?.tone).toBe('error');
      expect(count.progress).toEqual(
        expect.objectContaining({ value: 1200, max: 1500, valueText: '1,200' })
      );
      expect(pillValues(count).target).toBe('1,500');
    });

    it('sparse: no result yet, no line and no bar', () => {
      const view = KPI_HOVER_CARD_CONFIG.toCard(
        { ...KPI, kpiResult: undefined },
        'k',
        t
      );

      expect(view.status).toBeUndefined();
      expect(view.progress).toBeUndefined();
    });

    it('asks for its latest result', async () => {
      await KPI_HOVER_CARD_CONFIG.fetch?.('k', KPI_HOVER_CARD_CONFIG.fields);

      expect(getKPIByName).toHaveBeenCalledWith('k', { fields: 'kpiResult' });
    });
  });

  describe('alert', () => {
    const ALERT: EventSubscription = {
      id: 'a1',
      name: 'failed-tests',
      displayName: 'Failed tests to #data-quality',
      alertType: AlertType.Observability,
      enabled: true,
      filteringRules: { resources: ['testCase'] },
      input: {
        filters: [{ name: 'filterByTestResult' }, { name: 'filterByOwner' }],
      },
      destinations: [
        {
          category: SubscriptionCategory.External,
          type: SubscriptionType.Slack,
        },
        { category: SubscriptionCategory.Owners, type: SubscriptionType.Email },
        { category: SubscriptionCategory.Admins, type: SubscriptionType.Email },
      ],
    };

    it('full: Enabled, Trigger, each destination once, Filters', () => {
      const view = ALERT_HOVER_CARD_CONFIG.toCard(ALERT, ALERT.name, t);

      expect(view.title).toBe('Failed tests to #data-quality');
      expect(view.status).toEqual({
        status: 'success',
        label: 'label.enabled',
      });
      expect(pillValues(view)).toEqual({
        trigger: 'label.test-case',
        destinations: 'label.slack, label.email',
        filters: 2,
      });
    });

    it('sparse: disabled, listening to everything, no destinations or filters', () => {
      const view = ALERT_HOVER_CARD_CONFIG.toCard(
        {
          id: 'a2',
          name: 'all',
          alertType: AlertType.Notification,
          enabled: false,
          destinations: [],
          filteringRules: { resources: ['all'] },
        },
        'all',
        t
      );

      expect(view.status?.status).toBe('gray');
      expect(pillValues(view)).toEqual({
        trigger: 'label.all',
        destinations: undefined,
        filters: undefined,
      });
    });

    it('View more waits for the alert, then opens the page its type lives on', () => {
      expect(ALERT_HOVER_CARD_CONFIG.viewMoreHref?.('x')).toBeUndefined();
      expect(ALERT_HOVER_CARD_CONFIG.viewMoreHref?.('x', ALERT)).toContain(
        'observability/alert/x'
      );
      expect(
        ALERT_HOVER_CARD_CONFIG.viewMoreHref?.('x', {
          ...ALERT,
          alertType: AlertType.Notification,
        })
      ).toContain('notifications');
    });

    it('asks for the filtering rules', async () => {
      await ALERT_HOVER_CARD_CONFIG.fetch?.(
        'x',
        ALERT_HOVER_CARD_CONFIG.fields
      );

      expect(getAlertsFromName).toHaveBeenCalledWith('x', {
        fields: 'filteringRules',
      });
    });
  });

  describe('data insight chart', () => {
    it('a system chart: its name in words and a Data Insights badge, with no request', async () => {
      const chart = (await DATA_INSIGHT_CHART_HOVER_CARD_CONFIG.fetch?.(
        'assets_with_owners',
        ''
      )) as DataInsightChartHoverCardEntity;
      const view = DATA_INSIGHT_CHART_HOVER_CARD_CONFIG.toCard(
        chart,
        'assets_with_owners',
        t
      );

      expect(view.title).toBe('Assets with owners');
      expect(view.path).toEqual([]);
      expect(view.badges).toEqual([
        { id: 'source', label: 'label.data-insight-plural', color: 'blue' },
      ]);
      expect(view.pills).toEqual([]);
      expect(
        getHoverCardViewMoreHref(
          EntityType.DATA_INSIGHT_CUSTOM_CHART,
          'assets_with_owners',
          HOVER_CARD_CONFIGS[EntityType.DATA_INSIGHT_CUSTOM_CHART]
        )
      ).toBeUndefined();
    });

    it.each([
      [
        'percentage_of_data_asset_with_description_kpi',
        'Percentage of data asset with description KPI',
      ],
      ['assets_with_pii', 'Assets with PII'],
      ['pipeline_status_live', 'Pipeline status live'],
    ])(
      'the system chart %s, which a KPI or the server names, is Data Insights',
      async (name, title) => {
        const chart = (await DATA_INSIGHT_CHART_HOVER_CARD_CONFIG.fetch?.(
          name,
          ''
        )) as DataInsightChartHoverCardEntity;
        const view = DATA_INSIGHT_CHART_HOVER_CARD_CONFIG.toCard(
          chart,
          name,
          t
        );

        expect(view.title).toBe(title);
        expect(view.badges?.[0].label).toBe('label.data-insight-plural');
      }
    );

    it('a custom chart keeps its name and is badged Custom', async () => {
      const chart = (await DATA_INSIGHT_CHART_HOVER_CARD_CONFIG.fetch?.(
        'Owner coverage by team',
        ''
      )) as DataInsightChartHoverCardEntity;
      const view = DATA_INSIGHT_CHART_HOVER_CARD_CONFIG.toCard(
        chart,
        'Owner coverage by team',
        t
      );

      expect(view.title).toBe('Owner coverage by team');
      expect(view.badges).toEqual([
        { id: 'source', label: 'label.custom', color: 'gray' },
      ]);
    });
  });
});
