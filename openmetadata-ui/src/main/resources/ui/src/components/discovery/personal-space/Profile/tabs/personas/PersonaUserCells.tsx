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

import { Typography } from '@openmetadata/ui-core-components';
import { User } from '../../../../../../generated/entity/teams/user';
import { EntityReference } from '../../../../../../generated/entity/type';
import { getEntityName } from '../../../../../../utils/EntityNameUtils';
import UserPopOverCard from '../../../../../common/PopOverCard/UserPopOverCard';

export const PersonaUserNameCell = ({ user }: { user: User }) => (
  <span className="tw:block tw:min-w-0" data-testid="persona-user-name">
    <UserPopOverCard
      showUserName
      className="tw:min-w-0 tw:overflow-hidden tw:text-sm tw:font-medium"
      displayName={getEntityName(user)}
      profileWidth={16}
      userName={user.name}
    />
  </span>
);

export const PersonaUserRefListCell = ({
  refs,
}: {
  refs?: EntityReference[];
}) =>
  refs?.length ? (
    <Typography className="tw:truncate tw:block" size="text-sm">
      {refs.map((ref) => getEntityName(ref)).join(', ')}
    </Typography>
  ) : (
    <span className="tw:text-sm tw:text-secondary">--</span>
  );
