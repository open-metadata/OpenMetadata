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

import {
  AppMicrosoftTeams,
  Gchat as GChatIcon,
  Slack as SlackIcon,
  Webhook,
} from '@openmetadata/ui-core-components/icons';
import { isEmpty, isUndefined } from 'lodash';
import { ExtraInfo } from 'Models';
import {
  MS_TEAMS_ICON_CLASS,
  SUBSCRIPTION_WEBHOOK,
} from '../constants/Teams.constants';
import { TeamType } from '../generated/entity/teams/team';
import { EntityReference, User } from '../generated/entity/teams/user';
import { t } from './i18next/LocalUtil';

export const getDeleteMessagePostFix = (
  teamName: string,
  deleteType: string
) => {
  return t('message.delete-team-message', {
    teamName,
    deleteType,
  });
};

/**
 * To get webhook svg icon
 * @param item webhook key
 * @returns SvgComponent
 */
export const getWebhookIcon = (item: SUBSCRIPTION_WEBHOOK): SvgComponent => {
  switch (item) {
    case SUBSCRIPTION_WEBHOOK.SLACK:
      return SlackIcon;

    case SUBSCRIPTION_WEBHOOK.G_CHAT:
      return GChatIcon;

    case SUBSCRIPTION_WEBHOOK.GENERIC:
      return Webhook;

    default:
      return AppMicrosoftTeams;
  }
};

export const getWebhookIconClassName = (item: SUBSCRIPTION_WEBHOOK) =>
  getWebhookIcon(item) === AppMicrosoftTeams ? MS_TEAMS_ICON_CLASS : undefined;
export const getTeamOptionsFromType = (parentType: TeamType) => {
  switch (parentType) {
    case TeamType.Organization:
      return [
        TeamType.BusinessUnit,
        TeamType.Division,
        TeamType.Department,
        TeamType.Group,
      ];
    case TeamType.BusinessUnit:
      return [TeamType.Division, TeamType.Department, TeamType.Group];
    case TeamType.Division:
      return [TeamType.Division, TeamType.Department, TeamType.Group];
    case TeamType.Department:
      return [TeamType.Department, TeamType.Group];
    case TeamType.Group:
      return [TeamType.Group];
  }
};

/**
 * Restricting the drop of team based on the team type
 * Group: Can't have any child team
 * Division: Can have only Department and Group
 * Department: Can have only Group
 */

export const isDropRestricted = (
  dragTeamType?: TeamType,
  dropTeamType?: TeamType
) => {
  const isRestrictedDivisionDrop =
    dropTeamType === TeamType.Division &&
    dragTeamType === TeamType.BusinessUnit;
  const isRestrictedDepartmentDrop =
    (dropTeamType === TeamType.Department &&
      dragTeamType === TeamType.BusinessUnit) ||
    (dropTeamType === TeamType.Department &&
      dragTeamType === TeamType.Division);

  return (
    dropTeamType === TeamType.Group ||
    isRestrictedDivisionDrop ||
    isRestrictedDepartmentDrop
  );
};

export const getNonDeletedTeams = (teams: EntityReference[]) => {
  return teams.filter((t) => !t.deleted);
};

export const getTeamsUser = (
  data: ExtraInfo,
  currentUser: User
): Record<string, string | undefined> | undefined => {
  if (!isUndefined(data) && !isEmpty(data?.placeholderText || data?.id)) {
    const teams = currentUser?.teams;

    const dataFound = teams?.find((team) => {
      return data.id === team.id;
    });

    if (dataFound) {
      return {
        ownerName: (currentUser?.displayName || currentUser?.name) as string,
        id: currentUser?.id as string,
      };
    }
  }

  return undefined;
};
