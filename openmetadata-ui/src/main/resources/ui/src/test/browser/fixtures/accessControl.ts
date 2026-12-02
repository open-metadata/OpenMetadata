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
import { applyPatch, deepClone, Operation as JsonPatch } from 'fast-json-patch';
import { http, HttpResponse } from 'msw';
import { CreatePolicy } from '../../../generated/api/policies/createPolicy';
import { CreateRole } from '../../../generated/api/teams/createRole';
import {
  Effect,
  Operation,
  Policy,
  Rule,
} from '../../../generated/entity/policies/policy';
import { Role } from '../../../generated/entity/teams/role';
import { Team, TeamType } from '../../../generated/entity/teams/team';
import { User } from '../../../generated/entity/teams/user';
import { EntityReference } from '../../../generated/type/entityReference';
import { worker } from '../msw';
import { cursorPage } from './paging';

const id = (kind: string, n: number) =>
  `0a8f0c1e-0000-4000-8${kind}-${String(n).padStart(12, '0')}`;

export const VIEW_ALL_RULE: Rule = {
  name: 'PW-View-All-Rule',
  resources: ['All'],
  operations: [Operation.ViewAll],
  effect: Effect.Allow,
};

export const policy = (
  name: string,
  n: number,
  overrides: Partial<Policy> = {}
): Policy => ({
  id: id('001', n),
  name,
  fullyQualifiedName: name,
  displayName: name,
  description: '',
  rules: [VIEW_ALL_RULE],
  ...overrides,
});

/** Seeded policies (openmetadata-service/src/main/resources/json/data/policy). */
export const DATA_CONSUMER_POLICY = policy('DataConsumerPolicy', 1, {
  displayName: 'Data Consumer Policy',
});
export const DATA_STEWARD_POLICY = policy('DataStewardPolicy', 2, {
  displayName: 'Data Steward Policy',
});
export const ORGANIZATION_POLICY = policy('OrganizationPolicy', 3, {
  displayName: 'Organization Policy',
});
export const AUTO_CLASSIFICATION_BOT_POLICY = policy(
  'AutoClassificationBotPolicy',
  4,
  { displayName: 'AutoClassification Bot Policy' }
);
export const SEEDED_POLICIES = [
  DATA_CONSUMER_POLICY,
  DATA_STEWARD_POLICY,
  ORGANIZATION_POLICY,
  AUTO_CLASSIFICATION_BOT_POLICY,
];

export const ref = (
  entity: { id: string; name: string; fullyQualifiedName?: string },
  type: string
): EntityReference => ({
  id: entity.id,
  type,
  name: entity.name,
  fullyQualifiedName: entity.fullyQualifiedName ?? entity.name,
  displayName: (entity as { displayName?: string }).displayName,
});

export const role = (
  name: string,
  n: number,
  policies: Policy[],
  overrides: Partial<Role> = {}
): Role => ({
  id: id('002', n),
  name,
  fullyQualifiedName: name,
  displayName: name,
  description: '',
  policies: policies.map((p) => ref(p, 'policy')),
  ...overrides,
});

export const member = (n: number, roles: Role[] = []): User => ({
  id: id('003', n),
  name: `pw_member_${n}`,
  fullyQualifiedName: `pw_member_${n}`,
  displayName: `PW Member ${n}`,
  email: `pw_member_${n}@open-metadata.org`,
  roles: roles.map((r) => ref(r, 'role')),
});

export const ORGANIZATION: Team = {
  id: id('004', 1),
  name: 'Organization',
  fullyQualifiedName: 'Organization',
  displayName: 'Organization',
  teamType: TeamType.Organization,
  policies: [],
  defaultRoles: [],
};

type Store<T> = Map<string, T>;

const byFqn = <T extends { fullyQualifiedName?: string; name: string }>(
  store: Store<T>,
  fqn: string
) =>
  [...store.values()].find(
    (e) => (e.fullyQualifiedName ?? e.name).toLowerCase() === fqn.toLowerCase()
  );

const notFound = () => HttpResponse.json({ code: 404 }, { status: 404 });
const badRequest = (message: string) =>
  HttpResponse.json({ code: 400, message }, { status: 400 });

export interface AccessControlServer {
  role: (fqn: string) => Role | undefined;
  policy: (fqn: string) => Policy | undefined;
  user: (userId: string) => User | undefined;
  team: (fqn: string) => Team | undefined;
  roleCreates: CreateRole[];
  policyCreates: CreatePolicy[];
  /** JSON patch bodies, keyed `<endpoint>:<name>`, in order. */
  patches: { target: string; ops: JsonPatch[] }[];
  /** `<endpoint>:<name>?<query>` of each DELETE, in order. */
  deletes: string[];
}

/**
 * Roles, policies, users and teams the way RoleResource, PolicyResource,
 * UserResource and TeamResource answer them: lists page by cursor, lookups go
 * by FQN, PATCH applies the JSON patch, DELETE removes the entity. The
 * relationship fields are derived as the server derives them: a role's
 * `users` from the users holding it, its `teams` from teams that default to
 * it, and a policy's `roles` and `teams` from who references it. A role left
 * without policies is rejected (RoleRepository, EMPTY_POLICIES_IN_ROLE).
 */
export const serveAccessControl = ({
  roles = [],
  policies = SEEDED_POLICIES,
  users = [],
  teams = [ORGANIZATION],
}: {
  roles?: Role[];
  policies?: Policy[];
  users?: User[];
  teams?: Team[];
} = {}): AccessControlServer => {
  const roleStore: Store<Role> = new Map(
    roles.map((r) => [r.id, deepClone(r)])
  );
  const policyStore: Store<Policy> = new Map(
    policies.map((p) => [p.id, deepClone(p)])
  );
  const userStore: Store<User> = new Map(
    users.map((u) => [u.id, deepClone(u)])
  );
  const teamStore: Store<Team> = new Map(
    teams.map((t) => [t.id, deepClone(t)])
  );
  const server: AccessControlServer = {
    role: (fqn) => byFqn(roleStore, fqn),
    policy: (fqn) => byFqn(policyStore, fqn),
    user: (userId) => userStore.get(userId),
    team: (fqn) => byFqn(teamStore, fqn),
    roleCreates: [],
    policyCreates: [],
    patches: [],
    deletes: [],
  };
  let created = 100;

  // The server answers references with the referenced entity's current names.
  const hydrate = <T extends { id: string }>(
    refs: EntityReference[] | undefined,
    store: Store<T>,
    type: string
  ) =>
    (refs ?? []).map((r) => {
      const found = store.get(r.id) as
        | (T & { name: string; fullyQualifiedName?: string })
        | undefined;

      return found ? ref(found, type) : r;
    });

  const withRoleRelations = (r: Role): Role => ({
    ...r,
    policies: hydrate(r.policies, policyStore, 'policy'),
    users: [...userStore.values()]
      .filter((u) => u.roles?.some((ur) => ur.id === r.id))
      .map((u) => ref(u, 'user')),
    teams: [...teamStore.values()]
      .filter((t) => t.defaultRoles?.some((tr) => tr.id === r.id))
      .map((t) => ref(t, 'team')),
  });

  const withPolicyRelations = (p: Policy): Policy => ({
    ...p,
    roles: [...roleStore.values()]
      .filter((r) => r.policies?.some((rp) => rp.id === p.id))
      .map((r) => ref(r, 'role')),
    teams: [...teamStore.values()]
      .filter((t) => t.policies?.some((tp) => tp.id === p.id))
      .map((t) => ref(t, 'team')),
  });

  const resolvePolicies = (fqns: string[] = []) =>
    fqns
      .map((fqn) => byFqn(policyStore, fqn))
      .filter((p): p is Policy => Boolean(p))
      .map((p) => ref(p, 'policy'));

  const remove = <T extends { name: string }>(
    store: Store<T>,
    endpoint: string,
    request: Request,
    entityId: string
  ) => {
    const found = store.get(entityId);
    if (!found) {
      return notFound();
    }
    store.delete(entityId);
    server.deletes.push(
      `${endpoint}:${found.name}${new URL(request.url).search}`
    );

    return HttpResponse.json(found);
  };

  worker.use(
    http.get('/api/v1/roles', ({ request }) =>
      HttpResponse.json(
        cursorPage(
          [...roleStore.values()].map(withRoleRelations),
          new URL(request.url)
        )
      )
    ),
    http.get('/api/v1/roles/name/:fqn', ({ params }) => {
      const found = byFqn(roleStore, String(params.fqn));

      return found ? HttpResponse.json(withRoleRelations(found)) : notFound();
    }),
    http.post('/api/v1/roles', async ({ request }) => {
      const body = (await request.json()) as CreateRole;
      server.roleCreates.push(body);
      if (!body.policies?.length) {
        return badRequest('At least one policy is required to create a role');
      }
      const next = role(body.name, ++created, [], {
        displayName: body.displayName ?? body.name,
        description: body.description,
        policies: resolvePolicies(body.policies),
      });
      roleStore.set(next.id, next);

      return HttpResponse.json(withRoleRelations(next), { status: 201 });
    }),
    http.patch('/api/v1/roles/:id', async ({ params, request }) => {
      const current = roleStore.get(String(params.id));
      if (!current) {
        return notFound();
      }
      const ops = (await request.json()) as JsonPatch[];
      server.patches.push({ target: `roles:${current.name}`, ops });
      const patched = applyPatch(deepClone(current), ops).newDocument;
      if (!patched.policies?.length) {
        return badRequest('At least one policy is required in a role');
      }
      const next = {
        ...patched,
        policies: hydrate(patched.policies, policyStore, 'policy'),
      };
      roleStore.set(next.id, next);

      return HttpResponse.json(withRoleRelations(next));
    }),
    http.delete('/api/v1/roles/:id', ({ params, request }) =>
      remove(roleStore, 'roles', request, String(params.id))
    ),
    http.get('/api/v1/policies', ({ request }) =>
      HttpResponse.json(
        cursorPage(
          [...policyStore.values()].map(withPolicyRelations),
          new URL(request.url)
        )
      )
    ),
    http.get('/api/v1/policies/name/:fqn', ({ params }) => {
      const found = byFqn(policyStore, String(params.fqn));

      return found ? HttpResponse.json(withPolicyRelations(found)) : notFound();
    }),
    http.post('/api/v1/policies', async ({ request }) => {
      const body = (await request.json()) as CreatePolicy;
      server.policyCreates.push(body);
      const next = policy(body.name, ++created, {
        displayName: body.displayName ?? body.name,
        description: body.description,
        rules: body.rules,
      });
      policyStore.set(next.id, next);

      return HttpResponse.json(withPolicyRelations(next), { status: 201 });
    }),
    http.patch('/api/v1/policies/:id', async ({ params, request }) => {
      const current = policyStore.get(String(params.id));
      if (!current) {
        return notFound();
      }
      const ops = (await request.json()) as JsonPatch[];
      server.patches.push({ target: `policies:${current.name}`, ops });
      const next = applyPatch(deepClone(current), ops).newDocument;
      policyStore.set(next.id, next);

      return HttpResponse.json(withPolicyRelations(next));
    }),
    http.delete('/api/v1/policies/:id', ({ params, request }) =>
      remove(policyStore, 'policies', request, String(params.id))
    ),
    // What a rule may name: a slice of PolicyResource's resource descriptors.
    http.get('/api/v1/policies/resources', () =>
      HttpResponse.json({
        data: [
          { name: 'all', operations: [Operation.All, Operation.ViewAll] },
          {
            name: 'table',
            operations: [Operation.ViewAll, Operation.EditAll],
          },
        ],
        paging: { total: 2 },
      })
    ),
    http.get('/api/v1/policies/functions', () =>
      HttpResponse.json({ data: [], paging: { total: 0 } })
    ),
    http.get('/api/v1/users/:id', ({ params }) => {
      const found = userStore.get(String(params.id));

      return found ? HttpResponse.json(found) : notFound();
    }),
    http.patch('/api/v1/users/:id', async ({ params, request }) => {
      const current = userStore.get(String(params.id));
      if (!current) {
        return notFound();
      }
      const ops = (await request.json()) as JsonPatch[];
      server.patches.push({ target: `users:${current.name}`, ops });
      const next = applyPatch(deepClone(current), ops).newDocument;
      userStore.set(next.id, next);

      return HttpResponse.json(next);
    }),
    http.get('/api/v1/teams/name/:fqn', ({ params }) => {
      const found = byFqn(teamStore, String(params.fqn));

      return found ? HttpResponse.json(found) : notFound();
    }),
    http.patch('/api/v1/teams/:id', async ({ params, request }) => {
      const current = teamStore.get(String(params.id));
      if (!current) {
        return notFound();
      }
      const ops = (await request.json()) as JsonPatch[];
      server.patches.push({ target: `teams:${current.name}`, ops });
      const next = applyPatch(deepClone(current), ops).newDocument;
      teamStore.set(next.id, next);

      return HttpResponse.json(next);
    })
  );

  return server;
};
