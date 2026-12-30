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
import { getUserEffectiveRoleRefs, getUserRoleRefs } from './UserRoleUtils';

describe('getUserRoleRefs', () => {
  const role = { id: 'r1', type: 'role', name: 'DataSteward' };

  it('returns the role entities of a non-admin', () => {
    expect(getUserRoleRefs({ roles: [role] }, 'Admin')).toEqual([role]);
    expect(getUserRoleRefs({}, 'Admin')).toEqual([]);
  });

  it('adds Admin first for an admin, with or without role entities', () => {
    const admin = {
      id: TERM_ADMIN,
      type: 'role',
      name: 'Admin',
      displayName: 'Admin',
    };

    expect(getUserRoleRefs({ isAdmin: true }, 'Admin')).toEqual([admin]);
    expect(getUserRoleRefs({ isAdmin: true, roles: [role] }, 'Admin')).toEqual([
      admin,
      role,
    ]);
  });
});

describe('getUserEffectiveRoleRefs', () => {
  const own = { id: 'r1', type: 'role', name: 'DataSteward' };
  const inherited = { id: 'r2', type: 'role', name: 'DataConsumer' };

  it('lists the roles inherited from teams after the own roles', () => {
    expect(
      getUserEffectiveRoleRefs(
        { roles: [own], inheritedRoles: [inherited] },
        'Admin'
      )
    ).toEqual([own, inherited]);
    expect(
      getUserEffectiveRoleRefs({ inheritedRoles: [inherited] }, 'Admin')
    ).toEqual([inherited]);
  });

  it('lists a role held both ways once', () => {
    expect(
      getUserEffectiveRoleRefs(
        { roles: [own], inheritedRoles: [{ ...own, inherited: true }] },
        'Admin'
      )
    ).toEqual([own]);
  });
});
