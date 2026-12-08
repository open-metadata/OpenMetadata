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
import { ContextCard } from '@openmetadata/ui-core-components';
import { ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import type { HoverCardView } from '../../../utils/entity/hover-card/hoverCard.types';
import searchClassBase from '../../../utils/SearchClassBase';
import { EntityHoverCardDetails } from '../EntityHoverCardDetails/EntityHoverCardDetails';

export interface EntityHoverCardBodyProps {
  view: HoverCardView;
  isForbidden?: boolean;
  /** The entity could not be read (not found, server error). */
  isUnavailable?: boolean;
  viewMoreHref?: string;
  /** Shown with the type visuals, e.g. a pipeline run status on a lineage edge. */
  extraInfo?: ReactNode;
}

/** The hover card's slots for one entity. The card and its surface come from `ContextHoverCard`. */
export const EntityHoverCardBody = ({
  view,
  isForbidden = false,
  isUnavailable = false,
  viewMoreHref,
  extraInfo,
}: EntityHoverCardBodyProps) => {
  const { t } = useTranslation();
  const status = isForbidden ? undefined : view.status;
  let content: ReactNode = (
    <EntityHoverCardDetails
      extraInfo={extraInfo}
      view={view}
      viewMoreHref={viewMoreHref}
    />
  );

  if (isForbidden) {
    content = <ContextCard.NoAccess />;
  } else if (isUnavailable) {
    content = (
      <ContextCard.Description
        text={t('message.hover-card-entity-unavailable')}
      />
    );
  }

  return (
    <>
      {status && (
        <ContextCard.Status
          label={status.label}
          status={status.status}
          time={status.time}
        />
      )}
      <ContextCard.Header
        icon={searchClassBase.getEntityIconMapper()[view.entityType]?.icon}
        iconSrc={view.iconSrc}
        path={view.path}
        title={view.title}
        typeLabel={view.typeLabel}
      />
      {content}
    </>
  );
};
