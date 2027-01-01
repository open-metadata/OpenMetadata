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
import type { ContextCardPill } from '@openmetadata/ui-core-components';
import type { TFunction } from 'i18next';
import {
  compact,
  isNil,
  lowerCase,
  maxBy,
  minBy,
  startCase,
  uniq,
  upperFirst,
} from 'lodash';
import { NO_VALUE } from '../../../components/Database/Profiler/TestSummary/TestSummary.constants';
import { INCIDENT_STATUS_CONFIG } from '../../../components/DataQuality/IncidentManager/IncidentManagerPageHeader/TestCaseLastRunBanner.constants';
import {
  formatExpectation,
  formatFound,
  getRunExpectation,
} from '../../../components/DataQuality/IncidentManager/RunDetailsCard/RunDetailsCard.utils';
import { getSeverityLabel } from '../../../components/DataQuality/IncidentManager/Severity/Severity.utils';
import { DEFAULT_PIPELINE_TIMEZONE } from '../../../constants/Schedular.constants';
import { SystemChartType } from '../../../enums/DataInsight.enum';
import { EntityType } from '../../../enums/entity.enum';
import { DataInsightChart } from '../../../generated/api/dataInsight/kpi/createKpiRequest';
import { Kpi, KpiTargetType } from '../../../generated/dataInsight/kpi/kpi';
import {
  AlertType,
  EventSubscription,
  SubscriptionType,
} from '../../../generated/events/eventSubscription';
import { TestCase, TestCaseStatus } from '../../../generated/tests/testCase';
import type { TestCaseResolutionStatus } from '../../../generated/tests/testCaseResolutionStatus';
import type { TestDefinition } from '../../../generated/tests/testDefinition';
import type { TestSuite } from '../../../generated/tests/testSuite';
import { Include } from '../../../generated/type/include';
import { getAlertsFromName } from '../../../rest/alertsAPI';
import { getListTestCaseIncidentByStateId } from '../../../rest/incidentManagerAPI';
import { getIngestionPipelineByFqn } from '../../../rest/ingestionPipelineAPI';
import { getKPIByName } from '../../../rest/KpiAPI';
import {
  getTestCaseByFqn,
  getTestDefinitionByName,
  getTestSuiteByName,
} from '../../../rest/testAPI';
import {
  ensureCronstrueLoaded,
  formatDate,
  getCronDescription,
  withScheduleTimezone,
} from '../../date-time/DateTimeUtils';
import { getEntityName } from '../../EntityNameUtils';
import { getColumnNameFromEntityLink } from '../../EntityPureUtils';
import { getEntityFQN } from '../../FeedUtilsPure';
import { getNameFromFQN } from '../../FqnUtils';
import {
  getNotificationAlertDetailsPath,
  getObservabilityAlertDetailsPath,
} from '../../RouterUtils';
import { getSettingsLink } from '../../SettingsModalLinkUtils';
import { getTestSuiteDetailsPath } from '../../TestSuiteUtils';
import type {
  HoverCardConfig,
  HoverCardProgress,
  HoverCardRow,
  HoverCardStatus,
  HoverCardView,
} from './hoverCard.types';
import {
  getHoverCardTypeLabel,
  getMinimalHoverCardView,
  HoverCardEntityFields,
  toPill,
} from './hoverCard.utils';

interface QualityViewParts {
  title?: string;
  path?: string[];
  status?: HoverCardStatus;
  badges?: HoverCardView['badges'];
  progress?: HoverCardView['progress'];
  pills?: ContextCardPill[];
  rows?: HoverCardRow[];
}

/**
 * The quality cards answer "what failed, how serious, who is fixing it". The
 * wash takes the status tone, and no Owner or tag row is forced: each type
 * lists only the rows the design gives it (an assignee, a test case).
 */
const getQualityHoverCardView = (
  entity: HoverCardEntityFields,
  entityType: string,
  fqn: string,
  t: TFunction,
  parts: QualityViewParts
): HoverCardView => {
  const base = getMinimalHoverCardView(entity, entityType, fqn, t);

  return {
    ...base,
    title: parts.title ?? base.title,
    path: parts.path ?? base.path,
    // A soft-deleted entity shows Deleted over its own status.
    status: base.status ?? parts.status,
    tintByStatus: true,
    badges: parts.badges,
    progress: parts.progress,
    pills: parts.pills ?? [],
    rows: parts.rows ?? [],
  };
};

/** The run details card's dash means "nothing to show"; the card hides the pill instead. */
const orUndefined = (text: string) => (text === NO_VALUE ? undefined : text);

const getEnabledStatus = (
  enabled: boolean | undefined,
  t: TFunction
): HoverCardStatus =>
  enabled === false
    ? { status: 'gray', label: t('label.disabled') }
    : { status: 'success', label: t('label.enabled') };

// ---------------------------------------------------------------- test case

const TEST_CASE_STATUS: Record<
  TestCaseStatus,
  { status: HoverCardStatus['status']; labelKey: string }
> = {
  [TestCaseStatus.Success]: { status: 'success', labelKey: 'label.passed' },
  [TestCaseStatus.Failed]: { status: 'error', labelKey: 'label.failed' },
  [TestCaseStatus.Aborted]: { status: 'warning', labelKey: 'label.aborted' },
  [TestCaseStatus.Queued]: { status: 'gray', labelKey: 'label.queued' },
};

/** A completed run has a found value; a queued or aborted one does not. */
const COMPLETED_RUN = new Set([TestCaseStatus.Success, TestCaseStatus.Failed]);

/** "dim_address › zip": the table the test runs on, then its column. */
const getTestCasePath = (testCase: TestCase) =>
  testCase.entityLink
    ? compact([
        getNameFromFQN(getEntityFQN(testCase.entityLink)),
        getColumnNameFromEntityLink(testCase.entityLink),
      ])
    : undefined;

const getTestCaseRunPills = (testCase: TestCase, t: TFunction) => {
  const result = testCase.testCaseResult;
  const isFailed = result?.testCaseStatus === TestCaseStatus.Failed;
  const isCompleted = COMPLETED_RUN.has(
    result?.testCaseStatus as TestCaseStatus
  );

  return result
    ? [
        toPill(
          'expected',
          t('label.expected'),
          orUndefined(formatExpectation(getRunExpectation(testCase, result)))
        ),
        toPill(
          'found',
          t('label.found'),
          isCompleted ? orUndefined(formatFound(result)) : undefined,
          isFailed ? 'error' : undefined
        ),
        toPill('failed-rows', t('label.failed-rows'), result.failedRows),
      ]
    : [];
};

export const TEST_CASE_HOVER_CARD_CONFIG: HoverCardConfig<TestCase> = {
  fields: 'testCaseResult,incidentStatus',
  fetch: (fqn, fields) =>
    getTestCaseByFqn(fqn, { fields: fields.split(','), include: Include.All }),
  toCard: (testCase, fqn, t) => {
    const result = testCase.testCaseResult;
    const run = result?.testCaseStatus
      ? TEST_CASE_STATUS[result.testCaseStatus]
      : undefined;
    const incident = testCase.incidentStatus;
    const incidentState = incident
      ? INCIDENT_STATUS_CONFIG[incident.testCaseResolutionStatusType]
      : undefined;

    return getQualityHoverCardView(testCase, EntityType.TEST_CASE, fqn, t, {
      path: getTestCasePath(testCase),
      status: run && {
        status: run.status,
        label: t(run.labelKey),
        time: result?.timestamp,
      },
      pills: [
        ...getTestCaseRunPills(testCase, t),
        toPill(
          'incident',
          t('label.incident'),
          incidentState && t(incidentState.label)
        ),
      ],
      rows: [
        {
          kind: 'people',
          id: 'assignee',
          label: t('label.assignee'),
          people: compact([
            incident?.testCaseResolutionStatusDetails?.assignee,
          ]),
        },
      ],
    });
  },
};

// --------------------------------------------------------------- test suite

/** The newest run among the suite's per-test summaries, when the server sent them. */
const getLastRunTime = (suite: TestSuite) =>
  maxBy(
    (suite.testCaseResultSummary ?? []).flatMap((entry) =>
      typeof (entry as { timestamp?: unknown })?.timestamp === 'number'
        ? [(entry as { timestamp: number }).timestamp]
        : []
    )
  );

/**
 * "2 of 12 failing" in amber, as the design draws a suite with some failures:
 * the suite still runs, unlike a single failed test. Green once every test
 * with a result passed; no line before the first run.
 */
const getTestSuiteStatus = (
  suite: TestSuite,
  t: TFunction
): HoverCardStatus | undefined => {
  const {
    total = 0,
    failed = 0,
    aborted = 0,
    success = 0,
  } = suite.summary ?? {};
  const time = getLastRunTime(suite);
  let status: HoverCardStatus | undefined;

  if (failed > 0) {
    status = {
      status: 'warning',
      label: t('message.count-of-total-failing', { count: failed, total }),
      time,
    };
  } else if (aborted > 0) {
    status = {
      status: 'warning',
      label: t('label.tests-aborted-count', { count: aborted }),
      time,
    };
  } else if (success > 0) {
    status = { status: 'success', label: t('label.tests-passing'), time };
  }

  return status;
};

/** A table's own suite is named after the table: "dim_address tests". */
const getTestSuiteTitle = (suite: TestSuite, t: TFunction) => {
  const table = suite.basicEntityReference?.fullyQualifiedName;

  return suite.basic && table
    ? t('message.entity-tests', { entity: getNameFromFQN(table) })
    : undefined;
};

export const TEST_SUITE_HOVER_CARD_CONFIG: HoverCardConfig<TestSuite> = {
  fields: 'summary,pipelines',
  fetch: (fqn, fields) =>
    getTestSuiteByName(fqn, { fields, include: Include.All }),
  // Until the suite loads, whether it is a table's own (opened on the table)
  // or a logical one is unknown, so there is no View more yet.
  viewMoreHref: (fqn, suite) => {
    let href: string | undefined;

    if (suite?.basic && suite.basicEntityReference?.fullyQualifiedName) {
      href = getTestSuiteDetailsPath({
        isExecutableTestSuite: true,
        fullyQualifiedName: suite.basicEntityReference.fullyQualifiedName,
      });
    } else if (suite) {
      href = getTestSuiteDetailsPath({ fullyQualifiedName: fqn });
    }

    return href;
  },
  toCard: (suite, fqn, t) => {
    const { total = 0, success = 0 } = suite.summary ?? {};

    return getQualityHoverCardView(suite, EntityType.TEST_SUITE, fqn, t, {
      title: getTestSuiteTitle(suite, t),
      status: getTestSuiteStatus(suite, t),
      progress:
        total > 0
          ? {
              id: 'pass-rate',
              label: t('label.pass-rate'),
              value: success,
              max: total,
              valueText: t('message.count-of-total-passed', {
                count: success,
                total,
              }),
              tone: 'success',
            }
          : undefined,
      pills: [toPill('tests', t('label.test-plural'), suite.summary?.total)],
    });
  },
  liveFacts: [
    {
      id: 'schedule',
      pills: (t) => [{ id: 'schedule', label: t('label.schedule') }],
      // The suite's schedule is its test pipeline's, read from that pipeline. A
      // suite with several pipelines (listed in no fixed order) has no single
      // schedule, so it shows none.
      load: (suite, _fqn, t) => {
        const pipelineFqn =
          suite.pipelines?.length === 1
            ? suite.pipelines[0].fullyQualifiedName
            : undefined;

        return pipelineFqn
          ? Promise.all([
              getIngestionPipelineByFqn(pipelineFqn),
              ensureCronstrueLoaded().catch(() => undefined),
            ]).then(([pipeline]) => {
              const cron = pipeline.airflowConfig?.scheduleInterval;

              return {
                pills: [
                  toPill(
                    'schedule',
                    t('label.schedule'),
                    cron
                      ? withScheduleTimezone(
                          getCronDescription(cron),
                          pipeline.airflowConfig?.pipelineTimezone ??
                            DEFAULT_PIPELINE_TIMEZONE
                        )
                      : undefined
                  ),
                ],
              };
            })
          : null;
      },
    },
  ],
};

// ---------------------------------------------------------- test definition

// The card names at most this many data types; the rest are a count.
const MAX_DATA_TYPES = 2;

const formatDataTypes = (types: string[] = []) =>
  types.length > MAX_DATA_TYPES
    ? `${types.slice(0, MAX_DATA_TYPES).join(', ')} +${
        types.length - MAX_DATA_TYPES
      }`
    : types.join(', ') || undefined;

export const TEST_DEFINITION_HOVER_CARD_CONFIG: HoverCardConfig<TestDefinition> =
  {
    fields: '',
    fetch: (fqn) => getTestDefinitionByName(fqn, { include: Include.All }),
    // Test definitions have no page of their own to open.
    viewMoreHref: () => undefined,
    toCard: (definition, fqn, t) =>
      getQualityHoverCardView(definition, EntityType.TEST_DEFINITION, fqn, t, {
        status: getEnabledStatus(definition.enabled, t),
        pills: [
          toPill(
            'dimension',
            t('label.dimension'),
            definition.dataQualityDimension
          ),
          toPill(
            'data-types',
            t('label.data-type-plural'),
            formatDataTypes(definition.supportedDataTypes)
          ),
          toPill(
            'platforms',
            t('label.platform-plural'),
            definition.testPlatforms?.join(', ') || undefined
          ),
        ],
      }),
  };

// ----------------------------------------------------------------- incident

/**
 * An incident is the history of one failure (its `stateId`): opened by the
 * first record, in the state of the newest. The card reads them together.
 */
export interface IncidentHoverCardEntity {
  latest: TestCaseResolutionStatus;
  openedAt?: number;
  failureSummary?: string;
}

export const toIncidentHoverCardEntity = (
  records: TestCaseResolutionStatus[]
): IncidentHoverCardEntity | null => {
  const latest = maxBy(records, (record) => record.timestamp ?? 0);

  return latest
    ? {
        latest,
        openedAt: minBy(records, (record) => record.timestamp ?? 0)?.timestamp,
        failureSummary: records.find((record) => record.failureSummary)
          ?.failureSummary,
      }
    : null;
};

export const INCIDENT_HOVER_CARD_CONFIG: HoverCardConfig<IncidentHoverCardEntity> =
  {
    fields: '',
    fetch: (stateId) =>
      getListTestCaseIncidentByStateId(stateId).then(({ data }) => {
        const incident = toIncidentHoverCardEntity(data);

        if (!incident) {
          throw new Error(`Incident ${stateId} has no records`);
        }

        return incident;
      }),
    // An incident has no page of its own; the Test case row names where it is
    // worked on.
    viewMoreHref: () => undefined,
    toCard: ({ latest, openedAt, failureSummary }, stateId, t) => {
      const state = INCIDENT_STATUS_CONFIG[latest.testCaseResolutionStatusType];
      const testCase = latest.testCaseReference;

      return getQualityHoverCardView({}, EntityType.INCIDENT, stateId, t, {
        title: testCase
          ? t('label.entity-failed', { entity: getEntityName(testCase) })
          : t('label.incident'),
        path: [],
        status: state && {
          status: state.color,
          label: t(state.label),
          time: openedAt,
        },
        badges: latest.severity
          ? [
              {
                id: 'severity',
                label: getSeverityLabel(latest.severity, t),
                color: 'error',
              },
            ]
          : undefined,
        pills: [toPill('failure', t('label.failure'), failureSummary)],
        rows: [
          {
            kind: 'people',
            id: 'assignee',
            label: t('label.assignee'),
            people: compact([latest.testCaseResolutionStatusDetails?.assignee]),
          },
          {
            kind: 'refs',
            id: 'test-case',
            label: t('label.test-case'),
            refs: compact([testCase]),
          },
        ],
      });
    },
  };

// ---------------------------------------------------------------------- KPI

const formatKpiValue = (value: number, metricType: KpiTargetType) =>
  metricType === KpiTargetType.Percentage
    ? `${Math.round(value)}%`
    : Math.round(value).toLocaleString();

/**
 * Met in green; past its end date and unmet in red; otherwise "Behind target"
 * in amber. The bar takes the same tone.
 */
type KpiTone = NonNullable<HoverCardProgress['tone']>;

const KPI_STATUS_LABEL: Record<KpiTone, string> = {
  success: 'label.target-met',
  error: 'label.missed',
  warning: 'label.behind-target',
};

/** Without a result yet there is no tone: the card shows no status line. */
const getKpiTone = (kpi: Kpi, now = Date.now()): KpiTone | undefined => {
  const target = kpi.kpiResult?.targetResult?.[0];
  let tone: KpiTone | undefined;

  if (target?.targetMet) {
    tone = 'success';
  } else if (target) {
    tone = kpi.endDate < now ? 'error' : 'warning';
  }

  return tone;
};

/**
 * The latest value against the target: a percentage KPI fills its bar to the
 * value itself (62 of 100), a number KPI to its share of the target.
 */
const getKpiProgress = (
  kpi: Kpi,
  tone?: KpiTone
): HoverCardView['progress'] => {
  const current = Number(kpi.kpiResult?.targetResult?.[0]?.value);
  const isPercentage = kpi.metricType === KpiTargetType.Percentage;

  return Number.isFinite(current)
    ? {
        id: 'progress',
        value: current,
        max: isPercentage ? 100 : kpi.targetValue,
        valueText: formatKpiValue(current, kpi.metricType),
        tone,
        shape: 'circle',
      }
    : undefined;
};

export const KPI_HOVER_CARD_CONFIG: HoverCardConfig<Kpi> = {
  fields: 'kpiResult',
  fetch: (fqn, fields) => getKPIByName(fqn, { fields }),
  toCard: (kpi, fqn, t) => {
    const tone = getKpiTone(kpi);

    return getQualityHoverCardView(kpi, EntityType.KPI, fqn, t, {
      status: tone && {
        status: tone,
        label: t(KPI_STATUS_LABEL[tone]),
        time: kpi.kpiResult?.timestamp,
      },
      progress: getKpiProgress(kpi, tone),
      pills: [
        toPill(
          'target',
          t('label.target'),
          isNil(kpi.targetValue)
            ? undefined
            : formatKpiValue(kpi.targetValue, kpi.metricType)
        ),
        toPill('ends', t('label.ends'), formatDate(kpi.endDate) || undefined),
      ],
    });
  },
};

// -------------------------------------------------------------------- alert

// Destinations named the way the alert form names them; any other type reads
// as its words ("GovernanceWorkflowChangeEvent" → "Governance Workflow …").
const DESTINATION_LABEL_KEY: Partial<Record<SubscriptionType, string>> = {
  [SubscriptionType.ActivityFeed]: 'label.activity-feed',
  [SubscriptionType.Email]: 'label.email',
  [SubscriptionType.GChat]: 'label.g-chat',
  [SubscriptionType.MSTeams]: 'label.ms-team-plural',
  [SubscriptionType.Slack]: 'label.slack',
  [SubscriptionType.Webhook]: 'label.webhook',
};

/** "Slack, Email": each kind of destination once, in the alert's order. */
const getDestinationsText = (alert: EventSubscription, t: TFunction) =>
  uniq(
    (alert.destinations ?? []).map((destination) => {
      const key = DESTINATION_LABEL_KEY[destination.type];

      return key ? t(key) : startCase(destination.type);
    })
  ).join(', ') || undefined;

/** The resources the alert listens to: "Test Case", or "All". */
const getTriggerText = (alert: EventSubscription, t: TFunction) =>
  (alert.filteringRules?.resources ?? [])
    .map((resource) =>
      resource === 'all' ? t('label.all') : getHoverCardTypeLabel(resource)
    )
    .join(', ') || undefined;

export const ALERT_HOVER_CARD_CONFIG: HoverCardConfig<EventSubscription> = {
  fields: 'filteringRules',
  fetch: (fqn, fields) => getAlertsFromName(fqn, { fields }),
  // An observability alert and a notification alert live on different pages,
  // so View more waits for the alert.
  viewMoreHref: (fqn, alert) => {
    let href: string | undefined;

    if (alert) {
      href =
        alert.alertType === AlertType.Observability
          ? getObservabilityAlertDetailsPath(fqn)
          : getSettingsLink(getNotificationAlertDetailsPath(fqn));
    }

    return href;
  },
  toCard: (alert, fqn, t) =>
    getQualityHoverCardView(alert, EntityType.EVENT_SUBSCRIPTION, fqn, t, {
      status: getEnabledStatus(alert.enabled, t),
      pills: [
        toPill('trigger', t('label.trigger'), getTriggerText(alert, t)),
        toPill(
          'destinations',
          t('label.destination-plural'),
          getDestinationsText(alert, t)
        ),
        toPill(
          'filters',
          t('label.filter-plural'),
          alert.input?.filters?.length
        ),
      ],
    }),
};

// ------------------------------------------------------- data insight chart

// The charts the server seeds as system charts: the Data Insights page's, the
// charts a KPI measures against, and two live charts the UI does not name.
const SYSTEM_CHART_NAMES = new Set<string>([
  ...Object.values(SystemChartType),
  ...Object.values(DataInsightChart),
  'assets_with_tier_bar_live',
  'pipeline_status_live',
]);

const UPPERCASE_CHART_WORDS = new Set(['kpi', 'pii']);

// "percentage_of_data_asset_with_owner_kpi" → "Percentage of data asset with owner KPI"
const getSystemChartTitle = (name: string) =>
  upperFirst(
    lowerCase(name)
      .split(' ')
      .map((word) =>
        UPPERCASE_CHART_WORDS.has(word) ? word.toUpperCase() : word
      )
      .join(' ')
  );

export interface DataInsightChartHoverCardEntity {
  name: string;
  isSystemChart: boolean;
}

/**
 * A Data Insights chart has no read endpoint by name (only its data), so the
 * card is built from the name alone and sends no request. A chart the server
 * seeds as a system chart is "Data Insights", any other is "Custom".
 */
export const DATA_INSIGHT_CHART_HOVER_CARD_CONFIG: HoverCardConfig<DataInsightChartHoverCardEntity> =
  {
    fields: '',
    fetch: (fqn) =>
      Promise.resolve({
        name: fqn,
        isSystemChart: SYSTEM_CHART_NAMES.has(fqn),
      }),
    viewMoreHref: () => undefined,
    toCard: ({ name, isSystemChart }, fqn, t) =>
      getQualityHoverCardView(
        {},
        EntityType.DATA_INSIGHT_CUSTOM_CHART,
        fqn,
        t,
        {
          // System charts are named in snake case ("assets_with_owners").
          title: isSystemChart ? getSystemChartTitle(name) : name,
          path: [],
          badges: [
            {
              id: 'source',
              label: isSystemChart
                ? t('label.data-insight-plural')
                : t('label.custom'),
              color: isSystemChart ? 'blue' : 'gray',
            },
          ],
        }
      ),
  };
