/*
 *  Copyright 2025 Collate.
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

import { TERM_ADMIN } from '../constants/constants';
import type { EntityReference, User } from '../generated/entity/teams/user';

// Admin is stored as `isAdmin`, not as a role entity, so it is surfaced as a
// synthetic role (id TERM_ADMIN) — first, so a list cap never hides it.
// Kept apart from UsersPureUtils so the user hover card and tables don't pull
// moment and the API helpers into every route that renders them.
export const getUserRoleRefs = (
  user: Pick<User, 'roles' | 'isAdmin'>,
  adminLabel: string
): EntityReference[] => [
  ...(user.isAdmin
    ? [
        {
          id: TERM_ADMIN,
          type: 'role',
          name: adminLabel,
          displayName: adminLabel,
        },
      ]
    : []),
  ...(user.roles ?? []),
];

// What a read-only list shows: every role the user holds, the roles inherited
// from their teams after their own, each role once. Editors and exports keep
// getUserRoleRefs, since inherited roles are not the user's to change.
export const getUserEffectiveRoleRefs = (
  user: Pick<User, 'roles' | 'isAdmin' | 'inheritedRoles'>,
  adminLabel: string
): EntityReference[] => {
  const own = getUserRoleRefs(user, adminLabel);
  const ownIds = new Set(own.map((role) => role.id));

  return [
    ...own,
    ...(user.inheritedRoles ?? []).filter((role) => !ownIds.has(role.id)),
  ];
};
