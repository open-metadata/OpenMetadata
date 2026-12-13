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
import type { EntityReference } from '../../../generated/entity/type';
import { TagLabel, TagSource } from '../../../generated/type/tagLabel';
import type {
  HoverCardProgress,
  HoverCardRow,
  HoverCardView,
} from '../../../utils/entity/hover-card/hoverCard.types';
import { getEntityName } from '../../../utils/EntityNameUtils';

export interface EntityHoverCardDetailsProps {
  view: HoverCardView;
  viewMoreHref?: string;
  extraInfo?: ReactNode;
}

type RowOf<K extends HoverCardRow['kind']> = Extract<HoverCardRow, { kind: K }>;

const tagChip = (tag: TagLabel) => {
  const name = tag.displayName || tag.name || tag.tagFQN;

  return {
    id: tag.tagFQN,
    name,
    node:
      tag.source === TagSource.Glossary ? (
        <GlossaryTag
          color={tag.style?.color}
          label={name}
          maxWidth={130}
          size="sm"
        />
      ) : (
        <ClassificationTag
          color={tag.style?.color}
          label={tag.tagFQN}
          maxWidth={200}
          size="sm"
        />
      ),
  };
};

const entityChip = (
  entity: EntityReference,
  Tag: typeof DomainTag | typeof MetricTag
) => ({
  id: entity.id,
  name: getEntityName(entity),
  node: <Tag label={getEntityName(entity)} maxWidth={130} size="sm" />,
});

// One builder per row kind; the card's own row kinds are people, chips and custom.
const ROW_BUILDERS: {
  [K in HoverCardRow['kind']]: (row: RowOf<K>) => ContextCardRow;
} = {
  people: (row) => row,
  tags: (row) => ({
    kind: 'chips',
    id: row.id,
    label: row.label,
    chips: row.tags.map(tagChip),
  }),
  domains: (row) => ({
    kind: 'chips',
    id: row.id,
    label: row.label,
    chips: row.domains.map((domain) => entityChip(domain, DomainTag)),
  }),
  metrics: (row) => ({
    kind: 'chips',
    id: row.id,
    label: row.label,
    chips: row.metrics.map((metric) => entityChip(metric, MetricTag)),
  }),
  refs: (row) => ({
    kind: 'chips',
    id: row.id,
    label: row.label,
    chips: row.refs.map((ref) => ({
      id: ref.id,
      name: getEntityName(ref),
      node: (
        <Badge color="gray" size="sm" type="color">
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

const toContextRow = (row: HoverCardRow): ContextCardRow =>
  (ROW_BUILDERS[row.kind] as (row: HoverCardRow) => ContextCardRow)(row);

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
            <Fragment key={tag.tagFQN}>{tagChip(tag).node}</Fragment>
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
      <ContextCard.Pills pills={view.pills} />
      <ContextCard.Rows rows={view.rows.map(toContextRow)} />
      {view.strip && (
        <ContextCard.Strip tone={view.strip.tone}>
          {view.strip.label}
        </ContextCard.Strip>
      )}
    </>
  );
};
