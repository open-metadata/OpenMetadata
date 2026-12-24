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

import { User } from '../../generated/entity/teams/user';
import { getUpdatedUserFields } from './UserPage.utils';

const teamPersona = { id: 'p1', type: 'persona', inherited: true };
const response = {
  id: 'u1',
  name: 'user',
  email: 'user@example.com',
  description: 'updated',
  roles: [{ id: 'r1', type: 'role' }],
  isAdmin: true,
  teams: [{ id: 't1', type: 'team' }],
  domains: [{ id: 'd1', type: 'domain' }],
  personas: [],
  inheritedPersonas: [teamPersona],
  defaultPersona: teamPersona,
} as User;

describe('getUpdatedUserFields', () => {
  it('takes roles and the admin flag for a roles change', () => {
    expect(getUpdatedUserFields('roles', response)).toEqual({
      roles: response.roles,
      isAdmin: true,
    });
  });

  it('takes the inherited domains and personas for a teams change', () => {
    expect(getUpdatedUserFields('teams', response)).toEqual({
      teams: response.teams,
      domains: response.domains,
      inheritedPersonas: [teamPersona],
      defaultPersona: teamPersona,
    });
  });

  it('takes the resolved default persona for a personas change', () => {
    expect(getUpdatedUserFields('personas', response)).toEqual({
      personas: [],
      inheritedPersonas: [teamPersona],
      defaultPersona: teamPersona,
    });
  });

  it('takes only the changed field otherwise', () => {
    expect(getUpdatedUserFields('description', response)).toEqual({
      description: 'updated',
    });
  });
});
