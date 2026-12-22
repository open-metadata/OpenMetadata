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
import { EntityReference } from '../../../generated/type/entityReference';
import { KnowledgePage } from '../../../interface/knowledge-center.interface';
import { worker } from '../msw';
import { PAGES_API } from './knowledgePages';

export interface ArticleLinksServer {
  /** The articles linked to the asset now, after every write so far. */
  linkedIds: () => string[];
  /** Each `PUT /contextCenter/pages/{id}/usage`: the article and the body sent. */
  links: { id: string; body: EntityReference[] }[];
  /** Each `DELETE /contextCenter/pages/{id}/usage`: the article and the body sent. */
  unlinks: { id: string; body: EntityReference[] }[];
  /** Every `GET /contextCenter/pages?entityId=…` request. */
  lists: URL[];
}

/**
 * Serves the links between `articles` and one asset the way
 * KnowledgePageResource does: `GET /contextCenter/pages?entityId=` lists the
 * linked articles (cursor paging, `after` an offset), and the usage PUT and
 * DELETE link and unlink an article, changing what the next list returns.
 */
export const serveArticleLinks = (
  articles: KnowledgePage[],
  entityId: string,
  linked: string[] = []
): ArticleLinksServer => {
  let linkedIds = [...linked];
  const server: ArticleLinksServer = {
    linkedIds: () => linkedIds,
    links: [],
    unlinks: [],
    lists: [],
  };
  const usage = `${PAGES_API}/:id/usage`;

  worker.use(
    http.get(PAGES_API, ({ request }) => {
      const url = new URL(request.url);
      if (url.searchParams.get('entityId') !== entityId) {
        return undefined;
      }
      server.lists.push(url);
      const offset = Number(url.searchParams.get('after') ?? 0);
      const limit = Number(url.searchParams.get('limit') ?? 10);
      const pages = articles.filter((article) =>
        linkedIds.includes(article.id)
      );
      const end = offset + limit;

      return HttpResponse.json({
        data: pages.slice(offset, end),
        paging: {
          total: pages.length,
          after: end < pages.length ? String(end) : undefined,
        },
      });
    }),
    http.put(usage, async ({ request, params }) => {
      const id = String(params.id);
      server.links.push({
        id,
        body: (await request.json()) as EntityReference[],
      });
      linkedIds = [...linkedIds.filter((linkedId) => linkedId !== id), id];

      return HttpResponse.json(articles.find((article) => article.id === id));
    }),
    http.delete(usage, async ({ request, params }) => {
      const id = String(params.id);
      server.unlinks.push({
        id,
        body: (await request.json()) as EntityReference[],
      });
      linkedIds = linkedIds.filter((linkedId) => linkedId !== id);

      return HttpResponse.json(articles.find((article) => article.id === id));
    })
  );

  return server;
};

/**
 * Answers the article picker's search of the `page` index: the articles whose
 * name or display name holds the `*term*` it sends. Other indexes fall through
 * to the handlers registered before it. Returns every page-index search.
 */
export const serveArticleSearch = (articles: KnowledgePage[]) => {
  const searches: URL[] = [];

  worker.use(
    http.get('/api/v1/search/query', ({ request }) => {
      const url = new URL(request.url);
      if (!/^page(_search_index)?$/.test(url.searchParams.get('index') ?? '')) {
        return undefined;
      }
      searches.push(url);
      const term = (url.searchParams.get('q') ?? '')
        .replaceAll('*', '')
        .toLowerCase();
      const hits = articles.filter((article) =>
        [article.name, article.displayName ?? ''].some((value) =>
          value.toLowerCase().includes(term)
        )
      );

      return HttpResponse.json({
        hits: {
          total: { value: hits.length, relation: 'eq' },
          hits: hits.map((article) => ({
            _index: 'page_search_index',
            _id: article.id,
            _source: article,
          })),
        },
        aggregations: {},
      });
    })
  );

  return searches;
};
