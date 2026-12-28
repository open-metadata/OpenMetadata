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
import { http, HttpResponse } from 'msw';
import { CreateContextMemory } from '../../../generated/api/context/createContextMemory';
import {
  ContextMemory,
  ContextMemoryStatus,
} from '../../../generated/entity/context/contextMemory';
import { EntityReference } from '../../../generated/type/entityReference';
import { EMPTY_LIST, worker } from '../msw';
import { offsetPage } from './paging';
import { Persona, servePersona } from './personas';

export const MEMORIES_API = '/api/v1/contextCenter/memories';

export const userRef = ({ user }: Persona): EntityReference => ({
  id: user.id,
  name: user.name,
  displayName: user.displayName,
  type: 'user',
});

export const AUTHOR: EntityReference = {
  id: '0a8f0c1e-0000-4000-8000-0000000000f1',
  name: 'pw_memory_author',
  displayName: 'PW Memory Author',
  type: 'user',
};

export const memoryId = (i: number) =>
  `0a8f0c1e-0000-4000-8000-${String(i).padStart(12, 'a')}`;

export const memoryOf = (
  name: string,
  owner: EntityReference,
  id: string,
  overrides: Partial<ContextMemory> = {}
): ContextMemory => ({
  id,
  name,
  fullyQualifiedName: name,
  title: `PW ${name}`,
  question: `What does ${name} hold?`,
  answer: `The content of ${name}.`,
  entityStatus: ContextMemoryStatus.Approved,
  owners: [owner],
  updatedBy: owner.name,
  updatedAt: 1_778_756_959_299,
  version: 0.1,
  ...overrides,
});

type SortKey = (memory: ContextMemory) => number | string;

// ContextMemoryResource#searchSort: appliedCount reads outcomes.appliedCount
// and breaks ties on usageCount.
const SORT_KEYS: Record<string, SortKey[]> = {
  updatedAt: [(memory) => memory.updatedAt ?? 0],
  appliedCount: [
    (memory) => memory.outcomes?.appliedCount ?? 0,
    (memory) => memory.usageCount ?? 0,
  ],
  usageCount: [(memory) => memory.usageCount ?? 0],
  updatedBy: [(memory) => memory.updatedBy ?? ''],
};

const compareBy =
  (keys: SortKey[], direction: number) =>
  (a: ContextMemory, b: ContextMemory) => {
    for (const key of keys) {
      if (key(a) !== key(b)) {
        return key(a) > key(b) ? direction : -direction;
      }
    }

    return 0;
  };

const matchesQuery = (memory: ContextMemory, q: string | null) =>
  !q ||
  [memory.title, memory.question, memory.answer, memory.summary].some((field) =>
    field?.toLowerCase().includes(q.toLowerCase())
  );

// ContextMemorySearchVisibility#OWNER_PENDING_STATUSES
const PENDING_STATUSES: Set<string> = new Set([
  ContextMemoryStatus.Unprocessed,
  ContextMemoryStatus.Draft,
]);

// ContextMemoryResource#hasSearchBackedListParams, plus `statuses` itself.
const SEARCH_BACKED_PARAMS = [
  'statuses',
  'q',
  'assets',
  'author',
  'pinned',
  'sortBy',
  'offset',
];

const listedStatuses = (params: URLSearchParams) => {
  if (params.has('statuses')) {
    return params.get('statuses')?.split(',');
  }

  return SEARCH_BACKED_PARAMS.some((param) => params.has(param))
    ? [ContextMemoryStatus.Approved]
    : undefined;
};

const isListedFor = (
  memory: ContextMemory,
  statuses: string[] | undefined,
  { user }: Persona
) => {
  const status = memory.entityStatus ?? ContextMemoryStatus.Approved;
  const isOwnerOrAdmin =
    Boolean(user.isAdmin) ||
    Boolean(memory.owners?.some((owner) => owner.id === user.id));

  return (
    (!statuses || statuses.includes(status)) &&
    (!PENDING_STATUSES.has(status) || isOwnerOrAdmin)
  );
};

/**
 * What ContextMemoryResource#list answers: `q` over title, question, answer
 * and summary, `author` by owner id or name, `assets` by the primary entity,
 * `statuses` as a comma list (absent means Approved only on the search
 * path, every status on the plain one; Unprocessed and Draft memories only for
 * their owners and admins either way), `pinned`, the sort, then offset
 * paging. `limit=0` requests only read the total for the count cards and are
 * not recorded as page requests.
 */
const listMemories = (
  memories: ContextMemory[],
  url: URL,
  persona: Persona
) => {
  const params = url.searchParams;
  const author = params.get('author');
  const asset = params.get('assets');
  const statuses = listedStatuses(params);
  const sortBy = params.get('sortBy') ?? 'updatedAt';
  const direction = params.get('sortOrder') === 'asc' ? 1 : -1;
  const keys = SORT_KEYS[sortBy] ?? SORT_KEYS.updatedAt;

  const filtered = memories
    .filter((memory) => matchesQuery(memory, params.get('q')))
    .filter(
      (memory) =>
        !author ||
        memory.owners?.some(
          (owner) => owner.id === author || owner.name === author
        )
    )
    .filter((memory) => !asset || memory.primaryEntity?.id === asset)
    .filter((memory) => isListedFor(memory, statuses, persona))
    .filter(
      (memory) => params.get('pinned') !== 'true' || Boolean(memory.pinned)
    )
    .sort(compareBy(keys, direction));

  return offsetPage(filtered, url);
};

export interface ServeMemoriesOptions {
  /** Defaults to one memory owned by the persona and one owned by AUTHOR. */
  memories?: ContextMemory[];
  /** Users the page may look up by name, besides the persona and AUTHOR. */
  profiles?: Persona['user'][];
}

/**
 * The memories list, the signed-in persona's permissions (each memory lookup
 * evaluated against that memory's owners), POST, a hard DELETE that removes
 * the memory from the next list response, the authors' profiles and the
 * needs-review count (no review tasks). The arrays returned record what the
 * page sent; `memories` is live, so tests may mutate it between requests.
 */
export const serveMemories = (
  persona: Persona,
  { memories = [], profiles = [] }: ServeMemoriesOptions = {}
) => {
  const lookups: string[] = [];
  const deletes: string[] = [];
  const lists: URL[] = [];
  const creates: CreateContextMemory[] = [];
  worker.use(
    http.get(MEMORIES_API, ({ request }) => {
      const url = new URL(request.url);
      if (url.searchParams.get('limit') !== '0') {
        lists.push(url);
      }

      return HttpResponse.json(listMemories(memories, url, persona));
    })
  );
  servePersona(persona, ({ resource, fqn, id }) => {
    if (resource === 'contextMemory' && fqn) {
      lookups.push(fqn);
    }

    return (
      memories.find(
        (memory) => memory.fullyQualifiedName === fqn || memory.id === id
      ) ?? { owners: [] }
    );
  });
  const users = [persona.user, AUTHOR, ...profiles];
  worker.use(
    http.get('/api/v1/users/name/:name', ({ params }) => {
      const profile = users.find((user) => user.name === params.name);

      return profile
        ? HttpResponse.json(profile)
        : HttpResponse.json({ code: 404 }, { status: 404 });
    }),
    http.get('/api/v1/tasks/assigned', () => HttpResponse.json(EMPTY_LIST)),
    http.post(MEMORIES_API, async ({ request }) => {
      const body = (await request.json()) as CreateContextMemory;
      creates.push(body);
      const created = memoryOf(
        body.name,
        userRef(persona),
        memoryId(900 + creates.length),
        {
          ...body,
          owners: body.owners?.length ? body.owners : [userRef(persona)],
        } as Partial<ContextMemory>
      );
      memories.unshift(created);

      return HttpResponse.json(created, { status: 201 });
    }),
    http.delete(`${MEMORIES_API}/:id`, ({ params, request }) => {
      const index = memories.findIndex((memory) => memory.id === params.id);
      if (index < 0) {
        return HttpResponse.json({ code: 404 }, { status: 404 });
      }
      deletes.push(`${params.id}${new URL(request.url).search}`);
      // The list handler reads this array on every request: the next list omits it.
      memories.splice(index, 1);

      return HttpResponse.json({});
    })
  );

  return { memories, lookups, deletes, lists, creates };
};
