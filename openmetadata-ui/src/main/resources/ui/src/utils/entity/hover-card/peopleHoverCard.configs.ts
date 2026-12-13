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
import { compact } from 'lodash';
import { EntityType } from '../../../enums/entity.enum';
import { SearchIndex } from '../../../enums/search.enum';
import type { Bot } from '../../../generated/entity/bot';
import type { Persona } from '../../../generated/entity/teams/persona';
import type { Role } from '../../../generated/entity/teams/role';
import type { Team } from '../../../generated/entity/teams/team';
import type { User } from '../../../generated/entity/teams/user';
import type { EntityReference } from '../../../generated/entity/type';
import { Include } from '../../../generated/type/include';
import { getBotByName } from '../../../rest/botsAPI';
import { getPersonaByName } from '../../../rest/PersonaAPI';
import { getRoleByName } from '../../../rest/rolesAPIV1';
import { getTeamByName } from '../../../rest/teamsAPI';
import { getUserByName } from '../../../rest/userAPI';
import { getEntityName } from '../../EntityNameUtils';
import { getTermQuery } from '../../SearchPureUtils';
import {
  getGovernanceHoverCardView,
  getPeopleRow,
  getSearchCountFact,
} from './governanceHoverCard.configs';
import type {
  HoverCardBadge,
  HoverCardConfig,
  HoverCardFactResult,
  HoverCardRow,
} from './hoverCard.types';

const getRefsRow = (
  id: string,
  label: string,
  refs?: EntityReference[]
): HoverCardRow => ({ kind: 'refs', id, label, refs: refs ?? [] });

const getDomainsRow = (
  label: string,
  domains?: EntityReference[]
): HoverCardRow => ({
  kind: 'domains',
  id: 'domains',
  label,
  domains: domains ?? [],
});

/** Every persona the user has; only a default one when that is all there is. */
const getUserPersonas = (user: User) =>
  user.personas?.length ? user.personas : compact([user.defaultPersona]);

export const USER_HOVER_CARD_CONFIG: HoverCardConfig<User> = {
  fields: 'teams,roles,personas,defaultPersona,domains,profile',
  // A deactivated user still loads, so the card shows them as Deleted.
  fetch: (fqn, fields) => getUserByName(fqn, { fields, include: Include.All }),
  toCard: (user, fqn, t) => ({
    ...getGovernanceHoverCardView(user, EntityType.USER, fqn, t, {
      // The login and the email tell two people with one display name apart.
      path: compact([`@${user.name}`, user.email]),
      pills: [
        {
          id: 'teams',
          label: t('label.team-plural'),
          value: user.teams?.length,
        },
      ],
      // The card keeps the first two that have values (the epic's row limit).
      rows: [
        // Names, not a stack of team avatars: a user's teams are read by name.
        getRefsRow('teams', t('label.team-plural'), user.teams),
        getRefsRow('roles', t('label.role-plural'), user.roles),
        getRefsRow('personas', t('label.persona'), getUserPersonas(user)),
        getDomainsRow(t('label.domain'), user.domains),
      ],
    }),
    avatarName: user.name,
    titleBadge: user.isAdmin
      ? { id: 'admin', label: t('label.admin'), color: 'blue' }
      : undefined,
  }),
  liveFacts: [
    // What the user page lists under My Data: assets owned by the user or
    // by one of their teams.
    getSearchCountFact<User>({
      id: 'owns',
      labelKey: 'label.owns',
      searchIndex: SearchIndex.ALL,
      getQueryFilter: (_fqn, user) =>
        getTermQuery(
          {
            'owners.id': [
              ...(user.teams ?? []).map((team) => team.id),
              user.id,
            ],
          },
          'should',
          1
        ),
    }),
    getSearchCountFact<User>({
      id: 'follows',
      labelKey: 'label.follows',
      searchIndex: SearchIndex.ALL,
      getQueryFilter: (_fqn, user) =>
        getTermQuery({ followers: user.id }, 'should', 1),
    }),
  ],
};

const getTeamBadges = (team: Team, t: (key: string) => string) => {
  const badges: HoverCardBadge[] = [];

  if (team.teamType) {
    badges.push({ id: 'team-type', label: team.teamType, color: 'gray' });
  }
  if (team.isJoinable) {
    badges.push({ id: 'joinable', label: t('label.joinable'), color: 'gray' });
  }

  return badges;
};

export const TEAM_HOVER_CARD_CONFIG: HoverCardConfig<Team> = {
  fields: 'userCount,childrenCount,defaultRoles,parents',
  fetch: (fqn, fields) => getTeamByName(fqn, { fields, include: Include.All }),
  toCard: (team, fqn, t) =>
    getGovernanceHoverCardView(team, EntityType.TEAM, fqn, t, {
      // A team's FQN is its name alone; its place is its parents.
      path: (team.parents ?? []).map((parent) => getEntityName(parent)),
      badges: getTeamBadges(team, t),
      pills: [
        {
          id: 'users',
          label: t('label.user-plural'),
          value: team.userCount,
        },
        {
          id: 'sub-teams',
          label: t('label.sub-team-plural'),
          value: team.childrenCount,
        },
      ],
      rows: [
        getRefsRow(
          'default-roles',
          t('label.default-role-plural'),
          team.defaultRoles
        ),
      ],
    }),
};

export const ROLE_HOVER_CARD_CONFIG: HoverCardConfig<Role> = {
  // A role's users are counted by search, never listed: a role such as
  // DataConsumer can hold every user.
  fields: 'policies,teams',
  fetch: (fqn, fields) => getRoleByName(fqn, fields),
  toCard: (role, fqn, t) =>
    getGovernanceHoverCardView(role, EntityType.ROLE, fqn, t, {
      pills: [
        {
          id: 'policies',
          label: t('label.policy-plural'),
          value: role.policies?.length,
        },
        {
          id: 'teams',
          label: t('label.team-plural'),
          value: role.teams?.length,
        },
      ],
    }),
  liveFacts: [
    getSearchCountFact<Role>({
      id: 'users',
      labelKey: 'label.user-plural',
      searchIndex: SearchIndex.USER,
      getQueryFilter: (_fqn, role) => getTermQuery({ 'roles.id': role.id }),
    }),
  ],
};

export const PERSONA_HOVER_CARD_CONFIG: HoverCardConfig<Persona> = {
  // `userCount` is counted on the server; `users` would list them all.
  fields: 'userCount,domains',
  fetch: (fqn, fields) => getPersonaByName(fqn, fields),
  toCard: (persona, fqn, t) =>
    getGovernanceHoverCardView(persona, EntityType.PERSONA, fqn, t, {
      pills: [
        {
          id: 'users',
          label: t('label.user-plural'),
          value: persona.userCount,
        },
      ],
      rows: [getDomainsRow(t('label.domain-plural'), persona.domains)],
    }),
};

export const BOT_HOVER_CARD_CONFIG: HoverCardConfig<Bot> = {
  fields: 'botUser',
  fetch: (fqn, fields) => getBotByName(fqn, { fields, include: Include.All }),
  toCard: (bot, fqn, t) =>
    getGovernanceHoverCardView(bot, EntityType.BOT, fqn, t, {
      rows: [
        getPeopleRow('bot-user', t('label.bot-user'), compact([bot.botUser])),
      ],
    }),
  liveFacts: [
    {
      id: 'roles',
      pills: (t) => [{ id: 'roles', label: t('label.role-plural') }],
      // A bot's access is its bot user's roles, read from that user.
      load: (bot, _fqn, t): Promise<HoverCardFactResult> | null =>
        bot.botUser?.name
          ? getUserByName(bot.botUser.name, { fields: 'roles' }).then(
              (user) => ({
                pills: [
                  {
                    id: 'roles',
                    label: t('label.role-plural'),
                    value: user.roles?.length
                      ? user.roles.map((role) => getEntityName(role)).join(', ')
                      : undefined,
                  },
                ],
              })
            )
          : null,
    },
  ],
};
