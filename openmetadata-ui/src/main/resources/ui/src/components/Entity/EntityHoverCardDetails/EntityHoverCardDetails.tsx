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
import {
  Badge,
  Box,
  ClassificationTag,
  ContextCard,
  ContextCardRow,
  DomainTag,
  GlossaryTag,
  MetricTag,
  ProgressBar,
  ProgressBarCircle,
  Typography,
} from '@openmetadata/ui-core-components';
import { Fragment, ReactNode } from 'react';
import { EntityType } from '../../../enums/entity.enum';
import type { EntityReference } from '../../../generated/entity/type';
import { TagLabel, TagSource } from '../../../generated/type/tagLabel';
import type {
  HoverCardPill,
  HoverCardProgress,
  HoverCardRow,
  HoverCardView,
} from '../../../utils/entity/hover-card/hoverCard.types';
import { getEntityPageHref } from '../../../utils/entity/hover-card/hoverCardViewMore.utils';
import { getEntityName } from '../../../utils/EntityNameUtils';

export interface EntityHoverCardDetailsProps {
  view: HoverCardView;
  viewMoreHref?: string;
  extraInfo?: ReactNode;
}

type RowOf<K extends HoverCardRow['kind']> = Extract<HoverCardRow, { kind: K }>;

/** The page of what a chip names, or none when the card links nothing. */
type HrefOf = (type?: string, fqn?: string) => string | undefined;

const NO_LINKS: HrefOf = () => undefined;

const tagChip = (tag: TagLabel, hrefOf: HrefOf) => {
  const name = tag.displayName || tag.name || tag.tagFQN;
  const isGlossary = tag.source === TagSource.Glossary;
  const href = hrefOf(
    isGlossary ? EntityType.GLOSSARY_TERM : EntityType.TAG,
    tag.tagFQN
  );

  return {
    id: tag.tagFQN,
    name,
    node: isGlossary ? (
      <GlossaryTag
        color={tag.style?.color}
        href={href}
        label={name}
        maxWidth={130}
        size="sm"
      />
    ) : (
      <ClassificationTag
        color={tag.style?.color}
        href={href}
        label={tag.tagFQN}
        maxWidth={200}
        size="sm"
      />
    ),
  };
};

const entityChip = (
  entity: EntityReference,
  Tag: typeof DomainTag | typeof MetricTag,
  hrefOf: HrefOf
) => ({
  id: entity.id,
  name: getEntityName(entity),
  node: (
    <Tag
      href={hrefOf(entity.type, entity.fullyQualifiedName)}
      label={getEntityName(entity)}
      maxWidth={130}
      size="sm"
    />
  ),
});

// One builder per row kind; the card's own row kinds are people, chips and custom.
const ROW_BUILDERS: {
  [K in HoverCardRow['kind']]: (
    row: RowOf<K>,
    hrefOf: HrefOf
  ) => ContextCardRow;
} = {
  people: (row, hrefOf) => ({ ...row, isStatic: hrefOf === NO_LINKS }),
  tags: (row, hrefOf) => ({
    kind: 'chips',
    id: row.id,
    label: row.label,
    chips: row.tags.map((tag) => tagChip(tag, hrefOf)),
  }),
  domains: (row, hrefOf) => ({
    kind: 'chips',
    id: row.id,
    label: row.label,
    chips: row.domains.map((domain) => entityChip(domain, DomainTag, hrefOf)),
  }),
  metrics: (row, hrefOf) => ({
    kind: 'chips',
    id: row.id,
    label: row.label,
    chips: row.metrics.map((metric) => entityChip(metric, MetricTag, hrefOf)),
  }),
  refs: (row, hrefOf) => ({
    kind: 'chips',
    id: row.id,
    label: row.label,
    chips: row.refs.map((ref) => ({
      id: ref.id,
      name: getEntityName(ref),
      node: (
        <Badge
          color="gray"
          href={hrefOf(ref.type, ref.fullyQualifiedName)}
          size="sm"
          type="color">
          {getEntityName(ref)}
        </Badge>
      ),
    })),
  }),
  text: (row) => ({
    kind: 'custom',
    id: row.id,
    label: row.label,
    content: (
      <Typography ellipsis={{ rows: 1 }} size="text-xs" weight="medium">
        {row.text}
      </Typography>
    ),
  }),
};

const toContextRow = (row: HoverCardRow, hrefOf: HrefOf): ContextCardRow =>
  (
    ROW_BUILDERS[row.kind] as (
      row: HoverCardRow,
      hrefOf: HrefOf
    ) => ContextCardRow
  )(row, hrefOf);

// A deleted entity's card names what it had without sending anyone there.
const getHrefOf = (view: HoverCardView): HrefOf =>
  view.status?.status === 'deleted' ? NO_LINKS : getEntityPageHref;

const toContextPill = (
  { linksTo, ...pill }: HoverCardPill,
  hrefOf: HrefOf
) => ({ ...pill, href: hrefOf(linksTo?.type, linksTo?.fqn) });

const PROGRESS_FILL: Record<NonNullable<HoverCardProgress['tone']>, string> = {
  success: 'tw:bg-fg-success-secondary',
  warning: 'tw:bg-fg-warning-secondary',
  error: 'tw:bg-fg-error-secondary',
};

/**
 * A labelled bar ("Pass rate … 10 of 12 passed"), a bar with its value beside
 * it ("62%"), or a ring with the value inside, labelled on its right.
 */
const ProgressVisual = ({ progress }: { progress: HoverCardProgress }) => {
  const value = Math.min(progress.value, progress.max);

  if (progress.shape === 'circle') {
    return (
      <Box
        align="center"
        className="tw:gap-3"
        data-testid="context-card-progress">
        <ProgressBarCircle
          aria-label={progress.label ?? progress.valueText}
          color={progress.tone ?? 'brand'}
          max={progress.max}
          size="xxs"
          value={value}
          valueFormatter={() => progress.valueText}
        />
        {progress.label && (
          <Typography color="secondary" size="text-xs">
            {progress.label}
          </Typography>
        )}
      </Box>
    );
  }

  const bar = (
    <ProgressBar
      aria-label={progress.label ?? progress.valueText}
      labelPosition={progress.label ? undefined : 'right'}
      max={progress.max}
      progressClassName={progress.tone && PROGRESS_FILL[progress.tone]}
      value={value}
      valueFormatter={() => progress.valueText}
    />
  );

  return (
    <Box
      className="tw:w-full tw:gap-1.5"
      data-testid="context-card-progress"
      direction="col">
      {progress.label && (
        <Box align="center" gap={2} justify="between">
          <Typography color="secondary" size="text-xs">
            {progress.label}
          </Typography>
          <Typography size="text-xs" weight="semibold">
            {progress.valueText}
          </Typography>
        </Box>
      )}
      {bar}
    </Box>
  );
};

/** The body of a readable entity's card: description, visuals, facts, rows and strip. */
export const EntityHoverCardDetails = ({
  view,
  viewMoreHref,
  extraInfo,
}: EntityHoverCardDetailsProps) => {
  const hrefOf = getHrefOf(view);
  const badges = view.badges ?? [];
  const visualTags = view.visualTags ?? [];
  const hasVisual =
    badges.length > 0 ||
    visualTags.length > 0 ||
    Boolean(view.visualText) ||
    Boolean(extraInfo);

  return (
    <>
      <ContextCard.Description
        text={view.description}
        viewMoreHref={viewMoreHref}
      />
      {hasVisual && (
        <ContextCard.Visual>
          {badges.map((badge) => (
            <Badge color={badge.color} key={badge.id} size="sm" type="color">
              {badge.label}
            </Badge>
          ))}
          {visualTags.map((tag) => (
            <Fragment key={tag.tagFQN}>{tagChip(tag, NO_LINKS).node}</Fragment>
          ))}
          {view.visualText && (
            <Typography size="text-sm" weight="medium">
              {view.visualText}
            </Typography>
          )}
          {extraInfo}
        </ContextCard.Visual>
      )}
      {view.progress && (
        <ContextCard.Visual direction="col">
          <ProgressVisual progress={view.progress} />
        </ContextCard.Visual>
      )}
      <ContextCard.Code>{view.code}</ContextCard.Code>
      <ContextCard.Pills
        pills={view.pills.map((pill) => toContextPill(pill, hrefOf))}
      />
      <ContextCard.Rows
        rows={view.rows.map((row) => toContextRow(row, hrefOf))}
      />
      {view.strip && (
        <ContextCard.Strip tone={view.strip.tone}>
          {view.strip.label}
        </ContextCard.Strip>
      )}
    </>
  );
};
