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
import {
  LearningResource,
  ResourceCategory,
  ResourceType,
  Status,
} from '../../../generated/entity/learning/learningResource';
import { uid } from '../fixtures/entities';
import { worker } from '../msw';

let resourceCount = 0;

/** A learning resource as the server stores it. */
export const learningResource = (
  name: string,
  overrides: Partial<LearningResource> = {}
): LearningResource => ({
  id: uid('4c8a2d6e', (resourceCount += 1)),
  name,
  fullyQualifiedName: name,
  displayName: name.replace(/_/g, ' '),
  description: `${name} description`,
  resourceType: ResourceType.Video,
  categories: [ResourceCategory.Discovery],
  contexts: [{ pageId: 'glossary' }],
  status: Status.Active,
  source: { url: 'https://www.youtube.com/watch?v=pw-learning' },
  ...overrides,
});

/** A comma-separated list param (axios sends arrays as `a,b`). */
const listParam = (params: URLSearchParams, key: string) =>
  params.get(key)?.split(',').filter(Boolean);

/** Each list filter, as LearningResourceRepository applies it. */
const FILTERS: [
  string,
  (resource: LearningResource, values: string[]) => boolean
][] = [
  [
    'resourceType',
    (resource, values) => values.includes(resource.resourceType),
  ],
  [
    'category',
    (resource, values) =>
      resource.categories.some((category) => values.includes(category)),
  ],
  [
    'pageId',
    (resource, values) =>
      resource.contexts.some(({ pageId }) => values.includes(pageId)),
  ],
  [
    'status',
    (resource, values) => values.includes(resource.status ?? Status.Active),
  ],
];

const matchesSearch = (resource: LearningResource, search?: string) =>
  !search ||
  [resource.name, resource.displayName ?? ''].some((value) =>
    value.toLowerCase().includes(search)
  );

const matches = (resource: LearningResource, params: URLSearchParams) =>
  matchesSearch(resource, params.get('search')?.toLowerCase()) &&
  FILTERS.every(([key, keep]) => {
    const values = listParam(params, key);

    return !values || keep(resource, values);
  });

export interface LearningServer {
  /** Every list request's query, in order. */
  lists: URLSearchParams[];
  creates: LearningResource[];
}

/**
 * `/api/v1/learning/resources` as LearningResourceResource answers it: the
 * list narrowed by `search` (name or display name, ignoring case),
 * `resourceType`, `category`, `pageId` and `status`, each a comma-separated
 * list, paged by `limit`; GET by id; POST stores a new resource.
 */
export const serveLearningResources = (initial: LearningResource[]) => {
  let stored = [...initial];
  const server: LearningServer = { lists: [], creates: [] };

  worker.use(
    http.get('/api/v1/learning/resources', ({ request }) => {
      const params = new URL(request.url).searchParams;
      server.lists.push(params);
      const hits = stored.filter((resource) => matches(resource, params));
      const limit = Number(params.get('limit') ?? 10);

      return HttpResponse.json({
        data: hits.slice(0, limit),
        paging: { total: hits.length },
      });
    }),
    http.get('/api/v1/learning/resources/:id', ({ params }) => {
      const found = stored.find(({ id }) => id === params.id);

      return found
        ? HttpResponse.json(found)
        : HttpResponse.json(
            {
              code: 404,
              message: `learningResource instance for ${params.id} not found`,
            },
            { status: 404 }
          );
    }),
    http.post('/api/v1/learning/resources', async ({ request }) => {
      const body = (await request.json()) as LearningResource;
      server.creates.push(body);
      const created = learningResource(body.name, body);
      stored = [...stored, created];

      return HttpResponse.json(created, { status: 201 });
    })
  );

  return server;
};
