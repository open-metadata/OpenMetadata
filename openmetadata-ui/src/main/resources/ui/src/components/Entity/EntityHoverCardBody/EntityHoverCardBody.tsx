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
  ContextCard,
  ContextCardTone,
} from '@openmetadata/ui-core-components';
import { ReactNode, useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import type { HoverCardView } from '../../../utils/entity/hover-card/hoverCard.types';
import ProfilePicture from '../../common/ProfilePicture/ProfilePicture';
import { EntityHoverCardDetails } from '../EntityHoverCardDetails/EntityHoverCardDetails';
import type { getEntityHoverCardIcon } from './entityHoverCardIcon';

export interface EntityHoverCardBodyProps {
  view: HoverCardView;
  isForbidden?: boolean;
  /** The entity could not be read (not found, server error). */
  isUnavailable?: boolean;
  viewMoreHref?: string;
  /** Shown with the type visuals, e.g. a pipeline run status on a lineage edge. */
  extraInfo?: ReactNode;
  /** In place of `view.title`, when the title is a control, such as a user card's profile link. */
  title?: ReactNode;
}

const TINT_TONES = new Set<string>(['error', 'warning', 'success']);

/** The status tone the card takes, for a view that asks to be tinted by it. */
const getStatusTone = (
  view: HoverCardView,
  status: HoverCardView['status']
): ContextCardTone | undefined =>
  view.tintByStatus && status && TINT_TONES.has(status.status)
    ? (status.status as ContextCardTone)
    : undefined;

let loadedIconLookup: typeof getEntityHoverCardIcon | undefined;

const loadIconLookup = () =>
  import('./entityHoverCardIcon').then((m) => {
    loadedIconLookup = m.getEntityHoverCardIcon;

    return loadedIconLookup;
  });

/** A person's avatar, an app's own icon, or the type's glyph, the last two once their lookup has loaded. */
const useHeaderIcon = (view: HoverCardView) => {
  const [getIcon, setGetIcon] = useState(() => loadedIconLookup);

  useEffect(() => {
    let active = true;
    if (!getIcon) {
      loadIconLookup().then((lookup) => {
        if (active) {
          setGetIcon(() => lookup);
        }
      });
    }

    return () => {
      active = false;
    };
  }, [getIcon]);

  return view.avatarName ? (
    <ProfilePicture name={view.avatarName} size="md" />
  ) : (
    getIcon?.(view.entityType, view.appName)
  );
};

/** The hover card's slots for one entity. The card and its surface come from `ContextHoverCard`. */
export const EntityHoverCardBody = ({
  view,
  isForbidden = false,
  isUnavailable = false,
  viewMoreHref,
  extraInfo,
  title,
}: EntityHoverCardBodyProps) => {
  const { t } = useTranslation();
  const status = isForbidden ? undefined : view.status;
  const tone = getStatusTone(view, status);
  const headerIcon = useHeaderIcon(view);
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
      {tone && <ContextCard.Tone tone={tone} />}
      {status && (
        <ContextCard.Status
          label={status.label}
          status={status.status}
          time={status.time}
        />
      )}
      <ContextCard.Header
        icon={headerIcon}
        iconSrc={view.iconSrc}
        path={view.path}
        title={title ?? view.title}
        titleBadge={
          view.titleBadge && (
            <Badge color={view.titleBadge.color} size="sm" type="color">
              {view.titleBadge.label}
            </Badge>
          )
        }
        typeLabel={view.typeLabel}
      />
      {content}
    </>
  );
};
