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
import { http, HttpResponse } from 'msw';
import { expect } from 'vitest';
import { page } from 'vitest/browser';
import { CreateTag } from '../../../generated/api/classification/createTag';
import {
  Classification,
  ProviderType,
} from '../../../generated/entity/classification/classification';
import { Tag } from '../../../generated/entity/classification/tag';
import { servePickers } from '../entity-matrix/entityMatrix';
import { DOMAINS } from '../fixtures/domains';
import { uid } from '../fixtures/entities';
import { EntityServer, serveEntity } from '../fixtures/entityPage';
import { Persona, servePersona } from '../fixtures/personas';
import { SearchCorpus } from '../fixtures/search';
import { worker } from '../msw';
import { renderApp } from '../renderWithApp';
import { scaled } from '../timeouts';

export const classificationOf = (
  name: string,
  i: number,
  extra: Partial<Classification> = {}
): Classification => ({
  id: uid('5a9c0d7e', i),
  name,
  displayName: name,
  fullyQualifiedName: name,
  description: `${name} classification`,
  mutuallyExclusive: false,
  provider: ProviderType.User,
  ...extra,
});

export const tagOf = (
  classification: Classification,
  name: string,
  i: number,
  extra: Partial<Tag> = {}
): Tag => ({
  id: uid('5a9c0d7f', i),
  name,
  displayName: name,
  fullyQualifiedName: `${classification.fullyQualifiedName}.${name}`,
  description: `${name} description`,
  classification: {
    id: classification.id,
    type: 'classification',
    name: classification.name,
    fullyQualifiedName: classification.fullyQualifiedName,
  },
  deleted: false,
  disabled: false,
  ...extra,
});

export interface TagServer extends EntityServer<Tag> {
  /** Each `DELETE /tags/{id}` the page sent: the id and its delete flags. */
  hardDeletes: {
    id: string;
    hardDelete: string | null;
    recursive: string | null;
  }[];
  /** Every search the page sent. */
  searches: URLSearchParams[];
}

/**
 * A tag's page against an in-memory tag: TagResource by name, PATCH and the
 * page's hard delete, its classification by name, and its Assets tab, which
 * searches every index and lists `assets`. Permissions come from `persona`'s
 * seeded policies.
 */
export const serveTagPage = (
  tag: Tag,
  classification: Classification,
  persona: Persona,
  assets: SearchCorpus[string] = []
): TagServer => {
  const searches = servePickers({ all: assets });
  const server = serveEntity('tags', tag) as TagServer;
  server.hardDeletes = [];
  servePersona(persona, () => server.current());
  worker.use(
    http.delete('/api/v1/tags/:id', ({ params, request }) => {
      const { searchParams } = new URL(request.url);
      server.hardDeletes.push({
        id: String(params.id),
        hardDelete: searchParams.get('hardDelete'),
        recursive: searchParams.get('recursive'),
      });

      return HttpResponse.json(server.current());
    }),
    http.get('/api/v1/classifications/name/:fqn', () =>
      HttpResponse.json(classification)
    ),
    // Deleting the tag opens its classification's page, which lists the
    // classifications and the classification's remaining tags.
    http.get('/api/v1/classifications', () =>
      HttpResponse.json({ data: [classification], paging: { total: 1 } })
    ),
    http.get('/api/v1/tags', () =>
      HttpResponse.json({ data: [], paging: { total: 0 } })
    )
  );
  server.searches = searches;

  return server;
};

export const openTagPage = async (tag: Tag, persona: Persona) => {
  await renderApp(`/tag/${tag.fullyQualifiedName}`, persona.user);
  await expect
    .element(page.getByTestId('entity-header-name'), {
      timeout: scaled(60_000),
    })
    .toHaveTextContent(tag.name);
};

/**
 * A classification's page: the classification (by name, PATCH) in the left
 * list, its `tags` (PATCH applied, POST appended), and its CSV export job.
 * `others` are further classifications in the left list, each with its tags;
 * the tag list answers by its `parent`. Returns the classification server
 * plus the tag lists asked for, the tag writes and the exports sent.
 */
export const serveClassificationPage = (
  persona: Persona,
  classification: Classification,
  tags: Tag[],
  others: { classification: Classification; tags: Tag[] }[] = []
) => {
  let stored = [...tags, ...others.flatMap((o) => o.tags)];
  const tagLists: URLSearchParams[] = [];
  const patches: Operation[][] = [];
  const creates: CreateTag[] = [];
  const exports: string[] = [];
  servePickers({ domain: DOMAINS });
  const server = serveEntity('classifications', classification);
  servePersona(persona, () => server.current());
  worker.use(
    http.get('/api/v1/classifications', () =>
      HttpResponse.json({
        data: [server.current(), ...others.map((o) => o.classification)],
        paging: { total: 1 + others.length },
      })
    ),
    http.get('/api/v1/classifications/name/:fqn', ({ params }) => {
      const other = others.find(
        (o) => o.classification.fullyQualifiedName === params.fqn
      );

      return other ? HttpResponse.json(other.classification) : undefined;
    }),
    http.get('/api/v1/classifications/name/:fqn/exportAsync', ({ params }) => {
      exports.push(String(params.fqn));

      return HttpResponse.json({
        jobId: 'export-job-1',
        message: 'Export initiated',
      });
    }),
    http.get('/api/v1/tags', ({ request }) => {
      const params = new URL(request.url).searchParams;
      tagLists.push(params);
      const parent = params.get('parent');
      const data = stored.filter(
        (t) => !parent || t.classification?.name === parent
      );

      return HttpResponse.json({ data, paging: { total: data.length } });
    }),
    http.patch('/api/v1/tags/:id', async ({ params, request }) => {
      const ops = (await request.json()) as Operation[];
      patches.push(ops);
      stored = stored.map((t) =>
        t.id === params.id ? applyPatch(deepClone(t), ops).newDocument : t
      );

      return HttpResponse.json(stored.find((t) => t.id === params.id));
    }),
    http.post('/api/v1/tags', async ({ request }) => {
      const body = (await request.json()) as CreateTag;
      creates.push(body);
      const created = tagOf(classification, body.name, 90, {
        displayName: body.displayName,
        description: body.description,
      });
      stored = [...stored, created];

      return HttpResponse.json(created, { status: 201 });
    })
  );

  return { server, tagLists, patches, creates, exports };
};
