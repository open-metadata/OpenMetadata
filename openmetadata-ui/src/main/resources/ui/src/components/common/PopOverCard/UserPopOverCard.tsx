/*
 *  Copyright 2022 Collate.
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

import { ContextHoverCard } from '@openmetadata/ui-core-components';
import classNames from 'classnames';
import { FC, MouseEvent, ReactNode } from 'react';
import { Link } from 'react-router-dom';
import { EntityType } from '../../../enums/entity.enum';
import { OwnerType } from '../../../enums/user.enum';
import { useEntityHoverCard } from '../../../hooks/entity/useEntityHoverCard';
import { useEntityPopoverData } from '../../../hooks/popover/useEntityPopoverData';
import { useUserLabel } from '../../../hooks/user-profile/useUserLabel';
import { getEntityName } from '../../../utils/EntityNameUtils';
import entityUtilClassBase from '../../../utils/EntityUtilClassBase';
import { EntityHoverCardBody } from '../../Entity/EntityHoverCardBody/EntityHoverCardBody';
import ProfilePicture from '../ProfilePicture/ProfilePicture';
import { UserPopOverCardProps } from './UserPopOverCard.interface';
import { getUserPopoverPath } from './UserPopOverCard.utils';

// A team card has no profile store entry; resolve its display name through the popover's own
// query, which the hover card reuses.
const TeamName: FC<{ teamName: string }> = ({ teamName }) => {
  const { data } = useEntityPopoverData(teamName, OwnerType.TEAM);

  return <>{getEntityName(data) || teamName}</>;
};

const getOwnerEntityType = (isTeam: boolean) =>
  isTeam ? EntityType.TEAM : EntityType.USER;

/**
 * Runs `onTitleClick` in place of the link, when the caller routes in-app.
 * The click never reaches the trigger's ancestors: React bubbles it out of
 * the card's portal, so a clickable row around an owner chip (a search card,
 * a quick link) would act on it too.
 */
const getTitleClickHandler =
  (onTitleClick?: () => void) => (event: MouseEvent) => {
    event.stopPropagation();
    if (onTitleClick) {
      event.preventDefault();
      onTitleClick();
    }
  };

/**
 * The user or team card. Its title links to the profile and keeps the
 * `user-name` / `team-name` test ids. It stays empty until the entity loads,
 * so the login never stands in for the display name (#6243); a card that
 * cannot be read names the login instead.
 */
const UserHoverCardContent: FC<{
  isTeam: boolean;
  userName: string;
  onTitleClick?: () => void;
}> = ({ isTeam, userName, onTitleClick }) => {
  const { view, isForbidden, isUnavailable, isLoaded, viewMoreHref } =
    useEntityHoverCard(getOwnerEntityType(isTeam), userName);
  let titleText = '';

  if (isLoaded) {
    titleText = view.title;
  } else if (isForbidden || isUnavailable) {
    titleText = userName;
  }

  return (
    <div className="tw:contents" data-testid="user-popover-card">
      <EntityHoverCardBody
        isForbidden={isForbidden}
        isUnavailable={isUnavailable}
        title={
          <Link
            data-card-control
            // `!` beats the legacy `.prose-typography a` rule (fonts.less),
            // which would draw the title in link blue at medium weight.
            className="tw:[font:inherit]! tw:text-inherit! tw:no-underline! tw:hover:underline!"
            data-testid={isTeam ? 'team-name' : 'user-name'}
            to={getUserPopoverPath(isTeam, userName)}
            onClick={getTitleClickHandler(onTitleClick)}>
            {titleText}
          </Link>
        }
        view={view}
        viewMoreHref={viewMoreHref}
      />
    </div>
  );
};

const UserPopOverCard: FC<UserPopOverCardProps> = ({
  userName,
  displayName,
  type = OwnerType.USER,
  showUserName = false,
  showUserProfile = true,
  children,
  className,
  profileWidth = 24,
  to,
  onTitleClick,
}) => {
  const isTeam = type === OwnerType.TEAM;
  const userLabel = useUserLabel({
    userName,
    displayName,
    enabled: showUserName && !children && !isTeam,
  });
  const label =
    isTeam && !displayName ? <TeamName teamName={userName} /> : userLabel;
  const profilePicture = (
    <ProfilePicture
      avatarType="outlined"
      isTeam={isTeam}
      name={userName}
      width={`${profileWidth}`}
    />
  );

  return (
    <ContextHoverCard
      card={
        <UserHoverCardContent
          isTeam={isTeam}
          userName={userName}
          onTitleClick={onTitleClick}
        />
      }
      family={entityUtilClassBase.getHoverCardFamily(
        getOwnerEntityType(isTeam)
      )}>
      {(children as ReactNode) ?? (
        <Link
          className={classNames(
            'assignee-item d-flex gap-1 cursor-pointer items-center',
            {
              'm-r-xs': !showUserName && showUserProfile,
            },
            className
          )}
          data-testid={userName}
          to={to ?? getUserPopoverPath(isTeam, userName)}
          onClick={getTitleClickHandler(onTitleClick)}>
          {showUserProfile ? profilePicture : null}
          {showUserName ? <span className="truncate">{label}</span> : null}
        </Link>
      )}
    </ContextHoverCard>
  );
};

export default UserPopOverCard;
