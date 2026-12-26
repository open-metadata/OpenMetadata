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
import { countBy, get, sortBy } from 'lodash';
import { http, HttpResponse } from 'msw';
import { KNOWLEDGE_CENTER_CLASSIFICATION } from '../../../constants/constants';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import {
  QueryVoteType,
  VotingDataProps,
} from '../../../interface/entity/vote.interface';
import {
  CreateKnowledgePage,
  KnowledgePage,
  PageHierarchy,
  PageType,
} from '../../../interface/knowledge-center.interface';
import { EMPTY_LIST, worker } from '../msw';
import { uid } from './entities';
import { matchesQueryFilter, valuesAt } from './search';

export const PAGES_API = '/api/v1/contextCenter/pages';

const HOUR_MS = 60 * 60 * 1000;

/** The KnowledgeCenter classification's seeded tags (json/data/tags/knowledgeCenterTags.json). */
export const KNOWLEDGE_CENTER_TAGS = ['Article', 'QuickLink', 'HowToGuide'].map(
  (name, index) => ({
    id: uid('a771c7a9', index + 1),
    name,
    displayName: name,
    fullyQualifiedName: `${KNOWLEDGE_CENTER_CLASSIFICATION}.${name}`,
    description: `${name} tag`,
  })
);

/** An article as `GET /contextCenter/pages/name/{fqn}` returns it; newer `index`es are older. */
export const makeArticle = (
  index: number,
  overrides: Partial<KnowledgePage> = {}
): KnowledgePage => ({
  id: uid('a771c1e0', index),
  name: `pw_article_${index}`,
  fullyQualifiedName: `pw_article_${index}`,
  displayName: `PW Article ${index}`,
  description: `Body of article ${index}`,
  version: 0.1,
  updatedAt: Date.now() - index * HOUR_MS,
  updatedBy: 'admin',
  href: '',
  deleted: false,
  owners: [],
  tags: [],
  followers: [],
  domains: [],
  dataProducts: [],
  pageType: PageType.ARTICLE,
  page: { publicationDate: new Date(), relatedArticles: [] },
  ...overrides,
});

/** A folder page: it only holds other pages. */
export const makeFolderPage = (
  index: number,
  overrides: Partial<KnowledgePage> = {}
): KnowledgePage =>
  makeArticle(index, {
    id: uid('a771cf01', index),
    name: `pw_folder_${index}`,
    fullyQualifiedName: `pw_folder_${index}`,
    displayName: `PW Folder ${index}`,
    description: '',
    pageType: PageType.FOLDER,
    page: {},
    ...overrides,
  });

export const makeQuickLink = (
  index: number,
  url: string,
  overrides: Partial<KnowledgePage> = {}
): KnowledgePage =>
  makeArticle(index, {
    id: uid('a771c11c', index),
    name: `pw_quick_link_${index}`,
    fullyQualifiedName: `pw_quick_link_${index}`,
    displayName: `PW Quick Link ${index}`,
    pageType: PageType.QUICK_LINK,
    page: { url },
    ...overrides,
  });

/** `child` placed under `parent`, as the server stores a moved page. */
export const childOf = (
  child: KnowledgePage,
  parent: KnowledgePage
): KnowledgePage => ({
  ...child,
  parent: {
    id: parent.id,
    type: 'page',
    name: parent.name,
    fullyQualifiedName: parent.fullyQualifiedName,
    displayName: parent.displayName,
  },
});

export interface SentPatch {
  id: string;
  ops: Operation[];
}

export interface PagesServer {
  /** The page as the server holds it now, after every write so far. */
  current: (id: string) => KnowledgePage | undefined;
  /** Every list (`GET /contextCenter/pages`) request, including `limit=0` counts. */
  lists: URL[];
  /** Every `GET /search/query?index=page` request. */
  searches: URL[];
  /** Every `GET /contextCenter/pages/search/hierarchy` request. */
  hierarchy: URL[];
  /** Every `GET /contextCenter/pages/name/{fqn}` request. */
  reads: URL[];
  /** Each PATCH the server applied, in order. */
  patches: SentPatch[];
  creates: CreateKnowledgePage[];
  /** Each DELETE's URL (`/contextCenter/pages/{id}?recursive=…&hardDelete=…`). */
  deletes: URL[];
  /** The vote each PUT asked for, in order. */
  votes: string[];
  /**
   * Holds every PATCH from now on until `release` applies them, or `drop`
   * fails them as a reload would have cut them off. Either ends the hold.
   */
  hold: () => { release: () => void; drop: () => void };
  /** PATCHes waiting on a hold. */
  held: () => number;
}

const matchesTerm = (page: KnowledgePage, q: string) => {
  const term = q.replaceAll('*', '').toLowerCase();

  return (
    !term ||
    [page.name, page.displayName ?? '', page.description ?? ''].some((value) =>
      value.toLowerCase().includes(term)
    )
  );
};

/** Archived pages are listed only when asked for, and then alone. */
const isListed = (isArchived: boolean) => (page: KnowledgePage) =>
  Boolean(page.deleted) === isArchived;

/** The value a list sorts by: a path into the page, or a name the index makes up from it. */
const sortValue = (page: KnowledgePage, field: string): string | number => {
  const owner = page.owners?.[0];
  const indexed = { ...page, ownerDisplayName: owner?.displayName ?? '' };
  const value = get(indexed, field.replace(/\.keyword$/, ''), '');

  return typeof value === 'number' ? value : String(value).toLowerCase();
};

const sorted = (
  pages: KnowledgePage[],
  field: string | null,
  order: string | null
): KnowledgePage[] => {
  const ascending = sortBy(pages, (page) => sortValue(page, field ?? ''));
  const inOrder = order === 'asc' ? ascending : ascending.reverse();

  return field ? inOrder : pages;
};

const hierarchyNode = (
  page: KnowledgePage,
  pages: KnowledgePage[]
): PageHierarchy => ({
  id: page.id,
  name: page.name,
  fullyQualifiedName: page.fullyQualifiedName,
  displayName: page.displayName,
  description: page.description,
  pageType: page.pageType,
  childrenCount: pages.filter(
    (other) => other.parent?.fullyQualifiedName === page.fullyQualifiedName
  ).length,
  children: [],
});

/**
 * Serves the Context Center's pages the way KnowledgePageResource does: the
 * REST list (offset paging), reads by name, the hierarchy (roots, or one
 * parent's children), the `page` search index, and creates, PATCHes and
 * deletes that change what every later read returns. Also answers the calls
 * an article page makes around its pages: attachments, memories, extraction
 * availability, tags.
 */
export const servePages = (
  initial: KnowledgePage[],
  { extractionAvailable = true }: { extractionAvailable?: boolean } = {}
): PagesServer => {
  let pages = deepClone(initial) as KnowledgePage[];
  let waiting: Array<(apply: boolean) => void> | undefined;
  const server: PagesServer = {
    current: (id) => pages.find((page) => page.id === id),
    lists: [],
    searches: [],
    hierarchy: [],
    reads: [],
    patches: [],
    creates: [],
    deletes: [],
    votes: [],
    hold: () => {
      const queue: Array<(apply: boolean) => void> = [];
      waiting = queue;
      const end = (apply: boolean) => {
        waiting = undefined;
        queue.splice(0).forEach((resume) => resume(apply));
      };

      return { release: () => end(true), drop: () => end(false) };
    },
    held: () => waiting?.length ?? 0,
  };

  const update = (
    id: string,
    change: (page: KnowledgePage) => Partial<KnowledgePage>
  ) => {
    pages = pages.map((page) =>
      page.id === id ? { ...page, ...change(page) } : page
    );
  };
  /** The signed-in person, as a reference on a page. */
  const reader = () => ({
    id: useApplicationStore.getState().currentUser?.id ?? '',
    type: 'user',
  });

  worker.use(
    http.get('/api/v1/inlineReviews/page/openCounts', () =>
      HttpResponse.json([])
    ),
    http.get(PAGES_API, ({ request }) => {
      const url = new URL(request.url);
      server.lists.push(url);
      const offset = Number(url.searchParams.get('offset') ?? 0);
      const limit = Number(url.searchParams.get('limit') ?? 10);
      const tagFQN = url.searchParams.get('tagFQN');
      const pageType = url.searchParams.get('pageType');
      // Without a type the list answers with articles and quick links, and leaves folders out.
      const listed = pages
        .filter(isListed(url.searchParams.get('include') === 'deleted'))
        .filter((page) =>
          pageType
            ? page.pageType === pageType
            : page.pageType !== PageType.FOLDER
        )
        .filter(
          (page) => !tagFQN || page.tags?.some((tag) => tag.tagFQN === tagFQN)
        );

      return HttpResponse.json({
        data: sorted(
          listed,
          url.searchParams.get('sortBy'),
          url.searchParams.get('sortOrder')
        ).slice(offset, offset + limit),
        paging: { offset, limit, total: listed.length },
      });
    }),
    http.get(`${PAGES_API}/search/hierarchy`, ({ request }) => {
      const url = new URL(request.url);
      server.hierarchy.push(url);
      const parent = url.searchParams.get('parent');
      const offset = Number(url.searchParams.get('offset') ?? 0);
      const limit = Number(url.searchParams.get('limit') ?? 100);
      const pageType = url.searchParams.get('pageType');
      const level = pages
        .filter(isListed(false))
        .filter((page) =>
          parent
            ? page.parent?.fullyQualifiedName === parent
            : !page.parent?.fullyQualifiedName
        )
        .filter((page) => !pageType || page.pageType === pageType);

      return HttpResponse.json({
        data: level
          .slice(offset, offset + limit)
          .map((page) => hierarchyNode(page, pages)),
        paging: { offset, limit, total: level.length },
      });
    }),
    http.get(`${PAGES_API}/name/:fqn`, ({ request, params }) => {
      server.reads.push(new URL(request.url));
      const found = pages.find(
        (page) => page.fullyQualifiedName === String(params.fqn)
      );

      return found
        ? HttpResponse.json(found)
        : HttpResponse.json({ code: 404 }, { status: 404 });
    }),
    // The version page: one version, the page as it is now.
    http.get(`${PAGES_API}/:id/versions`, ({ params }) => {
      const found = server.current(String(params.id));

      return HttpResponse.json({
        entityType: 'page',
        versions: found ? [JSON.stringify(found)] : [],
      });
    }),
    http.get(`${PAGES_API}/:id/versions/:version`, ({ params }) =>
      HttpResponse.json(server.current(String(params.id)))
    ),
    http.post(PAGES_API, async ({ request }) => {
      const body = (await request.json()) as CreateKnowledgePage;
      server.creates.push(body);
      const parent = server.current(body.parent?.id ?? '');
      const page = makeArticle(900 + server.creates.length, {
        ...body,
        id: uid('a771cea7', server.creates.length),
        fullyQualifiedName: [parent?.fullyQualifiedName, body.name]
          .filter(Boolean)
          .join('.'),
        updatedAt: Date.now(),
      } as Partial<KnowledgePage>);
      const created = parent ? childOf(page, parent) : page;
      pages = [created, ...pages];

      return HttpResponse.json(created, { status: 201 });
    }),
    http.patch(`${PAGES_API}/:id`, async ({ request, params }) => {
      const ops = (await request.json()) as Operation[];
      const apply = waiting
        ? await new Promise<boolean>((resume) => waiting?.push(resume))
        : true;
      const stored = pages.find((page) => page.id === String(params.id));
      if (!apply || !stored) {
        return HttpResponse.error();
      }
      server.patches.push({ id: stored.id, ops });
      const updated = {
        ...applyPatch(deepClone(stored), ops).newDocument,
        version: Math.round((stored.version + 0.1) * 10) / 10,
      } as KnowledgePage;
      pages = pages.map((page) => (page.id === stored.id ? updated : page));

      return HttpResponse.json(updated);
    }),
    http.delete(`${PAGES_API}/:id`, ({ request, params }) => {
      const url = new URL(request.url);
      server.deletes.push(url);
      const removed = pages.find((page) => page.id === String(params.id));
      const isUnderRemoved = (page: KnowledgePage) =>
        page.id === removed?.id ||
        page.parent?.fullyQualifiedName === removed?.fullyQualifiedName;
      pages =
        url.searchParams.get('hardDelete') === 'false'
          ? pages.map((page) =>
              isUnderRemoved(page) ? { ...page, deleted: true } : page
            )
          : pages.filter((page) => !isUnderRemoved(page));

      return HttpResponse.json(removed);
    }),
    http.put(`${PAGES_API}/restore`, async ({ request }) => {
      const { id } = (await request.json()) as { id: string };
      update(id, () => ({ deleted: false }));

      return HttpResponse.json(server.current(id));
    }),
    http.put(`${PAGES_API}/:id/vote`, async ({ request, params }) => {
      const { updatedVoteType } = (await request.json()) as VotingDataProps;
      server.votes.push(updatedVoteType);
      const isUp = updatedVoteType === QueryVoteType.votedUp;
      const isDown = updatedVoteType === QueryVoteType.votedDown;
      update(String(params.id), () => ({
        votes: {
          upVotes: Number(isUp),
          downVotes: Number(isDown),
          upVoters: isUp ? [reader()] : [],
          downVoters: isDown ? [reader()] : [],
        },
      }));

      return HttpResponse.json({ entity: server.current(String(params.id)) });
    }),
    http.put(`${PAGES_API}/:id/followers`, ({ params }) => {
      update(String(params.id), ({ followers }) => ({
        followers: [...(followers ?? []), reader()],
      }));

      return HttpResponse.json({});
    }),
    http.delete(`${PAGES_API}/:id/followers/:userId`, ({ params }) => {
      update(String(params.id), ({ followers }) => ({
        followers: followers?.filter(({ id }) => id !== params.userId),
      }));

      return HttpResponse.json({});
    }),
    // The folders and articles above the listed ones, asked for by name in the body.
    http.post('/api/v1/search/query', async ({ request }) => {
      const body = (await request.json()) as {
        index: string;
        queryFilter: string;
      };
      if (body.index !== 'page') {
        return undefined;
      }
      const hits = pages
        .filter(isListed(false))
        .filter((page) => matchesQueryFilter(page, body.queryFilter));

      return HttpResponse.json({
        hits: {
          total: { value: hits.length, relation: 'eq' },
          hits: hits.map((page) => ({ _id: page.id, _source: page })),
        },
        aggregations: {},
      });
    }),
    http.get('/api/v1/search/query', ({ request }) => {
      const url = new URL(request.url);
      if (url.searchParams.get('index') !== 'page') {
        return undefined;
      }
      server.searches.push(url);
      const from = Number(url.searchParams.get('from') ?? 0);
      const size = Number(url.searchParams.get('size') ?? 10);
      const hits = pages
        .filter(isListed(url.searchParams.get('deleted') === 'true'))
        .filter((page) => matchesTerm(page, url.searchParams.get('q') ?? ''))
        .filter((page) =>
          matchesQueryFilter(
            // The index holds the ids of the followers alone.
            { ...page, followers: page.followers?.map(({ id }) => id) },
            url.searchParams.get('query_filter')
          )
        );

      return HttpResponse.json({
        hits: {
          total: { value: hits.length, relation: 'eq' },
          hits: sorted(
            hits,
            url.searchParams.get('sort_field'),
            url.searchParams.get('sort_order')
          )
            .slice(from, from + size)
            .map((page) => ({
              _index: 'page_search_index',
              _id: page.id,
              _source: page,
            })),
        },
        aggregations: {},
      });
    }),
    // Filter options: the values the matching pages hold for the field. Status is indexed in
    // lower case.
    http.get('/api/v1/search/aggregate', ({ request }) => {
      const { searchParams } = new URL(request.url);
      const field = searchParams.get('field') ?? '';
      if (searchParams.get('index') !== 'page') {
        return undefined;
      }
      const counts = countBy(
        pages
          .filter(isListed(false))
          .filter((page) => matchesQueryFilter(page, searchParams.get('q')))
          .flatMap((page) => valuesAt(page, field)),
        (value) => (field === 'entityStatus' ? value.toLowerCase() : value)
      );

      return HttpResponse.json({
        hits: { total: { value: 0 }, hits: [] },
        aggregations: {
          [`sterms#${field}`]: {
            buckets: Object.entries(counts).map(([key, doc_count]) => ({
              key,
              doc_count,
            })),
          },
        },
      });
    }),
    http.get('/api/v1/attachments/fqn/:fqn/:type', () => HttpResponse.json([])),
    http.get('/api/v1/contextCenter/memories', () =>
      HttpResponse.json(EMPTY_LIST)
    ),
    http.get('/api/v1/contextCenter/memories/extractedApproval', () =>
      HttpResponse.json({ approved: 0, needsDecision: [] })
    ),
    http.get('/api/v1/contextCenter/memories/extractionAvailability', () =>
      HttpResponse.json(
        extractionAvailable
          ? { available: true }
          : { available: false, reason: 'ExtractionDisabled' }
      )
    ),
    http.get('/api/v1/tags', ({ request }) => {
      const parent = new URL(request.url).searchParams.get('parent');
      const data =
        parent === KNOWLEDGE_CENTER_CLASSIFICATION ? KNOWLEDGE_CENTER_TAGS : [];

      return HttpResponse.json({ data, paging: { total: data.length } });
    })
  );

  return server;
};

/** Serves the versions of an article, given newest first, as `GET /contextCenter/pages/{id}/versions`. */
export const servePageVersions = (versions: KnowledgePage[]) =>
  worker.use(
    http.get(`${PAGES_API}/${versions[0].id}/versions`, () =>
      HttpResponse.json({
        entityType: 'page',
        versions: versions.map((version) => JSON.stringify(version)),
      })
    ),
    http.get('/api/v1/users/name/:name', ({ params }) =>
      HttpResponse.json({
        id: uid('a771c0de', 1),
        name: params.name,
        displayName: `${params.name} person`,
      })
    )
  );
