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
import { CreateUser } from '../../../generated/api/teams/createUser';
import { User } from '../../../generated/entity/teams/user';
import { EntityReference } from '../../../generated/type/entityReference';
import { worker } from '../msw';
import { cursorPage, searchPage } from './paging';

/** A plain (non-admin, non-bot) user, shaped like `GET /v1/users/name/{name}`. */
export const person = (n: number, overrides: Partial<User> = {}): User => ({
  id: `0a8f0c1e-0000-4000-8000-0000000009${String(n).padStart(2, '0')}`,
  name: `pw_user_${n}`,
  fullyQualifiedName: `pw_user_${n}`,
  displayName: `PW User ${n}`,
  email: `pw_user_${n}@example.com`,
  isAdmin: false,
  isBot: false,
  deleted: false,
  teams: [],
  roles: [],
  personas: [],
  ...overrides,
});

export const DATA_CONSUMER_ROLE = {
  id: '0a8f0c1e-0000-4000-8000-0000000000e2',
  type: 'role',
  name: 'DataConsumer',
  fullyQualifiedName: 'DataConsumer',
  displayName: 'Data Consumer',
};

/**
 * Serves the UserResource endpoints the Users pages call, as the server does
 * for them: the list (`include=deleted` lists only soft-deleted users, any
 * other value only active ones; `isAdmin=true` lists admins), the user search
 * index, lookups by name or id, PATCH (applies the JSON
 * patch and fills in the references it stores), soft and hard DELETE,
 * restore, and create (409 when the email or name is taken), plus the
 * persona list. The search matches `q` against each user's fields.
 * Records every write.
 */
export const serveUsers = (
  initial: User[],
  {
    personas = [],
    refs = [],
  }: {
    personas?: EntityReference[];
    /** Entities a PATCH may reference; the server answers with them in full. */
    refs?: EntityReference[];
  } = {}
) => {
  const known = new Map(
    [...personas, ...refs].map((ref) => [ref.id, ref] as const)
  );
  // The server hydrates the references a PATCH stores (name, displayName...).
  const hydrate = (user: User): User => {
    const full = (ref: EntityReference) => ({ ...ref, ...known.get(ref.id) });

    return {
      ...user,
      roles: user.roles?.map(full),
      teams: user.teams?.map(full),
      personas: user.personas?.map(full),
      domains: user.domains?.map(full),
      defaultPersona: user.defaultPersona && full(user.defaultPersona),
    };
  };
  const byId = new Map<string, User>(
    initial.map((u) => [u.id, structuredClone(u)])
  );
  const creates: CreateUser[] = [];
  const listCalls: URL[] = [];
  const searchCalls: URL[] = [];
  const deletes: { name: string; query: string }[] = [];
  const restores: string[] = [];
  const patches: { name: string; ops: Operation[] }[] = [];
  const byName = (name: string) =>
    [...byId.values()].find((u) => u.name === decodeURIComponent(name));
  const notFound = () => HttpResponse.json({ code: 404 }, { status: 404 });

  worker.use(
    http.get('/api/v1/personas', ({ request }) =>
      HttpResponse.json(cursorPage(personas, new URL(request.url)))
    ),
    http.get('/api/v1/users', ({ request }) => {
      const url = new URL(request.url);
      listCalls.push(url);
      const wantsDeleted = url.searchParams.get('include') === 'deleted';
      const adminsOnly = url.searchParams.get('isAdmin') === 'true';

      return HttpResponse.json(
        cursorPage(
          [...byId.values()].filter(
            (u) =>
              !u.isBot &&
              Boolean(u.deleted) === wantsDeleted &&
              (!adminsOnly || u.isAdmin)
          ),
          url
        )
      );
    }),
    http.get('/api/v1/search/query', ({ request }) => {
      const url = new URL(request.url);
      if (!(url.searchParams.get('index') ?? '').includes('user')) {
        return undefined;
      }
      searchCalls.push(url);
      const deleted = url.searchParams.get('deleted') === 'true';

      return HttpResponse.json(
        searchPage(
          [...byId.values()].filter((u) => Boolean(u.deleted) === deleted),
          url
        )
      );
    }),
    http.get('/api/v1/users/name/:name', ({ params }) => {
      const found = byName(String(params.name));

      return found ? HttpResponse.json(found) : notFound();
    }),
    http.get('/api/v1/users/:id', ({ params }) => {
      // Named routes have their own handlers and are not user IDs.
      if (params.id === 'online' || params.id === 'loggedInUser') {
        return undefined;
      }
      const found = byId.get(String(params.id));

      return found ? HttpResponse.json(found) : notFound();
    }),
    http.post('/api/v1/users', async ({ request }) => {
      const body = (await request.json()) as CreateUser;
      creates.push(body);
      // UserResource answers 409 for a taken email or name.
      const taken = [...byId.values()].some(
        (u) => u.email === body.email || u.name === body.name
      );

      if (taken) {
        return HttpResponse.json(
          { code: 409, message: 'Entity already exists' },
          { status: 409 }
        );
      }
      const created = hydrate({
        ...body,
        id: `new-${creates.length}`,
        fullyQualifiedName: body.name,
        // The server answers with the roles as references.
        roles: body.roles?.map((id) => ({ id, type: 'role' })),
        teams: body.teams?.map((id) => ({ id, type: 'team' })),
        personas: body.personas,
        defaultPersona: body.defaultPersona,
        domains: undefined,
      } as User);
      byId.set(created.id, created);

      return HttpResponse.json(created, { status: 201 });
    }),
    http.put('/api/v1/users/restore', async ({ request }) => {
      const { id } = (await request.json()) as { id: string };
      const current = byId.get(id);
      if (!current) {
        return notFound();
      }
      restores.push(current.name);
      const next = { ...current, deleted: false };
      byId.set(id, next);

      return HttpResponse.json(next);
    }),
    http.patch('/api/v1/users/:id', async ({ params, request }) => {
      const current = byId.get(String(params.id));
      if (!current) {
        return notFound();
      }
      const ops = (await request.json()) as Operation[];
      patches.push({ name: current.name, ops });
      const next = hydrate(
        applyPatch(structuredClone(current), ops).newDocument
      );
      byId.set(next.id, next);

      return HttpResponse.json(next);
    }),
    http.delete('/api/v1/users/:id', ({ params, request }) => {
      const current = byId.get(String(params.id));
      if (!current) {
        return notFound();
      }
      const url = new URL(request.url);
      deletes.push({ name: current.name, query: url.search });
      const hard = url.searchParams.get('hardDelete') === 'true';
      if (hard) {
        byId.delete(current.id);
      } else {
        byId.set(current.id, { ...current, deleted: true });
      }

      return HttpResponse.json({ ...current, deleted: true });
    })
  );

  return {
    creates,
    /** Every `GET /users` and user-index search the page sent, in order. */
    listCalls,
    searchCalls,
    deletes,
    restores,
    patches,
    current: (name: string) => byName(name),
  };
};
