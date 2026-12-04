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
import type {
  ContextCardFamily,
  ContextCardPill,
} from '@openmetadata/ui-core-components';
import type { TFunction } from 'i18next';
import { startCase } from 'lodash';
import type { Column, Table } from '../../../generated/entity/data/table';
import { Constraint } from '../../../generated/entity/data/table';
import type { EntityReference } from '../../../generated/entity/type';
import {
  Severities,
  TestCaseResolutionStatus,
  TestCaseResolutionStatusTypes,
} from '../../../generated/tests/testCaseResolutionStatus';
import type { TestSummary } from '../../../generated/tests/testSuite';
import type { TagLabel } from '../../../generated/type/tagLabel';
import { TagSource } from '../../../generated/type/tagLabel';
import { getShortRelativeTime } from '../../date-time/DateTimeUtils';
import { EntityTypeName } from '../../EntityNameUtils';
import Fqn from '../../Fqn';
import { getEntityName } from '../../EntityNameUtils';
import { getSeverityLabel } from '../../../components/DataQuality/IncidentManager/Severity/Severity.utils';
import { isTierTag } from '../../TablePureUtils';
import {
  DEFAULT_HOVER_CARD_FAMILY,
  HOVER_CARD_FAMILY_BY_TYPE,
} from './hoverCard.constants';
import type {
  HoverCardBadge,
  HoverCardFactResult,
  HoverCardLiveFact,
  HoverCardRow,
  HoverCardStatus,
  HoverCardStrip,
  HoverCardView,
} from './hoverCard.types';

/** The fields every entity the card reads may carry; each type has a subset. */
export interface HoverCardEntityFields {
  name?: string;
  displayName?: string;
  description?: string;
  deleted?: boolean;
  updatedAt?: number;
  owners?: EntityReference[];
  tags?: TagLabel[];
  domains?: EntityReference[];
}

export type HoverCardFactState =
  | { state: 'loading' }
  | { state: 'error'; reason: string }
  | { state: 'success'; result: HoverCardFactResult };

export const getHoverCardFamily = (entityType: string): ContextCardFamily =>
  HOVER_CARD_FAMILY_BY_TYPE[entityType] ?? DEFAULT_HOVER_CARD_FAMILY;

export const getHoverCardTypeLabel = (entityType: string): string =>
  EntityTypeName[entityType as keyof typeof EntityTypeName] ??
  startCase(entityType);

// Quotes only keep a dotted name together in the FQN; the card shows the name.
const getFqnParts = (fqn: string): string[] =>
  fqn ? Fqn.split(fqn).map((part) => Fqn.unquoteName(part)) : [];

/**
 * The header from the FQN alone. The card opens with it at once, and keeps it
 * when the entity cannot be read (no access, not found, request failed).
 */
export const getHoverCardViewFromFqn = (
  entityType: string,
  fqn: string
): HoverCardView => {
  const parts = getFqnParts(fqn);

  return {
    entityType,
    typeLabel: getHoverCardTypeLabel(entityType),
    title: parts[parts.length - 1] ?? fqn,
    path: parts.slice(0, -1),
    pills: [],
    rows: [],
  };
};

/**
 * Classification tags, glossary terms and the tier, apart. The tier is stored
 * as a `Tier.*` classification tag, but the card shows it as its own pill, so
 * it never takes a chip slot in the Tags row.
 */
export const splitTagsBySource = (tags: TagLabel[] = []) => ({
  classification: tags.filter(
    (tag) => tag.source !== TagSource.Glossary && !isTierTag(tag.tagFQN)
  ),
  glossary: tags.filter((tag) => tag.source === TagSource.Glossary),
  tier: tags.find((tag) => isTierTag(tag.tagFQN)),
});

/** "Tier: Tier1" as the first pill; no pill when the entity has no tier. */
export const getTierPills = (
  tags: TagLabel[] | undefined,
  t: TFunction
): ContextCardPill[] => {
  const { tier } = splitTagsBySource(tags);

  return tier
    ? [
        {
          id: 'tier',
          label: t('label.tier'),
          value: tier.displayName || tier.name || tier.tagFQN,
        },
      ]
    : [];
};

/** A soft-deleted entity shows "Deleted" with when it happened, over any other status. */
export const getDeletedStatus = (
  entity: HoverCardEntityFields
): HoverCardStatus | undefined =>
  entity.deleted ? { status: 'deleted', time: entity.updatedAt } : undefined;

const getBaseView = (
  entity: HoverCardEntityFields,
  entityType: string,
  fqn: string,
  t: TFunction
): HoverCardView => ({
  ...getHoverCardViewFromFqn(entityType, fqn),
  title:
    entity.displayName ||
    entity.name ||
    getHoverCardViewFromFqn(entityType, fqn).title,
  status: getDeletedStatus(entity),
  description: entity.description,
  pills: getTierPills(entity.tags, t),
});

const getOwnerRow = (
  entity: HoverCardEntityFields,
  t: TFunction,
  showWhenEmpty: boolean
): HoverCardRow => ({
  kind: 'people',
  id: 'owners',
  label: t('label.owner'),
  people: entity.owners ?? [],
  showWhenEmpty,
});

const getTagRows = (
  entity: HoverCardEntityFields,
  t: TFunction
): HoverCardRow[] => {
  const { classification, glossary } = splitTagsBySource(entity.tags);

  return [
    {
      kind: 'tags',
      id: 'tags',
      label: t('label.tag-plural'),
      tags: classification,
    },
    {
      kind: 'tags',
      id: 'glossary',
      label: t('label.glossary'),
      tags: glossary,
    },
  ];
};

/**
 * The card for a type with no config: name, type and path, then whatever the
 * entity carries. It is never blank: the header always renders.
 */
export const getMinimalHoverCardView = (
  entity: HoverCardEntityFields,
  entityType: string,
  fqn: string,
  t: TFunction
): HoverCardView => ({
  ...getBaseView(entity, entityType, fqn, t),
  rows: [getOwnerRow(entity, t, false), ...getTagRows(entity, t)],
});

export const getTableHoverCardView = (
  table: Table,
  fqn: string,
  t: TFunction,
  entityType: string
): HoverCardView => ({
  ...getBaseView(table, entityType, fqn, t),
  rows: [
    getOwnerRow(table, t, true),
    ...getTagRows(table, t),
    {
      kind: 'domains',
      id: 'domains',
      label: t('label.domain'),
      domains: table.domains ?? [],
    },
  ],
});

const CONSTRAINT_LABEL_KEY: Partial<Record<Constraint, string>> = {
  [Constraint.NotNull]: 'label.not-null',
  [Constraint.NotNullUnique]: 'label.unique',
  [Constraint.PrimaryKey]: 'label.primary-key',
  [Constraint.Unique]: 'label.unique',
};

export const getColumnBadges = (
  column: Column,
  t: TFunction
): HoverCardBadge[] => {
  const constraintKey = column.constraint
    ? CONSTRAINT_LABEL_KEY[column.constraint]
    : undefined;

  return [
    {
      id: 'data-type',
      label: column.dataTypeDisplay || column.dataType,
      color: 'blue' as const,
    },
    ...(constraintKey
      ? [{ id: 'constraint', label: t(constraintKey), color: 'gray' as const }]
      : []),
  ];
};

const formatPercent = (proportion?: number): string | undefined =>
  proportion === undefined
    ? undefined
    : `${Number((proportion * 100).toFixed(1))}%`;

export const getColumnProfilePills = (
  column: Column,
  t: TFunction
): ContextCardPill[] => [
  {
    id: 'null',
    label: t('label.null'),
    value: formatPercent(column.profile?.nullProportion),
  },
  {
    id: 'distinct',
    label: t('label.distinct'),
    value: column.profile?.distinctCount,
  },
];

export const getColumnHoverCardView = (
  column: Column,
  fqn: string,
  t: TFunction,
  entityType: string
): HoverCardView => ({
  ...getBaseView(column, entityType, fqn, t),
  badges: getColumnBadges(column, t),
  pills: [
    ...getTierPills(column.tags, t),
    ...getColumnProfilePills(column, t),
  ],
  rows: getTagRows(column, t),
});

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

/**
 * Merges the live facts into the card: a loading fact shows its pills as
 * skeletons, a failed one as "--" with the reason, a loaded one as its result.
 * A deleted status always wins over a fact's status.
 */
export const applyHoverCardFacts = (
  view: HoverCardView,
  facts: HoverCardLiveFact[],
  states: Array<HoverCardFactState | undefined>,
  t: TFunction
): HoverCardView =>
  facts.reduce<HoverCardView>((current, fact, index) => {
    const state = states[index];
    let pills: ContextCardPill[] = [];
    let status = current.status;
    let strip = current.strip;

    if (state?.state === 'success') {
      pills = state.result.pills ?? [];
      status = current.status ?? state.result.status;
      strip = current.strip ?? state.result.strip;
    } else if (state?.state === 'error') {
      pills = fact
        .pills(t)
        .map((pill) => ({ ...pill, unavailableReason: state.reason }));
    } else if (state?.state === 'loading') {
      pills = fact.pills(t).map((pill) => ({ ...pill, isLoading: true }));
    }

    return { ...current, status, strip, pills: [...current.pills, ...pills] };
  }, view);
