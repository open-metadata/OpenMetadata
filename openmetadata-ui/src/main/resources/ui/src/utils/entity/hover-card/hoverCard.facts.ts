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

// The live facts' loaders and builders. Configs import this module lazily, so
// the registry that EntityUtilClassBase loads on every route stays free of the
// date library, the incident API and the severity helpers until a card asks
// for a fact (ADR:2026-12-03-hover-card-data-lives-in-react-query).
import type { TFunction } from 'i18next';
import { getSeverityLabel } from '../../../components/DataQuality/IncidentManager/Severity/Severity.utils';
import type { Table } from '../../../generated/entity/data/table';
import {
  Severities,
  TestCaseResolutionStatus,
  TestCaseResolutionStatusTypes,
} from '../../../generated/tests/testCaseResolutionStatus';
import type { TestSummary } from '../../../generated/tests/testSuite';
import { getListTestCaseIncidentStatusFromSearch } from '../../../rest/incidentManagerAPI';
import { getLatestTableProfileByFqn } from '../../../rest/tableAPI';
import { getTestCaseExecutionSummary } from '../../../rest/testAPI';
import { getShortRelativeTime } from '../../date-time/DateTimeUtils';
import { getEntityName } from '../../EntityNameUtils';
import type {
  HoverCardFactResult,
  HoverCardStatus,
  HoverCardStrip,
} from './hoverCard.types';

// Per open status; resolved incidents are left out on the server, so they never
// use up the limit (ADR:2026-12-03-hover-card-data-lives-in-react-query).
const INCIDENT_LOOKUP_LIMIT = 50;

const OPEN_INCIDENT_STATUSES = [
  TestCaseResolutionStatusTypes.New,
  TestCaseResolutionStatusTypes.ACK,
  TestCaseResolutionStatusTypes.Assigned,
];

export const getTableProfileFact = (
  table: Table,
  t: TFunction
): HoverCardFactResult => ({
  pills: [
    {
      id: 'rows',
      label: t('label.row-plural'),
      value: table.profile?.rowCount,
    },
    {
      id: 'columns',
      label: t('label.column-plural'),
      value: table.profile?.columnCount,
    },
    {
      id: 'last-profiled',
      label: t('label.last-profiled'),
      value: getShortRelativeTime(table.profile?.timestamp) || undefined,
    },
  ],
});

/**
 * Failing tests turn the status red and aborted ones amber; green only when
 * every test with a result passed. No results, no status line.
 */
export const getTestSummaryFact = (
  summary: TestSummary,
  t: TFunction
): HoverCardFactResult => {
  const failed = summary.failed ?? 0;
  const aborted = summary.aborted ?? 0;
  let status: HoverCardStatus | undefined;

  if (failed > 0) {
    status = {
      status: 'error',
      label: t('label.tests-failing-count', { count: failed }),
    };
  } else if (aborted > 0) {
    status = {
      status: 'warning',
      label: t('label.tests-aborted-count', { count: aborted }),
    };
  } else if ((summary.success ?? 0) > 0) {
    status = { status: 'success', label: t('label.tests-passing') };
  }

  return { status };
};

const INCIDENT_STATUS_LABEL_KEY: Partial<
  Record<TestCaseResolutionStatusTypes, string>
> = {
  [TestCaseResolutionStatusTypes.New]: 'label.new',
  [TestCaseResolutionStatusTypes.ACK]: 'label.acknowledged',
  [TestCaseResolutionStatusTypes.Assigned]: 'label.assigned',
};

// Severity1 is the most severe; an incident without one sorts last.
const severityRank = (severity?: Severities) =>
  severity ? Number(severity.replace(/\D/g, '')) : Number.MAX_SAFE_INTEGER;

/**
 * The strip below the card: the most severe open incident (then the most
 * recent), e.g. "Incident · Assigned · Severity 3 · Aaron Johnson". No strip
 * when every incident is resolved.
 */
export const getIncidentStripFact = (
  incidents: TestCaseResolutionStatus[],
  t: TFunction
): HoverCardFactResult => {
  const [incident] = incidents
    .filter(
      (item) =>
        item.testCaseResolutionStatusType !==
        TestCaseResolutionStatusTypes.Resolved
    )
    .sort(
      (a, b) =>
        severityRank(a.severity) - severityRank(b.severity) ||
        (b.timestamp ?? 0) - (a.timestamp ?? 0)
    );
  let strip: HoverCardStrip | undefined;

  if (incident) {
    const statusKey =
      INCIDENT_STATUS_LABEL_KEY[incident.testCaseResolutionStatusType];
    const assignee = incident.testCaseResolutionStatusDetails?.assignee;
    strip = {
      tone: 'error',
      label: [
        t('label.incident'),
        statusKey ? t(statusKey) : undefined,
        incident.severity ? getSeverityLabel(incident.severity, t) : undefined,
        assignee ? getEntityName(assignee) : undefined,
      ]
        .filter(Boolean)
        .join(' · '),
    };
  }

  return { strip };
};

export const loadTableTestsFact = (testSuiteId: string, t: TFunction) =>
  getTestCaseExecutionSummary(testSuiteId).then((summary) =>
    getTestSummaryFact(summary, t)
  );

/** The latest status of each test case's incident, open ones only. */
export const loadTableIncidentsFact = (fqn: string, t: TFunction) =>
  Promise.all(
    OPEN_INCIDENT_STATUSES.map((testCaseResolutionStatusType) =>
      getListTestCaseIncidentStatusFromSearch({
        latest: true,
        originEntityFQN: fqn,
        testCaseResolutionStatusType,
        limit: INCIDENT_LOOKUP_LIMIT,
      })
    )
  ).then((pages) =>
    getIncidentStripFact(
      pages.flatMap((page) => page.data),
      t
    )
  );

export const loadTableProfileFact = (fqn: string, t: TFunction) =>
  getLatestTableProfileByFqn(fqn).then((profiled) =>
    getTableProfileFact(profiled, t)
  );
