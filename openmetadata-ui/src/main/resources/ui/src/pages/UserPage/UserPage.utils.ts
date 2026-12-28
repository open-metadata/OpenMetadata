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

/**
 * The fields of an update response to merge back into the user. A teams or
 * personas change also moves the inherited personas and the resolved default
 * (ADR:2026-12-21-unassigning-a-persona-drops-it-as-the-users-default).
 */
export const getUpdatedUserFields = (
  key: keyof User,
  response: User
): Partial<User> => {
  const personaFields = {
    inheritedPersonas: response.inheritedPersonas,
    defaultPersona: response.defaultPersona,
  };

  switch (key) {
    case 'roles':
      return { roles: response.roles, isAdmin: response.isAdmin };
    case 'teams':
      return {
        teams: response.teams,
        domains: response.domains,
        ...personaFields,
      };
    case 'personas':
      return { personas: response.personas, ...personaFields };
    default:
      return { [key]: response[key] };
  }
};
