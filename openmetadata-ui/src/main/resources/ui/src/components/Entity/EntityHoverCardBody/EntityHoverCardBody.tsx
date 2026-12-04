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
  ClassificationTag,
  ContextCard,
  ContextCardRow,
  DomainTag,
  GlossaryTag,
} from '@openmetadata/ui-core-components';
import { ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import { TagSource } from '../../../generated/type/tagLabel';
import type {
  HoverCardRow,
  HoverCardView,
} from '../../../utils/entity/hover-card/hoverCard.types';
import { getEntityName } from '../../../utils/EntityNameUtils';
import searchClassBase from '../../../utils/SearchClassBase';

export interface EntityHoverCardBodyProps {
  view: HoverCardView;
  isForbidden?: boolean;
  /** The entity could not be read (not found, server error). */
  isUnavailable?: boolean;
  viewMoreHref?: string;
  /** Shown with the type visuals, e.g. a pipeline run status on a lineage edge. */
  extraInfo?: ReactNode;
}

const toContextRow = (row: HoverCardRow): ContextCardRow => {
  let contextRow: ContextCardRow;

  switch (row.kind) {
    case 'people':
      contextRow = row;

      break;
    case 'tags':
      contextRow = {
        kind: 'chips',
        id: row.id,
        label: row.label,
        chips: row.tags.map((tag) => {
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
        }),
      };

      break;
    default:
      contextRow = {
        kind: 'chips',
        id: row.id,
        label: row.label,
        chips: row.domains.map((domain) => ({
          id: domain.id,
          name: getEntityName(domain),
          node: (
            <DomainTag label={getEntityName(domain)} maxWidth={130} size="sm" />
          ),
        })),
      };
  }

  return contextRow;
};

/** The hover card's slots for one entity. The card and its surface come from `ContextHoverCard`. */
export const EntityHoverCardBody = ({
  view,
  isForbidden = false,
  isUnavailable = false,
  viewMoreHref,
  extraInfo,
}: EntityHoverCardBodyProps) => {
  const { t } = useTranslation();
  const badges = view.badges ?? [];
  const hasVisual = badges.length > 0 || Boolean(extraInfo);

  return (
    <>
      {view.status && !isForbidden && (
        <ContextCard.Status
          label={view.status.label}
          status={view.status.status}
          time={view.status.time}
        />
      )}
      <ContextCard.Header
        icon={searchClassBase.getEntityIconMapper()[view.entityType]?.icon}
        path={view.path}
        title={view.title}
        typeLabel={view.typeLabel}
      />
      {isForbidden && <ContextCard.NoAccess />}
      {isUnavailable && (
        <ContextCard.Description
          text={t('message.hover-card-entity-unavailable')}
        />
      )}
      {!isForbidden && !isUnavailable && (
        <>
          <ContextCard.Description
            text={view.description}
            viewMoreHref={viewMoreHref}
          />
          {hasVisual && (
            <ContextCard.Visual>
              {badges.map((badge) => (
                <Badge
                  color={badge.color}
                  key={badge.id}
                  size="sm"
                  type="color">
                  {badge.label}
                </Badge>
              ))}
              {extraInfo}
            </ContextCard.Visual>
          )}
          <ContextCard.Pills pills={view.pills} />
          <ContextCard.Rows rows={view.rows.map(toContextRow)} />
          {view.strip && (
            <ContextCard.Strip tone={view.strip.tone}>
              {view.strip.label}
            </ContextCard.Strip>
          )}
        </>
      )}
    </>
  );
};
