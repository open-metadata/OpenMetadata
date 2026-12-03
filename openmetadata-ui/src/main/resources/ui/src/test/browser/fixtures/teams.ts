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
import { applyPatch, Operation } from 'fast-json-patch';
import { http, HttpResponse } from 'msw';
import { Team, TeamType } from '../../../generated/entity/teams/team';
import { User } from '../../../generated/entity/teams/user';
import { EntityReference } from '../../../generated/type/entityReference';
import Fqn from '../../../utils/Fqn';
import { worker } from '../msw';
import { serveEntity } from './entityPage';
import { cursorPage, serveList, serveSearch } from './paging';

export const ORGANIZATION: Team = {
  id: '0a8f0c1e-0000-4000-8000-0000000003ff',
  name: 'Organization',
  fullyQualifiedName: 'Organization',
  displayName: 'Organization',
  teamType: TeamType.Organization,
};

/** A Group team under Organization, shaped like `GET /v1/teams/name/{fqn}`. */
export const team = (overrides: Partial<Team> = {}): Team => ({
  id: '0a8f0c1e-0000-4000-8000-000000000301',
  name: 'pw_team',
  fullyQualifiedName: 'pw_team',
  displayName: 'PW Team',
  description: '',
  teamType: TeamType.Group,
  isJoinable: true,
  deleted: false,
  owners: [],
  users: [],
  userCount: 0,
  childrenCount: 0,
  defaultRoles: [],
  policies: [],
  domains: [],
  profile: {},
  parents: [
    {
      id: ORGANIZATION.id,
      type: 'team',
      name: ORGANIZATION.name,
      fullyQualifiedName: ORGANIZATION.fullyQualifiedName,
    },
  ],
  ...overrides,
});

/**
 * Serves a team details page: the team itself (PATCH applies, like the
 * server), its parent Organization, its member list, no child teams, no
 * personas and no owned assets.
 */
export const serveTeam = (stored: Team, members: User[] = []) => {
  const server = serveEntity('teams', stored);
  serveList('/api/v1/users', members);
  serveSearch('all', []);
  worker.use(
    http.get('/api/v1/personas', () =>
      HttpResponse.json({ data: [], paging: { total: 0 } })
    ),
    http.get(`/api/v1/teams/name/${ORGANIZATION.name}`, () =>
      HttpResponse.json(ORGANIZATION)
    ),
    http.get('/api/v1/teams', () =>
      HttpResponse.json({ data: [], paging: { total: 0 } })
    ),
    http.get('/api/v1/teams/assets/counts', () => HttpResponse.json({}))
  );

  return server;
};

const ref = (parent: Team) => ({
  id: parent.id,
  type: 'team',
  name: parent.name,
  fullyQualifiedName: parent.fullyQualifiedName,
});

/** A team of `teamType` placed under `parent` (Organization by default). */
export const childTeam = (
  name: string,
  teamType: TeamType,
  parent: Team = ORGANIZATION,
  n = 0
): Team =>
  team({
    id: `0a8f0c1e-0000-4000-8000-0000000004${String(n).padStart(2, '0')}`,
    name,
    // TeamRepository quotes a name that needs it (one with a dot).
    fullyQualifiedName: Fqn.build(name),
    displayName: name,
    teamType,
    parents: [ref(parent)],
  });

/**
 * Serves Organization and `teams` as one hierarchy the way TeamResource does:
 * `GET /teams?parentTeam=` lists a team's direct children (with their
 * childrenCount), `GET /teams/name/` reads one, and a PATCH that replaces
 * `parents` moves the team (removing them moves it to the root). Records
 * every PATCH body, team delete and member removal. `include=deleted` lists
 * only soft-deleted teams, as the server does.
 */
export const serveTeamTree = (
  teams: Team[],
  {
    members = [],
    assetCounts = {},
  }: {
    members?: User[];
    /** Keyed by team FQN, as `GET /teams/assets/counts` answers. */
    assetCounts?: Record<string, number>;
  } = {}
) => {
  const byId = new Map<string, Team>(
    [ORGANIZATION, ...teams].map((t) => [t.id, structuredClone(t)])
  );
  const patches: { name: string; ops: Operation[] }[] = [];
  const deletes: { name: string; query: string }[] = [];
  const removedMembers: string[] = [];
  // TeamRepository has quoteFqn on: it quotes the value before the lookup, so a
  // dotted team resolves by its bare name and by its quoted FQN alike. msw
  // hands path and query values over already decoded.
  const byFqn = (fqn: string) => {
    const quoted = Fqn.quoteName(fqn).toLowerCase();

    return [...byId.values()].find(
      (t) => t.fullyQualifiedName?.toLowerCase() === quoted
    );
  };
  const byName = (name: string) =>
    [...byId.values()].find((t) => t.name === name);
  // TeamRepository puts a team without parents under Organization.
  const parentId = (t: Team) =>
    t.teamType === TeamType.Organization
      ? undefined
      : t.parents?.[0]?.id ?? ORGANIZATION.id;
  const withCounts = (t: Team) => {
    const children = [...byId.values()].filter((c) => parentId(c) === t.id);

    return {
      ...t,
      childrenCount: children.length,
      parents: t.parents?.map((p) => {
        const parent = byId.get(p.id);

        return parent ? ref(parent) : p;
      }),
    };
  };

  worker.use(
    http.get('/api/v1/teams', ({ request }) => {
      const { searchParams } = new URL(request.url);
      const parent = byFqn(searchParams.get('parentTeam') ?? 'organization');
      const wantsDeleted = searchParams.get('include') === 'deleted';
      const data = [...byId.values()]
        .filter((t) => parent && parentId(t) === parent.id)
        .filter((t) => Boolean(t.deleted) === wantsDeleted)
        .map(withCounts);

      return HttpResponse.json({ data, paging: { total: data.length } });
    }),
    http.get('/api/v1/teams/name/:fqn', ({ params }) => {
      const found = byFqn(String(params.fqn));

      return found
        ? HttpResponse.json(withCounts(found))
        : HttpResponse.json({ code: 404 }, { status: 404 });
    }),
    http.patch('/api/v1/teams/:id', async ({ params, request }) => {
      const ops = (await request.json()) as Operation[];
      const current = byId.get(String(params.id));
      if (!current) {
        return HttpResponse.json({ code: 404 }, { status: 404 });
      }
      patches.push({ name: current.name, ops });
      const next = applyPatch(structuredClone(current), ops).newDocument;
      byId.set(next.id, next);

      return HttpResponse.json(withCounts(next));
    }),
    http.delete('/api/v1/teams/:id', ({ params, request }) => {
      const current = byId.get(String(params.id));
      if (!current) {
        return HttpResponse.json({ code: 404 }, { status: 404 });
      }
      deletes.push({ name: current.name, query: new URL(request.url).search });

      return HttpResponse.json(current);
    }),
    http.put('/api/v1/teams/:id/users', async ({ params, request }) => {
      const current = byId.get(String(params.id));
      if (!current) {
        return HttpResponse.json({ code: 404 }, { status: 404 });
      }
      const users = (await request.json()) as EntityReference[];
      const next = { ...current, users, userCount: users.length };
      byId.set(next.id, next);

      return HttpResponse.json(withCounts(next));
    }),
    http.delete('/api/v1/teams/:id/users/:userId', ({ params }) => {
      const current = byId.get(String(params.id));
      if (!current) {
        return HttpResponse.json({ code: 404 }, { status: 404 });
      }
      const userId = String(params.userId);
      removedMembers.push(userId);
      const users = current.users?.filter((u) => u.id !== userId) ?? [];
      const next = { ...current, users, userCount: users.length };
      byId.set(next.id, next);

      return HttpResponse.json(withCounts(next));
    }),
    http.get('/api/v1/teams/assets/counts', () =>
      HttpResponse.json(assetCounts)
    ),
    http.get('/api/v1/personas', () =>
      HttpResponse.json({ data: [], paging: { total: 0 } })
    ),
    http.get('/api/v1/users/name/:name', ({ params }) => {
      const found = members.find((m) => m.name === params.name);

      return found
        ? HttpResponse.json(found)
        : HttpResponse.json({ code: 404 }, { status: 404 });
    }),
    // `?team=` lists that team's current members; without it, every user.
    http.get('/api/v1/users', ({ request }) => {
      const url = new URL(request.url);
      const teamName = url.searchParams.get('team');
      const memberIds = teamName
        ? byName(teamName)?.users?.map((u) => u.id) ?? []
        : members.map((m) => m.id);

      return HttpResponse.json(
        cursorPage(
          members.filter((m) => memberIds.includes(m.id)),
          url
        )
      );
    })
  );
  serveSearch('all', []);

  return {
    patches,
    deletes,
    removedMembers,
    /** The team as the server holds it now, after every write so far. */
    current: (fqn: string) => {
      const found = byFqn(fqn);

      return found && withCounts(found);
    },
    parentOf: (fqn: string) => {
      const found = byFqn(fqn);
      const id = found && parentId(found);

      return id ? byId.get(id)?.fullyQualifiedName : undefined;
    },
  };
};

/** A node of `GET /teams/hierarchy`: a team and the teams under it. */
export interface HierarchyNode {
  id: string;
  name: string;
  fullyQualifiedName: string;
  displayName: string;
  teamType: TeamType;
  isJoinable?: boolean;
  children: HierarchyNode[];
}

/**
 * `GET /teams/hierarchy` the way TeamRepository.listHierarchy answers it:
 * with `isJoinable=true` it leaves out private teams (and what is under
 * them). Returns the `isJoinable` value of every request.
 */
export const serveTeamHierarchy = (nodes: HierarchyNode[]) => {
  const requests: (string | null)[] = [];
  const joinable = (list: HierarchyNode[]): HierarchyNode[] =>
    list
      .filter((node) => node.isJoinable !== false)
      .map((node) => ({ ...node, children: joinable(node.children) }));
  worker.use(
    http.get('/api/v1/teams/hierarchy', ({ request }) => {
      const isJoinable = new URL(request.url).searchParams.get('isJoinable');
      requests.push(isJoinable);

      return HttpResponse.json({
        data: isJoinable === 'true' ? joinable(nodes) : nodes,
      });
    })
  );

  return requests;
};
