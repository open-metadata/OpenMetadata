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
import { Bot, ProviderType } from '../../../generated/entity/bot';
import {
  AuthenticationMechanism,
  AuthType,
  JWTTokenExpiry,
  User,
} from '../../../generated/entity/teams/user';
import { worker } from '../msw';
import { cursorPage, RecordedCall } from './paging';

/** A bot and the bot user it owns, as BotRepository stores them. */
export interface BotRecord {
  bot: Bot;
  user: User;
  auth: AuthenticationMechanism;
}

const id = (prefix: string, i: number) =>
  `${prefix}-0000-4000-8000-${String(i).padStart(12, '0')}`;

/**
 * A JWT whose payload carries `iat`, so pages that read the issue time from
 * the token work as they do with a real one. The signature is never checked.
 */
export const fakeJwt = (issuedAtMs = Date.now()) =>
  [
    btoa(JSON.stringify({ alg: 'RS256', typ: 'JWT' })),
    btoa(JSON.stringify({ iat: Math.floor(issuedAtMs / 1000) })),
    'signature',
  ].join('.');

export const botRecord = (
  name: string,
  i: number,
  {
    displayName = name,
    description,
    provider = ProviderType.User,
    deleted = false,
    token = true,
  }: {
    displayName?: string;
    description?: string;
    provider?: ProviderType;
    deleted?: boolean;
    token?: boolean;
  } = {}
): BotRecord => {
  const user: User = {
    id: id('0b0b0b0b', i),
    name,
    fullyQualifiedName: name,
    displayName,
    email: `${name}@open-metadata.org`,
    isBot: true,
    isAdmin: false,
    deleted,
    roles: [],
    inheritedRoles: [],
    teams: [],
  };

  return {
    user,
    bot: {
      id: id('0b0b0b0c', i),
      name,
      fullyQualifiedName: name,
      displayName,
      description,
      provider,
      deleted,
      version: 0.1,
      botUser: {
        id: user.id,
        type: 'user',
        name,
        fullyQualifiedName: name,
        displayName,
      },
    },
    auth: {
      authType: AuthType.Jwt,
      config: token
        ? { JWTToken: fakeJwt(), JWTTokenExpiry: JWTTokenExpiry.Unlimited }
        : undefined,
    },
  };
};

export const INGESTION_BOT = botRecord('ingestion-bot', 1, {
  displayName: 'ingestion-bot',
  provider: ProviderType.System,
});

export interface BotServer {
  records: BotRecord[];
  listCalls: RecordedCall[];
  searchCalls: RecordedCall[];
  patches: { id: string; ops: Operation[] }[];
  revokes: string[];
  generates: { id: string; JWTTokenExpiry: string }[];
  deletes: URL[];
  restores: string[];
}

const byFqn = (records: BotRecord[], fqn: string) =>
  records.find((r) => r.bot.fullyQualifiedName === fqn);

/**
 * BotResource, the bot users' UserResource endpoints and the user search
 * index, over one mutable list of bots. Mutations change the records, so a
 * page's refetch shows what the server would.
 */
export const serveBots = (initial: BotRecord[]): BotServer => {
  const server: BotServer = {
    // A copy, so one test's edits never reach the next one's bots.
    records: structuredClone(initial),
    listCalls: [],
    searchCalls: [],
    patches: [],
    revokes: [],
    generates: [],
    deletes: [],
    restores: [],
  };
  const userById = (userId: string) =>
    server.records.find((r) => r.user.id === userId);

  worker.use(
    // The bot pages' role pickers: no roles to offer.
    http.get('/api/v1/roles/search', () =>
      HttpResponse.json({ data: [], paging: { total: 0 } })
    ),
    http.get('/api/v1/bots', ({ request }) => {
      const url = new URL(request.url);
      server.listCalls.push(url);
      const showDeleted = url.searchParams.get('include') === 'deleted';
      const bots = server.records
        .filter((r) => Boolean(r.bot.deleted) === showDeleted)
        .map((r) => r.bot);

      return HttpResponse.json(cursorPage(bots, url));
    }),
    http.get('/api/v1/bots/name/:fqn', ({ params }) => {
      const record = byFqn(server.records, String(params.fqn));

      return record
        ? HttpResponse.json(record.bot)
        : HttpResponse.json({ code: 404 }, { status: 404 });
    }),
    http.patch('/api/v1/bots/:id', async ({ params, request }) => {
      const record = server.records.find((r) => r.bot.id === params.id);
      const ops = (await request.json()) as Operation[];
      server.patches.push({ id: String(params.id), ops });
      if (!record) {
        return HttpResponse.json({ code: 404 }, { status: 404 });
      }
      record.bot = applyPatch(structuredClone(record.bot), ops).newDocument;

      return HttpResponse.json(record.bot);
    }),
    http.delete('/api/v1/bots/:id', ({ params, request }) => {
      server.deletes.push(new URL(request.url));
      const hard = new URL(request.url).searchParams.get('hardDelete');
      server.records = server.records.flatMap((r) => {
        if (r.bot.id !== params.id) {
          return [r];
        }

        return hard === 'true'
          ? []
          : [{ ...r, bot: { ...r.bot, deleted: true } }];
      });

      return HttpResponse.json({ id: params.id });
    }),
    http.put('/api/v1/bots/restore', async ({ request }) => {
      const { id: botId } = (await request.json()) as { id: string };
      server.restores.push(botId);
      const record = server.records.find((r) => r.bot.id === botId);
      if (record) {
        record.bot = { ...record.bot, deleted: false };
      }

      return HttpResponse.json(record?.bot);
    }),
    http.get('/api/v1/users/name/:fqn', ({ params }) => {
      const record = server.records.find(
        (r) => r.user.fullyQualifiedName === params.fqn
      );

      return record
        ? HttpResponse.json(record.user)
        : HttpResponse.json({ code: 404 }, { status: 404 });
    }),
    http.get('/api/v1/users/auth-mechanism/:id', ({ params }) => {
      const record = userById(String(params.id));

      return HttpResponse.json(record?.auth ?? { authType: AuthType.Jwt });
    }),
    http.put('/api/v1/users/revokeToken', async ({ request }) => {
      const { id: userId } = (await request.json()) as { id: string };
      server.revokes.push(userId);
      const record = userById(userId);
      if (record) {
        // UserResource keeps the config and blanks the token.
        record.auth = {
          authType: AuthType.Jwt,
          config: { JWTToken: '' } as AuthenticationMechanism['config'],
        };
      }

      return HttpResponse.json(record?.user);
    }),
    http.post('/api/v1/users/generateToken', async ({ request }) => {
      const body = (await request.json()) as {
        id: string;
        JWTTokenExpiry: string;
      };
      server.generates.push(body);
      const record = userById(body.id);
      const days = Number(body.JWTTokenExpiry);
      const config = {
        JWTToken: fakeJwt(),
        JWTTokenExpiry: body.JWTTokenExpiry,
        // UserResource answers the epoch millis the token stops working.
        ...(Number.isNaN(days)
          ? {}
          : { JWTTokenExpiresAt: Date.now() + days * 24 * 60 * 60 * 1000 }),
      } as AuthenticationMechanism['config'];
      if (record) {
        record.auth = { authType: AuthType.Jwt, config };
      }

      return HttpResponse.json(config);
    }),
    // The bot lists search bot users in the user index by wildcard on the
    // fields the query names; match them the way that query would.
    http.get('/api/v1/search/query', ({ request }) => {
      const url = new URL(request.url);
      if (!(url.searchParams.get('index') ?? '').includes('user')) {
        return undefined;
      }
      server.searchCalls.push(url);
      const filter = JSON.parse(url.searchParams.get('query_filter') ?? '{}');
      const should: { wildcard: Record<string, { value: string }> }[] =
        filter.query?.bool?.should ?? [];
      const showDeleted = url.searchParams.get('deleted') === 'true';
      const hits = server.records
        .filter((r) => Boolean(r.user.deleted) === showDeleted)
        .map((r) => r.user)
        .filter((user) =>
          should.some(({ wildcard }) =>
            Object.entries(wildcard).some(([field, { value }]) => {
              const term = value.replaceAll('*', '').replaceAll('\\', '');
              const key = field.replace('.keyword', '') as keyof User;

              return String(user[key] ?? '')
                .toLowerCase()
                .includes(term.toLowerCase());
            })
          )
        );

      return HttpResponse.json({
        hits: {
          total: { value: hits.length, relation: 'eq' },
          hits: hits.map((source) => ({
            _index: 'user_search_index',
            _id: source.id,
            _source: source,
          })),
        },
        aggregations: {},
      });
    })
  );

  return server;
};
