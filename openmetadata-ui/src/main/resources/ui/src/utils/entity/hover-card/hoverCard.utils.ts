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
import { startCase } from 'lodash';
import { EntityType } from '../../../enums/entity.enum';
import type { Column, Table } from '../../../generated/entity/data/table';
import { Constraint } from '../../../generated/entity/data/table';
import type { EntityReference } from '../../../generated/entity/type';
import type { TagLabel } from '../../../generated/type/tagLabel';
import { TagSource } from '../../../generated/type/tagLabel';
import { EntityTypeName } from '../../EntityNameUtils';
import Fqn from '../../Fqn';
import { isTierTag } from '../../TablePureUtils';
import type {
  HoverCardBadge,
  HoverCardFactResult,
  HoverCardLiveFact,
  HoverCardPill,
  HoverCardRow,
  HoverCardStatus,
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

/** How a status value reads on the card: its dot colour and its label. */
export interface StatusPresentation {
  status: HoverCardStatus['status'];
  labelKey: string;
}

/** The status a type's map gives `key`; none for a key the map does not list. */
export const getMappedStatus = <K extends string>(
  map: Partial<Record<K, StatusPresentation>>,
  key: K | undefined,
  t: TFunction,
  time?: number
): HoverCardStatus | undefined => {
  const presentation = key ? map[key] : undefined;

  return presentation
    ? { status: presentation.status, label: t(presentation.labelKey), time }
    : undefined;
};

/** A pill; the card hides it while its value is missing. */
export const toPill = (
  id: string,
  label: string,
  value: ContextCardPill['value'],
  tone?: ContextCardPill['tone']
): ContextCardPill => ({ id, label, value, tone });

export const getHoverCardTypeLabel = (entityType: string): string =>
  EntityTypeName[entityType as keyof typeof EntityTypeName] ??
  startCase(entityType);

/**
 * Types whose FQN is the name alone. Their cards are often opened by a raw
 * login such as `john.doe` (the owner popover), which is not split at the dot.
 */
const NAME_ONLY_FQN_TYPES = new Set<string>([
  EntityType.USER,
  EntityType.TEAM,
  EntityType.ROLE,
  EntityType.PERSONA,
  EntityType.BOT,
]);

/**
 * Types opened by an id rather than an FQN: an incident by its `stateId`. The
 * header names the type until the entity loads, and when it cannot be read.
 */
const ID_KEYED_TYPES = new Set<string>([EntityType.INCIDENT]);

// Quotes only keep a dotted name together in the FQN; the card shows the name.
const getFqnParts = (entityType: string, fqn: string): string[] => {
  let parts: string[] = [];

  if (ID_KEYED_TYPES.has(entityType)) {
    parts = [getHoverCardTypeLabel(entityType)];
  } else if (NAME_ONLY_FQN_TYPES.has(entityType)) {
    parts = fqn ? [Fqn.unquoteName(fqn)] : [];
  } else if (fqn) {
    parts = Fqn.split(fqn).map((part) => Fqn.unquoteName(part));
  }

  return parts;
};

/**
 * The header from the FQN alone. The card opens with it at once, and keeps it
 * when the entity cannot be read (no access, not found, request failed).
 */
export const getHoverCardViewFromFqn = (
  entityType: string,
  fqn: string
): HoverCardView => {
  const parts = getFqnParts(entityType, fqn);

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
): HoverCardPill[] => {
  const { tier } = splitTagsBySource(tags);

  return tier
    ? [
        {
          id: 'tier',
          label: t('label.tier'),
          value: tier.displayName || tier.name || tier.tagFQN,
          linksTo: { type: EntityType.TAG, fqn: tier.tagFQN },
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

/** What a data-asset card adds to the shared header, description and Tier pill. */
export interface DataAssetViewParts {
  status?: HoverCardStatus;
  badges?: HoverCardBadge[];
  visualText?: string;
  code?: string;
  pills?: ContextCardPill[];
  /** Rows above the Owner row, such as a storage path. */
  leadingRows?: HoverCardRow[];
  /** Rows below the Owner row, such as related metrics or Modified by. */
  trailingRows?: HoverCardRow[];
}

/**
 * A data asset's card: the shared header, a Tier pill before the type's own
 * pills, and the Owner row that data assets always show ("--" when empty).
 * Deleted wins over the type's status.
 */
export const getDataAssetHoverCardView = (
  entity: HoverCardEntityFields,
  entityType: string,
  fqn: string,
  t: TFunction,
  parts: DataAssetViewParts = {}
): HoverCardView => {
  const base = getBaseView(entity, entityType, fqn, t);

  return {
    ...base,
    status: base.status ?? parts.status,
    badges: parts.badges,
    visualText: parts.visualText,
    code: parts.code,
    pills: [...base.pills, ...(parts.pills ?? [])],
    rows: [
      ...(parts.leadingRows ?? []),
      getOwnerRow(entity, t, true),
      ...(parts.trailingRows ?? []),
    ],
  };
};

/** A one-value row, or none when there is no value. */
export const getTextRows = (
  id: string,
  label: string,
  text?: string
): HoverCardRow[] => (text?.trim() ? [{ kind: 'text', id, label, text }] : []);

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
  pills: [...getTierPills(column.tags, t), ...getColumnProfilePills(column, t)],
  rows: getTagRows(column, t),
});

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

    // A pill the card already shows (an app's schedule type when it has no
    // cron) wins over the fact's pill of the same id.
    const shownIds = new Set(current.pills.map((pill) => pill.id));
    const newPills = pills.filter((pill) => !shownIds.has(pill.id));

    return {
      ...current,
      status,
      strip,
      pills: [...current.pills, ...newPills],
    };
  }, view);
