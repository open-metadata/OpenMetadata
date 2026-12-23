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

import { FQN_SEPARATOR_CHAR } from '../../../../../../constants/char.constants';
import { EntityType } from '../../../../../../enums/entity.enum';
import { Document } from '../../../../../../generated/entity/docStore/document';
import {
  Persona,
  ProviderType,
} from '../../../../../../generated/entity/teams/persona';
import { User } from '../../../../../../generated/entity/teams/user';
import { EntityReference } from '../../../../../../generated/entity/type';
import { PersonaPreferences } from '../../../../../../generated/type/personaPreferences';
import { PREBUILT_LAYOUT_FQN_PREFIX } from './prebuiltPersona.constants';

export const isPrebuiltPersona = (persona?: Pick<Persona, 'provider'>) =>
  persona?.provider === ProviderType.System;

/**
 * Whether the visual customize mode is offered for a persona. The mode itself
 * works for every persona; this is the one place that limits who sees it.
 */
export const canCustomizeVisually = isPrebuiltPersona;

export const prebuiltLayoutFqn = (personaFqn: string) =>
  `${PREBUILT_LAYOUT_FQN_PREFIX}${FQN_SEPARATOR_CHAR}${personaFqn}`;

/** The first sentence, for the one-line header description. */
export const getShortDescription = (description = '') =>
  description.split(/(?<=\.)\s/, 1)[0];

/** Name of a copy: letters and digits only, unique without asking the server. */
export const getCopyName = (persona: Persona, now = Date.now()) =>
  `${persona.name}-copy-${now.toString(36)}`;

/** A layout copy for another persona; preferences are stored per persona id. */
export const copyLayoutData = (
  document: Document,
  source: Persona,
  target: Persona
): Document['data'] => ({
  ...document.data,
  personaPreferences: (
    (document.data?.personaPreferences ?? []) as PersonaPreferences[]
  )
    .filter(({ personaId }) => personaId === source.id)
    .map((preferences) => ({
      ...preferences,
      personaId: target.id,
      personaName: target.name,
    })),
});

/**
 * Members hold the persona directly or through a team whose default persona it
 * is. A persona with neither matches nobody, so it has no filter.
 */
export const getMembersQueryFilter = (
  users: EntityReference[],
  teams: EntityReference[]
): Record<string, unknown> | undefined => {
  const should = [
    ...(users.length ? [{ terms: { _id: users.map(({ id }) => id) } }] : []),
    ...(teams.length
      ? [{ terms: { 'teams.id': teams.map(({ id }) => id) } }]
      : []),
  ];

  return should.length
    ? { query: { bool: { should, minimum_should_match: 1 } } }
    : undefined;
};

export const getMemberSource = (
  user: User,
  users: EntityReference[],
  teams: EntityReference[]
) => {
  const userTeamIds = new Set(user.teams?.map(({ id }) => id));

  return {
    isDirect: users.some(({ id }) => id === user.id),
    teams: teams.filter(({ id }) => userTeamIds.has(id)),
  };
};

export const splitMembers = (members: EntityReference[]) => ({
  users: members.filter(({ type }) => type === EntityType.USER),
  teams: members.filter(({ type }) => type === EntityType.TEAM),
});
