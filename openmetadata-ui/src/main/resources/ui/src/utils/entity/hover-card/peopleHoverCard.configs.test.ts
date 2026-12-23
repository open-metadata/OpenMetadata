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
import type { TFunction } from 'i18next';
import { EntityType } from '../../../enums/entity.enum';
import { SearchIndex } from '../../../enums/search.enum';
import type { Bot } from '../../../generated/entity/bot';
import type { Persona } from '../../../generated/entity/teams/persona';
import type { Role } from '../../../generated/entity/teams/role';
import { Team, TeamType } from '../../../generated/entity/teams/team';
import type { User } from '../../../generated/entity/teams/user';
import { getBotByName } from '../../../rest/botsAPI';
import { getPersonaByName } from '../../../rest/PersonaAPI';
import { getRoleByName } from '../../../rest/rolesAPIV1';
import { searchQuery } from '../../../rest/searchAPI';
import { getTeamByName } from '../../../rest/teamsAPI';
import { getUserByName } from '../../../rest/userAPI';
import { getTermQuery } from '../../SearchPureUtils';
import { HOVER_CARD_CONFIGS } from './hoverCard.configs';
import { HOVER_CARD_FAMILY_BY_TYPE } from './hoverCard.constants';
import type { HoverCardLiveFact, HoverCardView } from './hoverCard.types';
import {
  BOT_HOVER_CARD_CONFIG,
  PERSONA_HOVER_CARD_CONFIG,
  ROLE_HOVER_CARD_CONFIG,
  TEAM_HOVER_CARD_CONFIG,
  USER_HOVER_CARD_CONFIG,
} from './peopleHoverCard.configs';

jest.mock('../../../rest/botsAPI', () => ({ getBotByName: jest.fn() }));
jest.mock('../../../rest/PersonaAPI', () => ({ getPersonaByName: jest.fn() }));
jest.mock('../../../rest/rolesAPIV1', () => ({
  getPolicyByName: jest.fn(),
  getRoleByName: jest.fn(),
}));
jest.mock('../../../rest/searchAPI', () => ({ searchQuery: jest.fn() }));
jest.mock('../../../rest/teamsAPI', () => ({ getTeamByName: jest.fn() }));
jest.mock('../../../rest/userAPI', () => ({ getUserByName: jest.fn() }));

// Keys stay readable, with their interpolation values.
const t = ((key: string, options?: Record<string, unknown>) =>
  options ? `${key}${JSON.stringify(options)}` : key) as unknown as TFunction;

const ref = (id: string, type: string, name: string) => ({ id, type, name });
const SALES = ref('t1', 'team', 'Sales');
const MARKETING = ref('t2', 'team', 'Marketing');
const STEWARD = ref('r1', 'role', 'DataSteward');
const CONSUMER = ref('r2', 'role', 'DataConsumer');
const ENGINEER = ref('p1', 'persona', 'DataEngineer');
const SALES_DOMAIN = ref('d1', 'domain', 'Sales');

const pillValues = (view: HoverCardView) =>
  Object.fromEntries(view.pills.map((pill) => [pill.id, pill.value]));

const rowIds = (view: HoverCardView) => view.rows.map((row) => row.id);

const factById = <E>(facts: HoverCardLiveFact<E>[] | undefined, id: string) =>
  facts?.find((fact) => fact.id === id);

const PEOPLE_TYPES = [
  EntityType.USER,
  EntityType.TEAM,
  EntityType.ROLE,
  EntityType.PERSONA,
];

describe('people hover-card configs', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    (searchQuery as jest.Mock).mockResolvedValue({
      hits: { total: { value: 42 } },
    });
  });

  it('registers the five types; bots keep the AI family', () => {
    for (const type of [...PEOPLE_TYPES, EntityType.BOT]) {
      expect(HOVER_CARD_CONFIGS[type]).toBeDefined();
    }
    for (const type of PEOPLE_TYPES) {
      expect(HOVER_CARD_FAMILY_BY_TYPE[type]).toBe('people');
    }

    expect(HOVER_CARD_FAMILY_BY_TYPE[EntityType.BOT]).toBe('ai');
  });

  describe('user', () => {
    const AARON = {
      id: 'u1',
      name: 'aaron_johnson0',
      displayName: 'Aaron Johnson',
      email: 'aaron.j@example.com',
      isAdmin: true,
      teams: [SALES, MARKETING],
      roles: [STEWARD],
      personas: [ENGINEER],
      domains: [SALES_DOMAIN],
    } as User;

    it('full: avatar, Admin, handle and email, Teams, then the first two rows', () => {
      const view = USER_HOVER_CARD_CONFIG.toCard(AARON, 'aaron_johnson0', t);

      expect(view.title).toBe('Aaron Johnson');
      expect(view.avatarName).toBe('aaron_johnson0');
      expect(view.titleBadge).toEqual({
        id: 'admin',
        label: 'label.admin',
        color: 'blue',
      });
      expect(view.path).toEqual(['@aaron_johnson0', 'aaron.j@example.com']);
      expect(pillValues(view)).toEqual({ teams: 2 });
      // In priority order; the card keeps the first two with values.
      expect(rowIds(view)).toEqual(['teams', 'roles', 'personas', 'domains']);
    });

    it('sparse: no badge, the handle alone, nothing in the rows', () => {
      const view = USER_HOVER_CARD_CONFIG.toCard(
        { id: 'u2', name: 'laura', email: '' } as User,
        'laura',
        t
      );

      expect(view.title).toBe('laura');
      expect(view.titleBadge).toBeUndefined();
      expect(view.path).toEqual(['@laura']);
      expect(pillValues(view)).toEqual({ teams: undefined });
      expect(view.rows).toEqual([
        { kind: 'refs', id: 'teams', label: 'label.team-plural', refs: [] },
        { kind: 'refs', id: 'roles', label: 'label.role-plural', refs: [] },
        { kind: 'refs', id: 'personas', label: 'label.persona', refs: [] },
        { kind: 'domains', id: 'domains', label: 'label.domain', domains: [] },
      ]);
    });

    it('shows a default persona when it is the only one', () => {
      const view = USER_HOVER_CARD_CONFIG.toCard(
        { id: 'u3', name: 'x', defaultPersona: ENGINEER } as User,
        'x',
        t
      );
      const personas = view.rows.find((row) => row.id === 'personas');

      expect(personas).toEqual({
        kind: 'refs',
        id: 'personas',
        label: 'label.persona',
        refs: [ENGINEER],
      });
    });

    it('fetches its teams, roles, personas and domains, deleted ones too', async () => {
      await USER_HOVER_CARD_CONFIG.fetch?.(
        'aaron_johnson0',
        USER_HOVER_CARD_CONFIG.fields
      );

      expect(getUserByName).toHaveBeenCalledWith('aaron_johnson0', {
        fields: 'teams,roles,personas,defaultPersona,domains,profile',
        include: 'all',
      });
    });

    it('counts what it owns as the user page does: its own and its teams', async () => {
      const result = await factById(
        USER_HOVER_CARD_CONFIG.liveFacts,
        'owns'
      )?.load(AARON, 'aaron_johnson0', t);

      expect(searchQuery).toHaveBeenCalledWith({
        query: '',
        pageNumber: 1,
        pageSize: 0,
        queryFilter: getTermQuery(
          { 'owners.id': ['t1', 't2', 'u1'] },
          'should',
          1
        ),
        searchIndex: SearchIndex.ALL,
        trackTotalHits: true,
      });
      expect(result?.pills).toEqual([
        { id: 'owns', label: 'label.owns', value: 42 },
      ]);
    });

    it('counts what it follows', async () => {
      await factById(USER_HOVER_CARD_CONFIG.liveFacts, 'follows')?.load(
        AARON,
        'aaron_johnson0',
        t
      );

      expect((searchQuery as jest.Mock).mock.calls[0][0].queryFilter).toEqual({
        query: {
          bool: {
            minimum_should_match: 1,
            must_not: [{ term: { entityType: 'tableColumn' } }],
            should: [{ term: { followers: 'u1' } }],
          },
        },
      });
    });
  });

  describe('team', () => {
    it('full: type and Joinable, Users, Sub Teams, parents as the path, default roles', async () => {
      const view = TEAM_HOVER_CARD_CONFIG.toCard(
        {
          id: 't1',
          name: 'Sales',
          teamType: TeamType.Department,
          isJoinable: true,
          userCount: 48,
          childrenCount: 3,
          parents: [ref('o1', 'team', 'Organization')],
          defaultRoles: [CONSUMER],
        } as Team,
        'Sales',
        t
      );
      await TEAM_HOVER_CARD_CONFIG.fetch?.(
        'Sales',
        TEAM_HOVER_CARD_CONFIG.fields
      );

      expect(view.badges?.map((badge) => badge.label)).toEqual([
        'Department',
        'label.joinable',
      ]);
      expect(view.path).toEqual(['Organization']);
      expect(pillValues(view)).toEqual({ users: 48, 'sub-teams': 3 });
      expect(view.rows).toEqual([
        {
          kind: 'refs',
          id: 'default-roles',
          label: 'label.default-role-plural',
          refs: [CONSUMER],
        },
      ]);
      expect(getTeamByName).toHaveBeenCalledWith('Sales', {
        fields: 'userCount,childrenCount,defaultRoles,parents',
        include: 'all',
      });
    });

    it('sparse: no badges, no path', () => {
      const view = TEAM_HOVER_CARD_CONFIG.toCard(
        { id: 't9', name: 'Ops' } as Team,
        'Ops',
        t
      );

      expect(view.badges).toEqual([]);
      expect(view.path).toEqual([]);
      expect(pillValues(view)).toEqual({
        users: undefined,
        'sub-teams': undefined,
      });
    });
  });

  describe('role', () => {
    it('full: policies and teams from the role, users counted by search', async () => {
      const role = {
        id: 'r1',
        name: 'DataSteward',
        displayName: 'Data Steward',
        policies: [1, 2, 3, 4].map((i) => ref(`p${i}`, 'policy', `p${i}`)),
        teams: [SALES, MARKETING, ref('t3', 'team', 'Finance')],
      } as Role;
      const view = ROLE_HOVER_CARD_CONFIG.toCard(role, 'DataSteward', t);
      const result = await factById(
        ROLE_HOVER_CARD_CONFIG.liveFacts,
        'users'
      )?.load(role, 'DataSteward', t);
      await ROLE_HOVER_CARD_CONFIG.fetch?.(
        'DataSteward',
        ROLE_HOVER_CARD_CONFIG.fields
      );

      expect(pillValues(view)).toEqual({ policies: 4, teams: 3 });
      expect(searchQuery).toHaveBeenCalledWith(
        expect.objectContaining({
          pageSize: 0,
          queryFilter: getTermQuery({ 'roles.id': 'r1' }),
          searchIndex: SearchIndex.USER,
          trackTotalHits: true,
        })
      );
      expect(result?.pills).toEqual([
        { id: 'users', label: 'label.user-plural', value: 42 },
      ]);
      // The role's users are never listed.
      expect(getRoleByName).toHaveBeenCalledWith(
        'DataSteward',
        'policies,teams'
      );
    });

    it('sparse: no counts', () => {
      const view = ROLE_HOVER_CARD_CONFIG.toCard(
        { id: 'r9', name: 'Empty' } as Role,
        'Empty',
        t
      );

      expect(pillValues(view)).toEqual({
        policies: undefined,
        teams: undefined,
      });
    });
  });

  describe('persona', () => {
    it('full: its user count and domains, without listing its users', async () => {
      const view = PERSONA_HOVER_CARD_CONFIG.toCard(
        {
          id: 'p1',
          name: 'DataEngineer',
          displayName: 'Data Engineer',
          userCount: 64,
          domains: [SALES_DOMAIN],
        } as Persona,
        'DataEngineer',
        t
      );
      await PERSONA_HOVER_CARD_CONFIG.fetch?.(
        'DataEngineer',
        PERSONA_HOVER_CARD_CONFIG.fields
      );

      expect(pillValues(view)).toEqual({ users: 64 });
      expect(view.rows).toEqual([
        {
          kind: 'domains',
          id: 'domains',
          label: 'label.domain-plural',
          domains: [SALES_DOMAIN],
        },
      ]);
      expect(getPersonaByName).toHaveBeenCalledWith(
        'DataEngineer',
        'userCount,domains'
      );
    });
  });

  describe('bot', () => {
    const BOT_USER = ref('u9', 'user', 'ingestion-bot');

    it('full: its bot user as a row, its roles read from that user', async () => {
      (getUserByName as jest.Mock).mockResolvedValue({
        roles: [ref('r5', 'role', 'IngestionBotRole')],
      });
      const bot = { id: 'b1', name: 'ingestion-bot', botUser: BOT_USER } as Bot;
      const view = BOT_HOVER_CARD_CONFIG.toCard(bot, 'ingestion-bot', t);
      const result = await factById(
        BOT_HOVER_CARD_CONFIG.liveFacts,
        'roles'
      )?.load(bot, 'ingestion-bot', t);
      await BOT_HOVER_CARD_CONFIG.fetch?.(
        'ingestion-bot',
        BOT_HOVER_CARD_CONFIG.fields
      );

      expect(view.rows).toEqual([
        {
          kind: 'people',
          id: 'bot-user',
          label: 'label.bot-user',
          people: [BOT_USER],
        },
      ]);
      expect(getUserByName).toHaveBeenCalledWith('ingestion-bot', {
        fields: 'roles',
      });
      expect(result?.pills).toEqual([
        { id: 'roles', label: 'label.role-plural', value: 'IngestionBotRole' },
      ]);
      expect(getBotByName).toHaveBeenCalledWith('ingestion-bot', {
        fields: 'botUser',
        include: 'all',
      });
    });

    it('without a bot user, the roles fact does not apply', () => {
      expect(
        factById(BOT_HOVER_CARD_CONFIG.liveFacts, 'roles')?.load(
          { id: 'b2', name: 'orphan' } as Bot,
          'orphan',
          t
        )
      ).toBeNull();
      expect(getUserByName).not.toHaveBeenCalled();
    });

    it('a bot user with no roles leaves the pill without a value', async () => {
      (getUserByName as jest.Mock).mockResolvedValue({ roles: [] });
      const result = await factById(
        BOT_HOVER_CARD_CONFIG.liveFacts,
        'roles'
      )?.load({ id: 'b3', name: 'b', botUser: BOT_USER } as Bot, 'b', t);

      expect(result?.pills?.[0].value).toBeUndefined();
    });
  });
});
