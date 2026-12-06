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
import { page, userEvent } from 'vitest/browser';
import { CreateDomain } from '../../../generated/api/domains/createDomain';
import { Domain } from '../../../generated/entity/domains/domain';
import { EntityReference } from '../../../generated/type/entityReference';
// Registers the `getByCSS` locator.
import '../entity-matrix/entityMatrix';
import { uid } from '../fixtures/entities';
import { ADMIN_USER } from '../fixtures/user';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { scaled } from '../timeouts';

export const refOf = (domain: Domain): EntityReference => ({
  id: domain.id,
  type: 'domain',
  name: domain.name,
  fullyQualifiedName: domain.fullyQualifiedName,
  displayName: domain.displayName,
});

export interface DomainRequest {
  method: string;
  path: string;
  body?: unknown;
}

/**
 * The Domains pages over an in-memory store of domains, answering the way
 * DomainResource does: a domain by name (with `followers` and `children`
 * when asked), `POST /domains` storing a domain under its `parent`, PATCH
 * applying the JSON patch, and the follow / unfollow writes recorded per
 * user. `index=domain` searches list the domains whose parent the
 * `query_filter` names, as the Sub Domains tab asks; other searches fall
 * through to handlers registered earlier (`serveEmptySearch`, pickers).
 * Returns the writes the pages sent, in order.
 */
export const serveDomainPages = (domains: Domain[]) => {
  const store: Domain[] = deepClone(domains);
  const writes: DomainRequest[] = [];
  const byFqn = (fqn: string) =>
    store.find((d) => d.fullyQualifiedName === fqn);
  const byId = (id: string) => store.find((d) => d.id === id);
  const childrenOf = (fqn: string) =>
    store.filter((d) => d.parent?.fullyQualifiedName === fqn);
  const record = async (request: Request) => {
    const text = await request.text();
    const body = text ? JSON.parse(text) : undefined;
    writes.push({
      method: request.method,
      path: new URL(request.url).pathname,
      body,
    });

    return body;
  };
  const withChildren = (domain: Domain): Domain => ({
    ...domain,
    childrenCount: childrenOf(domain.fullyQualifiedName ?? '').length,
    children: childrenOf(domain.fullyQualifiedName ?? '').map(refOf),
  });

  worker.use(
    // The Add Sub Domain form's extras: no intake form, no custom properties.
    http.get(
      '/api/v1/governance/intakeForms/entityType/:type',
      () => new HttpResponse(null, { status: 404 })
    ),
    http.get('/api/v1/metadata/types/name/:type/customProperties', () =>
      HttpResponse.json([])
    ),
    http.get('/api/v1/domains/name/:fqn', ({ params }) => {
      const domain = byFqn(String(params.fqn));

      return domain
        ? HttpResponse.json(withChildren(domain))
        : HttpResponse.json({ code: 404 }, { status: 404 });
    }),
    http.get('/api/v1/domains/:id', ({ params }) =>
      HttpResponse.json(byId(String(params.id)))
    ),
    http.post('/api/v1/domains', async ({ request }) => {
      const body = (await record(request)) as CreateDomain;
      const parent = body.parent ? byFqn(body.parent) : undefined;
      const domain: Domain = {
        id: uid('9a1b2c3d', store.length + 1),
        name: body.name,
        displayName: body.displayName || body.name,
        fullyQualifiedName: parent
          ? `${parent.fullyQualifiedName}.${body.name}`
          : body.name,
        description: body.description,
        domainType: body.domainType,
        parent: parent && refOf(parent),
        tags: body.tags,
      };
      store.push(domain);

      return HttpResponse.json(domain, { status: 201 });
    }),
    http.patch('/api/v1/domains/:id', async ({ params, request }) => {
      const ops = (await record(request)) as Operation[];
      const i = store.findIndex((d) => d.id === params.id);
      store[i] = applyPatch(deepClone(store[i]), ops).newDocument;

      return HttpResponse.json(store[i]);
    }),
    http.delete('/api/v1/domains/:id', async ({ params, request }) => {
      await record(request);
      const [deleted] = store.splice(
        store.findIndex((d) => d.id === params.id),
        1
      );

      return HttpResponse.json(deleted);
    }),
    http.put('/api/v1/domains/:id/followers', async ({ params, request }) => {
      const userId = String(await record(request));
      const domain = byId(String(params.id)) as Domain;
      const follower = { id: userId, type: 'user', name: ADMIN_USER.name };
      domain.followers = [
        ...(domain.followers ?? []).filter((f) => f.id !== userId),
        follower,
      ];

      return HttpResponse.json({
        changeDescription: {
          fieldsAdded: [{ name: 'followers', newValue: [follower] }],
        },
      });
    }),
    http.delete(
      '/api/v1/domains/:id/followers/:userId',
      async ({ params, request }) => {
        await record(request);
        const domain = byId(String(params.id)) as Domain;
        const follower = domain.followers?.find((f) => f.id === params.userId);
        domain.followers = (domain.followers ?? []).filter(
          (f) => f.id !== params.userId
        );

        return HttpResponse.json({
          changeDescription: {
            fieldsDeleted: [{ name: 'followers', oldValue: [follower] }],
          },
        });
      }
    ),
    http.get('/api/v1/search/query', ({ request }) => {
      const params = new URL(request.url).searchParams;
      if (params.get('index') !== 'domain' || params.get('getHierarchy')) {
        return undefined;
      }
      const filter = params.get('query_filter') ?? '';
      // A filter naming a domain lists its subdomains; none lists the roots.
      const named = store.filter((d) =>
        filter.includes(`"${d.fullyQualifiedName}"`)
      );
      const docs = named.length
        ? store.filter((d) => named.some((n) => n.id === d.parent?.id))
        : store.filter((d) => !d.parent);

      return HttpResponse.json({
        hits: {
          total: { value: docs.length },
          hits: docs.map((d) => ({
            _index: 'domain_search_index',
            _id: d.id,
            _source: { ...d, entityType: 'domain' },
          })),
        },
        aggregations: {},
      });
    })
  );

  return { writes, current: byFqn };
};

/** Answers every search with no hits; register it before anything that answers some searches. */
export const serveEmptySearch = () =>
  worker.use(
    http.get('/api/v1/search/query', () =>
      HttpResponse.json({
        hits: { total: { value: 0 }, hits: [] },
        aggregations: {},
      })
    )
  );

/** Waits for a domain page to show `domain`'s header. */
export const waitForDomainHeader = async (domain: Domain) => {
  await expect
    .element(page.getByTestId('entity-header-name'), {
      timeout: scaled(60_000),
    })
    .toHaveTextContent(domain.name);
  await networkIdle();
};

/** Opens the Add Domain / Add Sub Domain drawer from `button` once it has slid in. */
export const openDomainDrawer = async (heading: string) => {
  await expect
    .element(page.getByTestId('form-heading'))
    .toHaveTextContent(heading);
  // A press while the drawer slides in lands on a moving button and is dropped.
  await expect
    .poll(() => document.querySelectorAll('[data-entering]').length)
    .toBe(0);
};

/** Fills the required fields of the Add Domain form and saves it. */
export const fillDomainForm = async (name: string) => {
  const form = page.getByTestId('add-domain-form');
  await userEvent.fill(form.getByCSS('[id="root/name"]'), name);
  const description = form.getByCSS('.om-block-editor[contenteditable="true"]');
  await userEvent.click(description);
  await userEvent.keyboard(`Domain ${name}`);
  await userEvent.click(form.getByTestId('domainType').getByRole('button'));
  await userEvent.click(
    page.getByRole('option', { name: 'Aggregate', exact: true })
  );

  return form;
};
