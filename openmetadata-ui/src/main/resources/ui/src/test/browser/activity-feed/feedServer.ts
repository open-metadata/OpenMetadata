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
import { applyPatch, deepClone, Operation } from 'fast-json-patch';
import { escapeRegExp } from 'lodash';
import { http, HttpResponse } from 'msw';
import {
  ActivityEvent,
  ActivityEventType,
} from '../../../generated/entity/activity/activityEvent';
import {
  Conversation,
  ConversationReply,
  ConversationSource,
  Reaction,
  ReactionType,
} from '../../../generated/entity/feed/conversation';
import { EntityReference } from '../../../generated/type/entityReference';
import { uid } from '../fixtures/entities';
import { worker } from '../msw';

/** `<#E::type::fqn>` for `ref`. */
export const linkOf = (ref: EntityReference) =>
  `<#E::${ref.type}::${ref.fullyQualifiedName}>`;

/** A change event on `entity`, as `/api/v1/activity` returns it. */
export const activityOf = (
  i: number,
  entity: EntityReference,
  actor: EntityReference,
  overrides: Partial<ActivityEvent> = {}
): ActivityEvent => ({
  id: uid('ac71e7e1', i),
  eventType: ActivityEventType.DescriptionUpdated,
  entity,
  about: linkOf(entity),
  actor,
  fieldName: 'description',
  summary: `Activity ${i}`,
  newValue: `Activity ${i}`,
  reactions: [],
  timestamp: Date.UTC(2026, 0, i),
  ...overrides,
});

/** A conversation `createdBy` started about `about` (an entity link). */
export const conversationOf = (
  i: number,
  entity: EntityReference,
  createdBy: EntityReference,
  overrides: Partial<Conversation> = {}
): Conversation => ({
  id: uid('c0a7e75a', i),
  about: linkOf(entity),
  entityRef: entity,
  createdBy,
  message: `Conversation ${i}`,
  source: ConversationSource.User,
  reactions: [],
  replies: [],
  replyCount: 0,
  resolved: false,
  createdAt: Date.UTC(2026, 0, i),
  updatedAt: Date.UTC(2026, 0, i),
  ...overrides,
});

export interface FeedServer {
  event: (id: string) => ActivityEvent;
  conversation: (id: string) => Conversation | undefined;
  /** The replies of the activity event or conversation `id`. */
  replies: (id: string) => ConversationReply[];
  /** Every write the page sent: `METHOD path`, in order. */
  writes: string[];
  /** The query of every conversation list read, in order. */
  conversationReads: URLSearchParams[];
  /** The query of every entity activity read, in order. */
  activityReads: URLSearchParams[];
}

const newestFirst = <T extends { createdAt?: number; timestamp?: number }>(
  a: T,
  b: T
) => (b.timestamp ?? b.createdAt ?? 0) - (a.timestamp ?? a.createdAt ?? 0);

const toggle = (
  reactions: Reaction[] | undefined,
  reactionType: string,
  user: EntityReference,
  add: boolean
): Reaction[] => {
  const others = (reactions ?? []).filter(
    (r) => !(r.reactionType === reactionType && r.user.id === user.id)
  );

  return add
    ? [...others, { reactionType: reactionType as ReactionType, user }]
    : others;
};

/** A user a Mentions read can name, and the teams whose mentions reach them. */
export interface FeedPerson {
  user: EntityReference;
  teams?: string[];
}

const page = <T>(all: T[], limit: string | null) =>
  HttpResponse.json({
    data: limit === null ? all : all.slice(0, Number(limit)),
    paging: { total: all.length },
  });

/**
 * The activity and conversation endpoints of an entity's feed, answered from
 * an in-memory store as ActivityResource and ConversationResource do: an
 * entity's activity by FQN, its conversations by entity link (with its
 * fields' when asked), the MENTIONS filter, replies (an activity's live in a
 * container that shares the event's id), reactions per user, and reply edit
 * and delete. `actor` is the signed-in user; `people` are the users a
 * Mentions read may ask for by id, with the names of their teams.
 */
export const serveFeed = (
  events: ActivityEvent[],
  conversations: Conversation[],
  actor: EntityReference,
  people: FeedPerson[] = []
): FeedServer => {
  const eventStore = new Map(events.map((e) => [e.id, deepClone(e)]));
  const threads = new Map<string, Conversation>(
    conversations.map((c) => [c.id, deepClone(c)])
  );
  let nextReply = 0;
  // Ids for conversations the page starts, clear of the seeded ones.
  let nextConversation = 1000;
  const server: FeedServer = {
    event: (id) => eventStore.get(id) as ActivityEvent,
    conversation: (id) => threads.get(id),
    replies: (id) => threads.get(id)?.replies ?? [],
    writes: [],
    conversationReads: [],
    activityReads: [],
  };
  const record = (request: Request) => {
    server.writes.push(
      `${request.method} ${new URL(request.url).pathname.replace(
        '/api/v1',
        ''
      )}`
    );
  };
  // An activity's reply container, created on its first reply.
  const container = (id: string): Conversation => {
    const existing = threads.get(id);
    if (existing) {
      return existing;
    }
    const event = server.event(id);
    const created: Conversation = {
      id,
      about: event.about ?? linkOf(event.entity),
      entityRef: event.entity,
      activityEventId: id,
      source: ConversationSource.Activity,
      replies: [],
      replyCount: 0,
      resolved: false,
      createdAt: event.timestamp,
      updatedAt: event.timestamp,
    };
    threads.set(id, created);

    return created;
  };
  const addReply = (id: string, message: string) => {
    nextReply += 1;
    const thread = container(id);
    const reply: ConversationReply = {
      id: uid('4e91e5aa', nextReply),
      conversationId: id,
      author: actor,
      message,
      reactions: [],
      createdAt: Date.now(),
      updatedAt: Date.now(),
    };
    thread.replies = [...(thread.replies ?? []), reply];
    thread.replyCount = thread.replies.length;
    thread.updatedAt = reply.updatedAt;

    return reply;
  };
  const changeReply = (
    id: string,
    replyId: string,
    change: (reply: ConversationReply) => ConversationReply | undefined
  ) => {
    const thread = threads.get(id) as Conversation;
    const before = thread.replies?.find((r) => r.id === replyId);
    const after = before && change(deepClone(before));
    // A change that returns nothing deletes the reply.
    thread.replies = (thread.replies ?? [])
      .map((r) => (r.id === replyId ? after : r))
      .filter((r): r is ConversationReply => r !== undefined);
    thread.replyCount = thread.replies.length;

    return HttpResponse.json(after ?? before);
  };
  const directory = new Map(
    [{ user: actor }, ...people].map((p) => [p.user.id, p])
  );
  // ConversationFilter: MENTIONS for a user lists the conversations whose
  // message or replies mention that user or one of their teams. An unknown
  // id resolves to nobody, so it matches nothing.
  const mentionPattern = (userId: string) => {
    const person = directory.get(userId);
    const links = person
      ? [
          `user::${person.user.name}`,
          ...(person.teams ?? []).map((team) => `team::${team}`),
        ]
      : [];

    return new RegExp(
      `<#E::(${links.map(escapeRegExp).join('|') || '(?!)'})[|>]`
    );
  };
  const mentions = (c: Conversation, pattern: RegExp) =>
    [c.message, ...(c.replies ?? []).map((r) => r.message)].some(
      (m) => m !== undefined && pattern.test(m)
    );
  const isAbout = (c: Conversation, link: string | null, fields: boolean) =>
    !link ||
    c.about === link ||
    (fields && c.about.startsWith(link.replace(/>$/, '::')));

  worker.use(
    http.get(
      '/api/v1/activity/entity/:type/name/:fqn',
      ({ request, params }) => {
        const query = new URL(request.url).searchParams;
        server.activityReads.push(query);

        return page(
          [...eventStore.values()]
            .filter((e) => e.entity.fullyQualifiedName === params.fqn)
            .sort(newestFirst),
          query.get('limit')
        );
      }
    ),
    http.get('/api/v1/activity/:id/replies', ({ params }) =>
      HttpResponse.json({
        data: server.replies(String(params.id)),
        paging: { total: server.replies(String(params.id)).length },
      })
    ),
    http.post('/api/v1/activity/:id/replies', async ({ request, params }) => {
      record(request);
      const { message } = (await request.json()) as { message: string };

      return HttpResponse.json(addReply(String(params.id), message), {
        status: 201,
      });
    }),
    http.put('/api/v1/activity/:id/reaction/:type', ({ request, params }) => {
      record(request);
      const event = server.event(String(params.id));
      event.reactions = toggle(
        event.reactions,
        String(params.type),
        actor,
        true
      );

      return HttpResponse.json(event);
    }),
    http.delete(
      '/api/v1/activity/:id/reaction/:type',
      ({ request, params }) => {
        record(request);
        const event = server.event(String(params.id));
        event.reactions = toggle(
          event.reactions,
          String(params.type),
          actor,
          false
        );

        return HttpResponse.json(event);
      }
    ),
    http.get('/api/v1/conversations', ({ request }) => {
      const query = new URL(request.url).searchParams;
      server.conversationReads.push(query);
      const link = query.get('entityLink');
      const fields = query.get('includeFields') === 'true';
      // Without a userId the server applies no user predicate at all.
      const userId = query.get('userId');
      const mentioned =
        query.get('filterType') === 'MENTIONS' && userId
          ? mentionPattern(userId)
          : undefined;

      return page(
        [...threads.values()]
          .filter((c) => c.source !== ConversationSource.Activity)
          .filter((c) => isAbout(c, link, fields))
          .filter((c) => mentioned === undefined || mentions(c, mentioned))
          .sort(
            (a, b) =>
              (b.updatedAt ?? b.createdAt) - (a.updatedAt ?? a.createdAt)
          ),
        query.get('limit')
      );
    }),
    http.get('/api/v1/conversations/:id', ({ params }) =>
      threads.has(String(params.id))
        ? HttpResponse.json(threads.get(String(params.id)))
        : HttpResponse.json(
            { code: 404, message: `conversation ${params.id} not found` },
            { status: 404 }
          )
    ),
    http.get('/api/v1/conversations/:id/replies', ({ params }) =>
      HttpResponse.json({
        data: server.replies(String(params.id)),
        paging: { total: server.replies(String(params.id)).length },
      })
    ),
    http.post(
      '/api/v1/conversations/:id/replies',
      async ({ request, params }) => {
        record(request);
        const { message } = (await request.json()) as { message: string };

        return HttpResponse.json(addReply(String(params.id), message), {
          status: 201,
        });
      }
    ),
    http.patch(
      '/api/v1/conversations/:id/replies/:replyId',
      async ({ request, params }) => {
        record(request);
        const ops = (await request.json()) as Operation[];

        return changeReply(
          String(params.id),
          String(params.replyId),
          (reply) => applyPatch(reply, ops).newDocument
        );
      }
    ),
    http.delete(
      '/api/v1/conversations/:id/replies/:replyId',
      ({ request, params }) => {
        record(request);

        return changeReply(
          String(params.id),
          String(params.replyId),
          () => undefined
        );
      }
    ),
    http.put(
      '/api/v1/conversations/:id/replies/:replyId/reaction/:type',
      ({ request, params }) => {
        record(request);

        return changeReply(String(params.id), String(params.replyId), (r) => ({
          ...r,
          reactions: toggle(r.reactions, String(params.type), actor, true),
        }));
      }
    ),
    http.put(
      '/api/v1/conversations/:id/reaction/:type',
      ({ request, params }) => {
        record(request);
        const thread = threads.get(String(params.id)) as Conversation;
        thread.reactions = toggle(
          thread.reactions,
          String(params.type),
          actor,
          true
        );

        return HttpResponse.json(thread);
      }
    ),
    http.post('/api/v1/conversations', async ({ request }) => {
      record(request);
      const body = (await request.json()) as { message: string; about: string };
      const [type, fqn] = body.about.replace(/^<#E::|>$/g, '').split('::');
      nextConversation += 1;
      const created = conversationOf(
        nextConversation,
        {
          id: uid('e0717e00', nextConversation),
          type,
          fullyQualifiedName: fqn,
        },
        actor,
        {
          ...body,
          createdAt: Date.now(),
          updatedAt: Date.now(),
        }
      );
      threads.set(created.id, created);

      return HttpResponse.json(created, { status: 201 });
    })
  );

  return server;
};

/** One read of an activity view: its path under `/activity` and its query. */
export interface ActivityViewRead {
  view: string;
  query: URLSearchParams;
}

/**
 * The activity views the AI-mode feeds read, as ActivityResource answers
 * them: `/activity` (All), `/activity/my-feed`, `/activity/following`,
 * `/activity/about` (an entity and its fields, by `entityLink`) from `events`;
 * `/activity/mentions` from `mentions`, by `entityLink` when one is sent.
 * Returns every read, in order. Opt-in beside `serveFeed`, whose tests read
 * these views empty.
 */
export const serveActivityViews = (
  events: ActivityEvent[],
  mentions: ActivityEvent[] = []
): ActivityViewRead[] => {
  const reads: ActivityViewRead[] = [];
  const isAbout = (e: ActivityEvent, link: string | null) =>
    !link ||
    e.about === link ||
    Boolean(e.about?.startsWith(link.replace(/>$/, '::')));
  const view =
    (name: string, from: ActivityEvent[]) =>
    ({ request }: { request: Request }) => {
      const query = new URL(request.url).searchParams;
      reads.push({ view: name, query });

      return page(
        from
          .filter((e) => isAbout(e, query.get('entityLink')))
          .sort(newestFirst),
        query.get('limit')
      );
    };

  worker.use(
    http.get('/api/v1/activity', view('', events)),
    http.get('/api/v1/activity/about', view('about', events)),
    http.get('/api/v1/activity/my-feed', view('my-feed', events)),
    http.get('/api/v1/activity/following', view('following', events)),
    http.get('/api/v1/activity/mentions', view('mentions', mentions))
  );

  return reads;
};
