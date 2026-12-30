/*
 *  Copyright 2024 Collate.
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
  ActivityOwnerChanged,
  AppMicrosoftTeams,
  Gchat as GChatIcon,
  Mail,
  Slack as SlackIcon,
  Star01,
  Teams,
  TextEditorMention,
  User01,
  Webhook,
} from '@openmetadata/ui-core-components/icons';
import { includes, isNil } from 'lodash';
import { MS_TEAMS_ICON_CLASS } from '../constants/Teams.constants';
import { SubscriptionCategory } from '../generated/events/eventSubscription';

const ALERT_DESTINATION_CATEGORY_ICONS = {
  Teams: Teams,
  Users: User01,
  Admins: ActivityOwnerChanged,
  Assignees: User01,
  Mentions: TextEditorMention,
  GChat: GChatIcon,
  Slack: SlackIcon,
  Email: Mail,
  MsTeams: AppMicrosoftTeams,
  Followers: Star01,
  Webhook: Webhook,
  Owners: User01,
};

export const getAlertDestinationCategoryIcons = (type: string) => {
  const Icon =
    ALERT_DESTINATION_CATEGORY_ICONS[
      type as keyof typeof ALERT_DESTINATION_CATEGORY_ICONS
    ];

  if (isNil(Icon)) {
    return null;
  }

  return (
    <Icon
      className={type === 'MsTeams' ? MS_TEAMS_ICON_CLASS : undefined}
      height={16}
      width={16}
    />
  );
};

export const checkIfDestinationIsInternal = (destinationName: string) => {
  const isDestinationInternal = includes(SubscriptionCategory, destinationName);

  return isDestinationInternal;
};

export const getConfigFieldFromDestinationType = (destinationType: string) => {
  switch (destinationType) {
    case SubscriptionCategory.Admins:
      return 'sendToAdmins';
    case SubscriptionCategory.Owners:
      return 'sendToOwners';
    case SubscriptionCategory.Followers:
      return 'sendToFollowers';
    default:
      return '';
  }
};
